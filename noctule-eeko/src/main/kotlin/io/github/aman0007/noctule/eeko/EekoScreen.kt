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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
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

enum class Tab(val title: String) { TALK("Talk"), LISTEN("Listen"), TICKETS("Tickets") }

private class Scene(val key: Any, val title: String, val line: String, val sky: Color, val bat: Mood)

@Composable
fun EekoScreen(
    eeko: Eeko,
    booth: Booth,
    stage: Stage,
    /** Runs the action once the app may use the microphone. */
    withMicrophone: (() -> Unit) -> Unit,
    startTab: Tab = Tab.TALK,
) {
    var tab by rememberSaveable { mutableStateOf(startTab) }
    val choice = rememberBoothChoice()
    var draft by rememberSaveable { mutableStateOf("") }
    val scene = when (tab) {
        Tab.TALK -> talkScene(eeko.talk)
        Tab.LISTEN -> listenScene(eeko.listen)
        Tab.TICKETS -> boothScene(booth.show, choice)
    }
    val sky by animateColorAsState(scene.sky, tween(450), label = "sky")

    val view = LocalView.current
    val awake = eeko.listen.on || eeko.talk.busy || booth.show.on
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
            Switch(tab) {
                if (it != tab) {
                    tab = it
                    when (it) {
                        Tab.TALK -> eeko.reset()
                        Tab.LISTEN -> eeko.stop()
                        Tab.TICKETS -> booth.stop()
                    }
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
                        else -> BoothPicture(booth.show, main)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(130.dp), Alignment.BottomCenter) {
                val coat = if (tab == Tab.TALK || tab == Tab.TICKETS && !choice.checking) Ink.ember else Ink.teal
                Bat(scene.bat, coat, Modifier.height(130.dp).fillMaxWidth())
            }
        }
        Hill(stage) {
            when (tab) {
                Tab.TALK -> {
                    Trail(TalkStep.entries.size, eeko.talk.step.ordinal, eeko.talk.told) { eeko.showTalk(TalkStep.entries[it]) }
                    TalkControls(eeko, draft, { draft = it }) { text -> withMicrophone { eeko.send(text) } }
                }
                Tab.LISTEN -> {
                    Trail(ListenStep.entries.size, eeko.listen.step.ordinal, eeko.listen.told) { eeko.showListen(ListenStep.entries[it]) }
                    ListenControls(eeko) { withMicrophone(eeko::startListening) }
                }
                Tab.TICKETS -> BoothControls(booth, choice) {
                    withMicrophone { booth.start(choice.game, choice.checking, choice.number) }
                }
            }
        }
    }
}

private fun talkScene(talk: Talk): Scene {
    val parcel = talk.parcels.firstOrNull()
    val many = talk.parcels.size > 1
    return when (talk.step) {
        TalkStep.WRITE -> Scene(talk.step, "Say something", "Eep will shout it to the other phone.", Ink.apricot, Mood.CALM)
        TalkStep.NUMBERS -> Scene(talk.step, "Letters to numbers", "Phones only understand numbers, so every letter gets its own.", Ink.butter, Mood.BUSY)
        TalkStep.STAMP -> Scene(talk.step, "Number it", "Eep may have to shout more than once. The number shows that it is the same message.", Ink.rose, Mood.BUSY)
        TalkStep.PACK -> Scene(
            talk.step, "Pack it",
            if (many) "Too long for one parcel, so it goes in ${talk.parcels.size}. This is the first."
            else "Everything goes into one ${parcel?.bytes?.size}-byte parcel, with ${parcel?.spareBytes} spare bytes to repair damage.",
            Ink.sky, Mood.BUSY,
        )
        TalkStep.NOTES -> Scene(talk.step, "Numbers to notes", "Each column is a chord. All of them are too high for most people to hear.", Ink.lilac, Mood.BUSY)
        TalkStep.SHOUT ->
            if (talk.waiting) Scene(talk.step, "Wait for it", "Eep waits for a quiet moment.", Ink.sky, Mood.LISTEN)
            else Scene(talk.step, "Eeeep!", shoutLine(talk), Ink.apricot, Mood.SHOUT)
        TalkStep.ANSWER -> when (talk.answer) {
            Answer.WAITING -> Scene(talk.step, "Any answer?", "Eep is listening for Eeko's reply.", Ink.sky, Mood.LISTEN)
            Answer.YES -> Scene(talk.step, "It got there!", "Eeko checked the message and answered, also by sound.", Ink.mint, Mood.HAPPY)
            Answer.NONE -> Scene(talk.step, "No answer", "Put the phones closer, check that the other one is listening, and try again.", Ink.rose, Mood.SAD)
            Answer.TOO_LOUD -> Scene(talk.step, "Too loud", "Other phones or sounds kept Eep from talking. Try again in a moment.", Ink.rose, Mood.SAD)
        }
    }
}

