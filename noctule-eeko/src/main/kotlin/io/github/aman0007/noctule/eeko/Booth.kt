package io.github.aman0007.noctule.eeko

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.aman0007.noctule.auth.InMemoryReplayStore
import io.github.aman0007.noctule.auth.IssuerKey
import io.github.aman0007.noctule.auth.IssuerKeyRing
import io.github.aman0007.noctule.auth.RedemptionPolicy
import io.github.aman0007.noctule.auth.TokenPurpose
import io.github.aman0007.noctule.auth.TokenSigner
import io.github.aman0007.noctule.auth.TokenVerifier
import io.github.aman0007.noctule.auth.VerifierConfig
import io.github.aman0007.noctule.core.session.AckMode
import io.github.aman0007.noctule.core.session.CallSession
import io.github.aman0007.noctule.core.session.ChallengeEvent
import io.github.aman0007.noctule.core.session.ChallengeFailureReason
import io.github.aman0007.noctule.core.session.ChallengeOutcome
import io.github.aman0007.noctule.core.session.ChallengeResponderConfig
import io.github.aman0007.noctule.core.session.ChallengeResponderSession
import io.github.aman0007.noctule.core.session.ChallengeSenderConfig
import io.github.aman0007.noctule.core.session.ChallengeSenderSession
import io.github.aman0007.noctule.core.session.FailureReason
import io.github.aman0007.noctule.core.session.GateSession
import io.github.aman0007.noctule.core.session.ResponderConfig
import io.github.aman0007.noctule.core.session.ResponderEvent
import io.github.aman0007.noctule.core.session.ResponderSession
import io.github.aman0007.noctule.core.session.RollCallEvent
import io.github.aman0007.noctule.core.session.SenderSession
import io.github.aman0007.noctule.core.session.SessionState
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.TokenBody
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What two or more phones can do with signed tickets. */
enum class Game(
    val title: String,
    /** Who holds the ticket, and what happens on that phone. */
    val holder: String,
    val holderLine: String,
    /** Who checks it, and what happens there. */
    val checker: String,
    val checkerLine: String,
) {
    TICKET(
        "Ticket", "Visitor", "Eep sends your signed ticket to the gate.",
        "Gate", "Checks each ticket and lets it in once.",
    ),
    CROWD(
        "Crowd", "Visitor", "Eep keeps quiet until the gate calls your number.",
        "Gate", "Asks who is waiting and calls the phones one by one.",
    ),
    ROLL_CALL(
        "Roll call", "Student", "Eep keeps quiet until the teacher calls your number.",
        "Teacher", "Calls every number and lists who is here.",
    ),
    LIVE_CHECK(
        "Live check", "Visitor", "Eep answers the gate's question. A recording could not.",
        "Gate", "Asks a new question each time, so recordings do not work.",
    ),
    ROOM(
        "Room signal", "Room", "Eep tells every phone nearby which room this is.",
        "Phone", "Hears which room it is in, and stays silent.",
    ),
}

enum class Mark { CALLING, SILENT, HERE, USED, REFUSED, MISSING }

data class Show(
    val on: Boolean = false,
    val title: String = "",
    val line: String = "",
    val mood: Mood = Mood.CALM,
    /** Ticket numbers with what became of them. */
    val marks: Map<Long, Mark> = emptyMap(),
    /** Why the microphone is away, for example during a phone call. */
    val paused: String? = null,
)

/** Tickets, crowds and roll calls, straight on the SDK's sessions. Use from the main thread. */
class Booth(private val radio: Radio, private val stage: Stage) {
    var show by mutableStateOf(Show())
        private set

    private val issuer = IssuerKey(DOMAIN, DEMO_SECRET, validFrom = 0, validUntil = Long.MAX_VALUE)
    private val keys = IssuerKeyRing(listOf(issuer))
    private var again: (() -> Unit)? = null

    /**
     * @param number the ticket or room number, or how many to call in a roll call. A checker that needs
     *   none ignores it.
     */
    fun start(game: Game, checking: Boolean, number: Long) = play(game, checking, number, InMemoryReplayStore(), emptyMap())

