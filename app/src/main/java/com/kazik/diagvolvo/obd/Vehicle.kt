package com.kazik.diagvolvo.obd

import com.kazik.diagvolvo.elm.Bus
import com.kazik.diagvolvo.elm.BusError
import com.kazik.diagvolvo.elm.DiagSession
import com.kazik.diagvolvo.elm.EcmPath
import com.kazik.diagvolvo.elm.NegativeResponse
import com.kazik.diagvolvo.elm.NoResponse
import com.kazik.diagvolvo.elm.hex

/** Moduł auta. [verified] = false: adres od społeczności, niepotwierdzony na realnym aucie. */
data class EcuModule(
    val name: String, val title: String, val tx: Int, val bus: Bus, val verified: Boolean = false
)

/** Aplikacja sama odmówiła wykonania żądania. */
class Refused(msg: String) : Exception(msg)

data class Readiness(val mil: Boolean, val count: Int, val monitors: List<Pair<String, Boolean>>)

/** Funkcje diagnostyczne Volvo P3. Protokół i tablica modułów wg OpenVolvoDiag (MIT). */
class Vehicle(val session: DiagSession) {

    val found = mutableListOf<EcuModule>()

    // ---------------------------------------------------------------- OBD-II

    /** Szuka silnika po kolei wszystkimi sposobami i zostaje przy tym, który działa. */
    fun findEcm(): Set<Int> {
        var last: Exception = NoResponse("brak odpowiedzi modułu")
        for (path in EcmPath.values()) {
            session.ecmPath = path
            try { return supportedPids() }
            catch (e: NegativeResponse) { return emptySet() }
            catch (e: NoResponse) { last = e }
            catch (e: BusError) { last = e }
        }
        session.ecmPath = EcmPath.PHYSICAL
        throw last
    }

    /** Test tylko do odczytu, który pokazuje, na jakim etapie urywa się łączność z silnikiem. */
    fun connectionTest(progress: (String) -> Unit = {}): String = buildString {
        fun step(name: String, f: () -> String) {
            progress(name)
            append("$name: " + try { f() } catch (e: NoResponse) { "brak odpowiedzi" }
                catch (e: NegativeResponse) { "odpowiada (${e.message})" } catch (e: BusError) { "${e.message}" } + "\n")
        }
        var volts = 0.0
        step("Napięcie") {
            val t = session.rawAt("ATRV").joinToString(" ")
            volts = Regex("\\d+\\.\\d+").find(t)?.value?.toDoubleOrNull() ?: 0.0
            t + if (volts > 13.2) " (silnik pracuje)" else " (silnik zgaszony)"
        }
        for (ext in listOf(false, true)) step("Ruch na HS-CAN, ${if (ext) 29 else 11} bit") {
            val (ids, errors) = session.listen(ext)
            "${ids.size} ramek, ${ids.toSet().size} ID, błędów: $errors ${ids.toSet().sorted().take(12)}"
        }
        val before = session.ecmPath
        var ecm = false
        for (p in EcmPath.values()) step("Silnik przez ${p.label}") {
            session.ecmPath = p
            session.request(ECM, intArrayOf(0x01, 0x00)).hex().also { ecm = true }
        }
        session.ecmPath = before
        for (a in Edc16.ADDRESSES) step("Silnik przez D2 %02X".format(a)) { session.readD2(a, 0x05).hex().also { ecm = true } }
        val answered = mutableListOf<String>()
        for (m in MODULES.filter { it.bus == Bus.HS }) step("${m.name} %03X".format(m.tx)) {
            session.request(m.tx, intArrayOf(0x3E, 0x00)); answered += m.name; "odpowiada"
        }
        append("\nWNIOSEK\n" + when {
            ecm -> "Silnik odpowiada. Dotknij żółtego napisu „Brak ECM”, aby połączyć się z nim ponownie."
            volts > 13.2 -> "Silnik pracuje, a sterownik milczy w każdym znanym protokole. Wyślij ten raport."
            answered.isNotEmpty() -> "Część modułów działa, a silnik śpi. Najpewniej stacyjka nie jest w pozycji II. Uruchom silnik i powtórz test."
            else -> "Żaden moduł nie odpowiada. Włącz zapłon i sprawdź, czy adapter siedzi w gnieździe do końca."
        })
    }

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

