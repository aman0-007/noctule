package io.github.aman0007.noctule.android

import io.github.aman0007.noctule.audio.AudioDiagnostics
import io.github.aman0007.noctule.audio.AudioProblem
import io.github.aman0007.noctule.audio.AudioProblemException
import io.github.aman0007.noctule.audio.OutputDeviceType
import io.github.aman0007.noctule.audio.audioProblem
import io.github.aman0007.noctule.auth.InMemoryReplayStore
import io.github.aman0007.noctule.auth.IssuerKey
import io.github.aman0007.noctule.auth.IssuerKeyRing
import io.github.aman0007.noctule.auth.Redemption
import io.github.aman0007.noctule.auth.RedemptionId
import io.github.aman0007.noctule.auth.RedemptionPolicy
import io.github.aman0007.noctule.auth.TokenPurpose
import io.github.aman0007.noctule.core.audio.ChannelState
import io.github.aman0007.noctule.core.audio.NoctuleAudioException
import io.github.aman0007.noctule.core.audio.PcmChunk
import io.github.aman0007.noctule.core.audio.PcmPort
import io.github.aman0007.noctule.core.fakes.FakeAir
import io.github.aman0007.noctule.core.fakes.FakeModem
import io.github.aman0007.noctule.core.fakes.FakePort
import io.github.aman0007.noctule.core.session.ChallengeEvent
import io.github.aman0007.noctule.core.session.ChallengeOutcome
import io.github.aman0007.noctule.core.session.ResponderEvent
import io.github.aman0007.noctule.core.session.RollCallEvent
import io.github.aman0007.noctule.core.session.SendProgress
import io.github.aman0007.noctule.core.session.SendResult
import io.github.aman0007.noctule.core.session.SessionState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Test
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class NoctuleClientTest {
    private val secret = ByteArray(32) { (it + 1).toByte() }
    private val domainId = 0x1234

    private fun testClient(
        air: FakeAir,
        dispatcher: CoroutineDispatcher,
        preflight: () -> AudioProblem? = { null },
        onClose: () -> Unit = {},
        port: PcmPort = air.port(),
    ): NoctuleClient = NoctuleClient(
        modem = FakeModem(),
        audioPort = port,
        replayStore = InMemoryReplayStore(),
        diagnostics = MutableStateFlow(AudioDiagnostics()),
        channel = MutableStateFlow<ChannelState?>(null),
        headset = emptyFlow<OutputDeviceType?>(),
        preflightCheck = preflight,
        sensorFactory = { air.sensor() },
        closeOwnedResources = onClose,
        clock = air.clock,
        dispatcher = dispatcher,
    )

    @Test
    fun `sendToken and listen complete authenticated round-trip`() = runTest {
        val air = FakeAir(testScheduler)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sender = testClient(air, dispatcher)
        val validator = testClient(air, dispatcher)
        val issuer = IssuerKey(domainId, secret, 0L, Long.MAX_VALUE)
        val tokenKey = issuer.derive(TokenPurpose.TICKET, 42L)
        val ring = IssuerKeyRing(listOf(issuer))
        val events = mutableListOf<ResponderEvent>()
        val states = mutableListOf<SessionState>()

        assertNull(sender.preflight())

        val listenJob = launch(dispatcher) {
            validator.listen(ring, domainId, policy = RedemptionPolicy.SingleUse).collect(events::add)
        }
        delay(50)

        val result = sender.sendToken(tokenKey, onState = states::add)
        listenJob.cancelAndJoin()
        tokenKey.close()
        ring.close()

        assertEquals(SessionState.Verified, result)
        assertTrue(states.contains(SessionState.Verified))
        assertEquals(listOf(42L), events.filterIsInstance<ResponderEvent.Accepted>().map { it.subjectId })
    }

    @Test
    fun `sendBroadcast sends without waiting for ACK`() = runTest {
        val air = FakeAir(testScheduler)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sender = testClient(air, dispatcher)
        val issuer = IssuerKey(domainId, secret, 0L, Long.MAX_VALUE)
        val key = issuer.derive(TokenPurpose.BROADCAST, 7L)

        val result = sender.sendBroadcast(key)
        key.close()
        issuer.close()

        assertEquals(SessionState.Sent, result)
    }

    @Test
    fun `listenForChallenges and respondToChallenge complete handshake`() = runTest {
        val air = FakeAir(testScheduler)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sender = testClient(air, dispatcher)
        val validator = testClient(air, dispatcher)
        val issuer = IssuerKey(domainId, secret, 0L, Long.MAX_VALUE)
        val tokenKey = issuer.derive(TokenPurpose.TICKET, 99L)
        val ring = IssuerKeyRing(listOf(issuer))
        val triggers = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val events = mutableListOf<ChallengeEvent>()

        val listenJob = launch(dispatcher) {
            validator.listenForChallenges(ring, domainId, triggers).collect(events::add)
        }
        val responder = async(dispatcher) {
            sender.respondToChallenge(domainId, tokenKey)
        }
        delay(100)
        triggers.emit(Unit)

        val outcome = responder.await()
        listenJob.cancelAndJoin()
        tokenKey.close()
        ring.close()

        assertIs<ChallengeOutcome.Verified>(outcome)
        assertTrue(events.any { it is ChallengeEvent.Issued })
        assertEquals(listOf(99L), events.filterIsInstance<ChallengeEvent.Accepted>().map { it.subjectId })
    }

    @Test
    fun `send and messages work both ways on listening phones`() = runTest {
        val air = FakeAir(testScheduler)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val phones = List(2) { testClient(air, dispatcher) }
        val heard = List(2) { mutableListOf<String>() }
        val jobs = List(2) { i -> launch(dispatcher) { phones[i].messages().collect { heard[i] += it } } }
        delay(50)

        assertEquals(SendResult.Delivered, phones[0].send("Hello"))
        assertEquals(SendResult.Delivered, phones[1].send("Hi!"))
        jobs.forEach { it.cancelAndJoin() }

        assertEquals(listOf(listOf("Hi!"), listOf("Hello")), heard)
    }

    /** The microphone is lost to another app during [lost], in milliseconds. */
    private class InterruptedPort(private val air: FakeAir, val real: FakePort, private val lost: LongRange) :
        PcmPort by real {
        override val input: Flow<PcmChunk> = real.input.onEach {
            if (air.now in lost) throw AudioProblemException(AudioProblem.MicrophoneUnavailable("in a call"))
        }
    }

    @Test
    fun `listening waits for a phone call to end and then goes on`() = runTest {
        val air = FakeAir(testScheduler)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val listener = testClient(air, dispatcher, port = InterruptedPort(air, air.port(), 5_000L..30_000L))
        val heard = mutableListOf<String>()
        val interruptions = mutableListOf<AudioProblem?>()
        val jobs = listOf(
            launch(dispatcher) { listener.messages().collect { heard += it } },
            launch(dispatcher) { listener.listeningInterruption.collect { interruptions += it } },
        )
        delay(10_000)
        assertIs<AudioProblem.MicrophoneUnavailable>(interruptions.last())
        delay(25_000)
        assertNull(interruptions.last())
        val port = air.port()
        assertEquals(SendResult.Delivered, testClient(air, dispatcher, port = port).send("welcome back"))
        assertEquals(listOf("welcome back"), heard)
        assertEquals(listOf(0.5f), port.volumes)
        assertEquals(3, interruptions.size)
        jobs.forEach { it.cancelAndJoin() }
    }

    @Test
    fun `a missing permission still fails at once`() = runTest {
        val air = FakeAir(testScheduler)
        val port = object : PcmPort by air.port() {
            override val input: Flow<PcmChunk> = flow { throw AudioProblemException(AudioProblem.MicrophonePermissionMissing) }
        }
        val client = testClient(air, StandardTestDispatcher(testScheduler), port = port)
        val failure = assertFailsWith<NoctuleAudioException> { client.messages().collect {} }
        assertEquals(AudioProblem.MicrophonePermissionMissing, failure.audioProblem)
    }

    @Test
    fun `roll call and crowd admission reach phones that wait to be called`() = runTest {
        val air = FakeAir(testScheduler)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val gate = testClient(air, dispatcher)
        val ring = IssuerKeyRing(listOf(IssuerKey(domainId, secret, 0L, Long.MAX_VALUE)))
        val issuer = IssuerKey(domainId, secret, 0L, Long.MAX_VALUE)
        fun waiting(id: Long) = async(dispatcher) {
            testClient(air, dispatcher).waitForCall(issuer.derive(TokenPurpose.TICKET, id))
        }

        val present = listOf(waiting(1), waiting(2))
        delay(50)
        val roll = gate.rollCall(ring, domainId, listOf(1, 2, 3), rounds = 1).toList()
        assertEquals(listOf(1L, 2L), roll.filterIsInstance<RollCallEvent.Answered>().map { it.subjectId })
        assertEquals(listOf(3L), roll.filterIsInstance<RollCallEvent.Missing>().map { it.subjectId })
        assertTrue(present.awaitAll().all { it == SessionState.Verified })

        val events = mutableListOf<ResponderEvent>()
        val admitting = launch(dispatcher) { gate.admitCrowd(ring, domainId).collect(events::add) }
        assertTrue((4L..6L).map(::waiting).awaitAll().all { it == SessionState.Verified })
        admitting.cancelAndJoin()
        assertEquals(3, events.count { it is ResponderEvent.Accepted })
    }

    @Test
    fun `pruning forgets expired tickets only`() = runTest {
        val client = testClient(FakeAir(testScheduler), StandardTestDispatcher(testScheduler))
        val now = System.currentTimeMillis() / 1000
        suspend fun redeem(ticket: Long, expiresAt: Long) = client.replayStore.redeem(
            Redemption(RedemptionId(domainId, ticket, 0), redeemedAt = now - 100, expiresAt), RedemptionPolicy.SingleUse,
        )
        assertTrue(redeem(1, expiresAt = now - 50))
        assertTrue(redeem(2, expiresAt = now + 5_000))

        assertEquals(1, client.pruneReplayStore())
        assertTrue(redeem(1, expiresAt = now + 5_000))
        assertFalse(redeem(2, expiresAt = now + 5_000), "a valid ticket must stay spent")
    }

    /** Counts how many collectors have the microphone open. */
    private class CountingPort(real: FakePort) : PcmPort by real {
        var open = 0
        override val input: Flow<PcmChunk> = real.input.onStart { open++ }.onCompletion { open-- }
    }

    @Test
    fun `close turns the microphone off, ends flows and cancels calls`() = runTest {
        val air = FakeAir(testScheduler)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val ring = IssuerKeyRing(listOf(IssuerKey(domainId, secret, 0L, Long.MAX_VALUE)))
        val key = IssuerKey(domainId, secret, 0L, Long.MAX_VALUE).derive(TokenPurpose.TICKET, 1)
        val uses: List<suspend (NoctuleClient) -> Unit> = listOf(
            { it.messages().collect {} },
            { it.listen(ring, domainId).collect {} },
            { it.admitCrowd(ring, domainId).collect {} },
            { it.listenForChallenges(ring, domainId, emptyFlow()).collect {} },
            { it.rollCall(ring, domainId, (1L..50L).toList()).collect {} },
            { it.send("Anyone?") },
            { it.sendToken(key) },
            { it.waitForCall(key) },
            { it.respondToChallenge(domainId, key) },
        )
        for ((i, use) in uses.withIndex()) {
            val port = CountingPort(air.port())
            var closes = 0
            val client = testClient(air, dispatcher, port = port, onClose = { closes++ })
            val job = launch(dispatcher) { use(client) }
            delay(1_000)
            assertEquals(1, port.open, "use $i should be running")

            client.close()
            client.close()
            delay(100)

            assertEquals(0, port.open, "use $i left the microphone on")
            assertTrue(job.isCompleted, "use $i went on after close")
            assertEquals(1, closes)
            assertFailsWith<IllegalStateException> { use(client) }
        }
    }

    @Test
    fun `a collector may stop early or fail as with any flow`() = runTest {
        val air = FakeAir(testScheduler)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val port = CountingPort(air.port())
        val listener = testClient(air, dispatcher, port = port)
        val sender = testClient(air, dispatcher)
        val first = async(dispatcher) { listener.messages().first() }
        delay(50)
        assertEquals(SendResult.Sent, sender.send("one", waitForReply = false))
        assertEquals("one", first.await())
        assertEquals(0, port.open)

        val failing = async(dispatcher) { runCatching { listener.messages().collect { error("app bug: $it") } } }
        delay(50)
        sender.send("two", waitForReply = false)
        assertEquals("app bug: two", failing.await().exceptionOrNull()?.message)
        assertEquals(0, port.open)
    }

    /** Tells whether the current code runs on it, like the main thread. */
    private class MainDispatcher(private val real: CoroutineDispatcher) : CoroutineDispatcher() {
        var isCurrent = false
            private set

        override fun dispatch(context: CoroutineContext, block: Runnable) = real.dispatch(context) {
            isCurrent = true
            try {
                block.run()
            } finally {
                isCurrent = false
            }
        }
    }

    @Test
    fun `callbacks run in the caller's context and in order`() = runTest {
        val air = FakeAir(testScheduler)
        val background = StandardTestDispatcher(testScheduler)
        val main = MainDispatcher(StandardTestDispatcher(testScheduler))
        val key = IssuerKey(domainId, secret, 0L, Long.MAX_VALUE).derive(TokenPurpose.TICKET, 1)
        val onMain = mutableListOf<Boolean>()
        val steps = mutableListOf<SendProgress>()
        withContext(main) {
            val client = testClient(air, background)
            client.send("Anyone?", tryFor = 10.seconds) { steps += it; onMain += main.isCurrent }
            client.waitForCall(key, waitFor = 5.seconds) { onMain += main.isCurrent }
            client.sendToken(key) { onMain += main.isCurrent }
        }
        assertEquals(setOf(true), onMain.toSet())
        assertTrue(steps.size > 3)
        assertEquals(steps.map { it.attempt }.sorted(), steps.map { it.attempt })
    }
}
