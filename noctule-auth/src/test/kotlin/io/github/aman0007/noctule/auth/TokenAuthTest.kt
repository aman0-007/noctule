package io.github.aman0007.noctule.auth

import io.github.aman0007.noctule.auth.internal.hkdfSha256
import io.github.aman0007.noctule.auth.internal.tokenMac
import io.github.aman0007.noctule.core.auth.AuthResult
import io.github.aman0007.noctule.core.wire.AckBody
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameDecodeResult
import io.github.aman0007.noctule.core.wire.TimeWindow
import io.github.aman0007.noctule.core.wire.TokenBody
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

@OptIn(ExperimentalStdlibApi::class)
class TokenAuthTest {
    private val base = 1_766_620_800L // Exactly on a 30 s boundary.
    private var riderTime = base
    private var gateTime = base
    private val secret = ByteArray(32) { it.toByte() }
    private val store = InMemoryReplayStore()

    private fun issuer(domain: Int = 7, secret: ByteArray = this.secret, from: Long = 0, until: Long = Long.MAX_VALUE) =
        IssuerKey(domain, secret, from, until)

    private fun signer(issuer: IssuerKey = issuer(), subject: Long = 42, purpose: TokenPurpose = TokenPurpose.TICKET) =
        TokenSigner(issuer.derive(purpose, subject)) { riderTime }

    private fun verifier(
        vararg keys: IssuerKey = arrayOf(issuer()),
        purpose: TokenPurpose = TokenPurpose.TICKET,
        store: ReplayStore = this.store,
        config: VerifierConfig = VerifierConfig(),
    ) = TokenVerifier(IssuerKeyRing(keys.toList()), store, purpose, config) { gateTime }

    private fun authentic(status: AckStatus) = AuthResult.Authentic(status)
    private fun decode(hex: String) = (Frame.decode(hex.hexToByteArray()) as FrameDecodeResult.Valid).frame

    // --- known answers

