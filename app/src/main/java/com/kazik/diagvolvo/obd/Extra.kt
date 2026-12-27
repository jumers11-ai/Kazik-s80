package com.kazik.diagvolvo.obd

import com.kazik.diagvolvo.elm.Bus

/** Wzór na bajtach odpowiedzi: A, B, C… to kolejne bajty, X cała wartość, S wartość ze znakiem, T dwa pierwsze bajty ze znakiem. */
class Formula private constructor(private val root: (IntArray) -> Double) {

    /** null, gdy odpowiedź jest za krótka albo wynik nie jest liczbą. */
    fun eval(data: IntArray): Double? = try { root(data).takeIf { it.isFinite() } }
        catch (e: IndexOutOfBoundsException) { null }

    companion object {
        fun parse(text: String): Formula? = try {
            val p = Parser(text.filterNot { it.isWhitespace() }.replace(',', '.').uppercase())
            Formula(p.all())
        } catch (e: IllegalArgumentException) { null }
    }

    private class Parser(val s: String) {
        var i = 0
        fun all(): (IntArray) -> Double { val r = sum(); require(i == s.length && s.isNotEmpty()); return r }
        fun peek() = s.getOrNull(i)

        fun sum(): (IntArray) -> Double {
            var l = product()
            while (peek() == '+' || peek() == '-') {
                val op = s[i++]; val a = l; val b = product()
                l = if (op == '+') { d -> a(d) + b(d) } else { d -> a(d) - b(d) }
            }
            return l
        }
        fun product(): (IntArray) -> Double {
            var l = atom()
            while (peek() == '*' || peek() == '/') {
                val op = s[i++]; val a = l; val b = atom()
                l = if (op == '*') { d -> a(d) * b(d) } else { d -> a(d) / b(d) }
            }
            return l
        }
        fun atom(): (IntArray) -> Double {
            val c = requireNotNull(peek())
            if (c == '-') { i++; val a = atom(); return { d -> -a(d) } }
            if (c == '(') { i++; val r = sum(); require(peek() == ')'); i++; return r }
            if (c in 'A'..'Z') {
                i++
                return when (c) {
                    'X' -> { d -> unsigned(d) }
                    'S' -> { d -> unsigned(d).let { if (d[0] >= 0x80) it - Math.pow(256.0, d.size.toDouble()) else it } }
                    'T' -> { d -> (d[0] * 256 + d[1]).let { if (it >= 0x8000) it - 0x10000 else it }.toDouble() }
                    else -> { require(c <= 'P'); val n = c - 'A'; { d -> d[n].toDouble() } }
                }
            }
            val from = i
            while (peek()?.let { it.isDigit() || it == '.' } == true) i++
            val v = requireNotNull(s.substring(from, i).toDoubleOrNull())
            return { v }
        }
        fun unsigned(d: IntArray): Double { if (d.isEmpty()) throw IndexOutOfBoundsException(); return d.fold(0.0) { a, b -> a * 256 + b } }
    }
}

enum class Source { DID, D2 }

/** Dodatkowy parametr live spoza OBD-II. [sure] = false pokazuje znak zapytania przy nazwie. */
data class ExtraParam(
    val name: String, val unit: String, val min: Double, val max: Double,
    val source: Source, val tx: Int, val bus: Bus, val id: Int, val formula: String, val sure: Boolean
) {
    val key: String get() = "$source:%X:$bus:%04X:$name".format(tx, id)
    val label: String get() = if (sure) name else "$name (?)"
    private val compiled by lazy { Formula.parse(formula) }
    private val builtIn by lazy { P3.known(this)?.name == name }

    fun value(data: IntArray): Double? = if (builtIn && missing(data)) null else compiled?.eval(data)

    /** Sterownik zgłasza brak pomiaru skrajną wartością. FFFF w liczbie ze znakiem to zwykłe -1. */
    private fun missing(d: IntArray): Boolean {
        if (d.size != 2) return false
        val raw = d[0] * 256 + d[1]
        return raw == 0x7FFF || raw == if ('S' in formula) 0x8000 else 0xFFFF
    }

    fun encode(): String = listOf(name.replace(Regex("[\t\n]"), " "), unit, min, max, source, "%X".format(tx), bus,
        "%04X".format(id), formula, sure).joinToString("\t")

    companion object {
        fun decode(line: String): ExtraParam? = try {
            val f = line.split("\t")
            ExtraParam(f[0], f[1], f[2].toDouble(), f[3].toDouble(), Source.valueOf(f[4]), f[5].toInt(16),
                Bus.valueOf(f[6]), f[7].toInt(16), f[8], f[9].toBoolean()).takeIf { Formula.parse(it.formula) != null }
        } catch (e: RuntimeException) { null }

        /** Akumulator z CEM; identyfikatory z projektu tb-j/obd2-volvo-tb-j.pl (V70 P3), niepotwierdzone w S80. */
        val BATTERY = listOf(
            ExtraParam("Stan akumulatora (SOC)", "%", 0.0, 100.0, Source.DID, 0x726, Bus.HS, 0x4028, "A", false),
            ExtraParam("Prąd akumulatora", "A", -200.0, 200.0, Source.DID, 0x726, Bus.HS, 0x4090, "X/16-512", false)
        )
    }
}

