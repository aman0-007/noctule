package io.github.aman0007.noctule.android.screen

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import io.github.aman0007.noctule.android.R
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What this phone does right now. One bat while it only speaks or only listens. Both when two phones talk with each
 * other, or have understood each other.
 */
internal class BatsView(context: Context, attributes: AttributeSet?) : View(context, attributes) {
    /** Whether the bat of this phone is Eep, who starts the talking, or Eeko, who waits to hear something. */
    var isEep = true

    var scene: Scene = Scene.HEARING
        set(value) {
            if (field != value) {
                sign.value = 0f
                sign.target = if (value == Scene.YES || value == Scene.NO) 1f else 0f
            }
            field = value
            both.target = if (value == Scene.CALLING || value == Scene.YES) 1f else 0f
            eep.mood = when (value) {
                Scene.SPEAKING, Scene.CALLING -> Mood.SPEAKING
                Scene.HEARING -> Mood.HEARING
                Scene.YES -> Mood.HAPPY
                Scene.NO, Scene.PAUSED -> Mood.SAD
            }
            eeko.mood = if (value == Scene.CALLING) Mood.HEARING else eep.mood
            // Waiting can take hours, and is slow enough to need only half of the frames.
            val isCalm = value == Scene.HEARING || value == Scene.PAUSED
            frameMillis = if (isCalm) 1000 / 30 else 1000 / 60
            if (!clock.isStarted) step(null)
        }

    private val dp = resources.displayMetrics.density
    private val eep = Bat.eep()
    private val eeko = Bat.eeko()

    /** From 0, one bat in the middle, to 1, two bats side by side. */
    private val both = Spring(0f)

    /** Size of the tick or the cross. */
    private val sign = Spring(0f)

    private val ring = stroke(R.color.noctule_accent, 4 * dp)
    private val yes = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.noctule_yes) }
    private val no = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.noctule_no) }
    private val mark = stroke(R.color.noctule_background, 4.5f)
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

    private val openedAt = SystemClock.uptimeMillis()
    private var drawnAt = openedAt
    private var frameMillis = 1000 / 60

    /** Does not run if animations are turned off on the phone. Everything stands still then. */
    private val clock = ValueAnimator.ofFloat(0f, 1f).apply {
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener {
            val passed = SystemClock.uptimeMillis() - drawnAt
            // Leaves room for frames that come a little early.
            if (it.isStarted && passed >= frameMillis - 4) step(min(passed, LONGEST_STEP) / 1000f)
        }
    }

    private fun step(seconds: Float?) {
        drawnAt = SystemClock.uptimeMillis()
        eep.step(seconds)
        eeko.step(seconds)
        both.step(seconds)
        sign.step(seconds)
        invalidate()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) clock.start() else clock.cancel()
        if (!clock.isStarted) step(null)
    }

    override fun onDetachedFromWindow() {
        clock.cancel()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = batWidth(width, both = 0f) * BAT_SHAPE + 32 * dp
        setMeasuredDimension(width, resolveSize(height.roundToInt(), heightMeasureSpec))
    }

    private fun batWidth(width: Int, both: Float): Float {
        val alone = min(width * 0.6f, 190 * dp)
        val beside = min(width * 0.41f, 150 * dp)
        return alone + (beside - alone) * both
    }

    override fun onDraw(canvas: Canvas) {
        val time = (drawnAt - openedAt) / 1000f
        val both = both.value.coerceIn(0f, 1.1f)
        val batWidth = batWidth(width, both)
        val middle = width / 2f
        val centre = height / 2f
        val apart = (batWidth + min(width - 2 * batWidth, 80 * dp)) / 2 * both
        val top = centre - batWidth * BAT_SHAPE / 2
        val mouth = top + batWidth / Bat.WIDTH * Bat.MOUTH_Y

        when (scene) {
            Scene.SPEAKING -> drawRings(canvas, middle, mouth, time, inward = false)
            Scene.HEARING -> drawRings(canvas, middle, mouth, time, inward = true)
            Scene.CALLING -> drawRings(canvas, middle - apart, mouth, time, inward = false)
            else -> Unit
        }
        // The other bat comes from behind this one.
        if (both > 0.02f) draw(canvas, time, !isEep, middle, apart, top, batWidth, size = min(1f, both))
        draw(canvas, time, isEep, middle, apart, top, batWidth, size = 1f)
        when (scene) {
            Scene.YES -> drawSign(canvas, middle, centre, yes, tick)
            Scene.NO -> drawSign(canvas, middle + batWidth * 0.33f, top + 20 * dp, no, cross)
            else -> Unit
        }
    }

    private fun draw(
        canvas: Canvas, time: Float, isEep: Boolean, middle: Float, apart: Float, top: Float, width: Float, size: Float,
    ) {
        val scale = width / Bat.WIDTH
        canvas.save()
        canvas.translate(middle + (if (isEep) -apart else apart) - width / 2, top)
        canvas.scale(scale, scale)
        canvas.scale(size, size, Bat.WIDTH / 2, Bat.HEIGHT / 2)
        // The two do not move in step.
        (if (isEep) eep else eeko).draw(canvas, if (isEep) time else time + 0.35f)
        canvas.restore()
    }

    /** Sound that leaves the mouth, or comes to the ears. Open at the bottom, to stay clear of the title. */
    private fun drawRings(canvas: Canvas, x: Float, y: Float, time: Float, inward: Boolean) {
        val reach = max(width * 0.55f, height.toFloat())
        canvas.save()
        canvas.clipRect(0, 0, width, height)
        for (i in 0 until RINGS) {
            val phase = (time * 0.7f + i.toFloat() / RINGS) % 1f
            val at = if (inward) 1 - phase else phase
            ring.alpha = (255 * 0.75f * (1 - at) * min(1f, phase * 5)).roundToInt()
            val radius = reach * (0.2f + 0.8f * at)
            canvas.drawArc(x - radius, y - radius, x + radius, y + radius, 170f, 200f, false, ring)
        }
        canvas.restore()
    }

    private fun drawSign(canvas: Canvas, x: Float, y: Float, circle: Paint, shape: Path) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(dp * sign.value, dp * sign.value)
        canvas.drawCircle(0f, 0f, 21f, circle)
        canvas.drawPath(shape, mark)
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
        const val BAT_SHAPE = Bat.HEIGHT / Bat.WIDTH
        const val RINGS = 4

        /** After a pause the bats go on slowly instead of jumping. In milliseconds. */
        const val LONGEST_STEP = 34L
    }
}
