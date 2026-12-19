package dev.cloneforge.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import dev.cloneforge.app.R
import kotlin.math.min

/**
 * Animated Neon Intro View for the unified E-Plus Master Brand Logo.
 * Compatible with Android 9+ (API 28-36) with zero external animation dependencies.
 */
class NeonLogoView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val logoBitmap: Bitmap? = runCatching {
        BitmapFactory.decodeResource(resources, R.drawable.eplus_logo_master)
    }.getOrNull()

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clipPath = Path()
    private val gradMatrix = Matrix()
    private val dstRect = RectF()

    private var angle = 0f
    private var pulse = 0f
    private var sweepShader: SweepGradient? = null

    private val spinAnim = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 3200L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            angle = it.animatedValue as Float
            invalidate()
        }
    }

    private val pulseAnim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1600L
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener {
            pulse = it.animatedValue as Float
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!spinAnim.isStarted) spinAnim.start()
        if (!pulseAnim.isStarted) pulseAnim.start()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE) {
            if (!spinAnim.isStarted) spinAnim.start() else spinAnim.resume()
            if (!pulseAnim.isStarted) pulseAnim.start() else pulseAnim.resume()
        } else {
            if (spinAnim.isRunning) spinAnim.pause()
            if (pulseAnim.isRunning) pulseAnim.pause()
        }
    }

    override fun onDetachedFromWindow() {
        spinAnim.cancel()
        pulseAnim.cancel()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val cx = w / 2f
        val cy = h / 2f
        val colors = intArrayOf(
            Color.parseColor("#00F0FF"),
            Color.parseColor("#2563EB"),
            Color.parseColor("#A855F7"),
            Color.parseColor("#00F0FF")
        )
        sweepShader = SweepGradient(cx, cy, colors, floatArrayOf(0f, 0.35f, 0.7f, 1f))
        val radius = min(w, h) / 2f
        val stroke = radius * 0.06f
        ringPaint.strokeWidth = stroke
        glowPaint.strokeWidth = stroke * 2.6f
        clipPath.reset()
        clipPath.addCircle(cx, cy, radius * 0.84f, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(width, height) / 2f
        if (radius <= 0f) return

        val shader = sweepShader
        if (shader != null) {
            gradMatrix.setRotate(angle, cx, cy)
            shader.setLocalMatrix(gradMatrix)
            glowPaint.shader = shader
            glowPaint.alpha = (55 + (pulse * 55f).toInt()).coerceIn(40, 120)
            canvas.drawCircle(cx, cy, radius * 0.90f, glowPaint)

            ringPaint.shader = shader
            ringPaint.alpha = 240
            canvas.drawCircle(cx, cy, radius * 0.90f, ringPaint)
        }

        val bmp = logoBitmap ?: return
        val innerR = radius * 0.84f
        dstRect.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR)
        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawBitmap(bmp, null, dstRect, bitmapPaint)
        canvas.restore()
    }
}
