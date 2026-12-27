package com.kazik.diagvolvo.obd

import com.kazik.diagvolvo.elm.Bus
import com.kazik.diagvolvo.elm.DiagSession
import com.kazik.diagvolvo.elm.NegativeResponse
import com.kazik.diagvolvo.elm.NoResponse
import com.kazik.diagvolvo.elm.hex

/** Moduł auta. [verified] = false: adres od społeczności, niepotwierdzony na realnym aucie. */
data class EcuModule(
    val name: String, val title: String, val tx: Int, val bus: Bus, val verified: Boolean = false
)

data class Readiness(val mil: Boolean, val count: Int, val monitors: List<Pair<String, Boolean>>)

/** Funkcje diagnostyczne Volvo P3. Protokół i tablica modułów wg OpenVolvoDiag (MIT). */
class Vehicle(val session: DiagSession) {

    val found = mutableListOf<EcuModule>()

    // ---------------------------------------------------------------- OBD-II

    fun supportedPids(): Set<Int> {
        val out = mutableSetOf<Int>()
        for (base in 0x00..0xC0 step 0x20) {
            val r = ecm(intArrayOf(0x01, base))
            if (r.size < 6) break
            for (i in 0 until 32) if (r[2 + i / 8] shr (7 - i % 8) and 1 == 1) out += base + i + 1
            if (r[5] and 1 == 0) break
        }
        return out
    }

    fun live(p: ObdPid): Double? {
        val r = ecm(intArrayOf(0x01, p.pid))
        return p.decode(r.drop(2).toIntArray())
    }

    fun vin(): String {
        val r = ecm(intArrayOf(0x09, 0x02))
        return r.drop(3).filter { it in 0x21..0x7E }.map { it.toChar() }.joinToString("")
    }

    fun readiness(): Readiness {
        val r = ecm(intArrayOf(0x01, 0x01))
        if (r.size < 6) throw NoResponse("niepełna odpowiedź")
        val (a, b, c, d) = r.drop(2)
        val m = mutableListOf<Pair<String, Boolean>>()
        listOf("Wypadanie zapłonów", "Układ paliwowy", "Podzespoły").forEachIndexed { i, n ->
            if (b shr i and 1 == 1) m += n to (b shr (i + 4) and 1 == 0)
        }
        val names = if (b and 0x08 != 0) DIESEL_MONITORS else PETROL_MONITORS
        names.forEach { (bit, n) -> if (c shr bit and 1 == 1) m += n to (d shr bit and 1 == 0) }
        return Readiness(a and 0x80 != 0, a and 0x7F, m)
    }

    fun obdDtcs(): List<Dtc> =
        obdList(0x03, DtcState.CONFIRMED) + obdList(0x07, DtcState.PENDING)

    private fun obdList(mode: Int, state: DtcState): List<Dtc> {
        // Na CAN drugi bajt to liczba kodów, dopiero po nim idą pary bajtów.
        val r = ecm(intArrayOf(mode))
        if (r.size < 2) return emptyList()
        return r.drop(2).chunked(2).filter { it.size == 2 }.take(r[1])
            .map { Dtc("OBD", saeCode(it[0], it[1]), state) }
    }

    fun clearObd() { ecm(intArrayOf(0x04)) }

    /** Kod, który wywołał zapis stop-klatki, i wartości z tej chwili. Null, gdy brak zapisu. */
    fun freezeFrame(): Pair<String, List<Pair<ObdPid, Double>>>? {
        val r = ecm(intArrayOf(0x02, 0x02, 0x00))
        if (r.size < 5 || (r[3] == 0 && r[4] == 0)) return null
        val values = ObdPid.values().mapNotNull { p ->
            try {
                val v = ecm(intArrayOf(0x02, p.pid, 0x00))
                p.decode(v.drop(3).toIntArray())?.let { p to it }
            } catch (e: NegativeResponse) { null } catch (e: NoResponse) { null }
        }
        return saeCode(r[3], r[4]) to values
    }

    // ------------------------------------------------------------------- UDS

    fun ping(m: EcuModule): Boolean = answers(m, intArrayOf(0x3E, 0x00)) ||
        answers(m, intArrayOf(0x22, 0xF1, 0x90)) // część modułów reaguje tylko na odczyt

    private fun answers(m: EcuModule, req: IntArray): Boolean {
        use(m.bus)
        return try {
            uds(m, req); true
        } catch (e: NegativeResponse) { true } catch (e: NoResponse) { false }
    }

    /**
     * Moduły do sprawdzenia: na obu magistralach, gdy adapter przełącza się sam, inaczej
     * tylko na bieżącej. Pełny skan pomija rozgłoszeniowe 7DF i odpowiedzi OBD 7E8-7EF.
     */
    fun scanList(full: Boolean): List<EcuModule> {
        val buses = if (session.autoSwitch) listOf(Bus.HS, Bus.MS) else listOf(session.bus)
        return buses.flatMap { bus ->
            val known = MODULES.filter { it.bus == bus }
            val rest = if (!full) emptyList() else (0x700..0x7F7)
                .filter { a -> a != 0x7DF && a !in 0x7E8..0x7EF && known.none { it.tx == a } }
                .map { EcuModule("%03X".format(it), "Nieznany moduł", it, bus) }
            known + rest
        }
    }

