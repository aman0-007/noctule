package io.github.aman0007.noctule.android

import io.github.aman0007.noctule.audio.AudioDiagnostics
import io.github.aman0007.noctule.audio.AudioProblem
import io.github.aman0007.noctule.audio.OutputDeviceType
import io.github.aman0007.noctule.auth.InMemoryReplayStore
import io.github.aman0007.noctule.auth.IssuerKey
import io.github.aman0007.noctule.auth.IssuerKeyRing
import io.github.aman0007.noctule.auth.RedemptionPolicy
import io.github.aman0007.noctule.auth.TokenPurpose
import io.github.aman0007.noctule.core.audio.ChannelState
import io.github.aman0007.noctule.core.fakes.FakeAir
import io.github.aman0007.noctule.core.fakes.FakeModem
import io.github.aman0007.noctule.core.session.ChallengeEvent
import io.github.aman0007.noctule.core.session.ChallengeOutcome
import io.github.aman0007.noctule.core.session.ResponderEvent
import io.github.aman0007.noctule.core.session.SendResult
import io.github.aman0007.noctule.core.session.SessionState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NoctuleClientTest {
    private val secret = ByteArray(32) { (it + 1).toByte() }
    private val domainId = 0x1234

    private fun testClient(
        air: FakeAir,
        dispatcher: CoroutineDispatcher,
        preflight: () -> AudioProblem? = { null },
        onClose: () -> Unit = {},
    ): NoctuleClient = NoctuleClient(
        modem = FakeModem(),
        port = air.port(),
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
        assertTrue(events.any { it is ResponderEvent.Accepted })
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
        assertTrue(events.any { it is ChallengeEvent.Accepted })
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

    @Test
    fun `close delegates to owned resources and pruneReplayStore returns count`() = runTest {
        val air = FakeAir(testScheduler)
        val dispatcher = StandardTestDispatcher(testScheduler)
        var closed = false
        val client = testClient(air, dispatcher, onClose = { closed = true })

        assertEquals(0, client.pruneReplayStore())
        client.close()
        assertTrue(closed)
    }
}
