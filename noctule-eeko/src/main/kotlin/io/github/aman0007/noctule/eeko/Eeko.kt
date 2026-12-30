package io.github.aman0007.noctule.eeko

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.session.MessageSession
import io.github.aman0007.noctule.core.session.SendProgress
import io.github.aman0007.noctule.core.session.SendResult
import io.github.aman0007.noctule.core.session.SendStep
import io.github.aman0007.noctule.core.session.TextEvent
import kotlin.math.log10
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class TalkStep { WRITE, NUMBERS, STAMP, PACK, NOTES, SHOUT, ANSWER }

enum class ListenStep { WAIT, HEAR, NUMBERS, CHECK, STAMP, MESSAGE }

enum class Answer { WAITING, YES, NONE, TOO_LOUD }

data class Talk(
    val step: TalkStep = TalkStep.WRITE,
    val text: String = "",
    /** One, or several for a long text. */
    val parcels: List<Parcel> = emptyList(),
    /** The notes of each parcel. */
    val notes: List<List<FloatArray>> = emptyList(),
    /** Which parcel is on its way, from 0. */
    val part: Int = 0,
    /** Starts at 1 for each parcel. */
    val attempt: Int = 1,
    /** Eep waits for other sounds to stop. */
    val waiting: Boolean = false,
    val answer: Answer = Answer.WAITING,
    val busy: Boolean = false,
) {
    val told get() = parcels.isNotEmpty() && !busy
}

data class Listen(
    val on: Boolean = false,
    val step: ListenStep = ListenStep.WAIT,
    val text: String = "",
    val parcels: List<Parcel> = emptyList(),
    val notes: List<FloatArray> = emptyList(),
    /** Something arrived, but nothing could be read from it. */
    val missed: Boolean = false,
    /** "2 of 4" while a long text is arriving. */
    val progress: String? = null,
    /** Why the microphone is away, for example during a phone call. */
    val paused: String? = null,
    /** A text was read and its story is being shown. */
    val showing: Boolean = false,
) {
    val told get() = parcels.isNotEmpty() && !showing
}

/**
 * Tells the story of a text on its way from phone to phone. The SDK's [MessageSession] does the
 * talking and listening. The story is slowed down so that people can follow it, but every value in it
 * comes from the real transmission. Use from the main thread.
 */
class Eeko(private val scope: CoroutineScope, private val radio: Radio, private val stage: Stage) {
    var talk by mutableStateOf(Talk())
        private set
    var listen by mutableStateOf(Listen())
        private set

    /** Loudness per row from 0 to 1, live from the microphone. */
    var bars by mutableStateOf(FloatArray(Notes.ROWS))
        private set

    /** The latest text received, kept while Eeko goes on listening. */
    var lastMessage by mutableStateOf<String?>(null)
        private set

    private val texts = MessageSession(
        radio.modem, radio.port, radio.newSensor(), clock = radio.clock, dispatcher = radio.dispatcher,
    )
    private val skips = Channel<Unit>(Channel.CONFLATED)

    /** Moves the story to its next step without waiting. */
    fun skip() {
        skips.trySend(Unit)
    }

    fun showTalk(step: TalkStep) {
        if (talk.told || step == TalkStep.WRITE && !talk.busy) talk = talk.copy(step = step)
    }

    fun showListen(step: ListenStep) {
        if (listen.told) listen = listen.copy(step = step)
    }

    fun reset() = stage.start(needsSound = false) { talk = Talk() }

    fun send(text: String) = stage.start {
        val message = texts.prepare(text)
        val notes = withContext(radio.dispatcher) {
            message.frames.map { Notes.picture(radio.modem.encode(it.encode(), ModemProfile.DEFAULT)) }
        }
        talk = Talk(text = text, parcels = message.frames.map(::Parcel), notes = notes, busy = true)
        try {
            for (step in listOf(TalkStep.NUMBERS, TalkStep.STAMP, TalkStep.PACK, TalkStep.NOTES)) {
                talk = talk.copy(step = step)
                pause(TALK_STEP_MS)
            }
            talk = talk.copy(step = TalkStep.SHOUT, waiting = true)
            val answer = when (val result = texts.send(message) { scope.launch { show(it) } }) {
                SendResult.Delivered, SendResult.Sent -> Answer.YES
                SendResult.NoReply -> Answer.NONE
                SendResult.ChannelBusy -> Answer.TOO_LOUD
                is SendResult.Failed -> throw result.cause
            }
            talk = talk.copy(step = TalkStep.ANSWER, answer = answer)
        } catch (e: Throwable) {
            talk = talk.copy(step = TalkStep.WRITE)
            throw e
        } finally {
            talk = talk.copy(busy = false)
        }
    }

