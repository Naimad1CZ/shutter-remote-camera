package com.jojo.pebbleshutter

/** Fractions of the captured image, independent of the size of the editor. */
data class Crop(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f)

/** Suggest a crop only. A black scene, controls or a protected preview can look like bars. */
fun detectCrop(width: Int, height: Int, pixel: (Int, Int) -> Int): Crop {
    if (width < 32 || height < 32) return Crop()

    fun bounds(vertical: Boolean): Pair<Float, Float> {
        val length = if (vertical) height else width
        val across = if (vertical) width else height
        val step = (across / 100).coerceAtLeast(1)
        val black = BooleanArray(length)
        val scene = BooleanArray(length)
        val barCount = IntArray(length + 1)

        // Sample along every line so even a one-pixel separator survives.
        for (line in 0 until length) {
            var samples = 0
            var dark = 0
            for (p in across / 12 until across - across / 12 step step) {
                val color = if (vertical) pixel(p, line) else pixel(line, p)
                val peak = maxOf(color ushr 16 and 255, color ushr 8 and 255, color and 255)
                if (peak <= 14) dark++
                samples++
            }
            black[line] = dark == samples
            // A dim part of the photograph can meet the bar. Look for an end to
            // black pixels, without requiring the adjacent scene to be bright.
            scene[line] = dark * 2 < samples
            // Count mostly black lines too, since the controls can contain icons and text.
            barCount[line + 1] = barCount[line] + if (dark * 5 >= samples * 3) 1 else 0
        }

        val minBar = (length / 40).coerceAtLeast(2)
        val minRun = (length / 80).coerceAtLeast(2)
        data class Edge(val bar: Int, val separator: Int)
        fun edge(reverse: Boolean): Edge {
            // Scan from the middle outwards. Record the innermost black separator
            // and the first edge backed by a mostly black control panel.
            var separator = 0
            var sceneRun = 0
            fun bars(n: Int) = if (reverse) barCount[length] - barCount[length - n] else barCount[n]
            for (inset in length / 2 downTo minBar) {
                val line = if (reverse) length - inset else inset - 1
                if (sceneRun >= minRun && barCount[line + 1] > barCount[line]) {
                    if (black[line] && separator == 0) separator = inset
                    val nearby = bars(inset) - bars(inset - minBar)
                    if (nearby * 2 > minBar && bars(inset) * 2 >= inset) return Edge(inset, separator)
                }
                sceneRun = if (scene[line]) sceneRun + 1 else 0
            }
            return Edge(0, separator)
        }

        val first = edge(false)
        val last = edge(true)
        // A matching pair of inner separators can sit inside the phone's black system
        // bars. Don't let a lone line in a scene override a well-supported edge.
        val pair = first.separator > first.bar && last.separator > last.bar &&
            first.separator + last.separator <= length / 2
        fun inset(edge: Edge, other: Edge) = when {
            pair -> edge.separator
            edge.bar > 0 -> edge.bar
            other.bar > 0 || other.separator > 0 -> edge.separator
            else -> 0
        }
        val start = inset(first, last)
        val end = length - inset(last, first)
        if (end - start < length / 3 || (start until end).count { scene[it] } * 2 < end - start) {
            return 0f to 1f
        }
        return start.toFloat() / length to end.toFloat() / length
    }

    val (left, right) = bounds(false)
    val (top, bottom) = bounds(true)
    return Crop(left, top, right, bottom)
}
