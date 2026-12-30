package io.github.aman0007.noctule.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Real AudioRecord and AudioTrack. Needs `RECORD_AUDIO` granted, except for
 * [missingPermissionIsATypedFailure], which only runs when it is not.
 */
class AndroidPcmPortTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val port = AndroidPcmPort(context)
    private val hasPermission =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private var volumeBefore = 0

    @Before
    fun setUp() {
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 4, 0)
        volumeBefore = volume()
    }

    @After
    fun volumeIsBackToNormal() = assertEquals(volumeBefore, volume())

    @Test
    fun missingPermissionIsATypedFailure() = runBlocking {
        assumeTrue(!hasPermission)
        assertEquals(AudioProblem.MicrophonePermissionMissing, port.preflight())
        val error = assertFailsWith<AudioProblemException> { port.input.first() }
        assertEquals(AudioProblem.MicrophonePermissionMissing, error.problem)
    }

    @Test
    fun capturesContiguousDatedAudio() = runBlocking {
        assumeTrue(hasPermission)
        assertNull(port.preflight())
        val before = System.nanoTime()
        val arrivals = mutableListOf<Long>()
        val chunks = port.input.onEach { arrivals += System.nanoTime() }.take(100).toList()
        val after = System.nanoTime()

        assertTrue(chunks.all { it.length == 960 })
        assertTrue(chunks.all { chunk -> chunk.samples.all { it.isFinite() && it in -1f..1f } })
        val agesMs = chunks.zip(arrivals) { chunk, arrival -> (arrival - chunk.captureNanos) / 1e6 }
        val spanMs = (chunks.last().captureNanos - chunks.first().captureNanos) / 1e6
        val arrivalSpanMs = (arrivals.last() - arrivals.first()) / 1e6
        note("capture ${port.diagnostics.value} span=$spanMs arrivals=$arrivalSpanMs age=${agesMs.min()}..${agesMs.max()}")
        // Dates must follow the audio, 99 steps of 20 ms, and stretch no further than its delivery did.
        // They may lag behind delivery: emulated microphones stall even for a plain AudioRecord.
        val longestSpanMs = maxOf(1_980.0, arrivalSpanMs) + 100
        assertTrue(spanMs in 1_880.0..longestSpanMs, "captured over $spanMs ms but arrived over $arrivalSpanMs ms")
        assertTrue(agesMs.all { it in 15.0..2_000.0 }, "ages $agesMs")
        val stepsMs = chunks.zipWithNext { a, b -> (b.captureNanos - a.captureNanos) / 1e6 }
        assertTrue(stepsMs.all { it > -20 }, "capture times run backwards: $stepsMs")
        assertTrue(chunks.all { it.captureNanos in before - 1_000_000_000..after })
        assertEquals(chunks.size, chunks.map { System.identityHashCode(it.samples) }.toSet().size)
        assertNotNull(port.diagnostics.value.microphoneSource)
        assertNull(port.channel.value)
    }

    @Test
    fun playReturnsAfterTheAudioAndNotBefore() = runBlocking(Dispatchers.Default) {
        for (ms in listOf(300, 768, 1_408)) {
            val startedAt = SystemClock.elapsedRealtimeNanos()
            port.play(tone(ms))
            val tookMs = (SystemClock.elapsedRealtimeNanos() - startedAt) / 1e6
            val stoppingAt = SystemClock.elapsedRealtimeNanos()
            port.stop()
            val stopMs = (SystemClock.elapsedRealtimeNanos() - stoppingAt) / 1e6
            note("play $ms ms took $tookMs stop=$stopMs latency=${port.diagnostics.value.outputLatency}")
            assertEquals(volumeBefore, volume())
            assertTrue(tookMs >= ms, "$ms ms burst returned after $tookMs ms")
        }
        assertEquals(3, port.diagnostics.value.completedBursts)
    }

    @Test
    fun cancellingPlaybackIsPrompt() = runBlocking(Dispatchers.Default) {
        for (afterMs in listOf(0L, 1L, 50L, 400L)) {
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    port.play(tone(6_000))
                } finally {
                    port.stop()
                }
            }
            delay(afterMs)
            val cancelledAt = SystemClock.elapsedRealtime()
            job.cancelAndJoin()
            val took = SystemClock.elapsedRealtime() - cancelledAt
            note("cancel after $afterMs ms took $took ms")
            // Mostly system calls that restore volume and focus, which are slow on an emulator.
            assertTrue(took < 3_000, "took $took ms")
            assertEquals(volumeBefore, volume())
        }
    }

    @Test
    fun stopFromAnotherThreadInterruptsPlayback() = runBlocking(Dispatchers.Default) {
        val play = async { runCatching { port.play(tone(3_000)) } }
        withTimeoutUntil { volume() != volumeBefore }
        delay(200)
        port.stop()
        val error = assertIs<AudioProblemException>(play.await().exceptionOrNull())
        assertEquals(AudioProblem.PlaybackStopped, error.problem)
        repeat(3) { port.stop() }
    }

    @Test
    fun playingWhileCapturingWorksAndCaptureCanBeCancelled() = runBlocking(Dispatchers.Default) {
        assumeTrue(hasPermission)
        var received = 0
        val capture = launch { port.input.collect { received++ } }
        // The channel is measured only while someone watches it.
        val watcher = launch { port.channel.collect { } }
        withTimeoutUntil { received > 5 }
        port.play(tone(768))
        port.stop()
        val afterPlay = received
        withTimeoutUntil { received > afterPlay + 5 && port.channel.value != null }
        val cancelledAt = SystemClock.elapsedRealtime()
        capture.cancelAndJoin()
        assertTrue(SystemClock.elapsedRealtime() - cancelledAt < 1_000)
        assertNull(port.channel.value)
        watcher.cancelAndJoin()
    }

    @Test
    fun volumeIsRaisedOnlyDuringTheBurst() = runBlocking(Dispatchers.Default) {
        val play = launch { port.play(tone(1_500)) }
        withTimeoutUntil { volume() == 12 }
        play.join()
        assertEquals(volumeBefore, volume())
    }

    @Test
    fun repeatedUseLeaksNothing() = runBlocking(Dispatchers.Default) {
        assumeTrue(hasPermission)
        // Android allows an app about 40 tracks, so leaked ones would also make later cycles fail.
        cycle(5)
        val descriptors = openDescriptors()
        cycle(60)
        val after = openDescriptors()
        note("descriptors $descriptors -> $after")
        assertTrue(after <= descriptors + 8, "file descriptors grew from $descriptors to $after")
        assertFalse(audioManager.activePlaybackConfigurations.any { it.audioAttributes.usage == burstUsage })
        assertTrue(audioManager.activeRecordingConfigurations.isEmpty())
    }

    @Test
    fun speakerOnlyDeviceReportsNoHeadset() = runBlocking {
        assertNull(port.headset.first())
    }

    @Test
    fun forcedSpeakerAndUntouchedVolumePlay() = runBlocking(Dispatchers.Default) {
        val forced = AndroidPcmPort(context, AudioConfig(RoutePolicy.ForceSpeaker, targetVolume = null))
        forced.play(tone(200))
        assertEquals(volumeBefore, volume())
        forced.stop()
        assertEquals(1, forced.diagnostics.value.completedBursts)
    }

    private suspend fun cycle(times: Int) = repeat(times) { i ->
        port.input.take(1).toList()
        val job = kotlinx.coroutines.CoroutineScope(Dispatchers.Default).launch {
            try {
                port.play(tone(100))
            } finally {
                port.stop()
            }
        }
        if (i % 2 == 0) job.join() else job.cancelAndJoin()
    }

    private suspend fun withTimeoutUntil(condition: () -> Boolean) = kotlinx.coroutines.withTimeout(20_000) {
        while (!condition()) delay(5)
    }

    private val burstUsage = android.media.AudioAttributes.USAGE_MEDIA
    private fun openDescriptors() = File("/proc/self/fd").list().orEmpty().size
    private fun volume() = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
    private fun tone(ms: Int) = FloatArray(ms * 48) { (0.3 * sin(2 * PI * 17_000 * it / 48_000)).toFloat() }
    private fun note(text: String) {
        Log.i("NoctuleAudioTest", text)
    }
}