    private fun show(progress: SendProgress) {
        if (!talk.busy) return
        talk = talk.copy(
            step = if (progress.step == SendStep.LISTENING) TalkStep.ANSWER else TalkStep.SHOUT,
            waiting = progress.step == SendStep.WAITING,
            part = progress.part - 1,
            attempt = progress.attempt,
        )
    }

    fun startListening() = stage.start {
        listen = Listen(on = true)
        try {
            coroutineScope {
                val detector = Detector()
                launch { radio.interruption.collect { listen = listen.copy(paused = it?.advice) } }
                launch {
                    sounds().collect { sound ->
                        bars = FloatArray(Notes.ROWS) { loudness(sound.rows[it]) }
                        if (!listen.showing) follow(detector, detector.process(sound.rows, sound.notes))
                    }
                }
                var story: Job? = null
                radio.resuming(texts.events()).collect { event ->
                    val notes = detector.takePicture()
                    when (event) {
                        is TextEvent.TextHeard -> {
                            lastMessage = event.text
                            story?.cancel()
                            story = launch { tell(event, notes) }
                        }
                        is TextEvent.PartHeard -> if (!listen.showing) await("${event.part} of ${event.parts}")
                        // Eep missed the answer. The SDK has answered again, and the story was already told.
                        is TextEvent.Repeated -> if (!listen.showing) await(listen.progress)
                    }
                }
            }
        } finally {
            listen = listen.copy(on = false, showing = false, paused = null)
            bars = FloatArray(Notes.ROWS)
        }
    }

    private fun follow(detector: Detector, change: Detector.Change?) {
        when (change) {
            Detector.Change.STARTED -> listen = listen.copy(step = ListenStep.HEAR, notes = emptyList(), parcels = emptyList())
            Detector.Change.ENDED -> await(listen.progress, missed = true)
            null -> if (detector.hearing) listen = listen.copy(notes = detector.picture)
        }
    }

    private fun await(progress: String?, missed: Boolean = false) {
        listen = Listen(on = true, progress = progress, missed = missed, paused = listen.paused)
    }

    private suspend fun tell(message: TextEvent.TextHeard, notes: List<FloatArray>) {
        listen = Listen(
            on = true, step = ListenStep.HEAR, text = message.text, parcels = message.frames.map(::Parcel),
            notes = notes, showing = true, paused = listen.paused,
        )
        pause(HEARD_MS)
        for (step in listOf(ListenStep.NUMBERS, ListenStep.CHECK, ListenStep.STAMP)) {
            listen = listen.copy(step = step)
            pause(LISTEN_STEP_MS)
        }
        listen = listen.copy(step = ListenStep.MESSAGE)
        // Stay on the ending for a while before a new sound may replace it.
        pause(ENDING_MS)
        listen = listen.copy(showing = false)
    }

    fun stop() = stage.start(needsSound = false) { listen = Listen() }

    private class Sound(val rows: FloatArray, val notes: Boolean)

    private fun sounds(): Flow<Sound> {
        val sensor = radio.newSensor()
        return radio.sound.map { chunk ->
            Sound(Notes.glance(chunk.samples, chunk.length), sensor.process(chunk.samples, chunk.length).busy)
        }.flowOn(radio.dispatcher)
    }

    private suspend fun pause(ms: Long) {
        skips.tryReceive()
        withTimeoutOrNull(ms.milliseconds) { skips.receive() }
    }

    companion object {
        const val MAX_TEXT_BYTES = MessageSession.MAX_TEXT_BYTES
        private const val TALK_STEP_MS = 3_000L
        private const val HEARD_MS = 1_200L
        private const val LISTEN_STEP_MS = 3_000L
        private const val ENDING_MS = 4_000L

        /** Maps -90..-30 dB to 0..1. */
        private fun loudness(power: Float) = ((10 * log10(power + 1e-12f) + 90) / 60).coerceIn(0f, 1f)
    }
}
