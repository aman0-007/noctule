package io.github.aman0007.noctule.auth.internal

import io.github.aman0007.noctule.core.wire.AckBody
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.TokenBody
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal const val KEY_BYTES = 32
private const val MAX_HKDF_BYTES = 255 * KEY_BYTES

private val hmacThreadLocal = ThreadLocal.withInitial { Mac.getInstance("HmacSHA256") }

private fun hmac(): Mac = checkNotNull(hmacThreadLocal.get())

internal fun hmacSha256(key: ByteArray, vararg parts: ByteArray): ByteArray = hmac().run {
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
    require(size in 0..MAX_HKDF_BYTES) { "HKDF size must be in 0..$MAX_HKDF_BYTES, was $size" }
    val pseudoRandomKey = hmacSha256(salt, inputKey)
    val out = ByteArray(size)
    var block = ByteArray(0)
    var offset = 0
    var counter = 1
    val counterByte = ByteArray(1)
    while (offset < size) {
        counterByte[0] = counter++.toByte()
        val next = hmacSha256(pseudoRandomKey, block, info, counterByte)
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
    val fullBucket = ByteArray(Long.SIZE_BYTES)
    for (i in 0 until Long.SIZE_BYTES) {
        fullBucket[i] = (bucket ushr (8 * (Long.SIZE_BYTES - 1 - i))).toByte()
    }
    val digest = hmac().run {
        init(SecretKeySpec(key, "HmacSHA256"))
        update(TOKEN_LABEL)
        update(bytes, 0, 3)
        update(fullBucket)
        update(bytes, 4, 10)
        doFinal()
    }
    fullBucket.fill(0)
    return digest.copyOf(TokenBody.MAC_BYTES).also { digest.fill(0) }
}

internal fun challengeTokenMac(key: ByteArray, challenge: Frame, token: Frame, bucket: Long): ByteArray {
    val challengeBytes = challenge.encode()
    val tokenBytes = token.encode()
    val fullBucket = ByteArray(Long.SIZE_BYTES)
    for (i in 0 until Long.SIZE_BYTES) {
        fullBucket[i] = (bucket ushr (8 * (Long.SIZE_BYTES - 1 - i))).toByte()
    }
    val digest = hmac().run {
        init(SecretKeySpec(key, "HmacSHA256"))
        update(CHALLENGE_TOKEN_LABEL)
        update(challengeBytes)
        update(tokenBytes, 0, 3)
        update(fullBucket)
        update(tokenBytes, 4, 10)
        doFinal()
    }
    fullBucket.fill(0)
    return digest.copyOf(TokenBody.MAC_BYTES).also { digest.fill(0) }
}

internal fun ackMac(key: ByteArray, token: Frame, status: AckStatus): ByteArray {
    val ackBytes = AckBody(status, EMPTY_ACK_MAC).toFrame(token.domainId).encode()
    val digest = hmac().run {
        init(SecretKeySpec(key, "HmacSHA256"))
        update(ACK_LABEL)
        update(ackBytes, 0, 4)
        update(token.encode())
        doFinal()
    }
    return digest.copyOf(AckBody.MAC_BYTES).also { digest.fill(0) }
}

private val EMPTY_ACK_MAC = ByteArray(AckBody.MAC_BYTES)
private val TOKEN_LABEL = "sonic/v1/token".toByteArray(Charsets.US_ASCII)
private val CHALLENGE_TOKEN_LABEL = "sonic/v1/token-challenge".toByteArray(Charsets.US_ASCII)
private val ACK_LABEL = "sonic/v1/ack".toByteArray(Charsets.US_ASCII)
