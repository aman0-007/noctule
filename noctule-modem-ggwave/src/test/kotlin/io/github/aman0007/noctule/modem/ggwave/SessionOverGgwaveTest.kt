package io.github.aman0007.noctule.modem.ggwave

import io.github.aman0007.noctule.core.audio.ChannelSensor
import io.github.aman0007.noctule.core.audio.ChannelState
import io.github.aman0007.noctule.core.audio.MonotonicClock
import io.github.aman0007.noctule.core.audio.PcmChunk
import io.github.aman0007.noctule.core.audio.PcmPort
import io.github.aman0007.noctule.core.auth.AuthResult
import io.github.aman0007.noctule.core.auth.FrameAuthenticator
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.session.AckMode
import io.github.aman0007.noctule.core.session.CallSession
import io.github.aman0007.noctule.core.session.GateSession
import io.github.aman0007.noctule.core.session.MessageConfig
import io.github.aman0007.noctule.core.session.MessageSession
import io.github.aman0007.noctule.core.session.ResponderConfig
import io.github.aman0007.noctule.core.session.ResponderEvent
import io.github.aman0007.noctule.core.session.ResponderSession
import io.github.aman0007.noctule.core.session.SendResult
import io.github.aman0007.noctule.core.session.SenderSession
import io.github.aman0007.noctule.core.session.SessionState
import io.github.aman0007.noctule.core.wire.AckBody
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.TokenBody
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The real session state machines talking through real ggwave audio, in virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionOverGgwaveTest {
    private class Burst(val source: Port, val startSample: Long, val pcm: FloatArray)

    private class Room(val scheduler: TestCoroutineScheduler) {
        val bursts = mutableListOf<Burst>()
    }

    private class Port(private val room: Room, private val damage: (Int, FloatArray) -> Unit = { _, _ -> }) : PcmPort {
        private var played = 0

        override val input: Flow<PcmChunk> = flow {
            var startMs = room.scheduler.currentTime
            while (true) {
                delay(startMs + CHUNK_MS - room.scheduler.currentTime)
                val out = FloatArray(CHUNK_MS * 48)
                for (burst in room.bursts) {
                    // Everyone hears a late, quieter copy of their own speaker.
                    val echo = burst.source === this@Port
                    val gain = if (echo) 0.5f else 0.2f
                    val offset = startMs * 48 - burst.startSample - if (echo) 50 * 48 else 0
                    for (i in out.indices) {
                        val at = offset + i
                        if (at in burst.pcm.indices) out[i] += burst.pcm[at.toInt()] * gain
                    }
                }
                emit(PcmChunk(out, startMs * 1_000_000))
                startMs += CHUNK_MS
            }
        }

        override suspend fun play(pcm: FloatArray) {
            val sound = pcm.copyOf().also { damage(played++, it) }
            room.bursts += Burst(this, (room.scheduler.currentTime + OUTPUT_LATENCY_MS) * 48, sound)
            delay(OUTPUT_LATENCY_MS + pcm.size / 48L)
        }

        override suspend fun stop() = Unit
    }

    private object Sensor : ChannelSensor {
        override fun process(pcm: FloatArray, length: Int): ChannelState {
            val busy = pcm.any { abs(it) > 0.01f }
            return ChannelState(busy, 0f, 0f)
        }
    }

    private object Authenticator : FrameAuthenticator {
        override suspend fun verify(token: Frame) = AuthResult.Authentic(AckStatus.VERIFIED)
        override suspend fun createAck(token: Frame, status: AckStatus) =
            AckBody(status, TokenBody.parse(token).mac.copyOf(6)).toFrame(token.domainId)

        override fun verifyAck(sentToken: Frame, ack: Frame) = AckBody.parse(ack)
            ?.takeIf { it.mac.contentEquals(TokenBody.parse(sentToken).mac.copyOf(6)) }?.status
    }

    @Test
    fun textsCrossTheRealModemBothWaysWhileBothPhonesListen() {
        for (profile in ModemProfile.entries) for (seed in 1..3) runTest {
            val room = Room(testScheduler)
            val clock = MonotonicClock { testScheduler.currentTime * 1_000_000 }
            val dispatcher = StandardTestDispatcher(testScheduler)
            val modem = GgwaveModem()
            val config = MessageConfig(channel = 7, profile = profile, tryFor = 1.seconds)
            val heard = List(2) { mutableListOf<String>() }
            val phones = List(2) { MessageSession(modem, Port(room), Sensor, config, clock, Random(seed + it), dispatcher) }
            for (i in 0..1) backgroundScope.launch { phones[i].messages().collect { heard[i] += it } }
            delay(seed * 7L)

            assertEquals(SendResult.Delivered, phones[0].send("Hello"), "$profile")
            assertEquals(SendResult.Delivered, phones[1].send("A longer text 36 bytes of it, नम"), "$profile")
            assertEquals(listOf(listOf("A longer text 36 bytes of it, नम"), listOf("Hello")), heard, "$profile")
        }
    }

    @Test
    fun aHalfHeardTextIsNeverShownAndIsSentAgain() {
        // Lose the first half, the second half, or the middle of the first attempt.
        for ((from, to) in listOf(0.0 to 0.5, 0.5 to 1.0, 0.25 to 0.75)) for (text in listOf("Hello", "x".repeat(36))) runTest {
            val room = Room(testScheduler)
            val clock = MonotonicClock { testScheduler.currentTime * 1_000_000 }
            val dispatcher = StandardTestDispatcher(testScheduler)
            val modem = GgwaveModem()
            val heard = mutableListOf<String>()
            val listener = MessageSession(modem, Port(room), Sensor, clock = clock, dispatcher = dispatcher)
            backgroundScope.launch { listener.messages().collect { heard += it } }
            val port = Port(room) { index, pcm ->
                val lost = (pcm.size * from).toInt() until (pcm.size * to).toInt()
                if (index == 0) for (i in lost) pcm[i] = Random.nextFloat() * 0.01f // No room is perfectly silent.
            }
            val sender = MessageSession(modem, port, Sensor, clock = clock, random = Random(1), dispatcher = dispatcher)

            assertEquals(SendResult.Delivered, sender.send(text), "lost $from to $to")
            assertEquals(listOf(text), heard, "lost $from to $to")
            assertEquals(3, room.bursts.size, "two attempts and one reply")
        }
    }

    @Test
    fun repliesThatDrownEachOtherOutAreShiftedOnTheNextAttempt() {
        for (seed in 1..20) runTest {
            val room = Room(testScheduler)
            val clock = MonotonicClock { testScheduler.currentTime * 1_000_000 }
            val dispatcher = StandardTestDispatcher(testScheduler)
            val modem = GgwaveModem()
            repeat(2) { i ->
                // Silence both first replies, as if they had collided.
                val port = Port(room) { index, pcm -> if (index == 0) pcm.fill(0f) }
                val listener = MessageSession(modem, port, Sensor, clock = clock, random = Random(seed * 10 + i), dispatcher = dispatcher)
                backgroundScope.launch { listener.messages().collect {} }
            }
            val sender = MessageSession(modem, Port(room), Sensor, clock = clock, random = Random(seed), dispatcher = dispatcher)
            assertEquals(SendResult.Delivered, sender.send("Hello"))
            val starts = room.bursts.filter { it.pcm.size < 48_000 }.map { it.startSample }
            assertEquals(starts[0], starts[1])
            assertNotEquals(starts[2], starts[3])
        }
    }

    @Test
    fun aGateCallsPhonesOneByOneOverTheRealModem() = runTest {
        val room = Room(testScheduler)
        val clock = MonotonicClock { testScheduler.currentTime * 1_000_000 }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val modem = GgwaveModem()
        val events = mutableListOf<ResponderEvent>()
        val profiles = ModemProfile.DEFAULT.withSlower
        val gate = GateSession(
            modem, Port(room), Sensor, Authenticator, ResponderConfig(7, profiles = profiles), clock = clock,
            random = Random(1), dispatcher = dispatcher,
        )
        val admitting = launch { gate.admit().collect { events += it } }
        val results = (1..6).map { id ->
            async {
                CallSession(modem, Port(room), Authenticator, clock = clock, random = Random(id), dispatcher = dispatcher)
                    .answer(7, id.toLong()) { TokenBody(1, id.toLong(), id, Random(id).nextBytes(8)).toFrame(7) }
            }
        }.awaitAll()
        admitting.cancelAndJoin()
        assertTrue(results.all { it == SessionState.Verified }, "$results")
        assertEquals(6, events.count { it is ResponderEvent.Accepted })
    }

    @Test
    fun aLongTextCrossesTheRealModem() = runTest {
        val room = Room(testScheduler)
        val clock = MonotonicClock { testScheduler.currentTime * 1_000_000 }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val modem = GgwaveModem()
        val heard = mutableListOf<String>()
        val listener = MessageSession(modem, Port(room), Sensor, clock = clock, dispatcher = dispatcher)
        backgroundScope.launch { listener.messages().collect { heard += it } }
        val sender = MessageSession(modem, Port(room), Sensor, clock = clock, random = Random(1), dispatcher = dispatcher)
        val text = "The noctule is one of the largest bats in Europe, and one of the loudest. नमस्ते!"
        assertEquals(SendResult.Delivered, sender.send(text))
        assertEquals(listOf(text), heard)
    }

    @Test
    fun tokenAndAckCrossTheRealModemOnTheFirstAttempt() {
        // Several seeds, because each lands on a different alignment with ggwave's frames.
        for (profile in ModemProfile.entries) for (seed in 1..5) runTest {
            val room = Room(testScheduler)
            val clock = MonotonicClock { testScheduler.currentTime * 1_000_000 }
            val dispatcher = StandardTestDispatcher(testScheduler)
            val events = mutableListOf<ResponderEvent>()
            val modem = GgwaveModem()
            backgroundScope.launch {
                ResponderSession(
                    modem, Port(room), Authenticator, ResponderConfig(7, profiles = setOf(profile)),
                    clock = clock, dispatcher = dispatcher,
                ).listen().collect { events += it }
            }
            delay(seed * 7L)
            val sender = SenderSession(
                modem, Port(room), Sensor, Authenticator, clock = clock, random = Random(seed), dispatcher = dispatcher,
            )
            val token = TokenBody(1, 42, seed, Random(seed).nextBytes(8)).toFrame(7)

            assertEquals(SessionState.Verified, sender.send(token, AckMode.AcousticOffline(maxAttempts = 1), profile))
            assertEquals(1, events.count { it == ResponderEvent.Accepted(token) }, "$profile $events")
            println("SESSION $profile seed=$seed ${testScheduler.currentTime} ms")
        }
        assertEquals(0, GgwaveNative.liveDecoders())
    }

    private companion object {
        const val CHUNK_MS = 20
        const val OUTPUT_LATENCY_MS = 40L
    }
}
