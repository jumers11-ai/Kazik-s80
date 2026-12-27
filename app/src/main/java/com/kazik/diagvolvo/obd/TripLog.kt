package com.kazik.diagvolvo.obd

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Kolumna nagrania. [key] to nazwa [ObdPid] albo [BOOST]. */
data class LogColumn(val key: String, val label: String, val unit: String) {
    val title: String get() = if (unit.isEmpty()) label else "$label [$unit]"
}

const val BOOST = "BOOST"

/** Zestawy podpowiadane w wyborze danych. */
val PRESETS: Map<String, Set<String>> = linkedMapOf(
    "Turbo" to setOf("RPM", "LOAD", "PEDAL_D", "MAP", BOOST, "MAF", "BOOST_CMD", "BOOST_ACT", "VGT_CMD", "VGT_ACT"),
    "DPF i EGR" to setOf("RPM", "SPEED", "COOLANT", "EGT", "DPF_DP", "DPF_TEMP", "EGR", "EGR_ACT", "EGR_ERROR", "MAF", "REGEN"),
    "Paliwo i wtrysk" to setOf("RPM", "LOAD", "RAIL", "RAIL_ABS", "RAIL_CMD", "FUEL_RATE", "INJ_TIMING"),
    "Temperatury" to setOf("COOLANT", "OIL_TEMP", "FUEL_TEMP", "CAC_TEMP", "IAT", "AMBIENT", "EGT", "DPF_TEMP", "CAT_TEMP")
)

/** CSV otwierany wprost w polskim Excelu: średnik, przecinek dziesiętny, UTF-8 z BOM. */
object Csv {
    fun header(cols: List<LogColumn>): String =
        "\uFEFFData i czas;Czas [s];" + cols.joinToString(";") { it.title } + "\r\n"

    /** Brak odczytu to pusta komórka, a nie powtórzona stara wartość. */
    fun row(time: Date, elapsedMs: Long, values: List<Double?>): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(time) + ";" + num(elapsedMs / 1000.0) + ";" +
            values.joinToString(";") { if (it == null) "" else num(it) } + "\r\n"

    private fun num(v: Double) = String.format(Locale.US, "%.2f", v).replace('.', ',')

    /** Czasy w sekundach i kolumny według tytułu z nagłówka. */
    fun parse(text: String): Pair<List<Double>, Map<String, List<Double?>>> {
        val lines = text.removePrefix("\uFEFF").lines().filter { it.isNotBlank() }
        val head = lines.firstOrNull()?.split(";").orEmpty()
        val rows = lines.drop(1).map { l -> l.split(";").map { it.replace(',', '.').toDoubleOrNull() } }
            .filter { it.size > 1 && it[1] != null }
        return rows.map { it[1]!! } to
            head.withIndex().drop(2).associate { (i, h) -> h to rows.map { it.getOrNull(i) } }
    }
}

/** Analiza przejazdu wzorowana na `analyze` z VolvoDiagToolkit (MIT). */
object TripAnalysis {
    private const val REGEN_C = 450.0
    private const val REGEN_MIN_S = 20.0

    fun report(csv: String): String {
        val (t, cols) = Csv.parse(csv)
        if (t.isEmpty()) return "Nagranie jest puste."
        fun col(vararg p: ObdPid) = p.firstNotNullOfOrNull { x -> cols.entries.firstOrNull { it.key.startsWith(x.label) }?.value }
        return buildString {
            append("Czas: ${num(t.last() - t.first())} s, próbek: ${t.size}\n")
            for ((name, v) in cols) {
                val x = v.filterNotNull()
                if (x.isEmpty()) append("\n$name\nbrak danych\n")
                else append("\n$name\nmin ${num(x.min())}, maks. ${num(x.max())}, średnio ${num(x.average())}\n")
            }
            col(ObdPid.COOLANT)?.let { c ->
                append("\nROZGRZEWANIE\n")
                val start = c.firstOrNull { it != null }
                for (limit in listOf(70, 88)) {
                    val i = c.indexOfFirst { it != null && it >= limit }
                    append(when {
                        start != null && start >= limit -> "Do $limit °C: silnik był już ciepły\n"
                        i < 0 -> "Do $limit °C: nie osiągnięto\n"
                        else -> "Do $limit °C: ${num(t[i] - t.first())} s\n"
                    })
                }
            }
            (col(ObdPid.EGT, ObdPid.DPF_TEMP) ?: cols.entries.firstOrNull { it.key.startsWith("Spaliny przed") }?.value)?.let { e ->
                val w = hotWindows(t, e)
                append("\nWYPALANIE DPF\n")
                if (w.isEmpty()) append("Nie wykryto (spaliny powyżej 450 °C przez co najmniej 20 s).\n")
                else w.forEach { (from, len, peak) ->
                    append("Prawdopodobne od ${num(from)} s przez ${num(len)} s, maks. ${num(peak)} °C\n")
                }
                append("Ocena tylko na podstawie temperatury - mocne obciążenie wygląda podobnie.\n")
            }
        }
    }

    /** Początek, długość i szczyt okresów z gorącymi spalinami. */
    fun hotWindows(t: List<Double>, egt: List<Double?>): List<Triple<Double, Double, Double>> {
        val out = mutableListOf<Triple<Double, Double, Double>>()
        var from = -1
        for (i in 0..t.size) {
            val hot = i < t.size && (egt[i] ?: 0.0) >= REGEN_C
            if (hot && from < 0) from = i
            if (!hot && from >= 0) {
                val len = t[i - 1] - t[from]
                if (len >= REGEN_MIN_S)
                    out += Triple(t[from] - t[0], len, egt.subList(from, i).filterNotNull().max())
                from = -1
            }
        }
        return out
    }

    private fun num(v: Double) = String.format(Locale.US, "%.1f", v).replace('.', ',')
}
