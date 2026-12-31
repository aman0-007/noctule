package io.github.aman0007.noctule.android.screen

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

internal enum class Mood { SPEAKING, HEARING, HAPPY, SAD }

/**
 * Eep or Eeko, with the moves they have in the Noctule app. Everything that does not change its shape is made once,
 * so drawing a frame creates no objects.
 */
internal class Bat(private val coat: Int, private val shade: Int) {
    var mood = Mood.HEARING
        set(value) {
            field = value
            ears.target = when (value) {
                Mood.HEARING -> 1.35f
                Mood.SAD -> 0.8f
                else -> 1f
            }
        }

    private val ears = Spring(1.35f)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = NIGHT
        style = Paint.Style.STROKE
        strokeWidth = 3.4f
        strokeCap = Paint.Cap.ROUND
    }
    private val mouth = Path()

    /** @param seconds since the last step, or null to skip the movement */
    fun step(seconds: Float?) = ears.step(seconds)

    /** Draws in a space of [WIDTH] by [HEIGHT]. [time] is in seconds. */
    fun draw(canvas: Canvas, time: Float) {
        val flap = when (mood) {
            Mood.SPEAKING -> 7f * sin(time * 14)
            Mood.HAPPY -> 16f * sin(time * 14)
            else -> 3f * sin(time * 2.4f)
        }
        val hop = if (mood == Mood.HAPPY) -8f * abs(sin(time * 7)) else 1.2f * sin(time * 2.4f)
        val shake = if (mood == Mood.SPEAKING) 1.2f * sin(time * 60) else 0f
        canvas.save()
        canvas.translate(shake, TOP + hop)
        drawSide(canvas, flap)
        canvas.save()
        canvas.scale(-1f, 1f, MIDDLE, 0f)
        drawSide(canvas, flap)
        canvas.restore()
        drawBody(canvas)
        drawEyes(canvas, time)
        drawMouth(canvas, time)
        canvas.restore()
    }

    private fun drawSide(canvas: Canvas, flap: Float) {
        canvas.save()
        canvas.rotate(-flap, 64f, 62f)
        canvas.drawPath(WING, fill.of(shade))
        canvas.restore()

        val stretch = ears.value
        canvas.save()
        canvas.rotate(((stretch - 1) * 140).coerceIn(-28f, 0f), 82f, 32f) // Short ears hang down.
        canvas.scale(stretch, stretch, 84f, 36f)
        canvas.drawPath(EAR, fill.of(coat))
        canvas.drawPath(INNER_EAR, fill.of(PINK))
        canvas.restore()
    }

    private fun drawBody(canvas: Canvas) {
        canvas.drawOval(80f, 96f, 94f, 108f, fill.of(shade))
        canvas.drawOval(106f, 96f, 120f, 108f, fill)
        canvas.drawPath(BODY, fill.of(coat))
        canvas.drawOval(80f, 80f, 120f, 100f, fill.of(BELLY))
        canvas.drawOval(67f, 62f, 78f, 69f, fill.of(CHEEK))
        canvas.drawOval(122f, 62f, 133f, 69f, fill)
    }

    private fun drawEyes(canvas: Canvas, time: Float) {
        drawEye(canvas, 85f, time)
        drawEye(canvas, 115f, time)
    }

    private fun drawEye(canvas: Canvas, x: Float, time: Float) {
        canvas.save()
        canvas.translate(x, 52f)
        when {
            mood == Mood.HAPPY -> canvas.drawPath(SMILING_EYE, line)
            mood == Mood.SPEAKING || time % 3.4f < 0.12f -> canvas.drawPath(CLOSED_EYE, line)
            else -> {
                canvas.drawCircle(0f, 0f, 10f, fill.of(WHITE))
                if (mood == Mood.SAD) canvas.translate(0f, 3f) else canvas.translate(3 * sin(time * 1.6f), -1f)
                canvas.drawCircle(0f, 0f, 5.4f, fill.of(NIGHT))
                canvas.drawCircle(1.6f, -2f, 1.8f, fill.of(WHITE))
            }
        }
        canvas.restore()
    }

    private fun drawMouth(canvas: Canvas, time: Float) = when (mood) {
        Mood.HEARING -> canvas.drawCircle(MIDDLE, 71f, 4f, fill.of(NIGHT))
        Mood.SAD -> canvas.drawPath(SAD_MOUTH, line)
        Mood.SPEAKING, Mood.HAPPY -> {
            val open = if (mood == Mood.SPEAKING) 20 + 4 * sin(time * 22) else 12f
            mouth.rewind()
            mouth.moveTo(86f, 67f)
            mouth.quadTo(100f, 63f, 114f, 67f)
            mouth.cubicTo(114f, 67 + open, 107f, 70 + open, 100f, 70 + open)
            mouth.cubicTo(93f, 70 + open, 86f, 67 + open, 86f, 67f)
            canvas.drawPath(mouth, fill.of(NIGHT))
            canvas.drawPath(FANGS, fill.of(WHITE))
        }
    }

    private fun Paint.of(color: Int) = apply { this.color = color }

    companion object {
        const val WIDTH = 200f
        const val HEIGHT = 128f

        /** Where the sound comes out. */
        const val MOUTH_Y = 92f

        fun eep() = Bat(coat = 0xFFE4572E.toInt(), shade = 0xFFAD4835.toInt())
        fun eeko() = Bat(coat = 0xFF13808A.toInt(), shade = 0xFF166577.toInt())

        private const val MIDDLE = WIDTH / 2
        private const val TOP = 18f
        private const val WHITE = -1
        private const val NIGHT = 0xFF1E2147.toInt()
        private const val PINK = 0xFFFFC9A8.toInt()
        private const val BELLY = 0x8CFFC9A8.toInt()
        private const val CHEEK = 0xCCFF9C94.toInt()

        private fun path(draw: Path.() -> Unit) = Path().apply(draw)

        private val WING = path {
            moveTo(70f, 48f)
            cubicTo(48f, 26f, 24f, 26f, 6f, 38f)
            quadTo(16f, 48f, 14f, 64f)
            quadTo(26f, 58f, 34f, 70f)
            quadTo(46f, 64f, 52f, 78f)
            quadTo(60f, 74f, 72f, 82f)
            close()
        }
        private val EAR = path {
            moveTo(74f, 44f)
            cubicTo(58f, 32f, 56f, 12f, 60f, -4f)
            cubicTo(78f, 0f, 92f, 12f, 97f, 32f)
            close()
        }
        private val INNER_EAR = path {
            moveTo(76f, 34f)
            cubicTo(67f, 26f, 65f, 14f, 66f, 5f)
            cubicTo(76f, 9f, 84f, 17f, 87f, 27f)
            close()
        }
        private val BODY = path {
            moveTo(100f, 22f)
            cubicTo(126f, 22f, 138f, 42f, 138f, 64f)
            cubicTo(138f, 90f, 122f, 103f, 100f, 103f)
            cubicTo(78f, 103f, 62f, 90f, 62f, 64f)
            cubicTo(62f, 42f, 74f, 22f, 100f, 22f)
            close()
        }
        private val SMILING_EYE = path {
            moveTo(-8f, 4f)
            quadTo(0f, -8f, 8f, 4f)
        }
        private val CLOSED_EYE = path {
            moveTo(-8f, -2f)
            quadTo(0f, 5f, 8f, -2f)
        }
        private val SAD_MOUTH = path {
            moveTo(92f, 74f)
            quadTo(100f, 67f, 108f, 74f)
        }
        private val FANGS = path {
            for (x in floatArrayOf(91f, 105f)) {
                moveTo(x, 66f)
                lineTo(x + 2.5f, 72f)
                lineTo(x + 5f, 66f)
                close()
            }
        }
    }
}

/** Follows [target] and swings a little past it. */
internal class Spring(var value: Float) {
    var target = value
    private var speed = 0f

    /** @param seconds since the last step, or null to be there at once */
    fun step(seconds: Float?) {
        if (seconds == null) {
            value = target
            speed = 0f
            return
        }
        speed += (STIFFNESS * (target - value) - DAMPING * speed) * seconds
        value += speed * seconds
    }

    private companion object {
        const val STIFFNESS = 300f
        val DAMPING = 2 * 0.45f * sqrt(STIFFNESS)
    }
}