    /** Used tickets and the list survive a [pause], but not a new [start]. */
    private fun play(game: Game, checking: Boolean, number: Long, used: InMemoryReplayStore, marks: Map<Long, Mark>) {
        again = { play(game, checking, number, used, show.marks) }
        stage.start {
            show = Show(on = true, title = game.title, marks = marks)
            try {
                coroutineScope {
                    val watch = launch { radio.interruption.collect { show = show.copy(paused = it?.advice) } }
                    if (checking) check(game, number, used) else hold(game, number)
                    watch.cancel()
                }
            } finally {
                show = show.copy(on = false, paused = null)
            }
        }
    }

    fun stop() {
        again = null
        stage.start(needsSound = false) { show = Show() }
    }

    /** Lets go of the microphone. Returns true if there is something to [resume]. */
    fun pause(): Boolean {
        if (!show.on) return false
        stage.start(needsSound = false) {}
        return true
    }

    fun resume() {
        again?.invoke()
    }

    // The phone with the ticket

    private suspend fun hold(game: Game, number: Long) {
        val purpose = if (game == Game.ROOM) TokenPurpose.BROADCAST else TokenPurpose.TICKET
        issuer.derive(purpose, number).use { key ->
            val signer = TokenSigner(key)
            when (game) {
                Game.TICKET -> finish(present(signer, AckMode.AcousticOffline()))
                Game.CROWD, Game.ROLL_CALL -> waitForCall(signer, number)
                Game.LIVE_CHECK -> answerQuestion(signer)
                Game.ROOM -> while (true) {
                    val result = present(signer, AckMode.None)
                    if (result is SessionState.Failed && result.reason != FailureReason.ChannelBusy) return finish(result)
                    say("This is room $number", "Phones that listen can hear it. Eep says it again every few seconds.", Mood.CALM)
                    delay(ROOM_GAP)
                }
            }
        }
    }

    private suspend fun present(signer: TokenSigner, ackMode: AckMode): SessionState = coroutineScope {
        val sender = SenderSession(
            radio.modem, radio.port, radio.newSensor(), signer, clock = radio.clock, dispatcher = radio.dispatcher,
        )
        val watch = launch { sender.state.collect(::follow) }
        sender.send(signer.newToken(), ackMode).also { watch.cancel() }
    }

    private suspend fun waitForCall(signer: TokenSigner, number: Long) = coroutineScope {
        val session = CallSession(radio.modem, radio.port, signer, clock = radio.clock, dispatcher = radio.dispatcher)
        val states = Channel<SessionState>(Channel.UNLIMITED)
        val watch = launch {
            for (state in states) {
                if (state is SessionState.Sensing) say("Your number is $number", "Waiting to be called. Keep the app open.", Mood.LISTEN)
                else follow(state)
            }
        }
        val result = session.answer(DOMAIN, number, CALL_WAIT, onState = { states.trySend(it) }, newToken = signer::newToken)
        watch.cancel()
        finish(result)
    }

    private suspend fun answerQuestion(signer: TokenSigner) {
        say("Listening for the question", "Hold the phone near the gate.", Mood.LISTEN)
        val session = ChallengeSenderSession(
            radio.modem, radio.port, radio.newSensor(), signer, signer,
            ChallengeSenderConfig(DOMAIN, challengeTimeout = CALL_WAIT), radio.clock, dispatcher = radio.dispatcher,
        )
        when (val outcome = session.respond()) {
            is ChallengeOutcome.Verified -> finish(SessionState.Verified)
            is ChallengeOutcome.Failed -> finish(SessionState.Failed(outcome.reason.asFailure()))
        }
    }

    private fun ChallengeFailureReason.asFailure(): FailureReason = when (this) {
        ChallengeFailureReason.ChallengeTimeout -> FailureReason.AckTimeout(0)
        ChallengeFailureReason.ChannelBusy -> FailureReason.ChannelBusy
        is ChallengeFailureReason.AckTimeout -> FailureReason.AckTimeout(attempts)
        is ChallengeFailureReason.Rejected -> FailureReason.Rejected(status)
        is ChallengeFailureReason.AudioUnavailable -> FailureReason.AudioUnavailable(cause)
        is ChallengeFailureReason.ModemError -> FailureReason.ModemError(cause)
    }

