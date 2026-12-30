package io.github.aman0007.noctule.auth

import io.github.aman0007.noctule.auth.internal.KEY_BYTES
import io.github.aman0007.noctule.auth.internal.hkdfSha256
import io.github.aman0007.noctule.core.wire.TokenBody
import java.nio.ByteBuffer

/** What a key may sign. Keys for different purposes are unrelated, so tokens cannot be swapped. */
public enum class TokenPurpose(label: String) {
    /** Shown by a rider and redeemed once by a validator, which answers with an ACK. */
    TICKET("sonic/v1/ticket"),

    /** Played by a room to any number of listeners. Nobody answers. */
    BROADCAST("sonic/v1/broadcast"),
    ;

    internal val label: ByteArray = label.toByteArray(Charsets.US_ASCII)
}

/**
 * The key for one ticket or one broadcast session. A leaked copy exposes only that one.
 *
 * It is symmetric: whoever can check these tokens can also make them.
 */
public class TokenKey(
    public val purpose: TokenPurpose,
    public val domainId: Int,
    /** The ticket, user or session ID. */
    public val subjectId: Long,
    secret: ByteArray,
    /** Verifiers accept its tokens until just before this time, in Unix seconds. Signers ignore it. */
    public val validUntil: Long = Long.MAX_VALUE,
) : KeySource, AutoCloseable {
    private val secret = secret.copyOf()
    private var closed = false

    init {
        requireScope(domainId, subjectId)
        require(secret.size == KEY_BYTES) { "secret must be $KEY_BYTES bytes, was ${secret.size}" }
    }

    /** A copy of the secret, to provision a phone. Wipe it after use. */
    public fun export(): ByteArray = use { it.copyOf() }

    override fun keysFor(purpose: TokenPurpose, domainId: Int, subjectId: Long, epochSeconds: Long): List<TokenKey> =
        if (purpose == this.purpose && domainId == this.domainId && subjectId == this.subjectId &&
            epochSeconds < validUntil
        ) {
            listOf(use { TokenKey(purpose, domainId, subjectId, it, validUntil) })
        } else {
            emptyList()
        }

    @Synchronized
    internal fun <T> use(block: (ByteArray) -> T): T {
        check(!closed) { "Key is closed" }
        return block(secret)
    }

    /** Wipes the secret. Best effort: the crypto provider may have made copies of its own. */
    @Synchronized
    override fun close() {
        closed = true
        secret.fill(0)
    }

    override fun toString(): String = "TokenKey($purpose, domainId=$domainId)"
}

/** Finds the keys that might have signed a token. */
public fun interface KeySource {
    /** Keys to try, in order. The caller closes them. */
    public fun keysFor(purpose: TokenPurpose, domainId: Int, subjectId: Long, epochSeconds: Long): List<TokenKey>
}

/**
 * A master key for one domain, meant to cover one route and day. Never put it on a rider's phone:
 * it can derive the key of every ticket.
 */
public class IssuerKey(
    public val domainId: Int,
    secret: ByteArray,
    /** Accepted from this time, in Unix seconds. */
    public val validFrom: Long,
    /** Accepted until just before this time. Include the grace period after midnight here. */
    public val validUntil: Long,
) : AutoCloseable {
    private val secret = secret.copyOf()
    private var closed = false

    init {
        requireScope(domainId)
        require(secret.size >= KEY_BYTES) { "secret must be at least $KEY_BYTES bytes, was ${secret.size}" }
        require(validFrom < validUntil) { "validFrom must be before validUntil" }
    }

    @Synchronized
    public fun derive(purpose: TokenPurpose, subjectId: Long): TokenKey {
        check(!closed) { "Key is closed" }
        return deriveLocked(purpose, subjectId)
    }

    @Synchronized
    internal fun deriveOrNull(purpose: TokenPurpose, subjectId: Long): TokenKey? =
        if (closed) null else deriveLocked(purpose, subjectId)

    private fun deriveLocked(purpose: TokenPurpose, subjectId: Long): TokenKey {
        requireScope(domainId, subjectId)
        val scope = ByteBuffer.allocate(8).putShort(domainId.toShort())
            .putShort((subjectId ushr 32).toShort()).putInt(subjectId.toInt()).array()
        val derived = hkdfSha256(secret, info = purpose.label + scope)
        return TokenKey(purpose, domainId, subjectId, derived, validUntil).also { derived.fill(0) }
    }

    /** Wipes the secret. Best effort, as for [TokenKey.close]. */
    @Synchronized
    override fun close() {
        closed = true
        secret.fill(0)
    }

    override fun toString(): String = "IssuerKey(domainId=$domainId, valid=$validFrom..<$validUntil)"
}

/**
 * The issuer keys a validator currently accepts, for example today's and yesterday's. Takes
 * ownership of its keys and wipes them when they are replaced or the ring is closed. Thread-safe.
 */
public class IssuerKeyRing(keys: Collection<IssuerKey>) : KeySource, AutoCloseable {
    private var keys = keys.toList()

    /** Swaps in a new set of keys. Safe while a session is listening. */
    @Synchronized
    public fun replace(keys: Collection<IssuerKey>) {
        val old = this.keys
        this.keys = keys.toList()
        for (key in old) if (this.keys.none { it === key }) key.close()
    }

    @Synchronized
    override fun keysFor(purpose: TokenPurpose, domainId: Int, subjectId: Long, epochSeconds: Long): List<TokenKey> {
        val derived = ArrayList<TokenKey>(keys.size)
        try {
            for (key in keys) {
                if (key.domainId == domainId && epochSeconds in key.validFrom until key.validUntil) {
                    key.deriveOrNull(purpose, subjectId)?.let { derived += it }
                }
            }
            return derived
        } catch (t: Throwable) {
            derived.forEach(TokenKey::close)
            throw t
        }
    }

    override fun close(): Unit = replace(emptyList())
}

private fun requireScope(domainId: Int, subjectId: Long = 0) {
    require(domainId in 0..0xFFFF) { "domainId must fit in 16 bits: $domainId" }
    require(subjectId in 0..TokenBody.MAX_SUBJECT_ID) { "subjectId must fit in 48 bits" }
}
