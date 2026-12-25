package dev.sonicsdk.bench

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import dev.sonicsdk.audio.AndroidPcmPort
import dev.sonicsdk.audio.AudioConfig
import dev.sonicsdk.audio.RoutePolicy
import dev.sonicsdk.audio.SensorConfig
import dev.sonicsdk.audio.UltrasonicChannelSensor
import dev.sonicsdk.audio.audioProblem
import dev.sonicsdk.core.audio.ChannelState
import dev.sonicsdk.core.audio.PcmPort
import dev.sonicsdk.core.modem.DecoderConfig
import dev.sonicsdk.core.modem.ModemProfile
import dev.sonicsdk.core.session.FailureReason
import dev.sonicsdk.core.session.ResponderConfig
import dev.sonicsdk.core.session.ResponderEvent
import dev.sonicsdk.core.session.ResponderSession
import dev.sonicsdk.core.session.SenderSession
import dev.sonicsdk.core.session.SessionState
import dev.sonicsdk.core.wire.Frame
import dev.sonicsdk.core.wire.FrameClass
import dev.sonicsdk.core.wire.TokenBody
import dev.sonicsdk.modem.ggwave.GgwaveModem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

enum class Role { Sender, Validator }

data class Settings(
    val role: Role = Role.Sender,
    val profile: ModemProfile = ModemProfile.DEFAULT,
    val routePolicy: RoutePolicy = RoutePolicy.BlockOnHeadset,
)

data class Live(
    val headline: String = "",
    val canSend: Boolean = false,
    val channel: ChannelState? = null,
    val microphone: String = "-",
    val route: String = "-",
)

/** Runs one role at a time until cancelled, reporting to [live] and [log]. */
class Bench(private val context: Context, private val log: (String) -> Unit) {
    val live = MutableStateFlow(Live())
    private val sendTaps = Channel<Long>(Channel.CONFLATED)
    private val subjectId = Random.nextLong(TokenBody.MAX_SUBJECT_ID)
    private val tally = Tally()

    fun send() {
        sendTaps.trySend(SystemClock.elapsedRealtime())
    }

    fun startCondition(name: String) {
        tally.reset()
        log("===== $name =====")
    }

    /** Runs the native modem without any sound, to separate JNI problems from acoustic ones. */
    suspend fun checkNativeModem() = withContext(Dispatchers.Default) {
        val abi = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS.first() else Build.SUPPORTED_32_BIT_ABIS.first()
        log("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), $abi")
        try {
            val modem = GgwaveModem()
            val payload = InsecureAuthenticator.newToken(subjectId).encode()
            val startedAt = SystemClock.elapsedRealtimeNanos()
            val pcm = modem.encode(payload, ModemProfile.DEFAULT)
            val encodedAt = SystemClock.elapsedRealtimeNanos()
            // Trailing silence, because the decoder reports a frame only once its burst has ended.
            val decoded = modem.openDecoder(DecoderConfig(setOf(ModemProfile.DEFAULT), setOf(FrameClass.STANDARD)))
                .use { it.decode(pcm.copyOf(pcm.size + 24_000)) }
            val ok = decoded.singleOrNull()?.bytes.contentEquals(payload)
            val encodeMs = (encodedAt - startedAt) / 1_000_000
            val decodeMs = (SystemClock.elapsedRealtimeNanos() - encodedAt) / 1_000_000
            log("Native modem ${if (ok) "OK" else "FAILED: decoded ${decoded.size} frames"} (encode $encodeMs ms, decode $decodeMs ms)")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) { // Includes UnsatisfiedLinkError, which is what this looks for.
            log("Native modem FAILED: $e")
        }
    }

    /** Never throws, so that a broken phone can still show and share its log. */
    suspend fun run(settings: Settings) {
        try {
            runRole(settings)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("STOPPED: ${e.describe()}")
            headline("STOPPED: ${e.describe()}")
        }
    }

    private suspend fun runRole(settings: Settings): Unit = coroutineScope {
        live.value = Live(headline = "Starting")
        sendTaps.tryReceive() // Drops a tap left over from earlier settings.
        log("${settings.role}, ${settings.profile}, ${settings.routePolicy}, media volume ${mediaVolume()}")
        val port = AndroidPcmPort(
            context, AudioConfig(routePolicy = settings.routePolicy, telemetryProfile = settings.profile),
        )
        val measured = MeasuredPort(port, log)
        launch { reportHardware(port) }
        launch { reportHeadset(port, settings.routePolicy) }
        launch { port.channel.collect { state -> live.value = live.value.copy(channel = state) } }
        launch(Dispatchers.Default) { reportSignals(port) }
        when (settings.role) {
            Role.Sender -> runSender(measured, settings.profile)
            Role.Validator -> runValidator(measured, settings.profile)
        }
    }

    private suspend fun CoroutineScope.runSender(port: MeasuredPort, profile: ModemProfile) {
        val session = SenderSession(
            GgwaveModem(), port, UltrasonicChannelSensor(SensorConfig.forProfile(profile)), InsecureAuthenticator,
        )
        launch {
            session.state.collect { state ->
                if (state !is SessionState.Terminal && state != SessionState.Idle) headline("$state")
            }
        }
        headline("Ready")
        while (true) {
            // Keeps the channel meter alive between sends. The session opens its own microphone.
            val monitor = launch { keepOpen { port.input.collect {} } }
            live.value = live.value.copy(canSend = true)
            val tappedAt = sendTaps.receive()
            live.value = live.value.copy(canSend = false)
            monitor.cancelAndJoin()

            val token = InsecureAuthenticator.newToken(subjectId)
            log("TX ${token.name()}")
            port.firstBurstAt = null
            val result = session.send(token, profile = profile)
            val doneAt = SystemClock.elapsedRealtime()
            val sinceTap = doneAt - tappedAt
            when (result) {
                is SessionState.Failed -> {
                    log("FAILED ${result.reason.describe()} after $sinceTap ms")
                    headline("FAILED: ${result.reason.describe()}")
                    tally.add(null)
                }
                else -> {
                    val sinceBurst = port.firstBurstAt?.let { doneAt - it }
                    log("VERIFIED in $sinceTap ms from tap, $sinceBurst ms from first burst, ${port.bursts} burst(s)")
                    headline("VERIFIED in $sinceTap ms")
                    tally.add(sinceTap)
                }
            }
            log(tally.toString())
        }
    }