    private fun follow(state: SessionState) {
        when (state) {
            is SessionState.Sensing -> say("Wait for it", "Eep waits for a quiet moment.", Mood.LISTEN)
            is SessionState.Transmitting -> say("Eeeep!", tries(state.attempt) ?: "The ticket is in the air.", Mood.SHOUT)
            is SessionState.AwaitingAck -> say("Any answer?", tries(state.attempt) ?: "Listening for the decision.", Mood.LISTEN)
            else -> Unit
        }
    }

    private fun tries(attempt: Int) = if (attempt > 1) "Trying again ($attempt)." else null

    private fun finish(result: SessionState) {
        when (result) {
            SessionState.Verified -> say("You're in!", "The answer was signed, so it is real.", Mood.HAPPY)
            is SessionState.Failed -> when (val reason = result.reason) {
                is FailureReason.Rejected -> when (reason.status) {
                    AckStatus.ALREADY_REDEEMED -> say("Already used", "This ticket was let in before.", Mood.SAD)
                    AckStatus.EXPIRED -> say("Too old", "Check that both phones show the right time.", Mood.SAD)
                    else -> say("Not allowed", "The ticket was refused.", Mood.SAD)
                }
                is FailureReason.AckTimeout ->
                    if (reason.attempts == 0) say("Nobody called", "Check that the other phone is running the same game.", Mood.SAD)
                    else say("No answer", "Move closer to the other phone and try again.", Mood.SAD)
                FailureReason.ChannelBusy -> say("Too loud", "Other phones or sounds are in the way. Try again.", Mood.SAD)
                is FailureReason.AudioUnavailable -> throw reason.cause
                is FailureReason.ModemError -> throw reason.cause
            }
            else -> Unit
        }
    }

    // The phone that checks

    private suspend fun check(game: Game, count: Long, used: InMemoryReplayStore) {
        val purpose = if (game == Game.ROOM) TokenPurpose.BROADCAST else TokenPurpose.TICKET
        // A pass is good for every lesson, while a ticket lets one person in once.
        val policy = if (game == Game.ROLL_CALL || game == Game.ROOM) RedemptionPolicy.MultiUse else RedemptionPolicy.SingleUse
        TokenVerifier(keys, used, purpose, VerifierConfig(redemptionPolicy = policy)).use { verifier ->
            when (game) {
                Game.TICKET -> receive(verifier, acknowledge = true)
                Game.ROOM -> receive(verifier, acknowledge = false)
                Game.CROWD -> {
                    say("Who is waiting?", "Phones answer when they are called.", Mood.SHOUT)
                    radio.resuming(gate(verifier).admit()).collect(::note)
                }
                Game.ROLL_CALL -> callRoll(verifier, count)
                Game.LIVE_CHECK -> askQuestions(verifier)
            }
        }
    }

    private suspend fun receive(verifier: TokenVerifier, acknowledge: Boolean) {
        if (acknowledge) say("Tickets, please", "Hold the other phone close.", Mood.LISTEN)
        else say("Which room is this?", "Eeko listens for the room's signal.", Mood.LISTEN)
        val session = ResponderSession(
            radio.modem, radio.port, verifier, ResponderConfig(DOMAIN, acknowledge),
            clock = radio.clock, dispatcher = radio.dispatcher,
        )
        radio.resuming(session.listen()).collect { event ->
            if (acknowledge) note(event)
            else if (event is ResponderEvent.Accepted) say("You're in room ${numberOf(event.token)}", "The signal is signed.", Mood.HAPPY)
        }
    }

    private fun gate(verifier: TokenVerifier) = GateSession(
        radio.modem, radio.port, radio.newSensor(), verifier, ResponderConfig(DOMAIN),
        clock = radio.clock, dispatcher = radio.dispatcher,
    )

