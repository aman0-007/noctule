package dev.sonicsdk.auth.internal

import dev.sonicsdk.core.wire.AckBody
import dev.sonicsdk.core.wire.AckStatus
import dev.sonicsdk.core.wire.Frame
import dev.sonicsdk.core.wire.TokenBody
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal const val KEY_BYTES = 32

internal fun hmacSha256(key: ByteArray, vararg parts: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
    init(SecretKeySpec(key, "HmacSHA256"))
    parts.forEach(::update)
    doFinal()
}

/** RFC 5869. */
internal fun hkdfSha256(
    inputKey: ByteArray,
    info: ByteArray,
    salt: ByteArray = ByteArray(KEY_BYTES),
    size: Int = KEY_BYTES,
): ByteArray {
    val pseudoRandomKey = hmacSha256(salt, inputKey)
    val out = ByteArray(size)
    var block = ByteArray(0)
    var offset = 0
    var counter = 1
    while (offset < size) {
        val next = hmacSha256(pseudoRandomKey, block, info, byteArrayOf(counter++.toByte()))
        block.fill(0)
        block = next
        val n = minOf(block.size, size - offset)
        block.copyInto(out, offset, 0, n)
        offset += n
    }
    block.fill(0)
    pseudoRandomKey.fill(0)
    return out
}

// The MAC inputs, as specified in docs/WIRE_FORMAT.md. Every field after a label has a fixed size.

/** Uses the full [bucket] in place of the frame's one-byte window. Ignores the MAC in [token]. */
internal fun tokenMac(key: ByteArray, token: Frame, bucket: Long): ByteArray {
    val bytes = token.encode()
    val header = bytes.copyOf(3)
    val subjectAndNonce = bytes.copyOfRange(4, 14)
    val fullBucket = ByteBuffer.allocate(Long.SIZE_BYTES).putLong(bucket).array()
    return hmacSha256(key, TOKEN_LABEL, header, fullBucket, subjectAndNonce).copyOf(TokenBody.MAC_BYTES)
}

internal fun ackMac(key: ByteArray, token: Frame, status: AckStatus): ByteArray {
    val headerAndStatus = AckBody(status, ByteArray(AckBody.MAC_BYTES)).toFrame(token.domainId).encode().copyOf(4)
    return hmacSha256(key, ACK_LABEL, headerAndStatus, token.encode()).copyOf(AckBody.MAC_BYTES)
}

private val TOKEN_LABEL = "sonic/v1/token".toByteArray(Charsets.US_ASCII)
private val ACK_LABEL = "sonic/v1/ack".toByteArray(Charsets.US_ASCII)