    fun extra(p: ExtraParam): Double? {
        if (p.source == Source.D2) {
            use(Bus.HS)
            return p.value(session.readD2(p.tx, p.id))
        }
        val r = raw(p.tx, intArrayOf(0x22, p.id shr 8, p.id and 0xFF), p.bus)
        return p.value(r.drop(3).toIntArray())
    }

    /** Porównuje identyfikatory P3 sterownika silnika z OBD. Null, gdy żaden nie odpowiada. */
    fun checkP3(): Edc16Check? = compare(ECM, P3.ECM_REFS) { id ->
        session.request(ECM, intArrayOf(0x22, id shr 8, id and 0xFF)).drop(3).toIntArray()
    }.takeIf { it.compared.isNotEmpty() }

    private fun compare(address: Int, refs: List<Edc16.Ref>, read: (Int) -> IntArray): Edc16Check {
        use(Bus.HS)
        fun <T> quiet(f: () -> T): T? = try { f() }
            catch (e: NoResponse) { null } catch (e: NegativeResponse) { null } catch (e: BusError) { null }
        val out = refs.mapNotNull { r ->
            // OBD tuż przed odczytem Volvo, żeby porównywać tę samą chwilę.
            val obd = quiet { live(r.pid) }
            quiet { read(r.id) }?.let { Formula.parse(r.formula)!!.eval(it) }?.let { Edc16.Compared(r, obd, it) }
        }
        return Edc16Check(address, out, Edc16.verdict(out))
    }

    /** Odczyty raportu zdrowia; każde DID czytane raz, choć zasila kilka pozycji. */
    fun health(progress: (String) -> Unit = {}): List<Pair<P3.Item, String>> {
        val out = mutableListOf<Pair<P3.Item, String>>()
        for ((k, items) in P3.HEALTH.groupBy { Triple(it.tx, it.bus, it.did) }) {
            progress(items[0].group)
            val d = try { raw(k.first, intArrayOf(0x22, k.third shr 8, k.third and 0xFF), k.second).drop(3).toIntArray() }
                catch (e: NoResponse) { continue } catch (e: NegativeResponse) { continue } catch (e: BusError) { continue }
            for (i in items) {
                val v = P3.healthValue(i, d)
                if (v != null) out += i to "%.1f %s".format(v, i.unit).trim().replace(".0", "")
                else if (i.formula == null && d.size >= i.from + i.size) out += i to d.copyOfRange(i.from, i.from + i.size).hex()
            }
        }
        return out
    }

    class Edc16Check(val address: Int, val compared: List<Edc16.Compared>, val verdict: Edc16.Verdict)

