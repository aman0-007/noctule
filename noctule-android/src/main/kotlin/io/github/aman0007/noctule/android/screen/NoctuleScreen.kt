package io.github.aman0007.noctule.android.screen

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContract
import io.github.aman0007.noctule.android.NoctuleClient
import io.github.aman0007.noctule.android.NoctuleConfig
import io.github.aman0007.noctule.auth.KeySource
import io.github.aman0007.noctule.auth.RedemptionPolicy
import io.github.aman0007.noctule.auth.TokenKey
import io.github.aman0007.noctule.auth.TokenPurpose
import io.github.aman0007.noctule.core.wire.AckStatus

/**
 * What the ready-made screen does. Open it with [OpenNoctuleScreen]. It slides up over your app, asks for the
 * microphone, says what to do and shows how it went.
 *
 * Keep the keys open until the result arrives. They stay in memory, and are never put into an `Intent`.
 */
public sealed interface NoctuleScreen {
    /** The name of the event or class, at the top. */
    public val title: String

    /** Below the title, for example the time and the seat. */
    public val subtitle: String

    /** On a visitor's phone: shows a ticket to a phone with [CheckTickets]. */
    public class ShowTicket(
        public val key: TokenKey,
        override val title: String = "",
        override val subtitle: String = "",
    ) : NoctuleScreen {
        init {
            requireTicket(key)
        }
    }

    /**
     * On the phone of a student or guest: waits until a phone with [TakeAttendance] calls, and answers.
     * Also for a queue that is let in with [NoctuleClient.admitCrowd].
     */
    public class ShowPresence(
        public val key: TokenKey,
        override val title: String = "",
        override val subtitle: String = "",
    ) : NoctuleScreen {
        init {
            requireTicket(key)
        }
    }

    /**
     * On the staff's phone: lets in one visitor after another, until it is closed.
     *
     * @param people names to show for ticket numbers, if you have them
     */
    public class CheckTickets(
        public val keys: KeySource,
        public val domainId: Int,
        override val title: String = "",
        override val subtitle: String = "",
        public val people: Map<Long, String> = emptyMap(),
        public val policy: RedemptionPolicy = RedemptionPolicy.SingleUse,
    ) : NoctuleScreen

    /**
     * On the teacher's phone: calls everyone on the list and shows who is there. Takes about 3.5 seconds for each
     * phone that answers.
     *
     * @param people their numbers and names, in the order of the list
     */
    public class TakeAttendance(
        public val keys: KeySource,
        public val domainId: Int,
        public val people: Map<Long, String>,
        override val title: String = "",
        override val subtitle: String = "",
    ) : NoctuleScreen {
        init {
            require(people.isNotEmpty()) { "people must not be empty" }
        }
    }
}

private fun requireTicket(key: TokenKey) =
    require(key.purpose == TokenPurpose.TICKET) { "The key must be for ${TokenPurpose.TICKET}" }

/** How it went. */
public sealed interface ScreenResult {
    /** The ticket was accepted, or the person was marked present. */
    public data object Verified : ScreenResult

    /** The other phone refused, for example with [AckStatus.ALREADY_REDEEMED]. */
    public data class Refused(val status: AckStatus) : ScreenResult

    /** The user closed the screen before there was an answer. The other phone may still have counted them. */
    public data object Closed : ScreenResult

    /** Staff: who was let in or is present, each once, in that order. */
    public data class Checked(val subjectIds: List<Long>) : ScreenResult
}

/**
 * Opens a [NoctuleScreen]:
 *
 * ```
 * val gate = registerForActivityResult(OpenNoctuleScreen()) { result ->
 *     if (result == ScreenResult.Verified) welcome()
 * }
 * gate.launch(NoctuleScreen.ShowTicket(key, title = "Harbour Nights"))
 * ```
 *
 * In Compose, use `rememberLauncherForActivityResult`. The microphone does one thing at a time, so stop what your own
 * [NoctuleClient] is doing first.
 *
 * @param config use the same as for your own [NoctuleClient], if you changed it
 */
public class OpenNoctuleScreen(
    private val config: NoctuleConfig = NoctuleConfig(),
) : ActivityResultContract<NoctuleScreen, ScreenResult>() {

    override fun createIntent(context: Context, input: NoctuleScreen): Intent {
        val app = context.applicationContext
        return Opening(input, config.messages.profile, { NoctuleClient(app, config) }).intent(context)
    }

    override fun parseResult(resultCode: Int, intent: Intent?): ScreenResult {
        if (resultCode != Activity.RESULT_OK || intent == null) return ScreenResult.Closed
        val status = intent.getStringExtra(STATUS)
        return when {
            intent.hasExtra(SUBJECT_IDS) -> ScreenResult.Checked(intent.getLongArrayExtra(SUBJECT_IDS)!!.toList())
            status != null -> AckStatus.valueOf(status).let {
                if (it == AckStatus.VERIFIED) ScreenResult.Verified else ScreenResult.Refused(it)
            }
            else -> ScreenResult.Closed
        }
    }

    internal companion object {
        private const val STATUS = "status"
        private const val SUBJECT_IDS = "subjectIds"

        /** What [parseResult] reads. */
        fun resultIntent(result: ScreenResult) = Intent().apply {
            when (result) {
                ScreenResult.Verified -> putExtra(STATUS, AckStatus.VERIFIED.name)
                is ScreenResult.Refused -> putExtra(STATUS, result.status.name)
                is ScreenResult.Checked -> putExtra(SUBJECT_IDS, result.subjectIds.toLongArray())
                ScreenResult.Closed -> Unit
            }
        }
    }
}
