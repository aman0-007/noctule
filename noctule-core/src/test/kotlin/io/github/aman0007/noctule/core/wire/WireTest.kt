package io.github.aman0007.noctule.core.wire

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class WireTest {
    private val mac = byteArrayOf(0xA0.toByte(), 1, 2, 3, 4, 5, 6, 7)
    private val token = TokenBody(0xFE, 0x0102_0304_0506, 0xDEADBEEF.toInt(), mac).toFrame(0xBEEF)

    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun withCrc(bytes: ByteArray): ByteArray = bytes.copyOf().also {
        it.putBigEndian(it.size - 2, Crc16.compute(it, it.size - 2).toLong(), 2)
    }

    private fun errorOf(bytes: ByteArray) = assertIs<FrameDecodeResult.Invalid>(Frame.decode(bytes)).error

    @Test
    fun `crc matches the CCITT-FALSE check value`() {
        assertEquals(0x29B1, Crc16.compute("123456789".toByteArray()))
        assertEquals(0xFFFF, Crc16.compute(ByteArray(0)))
    }

    @Test
    fun `token layout is pinned byte for byte`() {
        val bytes = token.encode()
        assertEquals(24, bytes.size)
        // header 01|0001|00, domain, window, subject, nonce, mac
        assertContentEquals(hex("44 BEEF FE 010203040506 DEADBEEF A001020304050607"), bytes.copyOf(22))
        assertEquals(Crc16.compute(bytes, 22).toLong(), bytes.getBigEndian(22, 2))
    }

    @Test
    fun `ack layout is pinned byte for byte`() {
        val bytes = AckBody(AckStatus.EXPIRED, hex("AABBCCDDEEFF")).toFrame(1).encode()
        assertEquals(12, bytes.size)
        assertContentEquals(hex("48 0001 03 AABBCCDDEEFF"), bytes.copyOf(10))
    }

    @Test
    fun `random frames of every type round-trip`() {
        val random = Random(1)
        repeat(500) {
            val type = FrameType.entries.random(random)
            val frame = Frame(
                type, random.nextInt(0x10000), random.nextBytes(type.frameClass.bodyBytes), random.nextInt(4),
            )
            assertEquals(FrameDecodeResult.Valid(frame), Frame.decode(frame.encode()))
        }
    }

    @Test
    fun `bodies round-trip at their limits`() {
        for (nonce in listOf(Int.MIN_VALUE, -1, 0, Int.MAX_VALUE)) {
            val body = TokenBody.parse(TokenBody(255, TokenBody.MAX_SUBJECT_ID, nonce, mac).toFrame(0xFFFF))
            assertEquals(255, body.window)
            assertEquals(TokenBody.MAX_SUBJECT_ID, body.subjectId)
            assertEquals(nonce, body.nonce)
            assertContentEquals(mac, body.mac)
        }
        val nonce = ByteArray(7) { (-it).toByte() }
        assertContentEquals(nonce, ChallengeBody.parse(ChallengeBody(nonce).toFrame(9)).nonce)
        for (status in AckStatus.entries) {
            assertEquals(status, AckBody.parse(AckBody(status, ByteArray(6)).toFrame(9))?.status)
        }
    }

    @Test
    fun `every one and two bit error is detected`() {
        val good = token.encode()
        val bits = good.size * 8
        for (a in 0 until bits) for (b in a until bits) {
            val bad = good.copyOf()
            bad[a / 8] = (bad[a / 8].toInt() xor (1 shl (a % 8))).toByte()
            if (b != a) bad[b / 8] = (bad[b / 8].toInt() xor (1 shl (b % 8))).toByte()
            assertEquals(FrameError.BAD_CRC, errorOf(bad))
        }
    }

    @Test
    fun `malformed input is reported and never throws`() {
        val random = Random(2)
        repeat(2_000) { Frame.decode(random.nextBytes(random.nextInt(64))) }
        assertEquals(FrameError.BAD_LENGTH, errorOf(ByteArray(0)))
        assertEquals(FrameError.BAD_LENGTH, errorOf(ByteArray(23)))
        assertEquals(FrameError.BAD_CRC, errorOf(ByteArray(24)))

        val futureVersion = token.encode().also { it[0] = 0x84.toByte() }
        assertEquals(FrameError.UNSUPPORTED_VERSION, errorOf(withCrc(futureVersion)))
        val reservedType = token.encode().also { it[0] = 0x7C }
        assertEquals(FrameError.UNKNOWN_TYPE, errorOf(withCrc(reservedType)))
        // An ACK type in a STANDARD-length frame.
        val wrongLength = token.encode().also { it[0] = 0x48 }
        assertEquals(FrameError.BAD_LENGTH, errorOf(withCrc(wrongLength)))
    }

    @Test
    fun `unknown ack status parses to null`() {
        assertNull(AckBody.parse(Frame(FrameType.ACK, 1, ByteArray(7))))
        assertNull(AckBody.parse(Frame(FrameType.ACK, 1, ByteArray(7) { -1 })))
    }

    @Test
    fun `out of range fields are rejected`() {
        assertFailsWith<IllegalArgumentException> { TokenBody(256, 1, 1, mac) }
        assertFailsWith<IllegalArgumentException> { TokenBody(0, TokenBody.MAX_SUBJECT_ID + 1, 1, mac) }
        assertFailsWith<IllegalArgumentException> { TokenBody(0, -1, 1, mac) }
        assertFailsWith<IllegalArgumentException> { TokenBody(0, 1, 1, ByteArray(7)) }
        assertFailsWith<IllegalArgumentException> { Frame(FrameType.ACK, 0x10000, ByteArray(7)) }
        assertFailsWith<IllegalArgumentException> { Frame(FrameType.ACK, 1, ByteArray(8)) }
    }

    @Test
    fun `frames do not alias caller arrays`() {
        val body = ByteArray(7)
        val frame = Frame(FrameType.CHALLENGE, 1, body)
        val before = frame.encode()
        body[0] = 1
        frame.body[1] = 1
        assertContentEquals(before, frame.encode())
    }

    @Test
    fun `window reconstructs within skew and across the byte wrap`() {
        for (now in listOf(255L, 256L, 511L, 512L, 60_000_000L)) {
            for (offset in -1L..1L) {
                assertEquals(now + offset, TimeWindow.reconstruct(TimeWindow.toWire(now + offset), now))
            }
            assertNull(TimeWindow.reconstruct(TimeWindow.toWire(now - 2), now))
            assertNull(TimeWindow.reconstruct(TimeWindow.toWire(now + 2), now))
        }
    }

    @Test
    fun `same wire window one wrap later is a different bucket`() {
        val issued = TimeWindow.bucketAt(1_800_000_000)
        val oneWrapLater = TimeWindow.bucketAt(1_800_000_000 + 256 * TimeWindow.BUCKET_SECONDS)
        val reconstructed = TimeWindow.reconstruct(TimeWindow.toWire(issued), oneWrapLater)
        // The wire byte matches again, so only the 64-bit MAC input tells the two apart.
        assertEquals(oneWrapLater, reconstructed)
        assertNotEquals(issued, reconstructed)
    }
}
