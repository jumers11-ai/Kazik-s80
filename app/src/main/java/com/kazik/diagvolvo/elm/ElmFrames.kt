package com.kazik.diagvolvo.elm

/**
 * Składa odpowiedzi ISO-TP (ISO 15765-2) z linii ELM327 w trybie ATH1.
 * Linia to 11-bitowy identyfikator i bajty ramki, np. "7E8 06 41 00 BE 3F A8 13".
 */
object ElmFrames {
    private val HEX = Regex("[0-9A-F]+")
    private val ERRORS = listOf(
        "CAN ERROR", "BUS ERROR", "BUS BUSY", "FB ERROR", "UNABLE TO CONNECT",
        "BUFFER FULL", "LV RESET", "DATA ERROR", "RX ERROR", "ACT ALERT", "ERR"
    )

    /** Komunikat błędu adaptera albo null. "NO DATA" nie jest błędem - moduł po prostu milczy. */
    fun error(lines: List<String>): String? = lines.firstOrNull { l ->
        val u = l.uppercase()
        u == "?" || ERRORS.any { u.contains(it) }
    }

    private val FRAME = Regex("[0-9A-F]{3}( ?[0-9A-F]{2}){1,8}")

    /** Wynik nasłuchu: liczba poprawnych ramek 11-bitowych i liczba linii z błędem. */
    fun traffic(lines: List<String>): Pair<Int, Int> {
        val up = lines.map { it.uppercase() }
        return up.count { FRAME.matches(it) } to
            up.count { it.contains("ERROR") && !it.startsWith("BUFFER") }
    }

    /** Kompletne wiadomości od modułu o identyfikatorze [rx], w kolejności nadejścia. */
    fun messages(lines: List<String>, rx: Int): List<IntArray> {
        val out = mutableListOf<IntArray>()
        var pending: MutableList<Int>? = null
        var total = 0
        var nextSeq = 1
        for (line in lines) {
            val s = line.uppercase().replace(" ", "")
            if (s.length < 5 || s.length % 2 == 0 || !HEX.matches(s)) continue
            if (s.substring(0, 3).toInt(16) != rx) continue
            val d = s.substring(3).chunked(2).map { it.toInt(16) }
            when (d[0] shr 4) {
                0 -> {
                    val len = d[0] and 0x0F
                    if (len > 0 && d.size > len) out += d.subList(1, 1 + len).toIntArray()
                }
                1 -> if (d.size >= 2) {
                    total = ((d[0] and 0x0F) shl 8) or d[1]
                    pending = d.drop(2).toMutableList()
                    nextSeq = 1
                }
                2 -> {
                    val p = pending ?: continue
                    if (d[0] and 0x0F != nextSeq) { // zgubiona ramka - lepiej brak niż złe dane
                        pending = null
                        continue
                    }
                    nextSeq = (nextSeq + 1) and 0x0F
                    p += d.drop(1)
                    if (p.size >= total) {
                        out += p.take(total).toIntArray()
                        pending = null
                    }
                }
            }
        }
        return out
    }
}

fun IntArray.hex(): String = joinToString(" ") { "%02X".format(it) }
