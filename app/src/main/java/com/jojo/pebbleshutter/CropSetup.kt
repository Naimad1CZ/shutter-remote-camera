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
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlin.math.roundToInt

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
    private var resumed = false
    private var session = 0
    private var camera: String? = null
    private var expiresAt = 0L
    private data class Calibration(val image: Bitmap, val layout: PreviewLayout, val suggestion: Crop)
    private var pending: Calibration? = null
    private var dialog: Dialog? = null
    private var error: String? = null

    private var waitingForCamera = false

    fun start(pkg: String, service: ShutterService, action: SetupAction) {
        clear()
        val id = session
        camera = pkg
        waitingForCamera = true
        val started = SystemClock.elapsedRealtime()
        val deadline = started + if (action.testPhoto) 7_000 else 10_000
        expiresAt = deadline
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
                if (window == null || now - visibleSince < 1_250 || now < service.nextCaptureAt) {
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
                expiresAt = SystemClock.elapsedRealtime() + 120_000
                handler.postDelayed({ fail("Preview setup expired. Please try again.") }, 120_000)
                if (!action.testPhoto) service.signalPreviewReady()
                prepareEditor(id, bitmap, window.rotation)
            }
        }
        // Only a test photo needs an aiming countdown.
        handler.postDelayed(::checkCamera, if (action.testPhoto) 4_000L else 250L)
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
                    if (resumed) showPending() else toast("Screenshot ready. Return to Shutter Remote.")
                }
            }
        }
    }

    fun resume() {
        resumed = true
        if (waitingForCamera) {
            fail("Setup cancelled. Keep the camera open until the test or screenshot finishes.")
        } else if (camera != null && SystemClock.elapsedRealtime() >= expiresAt) {
            fail("Preview setup expired. Please try again.")
        } else {
            error?.let { toast(it) }
            error = null
            showPending()
        }
    }

    fun pause() { resumed = false }

    fun clear() {
        session++
        waitingForCamera = false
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
        screen.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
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
        val consent = hint("").apply { textSize = 13f }
        content.addView(title)
        content.addView(instruction)
        content.addView(editor, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        content.addView(consent)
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
            toast("Preview ready. Open your camera and press Down on your Pebble.")
        }

        fun showFrame(editing: Boolean) {
            editor.editing = editing
            val change = when {
                switchingApp -> "Changing Pebble apps clears the old layouts. "
                replacing -> "This replaces the saved frame for ${layout.title}. "
                else -> ""
            }
            title.text = if (editing) "Adjust the preview" else "Does the red frame fit?"
            instruction.text = if (editing)
                "Drag an edge to resize or drag inside to move. Include the whole scene." else
                "Check that the frame includes the full scene and leaves out the camera buttons. Cancel if the scene is missing."
            val automatic = !editing && suggestion.canFollowBorders
            val sharing = when {
                !automatic -> "Your watch will use this fixed area, rotated with the screen."
                suggestion == Crop() -> "The frame covers the whole screen. Auto can follow black borders when they appear."
                else -> "Auto follows clear black borders. Your watch may see more than this frame. Choose Adjust to keep a fixed area."
            }
            consent.text = if (recipient == null) "Install a supported Pebble phone app and try again."
                else "$change$sharing\n$pkg → $recipient"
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
        screen.setOnDismissListener { if (dialog === screen) clear() }
        dialog = screen
        screen.show()
    }
}
