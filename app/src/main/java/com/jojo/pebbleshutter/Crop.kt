package com.jojo.pebbleshutter

import kotlin.math.abs

/** Fractions of the captured image, independent of the size of the editor. */
data class Crop(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f)

// Phone cameras offer these shapes, apart from pictures that fill the screen.
private val CAMERA_SHAPES = floatArrayOf(1f, 4f / 3, 16f / 9)

/** Whether the area has the shape of a camera picture that reaches from one side of the screen to the other. */
internal fun Crop.isCameraShape(width: Int, height: Int): Boolean {
    val long = maxOf((right - left) * width, (bottom - top) * height)
    val short = minOf((right - left) * width, (bottom - top) * height)
    return canFollowBorders && CAMERA_SHAPES.any { abs(long - short * it) <= maxOf(2f, short / 100) }
}

/** Suggest a crop only. A black scene, controls or a protected preview can look like bars. */
fun detectCrop(width: Int, height: Int, pixel: (Int, Int) -> Int): Crop {
    if (width < 32 || height < 32) return Crop()
    fun nearBlack(color: Int) = maxOf(color ushr 16 and 255, color ushr 8 and 255, color and 255) <= 14
    // The camera fills its panels with one exact colour, but even a very dark scene has some noise. So look for
    // that colour first. Anything close to black is the fallback, for cameras with uneven panels.
    val panel = panelColor(width, height, pixel, ::nearBlack)
    val exact = panel?.let { detectBars(width, height) { x, y -> pixel(x, y) == it } }
    if (exact != null && exact.isCameraShape(width, height)) return exact
    val rough = detectBars(width, height) { x, y -> nearBlack(pixel(x, y)) }
    if (rough.isCameraShape(width, height)) return rough
    return (exact?.let { completeShape(width, height, it, pixel, ::nearBlack) })
        ?: completeShape(width, height, rough, pixel, ::nearBlack) ?: rough
}

/** The most common colour of lines that are black from side to side. */
private fun panelColor(width: Int, height: Int, pixel: (Int, Int) -> Int, nearBlack: (Int) -> Boolean): Int? {
    val rows = height >= width
    val across = if (rows) width else height
    val counts = HashMap<Int, Int>()
    for (line in 0 until (if (rows) height else width)) {
        fun at(i: Int) = (across * i / 24).let { if (rows) pixel(it, line) else pixel(line, it) }
        val color = at(1)
        if (nearBlack(color) && (2..23).all { at(it) == color }) counts.merge(color, 1, Int::plus)
    }
    return counts.maxByOrNull { it.value }?.key
}

/** Correct a frame with an unusual shape. Something black in the scene probably looks like a panel or hides an edge. */
private fun completeShape(
    width: Int, height: Int, found: Crop, pixel: (Int, Int) -> Int, nearBlack: (Int) -> Boolean
): Crop? {
    val rows = height >= width
    val length = if (rows) height else width
    val across = if (rows) width else height
    if (rows && (found.left > 0f || found.right < 1f) || !rows && (found.top > 0f || found.bottom < 1f)) return null
    val start = ((if (rows) found.top else found.left) * length).toInt()
    val end = ((if (rows) found.bottom else found.right) * length).toInt()
    if (start == 0 && end == length) return null
    fun frame(low: Int, high: Int) = (low.toFloat() / length to high.toFloat() / length)
        .let { (a, b) -> if (rows) Crop(top = a, bottom = b) else Crop(left = a, right = b) }
    // How far the visible part of the scene reaches. Buttons and text in the panels cover less than half a line.
    fun scene(line: Int) = (1..23).count {
        val p = across * it / 24
        !nearBlack(if (rows) pixel(p, line) else pixel(line, p))
    } > 11
    val visible = (0 until length).filter(::scene)
    if (visible.isEmpty()) return null
    frame(visible.first(), visible.last() + 1).takeIf { it.isCameraShape(width, height) }?.let { return it }
    // If only one edge was found, continue from there to the next shape that contains the visible scene.
    if (start > 0 && end < length) return null
    for (shape in CAMERA_SHAPES) {
        val size = (across * shape + 0.5f).toInt()
        val low = if (start > 0) start else end - size
        val high = low + size
        val tolerance = across / 50
        if (low < 0 || high > length || visible.first() < low - tolerance || visible.last() >= high + tolerance) continue
        return frame(low, high)
    }
    return null
}

/** For the log: the frame, and how much of the screen is black from one end to the other, without the picture itself. */
internal fun describeScreen(width: Int, height: Int, crop: Crop, pixel: (Int, Int) -> Int): String {
    val rows = height >= width
    val length = if (rows) height else width
    val across = if (rows) width else height
    // One digit for each of 60 lines: 0 means nothing is black, 9 everything
    val black = (0 until 60).joinToString("") { part ->
        val line = length * (2 * part + 1) / 120
        val dark = (0 until 27).count {
            val p = across * (2 * it + 1) / 54
            val color = if (rows) pixel(p, line) else pixel(line, p)
            maxOf(color ushr 16 and 255, color ushr 8 and 255, color and 255) <= 14
        }
        (dark / 3).toString()
    }
    fun at(part: Float, size: Int) = (part * size + 0.5f).toInt()
    return "$width × $height, frame ${at(crop.left, width)}–${at(crop.right, width)} × " +
        "${at(crop.top, height)}–${at(crop.bottom, height)}, black $black"
}

private fun detectBars(width: Int, height: Int, isBar: (Int, Int) -> Boolean): Crop {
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
                if (if (vertical) isBar(p, line) else isBar(line, p)) dark++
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
