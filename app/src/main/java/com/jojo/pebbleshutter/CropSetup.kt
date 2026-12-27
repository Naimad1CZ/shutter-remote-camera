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

/** A single, explicitly requested setup screenshot. Never put it in saved state, files or Recents. */
class CropSetup(private val activity: Activity, private val store: Store, private val onChanged: () -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private var resumed = false
    private var session = 0
    private var camera: String? = null
    private var expiresAt = 0L
    private data class Calibration(val image: Bitmap, val layout: PreviewLayout, val suggestion: Crop)
    private var pending: Calibration? = null
    private var dialog: Dialog? = null
    private var error: String? = null

    fun start(pkg: String) {
        clear()
        val id = session
        camera = pkg
        val started = SystemClock.elapsedRealtime()
        expiresAt = started + 124_000
        handler.postDelayed({ fail("Preview setup expired. Please try again.") }, 124_000)
        handler.postDelayed({
            if (SystemClock.elapsedRealtime() - started > 10_000) {
                fail("Preview setup was interrupted. Please try again.")
                return@postDelayed
            }
            val service = ShutterService.instance
            if (service == null || !store.isSetUp || store.cameraPackage != pkg) {
                fail("Check the service and saved camera, then try again.")
                return@postDelayed
            }
            val window = service.cameraWindow(pkg)
            if (window == null) {
                fail(OPEN_CAMERA)
                return@postDelayed
            }
            service.captureCamera(pkg, window) { bitmap, reason ->
                if (session != id) {
                    bitmap?.recycle()
                    return@captureCamera
                }
                if (bitmap == null) {
                    fail(reason ?: "Could not capture the camera preview.")
                    return@captureCamera
                }
                Dispatchers.Default.asExecutor().execute {
                    // Scaling first can erase a one-pixel black separator between the scene and controls.
                    val layout = PreviewLayout(bitmap.width, bitmap.height, window.rotation)
                    val suggestion = detectCrop(bitmap.width, bitmap.height, bitmap::getPixel)
                    val scale = minOf(1f, 960f / maxOf(bitmap.width, bitmap.height))
                    val image = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).roundToInt().coerceAtLeast(1),
                        (bitmap.height * scale).roundToInt().coerceAtLeast(1), true)
                    if (image !== bitmap) bitmap.recycle()
                    activity.runOnUiThread {
                        if (session != id) image.recycle() else {
                            pending = Calibration(image, layout, suggestion)
                            if (resumed) showPending() else toast("Return to Shutter Remote to check the red rectangle.")
                        }
                    }
                }
            }
        }, 4_000)
    }

    fun resume() {
        resumed = true
        if (camera != null && SystemClock.elapsedRealtime() >= expiresAt) {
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
            toast("Return to Shutter Remote to retry preview setup.")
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
        content.addView(hint("Drag the red edges around the full viewfinder. Cancel if the scene is missing."))
        content.addView(editor, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        content.addView(hint(if (recipient == null) "Install a supported Pebble phone app and repeat setup to enable preview."
            else "Share this crop (${layout.width} × ${layout.height}) and its rotated versions from $pkg with your watch via $recipient."))
        val actions = LinearLayout(activity)
        fun action(text: String, enabled: Boolean = true, click: () -> Unit) {
            actions.addView(Button(activity).apply {
                this.text = text
                isAllCaps = false
                isEnabled = enabled
                setOnClickListener { click() }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        action("Cancel") { clear() }
        action("Full image") { editor.reset() }
        action("Save & enable", recipient != null) {
            if (recipient == null || previewRecipient(activity) != recipient ||
                !store.isSetUp || pkg != store.cameraPackage) {
                fail("Camera or Pebble app changed. Please repeat setup.")
            } else {
                store.savePreviewCrop(pkg, recipient, layout, editor.crop)
                clear()
                onChanged()
            }
        }
        content.addView(actions)
        screen.setContentView(content)
        screen.setOnDismissListener { if (dialog === screen) clear() }
        dialog = screen
        screen.show()
    }
}
