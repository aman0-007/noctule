package dev.sonicsdk.modem.ggwave

import dev.sonicsdk.core.audio.ChannelSensor
import dev.sonicsdk.core.audio.ChannelState
import dev.sonicsdk.core.audio.MonotonicClock
import dev.sonicsdk.core.audio.PcmChunk
import dev.sonicsdk.core.audio.PcmPort
import dev.sonicsdk.core.auth.AuthResult
import dev.sonicsdk.core.auth.FrameAuthenticator
import dev.sonicsdk.core.modem.ModemProfile
import dev.sonicsdk.core.session.AckMode
import dev.sonicsdk.core.session.ResponderConfig
import dev.sonicsdk.core.session.ResponderEvent
import dev.sonicsdk.core.session.ResponderSession
import dev.sonicsdk.core.session.SenderSession
import dev.sonicsdk.core.session.SessionState
import dev.sonicsdk.core.wire.AckBody
import dev.sonicsdk.core.wire.AckStatus
import dev.sonicsdk.core.wire.Frame
import dev.sonicsdk.core.wire.TokenBody
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

/** The real session state machines talking through real ggwave audio, in virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionOverGgwaveTest {
    private class Burst(val source: Port, val startSample: Long, val pcm: FloatArray)

    private class Room(val scheduler: TestCoroutineScheduler) {
        val bursts = mutableListOf<Burst>()
    }

    private class Port(private val room: Room) : PcmPort {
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
            room.bursts += Burst(this, (room.scheduler.currentTime + OUTPUT_LATENCY_MS) * 48, pcm)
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
