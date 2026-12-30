package io.github.aman0007.noctule.auth

import io.github.aman0007.noctule.core.auth.AuthResult
import io.github.aman0007.noctule.core.fakes.FakeAir
import io.github.aman0007.noctule.core.fakes.FakeModem
import io.github.aman0007.noctule.core.session.ChallengeEvent
import io.github.aman0007.noctule.core.session.ChallengeOutcome
import io.github.aman0007.noctule.core.session.ChallengeResponderConfig
import io.github.aman0007.noctule.core.session.ChallengeResponderSession
import io.github.aman0007.noctule.core.session.ChallengeSenderConfig
import io.github.aman0007.noctule.core.session.ChallengeSenderSession
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.ChallengeBody
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameDecodeResult
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

@OptIn(ExperimentalStdlibApi::class)
class ChallengeAuthTest {
    private val base = 1_766_620_800L
    private val secret = ByteArray(32) { it.toByte() }
    private fun decode(hex: String) = (Frame.decode(hex.hexToByteArray()) as FrameDecodeResult.Valid).frame

    @Test
    fun `challenge response frames match published test vectors`() = runTest {
        val challenge = decode("4c1234a1b2c3d4e5f607982e")
        for ((purpose, tokenHex, ackHex) in listOf(
            Triple(
                TokenPurpose.TICKET,
                "441234c00102030405abdeadbeef479ab573d6615ba74e49",
                "4812340169594b1b8799441b",
            ),
            Triple(
                TokenPurpose.BROADCAST,
                "441234c00102030405abdeadbeefc176fae087e8e1f533f5",
                "48123401fe28666ec8084673",
            ),
        )) {
            val issuer = IssuerKey(0x1234, secret, 0, Long.MAX_VALUE)
            val gate = TokenVerifier(IssuerKeyRing(listOf(issuer)), InMemoryReplayStore(), purpose) { base }
            val token = decode(tokenHex)
            assertEquals(AuthResult.Authentic(AckStatus.VERIFIED), gate.verifyChallengeResponse(challenge, token))
            assertEquals(ackHex, gate.createAck(token, AckStatus.VERIFIED).encode().toHexString())
        }
    }

    @Test
    fun `regular tokens and challenge tokens are domain separated`() = runTest {
        val issuer = IssuerKey(7, secret, 0, Long.MAX_VALUE)
        val signer = TokenSigner(issuer.derive(TokenPurpose.TICKET, 42)) { base }
        val gate = TokenVerifier(IssuerKeyRing(listOf(issuer)), InMemoryReplayStore()) { base }
        val c1 = ChallengeBody(ByteArray(7) { 1 }).toFrame(7)
        val c2 = ChallengeBody(ByteArray(7) { 2 }).toFrame(7)

        val regular = signer.newToken()
        val response = signer.signChallengeResponse(c1)

        assertEquals(AuthResult.Unauthentic, gate.verifyChallengeResponse(c1, regular))
        assertEquals(AuthResult.Unauthentic, gate.verify(response))
        assertEquals(AuthResult.Unauthentic, gate.verifyChallengeResponse(c2, response))
        assertEquals(AuthResult.Authentic(AckStatus.VERIFIED), gate.verifyChallengeResponse(c1, response))
        assertEquals(AuthResult.Authentic(AckStatus.ALREADY_REDEEMED), gate.verifyChallengeResponse(c1, response))
    }

    @Test
    fun `signChallengeResponse validates frame type and domain`() {
        val issuer = IssuerKey(7, secret, 0, Long.MAX_VALUE)
        val signer = TokenSigner(issuer.derive(TokenPurpose.TICKET, 42)) { base }
        assertFailsWith<IllegalArgumentException> { signer.signChallengeResponse(signer.newToken()) }
        assertFailsWith<IllegalArgumentException> {
            signer.signChallengeResponse(ChallengeBody(ByteArray(7)).toFrame(domainId = 8))
        }
    }

    @Test
    fun `authenticated challenge response session works end to end`() = runTest {
        val air = FakeAir(testScheduler)
        val clock = EpochClock { base + air.now / 1_000 }
        val issuer = IssuerKey(7, secret, 0, Long.MAX_VALUE)
        val signer = TokenSigner(issuer.derive(TokenPurpose.TICKET, 42), clock)
        val verifier = TokenVerifier(
            IssuerKeyRing(listOf(IssuerKey(7, secret, 0, Long.MAX_VALUE))),
            InMemoryReplayStore(),
            config = VerifierConfig(RedemptionPolicy.SingleUse),
            clock = clock,
        )
        val dispatcher = StandardTestDispatcher(testScheduler)
        val triggers = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val events = mutableListOf<ChallengeEvent>()
        val responder = ChallengeResponderSession(
            FakeModem(), air.port(), air.sensor(), verifier, ChallengeResponderConfig(7),
            clock = air.clock, random = Random(1), dispatcher = dispatcher,
        )
        val sender = ChallengeSenderSession(
            FakeModem(), air.port(), air.sensor(), signer, signer, ChallengeSenderConfig(7),
            clock = air.clock, random = Random(2), dispatcher = dispatcher,
        )

        val job = backgroundScope.launch { responder.listen(triggers).collect { events += it } }
        val sendJob = async { sender.respond() }
        delay(50)
        triggers.tryEmit(Unit)

        val outcome = sendJob.await()
        assertIs<ChallengeOutcome.Verified>(outcome)
        assertEquals(1, events.count { it is ChallengeEvent.Accepted })
        job.cancelAndJoin()
    }
}
