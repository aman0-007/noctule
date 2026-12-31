package io.github.aman0007.noctule.android.bridge

import io.github.aman0007.noctule.android.screen.NoctuleScreen
import io.github.aman0007.noctule.auth.IssuerKey
import io.github.aman0007.noctule.auth.KeySource
import io.github.aman0007.noctule.auth.RedemptionId
import io.github.aman0007.noctule.auth.RedemptionPolicy
import io.github.aman0007.noctule.auth.TokenKey
import io.github.aman0007.noctule.auth.TokenPurpose
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.session.AckMode
import java.util.Base64

/** Reads what Dart or JavaScript passed. Numbers arrive as Int, Long or Double. */
internal class Arguments(private val values: Map<*, *>) {
    fun <T : Any> required(name: String, value: T?): T = requireNotNull(value) { "$name is missing" }

    fun required(name: String): String = required(name, values[name] as? String)

    fun numberOrNull(name: String): Long? = (values[name] as? Number)?.toWholeNumber(name)

    fun number(name: String): Long = required(name, numberOrNull(name))

    fun int(name: String, default: Int? = null): Int =
        Math.toIntExact(numberOrNull(name) ?: default?.toLong() ?: required(name, null))

    fun float(name: String): Float? = (values[name] as? Number)?.toFloat()

    fun flag(name: String, default: Boolean): Boolean = values[name] as? Boolean ?: default

    fun numbers(name: String): List<Long> =
        required(name, values[name] as? List<*>).map { required(name, it as? Number).toWholeNumber(name) }

    fun profile(default: ModemProfile): ModemProfile = when (val name = values["profile"]) {
        null -> default
        "robust" -> ModemProfile.ROBUST
        "balanced" -> ModemProfile.BALANCED
        "fast" -> ModemProfile.FAST
        "narrowband" -> ModemProfile.NARROWBAND
        else -> throw IllegalArgumentException("Unknown profile: $name")
    }

    /** What to listen for. Without a word about it, whatever the [keys] were made for. */
    fun purpose(keys: Keys): TokenPurpose = if (values["purpose"] == null) keys.purpose else purpose()

    fun purpose(): TokenPurpose = when (val name = values["purpose"]) {
        null, "ticket" -> TokenPurpose.TICKET
        "broadcast" -> TokenPurpose.BROADCAST
        else -> throw IllegalArgumentException("Unknown purpose: $name")
    }

    /** A key made for broadcasts is played once, because nobody answers. */
    fun ackMode(): AckMode =
        if (nested("key").purpose() == TokenPurpose.BROADCAST) AckMode.None else AckMode.AcousticOffline()

    fun tokenKey(name: String = "key"): TokenKey = nested(name).toTokenKey()

    fun issuerKey(): IssuerKey = nested("issuer").toIssuerKey()

    fun keys(): Keys = Keys(maps("keys").map { if (it.values["subjectId"] == null) it.toIssuerKey() else it.toTokenKey() })

    /** The keys of [screen]: one ticket for a visitor, or those that the staff accepts. */
    fun screenKeys(): Keys = if (values["key"] == null) keys() else Keys(listOf(tokenKey()))

    fun screen(keys: Keys): NoctuleScreen {
        val title = values["title"] as? String ?: ""
        val subtitle = values["subtitle"] as? String ?: ""
        return when (val type = required("type")) {
            "showTicket" -> NoctuleScreen.ShowTicket(keys.ticket, title, subtitle)
            "showPresence" -> NoctuleScreen.ShowPresence(keys.ticket, title, subtitle)
            "checkTickets" ->
                NoctuleScreen.CheckTickets(keys, keys.domainId, title, subtitle, people().orEmpty(), policy())
            "takeAttendance" ->
                NoctuleScreen.TakeAttendance(keys, keys.domainId, required("people", people()), title, subtitle)
            else -> throw IllegalArgumentException("Unknown screen: $type")
        }
    }

    private fun people(): Map<Long, String>? =
        if (values["people"] == null) null
        else maps("people").associate { it.number("subjectId") to it.required("name") }

    fun policy(): RedemptionPolicy =
        if (flag("singleUse", true)) RedemptionPolicy.SingleUse else RedemptionPolicy.MultiUse

    fun redemptionIds(): List<RedemptionId> =
        maps("redemptions").map { RedemptionId(it.int("domainId"), it.number("subjectId"), it.int("nonce")) }

    private fun nested(name: String) = Arguments(required(name, values[name] as? Map<*, *>))

    private fun maps(name: String) =
        required(name, values[name] as? List<*>).map { Arguments(required(name, it as? Map<*, *>)) }

    private fun toTokenKey() = secret { TokenKey(purpose(), int("domainId"), number("subjectId"), it, validUntil()) }

    private fun toIssuerKey() = secret { IssuerKey(int("domainId"), it, numberOrNull("validFrom") ?: 0, validUntil()) }

    private fun validUntil() = numberOrNull("validUntil") ?: Long.MAX_VALUE

    private fun <T> secret(use: (ByteArray) -> T): T {
        val bytes = try {
            Base64.getDecoder().decode(required("secret"))
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("secret must be base64", e)
        }
        return try {
            use(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private fun Number.toWholeNumber(name: String): Long =
        toLong().also { require(this !is Double || it.toDouble() == this) { "$name must be a whole number: $this" } }
}

/** The keys of one domain that a listener accepts. Wipes them when closed. */
internal class Keys(private val keys: List<AutoCloseable>) : KeySource, AutoCloseable {
    val domainId: Int

    /** The only key, of a visitor. */
    val ticket get() = requireNotNull(keys.singleOrNull() as? TokenKey) { "key is missing" }
    val purpose = keys.firstNotNullOfOrNull { (it as? TokenKey)?.purpose } ?: TokenPurpose.TICKET

    init {
        val domains = keys.map { if (it is TokenKey) it.domainId else (it as IssuerKey).domainId }.distinct()
        require(domains.size == 1) { "keys must hold at least one key, all with the same domainId" }
        domainId = domains.single()
    }

    override fun keysFor(purpose: TokenPurpose, domainId: Int, subjectId: Long, epochSeconds: Long): List<TokenKey> =
        keys.flatMap {
            when {
                it is TokenKey -> it.keysFor(purpose, domainId, subjectId, epochSeconds)
                it is IssuerKey && it.domainId == domainId && epochSeconds in it.validFrom until it.validUntil ->
                    listOf(it.derive(purpose, subjectId))
                else -> emptyList()
            }
        }

    override fun close() = keys.forEach { it.close() }
}
