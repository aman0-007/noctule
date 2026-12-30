package io.github.aman0007.noctule.core.session

import io.github.aman0007.noctule.core.auth.AuthResult
import io.github.aman0007.noctule.core.auth.ChallengeAuthenticator
import io.github.aman0007.noctule.core.auth.ChallengeResponder
import io.github.aman0007.noctule.core.fakes.FakeAir
import io.github.aman0007.noctule.core.fakes.FakeModem
import io.github.aman0007.noctule.core.wire.AckBody
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.ChallengeBody
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameType
import io.github.aman0007.noctule.core.wire.TokenBody
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ChallengeSessionTest {
    private class TestChallengeAuth(
        private val domainId: Int = 7,
        private val subjectId: Long = 42,
        private val secret: ByteArray = "challenge-test".toByteArray(),
        private val responseStatus: AckStatus = AckStatus.VERIFIED,
    ) : ChallengeAuthenticator, ChallengeResponder {
        private var nonceSeq = 1
        private val redeemed = mutableSetOf<Pair<Long, Int>>()

        override fun signChallengeResponse(challenge: Frame): Frame {
            require(challenge.type == FrameType.CHALLENGE)
            val nonce = nonceSeq++
            val mac = macToken(challenge, domainId, subjectId, nonce)
            return TokenBody(1, subjectId, nonce, mac).toFrame(domainId)
        }

        override suspend fun verify(token: Frame): AuthResult = AuthResult.Unauthentic

        override suspend fun verifyChallengeResponse(challenge: Frame, token: Frame): AuthResult {
            val body = TokenBody.parse(token)
            val expected = macToken(challenge, token.domainId, body.subjectId, body.nonce)
            if (!body.mac.contentEquals(expected)) return AuthResult.Unauthentic
            if (responseStatus != AckStatus.VERIFIED) return AuthResult.Authentic(responseStatus)
            val fresh = redeemed.add(body.subjectId to body.nonce)
            return AuthResult.Authentic(if (fresh) AckStatus.VERIFIED else AckStatus.ALREADY_REDEEMED)
        }

        override suspend fun createAck(token: Frame, status: AckStatus): Frame =
            AckBody(status, macAck(token, status)).toFrame(token.domainId)

        override fun verifyAck(sentToken: Frame, ack: Frame): AckStatus? =
            AckBody.parse(ack)?.takeIf { it.mac.contentEquals(macAck(sentToken, it.status)) }?.status

        private fun macToken(challenge: Frame, domain: Int, subject: Long, nonce: Int): ByteArray = hmac(
            8,
            challenge.encode() + ByteBuffer.allocate(16).putInt(domain).putLong(subject).putInt(nonce).array(),
        )

        private fun macAck(token: Frame, status: AckStatus): ByteArray =
            hmac(6, token.encode() + status.ordinal.toByte())

        private fun hmac(size: Int, input: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(secret, "HmacSHA256"))
            doFinal(input).copyOf(size)
        }
    }

    private fun simulate(block: suspend TestScope.(FakeAir) -> Unit) = runTest { block(FakeAir(testScheduler)) }

    @Test
    fun `challenge response completes and consumes the challenge`() = simulate { air ->
        val auth = TestChallengeAuth()
        val triggers = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        val events = mutableListOf<ChallengeEvent>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val responder = ChallengeResponderSession(
            FakeModem(), air.port(), air.sensor(), auth, ChallengeResponderConfig(domainId = 7),
            clock = air.clock, random = Random(1), dispatcher = dispatcher,
        )
        val sender = ChallengeSenderSession(
            FakeModem(), air.port(), air.sensor(), auth, auth, ChallengeSenderConfig(domainId = 7),
            clock = air.clock, random = Random(2), dispatcher = dispatcher,
        )

        val job = backgroundScope.launch { responder.listen(triggers).collect { events += it } }
        val sendJob = async { sender.respond() }
        delay(50)
        triggers.tryEmit(Unit)

        val outcome = sendJob.await()
        assertIs<ChallengeOutcome.Verified>(outcome)
        assertTrue(events.any { it == ChallengeEvent.Issued(outcome.challenge) })
        assertTrue(events.any { it == ChallengeEvent.Accepted(outcome.challenge, outcome.token) })

        // Wait past the responder's self-echo tail, then verify reusing the consumed challenge is dropped.
        delay(300)
        val roguePort = air.port()
        val replay = auth.signChallengeResponse(outcome.challenge)
        roguePort.play(FakeModem().encode(replay.encode(), io.github.aman0007.noctule.core.modem.ModemProfile.BALANCED))
        delay(200)
        assertEquals(ChallengeEvent.Dropped(DropReason.UNAUTHENTIC), events.last())
        job.cancelAndJoin()
    }

    @Test
    fun `lost ack retry uses cached ack even after challenge was consumed`() = simulate { air ->
        // Index 0 = CHALLENGE, 1 = TOKEN, 2 = ACK (drop), 3 = TOKEN retry, 4 = ACK retry
        air.channel = { index, pcm -> pcm.takeUnless { index == 2 } }
        val auth = TestChallengeAuth()
        val triggers = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val events = mutableListOf<ChallengeEvent>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val responder = ChallengeResponderSession(
            FakeModem(), air.port(), air.sensor(), auth, ChallengeResponderConfig(domainId = 7),
            clock = air.clock, random = Random(1), dispatcher = dispatcher,
        )
        val sender = ChallengeSenderSession(
            FakeModem(), air.port(), air.sensor(), auth, auth, ChallengeSenderConfig(domainId = 7),
            clock = air.clock, random = Random(2), dispatcher = dispatcher,
        )

        val job = backgroundScope.launch { responder.listen(triggers).collect { events += it } }
        val sendJob = async { sender.respond() }
        delay(50)
        triggers.tryEmit(Unit)

        val outcome = sendJob.await()
        assertIs<ChallengeOutcome.Verified>(outcome)
        assertEquals(1, events.count { it is ChallengeEvent.Accepted })
        assertEquals(1, events.count { it is ChallengeEvent.DuplicateSuppressed })
        job.cancelAndJoin()
    }

    @Test
    fun `sender times out when no matching challenge arrives`() = simulate { air ->
        val auth = TestChallengeAuth()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val other = ChallengeBody(ByteArray(7) { 9 }).toFrame(domainId = 99)
        val sender = ChallengeSenderSession(
            FakeModem(), air.port(), air.sensor(), auth, auth,
            ChallengeSenderConfig(domainId = 7, challengeTimeout = 500.milliseconds),
            clock = air.clock, dispatcher = dispatcher,
        )
        backgroundScope.launch {
            delay(100)
            air.port().play(FakeModem().encode(other.encode(), io.github.aman0007.noctule.core.modem.ModemProfile.BALANCED))
        }
        assertEquals(ChallengeOutcome.Failed(ChallengeFailureReason.ChallengeTimeout), sender.respond())
    }

    @Test
    fun `expired challenge cannot be answered`() = simulate { air ->
        val auth = TestChallengeAuth()
        val triggers = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val events = mutableListOf<ChallengeEvent>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val responder = ChallengeResponderSession(
            FakeModem(), air.port(), air.sensor(), auth,
            ChallengeResponderConfig(domainId = 7, challengeTtl = 1.seconds),
            clock = air.clock, dispatcher = dispatcher,
        )
        val job = backgroundScope.launch { responder.listen(triggers).collect { events += it } }
        delay(50)
        triggers.tryEmit(Unit)
        while (events.none { it is ChallengeEvent.Issued }) delay(10)
        val issued = events.filterIsInstance<ChallengeEvent.Issued>().single().challenge
        delay(1_500)
        air.port().play(FakeModem().encode(auth.signChallengeResponse(issued).encode(), io.github.aman0007.noctule.core.modem.ModemProfile.BALANCED))
        delay(200)
        assertEquals(ChallengeEvent.Dropped(DropReason.UNAUTHENTIC), events.last())
        assertTrue(events.none { it is ChallengeEvent.Accepted })
        job.cancelAndJoin()
    }

    @Test
    fun `invalid challenge configs are rejected`() {
        assertFailsWith<IllegalArgumentException> { ChallengeResponderConfig(domainId = 7, profiles = emptySet()) }
        assertFailsWith<IllegalArgumentException> {
            ChallengeResponderConfig(
                domainId = 7,
                profiles = setOf(io.github.aman0007.noctule.core.modem.ModemProfile.FAST),
                challengeProfile = io.github.aman0007.noctule.core.modem.ModemProfile.ROBUST,
            )
        }
        assertFailsWith<IllegalArgumentException> { ChallengeSenderConfig(domainId = 7, maxAttempts = 0) }
    }
}
