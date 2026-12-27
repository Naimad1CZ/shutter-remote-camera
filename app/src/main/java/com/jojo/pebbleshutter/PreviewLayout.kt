package com.jojo.pebbleshutter

import kotlin.math.abs

/** Dimensions of the actual camera screenshot. Rotation is the Android Surface rotation (0..3). */
internal data class PreviewLayout(val width: Int, val height: Int, val rotation: Int) {
    val title: String get() = when {
        height > width -> "Portrait"
        width > height -> "Landscape"
        else -> "Square"
    } + " · ${rotation * 90}°"
    val sizeLabel: String get() = "$width × $height"
}

internal const val LAYOUT_TOLERANCE_PERCENT = 3

/** Only user-confirmed layouts are persisted. Positions are fractions of the unscaled screenshot. */
internal data class SavedCrop(val layout: PreviewLayout, val crop: Crop, val automatic: Boolean = false) {
    fun encode(): String = listOf(layout.width, layout.height, layout.rotation,
        crop.left, crop.top, crop.right, crop.bottom).joinToString(",") + if (automatic) ",auto" else ""

    companion object {
        fun decode(value: String): SavedCrop? {
            val parts = value.split(',')
            // Older versions only asked for consent to send the rectangle shown.
            val automatic = parts.size == 8 && parts.last() == "auto"
            if (parts.size != 7 && !automatic) return null
            val layout = PreviewLayout(parts[0].toIntOrNull() ?: return null,
                parts[1].toIntOrNull() ?: return null, parts[2].toIntOrNull() ?: return null)
            if (layout.width <= 0 || layout.height <= 0 || layout.rotation !in 0..3) return null
            val (l, t, r, b) = parts.subList(3, 7).map { it.toFloatOrNull() ?: return null }
            if (!(0f <= l && l < r && r <= 1f && 0f <= t && t < b && b <= 1f)) return null
            return SavedCrop(layout, Crop(l, t, r, b), automatic)
        }
    }
}

// Changing from ROTATION_0 to ROTATION_90 maps the old top edge to the new left.
private fun Crop.rotate(turns: Int): Crop = when (turns) {
    1 -> Crop(top, 1f - right, bottom, 1f - left)
    2 -> Crop(1f - right, 1f - bottom, 1f - left, 1f - top)
    3 -> Crop(1f - bottom, left, 1f - top, right)
    else -> this
}

internal data class Framing(val crop: Crop, val automatic: Boolean = false) {
    fun forImage(width: Int, height: Int, pixel: (Int, Int) -> Int): Crop =
        if (automatic) adaptiveCrop(width, height, crop, pixel) else crop
}

internal fun PreviewLayout.resolveFraming(saved: List<SavedCrop>): Framing? {
    saved.firstOrNull { it.layout == this }?.let { return Framing(it.crop, it.automatic) }
    // Allow small changes in system bars, but don't apply an unrelated foldable screen's crop.
    // Prefer a calibration in this orientation, then the closest matching dimensions.
    var best: Framing? = null
    var bestScore = Double.POSITIVE_INFINITY
    // SharedPreferences returns an unordered set. On an exact tie prefer a fixed frame.
    val tieBreak = compareBy<SavedCrop>({ it.automatic }, { it.layout.rotation },
        { it.layout.width }, { it.layout.height })
    for ((other, crop, automatic) in saved.sortedWith(tieBreak)) {
        val turns = (rotation - other.rotation + 4) % 4
        val w = if (turns % 2 == 0) other.width else other.height
        val h = if (turns % 2 == 0) other.height else other.width
        val difference = maxOf(abs(width - w).toDouble() / w, abs(height - h).toDouble() / h)
        if (difference > LAYOUT_TOLERANCE_PERCENT / 100.0) continue
        val score = difference + if (turns == 0) 0.0 else 1.0
        if (score < bestScore) {
            bestScore = score
            best = Framing(crop.rotate(turns), automatic)
        }
    }
    return best
}

/** Clockwise sensor angle, with a dead band to prevent switching back and forth near 45°. */
internal fun deviceQuarterTurn(angle: Int, previous: Int?): Int? {
    if (angle !in 0..359) return previous
    val nearest = (angle + 45) / 90
    return if (abs(angle - nearest * 90) <= 35) nearest % 4 else previous
}

// The display may already have turned with the device. Only correct the remaining tilt.
internal fun previewTurns(displayRotation: Int, deviceTurn: Int?): Int =
    if (deviceTurn == null) 0 else (deviceTurn + displayRotation) % 4

/** Turn only the small preview, never the full-resolution screenshot or the camera photo. */
internal fun rotatePreview(pixels: IntArray, w: Int, h: Int, turns: Int): IntArray = when (turns) {
    1 -> IntArray(pixels.size) { i -> pixels[(h - 1 - i % h) * w + i / h] }
    2 -> pixels.apply { reverse() }
    3 -> IntArray(pixels.size) { i -> pixels[(i % h) * w + w - 1 - i / h] }
    else -> pixels
}
