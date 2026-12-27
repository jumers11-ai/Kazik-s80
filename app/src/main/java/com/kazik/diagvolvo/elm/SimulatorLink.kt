package com.kazik.diagvolvo.elm

import kotlin.math.sin

/**
 * Symulacja adaptera podłączonego do auta P3. Wartości i kody są zmyślone.
 * Zestaw modułów wzorowany na symulatorze OpenVolvoDiag (MIT).
 */
class SimulatorLink(private val kind: Kind = Kind.OBDLINK, private val delayMs: Long = 15) : ElmLink {

    enum class Kind(val label: String) {
        OBDLINK("Symulacja: OBDLink MX+ (auto MS-CAN)"),
        SWITCHED("Symulacja: ELM327 z przełącznikiem HS/MS"),
        PLAIN("Symulacja: zwykły ELM327")
    }

    override val name = "Symulacja"

    private class Mod(val part: String, val bus: Bus, val dtcs: MutableList<IntArray>)

    private val mods = mapOf(
        0x7E0 to Mod("31432316 AA", Bus.HS, mutableListOf(
            intArrayOf(0x02, 0x99, 0x00, 0x09), intArrayOf(0x24, 0x63, 0x00, 0x08))),
        0x7E1 to Mod("31367865", Bus.HS, mutableListOf()),
        0x726 to Mod("31343210 AB", Bus.HS, mutableListOf(intArrayOf(0xC1, 0x55, 0x00, 0x08))),
        0x720 to Mod("31296712", Bus.HS, mutableListOf()),
        0x7B5 to Mod("31400555", Bus.HS, mutableListOf()), // widoczny tylko w pełnym skanie
        0x733 to Mod("31320987", Bus.MS, mutableListOf(intArrayOf(0x9A, 0x10, 0x11, 0x08))),
        0x740 to Mod("31252525", Bus.MS, mutableListOf(intArrayOf(0x91, 0x23, 0x13, 0x09))),
        0x741 to Mod("31252526", Bus.MS, mutableListOf()),
        0x7A0 to Mod("31310177", Bus.MS, mutableListOf(intArrayOf(0xC1, 0x40, 0x00, 0x08)))
    )
    private var header = 0x7DF
    private var bus = Bus.HS
    private val t0 = System.currentTimeMillis()

    override fun monitor(durationMs: Long): List<String> =
        // Zwykły ELM327 siedzi na pinach HS, więc przy prędkości MS słyszy same błędy.
        if (kind == Kind.PLAIN && bus == Bus.MS) List(5) { "%03X 00 00 <RX ERROR".format(0x100 + it) }
        else List(5) { "%03X 00 00 00 00 00 00 00 00".format(0x100 + it) }

    override fun close() {}

    override fun command(cmd: String, timeoutMs: Long): List<String> {
        if (delayMs > 0) Thread.sleep(delayMs)
        val c = cmd.uppercase().replace(" ", "")
        if (c == "ATZ") return listOf("ELM327 v1.5 (demo)")
        if (c == "ATRV") return listOf("14.1V")
        if (c.startsWith("ST")) {
            if (kind != Kind.OBDLINK) return listOf("?")
            when (c) {
                "STI" -> return listOf("STN2255 v5.10.3")
                "STP33" -> bus = Bus.HS
                "STP53" -> bus = Bus.MS
                else -> return listOf("?")
            }
            return listOf("OK")
        }
        if (c.startsWith("AT")) {
            if (c.startsWith("ATSH")) header = c.drop(4).toInt(16)
            if (c == "ATSP6") bus = Bus.HS
            if (c == "ATSPB") bus = Bus.MS
            return listOf("OK")
        }
        val m = mods[header]?.takeIf { it.bus == bus && (bus == Bus.HS || kind != Kind.PLAIN) } ?: return listOf("NO DATA")
        val r = answer(m, c.chunked(2).map { it.toInt(16) }) ?: return listOf("NO DATA")
        return frames(header + 8, r)
    }

