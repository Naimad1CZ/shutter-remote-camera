package com.jojo.pebbleshutter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import io.rebble.pebblekit2.client.DefaultPebbleAndroidAppPicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Mirror PebbleKit's automatic first eligible companion. The user confirms this name in setup. */
internal fun previewRecipient(context: Context): String? =
    DefaultPebbleAndroidAppPicker.getInstance(context).getAllEligibleApps().firstOrNull()

private const val NEED_SETUP = 1
private const val NO_CAMERA = 2
private const val NO_IMAGE = 3
private const val SERVICE_OFF = 4
private const val UNSUPPORTED = 5
private const val RETRY = 6

/** The watch asks once for each frame. Nothing runs between requests. */
internal suspend fun previewFrame(context: Context, token: Byte, displayColor: Boolean): ByteArray {
    fun error(status: Int) = byteArrayOf(token, status.toByte())
    if (Build.VERSION.SDK_INT < 30) return error(UNSUPPORTED)
    val service = ShutterService.instance ?: return error(SERVICE_OFF)
    val store = Store(context)
    val pkg = store.cameraPackage ?: return error(NEED_SETUP)
    val recipient = store.previewRecipient ?: return error(NEED_SETUP)
    val picker = DefaultPebbleAndroidAppPicker.getInstance(context)
    if (!store.previewEnabled || picker.getCurrentlySelectedApp() != recipient) return error(NEED_SETUP)
    val window = service.cameraWindow(pkg) ?: return error(NO_CAMERA)
    val result = withTimeoutOrNull(3000) {
        suspendCancellableCoroutine<Pair<Bitmap?, String?>> { pending ->
            service.captureCamera(pkg) { bitmap, reason ->
                pending.resume(bitmap to reason) { _, value, _ -> value.first?.recycle() }
            }
        }
    } ?: return error(NO_IMAGE)
    val image = result.first ?: return error(when (result.second) {
        OPEN_CAMERA -> NO_CAMERA
        BUSY -> RETRY
        else -> NO_IMAGE
    })
    val width = image.width
    val height = image.height
    val crop = store.previewCrop(width, height)
    val frame = try {
        if (crop == null) return error(NEED_SETUP)
        val spec = PreviewCodec.frameSpec(crop.width(), crop.height(), displayColor, store.previewColor)
        withContext(Dispatchers.Default) { encodeFrame(image, crop, spec, token) }
    } finally {
        image.recycle()
    }
    // Consent, activity and the selected companion may have changed during capture/encoding.
    if (picker.getCurrentlySelectedApp() != recipient || store.previewRecipient != recipient ||
        store.previewCrop(width, height) != crop) return error(NEED_SETUP)
    if (service.cameraWindow(pkg) != window) return error(NO_CAMERA)
    return frame
}

private fun encodeFrame(image: Bitmap, crop: Rect, spec: PreviewCodec.FrameSpec, token: Byte): ByteArray {
    val (width, height, color) = spec
    val scaled = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val pixels = IntArray(width * height)
    try {
        Canvas(scaled).drawBitmap(image, crop, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
        scaled.getPixels(pixels, 0, width, 0, 0, width, height)
    } finally {
        scaled.recycle()
    }
    return PreviewCodec.encode(token, pixels, width, height, color)
}
