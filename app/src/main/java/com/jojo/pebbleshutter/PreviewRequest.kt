package com.jojo.pebbleshutter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import io.rebble.pebblekit2.client.DefaultPebbleAndroidAppPicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.ceil

/** Match PebbleKit's first eligible companion and bind the saved layout to that recipient. */
internal fun previewRecipient(context: Context): String? =
    DefaultPebbleAndroidAppPicker.getInstance(context).getAllEligibleApps().firstOrNull()

private const val NEED_SETUP = 1
private const val NO_CAMERA = 2
private const val NO_IMAGE = 3
private const val SERVICE_OFF = 4
private const val UNSUPPORTED = 5
private const val RETRY = 6

/** Capture one image per request. A shutter press can cancel the wait for the next screenshot.
 * The watch only has room for a short message, so the exact reason for a failure goes to the log. */
internal suspend fun previewFrame(context: Context, token: Byte, displayColor: Boolean): ByteArray {
    fun error(status: Int, reason: String): ByteArray {
        ShutterService.logPreview(reason)
        return byteArrayOf(token, status.toByte())
    }
    fun needSetup() = error(NEED_SETUP, "not set up for this camera and Pebble app")
    if (Build.VERSION.SDK_INT < 30) return error(UNSUPPORTED, "needs Android 11 or later")
    val service = ShutterService.instance ?: return error(SERVICE_OFF, "the service is off")
    val store = Store(context)
    val pkg = store.cameraPackage ?: return needSetup()
    val recipient = store.previewRecipient ?: return needSetup()
    val picker = DefaultPebbleAndroidAppPicker.getInstance(context)
    if (!store.previewEnabled || picker.getCurrentlySelectedApp() != recipient) return needSetup()
    val wait = service.nextCaptureAt - SystemClock.uptimeMillis()
    if (wait > 0) {
        delay(wait)
        if (!store.previewEnabled || store.previewRecipient != recipient ||
            picker.getCurrentlySelectedApp() != recipient) return needSetup()
    }
    val window = service.cameraWindow(pkg) ?: return error(NO_CAMERA,
        "waiting for $pkg, on screen now: ${service.rootInActiveWindow?.packageName ?: "nothing visible"}")
    service.trackOrientation()
    val result = withTimeoutOrNull(3000) {
        suspendCancellableCoroutine<Pair<Bitmap?, String?>> { pending ->
            service.captureCamera(pkg, window) { bitmap, reason ->
                pending.resume(bitmap to reason) { _, value, _ -> value.first?.recycle() }
            }
        }
    } ?: return error(NO_IMAGE, "the screenshot took longer than 3 s")
    val image = result.first ?: return error(when (result.second) {
        OPEN_CAMERA -> NO_CAMERA
        BUSY -> RETRY
        else -> NO_IMAGE
    }, result.second.orEmpty())
    val layout = PreviewLayout(image.width, image.height, window.rotation)
    val turns = previewTurns(window.rotation, service.deviceTurn)
    val framing = store.cameraFraming(layout, turns)
    val frame = try {
        if (framing == null) return error(NEED_SETUP, "no saved layout fits ${layout.upright(turns).run { "$title, $sizeLabel" }}")
        val preferColor = store.previewColor
        withContext(Dispatchers.Default) {
            val (w, h) = layout
            val area = service.liveFraming.area(layout, framing, SystemClock.elapsedRealtime(), image::getPixel)
            // Round outward so the complete viewfinder stays visible.
            val crop = Rect((area.left * w).toInt(), (area.top * h).toInt(),
                ceil(area.right * w).toInt(), ceil(area.bottom * h).toInt())
            if (crop.isEmpty || crop.left < 0 || crop.top < 0 || crop.right > w || crop.bottom > h)
                return@withContext needSetup()
            val spec = PreviewCodec.frameSpec(crop.width(), crop.height(), displayColor, preferColor, turns)
            encodeFrame(image, crop, spec, token, turns)
        }
    } finally {
        image.recycle()
    }
    // Consent, activity and the selected companion may have changed during capture/encoding.
    if (picker.getCurrentlySelectedApp() != recipient || store.previewRecipient != recipient ||
        store.cameraFraming(layout, turns) != framing) return needSetup()
    if (service.cameraWindow(pkg) != window) return error(NO_CAMERA, "the camera closed or rotated during the capture")
    if (previewTurns(window.rotation, service.deviceTurn) != turns) return error(RETRY, "the phone rotated during the capture")
    if (frame[1].toInt() == 0) ShutterService.logPreview(
        "sending ${frame[3].toInt() and 255} × ${frame[4].toInt() and 255} in ${if (frame[2].toInt() and 1 != 0) "colour" else "black and white"}")
    return frame
}

private fun encodeFrame(image: Bitmap, crop: Rect, spec: PreviewCodec.FrameSpec, token: Byte, turns: Int): ByteArray {
    val (width, height, color) = spec
    val w = if (turns % 2 == 0) width else height
    val h = if (turns % 2 == 0) height else width
    val scaled = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val pixels = IntArray(width * height)
    // One big step would read only a few of the source pixels and turn fine detail into noise.
    // Halve the image until it's less than twice the final size, so that every pixel counts.
    var source = image
    var area = crop
    try {
        while (area.width() >= 2 * w && area.height() >= 2 * h) {
            val half = Rect(0, 0, area.width() / 2, area.height() / 2)
            val next = Bitmap.createBitmap(half.width(), half.height(), Bitmap.Config.ARGB_8888)
            Canvas(next).drawBitmap(source, area, half, Paint(Paint.FILTER_BITMAP_FLAG))
            if (source !== image) source.recycle()
            source = next
            area = half
        }
        Canvas(scaled).drawBitmap(source, area, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
    } finally {
        if (source !== image) source.recycle()
        scaled.recycle()
    }
    return PreviewCodec.encode(token, rotatePreview(pixels, w, h, turns), width, height, color)
}
