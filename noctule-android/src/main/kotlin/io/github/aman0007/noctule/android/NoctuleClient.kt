package io.github.aman0007.noctule.android

import android.content.Context
import io.github.aman0007.noctule.audio.AndroidPcmPort
import io.github.aman0007.noctule.audio.AudioConfig
import io.github.aman0007.noctule.audio.AudioDiagnostics
import io.github.aman0007.noctule.audio.AudioProblem
import io.github.aman0007.noctule.audio.MicrophoneGuard
import io.github.aman0007.noctule.audio.OutputDeviceType
import io.github.aman0007.noctule.audio.SensorConfig
import io.github.aman0007.noctule.audio.UltrasonicChannelSensor
import io.github.aman0007.noctule.auth.KeySource
import io.github.aman0007.noctule.auth.RedemptionPolicy
import io.github.aman0007.noctule.auth.ReplayStore
import io.github.aman0007.noctule.auth.RoomReplayStore
import io.github.aman0007.noctule.auth.TokenKey
import io.github.aman0007.noctule.auth.TokenPurpose
import io.github.aman0007.noctule.auth.TokenSigner
import io.github.aman0007.noctule.auth.TokenVerifier
import io.github.aman0007.noctule.auth.VerifierConfig
import io.github.aman0007.noctule.core.audio.ChannelSensor
import io.github.aman0007.noctule.core.audio.ChannelState
import io.github.aman0007.noctule.core.audio.MonotonicClock
import io.github.aman0007.noctule.core.audio.PcmPort
import io.github.aman0007.noctule.core.modem.AcousticModem
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.session.AckMode
import io.github.aman0007.noctule.core.session.CallSession
import io.github.aman0007.noctule.core.session.ChallengeEvent
import io.github.aman0007.noctule.core.session.ChallengeOutcome
import io.github.aman0007.noctule.core.session.ChallengeResponderConfig
import io.github.aman0007.noctule.core.session.ChallengeResponderSession
import io.github.aman0007.noctule.core.session.ChallengeSenderConfig
import io.github.aman0007.noctule.core.session.ChallengeSenderSession
import io.github.aman0007.noctule.core.session.GateSession
import io.github.aman0007.noctule.core.session.MessageConfig
import io.github.aman0007.noctule.core.session.MessageSession
import io.github.aman0007.noctule.core.session.ResponderConfig
import io.github.aman0007.noctule.core.session.ResponderEvent
import io.github.aman0007.noctule.core.session.ResponderSession
import io.github.aman0007.noctule.core.session.RollCallEvent
import io.github.aman0007.noctule.core.session.SendProgress
import io.github.aman0007.noctule.core.session.SendResult
import io.github.aman0007.noctule.core.session.SenderSession
import io.github.aman0007.noctule.core.session.SessionConfig
import io.github.aman0007.noctule.core.session.SessionState
import io.github.aman0007.noctule.modem.ggwave.GgwaveModem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** Configuration for [NoctuleClient]. */
public data class NoctuleConfig(
    val audio: AudioConfig = AudioConfig(),
    val replayDatabaseName: String = DEFAULT_REPLAY_DATABASE,
    /**
     * Never forget a redemption until [ReplayStore.markSynced] is called on [NoctuleClient.replayStore].
     * Only for apps that upload them, or the database grows forever.
     */
    val keepReplayUntilSynced: Boolean = false,
    /** For [NoctuleClient.send] and [NoctuleClient.messages]. */
    val messages: MessageConfig = MessageConfig(),
) {
    public companion object {
        public const val DEFAULT_REPLAY_DATABASE: String = "noctule-replay.db"
    }
}

private class OwnedComponents(context: Context, config: NoctuleConfig) {
    val modem = GgwaveModem()
    val port = AndroidPcmPort(context, config.audio)
    val replayStore = RoomReplayStore(context, config.replayDatabaseName, config.keepReplayUntilSynced)
}

