package com.jojo.pebbleshutter

import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowInsets

/** Pad the viewport, so even scrolling content stays clear of the navigation buttons. */
internal fun View.avoidSystemBars(window: Window) {
    // Older versions use the platform's default inset content area.
    if (Build.VERSION.SDK_INT < 30) return
    @Suppress("DEPRECATION")
    window.setDecorFitsSystemWindows(false)
    setOnApplyWindowInsetsListener { view, insets ->
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        insets
    }
}
