package com.jojo.pebbleshutter

import kotlin.math.abs

/** Screenshot dimensions and orientation in Android Surface rotation units (0..3). */
internal data class PreviewLayout(val width: Int, val height: Int, val rotation: Int) {
    val title: String get() = when {
        height > width -> "Portrait"
        width > height -> "Landscape"
        else -> "Square"
    } + " · ${rotation * 90}°"
    val sizeLabel: String get() = "$width × $height"
}

// A clockwise image turn corresponds to a decrease in Android's display rotation.
// For example, a camera locked at 0° needs one clockwise turn when held at 270°.
internal fun PreviewLayout.upright(turns: Int): PreviewLayout {
    val target = Math.floorMod(rotation - turns, 4)
    if (target == rotation) return this
    return if (turns % 2 == 0) PreviewLayout(width, height, target)
        else PreviewLayout(height, width, target)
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

/** Turn the normalized rectangle clockwise with the image. Negative turns undo the rotation. */
internal fun Crop.turned(turns: Int): Crop = when (Math.floorMod(turns, 4)) {
    1 -> Crop(1f - bottom, left, 1f - top, right)
    2 -> Crop(1f - right, 1f - bottom, 1f - left, 1f - top)
    3 -> Crop(top, 1f - right, bottom, 1f - left)
    else -> this
}

internal data class Framing(val crop: Crop, val automatic: Boolean = false) {
    /** The borders in this image, or null if they are unclear or this is a Manual frame. */
    fun detect(width: Int, height: Int, pixel: (Int, Int) -> Int): Crop? =
        if (automatic) adaptiveCrop(width, height, crop, pixel) else null

    fun forImage(width: Int, height: Int, pixel: (Int, Int) -> Int): Crop = detect(width, height, pixel) ?: crop
}

/** Select using the phone's orientation, but scan and crop the original screenshot. */
internal fun PreviewLayout.resolveFraming(saved: List<SavedCrop>, turns: Int = 0): Framing? {
    val target = upright(turns)
    var closest: SavedCrop? = null
    var bestDifference = Double.POSITIVE_INFINITY
    var fallback: SavedCrop? = null
    for (entry in saved) {
        val other = entry.layout
        if (other == target) {
            closest = entry
            break
        }
        // Allow small changes in system bars, but don't apply a different foldable screen's crop.
        val aligned = other.upright(other.rotation - target.rotation)
        val difference = maxOf(abs(target.width - aligned.width).toDouble() / aligned.width,
            abs(target.height - aligned.height).toDouble() / aligned.height)
        if (difference > LAYOUT_TOLERANCE_PERCENT / 100.0) continue
        if (other.rotation != target.rotation) {
            // Entries are in save order. Added rotations only override their own orientation.
            if (fallback == null) fallback = entry
        } else if (difference < bestDifference ||
            (difference == bestDifference && closest?.automatic == true && !entry.automatic)) {
            bestDifference = difference
            closest = entry
        }
    }
    val match = closest ?: fallback ?: return null
    // Compose the layout and sensor rotations, avoiding a round trip through upright pixels.
    return Framing(match.crop.turned(match.layout.rotation - rotation), match.automatic)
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
