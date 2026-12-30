package io.github.aman0007.noctule.eeko

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.aman0007.noctule.audio.AudioProblem
import io.github.aman0007.noctule.audio.audioProblem
import io.github.aman0007.noctule.core.audio.PcmPort
import io.github.aman0007.noctule.core.modem.AcousticModem
import io.github.aman0007.noctule.core.modem.DecoderConfig
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.wire.FrameClass
import kotlin.math.log10
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class TalkStep { WRITE, NUMBERS, SEAL, PACK, NOTES, SHOUT, ANSWER }

enum class ListenStep { WAIT, HEAR, NUMBERS, CHECK, SEAL, MESSAGE }

enum class Answer { WAITING, YES, NONE, CANNOT_HEAR }

data class Talk(
    val step: TalkStep = TalkStep.WRITE,
    val packet: Packet? = null,
    val notes: List<FloatArray> = emptyList(),
    val answer: Answer = Answer.WAITING,
    val busy: Boolean = false,
)

data class Listen(
    val on: Boolean = false,
    val step: ListenStep = ListenStep.WAIT,
    val packet: Packet? = null,
    val notes: List<FloatArray> = emptyList(),
    /** Something arrived, but no parcel could be read from it. */
    val missed: Boolean = false,
    /** A parcel was read and its story is being shown. */
    val showing: Boolean = false,
)

/**
 * Runs both sides of the demo on the SDK's modem and audio port. The story on screen is slowed down
 * so that people can follow it, but every value in it comes from the real transmission.
 * Use from the main thread.
 */
