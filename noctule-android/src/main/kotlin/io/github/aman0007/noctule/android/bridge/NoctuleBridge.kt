package io.github.aman0007.noctule.android.bridge

import android.app.Activity
import android.content.Context
import io.github.aman0007.noctule.android.NoctuleClient
import io.github.aman0007.noctule.android.NoctuleConfig
import io.github.aman0007.noctule.android.screen.Opening
import io.github.aman0007.noctule.android.screen.ScreenResult
import io.github.aman0007.noctule.auth.TokenPurpose
import io.github.aman0007.noctule.core.session.ChallengeSenderConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.function.Supplier
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * [NoctuleClient] for frameworks that can only pass plain values: the Flutter and React Native packages.
 * Kotlin and Java apps should use [NoctuleClient].
 *
 * The app picks an ID for each call. A [Listener] then gets any number of `value` events for it, and at the
 * end one `done` or `error`. May be called from any thread; the listener runs on the main thread.
 */
public class NoctuleBridge internal constructor(
    private val listener: Listener,
    private val dispatcher: CoroutineDispatcher,
    private val activity: Supplier<Activity?> = Supplier { null },
    private val createClient: (NoctuleConfig) -> NoctuleClient,
) : AutoCloseable {
    /** Receives `{id, type, value}`, where the value consists of maps, lists, strings, numbers and booleans. */
    public fun interface Listener {
        public fun onEvent(event: Map<String, Any?>)
    }

    private class Call(val method: String) {
        lateinit var job: Job

        /** Each emission asks for one challenge. Used by `listenForChallenges`. */
        val triggers = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val usesAudio get() = method in TEXTS || method in TICKETS
    }

    // Everything below is only touched on the dispatcher, which runs one thing at a time.
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val calls = LinkedHashMap<Int, Call>()
    private var config = NoctuleConfig()
    private var openClient: NoctuleClient? = null
    private val client get() = openClient ?: createClient(config).also { openClient = it }

    /** @param activity the visible one, for `openScreen` */
    @JvmOverloads
    public constructor(context: Context, listener: Listener, activity: Supplier<Activity?> = Supplier { null }) : this(
        listener,
        Dispatchers.Main,
        activity,
        { NoctuleClient(context.applicationContext, it) },
    )

    /** Starts [method] with [arguments]. [id] must not be in use. */
    public fun start(id: Int, method: String, arguments: Map<String, Any?>) {
        scope.launch {
            val call = Call(method)
            val others = calls.values.toList()
            call.job = scope.launch(start = CoroutineStart.LAZY) {
                val (type, value) = try {
                    waitForAudio(call, others)
                    "done" to run(call, others, Arguments(arguments)) { emit(id, "value", it) }
                } catch (e: Exception) {
                    "error" to errorValue(e)
                }
                // First, so that the app can start the next call as soon as it hears that this one ended.
                calls.remove(id, call)
                emit(id, type, value)
            }
            calls[id] = call
            call.job.start()
        }
    }

    /** Ends a call. It still reports an `error` with the code `cancelled`. Does nothing if it is over. */
    public fun cancel(id: Int) {
        scope.launch { calls[id]?.job?.cancel() }
    }

    /** Ends everything without further events. The bridge cannot be used again. */
    override fun close() {
        scope.launch {
            scope.cancel()
            openClient?.close()
        }
    }

    private fun emit(id: Int, type: String, value: Any?) {
        if (scope.coroutineContext[Job]?.isActive == true) {
            listener.onEvent(mapOf("id" to id, "type" to type, "value" to value))
        }
    }

    /** The microphone does one thing at a time, but texts can be sent while listening for them. */
    private suspend fun waitForAudio(call: Call, others: List<Call>) {
        if (!call.usesAudio) return
        for (other in others) {
            val canShare = call.method in TEXTS && other.method in TEXTS &&
                (call.method == "send" || other.method == "send")
            if (!other.usesAudio || canShare) continue
            if (other.job.isActive) throw BusyException(other.method)
            other.job.join() // Already cancelled, and about to let go of the microphone.
        }
    }

    private suspend fun run(call: Call, others: List<Call>, args: Arguments, report: (Any?) -> Unit): Any? =
        when (call.method) {
            "configure" -> {
                val newConfig = args.config()
                stop(others)
                openClient?.close()
                openClient = null
                config = newConfig
                null
            }
            "stop" -> stop(others.filter { it.usesAudio })
            "preflight" -> client.preflight()?.toValue()
            "interruptions" -> client.listeningInterruption.reportTo { report(it?.toValue()) }
            "send" -> client.send(
                args.required("text"),
                waitForReply = args.flag("waitForReply", true),
                tryFor = args.duration("tryForMs"),
                onProgress = { report(it.toValue()) },
            ).toValue()
            "messages" -> client.messages().reportTo(report)
            "sendToken" -> args.tokenKey().use { key ->
                client.sendToken(key, config.messages.profile, args.ackMode()) { it.toProgress()?.let(report) }.toValue()
            }
            "waitForCall" -> args.tokenKey().use { key ->
                client.waitForCall(key, args.duration("waitForMs") ?: 2.minutes, config.messages.profile) {
                    it.toProgress()?.let(report)
                }.toValue()
            }
            "respondToChallenge" -> args.tokenKey().use { key ->
                val waitFor = args.duration("waitForMs") ?: 30.seconds
                val challenge = ChallengeSenderConfig(key.domainId, challengeTimeout = waitFor)
                client.respondToChallenge(key.domainId, key, config.messages.profile, challenge).toValue()
            }
            "listen" -> args.keys().use { keys ->
                client.listen(
                    keys, keys.domainId, args.purpose(keys), args.policy(),
                    acknowledge = args.flag("acknowledge", args.purpose(keys) == TokenPurpose.TICKET),
                    profiles = config.messages.profile.withSlower,
                ).reportTo { report(it.toValue()) }
            }
            "admitCrowd" -> args.keys().use { keys ->
                client.admitCrowd(keys, keys.domainId, args.purpose(keys), args.policy(), config.messages.profile)
                    .reportTo { report(it.toValue()) }
            }
            "rollCall" -> args.keys().use { keys ->
                client.rollCall(
                    keys, keys.domainId, args.numbers("subjectIds"), args.int("rounds", 3), args.purpose(keys),
                    args.policy(), config.messages.profile,
                ).reportTo { report(it.toValue()) }
            }
            "listenForChallenges" -> args.keys().use { keys ->
                client.listenForChallenges(
                    keys, keys.domainId, call.triggers, args.purpose(keys), args.policy(),
                    profiles = setOf(config.messages.profile),
                ).reportTo { report(it.toValue()) }
            }
            "openScreen" -> openScreen(args)
            "challenge" -> calls[args.int("listener")]?.triggers?.tryEmit(Unit)
            "deriveKey" -> args.issuerKey().use { issuer ->
                issuer.derive(args.purpose(), args.number("subjectId")).use { it.toValue() }
            }
            "unsynced" -> client.replayStore.unsynced(args.int("limit", 100)).map { it.toValue() }
            "markSynced" -> client.replayStore.markSynced(args.redemptionIds()).let { null }
            "pruneExpired" -> client.pruneReplayStore()
            else -> throw IllegalArgumentException("Unknown method: ${call.method}")
        }

    private suspend fun stop(calls: List<Call>): Any? {
        calls.forEach { it.job.cancel() }
        calls.forEach { it.job.join() }
        return null
    }

    /** Suspends until the screen is closed. Closes it if cancelled. */
    private suspend fun openScreen(args: Arguments): Value = args.screenKeys().use { keys ->
        val screen = args.screen(keys)
        val shownOver = checkNotNull(activity.get()) { "No activity is visible to open the screen over" }
        val result = CompletableDeferred<ScreenResult>()
        val opening =
            Opening(screen, config.messages.profile, { client }, ownsClient = false, onFinished = result::complete)
        try {
            shownOver.startActivity(opening.intent(shownOver))
            result.await().toValue()
        } finally {
            opening.close()
            opening.finish()
            withContext(NonCancellable) { result.join() } // The microphone is free after this.
        }
    }

    private suspend fun <T> Flow<T>.reportTo(report: (T) -> Unit): Any? {
        collect { report(it) }
        return null
    }

    private fun Arguments.config(): NoctuleConfig {
        val default = NoctuleConfig()
        val profile = profile(default.messages.profile)
        return default.copy(
            audio = default.audio.copy(
                targetVolume = float("volume") ?: default.audio.targetVolume,
                telemetryProfile = profile,
            ),
            keepReplayUntilSynced = flag("keepUntilSynced", false),
            messages = default.messages.copy(channel = int("channel", 0), profile = profile),
        )
    }

    private fun Arguments.duration(name: String): Duration? = numberOrNull(name)?.milliseconds

    private companion object {
        val TEXTS = setOf("send", "messages")
        val TICKETS = setOf(
            "sendToken", "waitForCall", "respondToChallenge", "listen", "admitCrowd", "rollCall", "listenForChallenges",
            "openScreen",
        )
    }
}

internal class BusyException(method: String) :
    IllegalStateException("The microphone is in use by $method. Stop that first.")
