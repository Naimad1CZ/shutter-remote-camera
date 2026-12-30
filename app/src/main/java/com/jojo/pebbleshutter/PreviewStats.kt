package com.jojo.pebbleshutter

/** What the preview sent and how long it took, for the log. */
internal class PreviewStats {
    private class Picture(val reply: PreviewReply, val sentAt: Long, val confirmedAt: Long) {
        val bytes get() = reply.message.size
        val sendMs get() = confirmedAt - sentAt
    }
    private val pictures = ArrayList<Picture>()
    private val pauses = ArrayList<Long>()
    private var waitingSince: Long? = null
    private var short = 0
    private var lost = 0

    fun requested(now: Long) {
        waitingSince?.let { pauses.add(now - it) }
        waitingSince = null
    }

    /** [confirmedAt] is null if the watch didn't confirm the message. */
    fun add(answer: PreviewReply, sentAt: Long, confirmedAt: Long?) {
        when {
            confirmedAt == null -> lost++
            answer.shown == null -> short++
            else -> {
                pictures.add(Picture(answer, sentAt, confirmedAt))
                waitingSince = confirmedAt
            }
        }
    }

    fun summary(): String? {
        if (pictures.isEmpty()) return null
        fun List<Long>.part(tenths: Int) = sorted()[(size * tenths / 10).coerceAtMost(size - 1)]
        fun times(values: List<Long>) = "${values.part(5)} ms (fastest ${values.min()}, slowest 10% over ${values.part(9)})"
        fun speed(list: List<Picture>) = if (list.isEmpty()) "none"
            else "${list.sumOf { it.bytes } / list.size} bytes in ${list.sumOf { it.sendMs } / list.size} ms"
        val (small, large) = pictures.partition { it.bytes < 4000 }
        // Pauses while nothing changes say nothing about the possible rate.
        val rate = pictures.zipWithNext { a, b -> b.sentAt - a.sentAt }.filter { it < 1_500 }
        return "Preview: ${pictures.size} pictures, ${pictures.sumOf { it.bytes } / pictures.size} bytes on average, " +
            "${pictures.maxOf { it.bytes }} at most. $short short answers, $lost not confirmed.\n" +
            "  screenshot ${times(pictures.map { it.reply.captureMs })}\n" +
            "  scaling ${times(pictures.map { it.reply.scaleMs })}\n" +
            "  encoding ${times(pictures.map { it.reply.encodeMs })}\n" +
            "  sending ${times(pictures.map { it.sendMs })}\n" +
            "  under 4000 bytes: ${speed(small)}, above: ${speed(large)}\n" +
            "  from screenshot to watch ${times(pictures.map { it.reply.run { captureMs + scaleMs + encodeMs } + it.sendMs })}\n" +
            (if (pauses.isEmpty()) "" else "  until the next request ${times(pauses)}\n") +
            (if (rate.isEmpty()) "" else "  between pictures ${times(rate)}")
    }
}
