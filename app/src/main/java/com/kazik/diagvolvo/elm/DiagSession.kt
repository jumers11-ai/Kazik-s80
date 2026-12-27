package com.kazik.diagvolvo.elm

import java.io.IOException

enum class Bus { HS, MS }

/** Moduł odmówił wykonania żądania (UDS 7F). */
class NegativeResponse(val service: Int, val code: Int) :
    Exception("odmowa 0x%02X: %s".format(code, NRC[code] ?: "nieznany powód")) {
    private companion object {
        val NRC = mapOf(
            0x10 to "ogólna odmowa", 0x11 to "usługa nieobsługiwana",
            0x12 to "podfunkcja nieobsługiwana", 0x13 to "zła długość żądania",
            0x21 to "moduł zajęty", 0x22 to "niespełnione warunki",
            0x31 to "parametr poza zakresem", 0x33 to "wymagany dostęp zabezpieczony",
            0x7E to "podfunkcja niedostępna w tej sesji", 0x7F to "usługa niedostępna w tej sesji"
        )
    }
}

/** Moduł nie odpowiedział. Nie oznacza to zerwania połączenia z adapterem. */
class NoResponse(msg: String) : Exception(msg)

/** Adapter zgłosił błąd magistrali. */
class BusError(msg: String) : Exception(msg)

/**
 * Sesja diagnostyczna: jedno żądanie naraz do jednego modułu.
 * [IOException] oznacza utratę adaptera, pozostałe wyjątki dotyczą tylko danego żądania.
 */
class DiagSession(private val link: ElmLink, private val log: (String) -> Unit = {}) {

    val name: String get() = link.name
    var version = ""
        private set
    var bus = Bus.HS
        private set
    private var target = -1

    fun open() {
        // Po ATZ adapter restartuje się i może wypisać śmieci - liczy się linia z "ELM"/"OBD".
        val hello = at("ATZ")
        version = hello.firstOrNull { it.contains("ELM", true) || it.contains("OBD", true) }
            ?: hello.lastOrNull().orEmpty()
        for (c in listOf("ATE0", "ATL0", "ATS1", "ATH1", "ATCAF1", "ATAT1", "ATST64")) at(c)
        selectBus(Bus.HS)
    }

    fun selectBus(b: Bus) {
        if (b == Bus.HS) {
            must("ATSP6") // ISO 15765-4, 11 bit, 500 kbit/s
        } else {
            must("ATPBC004") // protokół użytkownika: 11 bit, 125 kbit/s
            must("ATSPB")
        }
        bus = b
        target = -1
    }

    @Synchronized
    fun request(tx: Int, payload: IntArray): IntArray {
        require(payload.size in 1..7) { "ELM327 przyjmuje żądania 1-7 bajtów" }
        select(tx)
        val lines = at(payload.joinToString("") { "%02X".format(it) })
        val sid = payload[0]
        var pending = false
        for (m in ElmFrames.messages(lines, tx + 8)) {
            if (m[0] == 0x7F && m.size >= 3 && m[1] == sid) {
                if (m[2] == 0x78) { pending = true; continue }
                throw NegativeResponse(sid, m[2])
            }
            // Echo identyfikatora chroni przed wzięciem spóźnionej odpowiedzi na inne pytanie.
            if (m[0] == sid + 0x40 && echoMatches(payload, m)) return m
        }
        ElmFrames.error(lines)?.let { throw BusError("adapter: $it") }
        throw NoResponse(if (pending) "moduł jeszcze przetwarza żądanie" else "brak odpowiedzi modułu")
    }

    /** Komenda AT z konsoli. Zmienia stan adaptera, więc cel jest ustawiany od nowa. */
    fun rawAt(cmd: String): List<String> = at(cmd).also { target = -1 }

    fun close() = link.close()

    private fun echoMatches(req: IntArray, resp: IntArray): Boolean {
        val n = when (req[0]) {
            0x01, 0x02, 0x09, 0x19 -> 1
            0x22 -> 2
            else -> 0
        }
        if (resp.size < 1 + n || req.size < 1 + n) return n == 0
        return (1..n).all { req[it] == resp[it] }
    }

    private fun select(tx: Int) {
        if (target == tx) return
        val id = "%03X".format(tx)
        must("ATSH$id")
        must("ATCRA%03X".format(tx + 8))
        // Jawny Flow Control: bez niego moduły spoza 7E0-7E7 nie dosyłają dalszych ramek.
        // Najstarsze klony tych komend nie znają ("?") - wtedy zostaje tryb automatyczny.
        at("ATFCSH$id")
        at("ATFCSD300000")
        at("ATFCSM1")
        target = tx
    }

    private fun must(cmd: String) {
        val r = at(cmd)
        if (r.any { it == "?" }) throw BusError("adapter nie obsługuje komendy $cmd")
    }

    private fun at(cmd: String): List<String> {
        val r = link.command(cmd)
        log("> $cmd\n< ${r.joinToString(" | ")}")
        return r
    }
}
