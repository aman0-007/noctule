package io.github.aman0007.noctule.auth

import io.github.aman0007.noctule.core.fakes.FakeAir
import io.github.aman0007.noctule.core.fakes.FakeModem
import io.github.aman0007.noctule.core.fakes.FakePort
import io.github.aman0007.noctule.core.session.AckMode
import io.github.aman0007.noctule.core.session.DropReason
import io.github.aman0007.noctule.core.session.FailureReason
import io.github.aman0007.noctule.core.session.LinkTiming
import io.github.aman0007.noctule.core.session.ResponderConfig
import io.github.aman0007.noctule.core.session.ResponderEvent
import io.github.aman0007.noctule.core.session.ResponderSession
import io.github.aman0007.noctule.core.session.SenderSession
import io.github.aman0007.noctule.core.session.SessionConfig
import io.github.aman0007.noctule.core.session.SessionState
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.Frame
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/** The boundary between the core's short-lived ACK cache and the ledger, in real sessions. */
@OptIn(ExperimentalCoroutinesApi::class)
class AuthenticatedSessionTest {
    private class World(val scope: TestScope) {
        val air = FakeAir(scope.testScheduler)
        val clock = EpochClock { 1_766_620_800 + air.now / 1_000 }
        val issuer = IssuerKey(7, ByteArray(32) { 3 }, 0, Long.MAX_VALUE)
        val store = CountingStore()
        val rider = TokenSigner(issuer.derive(TokenPurpose.TICKET, 42), clock)
        val gateModem = FakeModem()
        val events = mutableListOf<ResponderEvent>()

        fun sender(signer: TokenSigner = rider, port: FakePort = air.port()) = SenderSession(
            FakeModem(), port, air.sensor(), signer, SessionConfig(), air.clock, Random(1),
            StandardTestDispatcher(scope.testScheduler),
        )

        fun startGate(policy: RedemptionPolicy = RedemptionPolicy.MultiUse): Job {
            val verifier = TokenVerifier(
                IssuerKeyRing(listOf(copyOfIssuer())), store, config = VerifierConfig(policy), clock = clock,
            )
            val session = ResponderSession(
                gateModem, air.port(), verifier, ResponderConfig(7), LinkTiming(), air.clock,
                StandardTestDispatcher(scope.testScheduler),
            )
            return scope.backgroundScope.launch { session.listen().collect { events += it } }
        }

        private fun copyOfIssuer() = IssuerKey(7, ByteArray(32) { 3 }, 0, Long.MAX_VALUE)
    }

    private class CountingStore(private val store: ReplayStore = InMemoryReplayStore()) : ReplayStore by store {
        var attempts = 0
        override suspend fun redeem(redemption: Redemption, policy: RedemptionPolicy): Boolean {
            attempts++
            return store.redeem(redemption, policy)
        }
    }

    private fun simulate(block: suspend TestScope.(World) -> Unit) = runTest { block(World(this)) }
    private fun rejected(status: AckStatus) = SessionState.Failed(FailureReason.Rejected(status))

    @Test
    fun `token is verified and acknowledged`() = simulate { w ->
        w.startGate()
        val token = w.rider.newToken()
        assertEquals(SessionState.Verified, w.sender().send(token))
        assertEquals(listOf<ResponderEvent>(ResponderEvent.Accepted(token)), w.events)
    }

    @Test
    fun `retry after a lost ack gets the first ack again without touching the ledger`() = simulate { w ->
        w.air.channel = { index, pcm -> pcm.takeUnless { index == 1 } }
        w.startGate()
        val token = w.rider.newToken()
        assertEquals(SessionState.Verified, w.sender().send(token))
        assertEquals(listOf(ResponderEvent.Accepted(token), ResponderEvent.DuplicateSuppressed(token)), w.events)
        assertEquals(1, w.store.attempts)
        val (first, second) = w.gateModem.encoded
        assertContentEquals(first, second)
    }

    @Test
    fun `replay after the cache window is answered already redeemed`() = simulate { w ->
        w.startGate()
        val token = w.rider.newToken()
        w.sender().send(token)
        delay(60.seconds) // The default duplicate window. The token itself is still valid.
        assertEquals(rejected(AckStatus.ALREADY_REDEEMED), w.sender().send(token))
        assertEquals(
            listOf(ResponderEvent.Accepted(token), ResponderEvent.Rejected(token, AckStatus.ALREADY_REDEEMED)), w.events,
        )
    }

    @Test
    fun `replay inside the cache window admits nobody`() = simulate { w ->
        w.startGate()
        val token = w.rider.newToken()
        w.sender().send(token)
        delay(3.seconds)
        w.sender().send(token)
        assertEquals(listOf(ResponderEvent.Accepted(token), ResponderEvent.DuplicateSuppressed(token)), w.events)
    }