    /** Szuka protokołu D2 i sprawdza, czy tablica z V50 pasuje do tego sterownika. Null = brak D2. */
    fun checkEdc16(): Edc16Check? {
        use(Bus.HS)
        fun d2(a: Int, id: Int) = try { session.readD2(a, id) }
            catch (e: NoResponse) { null } catch (e: NegativeResponse) { IntArray(0) }
        val address = Edc16.ADDRESSES.firstOrNull { d2(it, 0x05) != null || d2(it, 0x2D) != null } ?: return null
        return compare(address, Edc16.REFS) { session.readD2(address, it) }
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
    fun freezeFrame(pids: List<ObdPid> = ObdPid.values().toList()): Pair<String, List<Pair<ObdPid, Double>>>? {
        val r = ecm(intArrayOf(0x02, 0x02, 0x00))
        if (r.size < 5 || (r[3] == 0 && r[4] == 0)) return null
        val values = pids.mapNotNull { p ->
            try {
                val v = ecm(intArrayOf(0x02, p.pid, 0x00))
                p.decode(v.drop(3).toIntArray())?.let { p to it }
            } catch (e: NegativeResponse) { null } catch (e: NoResponse) { null }
        }
        return saeCode(r[3], r[4]) to values
    }

    // ------------------------------------------------------------------- UDS

    fun ping(m: EcuModule): Boolean = answers(m, intArrayOf(0x3E, 0x00)) ||
        (m.tx == ECM && answers(m, intArrayOf(0x01, 0x00))) ||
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
    fun raw(tx: Int, req: IntArray, bus: Bus? = null): IntArray {
        allow(tx, req)
        if (bus != null) use(bus)
        else if (session.autoSwitch)
            use((found + MODULES).firstOrNull { it.tx == tx }?.bus ?: Bus.HS)
        return session.request(tx, req)
    }

    // -------------------------------------------------- kodowanie i procedury

    /**
     * Sprawdza przez ECM, czy auto stoi i czy silnik jest w wymaganym stanie.
     * Zwraca false, gdy nie da się tego odczytać - wtedy musi to potwierdzić człowiek.
     */
    fun requireState(engine: Engine): Boolean {
        fun read(p: ObdPid) = try { live(p) }
            catch (e: NoResponse) { null } catch (e: NegativeResponse) { null } catch (e: BusError) { null }
        val speed = read(ObdPid.SPEED)
        val rpm = read(ObdPid.RPM)
        if (speed != null && speed > 0) throw Refused("auto jedzie - zatrzymaj je")
        if (rpm != null && engine == Engine.OFF && rpm > 0) throw Refused("silnik pracuje - zgaś go i włącz sam zapłon")
        if (rpm != null && engine == Engine.RUNNING && rpm < 400) throw Refused("silnik nie pracuje - uruchom go")
        return speed != null && rpm != null
    }

    /** Zapisuje DID tej samej długości i potwierdza zmianę ponownym odczytem. */
    fun writeDid(m: EcuModule, did: Int, data: IntArray) {
        val req = intArrayOf(0x2E, did shr 8, did and 0xFF) + data
        allow(m.tx, req)
        if (readDid(m, did).size != data.size) throw Refused("długość danych nie zgadza się z modułem")
        uds(m, intArrayOf(0x10, 0x03))
        try {
            uds(m, req)
        } catch (e: NoResponse) {
            // Potwierdzenie mogło się zgubić; rozstrzyga odczyt poniżej.
        } finally {
            endSession(m)
        }
        val now = readDid(m, did)
        if (!now.contentEquals(data)) throw Refused("zapis niepotwierdzony - w module jest ${now.hex()}")
    }

    fun startRoutine(m: EcuModule, p: Procedure): IntArray {
        allow(m.tx, p.request(1))
        uds(m, intArrayOf(0x10, 0x03))
        return uds(m, p.request(1))
    }

    /** Podtrzymuje sesję i pyta o wynik; null, gdy moduł nie podaje wyniku. */
    fun routineResult(m: EcuModule, p: Procedure): IntArray? {
        try { uds(m, intArrayOf(0x3E, 0x00)) } catch (e: NoResponse) {} catch (e: NegativeResponse) {}
        return try { uds(m, p.request(3)).drop(4).toIntArray() }
            catch (e: NegativeResponse) { null } catch (e: NoResponse) { null }
    }

    fun stopRoutine(m: EcuModule, p: Procedure) {
        try { uds(m, p.request(2)) } finally { endSession(m) }
    }

    fun endSession(m: EcuModule) {
        try { uds(m, intArrayOf(0x10, 0x01)) } catch (e: NoResponse) {} catch (e: NegativeResponse) {}
    }

    fun reset(m: EcuModule) {
        val req = intArrayOf(0x11, 0x01)
        allow(m.tx, req)
        try { uds(m, req) } catch (e: NoResponse) { /* część modułów restartuje się bez odpowiedzi */ }
    }

    private fun allow(tx: Int, req: IntArray) { refusal(tx, req)?.let { throw Refused(it) } }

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

        /**
         * Adresy z OpenVolvoDiag i volvo-v60-can (MIT). verified = odpowiadał na prawdziwym aucie P3.
         * Moduły, co do których źródła się różnią (DIM, SRS, napęd 4x4), są pod oboma adresami;
         * na liście pojawi się tylko ten, który odpowie.
         */
        val MODULES = listOf(
            EcuModule("ECM", "Sterownik silnika", 0x7E0, Bus.HS, true),
            EcuModule("TCM", "Skrzynia biegów (Geartronic TF-80SC)", 0x7E1, Bus.HS, true),
            EcuModule("CEM", "Centralny moduł elektroniczny", 0x726, Bus.HS, true),
            EcuModule("BCM", "Hamulce (ABS/DSTC)", 0x760, Bus.HS, true),
            EcuModule("DEM", "Napęd 4x4 (Haldex)", 0x7A0, Bus.HS),
            EcuModule("AWD", "Napęd 4x4 (adres alternatywny)", 0x703, Bus.HS),
            EcuModule("EPB", "Hamulec postojowy", 0x756, Bus.HS, true),
            EcuModule("PSCM", "Wspomaganie kierownicy", 0x730, Bus.HS),
            EcuModule("SAS", "Czujnik kąta skrętu", 0x797, Bus.HS, true),
            EcuModule("SRS", "Poduszki powietrzne", 0x737, Bus.HS),
            EcuModule("SRS", "Poduszki powietrzne (adres alternatywny)", 0x772, Bus.HS),
            EcuModule("FSM", "Radar / kamera przednia", 0x764, Bus.HS),
            EcuModule("DIM", "Zestaw wskaźników", 0x720, Bus.HS),
            EcuModule("DIM", "Zestaw wskaźników", 0x720, Bus.MS),
            EcuModule("CCM", "Klimatyzacja", 0x733, Bus.MS),
            EcuModule("DDM", "Drzwi kierowcy", 0x740, Bus.MS),
            EcuModule("PDM", "Drzwi pasażera", 0x741, Bus.MS),
            EcuModule("ICM", "Multimedia", 0x784, Bus.MS),
            EcuModule("KVM", "Dostęp bezkluczykowy", 0x731, Bus.MS),
            EcuModule("PAM", "Czujniki parkowania", 0x736, Bus.MS),
            EcuModule("CPM", "Ogrzewanie postojowe", 0x7E3, Bus.MS)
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

        /** Poduszki, hamulce i kierownica: błąd w tych modułach zagraża życiu. */
        val PROTECTED = setOf(0x737, 0x772, 0x760, 0x756, 0x730, 0x797, 0x764)

        /** Powód, dla którego aplikacja nie wyśle żądania, albo null. */
        fun refusal(tx: Int, req: IntArray): String? {
            val sid = req[0]
            val id = if (req.size >= 3) (req[1] shl 8) or req[2] else -1
            val routine = if (sid == 0x31 && req.size >= 4) (req[2] shl 8) or req[3] else -1
            return when {
                tx != 0x7DF && tx !in 0x700..0x7E7 -> "adres spoza zakresu diagnostycznego 700-7E7"
                isReadOnly(req) -> null
                tx == 0x7DF && sid != 0x04 -> "zapis do wszystkich modułów naraz jest zablokowany"
                sid in setOf(0x27, 0x34, 0x35, 0x36, 0x37, 0x3D) ->
                    "dostęp zabezpieczony i programowanie pamięci są wyłączone"
                routine in 0xFF00..0xFFFF -> "procedury kasowania pamięci są zablokowane"
                sid == 0x2E && id in 0xF180..0xF19F -> "VIN i numery identyfikacyjne są tylko do odczytu"
                tx in PROTECTED && sid !in setOf(0x10, 0x14) ->
                    "moduły poduszek, hamulców, kierownicy i radaru są tylko do odczytu"
                else -> null
            }
        }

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
