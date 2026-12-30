package io.github.aman0007.noctule.eeko

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.sin

object Ink {
    val night = Color(0xFF1E2147)
    val nightSoft = Color(0xFF343868)
    val moon = Color(0xFFFFF6E3)
    val apricot = Color(0xFFFFB26B)
    val butter = Color(0xFFFFD65C)
    val rose = Color(0xFFFF9C94)
    val sky = Color(0xFF93D3F2)
    val mint = Color(0xFF98DFB2)
    val lilac = Color(0xFFCDBBF8)
    val ember = Color(0xFFE4572E)
    val teal = Color(0xFF13808A)
    val pink = Color(0xFFFFC9A8)
}

@OptIn(ExperimentalTextApi::class)
private val baloo = FontFamily(
    listOf(500, 700, 800).map {
        Font(R.font.baloo2, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it)))
    },
)

@Composable
fun Words(
    text: String,
    modifier: Modifier = Modifier,
    size: TextUnit = 17.sp,
    weight: Int = 500,
    color: Color = Ink.night,
    align: TextAlign = TextAlign.Center,
    maxLines: Int = Int.MAX_VALUE,
) = BasicText(
    text,
    modifier,
    TextStyle(color = color, fontSize = size, lineHeight = size * 1.2f, fontWeight = FontWeight(weight), fontFamily = baloo, textAlign = align),
    maxLines = maxLines,
    overflow = TextOverflow.Ellipsis,
)

fun textStyle(size: TextUnit, color: Color) =
    TextStyle(color = color, fontSize = size, fontWeight = FontWeight(700), fontFamily = baloo)

/** Seconds since this entered the screen. Read it only while drawing, because it changes every frame. */
@Composable
fun seconds(): State<Float> = produceState(0f) {
    val start = withFrameNanos { it }
    while (true) withFrameNanos { value = (it - start) / 1e9f }
}

enum class Mood { CALM, BUSY, SHOUT, LISTEN, HAPPY, SAD }

/** Eep talks and Eeko listens. Drawn in a 200 by 120 space. */
@Composable
fun Bat(mood: Mood, coat: Color, modifier: Modifier = Modifier) {
    val clock = seconds()
    val ears by animateFloatAsState(if (mood == Mood.LISTEN) 1.35f else if (mood == Mood.SAD) 0.8f else 1f, spring(0.4f, 300f), label = "ears")
    val shade = remember(coat) { lerp(coat, Ink.night, 0.28f) }
    Canvas(modifier) {
        val time = clock.value
        val flapSpeed = if (mood == Mood.HAPPY || mood == Mood.SHOUT) 14f else 2.4f
        val flap = sin(time * flapSpeed) * if (mood == Mood.HAPPY) 16f else if (mood == Mood.SHOUT) 7f else 3f
        val hop = if (mood == Mood.HAPPY) -abs(sin(time * 7f)) * 8f else sin(time * 2.4f) * 1.2f
        val shake = if (mood == Mood.SHOUT) sin(time * 60f) * 1.2f else 0f
        val blink = time % 3.4f < 0.12f
        val unit = minOf(size.width / 200f, size.height / 120f)
        translate((size.width - 200f * unit) / 2, size.height - 120f * unit) {
            scale(unit, unit, Offset.Zero) {
                translate(shake, 10f + hop) {
                    wing(shade, -flap)
                    scale(-1f, 1f, Offset(100f, 0f)) { wing(shade, -flap) }
                    ear(coat, ears, if (mood == Mood.SAD) -28f else 0f)
                    scale(-1f, 1f, Offset(100f, 0f)) { ear(coat, ears, if (mood == Mood.SAD) -28f else 0f) }
                    body(coat, shade)
                    face(mood, blink, time)
                }
            }
        }
    }
}

private fun DrawScope.wing(color: Color, angle: Float) = rotate(angle, Offset(64f, 62f)) {
    drawPath(Path().apply {
        moveTo(70f, 48f)
        cubicTo(48f, 26f, 24f, 26f, 6f, 38f)
        quadraticTo(16f, 48f, 14f, 64f)
        quadraticTo(26f, 58f, 34f, 70f)
        quadraticTo(46f, 64f, 52f, 78f)
        quadraticTo(60f, 74f, 72f, 82f)
        close()
    }, color)
}