/**
 * Optional, high-level facade that wires `noctule-core`, `noctule-audio`, `noctule-auth`, and
 * `noctule-modem-ggwave` together into a simple Android API.
 *
 * Create one instance per screen or app scope and call [close] when finished.
 * Callers retain ownership of their [TokenKey] and [KeySource] instances.
 *
 * Safe to call from any thread, the main one included. Callbacks run in the caller's own context, and flows
 * emit in their collector's, so both may touch the UI there. The microphone and speaker do one thing at a time:
 * apart from [send] during [messages], finish or cancel one call before starting the next.
 *
 * Apps that only want one of the underlying modules (for example `noctule-modem-ggwave` alone)
 * can depend on that module directly instead of `noctule-android`.
 */
public class NoctuleClient internal constructor(
    private val modem: AcousticModem,
    audioPort: PcmPort,
    /** What this phone has redeemed. Upload [ReplayStore.unsynced], then call [ReplayStore.markSynced]. */
    public val replayStore: ReplayStore,
    public val diagnostics: StateFlow<AudioDiagnostics>,
    public val channel: StateFlow<ChannelState?>,
    public val headset: Flow<OutputDeviceType?>,
    private val preflightCheck: () -> AudioProblem?,
    private val sensorFactory: (ModemProfile) -> ChannelSensor,
    private val closeOwnedResources: () -> Unit,
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val messageConfig: MessageConfig = MessageConfig(),
) : AutoCloseable {

    private val listening =
        MicrophoneGuard(audioPort, diagnostics.map { it.microphoneSilenced == true }, preflightCheck)
    private val port = listening.port

    /**
     * Why listening is on hold, or null while it works. A phone call or another app can take the
     * microphone away; listening then continues by itself afterwards. Show [AudioProblem.advice].
     */
    public val listeningInterruption: Flow<AudioProblem?> get() = listening.interruption

    /** Active until [close]. */
    private val open = Job()

    // One session for both directions, so that it can pause listening while it sends.
    private val texts by lazy {
        MessageSession(
            modem, port, sensorFactory(messageConfig.profile), messageConfig, clock, dispatcher = dispatcher,
        )
    }

    public constructor(context: Context, config: NoctuleConfig = NoctuleConfig()) : this(
        OwnedComponents(context.applicationContext, config),
        config.messages,
    )

    private constructor(owned: OwnedComponents, messageConfig: MessageConfig) : this(
        modem = owned.modem,
        audioPort = owned.port,
        replayStore = owned.replayStore,
        diagnostics = owned.port.diagnostics,
        channel = owned.port.channel,
        headset = owned.port.headset,
        preflightCheck = owned.port::preflight,
        sensorFactory = { profile -> UltrasonicChannelSensor(SensorConfig.forProfile(profile)) },
        closeOwnedResources = {
            owned.port.close()
            owned.modem.close()
            owned.replayStore.close()
        },
        messageConfig = messageConfig,
    )

    /** Checks microphone permission and audio routing without touching hardware. Null means ready. */
    public fun preflight(): AudioProblem? = preflightCheck()

    /**
     * Plays a text for nearby phones that collect [messages], repeating it until one replies or [tryFor]
     * is over. Repeats get louder and, if that does not help, slower. Works while this phone is
     * collecting [messages] too.
     *
     * Texts are not encrypted or signed: anyone nearby can read or send them. For tickets, payments or
     * attendance use [sendToken].
     *
     * @param text up to [MAX_TEXT_BYTES] bytes of UTF-8: 280 plain English letters, or about 90 Hindi ones.
     *   Texts over 36 bytes go out in parts and take about 4 seconds for each 35 bytes.
     * @param waitForReply pass false when many phones listen, because their replies would drown each
     *   other out. The text is then played once and the result is [SendResult.Sent].
     * @param tryFor how long to keep trying, for each part. Null uses [MessageConfig.tryFor], 20 seconds by
     *   default.
     * @param onProgress for example to show "Trying again (2)"
     * @throws IllegalArgumentException if [text] is empty or too long
     */
    public suspend fun send(
        text: String,
        waitForReply: Boolean = true,
        tryFor: Duration? = null,
        onProgress: (SendProgress) -> Unit = {},
    ): SendResult = whileOpen {
        reportingTo(onProgress) { report -> texts.send(text, waitForReply, tryFor ?: messageConfig.tryFor, report) }
    }

    /**
     * Texts heard from nearby phones, each delivered once. Replies to the senders by itself. The
     * microphone stays open until collection is cancelled. Only one collection at a time, and not
     * together with [listen], [listenForChallenges], [rollCall] or [admitCrowd].
     */
    public fun messages(): Flow<String> = untilClosed { listening.resuming(texts.messages()) }

    /**
     * Sends one signed token over near-ultrasonic sound and waits for a signed acoustic ACK, repeating
     * it for up to 20 seconds. Change that with [AckMode.AcousticOffline.tryFor].
     *
     * @param onState Optional callback receiving state updates while sending.
     */
    public suspend fun sendToken(
        key: TokenKey,
        profile: ModemProfile = ModemProfile.DEFAULT,
        ackMode: AckMode = AckMode.AcousticOffline(),
        sessionConfig: SessionConfig = SessionConfig(),
        onState: ((SessionState) -> Unit)? = null,
    ): SessionState.Terminal = whileOpen {
        val signer = TokenSigner(key)
        val session = SenderSession(
            modem = modem,
            port = port,
            sensor = sensorFactory(profile),
            authenticator = signer,
            config = sessionConfig,
            clock = clock,
            dispatcher = dispatcher,
        )
        val token = signer.newToken()
        if (onState == null) return@whileOpen session.send(token, ackMode = ackMode, profile = profile)
        var lastState: SessionState? = null
        val emitState: (SessionState) -> Unit = { state ->
            if (state != lastState) {
                lastState = state
                onState(state)
            }
        }
        val stateJob = launch(start = CoroutineStart.UNDISPATCHED) { session.state.collect(emitState) }
        try {
            session.send(token, ackMode = ackMode, profile = profile).also(emitState)
        } finally {
            stateJob.cancel()
        }
    }

    /** Sends a one-way signed broadcast token with no ACK expected. */
    public suspend fun sendBroadcast(
        key: TokenKey,
        profile: ModemProfile = ModemProfile.DEFAULT,
        sessionConfig: SessionConfig = SessionConfig(),
    ): SessionState.Terminal = sendToken(
        key = key,
        profile = profile,
        ackMode = AckMode.None,
        sessionConfig = sessionConfig,
    )

    /** Waits for a validator's `CHALLENGE` frame, replies with a bound token, and awaits an ACK. */
    public suspend fun respondToChallenge(
        domainId: Int,
        key: TokenKey,
        profile: ModemProfile = ModemProfile.DEFAULT,
        config: ChallengeSenderConfig = ChallengeSenderConfig(domainId = domainId),
    ): ChallengeOutcome = whileOpen {
        val signer = TokenSigner(key)
        val session = ChallengeSenderSession(
            modem = modem,
            port = port,
            sensor = sensorFactory(profile),
            authenticator = signer,
            responder = signer,
            config = config,
            clock = clock,
            dispatcher = dispatcher,
        )
        session.respond(profile)
    }

    /**
     * Listens for tokens matching [domainId], verifies them against [keys] and the replay ledger,
     * and optionally answers with signed ACKs. Cancelling collection stops listening and closes
     * the internal verifier automatically.
     */
    public fun listen(
        keys: KeySource,
        domainId: Int,
        purpose: TokenPurpose = TokenPurpose.TICKET,
        policy: RedemptionPolicy = RedemptionPolicy.SingleUse,
        acknowledge: Boolean = true,
        profiles: Set<ModemProfile> = ModemProfile.DEFAULT.withSlower,
        verifierConfig: VerifierConfig = VerifierConfig(redemptionPolicy = policy),
    ): Flow<ResponderEvent> = withVerifier(keys, purpose, verifierConfig) { verifier ->
        val session = ResponderSession(
            modem = modem,
            port = port,
            authenticator = verifier,
            config = ResponderConfig(
                domainId = domainId,
                acknowledge = acknowledge,
                profiles = profiles,
            ),
            clock = clock,
            dispatcher = dispatcher,
        )
        listening.resuming(session.listen())
    }

    /**
     * Runs the challenge-response validator flow: emits a fresh `CHALLENGE` whenever [triggers]
     * emits, verifies the bound token reply against [keys] and the replay ledger, and sends an ACK.
     */
    public fun listenForChallenges(
        keys: KeySource,
        domainId: Int,
        triggers: Flow<Unit>,
        purpose: TokenPurpose = TokenPurpose.TICKET,
        policy: RedemptionPolicy = RedemptionPolicy.SingleUse,
        acknowledge: Boolean = true,
        profiles: Set<ModemProfile> = setOf(ModemProfile.DEFAULT),
        challengeProfile: ModemProfile = profiles.firstOrNull() ?: ModemProfile.DEFAULT,
        verifierConfig: VerifierConfig = VerifierConfig(redemptionPolicy = policy),
    ): Flow<ChallengeEvent> = withVerifier(keys, purpose, verifierConfig) { verifier ->
        val session = ChallengeResponderSession(
            modem = modem,
            port = port,
            sensor = sensorFactory(challengeProfile),
            authenticator = verifier,
            config = ChallengeResponderConfig(
                domainId = domainId,
                acknowledge = acknowledge,
                profiles = profiles,
                challengeProfile = challengeProfile,
            ),
            clock = clock,
            dispatcher = dispatcher,
        )
        listening.resuming(session.listen(triggers))
    }

    /**
     * Calls the holders of [subjectIds] one by one and lists who answered and who is missing, for
     * example to take attendance. Their phones must be in [waitForCall]. Takes about 3.5 seconds for
     * each phone that is present, and calls the others up to [rounds] times.
     */
    public fun rollCall(
        keys: KeySource,
        domainId: Int,
        subjectIds: Collection<Long>,
        rounds: Int = 3,
        purpose: TokenPurpose = TokenPurpose.TICKET,
        policy: RedemptionPolicy = RedemptionPolicy.SingleUse,
        profile: ModemProfile = ModemProfile.DEFAULT,
        verifierConfig: VerifierConfig = VerifierConfig(redemptionPolicy = policy),
    ): Flow<RollCallEvent> = withVerifier(keys, purpose, verifierConfig) { verifier ->
        gate(verifier, domainId, profile).rollCall(subjectIds, rounds)
    }

    /**
     * Like [listen], but for a crowd: asks who is waiting and calls those phones one by one, so that they
     * do not talk over each other. Their phones must be in [waitForCall]. Runs until cancelled.
     */
    public fun admitCrowd(
        keys: KeySource,
        domainId: Int,
        purpose: TokenPurpose = TokenPurpose.TICKET,
        policy: RedemptionPolicy = RedemptionPolicy.SingleUse,
        profile: ModemProfile = ModemProfile.DEFAULT,
        verifierConfig: VerifierConfig = VerifierConfig(redemptionPolicy = policy),
    ): Flow<ResponderEvent> = withVerifier(keys, purpose, verifierConfig) { verifier ->
        listening.resuming(gate(verifier, domainId, profile).admit())
    }

    /**
     * Stays silent until a [rollCall] or [admitCrowd] calls this phone, then sends a signed token and
     * waits for the decision. Fails with `AckTimeout(0)` if nobody called within [waitFor].
     */
    public suspend fun waitForCall(
        key: TokenKey,
        waitFor: Duration = 2.minutes,
        profile: ModemProfile = ModemProfile.DEFAULT,
        onState: (SessionState) -> Unit = {},
    ): SessionState.Terminal = whileOpen {
        val signer = TokenSigner(key)
        val session = CallSession(modem, port, signer, clock = clock, dispatcher = dispatcher)
        reportingTo(onState) { report ->
            session.answer(key.domainId, key.subjectId, waitFor, profile, report, signer::newToken)
        }
    }

    private fun gate(verifier: TokenVerifier, domainId: Int, profile: ModemProfile) = GateSession(
        modem = modem,
        port = port,
        sensor = sensorFactory(profile),
        authenticator = verifier,
        config = ResponderConfig(domainId = domainId, profiles = profile.withSlower),
        clock = clock,
        dispatcher = dispatcher,
    )

    /** Closes the verifier when collection of the flow ends. */
    private fun <T> withVerifier(
        keys: KeySource,
        purpose: TokenPurpose,
        config: VerifierConfig,
        events: (TokenVerifier) -> Flow<T>,
    ): Flow<T> = untilClosed {
        flow {
            TokenVerifier(keys = keys, store = replayStore, purpose = purpose, config = config).use { verifier ->
                emitAll(events(verifier))
            }
        }
    }

    /** Runs [block], and cancels it if the client is closed meanwhile. */
    private suspend fun <T> whileOpen(block: suspend CoroutineScope.() -> T): T {
        checkOpen()
        return coroutineScope {
            val scope = this
            val closing = launch(start = CoroutineStart.UNDISPATCHED) {
                open.join()
                scope.cancel(CLOSED)
            }
            try {
                block()
            } catch (e: Exception) {
                // Work that was still using the database or modem may fail in its own way first.
                if (!open.isActive && e !is CancellationException) throw CancellationException(CLOSED, e)
                throw e
            } finally {
                closing.cancel()
            }
        }
    }

    /** The flow of [events], which ends by itself when the client is closed. */
    private fun <T> untilClosed(events: () -> Flow<T>): Flow<T> = flow {
        checkOpen()
        try {
            whileOpen { emitAll(events()) }
        } catch (e: CancellationException) {
            // The collector was cancelled, or wants no more. Only our own cancellation ends quietly.
            currentCoroutineContext().ensureActive()
            if (open.isActive) throw e
        }
    }

    private fun checkOpen() = check(open.isActive) { CLOSED }

    /** Passes reports that [block] makes on a background thread to [callback], in order, in the caller's context. */
    private suspend fun <R, T> reportingTo(callback: (R) -> Unit, block: suspend ((R) -> Unit) -> T): T = coroutineScope {
        val reports = Channel<R>(Channel.UNLIMITED)
        launch { for (report in reports) callback(report) }
        try {
            block { reports.trySend(it) }
        } finally {
            reports.close()
        }
    }

    /**
     * Forgets redemptions that expired before a time in Unix seconds, and returns how many. Tickets that are
     * still valid stay spent. Listening already does this once an hour, a day after they expire.
     */
    public suspend fun pruneReplayStore(
        expiredBeforeEpochSeconds: Long = System.currentTimeMillis() / 1000,
    ): Int = replayStore.prune(expiredBeforeEpochSeconds)

    /**
     * Turns off the microphone and speaker, and closes the replay database. Flows end, and a call that is
     * still running is cancelled. Afterwards the client cannot be used again. Closing twice does nothing.
     */
    override fun close() {
        if (open.complete()) closeOwnedResources()
    }

    public companion object {
        private const val CLOSED = "NoctuleClient is closed"

        /** The longest text [send] accepts, in bytes of UTF-8. */
        public const val MAX_TEXT_BYTES: Int = MessageSession.MAX_TEXT_BYTES
    }
}
