package com.jojo.pebbleshutter

import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.TextView
import android.widget.Toast

/** Brief, non-interactive feedback over the camera after a setup screenshot.
 * Android can suppress ordinary toasts from a background activity. */
internal class CaptureNotice {
    private var dismiss: (() -> Unit)? = null

    fun show(service: ShutterService) {
        hide()
        val message = "Screenshot ready. Return to Shutter Remote."
        val manager = service.getSystemService(WindowManager::class.java)
        val unit = service.resources.displayMetrics.density
        val pad = (12 * unit).toInt()
        val notice = TextView(service).apply {
            text = message
            textSize = 16f
            gravity = Gravity.CENTER
            maxWidth = (300 * unit).toInt()
            setTextColor(Color.WHITE)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(0xEE202020.toInt())
                cornerRadius = 12 * unit
            }
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val params = LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = pad * 2
        }
        try {
            manager.addView(notice, params)
            dismiss = {
                try {
                    manager.removeView(notice)
                } catch (_: IllegalArgumentException) {
                    // The system already removed the window on service disconnect.
                }
            }
        } catch (_: RuntimeException) {
            // Some devices do not allow an accessibility overlay over the camera.
            val toast = Toast.makeText(service, message, Toast.LENGTH_LONG)
            toast.show()
            dismiss = { toast.cancel() }
        }
    }

    fun hide() {
        dismiss?.invoke()
        dismiss = null
    }
}
