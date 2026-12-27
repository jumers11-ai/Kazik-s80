package com.kazik.diagvolvo.elm

import java.io.IOException

/** Kanał tekstowy do adaptera ELM327. Wywołania są blokujące - używać poza wątkiem UI. */
interface ElmLink {
    val name: String

    /** Wysyła komendę i zwraca niepuste linie odpowiedzi (bez znaku zachęty '>'). */
    @Throws(IOException::class)
    fun command(cmd: String, timeoutMs: Long = 10_000): List<String>

    fun close()
}
