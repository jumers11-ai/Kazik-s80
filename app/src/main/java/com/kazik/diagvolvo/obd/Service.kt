package com.kazik.diagvolvo.obd

import com.kazik.diagvolvo.elm.Bus

enum class Engine(val label: String) { OFF("zgaszony"), RUNNING("uruchomiony") }

/**
 * Procedura UDS RoutineControl (0x31). [routine] = null oznacza szablon bez kodu:
 * Volvo ich nie publikuje, a zgadywanie mogłoby uruchomić co innego.
 */
data class Procedure(
    val id: String, val name: String, val adaptation: Boolean,
    val tx: Int, val bus: Bus, val engine: Engine,
    val routine: Int? = null, val data: List<Int> = emptyList()
) {
    fun request(sub: Int): IntArray {
        val r = requireNotNull(routine)
        return intArrayOf(0x31, sub, r shr 8, r and 0xFF) + (if (sub == 1) data.toIntArray() else IntArray(0))
    }

    fun encode(): String = listOf(id, name.replace(Regex("[\t\n]"), " "), adaptation, "%X".format(tx), bus, engine,
        routine?.let { "%04X".format(it) } ?: "", data.joinToString("") { "%02X".format(it) }).joinToString("\t")

    companion object {
        fun decode(line: String): Procedure? = try {
            val f = line.split("\t")
            Procedure(f[0], f[1], f[2].toBoolean(), f[3].toInt(16), Bus.valueOf(f[4]), Engine.valueOf(f[5]),
                f[6].ifEmpty { null }?.toInt(16), parseHex(f[7]).orEmpty())
        } catch (e: RuntimeException) { null }

        val TEMPLATES = listOf(
            Procedure("dpf", "Wymuszone wypalanie DPF", false, 0x7E0, Bus.HS, Engine.RUNNING),
            Procedure("service", "Reset interwału serwisowego", false, 0x720, Bus.HS, Engine.OFF),
            Procedure("egr", "Adaptacja zaworu EGR", true, 0x7E0, Bus.HS, Engine.OFF),
            Procedure("throttle", "Adaptacja przepustnicy", true, 0x7E0, Bus.HS, Engine.OFF),
            Procedure("gearbox", "Adaptacja skrzyni Geartronic", true, 0x7E1, Bus.HS, Engine.RUNNING)
        )

        /** Szablony uzupełnione własnymi wpisami; wpis o tym samym id zastępuje szablon. */
        fun merge(saved: List<Procedure>): List<Procedure> =
            TEMPLATES.map { t -> saved.firstOrNull { it.id == t.id } ?: t } +
                saved.filter { s -> TEMPLATES.none { it.id == s.id } }
    }
}

/** Bajty z zapisu "01 0A FF" lub "010AFF"; null, gdy zapis jest błędny. */
fun parseHex(text: String): List<Int>? {
    val s = text.filterNot { it.isWhitespace() }
    if (s.length % 2 != 0 || !s.all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' }) return null
    return s.chunked(2).map { it.toInt(16) }
}

/** Kopia wartości DID sprzed zmiany. */
data class Backup(
    val time: Long, val vin: String, val module: String, val tx: Int, val bus: Bus, val did: Int, val data: List<Int>
) {
    fun encode(): String = listOf(time, vin, module, "%X".format(tx), bus, "%04X".format(did),
        data.joinToString("") { "%02X".format(it) }).joinToString("\t")

    companion object {
        fun decode(line: String): Backup? = try {
            val f = line.split("\t")
            Backup(f[0].toLong(), f[1], f[2], f[3].toInt(16), Bus.valueOf(f[4]), f[5].toInt(16), parseHex(f[6])!!)
        } catch (e: RuntimeException) { null }
    }
}

/** Zrzut wielu DID-ów modułu do późniejszego porównania. */
object Snapshot {
    fun encode(values: Map<Int, IntArray>): String =
        values.entries.joinToString("\n") { (d, v) -> "%04X=".format(d) + v.joinToString("") { "%02X".format(it) } }

    fun decode(text: String): Map<Int, String> = text.lines().filter { "=" in it }
        .mapNotNull { l -> l.substringBefore("=").toIntOrNull(16)?.let { it to l.substringAfter("=").trim() } }.toMap()

    fun diff(old: String, new: String): String {
        val a = decode(old); val b = decode(new)
        val lines = (a.keys + b.keys).sorted().filter { a[it] != b[it] }.map { d ->
            val x = a[d]; val y = b[d]
            "%04X".format(d) + when {
                x == null -> "\ntylko w nowszej: $y"
                y == null -> "\ntylko w starszej: $x"
                x.length != y.length -> "\n$x\n→ $y"
                else -> x.chunked(2).zip(y.chunked(2)).withIndex().filter { it.value.first != it.value.second }
                    .joinToString("") { (i, p) -> "\nbajt $i: ${p.first} → ${p.second}" }
            }
        }
        return if (lines.isEmpty()) "Brak różnic (${b.size} porównanych DID)." else lines.joinToString("\n\n")
    }
}