/**
 * Identyfikatory Bosch EDC16C31 z Volvo V50 1.6D według VolvoDiagToolkit (MIT).
 * W D5 mogą znaczyć co innego, dlatego [Vehicle.checkEdc16] najpierw porównuje je z OBD.
 */
object Edc16 {
    /** Adresy silnika w protokole Volvo D2: P1 i P2. */
    val ADDRESSES = listOf(0x11, 0x7A)

    class Ref(val id: Int, val pid: ObdPid, val formula: String, val tolerance: (Double) -> Double, val plausible: ClosedFloatingPointRange<Double>)

    val REFS = listOf(
        Ref(0x05, ObdPid.COOLANT, "X/10-273.14", { 4.0 }, -35.0..125.0),
        Ref(0x2D, ObdPid.RPM, "X", { 80 + it * 0.1 }, 0.0..5500.0),
        Ref(0x3A, ObdPid.MAP, "X/10", { 6 + it * 0.05 }, 60.0..350.0),
        Ref(0x67, ObdPid.BARO, "X/10", { 3.0 }, 75.0..107.0),
        Ref(0x63, ObdPid.RAIL, "X/10", { 20 + it * 0.12 }, 0.0..2000.0),
        Ref(0x2F, ObdPid.VOLTAGE, "X*0.01955", { 0.6 }, 9.0..16.0),
        Ref(0xEC, ObdPid.IAT, "X/10-273.14", { 6.0 }, -35.0..110.0)
    )

    fun params(address: Int, sure: Boolean): List<ExtraParam> {
        fun p(id: Int, name: String, unit: String, min: Double, max: Double, f: String) =
            ExtraParam(name, unit, min, max, Source.D2, address, Bus.HS, id, f, sure)
        return listOf(
            p(0x7E, "Doładowanie zadane (abs.)", "kPa", 0.0, 300.0, "X/10"),
            p(0x3A, "Doładowanie rzeczywiste (abs.)", "kPa", 0.0, 300.0, "X/10"),
            p(0x7F, "Sterowanie turbiną", "%", 0.0, 100.0, "X*0.012207"),
            p(0xA7, "Temp. spalin / przed DPF", "°C", -40.0, 900.0, "X/10-273.14"),
            p(0xB1, "Temp. DPF (czujnik 2)", "°C", -40.0, 900.0, "X/10-273.14"),
            p(0xAE, "Różnica ciśnień DPF (Volvo)", "kPa", 0.0, 50.0, "X/10"),
            p(0x7B, "Pozycja zaworu EGR", "%", 0.0, 100.0, "X*0.012207"),
            p(0x5C, "Wysterowanie EGR", "%", 0.0, 100.0, "X*0.012207"),
            p(0x50, "Masa powietrza na suw", "mg", 0.0, 1500.0, "X/10"),
            p(0x9E, "Masa powietrza zadana", "mg", 0.0, 1500.0, "X/10"),
            p(0x64, "Temp. paliwa", "°C", -40.0, 120.0, "X/10-273.14"),
            p(0xBF, "Prąd regulatora ciśnienia paliwa", "mA", 0.0, 2500.0, "X"),
            p(0x65, "Pedał gazu (Volvo)", "%", 0.0, 100.0, "X/100"),
            p(0xF5, "Przepustnica (Volvo)", "%", 0.0, 100.0, "X/100")
        )
    }

    enum class Verdict { MATCH, UNSURE, MISMATCH }

    /** [obd] = null, gdy OBD nie podaje tej wartości. */
    class Compared(val ref: Ref, val obd: Double?, val volvo: Double) {
        /** null, gdy porównanie nic nie mówi: brak OBD albo zero po obu stronach. */
        val ok: Boolean? get() = if (obd == null || (Math.abs(obd) < 0.5 && Math.abs(volvo) < 0.5)) null
            else Math.abs(obd - volvo) <= ref.tolerance(Math.abs(obd))
    }

    fun verdict(c: List<Compared>): Verdict {
        val good = c.count { it.ok == true }
        return when {
            c.any { it.ok == false } || c.any { it.volvo !in it.ref.plausible } -> Verdict.MISMATCH
            good >= 3 -> Verdict.MATCH
            // Bez OBD zostaje tylko zdrowy rozsądek, więc wynik jest niepewny.
            c.size >= 4 && c.any { it.ref.pid == ObdPid.BARO } -> Verdict.UNSURE
            else -> Verdict.MISMATCH
        }
    }
}