class Eeko(
    private val scope: CoroutineScope,
    private val modem: AcousticModem,
    private val port: PcmPort,
    private val replyWaitMs: Long = 6_000,
) {
    var talk by mutableStateOf(Talk())
        private set
    var listen by mutableStateOf(Listen())
        private set
    var problem by mutableStateOf<String?>(null)
        private set

    /** Loudness per row from 0 to 1, live from the microphone. */
    var bars by mutableStateOf(FloatArray(Notes.ROWS))
        private set

    /** The latest message received, kept while Eeko goes on listening. */
    var lastMessage by mutableStateOf<String?>(null)
        private set

    private var job: Job? = null
    private val skips = Channel<Unit>(Channel.CONFLATED)
    private var playing = false

    /** Moves the story to its next step without waiting. */
    fun skip() {
        skips.trySend(Unit)
    }

    fun showTalk(step: TalkStep) {
        if (!talk.busy && (talk.packet != null || step == TalkStep.WRITE)) talk = talk.copy(step = step)
    }

    fun showListen(step: ListenStep) {
        if (!listen.showing && listen.packet != null) listen = listen.copy(step = step)
    }

    fun reset() = start { talk = Talk() }

    fun send(text: String, canHear: Boolean) = start {
        val packet = Packet.message(text)
        val pcm = withContext(Dispatchers.Default) { modem.encode(packet.bytes, PROFILE) }
        talk = Talk(packet = packet, notes = withContext(Dispatchers.Default) { Notes.picture(pcm) }, busy = true)
        try {
            for (step in listOf(TalkStep.NUMBERS, TalkStep.SEAL, TalkStep.PACK, TalkStep.NOTES)) {
                talk = talk.copy(step = step)
                pause(TALK_STEP_MS)
            }
            coroutineScope {
                val reply = CompletableDeferred<Unit>()
                val ears = if (canHear) launch { awaitReply(packet, reply) } else null
                talk = talk.copy(step = TalkStep.SHOUT)
                play(pcm)
                talk = talk.copy(step = TalkStep.ANSWER, answer = if (ears == null) Answer.CANNOT_HEAR else Answer.WAITING)
                if (ears != null) {
                    val heard = withTimeoutOrNull(replyWaitMs) { reply.await() } != null
                    ears.cancelAndJoin()
                    talk = talk.copy(answer = if (heard) Answer.YES else Answer.NONE)
                }
            }
        } catch (e: Throwable) {
            talk = talk.copy(step = TalkStep.WRITE)
            throw e
        } finally {
            talk = talk.copy(busy = false)
        }
    }

    private suspend fun awaitReply(packet: Packet, reply: CompletableDeferred<Unit>) = try {
        hear(setOf(FrameClass.SHORT), measure = false).collect { sound ->
            if (sound.packets.any { it.isReply && it.checkOk && it.seal.contentEquals(packet.seal) }) reply.complete(Unit)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // The message still goes out. Only the answer cannot be heard.
    }

    fun startListening() = start {
        listen = Listen(on = true)
        try {
            coroutineScope {
                val detector = Detector()
                var story: Job? = null
                hear(setOf(FrameClass.STANDARD, FrameClass.LONG), measure = true).collect { sound ->
                    bars = FloatArray(Notes.ROWS) { loudness(sound.rows[it]) }
                    if (playing) return@collect
                    val packet = sound.packets.firstOrNull { !it.isReply }
                    if (packet != null) {
                        val notes = detector.takePicture()
                        story?.cancel()
                        if (packet.checkOk && packet.sealOk) {
                            lastMessage = packet.text
                            launch { answer(packet) }
                        }
                        story = launch { tell(packet, notes) }
                    } else if (!listen.showing) {
                        follow(detector, detector.process(sound.rows))
                    }
                }
            }
        } finally {
            listen = listen.copy(on = false, showing = false)
            bars = FloatArray(Notes.ROWS)
        }
    }

    private fun follow(detector: Detector, change: Detector.Change?) {
        when (change) {
            Detector.Change.STARTED -> listen = Listen(on = true, step = ListenStep.HEAR)
            Detector.Change.ENDED -> listen = Listen(on = true, missed = true)
            null -> if (detector.hearing) listen = listen.copy(notes = detector.picture)
        }
    }

    private suspend fun tell(packet: Packet, notes: List<FloatArray>) {
        listen = Listen(on = true, step = ListenStep.HEAR, packet = packet, notes = notes, showing = true)
        pause(HEARD_MS)
        listen = listen.copy(step = ListenStep.NUMBERS)
        pause(LISTEN_STEP_MS)
        listen = listen.copy(step = ListenStep.CHECK)
        if (packet.checkOk) {
            pause(LISTEN_STEP_MS)
            listen = listen.copy(step = ListenStep.SEAL)
            if (packet.sealOk) {
                pause(LISTEN_STEP_MS)
                listen = listen.copy(step = ListenStep.MESSAGE)
            }
        }
        // Stay on the ending for a while before a new sound may replace it.
        pause(ENDING_MS)
        listen = listen.copy(showing = false)
    }

    /** Sent straight away, not at the end of the story, because the other phone waits only a few seconds. */
    private suspend fun answer(packet: Packet) {
        val pcm = withContext(Dispatchers.Default) { modem.encode(Packet.replyTo(packet).bytes, PROFILE) }
        try {
            play(pcm)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = explain(e)
        }
    }

    fun stop() = start { listen = Listen() }

    fun clearProblem() {
        problem = null
    }

    private suspend fun play(pcm: FloatArray) {
        playing = true
        try {
            port.play(pcm)
        } finally {
            withContext(NonCancellable) { port.stop() }
            playing = false
        }
    }

    private class Sound(val rows: FloatArray, val packets: List<Packet>)

    private fun hear(sizes: Set<FrameClass>, measure: Boolean): Flow<Sound> = flow {
        modem.openDecoder(DecoderConfig(setOf(PROFILE), sizes)).use { decoder ->
            port.input.collect { chunk ->
                val packets = decoder.decode(chunk.samples, chunk.length).mapNotNull { Packet.parse(it.bytes) }
                val rows = if (measure) Notes.glance(chunk.samples, chunk.length) else NO_ROWS
                emit(Sound(rows, packets))
            }
        }
    }.flowOn(Dispatchers.Default)

    private suspend fun pause(ms: Long) {
        skips.tryReceive()
        withTimeoutOrNull(ms) { skips.receive() }
    }

    private fun start(block: suspend () -> Unit) {
        val previous = job
        job = scope.launch {
            previous?.cancelAndJoin()
            problem = null
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = explain(e)
            }
        }
    }

    private fun explain(error: Throwable): String = when (val cause = error.audioProblem) {
        AudioProblem.MicrophonePermissionMissing -> "Eeko needs the microphone to hear."
        is AudioProblem.AudioRouteBlocked -> "Unplug or disconnect your headphones. Eeko needs the phone's speaker."
        AudioProblem.AudioFocusDenied, AudioProblem.AudioFocusLost -> "Another app is using the sound. Close it and try again."
        AudioProblem.SpeakerMuted -> "Media volume is off. Turn it up and try again."
        AudioProblem.PlaybackStopped -> "The sound was stopped."
        is AudioProblem.MicrophoneUnavailable -> "The microphone is busy (${cause.detail})."
        is AudioProblem.SpeakerUnavailable -> "The speaker didn't start (${cause.detail})."
        null -> "Something went wrong: ${error.message}"
    }

    companion object {
        val PROFILE = ModemProfile.BALANCED
        private val NO_ROWS = FloatArray(0)
        private const val TALK_STEP_MS = 3_000L
        private const val HEARD_MS = 1_200L
        private const val LISTEN_STEP_MS = 3_000L
        private const val ENDING_MS = 4_000L

        /** Maps -90..-30 dB to 0..1. */
        private fun loudness(power: Float) = ((10 * log10(power + 1e-12f) + 90) / 60).coerceIn(0f, 1f)
    }
}

