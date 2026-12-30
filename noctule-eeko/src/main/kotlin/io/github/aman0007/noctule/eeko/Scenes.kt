package io.github.aman0007.noctule.eeko

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.BreakIterator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay

/** Splits by what a person sees as one letter, so that emoji and Hindi stay whole. */
fun letters(text: String): List<String> {
    val breaks = BreakIterator.getCharacterInstance().apply { setText(text) }
    val out = mutableListOf<String>()
    var from = breaks.first()
    var to = breaks.next()
    while (to != BreakIterator.DONE) {
        out += text.substring(from, to)
        from = to
        to = breaks.next()
    }
    return out
}

fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02X".format(it) }

@Composable
private fun Modifier.pop(index: Int, gapMs: Long = 55): Modifier {
    val grow = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(index * gapMs)
        grow.animateTo(1f, spring(0.45f, 420f))
    }
    return graphicsLayer {
        scaleX = grow.value
        scaleY = grow.value
    }
}

/** Speech bubble with its tail at the bottom centre. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Bubble(text: String, modifier: Modifier = Modifier, popping: Boolean = false) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.weight(1f, fill = false).widthIn(min = 90.dp, max = 320.dp)
                .background(Ink.moon, RoundedCornerShape(26.dp)).verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 12.dp),
            Alignment.Center,
        ) {
            if (!popping) {
                Words(text, size = 26.sp, weight = 700)
            } else {
                // Words wrap as wholes; the letters inside them pop in one by one.
                var index = 0
                FlowRow(
                    Modifier.semantics(mergeDescendants = true) { contentDescription = text },
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                    for (word in text.split(' ')) FlowRow {
                        for (letter in letters(word)) {
                            val turn = index++
                            Words(letter, Modifier.pop(turn, 70), size = 32.sp, weight = 800)
                        }
                    }
                }
            }
        }
        Canvas(Modifier.size(30.dp, 16.dp)) {
            drawPath(Path().apply { moveTo(0f, -1f); lineTo(size.width, -1f); lineTo(size.width * 0.5f, size.height); close() }, Ink.moon)
        }
    }
}

/** Every letter with the byte values that stand for it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NumberTiles(text: String, numbersFirst: Boolean, modifier: Modifier = Modifier) {
    val all = letters(text)
    // Long messages get smaller tiles, so that they fit without scrolling on most phones.
    val small = all.size > 14
    val gap = if (small) 4.dp else 6.dp
    FlowRow(
        modifier.verticalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        all.forEachIndexed { i, letter ->
            val numbers = letter.encodeToByteArray().joinToString(" ") { (it.toInt() and 0xFF).toString() }
            Column(
                Modifier.pop(i).background(Ink.moon, RoundedCornerShape(12.dp, 12.dp, 18.dp, 18.dp))
                    .widthIn(min = if (small) 36.dp else 46.dp, max = 150.dp)
                    .padding(horizontal = 5.dp, vertical = if (small) 1.dp else 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (numbersFirst) {
                    Words(numbers, size = if (small) 15.sp else 19.sp, weight = 800, color = Ink.teal)
                } else {
                    Words(if (letter == " ") "␣" else letter, size = if (small) 16.sp else 22.sp, weight = 800)
                    Words(numbers, size = if (small) 11.sp else 14.sp, weight = 700, color = Ink.ember)
                }
            }
        }
    }
}

@Composable
fun SealScene(packet: Packet, checking: Boolean, modifier: Modifier = Modifier) {
    val drop = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(350)
        drop.animateTo(1f, spring(0.5f, 260f))
    }
    val good = packet.sealOk
    Column(modifier, Arrangement.Center, Alignment.CenterHorizontally) {
        Canvas(Modifier.weight(1f, fill = false).size(170.dp)) {
            val wax = if (!checking) Ink.ember else if (good) Ink.teal else Ink.night
            val size1 = size.minDimension
            val grow = 2.2f - 1.2f * drop.value
            val c = center
            val r = size1 * 0.40f * grow
            val alpha = drop.value.coerceIn(0f, 1f)
            val edge = Path()
            for (i in 0..72) {
                val a = i / 72f * 2 * PI.toFloat()
                val d = r * (1f + 0.07f * sin(a * 12))
                val at = c + Offset(cos(a) * d, sin(a) * d)
                if (i == 0) edge.moveTo(at.x, at.y) else edge.lineTo(at.x, at.y)
            }
            drawPath(edge, wax, alpha)
            drawCircle(Ink.moon, r * 0.76f, c, alpha * 0.9f, Stroke(r * 0.05f))
            sealBat(c, r * 0.6f, alpha)
        }
        Words(
            hex(packet.seal).chunked(4).joinToString(" "),
            Modifier.padding(top = 6.dp).background(Ink.moon, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 6.dp),
            size = 18.sp, weight = 700,
        )
    }
}

private fun DrawScope.sealBat(c: Offset, r: Float, alpha: Float) {
    fun at(x: Float, y: Float) = c + Offset(x * r, y * r)
    drawPath(Path().apply {
        val points = listOf(
            0f to -0.25f, 0.2f to -0.62f, 0.3f to -0.15f, 1f to -0.35f, 0.82f to 0.35f, 0.5f to 0.12f, 0.25f to 0.45f,
            0f to 0.7f,
        )
        points.forEachIndexed { i, (x, y) -> at(x, y).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } }
        points.reversed().forEach { (x, y) -> at(-x, y).let { lineTo(it.x, it.y) } }
        close()
    }, Ink.moon, alpha)
}

private val partColors = mapOf(
    Packet.Part.LABEL to Ink.night,
    Packet.Part.SEAL to Ink.ember,
    Packet.Part.TEXT to Ink.moon,
    Packet.Part.EMPTY to Color(0x55FFF6E3),
    Packet.Part.CHECK to Ink.teal,
)

/** The real parcel, one square per byte, then the spare bytes that ggwave adds. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ParcelScene(packet: Packet, modifier: Modifier = Modifier) {
    val clock = seconds()
    val total = packet.bytes.size + packet.spareBytes
    Column(modifier, Arrangement.Center, Alignment.CenterHorizontally) {
        Canvas(
            Modifier.weight(1f, fill = false).widthIn(max = 320.dp).fillMaxWidth().fillMaxSize()
                .semantics { contentDescription = "A parcel of ${packet.bytes.size} bytes and ${packet.spareBytes} spare bytes" },
        ) {
            val time = clock.value
            val perRow = 10
            val rows = (total + perRow - 1) / perRow
            val cell = minOf(size.width / perRow, size.height / rows)
            val left = (size.width - cell * perRow) / 2
            val top = (size.height - cell * rows) / 2
            for (i in 0 until total) {
                val age = ((time - i * 0.018f) * 5f).coerceIn(0f, 1f)
                if (age == 0f) continue
                val at = Offset(left + i % perRow * cell, top + i / perRow * cell - (1 - age) * cell * 3)
                val box = Rect(at + Offset(cell * 0.07f, cell * 0.07f), Size(cell * 0.86f, cell * 0.82f))
                if (i < packet.bytes.size) {
                    sticker(box, partColors.getValue(packet.partOf(i)), cell * 0.24f)
                } else {
                    drawRoundRect(Ink.night, box.topLeft, box.size, CornerRadius(cell * 0.24f), Stroke(cell * 0.07f))
                }
            }
        }
        FlowRow(
            Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        ) {
            Key("label", Ink.night)
            Key("seal", Ink.ember)
            Key("your words", Ink.moon)
            Key("damage check", Ink.teal)
            Key("spare", null)
        }
    }
}

@Composable
private fun Key(name: String, color: Color?) = Row(verticalAlignment = Alignment.CenterVertically) {
    Canvas(Modifier.size(13.dp)) {
        val round = CornerRadius(size.width * 0.3f)
        if (color != null) drawRoundRect(color, cornerRadius = round)
        else drawRoundRect(Ink.night, Offset(1f, 1f), Size(size.width - 2, size.height - 2), round, Stroke(size.width * 0.14f))
    }
    Spacer(Modifier.width(5.dp))
    Words(name, size = 14.sp, weight = 700)
}

/**
 * The notes that are really in the sound: time runs right and pitch runs up, like a music box roll.
 * [reveal] is how many seconds a full roll takes to appear, or null to show it at once.
 */
