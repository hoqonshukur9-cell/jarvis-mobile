package uz.hoqonshukur.jarvis.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.min
import kotlin.math.sin

class ArcReactorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var isIrodaMode: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var isActive: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    private var angle = 0f
    private var pulsePhase = 0f

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 6000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            angle = it.animatedValue as Float
            pulsePhase += if (isActive) 0.25f else 0.08f
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isStarted) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(cx, cy) * 0.88f
        if (radius <= 0f) return

        val mainColor = if (isIrodaMode) Color.parseColor("#E040FB") else Color.parseColor("#00F0FF")
        val dimColor = if (isIrodaMode) Color.parseColor("#55E040FB") else Color.parseColor("#5500F0FF")
        val pulse = (sin(pulsePhase.toDouble()).toFloat() * 0.5f + 0.5f)

        corePaint.shader = RadialGradient(
            cx, cy, radius,
            intArrayOf(dimColor, Color.TRANSPARENT),
            floatArrayOf(0.25f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius, corePaint)
        corePaint.shader = null

        ringPaint.color = mainColor
        ringPaint.strokeWidth = radius * 0.07f
        val outerRect = RectF(cx - radius * 0.90f, cy - radius * 0.90f, cx + radius * 0.90f, cy + radius * 0.90f)
        for (i in 0 until 6) {
            canvas.drawArc(outerRect, angle + i * 60f, 36f, false, ringPaint)
        }

        ringPaint.color = if (isActive) Color.WHITE else mainColor
        ringPaint.strokeWidth = radius * 0.05f
        val midRect = RectF(cx - radius * 0.66f, cy - radius * 0.66f, cx + radius * 0.66f, cy + radius * 0.66f)
        for (i in 0 until 4) {
            canvas.drawArc(midRect, -angle * 1.5f + i * 90f, 55f, false, ringPaint)
        }

        ringPaint.color = dimColor
        ringPaint.strokeWidth = radius * 0.03f
        canvas.drawCircle(cx, cy, radius * 0.46f, ringPaint)

        val coreRadius = radius * (0.28f + (if (isActive) 0.10f else 0.03f) * pulse)
        corePaint.color = mainColor
        canvas.drawCircle(cx, cy, coreRadius, corePaint)

        corePaint.color = Color.WHITE
        canvas.drawCircle(cx, cy, coreRadius * 0.52f, corePaint)
    }
}
