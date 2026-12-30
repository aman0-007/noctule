package io.github.aman0007.noctule.eeko

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private class Scene(val key: Any, val title: String, val line: String, val sky: Color, val bat: Mood)

@Composable
fun EekoScreen(eeko: Eeko, onSend: (String) -> Unit, onListen: () -> Unit, startTalking: Boolean = true) {
    var talking by rememberSaveable { mutableStateOf(startTalking) }
    var draft by rememberSaveable { mutableStateOf("") }
    val scene = if (talking) talkScene(eeko.talk) else listenScene(eeko.listen)
    val sky by animateColorAsState(scene.sky, tween(450), label = "sky")

    val view = LocalView.current
    val awake = eeko.listen.on || eeko.talk.busy
    DisposableEffect(awake) {
        view.keepScreenOn = awake
        onDispose { view.keepScreenOn = false }
    }

    Column(Modifier.fillMaxSize().background(sky)) {
        Column(
            Modifier.weight(1f).fillMaxWidth()
                .clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Next step") { eeko.skip() }
                .statusBarsPadding().padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Switch(talking) {
                if (it != talking) {
                    talking = it
                    if (it) eeko.reset() else eeko.stop()
                }
            }
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, horizontalAlignment = Alignment.CenterHorizontally) {
                Words(scene.title, Modifier.padding(top = 10.dp), size = 34.sp, weight = 800)
                Words(scene.line, Modifier.padding(top = 2.dp), size = 17.sp, weight = 500)
            }
            AnimatedContent(
                scene.key,
                Modifier.weight(1f).fillMaxWidth().padding(top = 12.dp),
                transitionSpec = {
                    (fadeIn(tween(220)) + scaleIn(spring(0.6f, 380f), 0.82f)) togetherWith fadeOut(tween(120))
                },
                contentAlignment = Alignment.Center,
                label = "scene",
            ) { key ->
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    val main = Modifier.weight(1f).fillMaxWidth()
                    when (key) {
                        is TalkStep -> TalkPicture(key, eeko, draft, main)
                        is ListenStep -> ListenPicture(key, eeko, main)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(130.dp), Alignment.BottomCenter) {
                val coat = if (talking) Ink.ember else Ink.teal
                Bat(scene.bat, coat, Modifier.height(130.dp).fillMaxWidth())
            }
        }
        Hill(eeko, talking, draft, { draft = it }, onSend, onListen)
    }
}

private fun talkScene(talk: Talk): Scene = when (talk.step) {
    TalkStep.WRITE -> Scene(talk.step, "Say something", "Eep will shout it to the other phone.", Ink.apricot, Mood.CALM)
    TalkStep.NUMBERS -> Scene(talk.step, "Letters to numbers", "Phones only understand numbers, so every letter gets its own.", Ink.butter, Mood.BUSY)
    TalkStep.SEAL -> Scene(talk.step, "Seal it", "This code is worked out from your words. Change one letter and it no longer fits.", Ink.rose, Mood.BUSY)
    TalkStep.PACK -> Scene(
        talk.step, "Pack it",
        "Everything goes into one ${talk.packet?.bytes?.size}-byte parcel, with ${talk.packet?.spareBytes} spare bytes to repair damage.",
        Ink.sky, Mood.BUSY,
    )
    TalkStep.NOTES -> Scene(talk.step, "Numbers to notes", "Each column is a chord. All of them are too high for most people to hear.", Ink.lilac, Mood.BUSY)
    TalkStep.SHOUT -> Scene(talk.step, "Eeeep!", if (talk.busy && talk.attempt > 1) "No answer yet. Trying again (${talk.attempt})." else if (talk.busy) "The sound is in the air right now." else "This is the sound that Eep made.", Ink.apricot, Mood.SHOUT)
    TalkStep.ANSWER -> when (talk.answer) {
        Answer.WAITING -> Scene(talk.step, "Any answer?", "Eep is listening for Eeko's reply.", Ink.sky, Mood.LISTEN)
        Answer.YES -> Scene(talk.step, "It got there!", "Eeko checked the message and answered, also by sound.", Ink.mint, Mood.HAPPY)
        Answer.NONE -> Scene(talk.step, "No answer", "Put the phones closer, check that the other one is listening, and try again.", Ink.rose, Mood.SAD)
        Answer.CANNOT_HEAR -> Scene(talk.step, "Sent!", "Allow the microphone if you want Eep to hear the answer.", Ink.butter, Mood.CALM)
    }
}

