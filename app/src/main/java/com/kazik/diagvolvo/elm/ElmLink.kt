package com.kazik.diagvolvo.elm

import java.io.IOException

/** Kanał tekstowy do adaptera ELM327. Wywołania są blokujące - używać poza wątkiem UI. */
interface ElmLink {
    val name: String

    /** Wysyła komendę i zwraca niepuste linie odpowiedzi (bez znaku zachęty '>'). */
    @Throws(IOException::class)
    fun command(cmd: String, timeoutMs: Long = 10_000): List<String>

    /** Nasłuchuje magistrali (ATMA) przez [durationMs] i zwraca odebrane linie. */
    @Throws(IOException::class)
    fun monitor(durationMs: Long): List<String>

    fun close()
}