@Composable
fun NoteRoll(notes: List<FloatArray>, description: String, modifier: Modifier = Modifier, reveal: Float? = null) {
    val clock = seconds()
    Canvas(modifier.fillMaxSize().semantics { contentDescription = description }) {
        sticker(Rect(Offset.Zero, Size(size.width, size.height - 8.dp.toPx())), Ink.moon, 22.dp.toPx())
        if (notes.isEmpty()) return@Canvas
        val pad = 14.dp.toPx()
        val width = size.width - pad * 2
        val height = size.height - pad * 2 - 8.dp.toPx()
        val slot = width / maxOf(notes.size, 8)
        val head = if (reveal == null) notes.size.toFloat() else clock.value / reveal * notes.size
        val hues = listOf(Ink.ember, Ink.teal, Color(0xFF6B4FC8))
        notes.forEachIndexed { x, column ->
            if (x > head) return@forEachIndexed
            val fresh = (1f - (head - x) / 2f).coerceIn(0f, 1f)
            column.forEachIndexed { row, power ->
                if (power < 0.12f) return@forEachIndexed
                val h = height / Notes.ROWS
                val tall = maxOf(h * 1.5f, 4.dp.toPx()) * (1 + fresh * 0.9f)
                val y = pad + height - (row + 0.5f) * h
                drawRoundRect(
                    hues[row * hues.size / Notes.ROWS],
                    Offset(pad + x * slot + slot * 0.08f, y - tall / 2),
                    Size(slot * 0.84f, tall),
                    CornerRadius(tall / 2),
                    alpha = 0.35f + 0.65f * power,
                )
            }
        }
        if (reveal != null && head < notes.size) {
            val x = pad + head * slot
            drawLine(Ink.night, Offset(x, pad * 0.6f), Offset(x, pad * 1.4f + height), 3.dp.toPx())
        }
    }
}

