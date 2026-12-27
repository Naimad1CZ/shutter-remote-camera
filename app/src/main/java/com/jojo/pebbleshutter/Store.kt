package com.jojo.pebbleshutter

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Rect
import kotlin.math.ceil

/** Shutter settings and confirmed preview bounds. No captured pixels are persisted. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("shutter", Context.MODE_PRIVATE)

    var cameraPackage: String?
        get() = prefs.getString("pkg", null)
        set(v) {
            // The crop and consent belong to a camera. The display preference does not.
            if (v != cameraPackage) forgetPreview(resetColor = false)
            prefs.edit().putString("pkg", v).apply()
        }

    var previewColor: Boolean
        get() = prefs.getBoolean("previewColor", true)
        set(v) = prefs.edit().putBoolean("previewColor", v).apply()

    val previewRecipient: String? get() = prefs.getString("previewRecipient", null)

    val previewEnabled: Boolean
        get() = isSetUp && previewRecipient != null && prefs.getString("cropPackage", null) == cameraPackage

    private fun savedCrops() = prefs.getStringSet("previewLayouts", null).orEmpty().mapNotNull(SavedCrop::decode)

    internal val previewLayouts: List<SavedCrop>
        get() = if (previewEnabled) savedCrops().sortedWith(
            compareBy({ it.layout.rotation }, { it.layout.width }, { it.layout.height })
        ) else emptyList()

    internal fun savePreviewCrop(pkg: String, recipient: String, layout: PreviewLayout, crop: Crop) {
        if (!isSetUp || cameraPackage != pkg) return
        // A new companion must not inherit consent for other previously calibrated layouts.
        val existing = if (previewEnabled && recipient == previewRecipient) savedCrops() else emptyList()
        val updated = existing.filterNot { it.layout == layout } + SavedCrop(layout, crop)
        prefs.edit().removeLegacyCrop().putString("cropPackage", pkg).putString("previewRecipient", recipient)
            .putStringSet("previewLayouts", updated.map { it.encode() }.toSet()).apply()
    }

    internal fun previewCrop(layout: PreviewLayout): Rect? {
        val (width, height) = layout
        if (!previewEnabled || width <= 0 || height <= 0) return null
        val crop = if (prefs.contains("previewLayouts")) {
            layout.resolveCrop(savedCrops()) ?: return null
        } else {
            // v0.4 and earlier only saved the aspect direction. Keep that permission unchanged.
            if (!prefs.contains("portrait") || (height >= width) != prefs.getBoolean("portrait", false)) return null
            Crop(prefs.getFloat("left", 0f), prefs.getFloat("top", 0f),
                prefs.getFloat("right", 0f), prefs.getFloat("bottom", 0f))
        }
        // Round outward so no part of the confirmed rectangle is trimmed.
        return Rect(
            (crop.left * width).toInt(), (crop.top * height).toInt(),
            ceil(crop.right * width).toInt(), ceil(crop.bottom * height).toInt()
        ).takeIf { !it.isEmpty && it.left >= 0 && it.top >= 0 && it.right <= width && it.bottom <= height }
    }

    private fun SharedPreferences.Editor.removeLegacyCrop() =
        remove("portrait").remove("left").remove("top").remove("right").remove("bottom")

    fun forgetPreview(resetColor: Boolean = true) {
        val edit = prefs.edit().removeLegacyCrop().remove("cropPackage")
            .remove("previewLayouts").remove("previewRecipient")
        if (resetColor) edit.remove("previewColor")
        edit.apply()
    }

    var viewId: String?
        get() = prefs.getString("viewId", null)
        set(v) = prefs.edit().putString("viewId", v).apply()

    var description: String?
        get() = prefs.getString("desc", null)
        set(v) = prefs.edit().putString("desc", v).apply()

    var tapX: Float
        get() = prefs.getFloat("x", -1f)
        set(v) = prefs.edit().putFloat("x", v).apply()

    var tapY: Float
        get() = prefs.getFloat("y", -1f)
        set(v) = prefs.edit().putFloat("y", v).apply()

    val hasTap: Boolean get() = tapX >= 0f && tapY >= 0f

    fun clear() = prefs.edit().clear().apply()

    /** True once a camera app and either a button id or a screen position are saved. */
    val isSetUp: Boolean get() = cameraPackage != null && (viewId != null || description != null || hasTap)
}
