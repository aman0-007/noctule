package io.github.aman0007.noctule.core.session

import io.github.aman0007.noctule.core.audio.NoctuleAudioException
import io.github.aman0007.noctule.core.fakes.FakeAir
import io.github.aman0007.noctule.core.fakes.FakeAuthenticator
import io.github.aman0007.noctule.core.fakes.FakeModem
import io.github.aman0007.noctule.core.fakes.FakePort
import io.github.aman0007.noctule.core.fakes.SAMPLES_PER_MS
import io.github.aman0007.noctule.core.modem.ModemException
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.wire.AckBody
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameClass
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class SessionTest {
    private class World(val scope: TestScope) {
        val air = FakeAir(scope.testScheduler)
        val auth = FakeAuthenticator()
        val riderModem = FakeModem()
        val gateModem = FakeModem()
        val riderPort = air.port()
        val gatePort = air.port()
        val events = mutableListOf<ResponderEvent>()
        val states = mutableListOf<SessionState>()
        val rider by lazy { sender(riderModem, riderPort) }

        fun sender(modem: FakeModem, port: FakePort, seed: Int = 1, config: SessionConfig = SessionConfig()) = SenderSession(
            modem, port, air.sensor(), auth, config, air.clock, Random(seed), StandardTestDispatcher(scope.testScheduler),
        )

        fun gate(config: ResponderConfig = ResponderConfig(domainId = 7)) = ResponderSession(
            gateModem, gatePort, auth, config, LinkTiming(), air.clock, StandardTestDispatcher(scope.testScheduler),
        )

        fun startGate(config: ResponderConfig = ResponderConfig(domainId = 7)): Job =
            scope.backgroundScope.launch { gate(config).listen().collect { events += it } }

        fun recordStates() {
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) { rider.state.toList(states) }
        }

        fun assertReleased(port: FakePort, modem: FakeModem) {
            assertEquals(0, port.openMics, "microphone still open")
            assertFalse(port.playing, "speaker still playing")
            assertEquals(port.stopCount, port.stopCompleted, "cleanup was interrupted")
            assertTrue(modem.decoders.all { it.closeCount == 1 }, "each decoder must be closed exactly once")
        }
    }

    private fun simulate(block: suspend TestScope.(World) -> Unit) = runTest { block(World(this)) }

    // --- normal flow

    @Test
    fun `token is verified and acknowledged within the three second budget`() = simulate { w ->
        w.startGate()
        w.recordStates()
        val token = w.auth.token(subjectId = 42)

        assertEquals(SessionState.Verified, w.rider.send(token))

        assertTrue(currentTime <= 3_000, "took $currentTime ms")
        assertEquals(listOf<ResponderEvent>(ResponderEvent.Accepted(token)), w.events)
        assertEquals(
            listOf(
                SessionState.Idle, SessionState.Sensing(1), SessionState.Transmitting(1),
                SessionState.AwaitingAck(1), SessionState.Verified,
            ),
            w.states,
        )
        w.assertReleased(w.riderPort, w.riderModem)
    }

    @Test
    fun `each side only decodes the frame class it expects`() = simulate { w ->
        w.startGate()
        w.rider.send(w.auth.token(1))
        assertEquals(setOf(FrameClass.SHORT), w.riderModem.decoders.single().config.frameClasses)
        assertEquals(setOf(FrameClass.STANDARD), w.gateModem.decoders.single().config.frameClasses)
    }

    @Test
    fun `authenticated rejection is reported and not retried`() = simulate { w ->
        w.startGate()
        val token = w.auth.token(1, status = AckStatus.EXPIRED)
        assertEquals(SessionState.Failed(FailureReason.Rejected(AckStatus.EXPIRED)), w.rider.send(token))
        assertEquals(listOf<ResponderEvent>(ResponderEvent.Rejected(token, AckStatus.EXPIRED)), w.events)
        assertEquals(2, w.air.bursts.size)
    }

    @Test
    fun `slow verification still answers inside the window`() = simulate { w ->
        w.auth.verifyDelayMs = 500
        w.startGate()
        assertEquals(SessionState.Verified, w.rider.send(w.auth.token(1)))
        assertEquals(2, w.air.bursts.size)
    }

    // --- loss, corruption and forgery

    @Test
    fun `lost ack is retried with the same bytes and admitted once`() = simulate { w ->
        w.air.channel = { index, pcm -> pcm.takeUnless { index == 1 } }
        w.startGate()
        val token = w.auth.token(1)

        assertEquals(SessionState.Verified, w.rider.send(token))

        assertEquals(listOf(ResponderEvent.Accepted(token), ResponderEvent.DuplicateSuppressed(token)), w.events)
        assertEquals(1, w.auth.verified.size)
        val tokenBursts = w.air.bursts.filter { it.source === w.riderPort }
        assertEquals(2, tokenBursts.size)
        assertContentEquals(tokenBursts[0].samples, tokenBursts[1].samples)
        assertContentEquals(w.gateModem.encoded[0], w.gateModem.encoded[1])
    }

    @Test
    fun `gives up after max attempts when nobody answers`() = simulate { w ->
        w.recordStates()
        val mode = AckMode.AcousticOffline(maxAttempts = 3)
        assertEquals(SessionState.Failed(FailureReason.AckTimeout(3)), w.rider.send(w.auth.token(1), mode))
        assertEquals(3, w.air.bursts.size)
        assertEquals(listOf(1, 2, 3), w.states.filterIsInstance<SessionState.AwaitingAck>().map { it.attempt })
        w.assertReleased(w.riderPort, w.riderModem)
    }

    @Test
    fun `keeps trying until its time is up, louder each time and sometimes slower`() = simulate { w ->
        val failed = assertIs<SessionState.Failed>(w.rider.send(w.auth.token(1)))
        val attempts = assertIs<FailureReason.AckTimeout>(failed.reason).attempts
        assertTrue(attempts in 4..5, "$attempts attempts")
        assertTrue(currentTime <= 20_100, "took $currentTime ms")
        assertEquals(listOf(0.5f, 0.8f, 1f, 1f), w.riderPort.volumes.take(4))
        val airtimes = w.air.bursts.map { it.samples.size / SAMPLES_PER_MS }
        assertEquals(listOf(1408, 1408, 2112, 1408), airtimes.take(4))
    }

    @Test
    fun `a gate that only hears slow tokens is reached on the third attempt`() = simulate { w ->
        w.startGate(ResponderConfig(domainId = 7, profiles = setOf(ModemProfile.ROBUST)))
        assertEquals(SessionState.Verified, w.rider.send(w.auth.token(1)))
        assertEquals(4, w.air.bursts.size)
    }

    @Test
    fun `volume and speed can be fixed`() = simulate { w ->
        val fixed = w.sender(FakeModem(), w.riderPort, config = SessionConfig(startVolume = 1f, slowDown = false))
        fixed.send(w.auth.token(1))
        assertTrue(w.riderPort.volumes.all { it == 1f })
        assertEquals(1, w.air.bursts.map { it.samples.size }.distinct().size)
    }

    @Test
    fun `corrupted token is dropped before authentication and the retry succeeds`() = simulate { w ->
        w.air.channel = { index, pcm -> if (index == 0) pcm.corrupted() else pcm }
        w.startGate()
        val token = w.auth.token(1)
        assertEquals(SessionState.Verified, w.rider.send(token))
        assertEquals(
            listOf(ResponderEvent.Dropped(DropReason.CORRUPT), ResponderEvent.Accepted(token)), w.events,
        )
        assertEquals(1, w.auth.verified.size)
    }

    @Test
    fun `corrupted ack is ignored and the retry succeeds`() = simulate { w ->
        w.air.channel = { index, pcm -> if (index == 1) pcm.corrupted() else pcm }
        w.startGate()
        assertEquals(SessionState.Verified, w.rider.send(w.auth.token(1)))
        assertEquals(4, w.air.bursts.size)
    }

    @Test
    fun `forged and misdirected acks do not verify the sender`() = simulate { w ->
        val token = w.auth.token(1)
        val someoneElses = w.auth.createAck(w.auth.token(2), AckStatus.VERIFIED)
        val forged = AckBody(AckStatus.VERIFIED, ByteArray(6)).toFrame(7)
        val rogue = w.air.port()
        backgroundScope.launch {
            for (ack in listOf(someoneElses, forged)) {
                val sent = w.air.bursts.size
                while (w.air.bursts.size == sent) delay(10)
                delay(1_700)
                rogue.play(FakeModem().encode(ack.encode(), ModemProfile.BALANCED))
            }
        }
        val mode = AckMode.AcousticOffline(maxAttempts = 2)
        assertEquals(SessionState.Failed(FailureReason.AckTimeout(2)), w.rider.send(token, mode))
        assertEquals(4, w.air.bursts.size) // Both rogue ACKs were really played.
        assertTrue(w.riderModem.decoders.single().nonSilentSamples > 0)
    }

    @Test
    fun `unauthentic and foreign tokens get no answer`() = simulate { w ->
        w.startGate()
        val good = w.auth.token(1)
        val tampered = Frame(good.type, good.domainId, good.body.also { it[18] = (it[18] + 1).toByte() })
        val once = AckMode.AcousticOffline(maxAttempts = 1)
        w.rider.send(tampered, once)
        w.rider.send(w.auth.token(1, domainId = 8), once)
        assertEquals(
            listOf<ResponderEvent>(
                ResponderEvent.Dropped(DropReason.UNAUTHENTIC), ResponderEvent.Dropped(DropReason.OTHER_DOMAIN),
            ),
            w.events,
        )
        assertEquals(1, w.auth.verified.size)
        assertEquals(2, w.air.bursts.size)
    }

    @Test
    fun `forgery reusing a remembered key is verified rather than answered from cache`() = simulate { w ->
        w.startGate()
        val good = w.auth.token(1)
        w.rider.send(good)
        val tampered = Frame(good.type, good.domainId, good.body.also { it[18] = (it[18] + 1).toByte() })
        w.rider.send(tampered, AckMode.AcousticOffline(maxAttempts = 1))
        assertEquals(ResponderEvent.Dropped(DropReason.UNAUTHENTIC), w.events.last())
    }

    @Test
    fun `replay after the duplicate window is reported as already redeemed`() = simulate { w ->
        w.startGate()
        val token = w.auth.token(1)
        w.rider.send(token)
        delay(60_000)
        assertEquals(SessionState.Failed(FailureReason.Rejected(AckStatus.ALREADY_REDEEMED)), w.rider.send(token))
        assertEquals(ResponderEvent.Rejected(token, AckStatus.ALREADY_REDEEMED), w.events.last())
    }

    // --- listen before talk

    @Test
    fun `waits for a busy channel to clear`() = simulate { w ->
        w.startGate()
        w.air.noiseMs += 0L..1_500L
        assertEquals(SessionState.Verified, w.rider.send(w.auth.token(1)))
        assertTrue(w.air.bursts.first().startMs >= 1_800, "started at ${w.air.bursts.first().startMs}")
    }

    @Test
    fun `permanently busy channel fails without transmitting`() = simulate { w ->
        w.air.noiseMs += 0L..Long.MAX_VALUE
        assertEquals(SessionState.Failed(FailureReason.ChannelBusy), w.rider.send(w.auth.token(1)))
        assertTrue(w.air.bursts.isEmpty())
        assertTrue(currentTime in 15_000..20_000, "gave up at $currentTime ms")
        w.assertReleased(w.riderPort, w.riderModem)
    }

    @Test
    fun `second sender does not talk over the gap before an ack`() = simulate { w ->
        w.startGate()
        val firstTokenEnd = async {
            while (w.air.bursts.isEmpty()) delay(1)
            w.air.bursts[0].endMs
        }
        val first = async { w.rider.send(w.auth.token(1)) }
        // The second rider walks up just as the first token ends, inside the turnaround gap.
        delay(firstTokenEnd.await() - currentTime)
        val second = w.sender(FakeModem(), w.air.port(), seed = 2).send(w.auth.token(2))

        assertEquals(SessionState.Verified, first.await())
        assertEquals(SessionState.Verified, second)
        assertEquals(4, w.air.bursts.size, "a collision forced a retry")
    }

    @Test
    fun `contending senders all get through without double admission`() = simulate { w ->
        w.startGate()
        val results = (1..3).map { id ->
            async {
                val mode = AckMode.AcousticOffline(maxAttempts = 8)
                val config = SessionConfig(maxChannelWait = 20.seconds)
                w.sender(FakeModem(), w.air.port(), seed = id, config = config).send(w.auth.token(id.toLong()), mode)
            }
        }.awaitAll()
        assertEquals(List(3) { SessionState.Verified }, results)
        assertEquals(3, w.events.count { it is ResponderEvent.Accepted })
    }

    // --- self echo

    @Test
    fun `own echo never reaches the decoder`() = simulate { w ->
        w.riderPort.inputLatencyMs = 100 // Audio recorded during the burst arrives after it.
        w.rider.send(w.auth.token(1), AckMode.AcousticOffline(maxAttempts = 1))
        assertEquals(1, w.air.bursts.size)
        assertEquals(0, w.riderModem.decoders.single().nonSilentSamples)
    }

    @Test
    fun `echo longer than the tail is visible to the decoder`() = simulate { w ->
        // Control for the test above: proves that it can fail.
        w.riderPort.echoDelayMs = 400
        w.rider.send(w.auth.token(1), AckMode.AcousticOffline(maxAttempts = 1))
        assertTrue(w.riderModem.decoders.single().nonSilentSamples > 0)
    }

    @Test
    fun `validator does not hear its own ack`() = simulate { w ->
        w.startGate()
        w.rider.send(w.auth.token(1))
        val heard = w.gateModem.decoders.single().nonSilentSamples
        delay(3_000)
        assertEquals(heard, w.gateModem.decoders.single().nonSilentSamples)
        assertEquals(1, w.events.size)
    }

    @Test
    fun `slow cleanup after a burst does not swallow the ack`() = simulate { w ->
        w.riderPort.stopDurationMs = 300 // Restoring volume and focus can be slow on a busy phone.
        w.startGate()
        assertEquals(SessionState.Verified, w.rider.send(w.auth.token(1), AckMode.AcousticOffline(maxAttempts = 1)))
    }

    @Test
    fun `duplicate window outlasts the slowest default retries`() {
        val mode = AckMode.AcousticOffline()
        val config = SessionConfig()
        val modem = FakeModem()
        for (profile in modem.capabilities.profiles) {
            // Either all repeats fit in tryFor, or the first attempt alone took longer.
            val slowest = mode.tryFor + config.maxChannelWait + modem.capabilities.airtime(FrameClass.STANDARD, profile)
            assertTrue(ResponderConfig(7).duplicateWindow > slowest + 1.seconds, "$profile needs $slowest")
        }
    }

    // --- external callback and one-way listening

    @Test
    fun `external confirmation completes the send without a decoder`() = simulate { w ->
        val token = w.auth.token(1)
        val result = async { w.rider.send(token, AckMode.ExternalCallback()) }
        delay(1_000) // The backend answers while the burst is still playing.
        assertFalse(w.rider.confirmExternally(w.auth.token(2), AckStatus.VERIFIED))
        assertTrue(w.rider.confirmExternally(token, AckStatus.VERIFIED))
        assertFalse(w.rider.confirmExternally(token, AckStatus.DENIED))
        assertEquals(SessionState.Verified, result.await())
        assertFalse(w.rider.confirmExternally(token, AckStatus.VERIFIED))
        assertTrue(w.riderModem.decoders.isEmpty())
    }

    @Test
    fun `external confirmation can time out`() = simulate { w ->
        val result = w.rider.send(w.auth.token(1), AckMode.ExternalCallback(1.seconds))
        assertEquals(SessionState.Failed(FailureReason.AckTimeout(1)), result)
    }

    @Test
    fun `one-way listener stays silent and suppresses repeats`() = simulate { w ->
        w.startGate(ResponderConfig(domainId = 7, acknowledge = false))
        val token = w.auth.token(1)
        w.rider.send(token, AckMode.AcousticOffline(maxAttempts = 2))
        assertEquals(listOf(ResponderEvent.Accepted(token), ResponderEvent.DuplicateSuppressed(token)), w.events)
        assertTrue(w.air.bursts.none { it.source === w.gatePort })
    }

    // --- broadcast

    @Test
    fun `broadcast ends in Sent after one burst and is cleaned up`() = simulate { w ->
        w.startGate(ResponderConfig(domainId = 7, acknowledge = false))
        w.recordStates()
        val token = w.auth.token(1)

        assertEquals(SessionState.Sent, w.rider.send(token, AckMode.None))

        assertEquals(1, w.riderPort.stopCompleted)
        assertTrue(w.riderModem.decoders.isEmpty())
        w.assertReleased(w.riderPort, w.riderModem)
        assertEquals(
            listOf(SessionState.Idle, SessionState.Sensing(1), SessionState.Transmitting(1), SessionState.Sent),
            w.states,
        )
        delay(100)
        assertEquals(listOf<ResponderEvent>(ResponderEvent.Accepted(token)), w.events)
        assertEquals(1, w.air.bursts.size)
    }

    @Test
    fun `broadcast reports a busy channel and playback failure instead of Sent`() = simulate { w ->
        w.riderPort.playFailure = IllegalStateException("AudioTrack")
        val failed = assertIs<SessionState.Failed>(w.rider.send(w.auth.token(1), AckMode.None))
        assertIs<FailureReason.AudioUnavailable>(failed.reason)
        assertEquals(1, w.riderPort.stopCompleted)

        w.air.noiseMs += 0L..Long.MAX_VALUE
        assertEquals(SessionState.Failed(FailureReason.ChannelBusy), w.rider.send(w.auth.token(1), AckMode.None))
    }

    @Test
    fun `cancelling a broadcast at any moment releases everything`() {
        for (cancelAt in 0L..2_000L step 97) simulate { w ->
            val job = launch(start = CoroutineStart.UNDISPATCHED) { w.rider.send(w.auth.token(1), AckMode.None) }
            delay(cancelAt)
            job.cancelAndJoin()
            w.assertReleased(w.riderPort, w.riderModem)
            assertTrue(w.air.bursts.all { it.endMs <= currentTime }, "still audible after $cancelAt")
        }
    }

    // --- cancellation

    @Test
    fun `cancelling at any moment releases everything and allows another send`() {
        // Covers sensing, transmitting, the ACK gap, the ACK itself and the second attempt.
        for (cancelAt in 0L..6_000L step 97) simulate { w ->
            val job = launch(start = CoroutineStart.UNDISPATCHED) { w.rider.send(w.auth.token(1)) }
            delay(cancelAt)
            job.cancelAndJoin()

            assertEquals(SessionState.Idle, w.rider.state.value, "cancelled at $cancelAt")
            w.assertReleased(w.riderPort, w.riderModem)
            assertTrue(w.air.bursts.all { it.endMs <= currentTime }, "still audible after $cancelAt")

            w.startGate()
            assertEquals(SessionState.Verified, w.rider.send(w.auth.token(2)))
        }
    }

    @Test
    fun `cancelling the listener at any moment releases everything`() {
        for (cancelAt in 0L..4_000L step 97) simulate { w ->
            val gate = w.startGate()
            val send = launch { w.rider.send(w.auth.token(1), AckMode.AcousticOffline(maxAttempts = 1)) }
            delay(cancelAt)
            gate.cancelAndJoin()
            w.assertReleased(w.gatePort, w.gateModem)
            send.join()
        }
    }

    // --- failures

    @Test
    fun `playback failure is reported and still cleaned up`() = simulate { w ->
        w.riderPort.playFailure = IllegalStateException("AudioTrack")
        val failed = assertIs<SessionState.Failed>(w.rider.send(w.auth.token(1)))
        assertIs<FailureReason.AudioUnavailable>(failed.reason)
        assertEquals(1, w.riderPort.stopCompleted)
        w.assertReleased(w.riderPort, w.riderModem)
    }

    @Test
    fun `dead microphone is not mistaken for a busy channel`() = simulate { w ->
        w.riderPort.micSilentlyDead = true
        val failed = assertIs<SessionState.Failed>(w.rider.send(w.auth.token(1)))
        assertIs<FailureReason.AudioUnavailable>(failed.reason)
    }

    @Test
    fun `microphone failing mid-session is reported`() = simulate { w ->
        w.riderPort.micFailureAtMs = 2_500 // While waiting for the ACK.
        val failed = assertIs<SessionState.Failed>(w.rider.send(w.auth.token(1)))
        assertIs<FailureReason.AudioUnavailable>(failed.reason)
        w.assertReleased(w.riderPort, w.riderModem)
    }

    @Test
    fun `modem failure is reported`() = simulate { w ->
        w.riderModem.encodeFailure = ModemException("native")
        val failed = assertIs<SessionState.Failed>(w.rider.send(w.auth.token(1)))
        assertIs<FailureReason.ModemError>(failed.reason)
    }

    @Test
    fun `listener survives a failed ack and answers the retry`() = simulate { w ->
        w.gatePort.playFailure = IllegalStateException("AudioTrack")
        w.startGate()
        val token = w.auth.token(1)
        val result = async { w.rider.send(token) }
        while (w.events.none { it is ResponderEvent.AckFailed }) delay(10)
        w.gatePort.playFailure = null
        assertEquals(SessionState.Verified, result.await())
        assertEquals(1, w.events.count { it is ResponderEvent.Accepted })
    }

    @Test
    fun `admission is still delivered if signing the ack fails`() = simulate { w ->
        w.auth.ackFailure = IllegalStateException("keystore")
        val token = w.auth.token(1)
        val send = launch { w.rider.send(token, AckMode.AcousticOffline(maxAttempts = 1)) }
        assertFailsWith<IllegalStateException> { w.gate().listen().collect { w.events += it } }
        assertEquals(listOf<ResponderEvent>(ResponderEvent.Accepted(token)), w.events)
        w.assertReleased(w.gatePort, w.gateModem)
        send.join()
    }

    @Test
    fun `listener fails visibly when the microphone is lost`() = simulate { w ->
        w.gatePort.micFailureAtMs = 1_000
        assertFailsWith<NoctuleAudioException> { w.gate().listen().collect {} }
        w.assertReleased(w.gatePort, w.gateModem)
    }

    // --- misuse

    @Test
    fun `concurrent use and unusable settings are rejected`() = simulate { w ->
        val first = launch(start = CoroutineStart.UNDISPATCHED) { w.rider.send(w.auth.token(1)) }
        assertFailsWith<IllegalStateException> { w.rider.send(w.auth.token(2)) }
        first.cancelAndJoin()
        assertFailsWith<IllegalArgumentException> {
            w.rider.send(w.auth.token(1), AckMode.AcousticOffline(window = 900.milliseconds))
        }
        assertFailsWith<IllegalArgumentException> { w.rider.send(w.auth.token(1), profile = ModemProfile.NARROWBAND) }
        assertFailsWith<IllegalArgumentException> { LinkTiming(idleGuard = 200.milliseconds) }
        assertFailsWith<IllegalArgumentException> { LinkTiming(selfEchoTail = 201.milliseconds) }
        assertFailsWith<IllegalArgumentException> { SessionConfig(maxChannelWait = 1.seconds) }
    }

    private fun FloatArray.corrupted() = also { for (i in size / 2 until size / 2 + size / 10) it[i] += 1f }
}
