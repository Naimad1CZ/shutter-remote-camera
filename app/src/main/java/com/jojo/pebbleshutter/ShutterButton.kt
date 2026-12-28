package com.jojo.pebbleshutter

import kotlin.math.abs

/** Words that name the shutter button (includes Russian and Chinese labels). */
internal val SHUTTER_WORDS = listOf(
    "shutter", "capture", "take_photo", "takephoto", "take photo", "take_picture", "take picture", "shoot",
    "photo_button", "затвор", "снимок", "снять", "съёмк", "съемк", "фото", "拍照", "快门"
)

private val OTHER_BUTTONS = listOf(
    "switch", "flip", "mode", "gallery", "thumbnail", "setting", "option", "flash", "timer", "zoom", "lens"
)

/** A button pressed in the camera while the app waits for the shutter. Positions are screen pixels. */
internal data class CameraTap(
    val pkg: String, val id: String?, val label: String?,
    val left: Int, val top: Int, val right: Int, val bottom: Int
) {
    val x: Float get() = (left + right) / 2f
    val y: Float get() = (top + bottom) / 2f

    /**
     * Cameras name their buttons in English internally, even if the label is translated. If the name says
     * nothing, go by the place: a large button in the middle of one end of the screen. The buttons for
     * switching cameras and opening the gallery are next to it.
     */
    fun looksLikeShutter(windowWidth: Int, windowHeight: Int, density: Float): Boolean {
        val name = id?.substringAfter(":id/")?.lowercase().orEmpty()
        if (OTHER_BUTTONS.any(name::contains)) return false
        if (SHUTTER_WORDS.any(name::contains)) return true
        // A label like "Last photo taken" can contain the same words, so use labels only to rule buttons out.
        if (OTHER_BUTTONS.any(label?.lowercase().orEmpty()::contains)) return false
        if (minOf(right - left, bottom - top) < 56 * density) return false
        val portrait = windowHeight >= windowWidth
        val across = if (portrait) x / windowWidth else y / windowHeight
        val along = if (portrait) y / windowHeight else x / windowWidth
        return abs(across - 0.5f) < 0.06f && (along > 0.65f || (!portrait && along < 0.35f))
    }
}