    @Test
    fun `hkdf matches rfc 5869`() {
        val ikm = ByteArray(22) { 0x0b }
        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            hkdfSha256(ikm, "f0f1f2f3f4f5f6f7f8f9".hexToByteArray(), ByteArray(13) { it.toByte() }, 42).toHexString(),
        )
        assertEquals(
            "8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8",
            hkdfSha256(ikm, ByteArray(0), size = 42).toHexString(),
        )
    }

    /** Computed by an independent implementation. Also in docs/WIRE_FORMAT.md, for backends. */
    @Test
    fun `frames match the published test vectors`() = runTest {
        for ((purpose, key, tokenHex, ackHex) in listOf(
            listOf(
                "TICKET", "9763fe4620fffc7eb09a7e7ed05cb2dde2eada7720cf3854ea5b6808d96f7d72",
                "441234c00102030405abdeadbeef0b7595f98ca5eb9c14c0", "481234013e939f543f115d92",
            ),
            listOf(
                "BROADCAST", "7dcb64299a07e3c0dc1a7955239c4a81624629a5ec5ee3d29cab21e2008670f1",
                "441234c00102030405abdeadbeef20a06e67c9abe3f2f7eb", "4812340110c84b0e6a5043a6",
            ),
        )) {
            val issuer = issuer(domain = 0x1234)
            val derived = issuer.derive(TokenPurpose.valueOf(purpose), 0x0102030405AB)
            assertEquals(key, derived.export().toHexString())
            val token = decode(tokenHex)
            val gate = verifier(issuer, purpose = TokenPurpose.valueOf(purpose), store = InMemoryReplayStore())
            assertEquals(authentic(AckStatus.VERIFIED), gate.verify(token))
            assertEquals(ackHex, gate.createAck(token, AckStatus.VERIFIED).encode().toHexString())
        }
    }

    // --- normal use

    @Test
    fun `token and every ack status round trip`() = runTest {
        val signer = signer()
        val gate = verifier()
        for (status in AckStatus.entries) {
            val token = signer.newToken()
            assertEquals(authentic(AckStatus.VERIFIED), gate.verify(token))
            assertEquals(status, signer.verifyAck(token, gate.createAck(token, status)))
        }
    }

    @Test
    fun `each token has a new nonce`() {
        val signer = signer()
        assertEquals(1_000, (1..1_000).map { TokenBody.parse(signer.newToken()).nonce }.toSet().size)
    }

    // --- time

    @Test
    fun `one bucket of clock difference is accepted and two are not`() = runTest {
        for (skew in -4L..4L) {
            riderTime = base + skew * 30
            val expected = if (skew in -1..1) AckStatus.VERIFIED else AckStatus.EXPIRED
            assertEquals(authentic(expected), verifier().verify(signer().newToken()), "skew $skew")
        }
    }

    @Test
    fun `token lives until the end of the next bucket`() = runTest {
        riderTime = base + 29
        val token = signer().newToken()
        for ((time, status) in listOf(base + 59 to AckStatus.VERIFIED, base + 60 to AckStatus.EXPIRED)) {
            gateTime = time
            assertEquals(authentic(status), verifier(store = InMemoryReplayStore()).verify(token))
        }
    }

    @Test
    fun `token is not valid again when the window byte wraps`() = runTest {
        val token = signer().newToken()
        for (wraps in listOf(-1, 1, 2, 256)) for (bucket in -1..1) {
            gateTime = base + (256L * wraps + bucket) * 30
            assertEquals(
                TimeWindow.toWire(TimeWindow.bucketAt(base)),
                TokenBody.parse(token).window, "the wire byte alone would pass",
            )
            assertEquals(AuthResult.Unauthentic, verifier().verify(token), "$wraps wraps, bucket $bucket")
        }
    }

    @Test
    fun `only an authentic token is told that it expired`() = runTest {
        val token = signer().newToken()
        val forged = signer(issuer(secret = ByteArray(32) { 9 })).newToken()
        for (seconds in listOf(90L, 3_600L)) {
            gateTime = base + seconds
            assertEquals(authentic(AckStatus.EXPIRED), verifier().verify(token))
            assertEquals(AuthResult.Unauthentic, verifier().verify(forged))
        }
    }

    // --- forgery

    @Test
    fun `changing any bit of a token is detected`() = runTest {
        val token = signer().newToken()
        val gate = verifier(issuer(), issuer(domain = 6), issuer(domain = 5))
        val bytes = token.encode()
        for (bit in 0 until 22 * 8) {
            val body = token.body
            var domain = token.domainId
            var flags = 0
            when {
                bit < 6 -> continue // Version and type: Frame.decode rejects these.
                bit < 8 -> flags = 1 shl (7 - bit)
                bit < 24 -> domain = domain xor (1 shl (23 - bit))
                else -> body[bit / 8 - 3] = (body[bit / 8 - 3].toInt() xor (0x80 ushr bit % 8)).toByte()
            }
            assertEquals(AuthResult.Unauthentic, gate.verify(Frame(token.type, domain, body, flags)), "bit $bit")
        }
        assertEquals(authentic(AckStatus.VERIFIED), gate.verify(decode(bytes.toHexString())))
    }

    @Test
    fun `changing any bit of an ack is detected`() = runTest {
        val signer = signer()
        val gate = verifier()
        val token = signer.newToken()
        gate.verify(token)
        val ack = gate.createAck(token, AckStatus.VERIFIED)
        for (bit in 0 until 7 * 8) {
            val body = ack.body
            body[bit / 8] = (body[bit / 8].toInt() xor (0x80 ushr bit % 8)).toByte()
            assertNull(signer.verifyAck(token, Frame(ack.type, ack.domainId, body)), "bit $bit")
        }
        assertNull(signer.verifyAck(token, Frame(ack.type, ack.domainId + 1, ack.body)))
        assertEquals(AckStatus.VERIFIED, signer.verifyAck(token, ack))
    }

    @Test
    fun `ack answers only its own token`() = runTest {
        val signer = signer()
        val gate = verifier()
        val (first, second) = List(2) { signer.newToken() }
        gate.verify(first)
        val ack = gate.createAck(first, AckStatus.VERIFIED)
        assertNull(signer.verifyAck(second, ack))
        assertNull(signer(subject = 43).verifyAck(first, ack))
    }

    @Test
    fun `wrong issuer key domain or purpose is unauthentic`() = runTest {
        val token = signer().newToken()
        assertEquals(AuthResult.Unauthentic, verifier(issuer(secret = ByteArray(32))).verify(token))
        assertEquals(AuthResult.Unauthentic, verifier(issuer(domain = 8)).verify(token))
        assertEquals(AuthResult.Unauthentic, verifier().verify(signer(issuer(domain = 8)).newToken()))
        assertEquals(AuthResult.Unauthentic, verifier(purpose = TokenPurpose.BROADCAST).verify(token))
        assertEquals(AuthResult.Unauthentic, verifier().verify(signer(purpose = TokenPurpose.BROADCAST).newToken()))
        assertEquals(AuthResult.Unauthentic, verifier(*emptyArray()).verify(token))
        assertTrue(store.unsynced(10).isEmpty(), "a refused token must not be recorded")
    }

    @Test
    fun `stolen ticket key cannot sign for another ticket or domain`() = runTest {
        val stolen = issuer().derive(TokenPurpose.TICKET, 42).export()
        for (key in listOf(TokenKey(TokenPurpose.TICKET, 7, 43, stolen), TokenKey(TokenPurpose.TICKET, 8, 42, stolen))) {
            assertEquals(AuthResult.Unauthentic, verifier(issuer(), issuer(domain = 8)).verify(TokenSigner(key) { base }.newToken()))
        }
        assertEquals(authentic(AckStatus.VERIFIED), verifier().verify(TokenSigner(TokenKey(TokenPurpose.TICKET, 7, 42, stolen)) { base }.newToken()))
    }

    // --- replay

    @Test
    fun `replays are refused while valid and after expiry`() = runTest {
        val token = signer().newToken()
        val gate = verifier()
        assertEquals(authentic(AckStatus.VERIFIED), gate.verify(token))
        for (later in listOf(0L, 1L, 30L, 59L, 90L, 3_600L)) {
            gateTime = base + later
            assertEquals(authentic(AckStatus.ALREADY_REDEEMED), gate.verify(token), "after $later s")
        }
        assertEquals(1, store.unsynced(10).size)
    }

    @Test
    fun `pruning runs by itself and never forgets a token that could still pass`() = runTest {
        val gate = verifier(config = VerifierConfig(retention = 1.hours))
        val first = signer().newToken()
        gate.verify(first)
        val id = store.unsynced(1).single().id
        assertEquals(base + 60, store.unsynced(1).single().expiresAt)

        for ((time, kept) in listOf(base + 3_660 to true, base + 7_300 to false)) {
            riderTime = time
            gateTime = time
            assertEquals(authentic(AckStatus.VERIFIED), gate.verify(signer().newToken()))
            assertEquals(kept, store.isRedeemed(id, RedemptionPolicy.MultiUse))
        }
        // The clock is moved back within the retention time: the token redeemed just now stays spent.
        val last = signer().newToken()
        gate.verify(last)
        gateTime += 3_600
        gate.verify(signer().newToken())
        gateTime -= 3_600
        assertEquals(authentic(AckStatus.ALREADY_REDEEMED), gate.verify(last))
    }

    @Test
    fun `broken ledger fails closed and does not burn the ticket`() = runTest {
        var broken = true
        val flaky = object : ReplayStore by store {
            override suspend fun prune(expiredBefore: Long) = if (broken) throw java.io.IOException("disk") else 0
        }
        val token = signer().newToken()
        assertFailsWith<java.io.IOException> { verifier(store = flaky).verify(token) }
        broken = false
        assertEquals(authentic(AckStatus.VERIFIED), verifier(store = flaky).verify(token))
    }

    // --- single-use tickets

    @Test
    fun `single use ticket admits once whichever phone or token is used`() = runTest {
        val gate = verifier(config = VerifierConfig(RedemptionPolicy.SingleUse))
        val clone = TokenSigner(TokenKey(TokenPurpose.TICKET, 7, 42, issuer().derive(TokenPurpose.TICKET, 42).export())) { riderTime }
        val first = signer().newToken()
        assertEquals(authentic(AckStatus.VERIFIED), gate.verify(first))
        for (token in listOf(first, signer().newToken(), clone.newToken())) {
            assertEquals(authentic(AckStatus.ALREADY_REDEEMED), gate.verify(token))
        }
        assertEquals(authentic(AckStatus.VERIFIED), gate.verify(signer(subject = 43).newToken()))
        gateTime += 600
        assertEquals(authentic(AckStatus.ALREADY_REDEEMED), gate.verify(clone.newToken()), "also when its clock is wrong")
    }

    @Test
    fun `multi use pass admits again with a new token only`() = runTest {
        val gate = verifier(config = VerifierConfig(RedemptionPolicy.MultiUse))
        val first = signer().newToken()
        assertEquals(authentic(AckStatus.VERIFIED), gate.verify(first))
        assertEquals(authentic(AckStatus.ALREADY_REDEEMED), gate.verify(first))
        assertEquals(authentic(AckStatus.VERIFIED), gate.verify(signer().newToken()))
    }

    @Test
    fun `used ticket stays used for as long as its issuer key works`() = runTest {
        val until = base + 30 * 86_400
        val gate = verifier(issuer(until = until), config = VerifierConfig(RedemptionPolicy.SingleUse))
        gate.verify(signer().newToken())
        assertEquals(until, store.unsynced(1).single().expiresAt)
        for (days in listOf(1L, 2L, 10L, 29L)) {
            riderTime = base + days * 86_400
            gateTime = riderTime
            gate.verify(signer(subject = 1_000 + days).newToken()) // Triggers pruning.
            assertEquals(authentic(AckStatus.ALREADY_REDEEMED), gate.verify(signer().newToken()), "day $days")
        }
        riderTime = until
        gateTime = until
        assertEquals(AuthResult.Unauthentic, gate.verify(signer().newToken()))
    }

    // --- key rotation

    @Test
    fun `yesterdays key works through its grace period only`() = runTest {
        val midnight = base
        val yesterday = issuer(secret = ByteArray(32) { 1 }, from = midnight - 86_400, until = midnight + 7_200)
        val today = issuer(secret = ByteArray(32) { 2 }, from = midnight, until = midnight + 86_400 + 7_200)
        suspend fun check(key: IssuerKey, offset: Long, valid: Boolean) {
            riderTime = midnight + offset
            gateTime = riderTime
            val expected = if (valid) authentic(AckStatus.VERIFIED) else AuthResult.Unauthentic
            assertEquals(expected, verifier(yesterday.copyKey(1), today.copyKey(2)).verify(signer(key).newToken()), "$key at $offset")
        }
        check(yesterday, -1, true)
        check(yesterday, 0, true)
        check(yesterday, 7_199, true)
        check(yesterday, 7_200, false)
        check(today, -1, false)
        check(today, 0, true)
        check(today, 7_200, true)
    }

    private fun IssuerKey.copyKey(fill: Int) = IssuerKey(domainId, ByteArray(32) { fill.toByte() }, validFrom, validUntil)

    @Test
    fun `ack is signed with the right key even if it is rotated out first`() = runTest {
        val old = issuer(secret = ByteArray(32) { 1 })
        val signer = signer(old)
        val ring = IssuerKeyRing(listOf(old))
        val gate = TokenVerifier(ring, store) { gateTime }
        val token = signer.newToken()
        gate.verify(token)
        ring.replace(listOf(issuer(secret = ByteArray(32) { 2 })))
        assertEquals(AckStatus.VERIFIED, signer.verifyAck(token, gate.createAck(token, AckStatus.VERIFIED)))
        assertEquals(AuthResult.Unauthentic, gate.verify(signer.newToken()))
        assertFailsWith<IllegalStateException> { old.derive(TokenPurpose.TICKET, 1) }
    }

    // --- broadcast

    @Test
    fun `listeners check a broadcast with only that sessions key`() = runTest {
        val key = issuer().derive(TokenPurpose.BROADCAST, 900)
        val room = TokenSigner(key) { riderTime }
        val listeners = List(3) { TokenVerifier(key, InMemoryReplayStore(), TokenPurpose.BROADCAST) { gateTime } }
        val token = room.newToken()
        for (listener in listeners) {
            assertEquals(authentic(AckStatus.VERIFIED), listener.verify(token))
            assertEquals(authentic(AckStatus.ALREADY_REDEEMED), listener.verify(token))
        }
        riderTime += 30
        assertNotEquals(TokenBody.parse(token).window, TokenBody.parse(room.newToken()).window)
        val otherRoom = signer(subject = 901, purpose = TokenPurpose.BROADCAST)
        assertEquals(AuthResult.Unauthentic, listeners.first().verify(otherRoom.newToken()))
        gateTime += 90
        assertEquals(authentic(AckStatus.EXPIRED), TokenVerifier(key, InMemoryReplayStore(), TokenPurpose.BROADCAST) { gateTime }.verify(token))
    }

    // --- key handling

    @Test
    fun `closed keys are wiped and refuse to work`() {
        val input = ByteArray(32) { 5 }
        val key = TokenKey(TokenPurpose.TICKET, 7, 1, input)
        var inside = ByteArray(0)
        key.use { inside = it }
        key.close()
        assertContentEquals(ByteArray(32), inside)
        assertContentEquals(ByteArray(32) { 5 }, input, "the caller's array belongs to the caller")
        assertFailsWith<IllegalStateException> { key.export() }
        assertFailsWith<IllegalStateException> { TokenSigner(key).newToken() }
    }

    @Test
    fun `key with an end date stops being accepted`() = runTest {
        val key = TokenKey(TokenPurpose.TICKET, 7, 42, secret, validUntil = base + 10)
        val gate = TokenVerifier(key, store) { gateTime }
        gateTime = base + 9
        assertEquals(authentic(AckStatus.VERIFIED), gate.verify(TokenSigner(key) { base }.newToken()))
        gateTime = base + 10
        assertEquals(AuthResult.Unauthentic, gate.verify(TokenSigner(key) { base }.newToken()))
    }

    @Test
    fun `keys do not appear in logs`() {
        val hex = issuer().derive(TokenPurpose.TICKET, 1).export().toHexString()
        for (text in listOf("${issuer()}", "${issuer().derive(TokenPurpose.TICKET, 1)}")) {
            assertTrue(hex.take(8) !in text && "0001020304" !in text && "@" !in text, text)
        }
    }

    @Test
    fun `verifier needs a verified token to sign an ack and drops old keys`() = runTest {
        val gate = verifier()
        val tokens = List(17) { signer().newToken() }
        assertFailsWith<IllegalStateException> { gate.createAck(tokens[0], AckStatus.VERIFIED) }
        tokens.forEach { gate.verify(it) }
        assertFailsWith<IllegalStateException> { gate.createAck(tokens[0], AckStatus.VERIFIED) }
        gate.createAck(tokens[1], AckStatus.VERIFIED)
        assertFailsWith<IllegalStateException> { gate.createAck(tokens[1], AckStatus.VERIFIED) }
        gate.close()
        assertFailsWith<IllegalStateException> { gate.createAck(tokens[2], AckStatus.VERIFIED) }
    }

    @Test
    fun `bad scopes and short keys are rejected`() {
        assertFailsWith<IllegalArgumentException> { issuer(secret = ByteArray(31)) }
        assertFailsWith<IllegalArgumentException> { issuer(domain = 0x10000) }
        assertFailsWith<IllegalArgumentException> { issuer(from = 5, until = 5) }
        assertFailsWith<IllegalArgumentException> { issuer().derive(TokenPurpose.TICKET, 1L shl 48) }
        assertFailsWith<IllegalArgumentException> { VerifierConfig(skewBuckets = 127) }
    }

    @Test
    fun `mac covers all 64 bits of the bucket`() {
        val token = signer().newToken()
        val macs = (0 until 64).map { tokenMac(secret, token, 1L shl it).toHexString() } + tokenMac(secret, token, 0).toHexString()
        assertEquals(65, macs.toSet().size)
    }
}
