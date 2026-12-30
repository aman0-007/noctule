package io.github.aman0007.noctule.eeko

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** What is picked in the Tickets tab. */
class BoothChoice(game: Game, checking: Boolean, number: Long) {
    var game by mutableStateOf(game)
    var checking by mutableStateOf(checking)

    /** 0 while the field is empty. */
    var number by mutableLongStateOf(number)

    val role get() = if (checking) game.checker else game.holder
    val line get() = if (checking) game.checkerLine else game.holderLine

    /** What the number stands for, or null if this phone needs none. */
    val numberName get() = when {
        !checking && game == Game.ROOM -> "Room number"
        !checking -> "Your number"
        game == Game.ROLL_CALL -> "How many to call"
        else -> null
    }
    val maxNumber get() = if (checking) Booth.MAX_ROLL else Booth.MAX_NUMBER
    val ready get() = numberName == null || number in 1..maxNumber
}

@Composable
fun rememberBoothChoice(): BoothChoice {
    var saved by rememberSaveable { mutableStateOf("TICKET,false,1") }
    val (game, checking, number) = saved.split(',')
    val choice = remember { BoothChoice(Game.valueOf(game), checking.toBoolean(), number.toLong()) }
    SideEffect { saved = "${choice.game},${choice.checking},${choice.number}" }
    return choice
}

/** The list of numbers and what became of them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MarkTiles(marks: Map<Long, Mark>, modifier: Modifier = Modifier) {
    FlowRow(
        modifier.verticalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for ((id, mark) in marks.toSortedMap()) {
            val (name, color, ink) = look(mark)
            Column(
                Modifier.background(color, RoundedCornerShape(14.dp, 14.dp, 20.dp, 20.dp)).widthIn(min = 68.dp)
                    .padding(horizontal = 10.dp, vertical = 5.dp).semantics(mergeDescendants = true) {},
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Words("$id", size = 24.sp, weight = 800, color = ink)
                Words(name, size = 14.sp, weight = 700, color = ink)
            }
        }
    }
}

private fun look(mark: Mark) = when (mark) {
    Mark.CALLING -> Triple("calling", Ink.butter, Ink.night)
    Mark.SILENT -> Triple("no answer", Ink.moon, Ink.night)
    Mark.HERE -> Triple("here", Ink.teal, Ink.moon)
    Mark.USED -> Triple("used", Ink.moon, Ink.night)
    Mark.REFUSED -> Triple("refused", Ink.night, Ink.moon)
    Mark.MISSING -> Triple("missing", Ink.moon, Ink.night)
}

@Composable
fun BoothControls(booth: Booth, choice: BoothChoice, onStart: () -> Unit) {
    if (booth.show.on) return BigButton("Stop", Ink.nightSoft, Ink.moon, Modifier.fillMaxWidth()) { booth.stop() }
    if (booth.show.title.isNotEmpty()) {
        return Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton("Again", Ink.nightSoft, Ink.moon, Modifier.weight(1f), onClick = onStart)
            BigButton("Done", Ink.butter, Ink.night, Modifier.weight(1f)) { booth.stop() }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Pills(Game.entries, choice.game, { it.title }) { choice.game = it }
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Pills(listOf(false, true), choice.checking, { if (it) choice.game.checker else choice.game.holder }, Modifier.weight(1f)) {
                choice.checking = it
            }
            choice.numberName?.let { NumberField(it, choice) }
        }
        BigButton("Start", Ink.butter, Ink.night, Modifier.fillMaxWidth(), choice.ready, onStart)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Pills(options: List<T>, picked: T, name: (T) -> String, modifier: Modifier = Modifier, onPick: (T) -> Unit) = FlowRow(
    modifier,
    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    verticalArrangement = Arrangement.spacedBy(8.dp),
) {
    for (option in options) {
        val on = option == picked
        Box(
            Modifier.clip(CircleShape).background(if (on) Ink.moon else Ink.nightSoft)
                .selectable(on, role = Role.RadioButton) { onPick(option) }.heightIn(min = 48.dp).padding(horizontal = 16.dp),
            Alignment.Center,
        ) { Words(name(option), size = 16.sp, weight = 700, color = if (on) Ink.night else Ink.moon) }
    }
}

@Composable
private fun NumberField(name: String, choice: BoothChoice) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Words(name, size = 14.sp, weight = 700, color = Ink.moon)
    Spacer(Modifier.height(4.dp))
    BasicTextField(
        if (choice.number == 0L) "" else "${choice.number}",
        { new -> choice.number = new.filter(Char::isDigit).take(4).toLongOrNull()?.coerceAtMost(choice.maxNumber) ?: 0 },
        Modifier.widthIn(min = 96.dp, max = 96.dp).background(Ink.moon, RoundedCornerShape(16.dp))
            .padding(vertical = 10.dp).semantics { contentDescription = name },
        textStyle = textStyle(22.sp, Ink.night).copy(textAlign = TextAlign.Center),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        cursorBrush = SolidColor(Ink.ember),
    )
}