    /** Żądanie z konsoli; magistralę wybiera według znanego adresu modułu. */
    fun raw(tx: Int, req: IntArray): IntArray {
        if (session.autoSwitch)
            use((found + MODULES).firstOrNull { it.tx == tx }?.bus ?: Bus.HS)
        return session.request(tx, req)
    }

    /** Ustawia magistralę: sam, jeśli adapter to potrafi, inaczej prosi o ręczną zmianę. */
    private fun use(bus: Bus) {
        if (session.bus == bus) return
        if (!session.autoSwitch) throw NoResponse("wymaga $bus-CAN - przełącz magistralę w menu ⋮")
        session.selectBus(bus)
    }

    private fun ecm(req: IntArray): IntArray {
        use(Bus.HS)
        return session.request(ECM, req)
    }

    private fun uds(m: EcuModule, req: IntArray): IntArray {
        use(m.bus)
        return session.request(m.tx, req)
    }

    fun identify(m: EcuModule): List<Pair<String, String>> = IDENT.mapNotNull { (did, label) ->
        try { label to asText(readDid(m, did)) }
        catch (e: NegativeResponse) { null } catch (e: NoResponse) { null }
    }

    fun readDid(m: EcuModule, did: Int): IntArray =
        uds(m, intArrayOf(0x22, did shr 8, did and 0xFF)).drop(3).toIntArray()

    fun moduleDtcs(m: EcuModule): List<Dtc> {
        val r = uds(m, intArrayOf(0x19, 0x02, 0xFF))
        return r.drop(3).chunked(4).filter { it.size == 4 }.map { (b1, b2, ftb, st) ->
            val state = when {
                st and 0x01 != 0 -> DtcState.ACTIVE
                st and 0x08 != 0 -> DtcState.CONFIRMED
                st and 0x04 != 0 -> DtcState.PENDING
                else -> DtcState.OTHER
            }
            Dtc(m.name, saeCode(b1, b2) + "-%02X".format(ftb), state, st and 0x80 != 0)
        }
    }

    fun clearModule(m: EcuModule) { uds(m, intArrayOf(0x14, 0xFF, 0xFF, 0xFF)) }

    companion object {
        const val ECM = 0x7E0

        val MODULES = listOf(
            EcuModule("ECM", "Sterownik silnika", 0x7E0, Bus.HS, true),
            EcuModule("TCM", "Skrzynia biegów (Geartronic)", 0x7E1, Bus.HS, true),
            EcuModule("CEM", "Centralny moduł elektroniczny", 0x726, Bus.HS),
            EcuModule("DIM", "Zestaw wskaźników", 0x720, Bus.HS),
            EcuModule("SRS", "Poduszki powietrzne", 0x737, Bus.HS),
            EcuModule("BCM", "Hamulce (ABS/DSTC)", 0x760, Bus.HS),
            EcuModule("PSCM", "Wspomaganie kierownicy", 0x730, Bus.HS),
            EcuModule("AWD", "Napęd na cztery koła", 0x703, Bus.HS),
            EcuModule("CCM", "Klimatyzacja", 0x733, Bus.MS),
            EcuModule("DDM", "Drzwi kierowcy", 0x740, Bus.MS),
            EcuModule("PDM", "Drzwi pasażera", 0x741, Bus.MS),
            EcuModule("ICM", "Multimedia", 0x7A0, Bus.MS)
        )
        private val IDENT = listOf(
            0xF187 to "Numer części", 0xF188 to "Numer oprogramowania", 0xF18A to "Dostawca",
            0xF18C to "Numer seryjny", 0xF190 to "VIN", 0xF191 to "Numer sprzętu",
            0xF197 to "Nazwa układu"
        )
        private val DIESEL_MONITORS = listOf(
            0 to "Katalizator NMHC", 1 to "NOx/SCR", 3 to "Doładowanie",
            5 to "Czujnik spalin", 6 to "Filtr cząstek (DPF)", 7 to "EGR/VVT"
        )
        private val PETROL_MONITORS = listOf(
            0 to "Katalizator", 1 to "Podgrzewany katalizator", 2 to "EVAP",
            3 to "Powietrze wtórne", 5 to "Sonda lambda", 6 to "Grzałka sondy", 7 to "EGR/VVT"
        )

        /** Usługi, które tylko czytają dane. Wszystko inne w konsoli wymaga potwierdzenia. */
        fun isReadOnly(req: IntArray): Boolean =
            req[0] in setOf(0x01, 0x02, 0x03, 0x07, 0x09, 0x0A, 0x19, 0x22, 0x3E)

        fun asText(raw: IntArray): String {
            val t = raw.toList().dropLastWhile { it == 0 || it == 0x20 || it == 0xFF }
            return if (t.isNotEmpty() && t.all { it in 0x20..0x7E })
                t.map { it.toChar() }.joinToString("") else raw.hex()
        }
    }
}
