package io.github.aman0007.noctule.android.screen

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import io.github.aman0007.noctule.android.R
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Eep, who talks, and Eeko, who listens, with the sound or the answer between them. */
internal class BatsView(context: Context, attributes: AttributeSet?) : View(context, attributes) {
    var scene: Scene = Scene.LISTENING
        set(value) {
            field = value
            invalidate()
        }

    private val dp = resources.displayMetrics.density
    private val eep = context.getDrawable(R.drawable.noctule_eep)!!
    private val worriedEep = context.getDrawable(R.drawable.noctule_eep_worried)!!
    private val eeko = context.getDrawable(R.drawable.noctule_eeko)!!
    private val wave = stroke(R.color.noctule_accent, 4.5f * dp)
    private val yes = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.noctule_yes) }
    private val no = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.noctule_no) }
    private val sign = stroke(R.color.noctule_background, 4.5f)
    private val tick = Path().apply {
        moveTo(-9f, 1f)
        lineTo(-2.5f, 7.5f)
        lineTo(9.5f, -6.5f)
    }
    private val cross = Path().apply {
        moveTo(-7f, -7f)
        lineTo(7f, 7f)
        moveTo(7f, -7f)
        lineTo(-7f, 7f)
    }

    /** From 0 to 1, over and over. Stands still if animations are turned off on the phone. */
    private var time = 0f
    private val clock = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1_600
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            time = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) clock.start() else clock.cancel()
    }

    override fun onDetachedFromWindow() {
        clock.cancel()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, resolveSize((batWidth(width) * BAT_SHAPE + 56 * dp).roundToInt(), heightMeasureSpec))
    }

    private fun batWidth(width: Int) = min(width * 0.41f, 150 * dp)

    override fun onDraw(canvas: Canvas) {
        val batWidth = batWidth(width)
        val gap = min(width - 2 * batWidth, 80 * dp)
        val middle = width / 2f
        val centre = height / 2f
        val talker = if (scene == Scene.NO || scene == Scene.PAUSED) worriedEep else eep
        draw(canvas, talker, middle - gap / 2 - batWidth / 2, centre + lift(talks = true), batWidth)
        draw(canvas, eeko, middle + gap / 2 + batWidth / 2, centre + lift(talks = false), batWidth)
        when (scene) {
            Scene.SENDING -> drawWaves(canvas, middle, centre, strength = 1f)
            Scene.LISTENING -> drawWaves(canvas, middle, centre, strength = 0.4f)
            Scene.YES -> drawSign(canvas, middle, centre, yes, tick)
            Scene.NO -> drawSign(canvas, middle, centre, no, cross)
            Scene.PAUSED -> Unit
        }
    }

    /** Eep bobs while talking, Eeko breathes slowly, and both hop for joy. */
    private fun lift(talks: Boolean): Float {
        val swing = sin(2 * PI * time).toFloat()
        return dp * when (scene) {
            Scene.SENDING -> if (talks) 5 * swing else 2 * swing
            Scene.LISTENING -> if (talks) 0f else 2.5f * swing
            Scene.YES -> -11 * abs(swing)
            Scene.NO, Scene.PAUSED -> 0f
        }
    }

    private fun draw(canvas: Canvas, bat: Drawable, x: Float, y: Float, width: Float) {
        val height = width * BAT_SHAPE
        canvas.save()
        canvas.translate(x - width / 2, y - height / 2)
        bat.setBounds(0, 0, width.roundToInt(), height.roundToInt())
        bat.draw(canvas)
        canvas.restore()
    }

    /** Three arcs that light up one after the other, away from Eep. */
    private fun drawWaves(canvas: Canvas, x: Float, y: Float, strength: Float) {
        for (i in 0..2) {
            val lit = 0.5f + 0.5f * sin(2 * PI * (time - i / 4f) + PI / 2).toFloat()
            wave.alpha = (255 * strength * (0.25f + 0.75f * lit)).roundToInt()
            val radius = (13 + 11 * i) * dp
            val left = x - 24 * dp
            canvas.drawArc(left - radius, y - radius, left + radius, y + radius, -38f, 76f, false, wave)
        }
    }

    private fun drawSign(canvas: Canvas, x: Float, y: Float, circle: Paint, shape: Path) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(dp, dp)
        canvas.drawCircle(0f, 0f, 21f, circle)
        canvas.drawPath(shape, sign)
        canvas.restore()
    }

    private fun stroke(color: Int, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = context.getColor(color)
        style = Paint.Style.STROKE
        strokeWidth = width
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private companion object {
        /** Height of a bat for each unit of width. */
        const val BAT_SHAPE = 128f / 200
    }
}
