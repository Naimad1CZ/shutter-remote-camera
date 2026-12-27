package com.jojo.pebbleshutter

import kotlin.math.abs

// We can track one pair of opposing edges. If the frame is inset on both
// axes, keep the exact rectangle the user reviewed.
internal val Crop.canFollowBorders: Boolean
    get() = (left == 0f && right == 1f) || (top == 0f && bottom == 1f)

/**
 * Look for changes in the camera's black control panels. A live frame has no
 * review step, so require stronger evidence than the initial setup suggestion.
 * The saved rectangle remains the fallback and is never rewritten here.
 */
internal fun adaptiveCrop(width: Int, height: Int, fallback: Crop, pixel: (Int, Int) -> Int): Crop {
    if (width < 32 || height < 32 || !fallback.canFollowBorders) return fallback
    val horizontalBars = fallback.top > 0f || fallback.bottom < 1f
    val sideBars = fallback.left > 0f || fallback.right < 1f
    val rows = horizontalBars || (!sideBars && height >= width)
    val length = if (rows) height else width
    val across = if (rows) width else height
    val savedSpan = if (rows) fallback.bottom - fallback.top else fallback.right - fallback.left

    // Probe the middle and both sides first, so a normal scene line takes
    // only one or two pixel reads. Use native resolution for thin separators.
    val probes = intArrayOf(8, 3, 13, 6, 10, 1, 15, 5, 11, 2, 14, 4, 12, 7, 9)
    fun sample(line: Int, probe: Int): Int {
        val p = probe * across / 16
        return if (rows) pixel(p, line) else pixel(line, p)
    }
    fun peak(c: Int) = maxOf(c ushr 16 and 255, c ushr 8 and 255, c and 255)
    fun darkCount(line: Int): Int {
        var dark = 0
        for (probe in probes) {
            if (peak(sample(line, probe)) <= 14) dark++
        }
        return dark
    }
    // Shadows usually contain some texture even when every sample looks black.
    fun separator(line: Int): Boolean {
        val first = sample(line, probes[0])
        if (peak(first) > 14) return false
        for (i in 1 until probes.size) if (sample(line, probes[i]) != first) return false
        return true
    }
    // A thin separator can also sit against a flat grey panel. A pair of
    // black lines inside the photograph alone is insufficient evidence.
    fun greyPanel(line: Int): Boolean {
        val c = sample(line, probes[1])
        val grey = c and 255
        if (grey !in 15..128 || c and 0xffffff != grey * 0x010101) return false
        return probes.count { sample(line, it) == c } >= 9
    }

    // Reject dark or blocked views before scanning a whole black image.
    if ((3..7).count { darkCount(it * length / 10) < 8 } < 3) return fallback
    if ((3..7).none { i -> probes.any { peak(sample(i * length / 10, it)) >= 24 } }) return fallback
    val margin = maxOf(2, length / 40)
    data class Edge(val inset: Int, val panel: Boolean)
    fun edge(reverse: Boolean): Edge? {
        fun line(i: Int) = if (reverse) length - 1 - i else i
        var candidate: Edge? = null
        for (inset in length / 2 downTo margin) {
            if (!separator(line(inset - 1))) continue
            // Look for a sustained transition into scene content on the inside.
            if (darkCount(line(inset)) >= 8 || darkCount(line(inset + margin / 2)) >= 8 ||
                darkCount(line(inset + margin)) >= 8) continue
            val backing = (1..5).count { darkCount(line(inset - it * inset / 6)) >= 9 }
            if (backing >= 3) return Edge(inset, true)
            // A row of buttons can obscure most of a panel. Only use this
            // weaker edge if there's no stronger one further out.
            if (candidate == null && (greyPanel(line(inset - 2)) ||
                    (backing == 2 && separator(line(inset - 2))))) {
                candidate = Edge(inset, false)
            }
        }
        return candidate
    }
    val first = edge(false)
    val last = edge(true)
    if (first == null && last == null) return fallback
    // A single line through a scene is not a control panel. For a one-sided
    // layout also require visible scene content right up to the opposite edge.
    if (first == null || last == null) {
        if ((first ?: last)?.panel != true) return fallback
        for (offset in intArrayOf(0, margin / 2, margin)) {
            if (darkCount(if (first == null) offset else length - 1 - offset) >= 8) return fallback
        }
    }
    val start = first?.inset ?: 0
    val end = length - (last?.inset ?: 0)
    // Guard against a shadow joining a bar, or a stripe inside the scene.
    // Accept a moved frame of the saved size or a common camera aspect ratio.
    val span = end - start
    val tolerance = maxOf(2, across / 100)
    val common = floatArrayOf(1f, 5f / 4, 4f / 3, 3f / 2, 16f / 9, 2f)
    if (abs(span - savedSpan * length) > tolerance &&
        common.none { abs(span - across * it) <= tolerance }) return fallback
    val low = start.toFloat() / length
    val high = end.toFloat() / length
    return if (rows) Crop(top = low, bottom = high) else Crop(left = low, right = high)
}
