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

private const val UNCHANGED = 7

private const val CHECK_EVERY_MS = 500L
private const val ANSWER_AFTER_MS = 2_000L
private const val CAMERA_GRACE_MS = 1_000L

/** The answer to the watch, and what it shows after drawing it if there's a new picture. */
internal class PreviewReply(
    val message: ByteArray, val shown: ShownPicture? = null, val captureMs: Long = 0, val processMs: Long = 0
) {
    val failed get() = message[1].toInt() !in intArrayOf(0, RETRY, UNCHANGED)
}

/**
 * Answer with whatever differs from [before], the picture the watch shows. As long as nothing changes, keep
 * checking without an answer, so that the watch and its radio can rest. A shutter press can cancel this.
 */
internal suspend fun previewFrame(
    context: Context, token: Byte, screen: WatchScreen, before: ShownPicture?
): PreviewReply {
    val started = SystemClock.elapsedRealtime()
    while (true) {
        val check = SystemClock.elapsedRealtime()
        val answer = nextPicture(context, token, screen, before)
        // While the phone is being turned, the camera can be missing for a moment. Leave the picture on the watch.
        val brief = before != null && check - started < CAMERA_GRACE_MS
        if (answer != null && !(brief && answer.message[1].toInt() == NO_CAMERA)) return answer
        // The watch gives up after 4 seconds, so let it know in time that the phone is still there.
        if (check - started >= ANSWER_AFTER_MS)
            return PreviewReply(byteArrayOf(token, (if (before == null) RETRY else UNCHANGED).toByte()))
        delay((check + CHECK_EVERY_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0))
    }
}

/** Capture one image. Returns null if the watch already shows it, or if the phone was turned meanwhile.
 * The watch only has room for a short message, so the exact reason for a failure goes to the log. */
private suspend fun nextPicture(
    context: Context, token: Byte, screen: WatchScreen, before: ShownPicture?
): PreviewReply? {
    fun error(status: Int, reason: String): PreviewReply {
        ShutterService.logPreview(reason)
        return PreviewReply(byteArrayOf(token, status.toByte()))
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
    val requested = SystemClock.elapsedRealtime()
    val result = withTimeoutOrNull(3000) {
        suspendCancellableCoroutine<Pair<Bitmap?, String?>> { pending ->
            service.captureCamera(pkg, window) { bitmap, reason ->
                pending.resume(bitmap to reason) { _, value, _ -> value.first?.recycle() }
            }
        }
    } ?: return error(NO_IMAGE, "the screenshot took longer than 3 s")
    // Turning the phone also changes the camera window. That's no reason to clear the picture on the watch.
    fun turned() = service.cameraWindow(pkg).let { it != null && it != window }
    if (result.first == null && turned()) return null
    val image = result.first ?: return error(when (result.second) {
        OPEN_CAMERA -> NO_CAMERA
        BUSY -> RETRY
        else -> NO_IMAGE
    }, result.second.orEmpty())
    val captured = SystemClock.elapsedRealtime()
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
            check(Rect(0, 0, w, h).contains(crop)) { "invalid frame $area" }
            val spec = PreviewCodec.frameSpec(crop.width(), crop.height(), screen, preferColor, turns)
            PreviewCodec.encode(token, scaledPixels(image, crop, spec, turns), spec, before)
        }
    } finally {
        image.recycle()
    }
    // Consent, activity and the selected companion may have changed during capture/encoding.
    if (picker.getCurrentlySelectedApp() != recipient || store.previewRecipient != recipient ||
        store.cameraFraming(layout, turns) != framing) return needSetup()
    if (turned() || previewTurns(window.rotation, service.deviceTurn) != turns) return null
    if (service.cameraWindow(pkg) != window) return error(NO_CAMERA, "the camera closed during the capture")
    if (frame == null) return null
    ShutterService.logPreview(frame.shown.spec.run { "sending $width × $height in ${if (color) "colour" else "black and white"}" })
    return PreviewReply(frame.message, frame.shown, captured - requested, SystemClock.elapsedRealtime() - captured)
}

private fun scaledPixels(image: Bitmap, crop: Rect, spec: PreviewCodec.FrameSpec, turns: Int): IntArray {
    val (width, height) = spec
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
    return rotatePreview(pixels, w, h, turns)
}