    private suspend fun runValidator(port: PcmPort, profile: ModemProfile) {
        val session = ResponderSession(
            GgwaveModem(), port, InsecureAuthenticator,
            ResponderConfig(InsecureAuthenticator.DOMAIN_ID, profiles = setOf(profile)),
        )
        var accepted = 0
        keepOpen {
            headline("Listening")
            session.listen().collect { event ->
                when (event) {
                    is ResponderEvent.Accepted -> {
                        accepted++
                        log("RX ${event.token.name()} accepted (#$accepted)")
                        headline("ACCEPTED #$accepted")
                    }
                    is ResponderEvent.DuplicateSuppressed -> log("RX ${event.token.name()} again: its ACK was missed")
                    is ResponderEvent.Rejected -> log("RX ${event.token.name()} rejected: ${event.status}")
                    is ResponderEvent.Dropped -> log("RX dropped: ${event.reason}")
                    is ResponderEvent.AckFailed -> {
                        log("ACK FAILED: ${event.cause.describe()}")
                        headline("ACK FAILED: ${event.cause.describe()}")
                    }
                }
            }
        }
    }

    /** Retries after a failure such as a connected headset, logging each new reason once. */
    private suspend fun keepOpen(block: suspend () -> Unit) {
        var lastProblem: String? = null
        while (true) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val problem = e.describe()
                if (problem != lastProblem) log("Microphone closed: $problem")
                lastProblem = problem
                headline("Blocked: $problem")
            }
            delay(1_000)
        }
    }

    private suspend fun reportHardware(port: AndroidPcmPort) = coroutineScope {
        launch {
            port.diagnostics.distinctUntilChangedBy { Triple(it.microphoneSource, it.captureTimestamps, it.microphoneSilenced) }
                .collect {
                    val source = it.microphoneSource ?: return@collect
                    live.value = live.value.copy(microphone = "$source")
                    // The other two arrive within a second of opening the microphone.
                    if (it.captureTimestamps == null) return@collect
                    log("Mic $source, capture timestamps ${it.captureTimestamps}, silenced ${it.microphoneSilenced}")
                }
        }
        port.diagnostics.distinctUntilChangedBy { it.completedBursts }.collect {
            if (it.completedBursts == 0) return@collect
            live.value = live.value.copy(route = "${it.outputRoute}")
            log("Out ${it.outputRoute}, speaker latency ${it.outputLatency ?: "not reported"}")
        }
    }

    private suspend fun reportHeadset(port: AndroidPcmPort, policy: RoutePolicy) {
        var warned = false
        port.headset.collect { headset ->
            if (headset != null) {
                val effect = if (policy == RoutePolicy.BlockOnHeadset) "bursts will be blocked" else "forcing the speaker"
                log("WARNING headset connected: $headset, $effect")
                live.value = live.value.copy(route = "$headset connected!")
            } else if (warned) {
                log("Headset disconnected")
                live.value = live.value.copy(route = "-")
            }
            warned = headset != null
        }
    }

    /** Logs each sound heard in the modem's band, whether or not it could be decoded. */
    private suspend fun reportSignals(port: AndroidPcmPort) {
        var startedAt = 0L
        var lastBusyAt = 0L
        var peak: ChannelState? = null
        port.channel.collect { state ->
            val now = SystemClock.elapsedRealtime()
            if (state?.busy == true) {
                if (peak == null) startedAt = now
                lastBusyAt = now
                if (state.snrDb > (peak?.snrDb ?: Float.NEGATIVE_INFINITY)) peak = state
                return@collect
            }
            val loudest = peak ?: return@collect
            if (state != null && now - lastBusyAt < 100) return@collect // Bursts have short fades.
            peak = null
            val length = lastBusyAt - startedAt
            if (length >= 200) log("Heard $length ms, peak SNR %.1f dB, level %.1f dB".format(loudest.snrDb, loudest.bandLevelDb))
        }
    }

    private fun headline(text: String) {
        live.value = live.value.copy(headline = text)
    }

    private fun mediaVolume(): String {
        val manager = context.getSystemService(AudioManager::class.java)
        return "${manager.getStreamVolume(AudioManager.STREAM_MUSIC)}/${manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}"
    }

    private fun Frame.name() = TokenBody.parse(this).let { "%06x-%04x".format(it.subjectId and 0xFFFFFF, it.nonce) }

    private fun Throwable.describe() = audioProblem?.toString() ?: toString()

    private fun FailureReason.describe() = audioProblem?.toString() ?: toString()
}

/** Success count and times for one test condition. */
private class Tally {
    private var sent = 0
    private val timesMs = mutableListOf<Long>()

    fun reset() {
        sent = 0
        timesMs.clear()
    }

    fun add(verifiedInMs: Long?) {
        sent++
        verifiedInMs?.let(timesMs::add)
    }

    override fun toString(): String {
        val median = timesMs.sorted().getOrNull(timesMs.size / 2)
        return "Tally: ${timesMs.size}/$sent verified" + if (median != null) ", median $median ms" else ""
    }
}
