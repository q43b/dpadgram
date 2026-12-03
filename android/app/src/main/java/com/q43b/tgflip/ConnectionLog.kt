package com.q43b.tgflip

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

// What the phone's own connection is doing (Direct mode: TDLib, the built-in proxy, the background
// connection's watchdog), for the connection log screen (LogActivity in phone mode) and the
// connection bar: the last 500 lines, and `phase`, a few words on what it is doing right now while
// not connected ("reaching Telegram (a relay failed, trying another)"). Lines come from any thread.
object ConnectionLog {
    private const val MAX_LINES = 500

    private val lines = ArrayDeque<String>()
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Volatile var phase: String? = null
        private set

    // phaseChanged: false for a new line only
    private val listeners = CopyOnWriteArraySet<(phaseChanged: Boolean) -> Unit>()

    fun listen(listener: (Boolean) -> Unit) { listeners += listener }
    fun unlisten(listener: (Boolean) -> Unit) { listeners -= listener }

    fun add(text: String) {
        synchronized(lines) {
            lines.addLast("${clock.format(Date())} $text")
            while (lines.size > MAX_LINES) lines.removeFirst()
        }
        listeners.forEach { runCatching { it(false) } }
    }

    fun setPhase(words: String?) {
        if (words == phase) return
        phase = words
        listeners.forEach { runCatching { it(true) } }
    }

    fun snapshot(): List<String> = synchronized(lines) { lines.toList() }
}