private fun listenScene(listen: Listen): Scene = when (listen.step) {
    ListenStep.WAIT -> when {
        !listen.on -> Scene(listen.step, "Wake up Eeko", "Eeko listens for messages from the other phone.", Ink.sky, Mood.CALM)
        listen.missed -> Scene(listen.step, "What was that?", "Eeko heard something but couldn't read it. Still listening.", Ink.butter, Mood.LISTEN)
        else -> Scene(listen.step, "All ears", "Now send a message from the other phone.", Ink.sky, Mood.LISTEN)
    }
    ListenStep.HEAR -> Scene(listen.step, "I hear something!", "These are the notes coming in through the microphone.", Ink.lilac, Mood.LISTEN)
    ListenStep.NUMBERS -> Scene(listen.step, "Notes to numbers", "Eeko worked out which number each chord stands for.", Ink.butter, Mood.BUSY)
    ListenStep.CHECK ->
        if (listen.packet?.checkOk != false) {
            Scene(listen.step, "Nothing broken", "Eeko adds the parcel up again. Both sums match.", Ink.sky, Mood.BUSY)
        } else {
            Scene(listen.step, "It got damaged", "The sums don't match, so Eeko throws the parcel away.", Ink.rose, Mood.SAD)
        }
    ListenStep.SEAL ->
        if (listen.packet?.sealOk != false) {
            Scene(listen.step, "The seal fits", "Nobody changed the words on the way.", Ink.rose, Mood.BUSY)
        } else {
            Scene(listen.step, "Wrong seal", "These words were changed or not sent by Eep.", Ink.rose, Mood.SAD)
        }
    ListenStep.MESSAGE -> Scene(listen.step, "Message for you", "Eeko has already told Eep that it arrived.", Ink.mint, Mood.HAPPY)
}

@Composable
private fun TalkPicture(step: TalkStep, eeko: Eeko, draft: String, modifier: Modifier) {
    val packet = eeko.talk.packet
    val seconds = eeko.talk.notes.size * Notes.COLUMN / 48_000f
    Box(modifier, Alignment.Center) {
        when {
            step == TalkStep.WRITE || packet == null -> Bubble(draft.ifEmpty { "…" }, Modifier.align(Alignment.BottomCenter))
            step == TalkStep.NUMBERS -> NumberTiles(packet.text, numbersFirst = false)
            step == TalkStep.SEAL -> SealScene(packet, checking = false)
            step == TalkStep.PACK -> ParcelScene(packet)
            step == TalkStep.NOTES -> NoteRoll(eeko.talk.notes, "The notes of your message", reveal = 2f)
            step == TalkStep.SHOUT -> {
                Rings(inward = false, Modifier.fillMaxSize())
                NoteRoll(eeko.talk.notes, "The notes being played", Modifier.heightIn(max = 220.dp), reveal = seconds)
            }
            else -> when (eeko.talk.answer) {
                Answer.WAITING -> Rings(inward = true, Modifier.fillMaxSize())
                else -> Bubble(packet.text, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

@Composable
private fun ListenPicture(step: ListenStep, eeko: Eeko, modifier: Modifier) {
    val packet = eeko.listen.packet
    Box(modifier, Alignment.Center) {
        when {
            step == ListenStep.WAIT -> if (eeko.listen.on) {
                Rings(inward = true, Modifier.fillMaxSize())
                LiveBars(eeko.bars, Modifier.heightIn(max = 150.dp).align(Alignment.BottomCenter))
            }
            step == ListenStep.HEAR -> NoteRoll(eeko.listen.notes, "The notes Eeko heard", Modifier.heightIn(max = 260.dp))
            packet == null -> Unit
            step == ListenStep.NUMBERS -> NumberTiles(packet.text, numbersFirst = true)
            step == ListenStep.CHECK -> CheckScene(packet)
            step == ListenStep.SEAL -> SealScene(packet, checking = true)
            else -> Bubble(packet.text, Modifier.align(Alignment.BottomCenter), popping = true)
        }
    }
}

@Composable
private fun Switch(talking: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.padding(top = 10.dp).background(Ink.night, CircleShape).padding(4.dp)) {
        for ((name, isTalk) in listOf("Talk" to true, "Listen" to false)) {
            val on = talking == isTalk
            Box(
                Modifier.clip(CircleShape).background(if (on) Ink.moon else Color.Transparent)
                    .selectable(on, role = Role.Tab) { onChange(isTalk) }
                    .heightIn(min = 44.dp).padding(horizontal = 26.dp),
                Alignment.Center,
            ) { Words(name, size = 18.sp, weight = 700, color = if (on) Ink.night else Ink.moon) }
        }
    }
}

/** The dark ground with the trail of steps and the controls. */
@Composable
private fun Hill(
    eeko: Eeko,
    talking: Boolean,
    draft: String,
    onDraft: (String) -> Unit,
    onSend: (String) -> Unit,
    onListen: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().background(Ink.night, RoundedCornerShape(topStart = 34.dp, topEnd = 34.dp))
            .navigationBarsPadding().imePadding().padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (talking) {
            val talk = eeko.talk
            Trail(TalkStep.entries.size, talk.step.ordinal, talk.packet != null && !talk.busy) { eeko.showTalk(TalkStep.entries[it]) }
        } else {
            val listen = eeko.listen
            Trail(ListenStep.entries.size, listen.step.ordinal, listen.packet != null && !listen.showing) { eeko.showListen(ListenStep.entries[it]) }
        }
        Spacer(Modifier.height(12.dp))
        eeko.problem?.let {
            Words(
                it,
                Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(16.dp)).background(Ink.rose)
                    .clickable(onClickLabel = "Dismiss") { eeko.clearProblem() }.padding(12.dp),
                size = 15.sp, weight = 700,
            )
        }
        if (talking) TalkControls(eeko, draft, onDraft, onSend) else ListenControls(eeko, onListen)
    }
}

@Composable
private fun TalkControls(eeko: Eeko, draft: String, onDraft: (String) -> Unit, onSend: (String) -> Unit) {
    val focus = LocalFocusManager.current
    val room = Packet.MAX_TEXT_BYTES - draft.encodeToByteArray().size
    val talk = eeko.talk
    val finished = talk.packet != null && !talk.busy
    val send = {
        if (draft.isNotBlank() && !talk.busy) {
            focus.clearFocus()
            onSend(draft.trim())
        }
    }
    when {
        talk.busy -> BigButton("Tap the picture to skip ahead", Ink.nightSoft, Ink.moon, enabled = false) {}
        finished -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton("Shout again", Ink.nightSoft, Ink.moon, Modifier.weight(1f)) { onSend(draft.trim()) }
            BigButton("New message", Ink.butter, Ink.night, Modifier.weight(1f)) {
                onDraft("")
                eeko.reset()
            }
        }
        else -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BasicTextField(
                draft,
                { new -> if (new.encodeToByteArray().size <= Packet.MAX_TEXT_BYTES || new.length < draft.length) onDraft(new.replace('\n', ' ')) },
                Modifier.weight(1f).semantics { contentDescription = "Your message" },
                textStyle = textStyle(20.sp, Ink.night),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                singleLine = true,
                cursorBrush = SolidColor(Ink.ember),
                decorationBox = { field ->
                    Row(
                        Modifier.background(Ink.moon, RoundedCornerShape(18.dp)).heightIn(min = 56.dp).padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.weight(1f)) {
                            if (draft.isEmpty()) Words("Type here", size = 20.sp, weight = 500, color = Ink.nightSoft)
                            field()
                        }
                        Words("$room", Modifier.semantics { contentDescription = "$room bytes left" }, size = 15.sp, weight = 700, color = Ink.nightSoft)
                    }
                },
            )
            BigButton("Send", Ink.butter, Ink.night, enabled = draft.isNotBlank()) { send() }
        }
    }
}

