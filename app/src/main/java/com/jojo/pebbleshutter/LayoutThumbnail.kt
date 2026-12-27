package com.jojo.pebbleshutter

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** A diagram of the saved rectangle. It contains no camera pixels. */
@SuppressLint("ViewConstructor") // Created in code with a saved layout, never inflated from XML.
internal class LayoutThumbnail(context: Context, private val saved: SavedCrop) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val screen = RectF()

    override fun onDraw(canvas: Canvas) {
        val (layout, crop) = saved
        val scale = minOf((width - 4 * dp) / layout.width, (height - 4 * dp) / layout.height)
        val x = (width - layout.width * scale) / 2
        val y = (height - layout.height * scale) / 2
        screen.set(x, y, width - x, height - y)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp
        paint.color = 0xffaaaaaa.toInt()
        canvas.drawRoundRect(screen, 2 * dp, 2 * dp, paint)
        paint.style = Paint.Style.FILL
        paint.color = 0xffff5500.toInt()
        canvas.drawRect(x + crop.left * screen.width(), y + crop.top * screen.height(),
            x + crop.right * screen.width(), y + crop.bottom * screen.height(), paint)
    }
}