private fun shoutLine(talk: Talk): String {
    val part = if (talk.parcels.size > 1) "Part ${talk.part + 1} of ${talk.parcels.size}. " else ""
    return part + when {
        !talk.busy -> "This is the sound that Eep made."
        talk.attempt > 2 -> "Trying again (${talk.attempt}), louder, and sometimes slower."
        talk.attempt > 1 -> "No answer yet. Trying again (${talk.attempt}), louder."
        else -> "The sound is in the air right now."
    }
}

private fun listenScene(listen: Listen): Scene = when (listen.step) {
    ListenStep.WAIT -> when {
        !listen.on -> Scene(listen.step, "Wake up Eeko", "Eeko listens for messages from the other phone.", Ink.sky, Mood.CALM)
        listen.paused != null -> Scene(listen.step, "Hold on", "${listen.paused} Eeko will listen again by itself.", Ink.butter, Mood.SAD)
        listen.progress != null -> Scene(listen.step, "A long one!", "Part ${listen.progress} is here. Eeko waits for the rest.", Ink.lilac, Mood.LISTEN)
        listen.missed -> Scene(listen.step, "What was that?", "Eeko heard something but couldn't read it. Still listening.", Ink.butter, Mood.LISTEN)
        else -> Scene(listen.step, "All ears", "Now send a message from the other phone.", Ink.sky, Mood.LISTEN)
    }
    ListenStep.HEAR -> Scene(listen.step, "I hear something!", "These are the notes coming in through the microphone.", Ink.lilac, Mood.LISTEN)
    ListenStep.NUMBERS -> Scene(listen.step, "Notes to numbers", "Eeko worked out which number each chord stands for.", Ink.butter, Mood.BUSY)
    ListenStep.CHECK -> Scene(listen.step, "Nothing broken", "Eeko adds the parcel up again. Both sums match.", Ink.sky, Mood.BUSY)
    ListenStep.STAMP -> Scene(listen.step, "It's a new one", "Eeko has not heard this number lately, so it is not a repeat.", Ink.rose, Mood.BUSY)
    ListenStep.MESSAGE -> Scene(listen.step, "Message for you", "Eeko has already told Eep that it arrived.", Ink.mint, Mood.HAPPY)
}

private fun boothScene(show: Show, choice: BoothChoice): Scene {
    // One picture for the whole game, so that the list does not blink at each change.
    val key = BoothPicture
    return when {
        show.title.isEmpty() -> Scene(key, choice.game.title, choice.line, Ink.lilac, Mood.CALM)
        show.paused != null -> Scene(key, "Hold on", "${show.paused} It goes on by itself.", Ink.butter, Mood.SAD)
        else -> Scene(key, show.title, show.line, skies.getValue(show.mood), show.mood)
    }
}

private object BoothPicture

@Composable
private fun BoothPicture(show: Show, modifier: Modifier) = Box(modifier, Alignment.Center) {
    if (show.on && show.paused == null) Rings(inward = show.mood != Mood.SHOUT, Modifier.fillMaxSize())
    MarkTiles(show.marks)
}

private val skies = mapOf(
    Mood.CALM to Ink.lilac, Mood.BUSY to Ink.butter, Mood.SHOUT to Ink.apricot,
    Mood.LISTEN to Ink.sky, Mood.HAPPY to Ink.mint, Mood.SAD to Ink.rose,
)

