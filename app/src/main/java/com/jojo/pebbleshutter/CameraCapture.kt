package com.jojo.pebbleshutter

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.PowerManager
import android.view.Display
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

internal const val OPEN_CAMERA = "Unlock the phone and open the saved camera full screen."
internal const val BUSY = "Capture too soon. Try again in a moment."
private const val BLOCKED = "Could not read the viewfinder. The camera may block screenshots."

/** Called on the main thread. A package learned for shutter control is required even for setup. */
internal fun ShutterService.cameraWindow(expectedPackage: String): Int? {
    if (ShutterService.instance !== this || expectedPackage == packageName ||
        Store(this).cameraPackage != expectedPackage ||
        !getSystemService(PowerManager::class.java).isInteractive ||
        getSystemService(KeyguardManager::class.java).isKeyguardLocked) return null
    val root = rootInActiveWindow ?: return null
    if (root.packageName?.toString() != expectedPackage) return null
    val id = root.windowId
    if (id < 0) return null
    if (Build.VERSION.SDK_INT < 34) {
        // Only a display screenshot is available. Refuse split screen, PiP, keyboards and
        // overlays over the camera, except for narrow system bars at the screen edges.
        val visible = windows
        val camera = visible.find { it.id == id } ?: return null
        val bounds = Rect().also(camera::getBoundsInScreen)
        val bar = (48 * resources.displayMetrics.density).toInt()
        for (window in visible) {
            if (window.id == id) continue
            if (window.type == AccessibilityWindowInfo.TYPE_APPLICATION) return null
            if (window.layer <= camera.layer) continue
            val area = Rect().also(window::getBoundsInScreen)
            if (!area.intersect(bounds)) continue
            if (window.type == AccessibilityWindowInfo.TYPE_SYSTEM &&
                (area.bottom <= bounds.top + bar || area.top >= bounds.bottom - bar ||
                    area.right <= bounds.left + bar || area.left >= bounds.right - bar)) continue
            return null
        }
    }
    return id
}

/** One user-initiated screenshot, never a background stream. Caller owns the returned bitmap. */
internal fun ShutterService.captureCamera(
    expectedPackage: String,
    callback: (Bitmap?, String?) -> Unit
) {
    if (Build.VERSION.SDK_INT < 30) return callback(null, "Preview requires Android 11 or later.")
    val id = cameraWindow(expectedPackage) ?: return callback(null, OPEN_CAMERA)
    val result = object : AccessibilityService.TakeScreenshotCallback {
        override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
            val bitmap = runCatching {
                screenshot.hardwareBuffer.use { buffer ->
                    val wrapped = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                    try {
                        wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                    } finally {
                        wrapped?.recycle()
                    }
                }
            }.getOrNull()
            mainExecutor.execute {
                if (cameraWindow(expectedPackage) != id) {
                    bitmap?.recycle()
                    callback(null, OPEN_CAMERA)
                } else if (bitmap == null) callback(null, BLOCKED)
                else callback(bitmap, null)
            }
        }

        override fun onFailure(errorCode: Int) {
            mainExecutor.execute {
                callback(null, when (errorCode) {
                    AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> BUSY
                    AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW -> OPEN_CAMERA
                    else -> BLOCKED
                })
            }
        }
    }
    try {
        val executor = Dispatchers.Default.asExecutor()
        if (Build.VERSION.SDK_INT >= 34) takeScreenshotOfWindow(id, executor, result)
        else takeScreenshot(Display.DEFAULT_DISPLAY, executor, result)
    } catch (e: RuntimeException) {
        callback(null, BLOCKED)
    }
}
