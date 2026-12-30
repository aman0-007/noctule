package io.github.aman0007.noctule.android

import android.content.Context
import io.github.aman0007.noctule.audio.AndroidPcmPort
import io.github.aman0007.noctule.audio.AudioConfig
import io.github.aman0007.noctule.audio.AudioDiagnostics
import io.github.aman0007.noctule.audio.AudioProblem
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
import io.github.aman0007.noctule.core.session.ChallengeEvent
import io.github.aman0007.noctule.core.session.ChallengeOutcome
import io.github.aman0007.noctule.core.session.ChallengeResponderConfig
import io.github.aman0007.noctule.core.session.ChallengeResponderSession
import io.github.aman0007.noctule.core.session.ChallengeSenderConfig
import io.github.aman0007.noctule.core.session.ChallengeSenderSession
import io.github.aman0007.noctule.core.session.MessageConfig
import io.github.aman0007.noctule.core.session.MessageSession
import io.github.aman0007.noctule.core.session.ResponderConfig
import io.github.aman0007.noctule.core.session.ResponderEvent
import io.github.aman0007.noctule.core.session.ResponderSession
import io.github.aman0007.noctule.core.session.SendResult
import io.github.aman0007.noctule.core.session.SenderSession
import io.github.aman0007.noctule.core.session.SessionConfig
import io.github.aman0007.noctule.core.session.SessionState
import io.github.aman0007.noctule.core.wire.TextBody
import io.github.aman0007.noctule.modem.ggwave.GgwaveModem
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlin.time.Duration

/** Configuration for [NoctuleClient]. */
public data class NoctuleConfig(
    val audio: AudioConfig = AudioConfig(),
    val replayDatabaseName: String = DEFAULT_REPLAY_DATABASE,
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
 * Apps that only want one of the underlying modules (for example `noctule-modem-ggwave` alone)
 * can depend on that module directly instead of `noctule-android`.
 */
public class NoctuleClient internal constructor(
    private val modem: AcousticModem,
    private val port: PcmPort,
    private val replayStore: ReplayStore,
    public val diagnostics: StateFlow<AudioDiagnostics>,
    public val channel: StateFlow<ChannelState?>,
    public val headset: Flow<OutputDeviceType?>,
    private val preflightCheck: () -> AudioProblem?,
    private val sensorFactory: (ModemProfile) -> ChannelSensor,
    private val closeOwnedResources: () -> Unit,
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    messageConfig: MessageConfig = MessageConfig(),
) : AutoCloseable {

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
        port = owned.port,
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
     * Plays a short text for nearby phones that collect [messages], repeating it until one replies or
     * [tryFor] is over.
     * Works while this phone is collecting [messages] too.
     *
     * Texts are not encrypted or signed: anyone nearby can read or send them. For tickets, payments or
     * attendance use [sendToken].
     *
     * @param text up to [MAX_TEXT_BYTES] bytes of UTF-8: 36 plain English letters, or about 12 Hindi ones
     * @param waitForReply pass false when many phones listen, because their replies would drown each
     *   other out. The text is then played once and the result is [SendResult.Sent].
     * @param tryFor how long to keep trying. Null uses [MessageConfig.tryFor], 20 seconds by default.
     * @throws IllegalArgumentException if [text] is empty or too long
     */
    public suspend fun send(
        text: String,
        waitForReply: Boolean = true,
        tryFor: Duration? = null,
    ): SendResult = if (tryFor == null) texts.send(text, waitForReply) else texts.send(text, waitForReply, tryFor)

    /**
     * Texts heard from nearby phones, each delivered once. Replies to the senders by itself. The
     * microphone stays open until collection is cancelled. Only one collection at a time, and not
     * together with [listen] or [listenForChallenges].
     */
    public fun messages(): Flow<String> = texts.messages()

    /**
     * Sends one signed token over near-ultrasonic sound and waits for a signed acoustic ACK.
     *
     * @param onState Optional callback receiving state updates while sending.
     */
    public suspend fun sendToken(
        key: TokenKey,
        profile: ModemProfile = ModemProfile.DEFAULT,
        ackMode: AckMode = AckMode.AcousticOffline(),
        sessionConfig: SessionConfig = SessionConfig(),
        onState: ((SessionState) -> Unit)? = null,
    ): SessionState {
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
        if (onState == null) {
            return session.send(token, ackMode = ackMode, profile = profile)
        }
        var lastState: SessionState? = null
        val emitState: (SessionState) -> Unit = { state ->
            if (state != lastState) {
                lastState = state
                onState(state)
            }
        }
        return coroutineScope {
            val stateJob = launch(start = CoroutineStart.UNDISPATCHED) { session.state.collect(emitState) }
            try {
                session.send(token, ackMode = ackMode, profile = profile).also(emitState)
            } finally {
                stateJob.cancel()
            }
        }
    }

    /** Sends a one-way signed broadcast token with no ACK expected. */
    public suspend fun sendBroadcast(
        key: TokenKey,
        profile: ModemProfile = ModemProfile.DEFAULT,
        sessionConfig: SessionConfig = SessionConfig(),
    ): SessionState = sendToken(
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
    ): ChallengeOutcome {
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
        return session.respond(profile)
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
        profiles: Set<ModemProfile> = setOf(ModemProfile.DEFAULT),
        verifierConfig: VerifierConfig = VerifierConfig(redemptionPolicy = policy),
    ): Flow<ResponderEvent> = flow {
        val verifier = TokenVerifier(
            keys = keys,
            store = replayStore,
            purpose = purpose,
            config = verifierConfig,
        )
        try {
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
            emitAll(session.listen())
        } finally {
            verifier.close()
        }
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
    ): Flow<ChallengeEvent> = flow {
        val verifier = TokenVerifier(
            keys = keys,
            store = replayStore,
            purpose = purpose,
            config = verifierConfig,
        )
        try {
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
            emitAll(session.listen(triggers))
        } finally {
            verifier.close()
        }
    }

    /** Removes expired records from the local replay ledger (or all records with the default). */
    public suspend fun pruneReplayStore(expiredBeforeEpochSeconds: Long = Long.MAX_VALUE): Int =
        replayStore.prune(expiredBeforeEpochSeconds)

    /** Releases the modem, audio port, and replay database owned by this client. */
    override fun close(): Unit = closeOwnedResources()

    public companion object {
        /** The longest text [send] accepts, in bytes of UTF-8. */
        public const val MAX_TEXT_BYTES: Int = TextBody.MAX_TEXT_BYTES
    }
}
