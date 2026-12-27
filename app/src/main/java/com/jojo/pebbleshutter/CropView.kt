package com.jojo.pebbleshutter

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Fit the entire screenshot on screen. Drag a side or corner to resize, or the inside to move. */
class CropView(context: Context, private val image: Bitmap, private val suggestion: Crop) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val frame = RectF()
    private val box = RectF()
    private val source = Rect()
    private var horizontal = 0
    private var vertical = 0
    private var lastX = 0f
    private var lastY = 0f
    var crop = suggestion
        private set
    var previewOnly = false
        set(value) {
            field = value
            invalidate()
        }
    var editing = false
        set(value) {
            field = value
            if (!value) crop = suggestion
            keepBackGestureAway()
            invalidate()
        }

    fun reset() {
        crop = Crop()
        invalidate()
    }

    private fun imageScale() = minOf((width - 24 * dp) / image.width, (height - 24 * dp) / image.height)

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) = keepBackGestureAway()

    /** Dragging an edge of the frame near the side of the screen must not count as a Back gesture. */
    private fun keepBackGestureAway() {
        if (Build.VERSION.SDK_INT < 29) return
        val half = (image.height * imageScale() / 2).roundToInt()
        systemGestureExclusionRects = if (editing && half > 0) listOf(Rect(0, height / 2 - half, width, height / 2 + half))
            else emptyList()
    }

    override fun onDraw(canvas: Canvas) {
        if (image.isRecycled) return
        if (previewOnly) {
            // Show the entire selected area at the phone's resolution, without stretching it.
            source.set((crop.left * image.width).toInt(), (crop.top * image.height).toInt(),
                ceil(crop.right * image.width).toInt(), ceil(crop.bottom * image.height).toInt())
            if (source.isEmpty) return
            val fit = minOf(width.toFloat() / source.width(), height.toFloat() / source.height())
            val x = (width - source.width() * fit) / 2
            val y = (height - source.height() * fit) / 2
            frame.set(x, y, width - x, height - y)
            canvas.drawBitmap(image, source, frame, paint)
            return
        }
        val scale = imageScale()
        if (scale <= 0f) return
        val dx = (width - image.width * scale) / 2
        val dy = (height - image.height * scale) / 2
        frame.set(dx, dy, width - dx, height - dy)
        box.set(dx + frame.width() * crop.left, dy + frame.height() * crop.top,
            dx + frame.width() * crop.right, dy + frame.height() * crop.bottom)
        canvas.drawBitmap(image, null, frame, paint)
        canvas.save()
        canvas.clipRect(frame)
        canvas.clipOutRect(box)
        canvas.drawColor(0x99000000.toInt())
        canvas.restore()

        paint.color = Color.RED
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.5f * dp
        canvas.drawRect(box, paint)
        if (!editing) return
        paint.style = Paint.Style.FILL
        for (x in floatArrayOf(box.left, box.centerX(), box.right)) {
            for (y in floatArrayOf(box.top, box.centerY(), box.bottom)) {
                if (x != box.centerX() || y != box.centerY()) {
                    canvas.drawCircle(x, y, 5 * dp, paint)
                }
            }
        }
    }

    private fun edge(position: Float, low: Float, high: Float): Int = when {
        minOf(abs(position - low), abs(position - high)) > 24 * dp -> 0
        abs(position - low) < abs(position - high) -> -1
        else -> 1
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!editing || frame.isEmpty) return false
        val x = event.x
        val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (x !in box.left - 24 * dp..box.right + 24 * dp ||
                    y !in box.top - 24 * dp..box.bottom + 24 * dp) return false
                horizontal = edge(x, box.left, box.right)
                vertical = edge(y, box.top, box.bottom)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (x - lastX) / frame.width()
                val dy = (y - lastY) / frame.height()
                val (l, t, r, b) = crop
                crop = if (horizontal == 0 && vertical == 0) {
                    val mx = dx.coerceIn(-l, 1f - r)
                    val my = dy.coerceIn(-t, 1f - b)
                    Crop(l + mx, t + my, r + mx, b + my)
                } else {
                    Crop(
                        if (horizontal < 0) (l + dx).coerceIn(0f, maxOf(0f, r - 0.1f)) else l,
                        if (vertical < 0) (t + dy).coerceIn(0f, maxOf(0f, b - 0.1f)) else t,
                        if (horizontal > 0) (r + dx).coerceIn(minOf(1f, l + 0.1f), 1f) else r,
                        if (vertical > 0) (b + dy).coerceIn(minOf(1f, t + 0.1f), 1f) else b
                    )
                }
                invalidate()
            }
        }
        lastX = x
        lastY = y
        return true
    }
}
