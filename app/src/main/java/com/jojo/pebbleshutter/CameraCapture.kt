package com.jojo.pebbleshutter

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

internal const val OPEN_CAMERA = "Open the saved camera full screen."
internal const val BUSY = "Capture too soon. Try again in a moment."
private const val BLOCKED = "Could not read the viewfinder. The camera may block screenshots."

// Android 11 rejects intervals of 1,000 ms or less. Later versions use 333 ms.
internal val MIN_CAPTURE_INTERVAL_MS = if (Build.VERSION.SDK_INT == 30) 1050L else 350L

internal data class CameraWindow(val id: Int, val rotation: Int, val bounds: Rect)

/** Called on the main thread. A package learned for shutter control is required even for setup.
 * The camera can also be open over the lock screen. Then it's the active window, just like when unlocked. */
internal fun ShutterService.cameraWindow(expectedPackage: String): CameraWindow? {
    if (Build.VERSION.SDK_INT < 30 || ShutterService.instance !== this || expectedPackage == packageName ||
        Store(this).cameraPackage != expectedPackage ||
        !getSystemService(PowerManager::class.java).isInteractive) return null
    val root = rootInActiveWindow ?: return null
    if (root.packageName?.toString() != expectedPackage) return null
    val id = root.windowId
    if (id < 0) return null
    val visible = windows
    val camera = visible.find { it.id == id } ?: return null
    val bounds = Rect().also(camera::getBoundsInScreen)
    val display = getSystemService(DisplayManager::class.java).getDisplay(camera.displayId) ?: return null
    if (Build.VERSION.SDK_INT < 34) {
        // Only a display screenshot is available. Refuse split screen, PiP, keyboards and
        // overlays over the camera, except for narrow system bars at the screen edges.
        if (display.displayId != Display.DEFAULT_DISPLAY) return null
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
    return CameraWindow(id, display.rotation, bounds)
}

/** One user-initiated screenshot, never a background stream. Caller owns the returned bitmap. */
internal fun ShutterService.captureCamera(
    expectedPackage: String,
    window: CameraWindow,
    callback: (Bitmap?, String?) -> Unit
) {
    if (Build.VERSION.SDK_INT < 30) return callback(null, "Preview requires Android 11 or later.")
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
                if (cameraWindow(expectedPackage) != window) {
                    bitmap?.recycle()
                    callback(null, OPEN_CAMERA)
                } else if (bitmap == null) callback(null, BLOCKED)
                else callback(bitmap, null)
            }
        }

        override fun onFailure(errorCode: Int) {
            mainExecutor.execute {
                ShutterService.logPreview("Android could not take the screenshot (error $errorCode)")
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
        nextCaptureAt = SystemClock.uptimeMillis() + MIN_CAPTURE_INTERVAL_MS
        if (Build.VERSION.SDK_INT >= 34) takeScreenshotOfWindow(window.id, executor, result)
        else takeScreenshot(Display.DEFAULT_DISPLAY, executor, result)
    } catch (e: RuntimeException) {
        callback(null, BLOCKED)
    }
}
