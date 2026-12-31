package io.github.aman0007.noctule.android.screen

import android.content.Intent
import android.view.View
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import io.github.aman0007.noctule.android.NoctuleClient
import io.github.aman0007.noctule.android.R
import io.github.aman0007.noctule.auth.IssuerKey
import io.github.aman0007.noctule.auth.TokenPurpose
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.wire.AckStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/** The real screen, opened and closed as an app does it. */
class NoctuleScreenDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val issuer = IssuerKey(1, ByteArray(32), 0, Long.MAX_VALUE)

    private fun open(screen: NoctuleScreen, check: (NoctuleScreenActivity) -> Unit): ScreenResult {
        val result = CompletableDeferred<ScreenResult>()
        lateinit var intent: Intent
        instrumentation.runOnMainSync {
            intent = Opening(screen, ModemProfile.DEFAULT, { NoctuleClient(context) }, onFinished = result::complete)
                .intent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val activity = instrumentation.startActivitySync(intent) as NoctuleScreenActivity
        instrumentation.runOnMainSync {
            check(activity)
            activity.findViewById<View>(R.id.noctule_close).performClick()
        }
        return runBlocking { withTimeout(20.seconds) { result.await() } }
    }

    private fun NoctuleScreenActivity.text(id: Int) = findViewById<TextView>(id).text.toString()

    @Test
    fun aVisitorOpensAndClosesIt() {
        val ticket = issuer.derive(TokenPurpose.TICKET, 42)
        val result = open(NoctuleScreen.ShowTicket(ticket, title = "नमस्ते मेला", subtitle = "Gate 3")) {
            assertEquals("न", it.text(R.id.noctule_initial))
            assertEquals("Gate 3", it.text(R.id.noctule_event_details))
        }
        assertEquals(ScreenResult.Closed, result)
    }

    @Test
    fun aTeacherSeesTheWholeClass() {
        val names = mapOf(1L to "Asha", 2L to "")
        val result = open(NoctuleScreen.TakeAttendance({ _, _, _, _ -> emptyList() }, 1, names)) {
            val rows = it.findViewById<android.view.ViewGroup>(R.id.noctule_people)
            assertEquals(2, rows.childCount)
            assertEquals("No. 2", rows.getChildAt(1).findViewById<TextView>(R.id.noctule_person_name).text.toString())
        }
        assertEquals(ScreenResult.Checked(emptyList()), result)
    }

    @Test
    fun resultsSurviveTheTripThroughAndroid() {
        val results = AckStatus.entries.filter { it != AckStatus.VERIFIED }.map { ScreenResult.Refused(it) } +
            ScreenResult.Verified + ScreenResult.Closed + ScreenResult.Checked(listOf(3, 1))
        for (result in results) {
            val intent = OpenNoctuleScreen.resultIntent(result)
            assertEquals(result, OpenNoctuleScreen().parseResult(android.app.Activity.RESULT_OK, intent))
        }
        assertEquals(ScreenResult.Closed, OpenNoctuleScreen().parseResult(android.app.Activity.RESULT_CANCELED, null))
    }
}