    private fun frames(id: Int, r: List<Int>): List<String> {
        fun line(b: List<Int>) = "%03X ".format(id) + (b + List(8 - b.size) { 0xAA }).toIntArray().hex()
        if (r.size <= 7) return listOf(line(listOf(r.size) + r))
        return listOf(line(listOf(0x10 or (r.size shr 8), r.size and 0xFF) + r.take(6))) +
            r.drop(6).chunked(7).mapIndexed { i, ch -> line(listOf(0x20 or ((i + 1) and 0xF)) + ch) }
    }

    private fun answer(m: Mod, p: List<Int>): List<Int>? {
        val sid = p[0]
        fun no(code: Int) = listOf(0x7F, sid, code)
        fun text(s: String) = s.map { it.code }
        return when (sid) {
            0x3E -> listOf(0x7E, 0x00)
            0x22 -> {
                val v = when ((p[1] shl 8) or p[2]) {
                    0xF187 -> text(m.part)
                    0xF18A -> text("SYMULATOR")
                    0xF190 -> text(VIN)
                    0xDA01 -> listOf(1, 2, 0, 0x1F)
                    else -> null
                }
                if (v == null) no(0x31) else listOf(0x62, p[1], p[2]) + v
            }
            0x19 -> listOf(0x59, 0x02, 0xFF) + m.dtcs.flatMap { it.toList() }
            0x14 -> { m.dtcs.clear(); listOf(0x54) }
            else -> if (header == 0x7E0) obd(m, p) ?: no(0x12) else no(0x11)
        }
    }

    private fun obd(m: Mod, p: List<Int>): List<Int>? {
        val t = (System.currentTimeMillis() - t0) / 1000.0
        val rpm = 850 + 900 * (1 + sin(t / 3))
        fun w(v: Double) = v.toInt().let { listOf(it shr 8 and 0xFF, it and 0xFF) }
        val live = mapOf(
            0x01 to listOf(if (m.dtcs.isEmpty()) 0 else 0x80 or m.dtcs.size, 0x0E, 0xC8, 0x40),
            0x04 to listOf((90 + 60 * sin(t / 3)).toInt()), 0x05 to listOf(130),
            0x0B to listOf((100 + 60 * (rpm - 850) / 1800).toInt()), 0x0C to w(rpm * 4),
            0x0D to listOf((rpm / 40).toInt()), 0x0F to listOf(65), 0x10 to w(rpm * 1.2),
            0x23 to w(rpm * 1.5), 0x2C to listOf(60), 0x2F to listOf(170), 0x33 to listOf(101),
            0x42 to w(14100 + 50 * sin(t)), 0x46 to listOf(52), 0x5C to listOf(135)
        )
        return when (p[0]) {
            0x01 -> if (p[1] % 0x20 == 0) {
                var bits = if (p[1] < 0x40) 1L else 0L
                live.keys.filter { it in p[1] + 1..p[1] + 32 }
                    .forEach { bits = bits or (1L shl (32 - (it - p[1]))) }
                listOf(0x41, p[1]) + (3 downTo 0).map { (bits shr (8 * it) and 0xFF).toInt() }
            } else live[p[1]]?.let { listOf(0x41, p[1]) + it }
            0x02 -> if (p[1] == 0x02) listOf(0x42, 0x02, 0x00, 0x02, 0x99)
                    else live[p[1]]?.let { listOf(0x42, p[1], 0x00) + it }
            0x03 -> listOf(0x43, m.dtcs.size) + m.dtcs.flatMap { listOf(it[0], it[1]) }
            0x07 -> listOf(0x47, 1, 0x04, 0x01)
            0x04 -> { m.dtcs.clear(); listOf(0x44) }
            0x09 -> if (p[1] == 0x02) listOf(0x49, 0x02, 0x01) + VIN.map { it.code } else null
            else -> null
        }
    }

    private companion object { const val VIN = "YV1DEMO0000000000" }
}