    @Test
    fun `replay to a restarted gate is refused`() = simulate { w ->
        val gate = w.startGate()
        val token = w.rider.newToken()
        w.sender().send(token)
        gate.cancelAndJoin()
        w.startGate()
        assertEquals(rejected(AckStatus.ALREADY_REDEEMED), w.sender().send(token))
        assertEquals(1, w.events.count { it is ResponderEvent.Accepted })
    }

    @Test
    fun `expired token is refused with a signed answer and a forged one with silence`() = simulate { w ->
        w.startGate()
        val old = w.rider.newToken()
        delay(120.seconds)
        assertEquals(rejected(AckStatus.EXPIRED), w.sender().send(old))
        val forger = TokenSigner(TokenKey(TokenPurpose.TICKET, 7, 42, ByteArray(32)), w.clock)
        val forged = forger.newToken()
        assertEquals(
            SessionState.Failed(FailureReason.AckTimeout(1)),
            w.sender(forger).send(forged, AckMode.AcousticOffline(maxAttempts = 1)),
        )
        assertEquals(ResponderEvent.Dropped(DropReason.UNAUTHENTIC), w.events.last())
    }

    /** Listen-before-talk can delay each retry by up to five seconds. */
    @Test
    fun `slowest retries on a busy channel still get the first ack`() = busyChannel(RedemptionPolicy.MultiUse)

    @Test
    fun `slowest retries of a single use ticket still get the first ack`() = busyChannel(RedemptionPolicy.SingleUse)

    private fun busyChannel(policy: RedemptionPolicy) = simulate { w ->
        w.air.channel = { index, pcm -> pcm.takeUnless { index == 1 || index == 3 } } // Loses two ACKs.
        w.air.noiseMs += listOf(3_700L..7_700L, 11_500L..15_500L)
        w.startGate(policy)
        val patient = AckMode.AcousticOffline(tryFor = 30.seconds)
        assertEquals(SessionState.Verified, w.sender().send(w.rider.newToken(), patient))
        assertEquals(1, w.events.count { it is ResponderEvent.Accepted })
        assertEquals(1, w.store.attempts)
        assertEquals(6, w.air.bursts.size)
        assertEquals(true, w.air.bursts[4].endMs - w.air.bursts[0].endMs > 12_000, "slower than the old 12 s window")
    }

    @Test
    fun `single use retry gets its ack while a new token or a cloned phone is refused`() = simulate { w ->
        w.air.channel = { index, pcm -> pcm.takeUnless { index == 1 } } // Loses the first ACK.
        w.startGate(RedemptionPolicy.SingleUse)
        val token = w.rider.newToken()
        assertEquals(SessionState.Verified, w.sender().send(token))
        assertEquals(listOf(ResponderEvent.Accepted(token), ResponderEvent.DuplicateSuppressed(token)), w.events)
        assertEquals(1, w.store.attempts)

        // All well inside the 60 s window.
        val again = w.rider.newToken()
        assertEquals(rejected(AckStatus.ALREADY_REDEEMED), w.sender().send(again))
        val friend = TokenSigner(w.issuer.derive(TokenPurpose.TICKET, 42), w.clock)
        val cloned = friend.newToken()
        assertEquals(rejected(AckStatus.ALREADY_REDEEMED), w.sender(friend).send(cloned))
        // Refusing the others does not disturb the first phone's cached answer.
        assertEquals(SessionState.Verified, w.sender().send(token))
        assertEquals(true, w.air.now < 20_000)
        assertEquals(
            listOf(
                ResponderEvent.Rejected(again, AckStatus.ALREADY_REDEEMED),
                ResponderEvent.Rejected(cloned, AckStatus.ALREADY_REDEEMED),
                ResponderEvent.DuplicateSuppressed(token),
            ),
            w.events.drop(2),
        )
    }

    @Test
    fun `room broadcast reaches several listeners and nobody answers`() = simulate { w ->
        val key = w.issuer.derive(TokenPurpose.BROADCAST, 900)
        val heard = List(3) { mutableListOf<ResponderEvent>() }
        for (events in heard) {
            val verifier = TokenVerifier(key, InMemoryReplayStore(), TokenPurpose.BROADCAST, clock = w.clock)
            val session = ResponderSession(
                FakeModem(), w.air.port(), verifier, ResponderConfig(7, acknowledge = false), LinkTiming(), w.air.clock,
                StandardTestDispatcher(testScheduler),
            )
            backgroundScope.launch { session.listen().collect { events += it } }
        }
        val room = TokenSigner(key, w.clock)
        val sender = w.sender(room)
        val tokens = List(2) {
            val token = room.newToken()
            assertEquals(SessionState.Sent, sender.send(token, AckMode.None))
            delay(30.seconds)
            token
        }
        for (events in heard) assertEquals(tokens.map<Frame, ResponderEvent> { ResponderEvent.Accepted(it) }, events)
        assertEquals(2, w.air.bursts.size)
    }
}
