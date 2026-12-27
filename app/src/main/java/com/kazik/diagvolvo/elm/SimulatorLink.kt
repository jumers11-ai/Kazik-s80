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

    /** Stan silnika, żeby dało się przećwiczyć także funkcje serwisowe. */
    enum class Drive(val label: String) { DRIVING("jazda"), IDLE("bieg jałowy"), IGNITION("sam zapłon") }

    @Volatile var drive = Drive.DRIVING

    private class Mod(val part: String, val bus: Bus, val dtcs: MutableList<IntArray>) {
        var extended = false
        val config = mutableMapOf(0xDA01 to listOf(1, 2, 0, 0x1F), 0xDA02 to (1..12).toList(), 0xDA03 to listOf(7))
        val live = if (part.startsWith("31343210")) mapOf(0x4028 to { listOf(87) }, 0x4090 to { listOf(0x1F, 0xD8) })
            else if (part.startsWith("31432316")) mapOf(0xD010 to { (System.currentTimeMillis() / 100 % 65536).toInt().let { listOf(it shr 8, it and 0xFF) } }, 0xD020 to { listOf(5) })
            else emptyMap()
    }
    private var framing = true
    private var longRequest = mutableListOf<Int>()
    private var longSize = 0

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
        0x784 to Mod("31310177", Bus.MS, mutableListOf(intArrayOf(0xC1, 0x40, 0x00, 0x08)))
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
                "STP33" -> { bus = Bus.HS; d2 = false }
                "STP53" -> bus = Bus.MS
                else -> return listOf("?")
            }
            return listOf("OK")
        }
        if (c.startsWith("AT")) {
            if (c.startsWith("ATCAF")) framing = c.endsWith("1")
            if (c.startsWith("ATSH")) header = c.drop(4).toInt(16)
            if (c.startsWith("ATSP")) d2 = c == "ATSP7"
            if (c == "ATSP6") bus = Bus.HS
            if (c == "ATSPB") bus = Bus.MS
            return listOf("OK")
        }
        if (d2) return listOf(d2Answer(c.chunked(2).map { it.toInt(16) }))
        lookupP3(header, bus, c)?.let { return frames(header + 8, listOf(0x62) + it) }
        val m = mods[header]?.takeIf { it.bus == bus && (bus == Bus.HS || kind != Kind.PLAIN) } ?: return listOf("NO DATA")
        val bytes = c.chunked(2).map { it.toInt(16) }
        val request = if (framing) bytes else when (bytes[0] shr 4) {
            1 -> {
                longSize = ((bytes[0] and 0xF) shl 8) or bytes[1]
                longRequest = bytes.drop(2).toMutableList()
                return listOf("%03X 30 00 05 AA AA AA AA AA".format(header + 8))
            }
            2 -> {
                longRequest += bytes.drop(1)
                if (longRequest.size < longSize) return listOf("NO DATA")
                longRequest.take(longSize)
            }
            else -> return listOf("NO DATA")
        }
        val r = answer(m, request) ?: return listOf("NO DATA")
        return frames(header + 8, r)
    }

    /** Dane P3 zgodne z OBD symulatora; kilka modułów, bez kompletu. */
    private fun lookupP3(tx: Int, b: Bus, c: String): List<Int>? {
        if (!c.startsWith("22") || c.length != 6 || !framing || (b == Bus.MS && kind == Kind.PLAIN)) return null
        val did = c.drop(2).toInt(16)
        val ecm = mods.getValue(0x7E0)
        fun obd(pid: Int) = obd(ecm, listOf(1, pid))!!.drop(2)
        fun two(x: List<Int>) = x[0] * 256 + x[1]
        fun w(v: Int) = listOf(v shr 8 and 0xFF, v and 0xFF)
        val v: List<Int> = when (Triple(tx, b, did)) {
            Triple(0x7E0, Bus.HS, 0xD954) -> w(3631)
            Triple(0x7E0, Bus.HS, 0xD96F) -> w(two(obd(0x0C)) / 4)
            Triple(0x7E0, Bus.HS, 0xD941) -> w(obd(0x0B)[0] * 10)
            Triple(0x7E0, Bus.HS, 0xD9E4) -> w(obd(0x0B)[0] * 10 + 40)
            Triple(0x7E0, Bus.HS, 0xD937) -> w(1010)
            Triple(0x7E0, Bus.HS, 0xDA02) -> w(two(obd(0x23)))
            Triple(0x7E0, Bus.HS, 0xD93B) -> w(721)
            Triple(0x7E0, Bus.HS, 0xD9AA) -> w(2981)
            Triple(0x7E0, Bus.HS, 0xD9F2) -> w(1240)
            Triple(0x7E0, Bus.HS, 0xD9F3) -> w(18)
            Triple(0x7E0, Bus.HS, 0xD9F9) -> w(5231)
            Triple(0x7E0, Bus.HS, 0xDB11) -> List(20) { 0 } + w(312) + w(340) + listOf(9) + List(7) { 0 }
            Triple(0x7E0, Bus.HS, 0xDB0B) -> List(40) { 0x41 + it % 16 }
            Triple(0x7E1, Bus.HS, 0x1E3F) -> w(78)
            Triple(0x7E1, Bus.HS, 0x6310) -> listOf(if (drive == Drive.DRIVING) 3 else 0)
            Triple(0x726, Bus.HS, 0x402A) -> listOf(162)
            Triple(0x726, Bus.HS, 0x4027) -> w(841)
            Triple(0x726, Bus.HS, 0xF106) -> (MutableList(252) { 1 }.also { it[4] = 9; it[8] = 4; it[10] = 1; it[21] = 2; it[22] = 2; it[51] = 8; it[53] = 2; it[58] = 2 })
                .let { listOf(252, it.sum() % 256) + it }
            Triple(0x720, Bus.MS, 0x61BB) -> listOf(3, 0xD0, 0x90)
            Triple(0x733, Bus.MS, 0x9A1B) -> w(7744)
            else -> return null
        }
        return w(did) + v
    }

    private var d2 = false

    /** Silnik w protokole Volvo D2, z wartościami zgodnymi z OBD symulatora. */
    private fun d2Answer(p: List<Int>): String {
        if (header != 0x0FFFFE || p[1] != 0x11 || p[2] != 0xA6) return "NO DATA"
        val ecm = mods.getValue(0x7E0)
        fun obd(pid: Int) = obd(ecm, listOf(1, pid))!!.drop(2)
        fun two(b: List<Int>) = b[0] * 256 + b[1]
        val v = when (p[4]) {
            0x05 -> 3631; 0x2D -> two(obd(0x0C)) / 4; 0x3A -> obd(0x0B)[0] * 10; 0x67 -> 1010
            0x63 -> two(obd(0x23)); 0x2F -> 721; 0xEC -> 2981
            0x7E -> obd(0x0B)[0] * 10 + 40; 0x7F -> 4500; 0xA7 -> 5531; 0xB1 -> 5231; 0xAE -> 32; 0x64 -> 3131
            else -> return "00 40 00 21 CC 11 7F A6 31 00 00 00"
        }
        return "00 40 00 21 " + intArrayOf(0xCE, 0x11, 0xE6, 0, p[4], v shr 8, v and 0xFF, 0).hex()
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
                    else -> m.config[(p[1] shl 8) or p[2]] ?: m.live[(p[1] shl 8) or p[2]]?.invoke()
                }
                if (v == null) no(0x31) else listOf(0x62, p[1], p[2]) + v
            }
            0x19 -> listOf(0x59, 0x02, 0xFF) + m.dtcs.flatMap { it.toList() }
            0x14 -> { m.dtcs.clear(); listOf(0x54) }
            0x10 -> { m.extended = p[1] == 3; listOf(0x50, p[1], 0x00, 0x32, 0x01, 0xF4) }
            0x11 -> { m.extended = false; listOf(0x51, p[1]) }
            0x2E -> {
                val did = (p[1] shl 8) or p[2]
                when {
                    !m.extended -> no(0x7F)
                    did == 0xDA03 -> no(0x33) // udaje DID wymagający kodu Volvo
                    did !in m.config -> no(0x31)
                    else -> { m.config[did] = p.drop(3); listOf(0x6E, p[1], p[2]) }
                }
            }
            0x31 -> when {
                !m.extended -> no(0x7F)
                p[2] != 0x02 || p[3] != 0x03 -> no(0x31) // w symulacji istnieje tylko procedura 0203
                else -> listOf(0x71, p[1], p[2], p[3], 0x00)
            }
            else -> if (header == 0x7E0) obd(m, p) ?: no(0x12) else no(0x11)
        }
    }

    private fun obd(m: Mod, p: List<Int>): List<Int>? {
        val t = (System.currentTimeMillis() - t0) / 1000.0
        val rpm = when (drive) {
            Drive.DRIVING -> 850 + 900 * (1 + sin(t / 3))
            Drive.IDLE -> 800.0
            Drive.IGNITION -> 0.0
        }
        fun w(v: Double) = v.toInt().let { listOf(it shr 8 and 0xFF, it and 0xFF) }
        val live = mapOf(
            0x01 to listOf(if (m.dtcs.isEmpty()) 0 else 0x80 or m.dtcs.size, 0x0E, 0xC8, 0x40),
            0x04 to listOf((90 + 60 * sin(t / 3)).toInt()), 0x05 to listOf(130),
            0x0B to listOf((100 + 60 * maxOf(0.0, rpm - 850) / 1800).toInt()), 0x0C to w(rpm * 4),
            0x0D to listOf(if (drive == Drive.DRIVING) (rpm / 40).toInt() else 0), 0x0F to listOf(65), 0x10 to w(rpm * 1.2),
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
