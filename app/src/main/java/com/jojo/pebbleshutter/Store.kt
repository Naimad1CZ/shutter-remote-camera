package com.jojo.pebbleshutter

import android.content.Context
import android.graphics.Rect
import kotlin.math.ceil

/** Shutter settings and confirmed preview bounds. No captured pixels are persisted. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("shutter", Context.MODE_PRIVATE)

    var cameraPackage: String?
        get() = prefs.getString("pkg", null)
        set(v) {
            if (v != cameraPackage) forgetPreview()
            prefs.edit().putString("pkg", v).apply()
        }

    var previewColor: Boolean
        get() = prefs.getBoolean("previewColor", false)
        set(v) = prefs.edit().putBoolean("previewColor", v).apply()

    val previewRecipient: String? get() = prefs.getString("previewRecipient", null)

    val previewEnabled: Boolean
        get() = isSetUp && previewRecipient != null && prefs.getString("cropPackage", null) == cameraPackage

    fun savePreviewCrop(pkg: String, recipient: String, portrait: Boolean, crop: Crop) {
        if (!isSetUp || cameraPackage != pkg) return
        prefs.edit().putString("cropPackage", pkg).putString("previewRecipient", recipient)
            .putBoolean("portrait", portrait)
            .putFloat("left", crop.left).putFloat("top", crop.top)
            .putFloat("right", crop.right).putFloat("bottom", crop.bottom).apply()
    }

    fun previewCrop(width: Int, height: Int): Rect? {
        if (!previewEnabled || width <= 0 || height <= 0 ||
            (height >= width) != prefs.getBoolean("portrait", false)) return null
        // Round outward so no part of the confirmed rectangle is trimmed.
        return Rect(
            (prefs.getFloat("left", 0f) * width).toInt(),
            (prefs.getFloat("top", 0f) * height).toInt(),
            ceil(prefs.getFloat("right", 0f) * width).toInt(),
            ceil(prefs.getFloat("bottom", 0f) * height).toInt()
        ).takeIf { !it.isEmpty && it.left >= 0 && it.top >= 0 && it.right <= width && it.bottom <= height }
    }

    fun forgetPreview() {
        prefs.edit().remove("cropPackage").remove("portrait").remove("previewColor").remove("previewRecipient")
            .remove("left").remove("top").remove("right").remove("bottom").apply()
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