@Composable
private fun ListenControls(eeko: Eeko, onListen: () -> Unit) {
    // Not during the story, which should end with the message.
    eeko.lastMessage?.takeUnless { eeko.listen.showing }?.let {
        Words("Last message: $it", Modifier.padding(bottom = 10.dp), size = 16.sp, weight = 500, color = Ink.moon, maxLines = 2)
    }
    if (eeko.listen.on) BigButton("Stop listening", Ink.nightSoft, Ink.moon, Modifier.fillMaxWidth()) { eeko.stop() }
    else BigButton("Start listening", Ink.butter, Ink.night, Modifier.fillMaxWidth(), onClick = onListen)
}

@Composable
private fun BigButton(
    text: String,
    color: Color,
    ink: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) = Box(
    modifier.clip(RoundedCornerShape(18.dp, 18.dp, 26.dp, 26.dp)).background(if (enabled) color else Ink.nightSoft)
        .clickable(enabled, role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 20.dp),
    Alignment.Center,
) { Words(text, size = 18.sp, weight = 700, color = if (enabled) ink else Ink.moon) }

/** One footprint per step. When the story is over, each can be tapped to look at that step again. */
@Composable
private fun Trail(count: Int, current: Int, open: Boolean, onPick: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.Center, Alignment.CenterVertically) {
        for (i in 0 until count) {
            val size by animateDpAsState(if (i == current) 34.dp else 24.dp, spring(0.5f, 400f), label = "step")
            Box(
                Modifier.weight(1f).widthIn(max = 52.dp).height(44.dp).clip(RoundedCornerShape(12.dp)).clickable(open, onClickLabel = "Show step ${i + 1}") { onPick(i) }
                    .semantics { contentDescription = "Step ${i + 1} of $count" },
                Alignment.Center,
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val y = center.y
                    val stroke = 4.dp.toPx()
                    if (i > 0) drawLine(if (i <= current) Ink.butter else Ink.nightSoft, Offset(0f, y), Offset(center.x, y), stroke)
                    if (i < count - 1) drawLine(if (i < current) Ink.butter else Ink.nightSoft, Offset(center.x, y), Offset(this.size.width, y), stroke)
                }
                Box(Modifier.size(size).background(if (i <= current || open) Ink.butter else Ink.nightSoft, CircleShape), Alignment.Center) {
                    Words("${i + 1}", size = if (i == current) 18.sp else 13.sp, weight = 800, color = if (i <= current || open) Ink.night else Ink.moon)
                }
            }
        }
    }
}
