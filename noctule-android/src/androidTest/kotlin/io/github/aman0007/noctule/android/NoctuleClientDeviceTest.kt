package io.github.aman0007.noctule.android

import android.Manifest
import androidx.test.platform.app.InstrumentationRegistry
import io.github.aman0007.noctule.auth.IssuerKey
import io.github.aman0007.noctule.auth.IssuerKeyRing
import io.github.aman0007.noctule.auth.Redemption
import io.github.aman0007.noctule.auth.RedemptionId
import io.github.aman0007.noctule.auth.RedemptionPolicy
import io.github.aman0007.noctule.core.session.SendResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The client with its real modem, microphone, speaker and database. */
class NoctuleClientDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val config = NoctuleConfig(replayDatabaseName = "device-test.db")

    @Before
    fun allowMicrophone() {
        val command = "pm grant ${context.packageName} ${Manifest.permission.RECORD_AUDIO}"
        // The command is over once its output ends.
        android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .use { it.readBytes() }
    }

    @After
    fun removeDatabase() {
        context.deleteDatabase(config.replayDatabaseName)
    }

    @Test
    fun aSpentTicketStaysSpentAfterARestart() = runBlocking {
        val spent = Redemption(RedemptionId(1, 7, 0), redeemedAt = 1, expiresAt = Long.MAX_VALUE)
        NoctuleClient(context, config).use { assertTrue(it.replayStore.redeem(spent, RedemptionPolicy.SingleUse)) }
        NoctuleClient(context, config).use {
            assertEquals(0, it.pruneReplayStore())
            assertFalse(it.replayStore.redeem(spent, RedemptionPolicy.SingleUse))
        }
    }

    @Test
    fun playsAMessage() = runBlocking {
        NoctuleClient(context, config).use {
            assertNull(it.preflight())
            assertEquals(SendResult.Sent, withTimeout(15.seconds) { it.send("Hello", waitForReply = false) })
            assertEquals(1, it.diagnostics.value.completedBursts)
        }
    }

    @Test
    fun canBeUsedAndClosedOnTheMainThread() = runBlocking {
        val ring = IssuerKeyRing(listOf(IssuerKey(1, ByteArray(32), 0, Long.MAX_VALUE)))
        withContext(Dispatchers.Main) {
            // Twice: the second client gets the microphone only if the first let go of it.
            repeat(2) {
                val client = NoctuleClient(context, config)
                val listening = launch { client.listen(ring, domainId = 1).collect {} }
                delay(1.seconds)
                assertTrue(listening.isActive)
                assertTrue(client.diagnostics.value.microphoneSource != null, "the microphone should be open")
                client.close()
                withTimeout(3.seconds) { listening.join() }
                assertFailsWith<IllegalStateException> { client.send("Too late") }
            }
        }
    }
}
