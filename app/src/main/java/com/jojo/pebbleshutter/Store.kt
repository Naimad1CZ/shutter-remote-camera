package com.jojo.pebbleshutter

import android.content.Context
import android.content.SharedPreferences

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

    /** Almost three updates per second instead of two. */
    var previewSmooth: Boolean
        get() = prefs.getBoolean("previewSmooth", false)
        set(v) = prefs.edit().putBoolean("previewSmooth", v).apply()

    val previewRecipient: String? get() = prefs.getString("previewRecipient", null)

    val previewEnabled: Boolean
        get() = isSetUp && previewRecipient != null && prefs.getString("cropPackage", null) == cameraPackage

    private fun savedCrops(): List<SavedCrop> {
        prefs.getString("orderedPreviewLayouts", null)?.let { records ->
            return records.split(';').mapNotNull(SavedCrop::decode)
        }
        // Earlier versions stored an unordered set. Keep their display order on upgrade.
        return prefs.getStringSet("previewLayouts", null).orEmpty().mapNotNull(SavedCrop::decode)
            .sortedWith(compareBy({ it.layout.rotation }, { it.layout.width }, { it.layout.height }))
    }

    internal val previewLayouts: List<SavedCrop>
        get() = if (previewEnabled) savedCrops() else emptyList()

    internal val defaultLayout: PreviewLayout?
        get() = previewLayouts.firstOrNull()?.layout

    internal fun savePreviewCrop(
        pkg: String, recipient: String, layout: PreviewLayout, crop: Crop, automatic: Boolean = false
    ) {
        if (!isSetUp || cameraPackage != pkg) return
        // A new companion must not inherit consent for other previously calibrated layouts.
        val updated = if (recipient == previewRecipient) previewLayouts.toMutableList() else mutableListOf()
        // Replace in place so editing the default never promotes a rotation-specific layout.
        val index = updated.indexOfFirst { it.layout == layout }
        val saved = SavedCrop(layout, crop, automatic)
        if (index < 0) updated.add(saved) else updated[index] = saved
        prefs.edit().removeLegacyCrop().putString("cropPackage", pkg).putString("previewRecipient", recipient)
            .putString("orderedPreviewLayouts", updated.joinToString(";") { it.encode() }).apply()
    }

    internal fun previewFraming(layout: PreviewLayout): Framing? = cameraFraming(layout, 0)

    internal fun cameraFraming(layout: PreviewLayout, turns: Int): Framing? {
        val (width, height) = layout
        if (!previewEnabled || width <= 0 || height <= 0) return null
        if (prefs.contains("orderedPreviewLayouts") || prefs.contains("previewLayouts"))
            return layout.resolveFraming(savedCrops(), turns)
        // v0.4 and earlier only saved the aspect direction. Keep that permission unchanged.
        if (!prefs.contains("portrait") || (height >= width) != prefs.getBoolean("portrait", false)) return null
        return Framing(Crop(prefs.getFloat("left", 0f), prefs.getFloat("top", 0f),
            prefs.getFloat("right", 0f), prefs.getFloat("bottom", 0f)))
    }

    private fun SharedPreferences.Editor.removeLegacyCrop() =
        remove("previewLayouts").remove("portrait").remove("left").remove("top").remove("right").remove("bottom")

    fun forgetPreview(resetColor: Boolean = true) {
        val edit = prefs.edit().removeLegacyCrop().remove("cropPackage")
            .remove("orderedPreviewLayouts").remove("previewRecipient")
        if (resetColor) edit.remove("previewColor").remove("previewSmooth")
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
