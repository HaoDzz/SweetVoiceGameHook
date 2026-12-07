package com.sweetvoice.gamehook

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.sin

class VoiceVisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val barCount = 28
    private val levels = FloatArray(barCount) { 0.08f }
    private val targets = FloatArray(barCount) { 0.08f }
    private var tick = 0f
    private val rect = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        paint.shader = LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(0xFFFF3CAC.toInt(), 0xFFC084FC.toInt(), 0xFF6366F1.toInt()),
            null,
            Shader.TileMode.CLAMP
        )
    }

    fun updateAmplitude(rms: Float) {
        val norm = (rms * 4.5f).coerceIn(0.06f, 1.0f)
        tick += 0.42f
        val center = (barCount - 1) * 0.5f
        for (i in 0 until barCount) {
            val dist = 1f - (abs(i - center) / (center + 1f)) * 0.55f
            val wave = 0.65f + 0.35f * sin(tick + i * 0.55f)
            targets[i] = (norm * dist * wave).coerceIn(0.08f, 1.0f)
        }
        postInvalidateOnAnimation()
    }

    fun resetIdle() {
        for (i in 0 until barCount) targets[i] = 0.08f
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val step = w / barCount
        val barW = step * 0.54f
        val midY = h * 0.5f
        var animating = false

        for (i in 0 until barCount) {
            val diff = targets[i] - levels[i]
            if (abs(diff) > 0.005f) {
                levels[i] += diff * 0.32f
                animating = true
            } else {
                levels[i] = targets[i]
            }
            val halfH = (levels[i] * h * 0.46f).coerceAtLeast(4f)
            val left = i * step + (step - barW) * 0.5f
            rect.set(left, midY - halfH, left + barW, midY + halfH)
            canvas.drawRoundRect(rect, barW * 0.5f, barW * 0.5f, paint)
        }
        if (animating) postInvalidateOnAnimation()
    }
}
