package dev.sonicsdk.android

import android.content.Context
import dev.sonicsdk.audio.AndroidPcmPort
import dev.sonicsdk.audio.AudioConfig
import dev.sonicsdk.audio.AudioDiagnostics
import dev.sonicsdk.audio.AudioProblem
import dev.sonicsdk.audio.OutputDeviceType
import dev.sonicsdk.audio.SensorConfig
import dev.sonicsdk.audio.UltrasonicChannelSensor
import dev.sonicsdk.auth.KeySource
import dev.sonicsdk.auth.RedemptionPolicy
import dev.sonicsdk.auth.ReplayStore
import dev.sonicsdk.auth.RoomReplayStore
import dev.sonicsdk.auth.TokenKey
import dev.sonicsdk.auth.TokenPurpose
import dev.sonicsdk.auth.TokenSigner
import dev.sonicsdk.auth.TokenVerifier
import dev.sonicsdk.auth.VerifierConfig
import dev.sonicsdk.core.audio.ChannelSensor
import dev.sonicsdk.core.audio.ChannelState
import dev.sonicsdk.core.audio.MonotonicClock
import dev.sonicsdk.core.audio.PcmPort
import dev.sonicsdk.core.modem.AcousticModem
import dev.sonicsdk.core.modem.ModemProfile
import dev.sonicsdk.core.session.AckMode
import dev.sonicsdk.core.session.ChallengeEvent
import dev.sonicsdk.core.session.ChallengeOutcome
import dev.sonicsdk.core.session.ChallengeResponderConfig
import dev.sonicsdk.core.session.ChallengeResponderSession
import dev.sonicsdk.core.session.ChallengeSenderConfig
import dev.sonicsdk.core.session.ChallengeSenderSession
import dev.sonicsdk.core.session.MessageConfig
import dev.sonicsdk.core.session.MessageSession
import dev.sonicsdk.core.session.ResponderConfig
import dev.sonicsdk.core.session.ResponderEvent
import dev.sonicsdk.core.session.ResponderSession
import dev.sonicsdk.core.session.SendResult
import dev.sonicsdk.core.session.SenderSession
import dev.sonicsdk.core.session.SessionConfig
import dev.sonicsdk.core.session.SessionState
import dev.sonicsdk.core.wire.TextBody
import dev.sonicsdk.modem.ggwave.GgwaveModem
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

/** Configuration for [SonicClient]. */
public data class SonicConfig(
    val audio: AudioConfig = AudioConfig(),
    val replayDatabaseName: String = DEFAULT_REPLAY_DATABASE,
    val keepReplayUntilSynced: Boolean = false,
    /** For [SonicClient.send] and [SonicClient.messages]. */
    val messages: MessageConfig = MessageConfig(),
) {
    public companion object {
        public const val DEFAULT_REPLAY_DATABASE: String = "sonic-replay.db"
    }
}

private class OwnedComponents(context: Context, config: SonicConfig) {
    val modem = GgwaveModem()
    val port = AndroidPcmPort(context, config.audio)
    val replayStore = RoomReplayStore(context, config.replayDatabaseName, config.keepReplayUntilSynced)
}

/**
 * Optional, high-level facade that wires `sonic-core`, `sonic-audio`, `sonic-auth`, and
 * `sonic-modem-ggwave` together into a simple Android API.
 *
 * Create one instance per screen or app scope and call [close] when finished.
 * Callers retain ownership of their [TokenKey] and [KeySource] instances.
 *
 * Apps that only want one of the underlying modules (for example `sonic-modem-ggwave` alone)
 * can depend on that module directly instead of `sonic-android`.
 */
public class SonicClient internal constructor(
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

    public constructor(context: Context, config: SonicConfig = SonicConfig()) : this(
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
