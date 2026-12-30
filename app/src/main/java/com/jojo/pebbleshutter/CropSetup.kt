package com.jojo.pebbleshutter

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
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
internal const val PREVIEW_TEST_SECONDS = 12
private const val REVIEW_BACKGROUND_MS = 120_000L

internal enum class SetupAction(
    val testPhoto: Boolean,
    val screenshot: Boolean,
    val delaySeconds: Int = SETUP_DELAY_SECONDS
) {
    TEST_ONLY(true, false),
    TEST_AND_PREVIEW(true, true),
    PREVIEW_ONLY(false, true),
    TEST_PREVIEW(false, true, PREVIEW_TEST_SECONDS),
    LAYOUT(false, true, PREVIEW_TEST_SECONDS)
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
    private data class Calibration(
        val image: Bitmap,
        val layout: PreviewLayout,
        val suggestion: Crop,
        val action: SetupAction,
        val tested: Framing?
    )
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
        val delayMs = action.delaySeconds * 1_000L
        val deadline = started + delayMs + if (action.testPhoto) 3_000L else 6_000L
        handler.postDelayed({ fail("Camera setup timed out. Please try again.") }, deadline - started)

        // Returning to the app ends the session. Don't also check that it's in the background,
        // because the camera can take a moment to replace it.
        fun valid() = id == session && waitingForCamera &&
            SystemClock.elapsedRealtime() < deadline && ShutterService.instance === service &&
            store.isSetUp && store.cameraPackage == pkg &&
            (action != SetupAction.TEST_PREVIEW || store.previewEnabled)

        // Get a sensor reading before the screenshot even if the camera locks the
        // display in portrait. The service stops listening after a short idle period.
        fun trackRotation() {
            if (!valid()) return
            service.trackOrientation()
            handler.postDelayed(::trackRotation, 2_000L)
        }
        if (action.screenshot) handler.postDelayed(::trackRotation, delayMs - 1_500L)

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
            val turns = previewTurns(window.rotation, service.deviceTurn)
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
                prepareEditor(id, bitmap, window.rotation, turns, action)
            }
        }
        // The stability check runs during the countdown.
        handler.postDelayed(::checkCamera, if (action.testPhoto) delayMs else 250L)
    }

    private fun prepareEditor(id: Int, bitmap: Bitmap, rotation: Int, turns: Int, action: SetupAction) {
        val raw = PreviewLayout(bitmap.width, bitmap.height, rotation)
        val tested = if (action == SetupAction.TEST_PREVIEW) store.cameraFraming(raw, turns) else null
        Dispatchers.Default.asExecutor().execute {
            // Test the same crop as a live watch request, including Auto's fallback.
            // The setup detector is only a suggestion when there is no frame to test.
            val area = tested?.forImage(raw.width, raw.height, bitmap::getPixel)
                ?: detectCrop(raw.width, raw.height, bitmap::getPixel)
            ShutterService.log("Preview setup: " + describeScreen(raw.width, raw.height, area, bitmap::getPixel))
            val scale = minOf(1f, 960f / maxOf(bitmap.width, bitmap.height))
            val scaled = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).roundToInt().coerceAtLeast(1),
                (bitmap.height * scale).roundToInt().coerceAtLeast(1), true)
            if (scaled !== bitmap) bitmap.recycle()
            val image = if (turns == 0) scaled else {
                val matrix = Matrix().apply { setRotate(turns * 90f) }
                Bitmap.createBitmap(scaled, 0, 0, scaled.width, scaled.height, matrix, false)
                    .also { if (it !== scaled) scaled.recycle() }
            }
            activity.runOnUiThread {
                if (session != id) image.recycle() else {
                    pending = Calibration(image, raw.upright(turns), area.turned(turns), action, tested)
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
        val (image, layout, suggestion, setupAction, tested) = pending ?: return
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
        var closeEditor = {}
        val screen = object : Dialog(activity, android.R.style.Theme_Material_NoActionBar) {
            // Back in the editor must not throw away the screenshot along with the edits.
            // Unlike an activity, a dialog still gets this call for the Back gesture.
            @SuppressLint("GestureBackNavigation")
            @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
            override fun onBackPressed() = if (editor.editing) closeEditor() else super.onBackPressed()
        }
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

        var testing = setupAction == SetupAction.TEST_PREVIEW
        var showContext = false
        fun showFrame(editing: Boolean) {
            editor.editing = editing
            editor.previewOnly = testing && tested != null && !showContext && !editing
            actions.removeAllViews()
            if (testing && !editing) {
                title.text = activity.getString(R.string.preview_test_title, layout.title)
                instruction.text = when {
                    tested == null -> "No saved layout fits this screen. The red frame is a suggestion."
                    showContext -> "The red frame shows which part of the screen your Pebble would display."
                    else -> "Check that the whole scene is visible and upright."
                }
                val canAdjust = recipient != null && !switchingApp
                guidance.text = when {
                    tested == null -> "You can set up a layout using this screenshot."
                    showContext && canAdjust -> "Tap “Adjust” to set a manual frame for this rotation."
                    showContext -> "Your saved layouts haven’t changed."
                    else -> "This shows the framing. Colours and detail depend on your Pebble."
                }
                action("Done", primary = true) { clear() }
                if (tested != null) {
                    action(if (showContext) "Preview" else "Show frame") {
                        showContext = !showContext
                        showFrame(false)
                    }
                    if (canAdjust) action("Adjust") { showFrame(true) }
                } else {
                    action("Set up") {
                        testing = false
                        showFrame(false)
                    }
                }
                return
            }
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
                    editing -> append("A manual frame rotates with your phone. If the preview changes shape, for example when you change the aspect ratio, you’ll need to adjust the frame again.")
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
                    append("\nEither way, the frame rotates with your phone.")
                    append("\nCancel if the scene is missing.")
                }
                when {
                    switchingApp -> append("\nSaving with a different Pebble app removes all previous layouts.")
                    replacing -> append("\nSaving replaces the previous frame for ${layout.title}.")
                    store.previewLayouts.isNotEmpty() -> append("\nSaving adds a separate layout for ${layout.title}.")
                }
            }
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
        closeEditor = { showFrame(false) }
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
