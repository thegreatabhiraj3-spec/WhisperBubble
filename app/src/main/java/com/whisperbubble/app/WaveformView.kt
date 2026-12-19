package com.whisperbubble.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** A row of vertical bars that scrolls left as new volume levels arrive (like a voice-memo waveform). */
class WaveformView(context: Context) : View(context) {

    private val barCount = 16
    private val levels = FloatArray(barCount)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val rect = RectF()

    /** Draws the bars faded, used while recording is paused. */
    var dimmed: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    /** Adds the newest level (0..1) on the right and shifts the rest left. */
    fun push(level: Float) {
        System.arraycopy(levels, 1, levels, 0, barCount - 1)
        levels[barCount - 1] = level.coerceIn(0f, 1f)
        invalidate()
    }

    fun reset() {
        levels.fill(0f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val slot = w / barCount
        val barWidth = slot * 0.5f
        val minHeight = h * 0.12f
        paint.alpha = if (dimmed) 110 else 255
        for (i in 0 until barCount) {
            val barHeight = minHeight + levels[i] * (h - minHeight)
            val cx = slot * i + slot / 2f
            rect.set(cx - barWidth / 2f, (h - barHeight) / 2f, cx + barWidth / 2f, (h + barHeight) / 2f)
            canvas.drawRoundRect(rect, barWidth / 2f, barWidth / 2f, paint)
        }
    }
}