/** Notices when the band gets clearly louder than usual, and draws the notes heard since then. */
class Detector {
    enum class Change { STARTED, ENDED }

    var hearing = false
        private set
    val picture: List<FloatArray> get() = columns.map(Notes::scaled)

    private val columns = ArrayDeque<FloatArray>()
    private var floor = -1f
    private var loudFor = 0
    private var quietFor = 0
    private var heardFor = 0

    fun process(rows: FloatArray): Change? {
        val total = rows.sum()
        if (floor < 0) floor = total
        if (!hearing) {
            loudFor = if (total > maxOf(floor * LOUDER, SILENCE)) loudFor + 1 else 0
            if (loudFor == 0) floor += (total - floor) * 0.05f
            if (loudFor < START_CHUNKS) return null
            hearing = true
            columns.clear()
            quietFor = 0
            heardFor = 0
            return Change.STARTED
        }
        if (heardFor % CHUNKS_PER_COLUMN == 0) columns.addLast(rows.copyOf())
        else columns.last().let { last -> for (i in rows.indices) last[i] = maxOf(last[i], rows[i]) }
        if (columns.size > MAX_COLUMNS) columns.removeFirst()
        heardFor++
        quietFor = if (total < maxOf(floor * LOUDER, SILENCE)) quietFor + 1 else 0
        // A sound longer than any parcel is the new background.
        if (heardFor > MAX_CHUNKS) floor = total
        if (quietFor < END_CHUNKS && heardFor <= MAX_CHUNKS) return null
        hearing = false
        loudFor = 0
        return Change.ENDED
    }

    fun takePicture(): List<FloatArray> = picture.also {
        hearing = false
        loudFor = 0
        columns.clear()
    }

    // Chunks last about 20 ms.
    private companion object {
        const val LOUDER = 6f
        const val SILENCE = 1e-8f
        const val START_CHUNKS = 6
        const val END_CHUNKS = 30
        const val CHUNKS_PER_COLUMN = 6
        const val MAX_CHUNKS = 250
        const val MAX_COLUMNS = 24
    }
}