@Composable
private fun TalkPicture(step: TalkStep, eeko: Eeko, draft: String, modifier: Modifier) {
    val talk = eeko.talk
    val parcel = talk.parcels.firstOrNull()
    val notes = talk.notes.getOrElse(talk.part) { emptyList() }
    val seconds = notes.size * Notes.COLUMN / 48_000f
    Box(modifier, Alignment.Center) {
        when {
            step == TalkStep.WRITE || parcel == null -> Bubble(draft.ifEmpty { "…" }, Modifier.align(Alignment.BottomCenter))
            step == TalkStep.NUMBERS -> NumberTiles(talk.text, numbersFirst = false)
            step == TalkStep.STAMP -> StampScene(parcel.number, checking = false)
            step == TalkStep.PACK -> ParcelScene(parcel)
            step == TalkStep.NOTES -> NoteRoll(talk.notes.first(), "The notes of your message", reveal = 2f)
            step == TalkStep.SHOUT && talk.waiting -> Rings(inward = true, Modifier.fillMaxSize())
            step == TalkStep.SHOUT -> {
                Rings(inward = false, Modifier.fillMaxSize())
                NoteRoll(notes, "The notes being played", Modifier.heightIn(max = 220.dp), reveal = seconds)
            }
            talk.answer == Answer.WAITING -> Rings(inward = true, Modifier.fillMaxSize())
            else -> Bubble(talk.text, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun ListenPicture(step: ListenStep, eeko: Eeko, modifier: Modifier) {
    val listen = eeko.listen
    val parcel = listen.parcels.lastOrNull()
    Box(modifier, Alignment.Center) {
        when {
            step == ListenStep.WAIT -> if (listen.on && listen.paused == null) {
                Rings(inward = true, Modifier.fillMaxSize())
                LiveBars(eeko.bars, Modifier.heightIn(max = 150.dp).align(Alignment.BottomCenter))
            }
            step == ListenStep.HEAR -> NoteRoll(listen.notes, "The notes Eeko heard", Modifier.heightIn(max = 260.dp))
            parcel == null -> Unit
            step == ListenStep.NUMBERS -> NumberTiles(listen.text, numbersFirst = true)
            step == ListenStep.CHECK -> CheckScene(parcel)
            step == ListenStep.STAMP -> StampScene(parcel.number, checking = true)
            else -> Bubble(listen.text, Modifier.align(Alignment.BottomCenter), popping = true)
        }
    }
}

@Composable
private fun Switch(current: Tab, onChange: (Tab) -> Unit) {
    Row(Modifier.padding(top = 10.dp).background(Ink.night, CircleShape).padding(4.dp)) {
        for (tab in Tab.entries) {
            val on = tab == current
            Box(
                Modifier.clip(CircleShape).background(if (on) Ink.moon else Color.Transparent)
                    .selectable(on, role = Role.Tab) { onChange(tab) }
                    .heightIn(min = 44.dp).padding(horizontal = 20.dp),
                Alignment.Center,
            ) { Words(tab.title, size = 18.sp, weight = 700, color = if (on) Ink.night else Ink.moon) }
        }
    }
}

/** The dark ground with the controls, and whatever went wrong above them. */
@Composable
private fun Hill(stage: Stage, controls: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Ink.night, RoundedCornerShape(topStart = 34.dp, topEnd = 34.dp))
            .navigationBarsPadding().imePadding().padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        stage.problem?.let {
            Words(
                it,
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Ink.rose)
                    .clickable(onClickLabel = "Dismiss") { stage.clearProblem() }.padding(12.dp),
                size = 15.sp, weight = 700,
            )
        }
        controls()
    }
}

@Composable
private fun TalkControls(eeko: Eeko, draft: String, onDraft: (String) -> Unit, onSend: (String) -> Unit) {
    val focus = LocalFocusManager.current
    val room = Eeko.MAX_TEXT_BYTES - draft.encodeToByteArray().size
    val talk = eeko.talk
    val send = {
        if (draft.isNotBlank() && !talk.busy) {
            focus.clearFocus()
            onSend(draft.trim())
        }
    }
    when {
        talk.busy -> BigButton("Tap the picture to skip ahead", Ink.nightSoft, Ink.moon, enabled = false) {}
        talk.told -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton("Shout again", Ink.nightSoft, Ink.moon, Modifier.weight(1f)) { onSend(draft.trim()) }
            BigButton("New message", Ink.butter, Ink.night, Modifier.weight(1f)) {
                onDraft("")
                eeko.reset()
            }
        }
        else -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BasicTextField(
                draft,
                { new -> if (new.encodeToByteArray().size <= Eeko.MAX_TEXT_BYTES || new.length < draft.length) onDraft(new.replace('\n', ' ')) },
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
        Words("Last message: $it", size = 16.sp, weight = 500, color = Ink.moon, maxLines = 2)
    }
    if (eeko.listen.on) BigButton("Stop listening", Ink.nightSoft, Ink.moon, Modifier.fillMaxWidth()) { eeko.stop() }
    else BigButton("Start listening", Ink.butter, Ink.night, Modifier.fillMaxWidth(), onClick = onListen)
}

@Composable
fun BigButton(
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
