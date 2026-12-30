package com.jojo.pebbleshutter

import kotlin.math.abs

// We can track one pair of opposing edges. If the frame is inset on both
// axes, keep the exact rectangle the user reviewed.
internal val Crop.canFollowBorders: Boolean
    get() = (left == 0f && right == 1f) || (top == 0f && bottom == 1f)

/**
 * Look for changes in the camera's black control panels. A live frame has no
 * review step, so require stronger evidence than the initial setup suggestion.
 * Returns null if the borders are unclear. The [saved] rectangle is never rewritten here.
 */
internal fun adaptiveCrop(width: Int, height: Int, saved: Crop, pixel: (Int, Int) -> Int): Crop? {
    if (width < 32 || height < 32 || !saved.canFollowBorders) return null
    val horizontalBars = saved.top > 0f || saved.bottom < 1f
    val sideBars = saved.left > 0f || saved.right < 1f
    val rows = horizontalBars || (!sideBars && height >= width)
    val length = if (rows) height else width
    val across = if (rows) width else height
    val savedSpan = if (rows) saved.bottom - saved.top else saved.right - saved.left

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
    // The exact black of a panel, or null. Shadows usually contain some texture even when every sample looks
    // black. A round shutter button can cover the middle of a panel's first lines.
    fun separator(line: Int): Int? {
        val left = sample(line, 3)
        val right = sample(line, 13)
        val color = if (left == right) left else sample(line, 1).takeIf { it == left || it == right } ?: return null
        if (peak(color) > 14) return null
        return color.takeIf { probes.count { sample(line, it) == color } >= 11 }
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
    if ((3..7).count { darkCount(it * length / 10) < 8 } < 3) return null
    if ((3..7).none { i -> probes.any { peak(sample(i * length / 10, it)) >= 24 } }) return null
    val margin = maxOf(2, length / 40)
    data class Edge(val inset: Int, val panel: Boolean)
    fun edge(reverse: Boolean): Edge? {
        fun line(i: Int) = if (reverse) length - 1 - i else i
        var candidate: Edge? = null
        for (inset in length / 2 downTo margin) {
            val panel = separator(line(inset - 1)) ?: continue
            // Look for a sustained transition into scene content on the inside. It can be almost black too,
            // but it won't have the exact colour of the panel.
            fun panelCount(line: Int) = probes.count { sample(line, it) == panel }
            if (panelCount(line(inset)) >= 8 || panelCount(line(inset + margin / 2)) >= 8 ||
                panelCount(line(inset + margin)) >= 8) continue
            val backing = (1..5).count { darkCount(line(inset - it * inset / 6)) >= 9 }
            if (backing >= 3) return Edge(inset, true)
            // A row of buttons can obscure most of a panel. Only use this
            // weaker edge if there's no stronger one further out.
            if (candidate == null && (greyPanel(line(inset - 2)) ||
                    (backing == 2 && separator(line(inset - 2)) != null))) {
                candidate = Edge(inset, false)
            }
        }
        return candidate
    }
    val first = edge(false)
    val last = edge(true)
    if (first == null && last == null) return null
    // A single line through a scene is not a control panel. For a one-sided
    // layout also require visible scene content right up to the opposite edge.
    if (first == null || last == null) {
        if ((first ?: last)?.panel != true) return null
        for (offset in intArrayOf(0, margin / 2, margin)) {
            if (darkCount(if (first == null) offset else length - 1 - offset) >= 8) return null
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
        common.none { abs(span - across * it) <= tolerance }) return null
    val low = start.toFloat() / length
    val high = end.toFloat() / length
    return if (rows) Crop(top = low, bottom = high) else Crop(left = low, right = high)
}

/**
 * Auto for a live preview. A dark area at the edge of the scene can hide the borders for a while.
 * Hold the last frame that was found, instead of jumping back to the saved one and cutting off the scene.
 */
internal class LiveFraming {
    private var source: Pair<PreviewLayout, Framing>? = null
    private var previous: Crop? = null
    private var held: Crop? = null
    private var usedAt = 0L

    @Synchronized
    fun area(layout: PreviewLayout, framing: Framing, now: Long, pixel: (Int, Int) -> Int): Crop {
        // The camera may have a different aspect ratio by the next time it's used.
        if (source != layout to framing || now - usedAt > HOLD_MS) {
            previous = null
            held = null
        }
        source = layout to framing
        usedAt = now
        val found = framing.detect(layout.width, layout.height, pixel)
        // Two images in a row must agree, so a single misread image can't stick.
        if (found != null && previous?.isNear(found) == true) held = found
        previous = found
        return found ?: held ?: framing.crop
    }

    private fun Crop.isNear(other: Crop) = abs(left - other.left) < 0.01f && abs(top - other.top) < 0.01f &&
        abs(right - other.right) < 0.01f && abs(bottom - other.bottom) < 0.01f

    private companion object { const val HOLD_MS = 30_000L }
}
