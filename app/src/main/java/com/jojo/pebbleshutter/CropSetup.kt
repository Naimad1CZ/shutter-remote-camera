package com.jojo.pebbleshutter

import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlin.math.roundToInt

internal const val SETUP_DELAY_SECONDS = 4
private const val REVIEW_BACKGROUND_MS = 120_000L

internal enum class SetupAction(val testPhoto: Boolean, val screenshot: Boolean) {
    TEST_ONLY(true, false),
    TEST_AND_PREVIEW(true, true),
    PREVIEW_ONLY(false, true)
}

/** A single user-initiated test or calibration. Never persist the setup image. */
internal class CropSetup(
    private val activity: Activity,
    private val store: Store,
    private val onTest: (ShutterService.Result) -> Unit,
    private val onChanged: () -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val notice = CaptureNotice()
    private var resumed = false
    private var session = 0
    private var camera: String? = null
    private var expiresAt = 0L
    private data class Calibration(val image: Bitmap, val layout: PreviewLayout, val suggestion: Crop)
    private var pending: Calibration? = null
    private var dialog: Dialog? = null
    private var error: String? = null

    private var waitingForCamera = false
    private val expireReview = Runnable {
        if (!resumed && camera != null && !waitingForCamera) {
            fail("Preview setup expired. Please try again.")
        }
    }

    private fun startBackgroundExpiry() {
        handler.removeCallbacks(expireReview)
        expiresAt = SystemClock.elapsedRealtime() + REVIEW_BACKGROUND_MS
        handler.postDelayed(expireReview, REVIEW_BACKGROUND_MS)
    }

    fun start(pkg: String, service: ShutterService, action: SetupAction) {
        clear()
        val id = session
        camera = pkg
        waitingForCamera = true
        val started = SystemClock.elapsedRealtime()
        val deadline = started + if (action.testPhoto) 7_000 else 10_000
        val delayMs = SETUP_DELAY_SECONDS * 1_000L
        handler.postDelayed({ fail("Camera setup timed out. Please try again.") }, deadline - started)

        fun valid() = id == session && waitingForCamera && !resumed &&
            SystemClock.elapsedRealtime() < deadline && ShutterService.instance === service &&
            store.isSetUp && store.cameraPackage == pkg

        var lastWindow: CameraWindow? = null
        var visibleSince = 0L
        fun checkCamera() {
            if (session != id) return
            if (!valid()) return fail("Setup interrupted. Keep the saved camera open and try again.")
            if (!action.screenshot) {
                // A shutter-only test also works on Android 8–10, without a screenshot.
                clear()
                onTest(service.pressShutter())
                return
            }

            val window = service.cameraWindow(pkg)
            if (!action.testPhoto) {
                // Give a newly opened camera time to draw the viewfinder. Restart this
                // short wait if it changes orientation while the camera is opening.
                val now = SystemClock.uptimeMillis()
                if (window != lastWindow) {
                    lastWindow = window
                    visibleSince = now
                }
                if (window == null || SystemClock.elapsedRealtime() - started < delayMs ||
                    now - visibleSince < 1_250 || now < service.nextCaptureAt) {
                    handler.postDelayed(::checkCamera, 250)
                    return
                }
            }
            if (window == null) return fail(OPEN_CAMERA)
            service.captureCamera(pkg, window) { bitmap, reason ->
                if (session != id) {
                    bitmap?.recycle()
                    return@captureCamera
                }
                if (!valid() || service.cameraWindow(pkg) != window) {
                    bitmap?.recycle()
                    fail("Camera changed. Keep it open in the same position and try again.")
                    return@captureCamera
                }
                waitingForCamera = false
                handler.removeCallbacksAndMessages(null)
                // Only fire after capture completes. Otherwise the screenshot could
                // contain the shutter animation or the camera's photo review.
                if (action.testPhoto) onTest(service.pressShutter())
                if (bitmap == null) {
                    fail(reason ?: "Could not capture the camera preview.")
                    return@captureCamera
                }
                startBackgroundExpiry()
                // Signal capture immediately, before the slower pixel scan. Returning
                // during the scan must not suppress the cue or cancel the review.
                notice.show(service)
                handler.postDelayed(notice::hide, 3_500L)
                if (!action.testPhoto) service.signalPreviewReady()
                prepareEditor(id, bitmap, window.rotation)
            }
        }
        // Check window stability during the four seconds, not afterwards.
        handler.postDelayed(::checkCamera, if (action.testPhoto) delayMs else 250L)
    }

    private fun prepareEditor(id: Int, bitmap: Bitmap, rotation: Int) {
        Dispatchers.Default.asExecutor().execute {
            // Scaling first can erase a one-pixel black separator between the scene and controls.
            val layout = PreviewLayout(bitmap.width, bitmap.height, rotation)
            val suggestion = detectCrop(bitmap.width, bitmap.height, bitmap::getPixel)
            val scale = minOf(1f, 960f / maxOf(bitmap.width, bitmap.height))
            val image = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).roundToInt().coerceAtLeast(1),
                (bitmap.height * scale).roundToInt().coerceAtLeast(1), true)
            if (image !== bitmap) bitmap.recycle()
            activity.runOnUiThread {
                if (session != id) image.recycle() else {
                    pending = Calibration(image, layout, suggestion)
                    if (resumed) showPending()
                }
            }
        }
    }

    fun resume() {
        resumed = true
        notice.hide()
        handler.removeCallbacks(expireReview)
        if (waitingForCamera) {
            fail("Setup cancelled. Keep the camera open until the test or screenshot finishes.")
        } else if (expiresAt != 0L && SystemClock.elapsedRealtime() >= expiresAt) {
            fail("Preview setup expired. Please try again.")
        } else {
            expiresAt = 0L
            error?.let { toast(it) }
            error = null
            showPending()
        }
    }

    fun pause() {
        resumed = false
        if (camera != null && !waitingForCamera) startBackgroundExpiry()
    }

    fun clear() {
        session++
        notice.hide()
        waitingForCamera = false
        expiresAt = 0L
        handler.removeCallbacksAndMessages(null)
        dialog?.setOnDismissListener(null)
        dialog?.dismiss()
        dialog = null
        pending?.image?.recycle()
        pending = null
        camera = null
        error = null
    }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    private fun fail(reason: String) {
        ShutterService.log(reason)
        clear()
        if (resumed) toast(reason) else {
            error = reason
            toast("Return to Shutter Remote to check setup.")
        }
    }

    private fun showPending() {
        val (image, layout, suggestion) = pending ?: return
        val pkg = camera ?: return
        if (dialog != null) return
        if (pkg != store.cameraPackage || !store.isSetUp) {
            fail("The saved camera changed. Please try again.")
            return
        }
        val recipient = previewRecipient(activity)
        val switchingApp = store.previewEnabled && store.previewRecipient != recipient
        val replacing = !switchingApp && store.previewLayouts.any { it.layout == layout }
        val editor = CropView(activity, image, suggestion)
        val screen = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
        screen.setCanceledOnTouchOutside(false)
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            screen.window?.let { avoidSystemBars(it) }
            setBackgroundColor(Color.BLACK)
        }
        val pad = (16 * activity.resources.displayMetrics.density).roundToInt()
        fun hint(text: String) = TextView(activity).apply {
            this.text = text
            textSize = 15f
            setTextColor(Color.WHITE)
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val title = hint("").apply {
            setTextColor(0xFFFF7733.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val instruction = hint("")
        val guidance = hint("").apply { textSize = 14f }
        content.addView(title)
        content.addView(instruction)
        content.addView(editor, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        content.addView(guidance)
        val actions = LinearLayout(activity)
        fun action(text: String, enabled: Boolean = true, primary: Boolean = false, click: () -> Unit) {
            actions.addView(Button(activity).apply {
                this.text = text
                isAllCaps = false
                isEnabled = enabled
                if (enabled && primary) {
                    backgroundTintList = android.content.res.ColorStateList.valueOf(0xFFFF5500.toInt())
                    setTextColor(Color.BLACK)
                }
                setOnClickListener { click() }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        fun save(automatic: Boolean) {
            if (recipient == null || previewRecipient(activity) != recipient ||
                !store.isSetUp || pkg != store.cameraPackage) {
                fail("Camera or Pebble app changed. Please repeat setup.")
                return
            }
            store.savePreviewCrop(pkg, recipient, layout, editor.crop, automatic)
            clear()
            onChanged()
            Toast.makeText(activity, "Preview saved.", Toast.LENGTH_SHORT).show()
        }

        fun showFrame(editing: Boolean) {
            editor.editing = editing
            title.text = if (editing) "Adjust the preview" else "Does the red frame fit?"
            instruction.text = if (editing)
                "Drag an edge or corner to resize the frame. Drag inside it to move it." else
                "Check that the automatically detected frame includes exactly just the full scene"
            val automatic = !editing && suggestion.canFollowBorders
            guidance.text = buildString {
                if (recipient == null) {
                    append("No compatible Pebble app found. Install or enable it, then try again.")
                    return@buildString
                }
                when {
                    editing -> append("Your fixed frame rotates with the screen. It stays the same size if you change the photo’s aspect ratio.")
                    !automatic -> append("Tap “Looks right” to keep this fixed frame.")
                    else -> {
                        append("Tap “Looks right” to use automatic detection. ")
                        if (suggestion == Crop()) {
                            append("The app uses the whole screen unless it finds black borders around the preview.")
                        } else {
                            append("The app looks for black borders around the preview. ")
                            append("In most cases, it finds the right frame even if you change the camera’s aspect ratio.")
                        }
                    }
                }
                if (!editing) {
                    append("\n\nTap “Adjust” to set the frame manually.")
                    append("\nEither way, the frame rotates with the screen.")
                    append("\nCancel if the scene is missing.")
                }
                when {
                    switchingApp -> append("\nSaving with a different Pebble app removes all previous layouts.")
                    replacing && !editing -> append("\nSaving replaces the previous frame.")
                }
            }
            actions.removeAllViews()
            if (editing) {
                action("Back") { showFrame(false) }
                action("Full image") { editor.reset() }
                action(if (replacing) "Update" else "Save", enabled = recipient != null, primary = true) {
                    save(automatic = false)
                }
            } else {
                action("Cancel") { clear() }
                action("Adjust") { showFrame(true) }
                action("Looks right", enabled = recipient != null, primary = true) { save(automatic) }
            }
        }
        showFrame(false)
        content.addView(actions)
        screen.setContentView(content)
        screen.setOnDismissListener {
            if (dialog === screen) {
                ShutterService.log("Preview review dismissed")
                clear()
            }
        }
        dialog = screen
        screen.show()
    }
}