private fun DrawScope.ear(coat: Color, stretch: Float, droop: Float) =
    rotate(droop, Offset(82f, 32f)) {
        scale(stretch, stretch, Offset(84f, 36f)) {
            drawPath(Path().apply {
                moveTo(74f, 44f)
                cubicTo(58f, 32f, 56f, 12f, 60f, -4f)
                cubicTo(78f, 0f, 92f, 12f, 97f, 32f)
                close()
            }, coat)
            drawPath(Path().apply {
                moveTo(76f, 34f)
                cubicTo(67f, 26f, 65f, 14f, 66f, 5f)
                cubicTo(76f, 9f, 84f, 17f, 87f, 27f)
                close()
            }, Ink.pink)
        }
    }

private fun DrawScope.body(coat: Color, shade: Color) {
    drawOval(shade, Offset(80f, 96f), Size(14f, 12f))
    drawOval(shade, Offset(106f, 96f), Size(14f, 12f))
    drawPath(Path().apply {
        moveTo(100f, 22f)
        cubicTo(126f, 22f, 138f, 42f, 138f, 64f)
        cubicTo(138f, 90f, 122f, 103f, 100f, 103f)
        cubicTo(78f, 103f, 62f, 90f, 62f, 64f)
        cubicTo(62f, 42f, 74f, 22f, 100f, 22f)
        close()
    }, coat)
    drawOval(Ink.pink, Offset(80f, 80f), Size(40f, 20f), alpha = 0.55f)
}

private fun DrawScope.face(mood: Mood, blink: Boolean, time: Float) {
    val line = Stroke(3.4f, cap = StrokeCap.Round)
    val look = when (mood) {
        Mood.LISTEN -> Offset(sin(time * 1.6f) * 3f, -1f)
        Mood.BUSY -> Offset(0f, -3f)
        Mood.SAD -> Offset(0f, 3f)
        else -> Offset(0f, 0.5f)
    }
    for (x in listOf(85f, 115f)) when {
        mood == Mood.HAPPY -> drawPath(Path().apply { moveTo(x - 8, 56f); quadraticTo(x, 44f, x + 8, 56f) }, Ink.night, style = line)
        blink || mood == Mood.SHOUT -> drawPath(Path().apply { moveTo(x - 8, 50f); quadraticTo(x, 57f, x + 8, 50f) }, Ink.night, style = line)
        else -> {
            drawCircle(Color.White, 10f, Offset(x, 52f))
            drawCircle(Ink.night, 5.4f, Offset(x, 52f) + look)
            drawCircle(Color.White, 1.8f, Offset(x + 1.6f, 50f) + look)
        }
    }
    drawOval(Ink.rose, Offset(67f, 62f), Size(11f, 7f), alpha = 0.8f)
    drawOval(Ink.rose, Offset(122f, 62f), Size(11f, 7f), alpha = 0.8f)
    val open = if (mood == Mood.SHOUT) 20f + sin(time * 22f) * 4f else 12f
    when (mood) {
        Mood.SHOUT, Mood.HAPPY -> {
            drawPath(Path().apply {
                moveTo(86f, 67f)
                quadraticTo(100f, 63f, 114f, 67f)
                cubicTo(114f, 67f + open, 107f, 70f + open, 100f, 70f + open)
                cubicTo(93f, 70f + open, 86f, 67f + open, 86f, 67f)
                close()
            }, Ink.night)
            fang(91f, 66f)
            fang(105f, 66f)
        }
        Mood.SAD -> drawPath(Path().apply { moveTo(92f, 74f); quadraticTo(100f, 67f, 108f, 74f) }, Ink.night, style = line)
        Mood.LISTEN -> drawOval(Ink.night, Offset(96f, 67f), Size(8f, 8f))
        else -> {
            drawPath(Path().apply { moveTo(89f, 68f); quadraticTo(100f, 77f, 111f, 68f) }, Ink.night, style = line)
            fang(92.5f, 70.5f)
            fang(102.5f, 70.5f)
        }
    }
}

private fun DrawScope.fang(x: Float, y: Float) =
    drawPath(Path().apply { moveTo(x, y); lineTo(x + 2.5f, y + 6f); lineTo(x + 5f, y); close() }, Color.White)

/** Bottom-heavy rounded card with a hard shadow, like a sticker. */
fun DrawScope.sticker(rect: Rect, color: Color, radius: Float) {
    drawRoundRect(Ink.night, rect.topLeft + Offset(0f, radius * 0.35f), rect.size, CornerRadius(radius), alpha = 0.18f)
    drawRoundRect(color, rect.topLeft, rect.size, CornerRadius(radius))
}
