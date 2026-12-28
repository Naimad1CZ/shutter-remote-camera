package com.jojo.pebbleshutter

import java.util.Locale

/** What the preview sent and how long it took, for the log. */
internal class PreviewStats {
    private class Picture(val bytes: Int, val captureMs: Long, val processMs: Long, val sendMs: Long)
    private val pictures = ArrayList<Picture>()
    private var short = 0
    private var lost = 0

    /** [sendMs] is null if the watch didn't confirm the message. */
    fun add(answer: PreviewReply, sendMs: Long?) {
        when {
            sendMs == null -> lost++
            answer.shown == null -> short++
            else -> pictures.add(Picture(answer.message.size, answer.captureMs, answer.processMs, sendMs))
        }
    }

    fun summary(): String? {
        if (pictures.isEmpty()) return null
        fun times(select: (Picture) -> Long): String {
            val sorted = pictures.map(select).sorted()
            return "${sorted[sorted.size / 2]} ms (slowest 10%: ${sorted[sorted.size * 9 / 10]}+)"
        }
        val (small, large) = pictures.partition { it.bytes < 4000 }
        fun speed(list: List<Picture>) = if (list.isEmpty()) "-" else String.format(Locale.US, "%d bytes in %d ms",
            list.sumOf { it.bytes } / list.size, list.sumOf { it.sendMs } / list.size)
        return "Preview: ${pictures.size} pictures, ${pictures.sumOf { it.bytes } / pictures.size} bytes on average, " +
            "${pictures.maxOf { it.bytes }} at most. $short short answers, $lost not confirmed.\n" +
            "  screenshot ${times { it.captureMs }}\n" +
            "  processing ${times { it.processMs }}\n" +
            "  sending ${times { it.sendMs }}, small ones ${speed(small)}, large ones ${speed(large)}\n" +
            "  from screenshot to watch ${times { it.captureMs + it.processMs + it.sendMs }}"
    }
}