/** What the microphone hears right now in the modem's band. */
@Composable
fun LiveBars(bars: FloatArray, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxSize().semantics { contentDescription = "Live sound from the microphone" }) {
        val count = bars.size / 2
        val slot = size.width / count
        for (i in 0 until count) {
            val level = maxOf(bars[i * 2], bars[i * 2 + 1])
            val h = maxOf(slot * 0.62f, size.height * level)
            drawRoundRect(Ink.night, Offset(i * slot + slot * 0.19f, size.height - h), Size(slot * 0.62f, h), CornerRadius(slot * 0.31f))
        }
    }
}

/** Sound rings leaving the bat's mouth. */
@Composable
fun Rings(inward: Boolean, modifier: Modifier = Modifier) {
    val clock = seconds()
    Canvas(modifier.clipToBounds()) {
        val time = clock.value
        val c = Offset(size.width / 2, size.height * 0.68f)
        val reach = size.maxDimension * 0.75f
        for (i in 0 until 5) {
            val phase = (time * 0.7f + i / 5f) % 1f
            val at = if (inward) 1f - phase else phase
            drawCircle(Ink.moon, reach * (0.15f + 0.85f * at), c, (1f - at) * 0.9f, Stroke(6.dp.toPx()))
        }
    }
}

@Composable
fun CheckScene(packet: Packet, modifier: Modifier = Modifier) {
    val worked = "%04X".format(Packet.crc16(packet.bytes, packet.bytes.size - 2))
    val written = "%04X".format(packet.check)
    Column(modifier, Arrangement.Center, Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CheckCard("on the parcel", written, 0)
            Words(if (packet.checkOk) "=" else "≠", Modifier.padding(horizontal = 12.dp).pop(12), size = 44.sp, weight = 800)
            CheckCard("Eeko's own sum", worked, 6)
        }
    }
}

@Composable
private fun CheckCard(name: String, value: String, turn: Int) = Column(
    Modifier.pop(turn).background(Ink.moon, RoundedCornerShape(18.dp, 18.dp, 28.dp, 28.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    Words(name, size = 14.sp, weight = 700)
    Words(value, size = 34.sp, weight = 800, color = Ink.teal)
}