    private suspend fun callRoll(verifier: TokenVerifier, count: Long) {
        // After a break, only those who have not answered yet.
        val waiting = (1..count).filter { show.marks[it] != Mark.HERE }
        gate(verifier).rollCall(waiting).collect { event ->
            val id = event.subjectId
            when (event) {
                is RollCallEvent.Calling -> {
                    // Whoever was called before and is not here by now did not answer this round.
                    show = show.copy(marks = show.marks.mapValues { (_, mark) -> if (mark == Mark.CALLING) Mark.SILENT else mark })
                    mark(id, Mark.CALLING)
                    say("Number $id?", if (event.round == 1) "Calling everyone once." else "Round ${event.round}: calling those who did not answer.", Mood.SHOUT)
                }
                is RollCallEvent.Answered -> mark(id, markOf(event.status))
                is RollCallEvent.Missing -> mark(id, Mark.MISSING)
            }
        }
        val here = show.marks.values.count { it == Mark.HERE }
        say("$here of $count here", "The others did not answer in any round.".takeIf { here < count } ?: "Everyone answered.", Mood.HAPPY)
    }

    private suspend fun askQuestions(verifier: TokenVerifier) = coroutineScope {
        say("A new question", "Only a live phone can answer it.", Mood.SHOUT)
        val session = ChallengeResponderSession(
            radio.modem, radio.port, radio.newSensor(), verifier, ChallengeResponderConfig(DOMAIN),
            radio.clock, dispatcher = radio.dispatcher,
        )
        val questions = Channel<Unit>(Channel.CONFLATED)
        val answered = Channel<Unit>(Channel.CONFLATED)
        launch {
            while (true) {
                questions.send(Unit)
                // Ask again soon after an answer, or when nobody has answered for a while.
                withTimeoutOrNull(QUESTION_GAP) { answered.receive() }
                delay(QUESTION_PAUSE)
            }
        }
        radio.resuming(session.listen(questions.receiveAsFlow())).collect { event ->
            when (event) {
                is ChallengeEvent.Accepted -> note(event.token, AckStatus.VERIFIED)
                is ChallengeEvent.Rejected -> note(event.token, event.status)
                is ChallengeEvent.Issued -> say("A new question", "Only a live phone can answer it.", Mood.LISTEN)
                else -> return@collect
            }
            if (event !is ChallengeEvent.Issued) answered.trySend(Unit)
        }
    }

    private fun note(event: ResponderEvent) {
        when (event) {
            is ResponderEvent.Accepted -> note(event.token, AckStatus.VERIFIED)
            is ResponderEvent.Rejected -> note(event.token, event.status)
            else -> Unit
        }
    }

    private fun note(token: Frame, status: AckStatus) {
        val id = numberOf(token)
        val mark = markOf(status)
        // Someone who is in stays on the list, even if a copy of the ticket turns up later.
        if (show.marks[id] != Mark.HERE) mark(id, mark)
        when (mark) {
            Mark.HERE -> say("Number $id is in", "The ticket is real.", Mood.HAPPY)
            Mark.USED -> say("Number $id again?", "This ticket was already used.", Mood.SAD)
            else -> say("Not number $id", "The ticket is too old, or was refused.", Mood.SAD)
        }
    }

    private fun mark(id: Long, mark: Mark) {
        show = show.copy(marks = show.marks + (id to mark))
    }

    private fun markOf(status: AckStatus) = when (status) {
        AckStatus.VERIFIED -> Mark.HERE
        AckStatus.ALREADY_REDEEMED -> Mark.USED
        else -> Mark.REFUSED
    }

    private fun say(title: String, line: String, mood: Mood) {
        show = show.copy(title = title, line = line, mood = mood)
    }

    private fun numberOf(token: Frame) = TokenBody.parse(token).subjectId

    companion object {
        const val MAX_NUMBER = 999L

        /** A roll call takes a few seconds for each number. */
        const val MAX_ROLL = 60L

        // The same as in Noctule Demo, so that the two apps understand each other's tickets.
        private const val DOMAIN = 0x1234

        /** For playing only. In a real app, only the checker and the server may have this key. */
        private val DEMO_SECRET = ByteArray(32) { (it + 1).toByte() }
        private val CALL_WAIT = 5.minutes
        private val ROOM_GAP = 4.seconds
        private val QUESTION_GAP = 10.seconds
        private val QUESTION_PAUSE = 2.seconds
    }
}
