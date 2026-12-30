package io.github.aman0007.noctule.eeko

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.compose.setContent
import androidx.compose.runtime.key
import androidx.test.platform.app.InstrumentationRegistry
import io.github.aman0007.noctule.core.audio.PcmChunk
import io.github.aman0007.noctule.core.audio.PcmPort
import io.github.aman0007.noctule.modem.ggwave.GgwaveModem
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import java.util.Random
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Two Eekos in one room, with the SDK's real modem. Only the speakers and microphones are simulated. */
class TwoPhonesTest {
    /** One phone's end of the air: hears faint noise and whatever the other end plays. */
    private class End : PcmPort {
        lateinit var other: End
        var damage = false
        private val arriving = ConcurrentLinkedQueue<FloatArray>()

        override val input: Flow<PcmChunk> = flow {
            val noise = Random(1)
            var next = System.nanoTime()
            while (true) {
                val samples = arriving.poll() ?: FloatArray(CHUNK)
                for (i in samples.indices) samples[i] += (noise.nextGaussian() * 0.0005).toFloat()
                emit(PcmChunk(samples, next))
                next = maxOf(next + CHUNK * 1_000_000_000L / 48_000, System.nanoTime())
                delay((next - System.nanoTime()) / 1_000_000)
            }
        }

        override suspend fun play(pcm: FloatArray) {
            for (from in pcm.indices step CHUNK) {
                val part = FloatArray(CHUNK) { if (from + it < pcm.size) pcm[from + it] * 0.1f else 0f }
                if (damage) part.fill(0.01f)
                other.arriving += part
            }
            delay(pcm.size * 1_000L / 48_000)
        }

        override suspend fun stop() = Unit
    }

    private lateinit var shownActivity: MainActivity
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** Draws the window into a file, for people to look at. */
    private fun shoot(name: String) = instrumentation.runOnMainSync {
        val view = shownActivity.window.decorView
        val shot = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(shot))
        File(instrumentation.targetContext.filesDir, "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private suspend fun until(condition: () -> Boolean) = withTimeout(120_000) { while (!condition()) delay(20) }

    private fun resumedActivity(): MainActivity = runBlocking {
        var found: MainActivity? = null
        until {
            instrumentation.runOnMainSync {
                found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<MainActivity>().firstOrNull()
            }
            found != null
        }
        found!!
    }

    private fun onTwoPhones(replyWaitMs: Long, block: suspend (Eeko, Eeko, End, (Eeko) -> Unit) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val a = End()
        val b = End()
        a.other = b
        b.other = a
        val modem = GgwaveModem()
        // Emulators may decode slower than sound arrives, so allow the reply more time than the app does.
        val eep = Eeko(scope, modem, a, replyWaitMs)
        val eeko = Eeko(scope, modem, b)
        val intent = Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // startActivitySync waits for the screen to be still, and Eeko's never is.
        instrumentation.targetContext.startActivity(intent)
        val activity = resumedActivity()
        shownActivity = activity
        try {
            runBlocking(Dispatchers.Default) {
                block(eep, eeko, a) { shown ->
                    instrumentation.runOnMainSync {
                        activity.setContent {
                            key(shown) { EekoScreen(shown, { shown.send(it, true) }, shown::startListening, startTalking = shown === eep) }
                        }
                    }
                }
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            scope.cancel()
            modem.close()
        }
    }

    @Test
    fun messageArrivesAndIsAnswered() = onTwoPhones(60_000) { eep, eeko, _, show ->
        show(eep)
        delay(SETTLE_MS)
        shoot("talk-0")
        eeko.startListening()
        until { eeko.listen.on }
        eep.send(TEXT, canHear = true)
        until {
            eep.skip()
            eep.talk.step == TalkStep.ANSWER
        }
        until { !eep.talk.busy }
        assertEquals(Answer.YES, eep.talk.answer)
        assertEquals(TEXT, eeko.lastMessage)
        assertTrue(eeko.listen.notes.isNotEmpty())
        for (step in TalkStep.entries.drop(1)) {
            instrumentation.runOnMainSync { eep.showTalk(step) }
            delay(SETTLE_MS)
            shoot("talk-${step.ordinal}")
        }
        until { !eeko.listen.showing }
        show(eeko)
        for (step in ListenStep.entries.drop(1)) {
            instrumentation.runOnMainSync { eeko.showListen(step) }
            delay(SETTLE_MS)
            shoot("listen-${step.ordinal}")
        }
        assertEquals(ListenStep.MESSAGE, eeko.listen.step)
        assertNull(eep.problem ?: eeko.problem)
    }

    @Test
    fun unreadableSoundGetsNoAnswer() = onTwoPhones(6_000) { eep, eeko, air, _ ->
        air.damage = true
        eeko.startListening()
        until { eeko.listen.on }
        eep.send("Hi", canHear = true)
        until {
            eep.skip()
            eep.talk.step == TalkStep.ANSWER
        }
        until { !eep.talk.busy }
        assertEquals(Answer.NONE, eep.talk.answer)
        assertNull(eeko.lastMessage)
    }

    private companion object {
        const val CHUNK = 960
        const val SETTLE_MS = 4_000L
        const val TEXT = "Hello from Eep 👋"
    }
}
