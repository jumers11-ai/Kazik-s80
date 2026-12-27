package com.kazik.diagvolvo.elm

import java.io.IOException

enum class Bus { HS, MS }

/** Sposób adresowania sterownika silnika; roczniki P3 się tu różnią. */
enum class EcmPath(val label: String) {
    PHYSICAL("7E0 (11 bit)"), FUNCTIONAL("7DF (11 bit, rozgłoszeniowo)"), EXT29("18DB33F1 (29 bit)")
}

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
    /** Odpowiedź na STI, czyli układ zgodny ze STN. Pusta w zwykłym ELM327. */
    var chip = ""
        private set
    /** Adapter z MS-CAN (np. OBDLink MX+, Vgate vLinker) sam przełącza się na piny 3/11. */
    var autoSwitch = false
        private set
    private var stn = false
    private var msVerified = false
    private var target = -1
    private var flowControl = false
    private var d2 = false
    private var x29 = "" // nagłówek w trybie OBD 29-bitowym, pusty poza nim
    private var engine29 = 0x10

    var ecmPath = EcmPath.PHYSICAL

    fun open() {
        // Po ATZ adapter restartuje się i może wypisać śmieci - liczy się linia z "ELM"/"OBD".
        val hello = at("ATZ")
        version = hello.firstOrNull { it.contains("ELM", true) || it.contains("OBD", true) }
            ?: hello.lastOrNull().orEmpty()
        for (c in listOf("ATE0", "ATL0", "ATS1", "ATH1", "ATCAF1", "ATAT1", "ATST64")) at(c)
        chip = at("STI").firstOrNull { it != "?" && it != "OK" }.orEmpty()
        val genuine = chip.uppercase().startsWith("STN")
        // Modele bez MS-CAN odrzucają STP53. Samo STP nic nie nadaje. Vgate nie musi
        // przedstawiać się jako STN, a część klonów odpowiada OK na wszystko, dlatego
        // poza STN wybrany protokół musi potwierdzić STPR.
        autoSwitch = "OK" in at("STP53") && (genuine || at("STPR").any { it.trim() == "53" })
        stn = genuine || autoSwitch
        configure(Bus.HS)
        bus = Bus.HS
    }

    /**
     * Przełącza magistralę. Najpierw tylko nasłuchuje: nadawanie ze złą prędkością
     * zakłóciłoby komunikację w aucie. Po [BusError] adapter z ręcznym przełącznikiem
     * trzeba rozłączyć, bo nie wiadomo, do której magistrali jest podpięty.
     */
    fun selectBus(b: Bus) {
        leaveExtended()
        try {
            configure(b)
            // Przy stałym okablowaniu (OBDLink) wystarczy sprawdzić MS-CAN raz na połączenie.
            if (!autoSwitch || (b == Bus.MS && !msVerified)) verify(b)
            if (b == Bus.MS) msVerified = true
            bus = b
        } catch (e: BusError) {
            if (autoSwitch) { configure(Bus.HS); bus = Bus.HS }
            throw e
        }
    }

    private fun verify(b: Bus) {
        at("ATCSM1") // nasłuch bez potwierdzania ramek
        at("ATCAF0")
        at("ATCF000") // bez filtra po poprzednim module
        at("ATCM000")
        val lines = link.monitor(1_500)
        log("> ATMA\n< ${lines.take(20).joinToString(" | ")}")
        must("ATCAF1")
        val (good, bad) = ElmFrames.traffic(lines)
        if (good >= 3 && good > bad) return
        // Na HS cisza jest dopuszczalna (uśpione auto), błędy ramek już nie.
        if (b == Bus.HS && bad == 0) return
        throw BusError(if (bad > 0) "na $b-CAN słychać błędy - adapter jest podpięty do innej magistrali"
            else "na $b-CAN nie słychać ruchu - włącz zapłon; jeśli to nie pomoże, adapter nie ma połączenia z pinami 3 i 11")
    }

    private fun configure(b: Bus) {
        if (stn && (b == Bus.HS || autoSwitch)) {
            must(if (b == Bus.HS) "STP33" else "STP53")
        } else if (b == Bus.HS) {
            must("ATSP6") // ISO 15765-4, 11 bit, 500 kbit/s
        } else {
            must("ATPBC004") // protokół użytkownika: 11 bit, 125 kbit/s
            must("ATSPB")
        }
        target = -1
        flowControl = false
    }

    @Synchronized
    fun request(tx: Int, payload: IntArray): IntArray {
        require(payload.size in 1..MAX_REQUEST) { "Żądanie musi mieć 1-$MAX_REQUEST bajtów" }
        val obd = payload[0] < 0x10
        if (tx == 0x7E0 && ecmPath == EcmPath.EXT29) return answer(payload, send29(payload, obd), 0x7E8)
        leaveExtended()
        select(tx, if (tx == 0x7E0 && obd && ecmPath == EcmPath.FUNCTIONAL) 0x7DF else tx)
        val lines = if (payload.size <= 7) at(line(payload.toList())) else sendLong(tx, payload)
        return answer(payload, lines, tx + 8)
    }

    private fun answer(payload: IntArray, lines: List<String>, rx: Int): IntArray {
        val sid = payload[0]
        var pending = false
        for (m in ElmFrames.messages(lines, rx)) {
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

    /**
     * Odczyt protokołem Volvo D2 (usługa A6, tylko czytanie): jedna ramka 29-bitowa
     * na 0x000FFFFE i jedna odpowiedź. Tak VIDA czyta EDC16C31 w starszych Volvo.
     */
    @Synchronized
    fun readD2(address: Int, id: Int): IntArray {
        if (bus != Bus.HS) throw NoResponse("wymaga HS-CAN")
        if (!d2) {
            leaveExtended()
            d2 = true // ustawione przed komendami, żeby błąd w połowie też został posprzątany
            target = -1
            must("ATSP7") // 29 bit, 500 kbit/s
            must("ATCAF0")
            must("ATCP00")
            must("ATSH0FFFFE")
            must("ATCF00000021") // odpowiedzi silnika kończą się na 0021
            must("ATCM0000FFFF")
        }
        val lines = at(line(listOf(0xCD, address, 0xA6, id shr 8, id and 0xFF, 0x01, 0, 0)))
        for (l in lines) {
            val s = l.uppercase().replace(" ", "")
            if (s.length != 24 || !s.all { it in '0'..'9' || it in 'A'..'F' }) continue
            val d = s.drop(8).chunked(2).map { it.toInt(16) }
            val n = d[0] - 0xC8
            if (n !in 3..7 || d[1] != address) continue
            if (d[2] == 0x7F && d[3] == 0xA6) throw NegativeResponse(0xA6, if (n >= 4) d[4] else 0x10)
            if (n >= 5 && d[2] == 0xE6 && d[3] == id shr 8 && d[4] == id and 0xFF)
                return d.subList(5, 1 + n).toIntArray()
        }
        ElmFrames.error(lines)?.let { throw BusError("adapter: $it") }
        throw NoResponse("brak odpowiedzi w protokole D2")
    }

    /** Zapytanie OBD/UDS z adresami 29-bitowymi (ISO 15765-4). Linie wracają w postaci 11-bitowej. */
    private fun send29(payload: IntArray, functional: Boolean): List<String> {
        if (bus != Bus.HS) throw NoResponse("wymaga HS-CAN")
        require(payload.size <= 7) { "Za długie żądanie dla adresowania 29-bitowego" }
        if (x29.isEmpty()) {
            leaveExtended()
            x29 = "?" // przed komendami, żeby błąd w połowie też został posprzątany
            target = -1
            must("ATSP7")
            must("ATCAF1")
            must("ATCP18")
            must("ATCF18DAF100") // odpowiedzi do testera F1 od dowolnego modułu
            must("ATCM1FFFFF00")
            at("ATFCSM0")
        }
        val header = if (functional) "DB33F1" else "DA%02XF1".format(engine29)
        if (x29 != header) { must("ATSH$header"); x29 = header }
        val lines = at(line(payload.toList()))
        val frames = lines.map { it.uppercase().replace(" ", "") }.filter { it.length > 10 && it.startsWith("18DAF1") }
        // Na rozgłoszenie odpowiada też skrzynia; silnik ma najniższy adres.
        val from = frames.minOfOrNull { it.substring(6, 8) } ?: return lines.filter { l -> !l.uppercase().replace(" ", "").startsWith("18DA") }
        if (functional) engine29 = from.toInt(16)
        return frames.filter { it.substring(6, 8) == from }.map { "7E8" + it.drop(8) }
    }

    /** Nasłuch HS-CAN bez nadawania: identyfikatory słyszane w ciągu sekundy i liczba błędów. */
    fun listen(extended: Boolean): Pair<List<String>, Int> {
        leaveExtended()
        if (bus != Bus.HS) throw NoResponse("wymaga HS-CAN")
        try {
            if (extended) must("ATSP7")
            at("ATCSM1")
            at("ATCAF0")
            at(if (extended) "ATCF00000000" else "ATCF000")
            at(if (extended) "ATCM00000000" else "ATCM000")
            val lines = link.monitor(1_000)
            log("> ATMA\n< ${lines.take(20).joinToString(" | ")}")
            val n = if (extended) 8 else 3
            val ids = lines.map { it.uppercase().replace(" ", "") }
                .filter { l -> l.length > n && l.length % 2 == n % 2 && l.all { it in '0'..'9' || it in 'A'..'F' } }.map { it.take(n) }
            return ids to lines.count { it.contains("ERROR", true) }
        } finally {
            at("ATCAF1")
            configure(Bus.HS)
        }
    }

    private fun leaveExtended() {
        if (!d2 && x29.isEmpty()) return
        must("ATCAF1")
        configure(Bus.HS)
        d2 = false
        x29 = ""
    }

    /** ELM327 nie dzieli długich żądań, więc ramki ISO-TP składamy sami w trybie ATCAF0. */
    private fun sendLong(tx: Int, payload: IntArray): List<String> {
        val n = payload.size
        must("ATCAF0")
        try {
            at("ATST32") // między ramkami musi upłynąć mniej niż 1 s
            var answer = at(line(listOf(0x10 or (n shr 8), n and 0xFF) + payload.take(6)))
            var (block, gap) = flowControl(answer, tx + 8)
            val frames = payload.drop(6).chunked(7)
            var inBlock = 0
            frames.forEachIndexed { i, data ->
                Thread.sleep(gap)
                if (i == frames.lastIndex) at("ATSTFF")
                answer = at(line(listOf(0x20 or ((i + 1) and 0xF)) + data + List(7 - data.size) { 0 }))
                if (++inBlock == block && i != frames.lastIndex) {
                    flowControl(answer, tx + 8).let { block = it.first; gap = it.second }
                    inBlock = 0
                }
            }
            return answer
        } finally {
            at("ATST64")
            must("ATCAF1")
        }
    }

    /** Rozmiar bloku i odstęp w ms z ramki Flow Control. */
    private fun flowControl(lines: List<String>, rx: Int): Pair<Int, Long> {
        val id = "%03X".format(rx)
        val f = lines.map { it.uppercase().replace(" ", "") }
            .firstOrNull { it.startsWith(id + "3") && it.length >= 9 }
            ?: throw NoResponse("moduł nie przyjął długiego żądania")
        if (f[4] != '0') throw NoResponse("moduł wstrzymał długie żądanie")
        val st = f.substring(7, 9).toIntOrNull(16) ?: 0
        return (f.substring(5, 7).toIntOrNull(16) ?: 0) to (if (st <= 0x7F) st.toLong() else 1L)
    }

    private fun line(b: List<Int>) = b.joinToString("") { "%02X".format(it) }

    /** Komenda AT z konsoli. Zmienia stan adaptera, więc cel jest ustawiany od nowa. */
    fun rawAt(cmd: String): List<String> { leaveExtended(); return at(cmd).also { target = -1; flowControl = false } }

    fun close() = link.close()

    companion object { const val MAX_REQUEST = 200 }

    private fun echoMatches(req: IntArray, resp: IntArray): Boolean {
        val n = when (req[0]) {
            0x01, 0x02, 0x09, 0x10, 0x11, 0x19 -> 1
            0x22, 0x2E -> 2
            0x31 -> 3
            else -> 0
        }
        if (resp.size < 1 + n || req.size < 1 + n) return n == 0
        return (1..n).all { req[it] == resp[it] }
    }

    private fun select(tx: Int, header: Int = tx) {
        val key = header * 0x1000 + tx
        if (target == key) return
        val id = "%03X".format(tx)
        must("ATSH%03X".format(header))
        must("ATCRA%03X".format(tx + 8))
        // Jawny Flow Control: bez niego moduły spoza 7E0-7E7 nie dosyłają dalszych ramek.
        // Najstarsze klony tych komend nie znają ("?") - wtedy zostaje tryb automatyczny.
        at("ATFCSH$id")
        if (!flowControl) { // wystarczy raz na protokół; każda komenda spowalnia odczyt live
            at("ATFCSD300000")
            at("ATFCSM1")
            flowControl = true
        }
        target = key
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
