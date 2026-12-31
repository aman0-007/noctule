package io.github.aman0007.noctule.android.screen

import androidx.annotation.ColorRes
import androidx.annotation.StringRes
import io.github.aman0007.noctule.android.NoctuleClient
import io.github.aman0007.noctule.android.R
import io.github.aman0007.noctule.audio.AudioProblem
import io.github.aman0007.noctule.audio.audioProblem
import io.github.aman0007.noctule.auth.RedemptionPolicy
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.session.DropReason
import io.github.aman0007.noctule.core.session.FailureReason
import io.github.aman0007.noctule.core.session.ResponderEvent
import io.github.aman0007.noctule.core.session.RollCallEvent
import io.github.aman0007.noctule.core.session.SessionState
import io.github.aman0007.noctule.core.wire.AckStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** A text of the app's language. */
internal data class Words(@param:StringRes val id: Int, val args: List<Any> = emptyList())

private fun words(@StringRes id: Int, vararg args: Any) = Words(id, args.toList())

/** What this phone does. [CALLING] is a talk, with speaking and hearing in turns. */
internal enum class Scene { SPEAKING, HEARING, CALLING, YES, NO, PAUSED }

internal enum class ScreenButton(@param:StringRes val label: Int) {
    DONE(R.string.noctule_button_done),
    TRY_AGAIN(R.string.noctule_button_try_again),
    ALLOW(R.string.noctule_button_allow),
    CALL_AGAIN(R.string.noctule_button_call_again),
}

internal enum class Presence(@param:StringRes val label: Int?, @param:ColorRes val color: Int) {
    WAITING(null, R.color.noctule_text_soft),
    CALLING(R.string.noctule_person_calling, R.color.noctule_accent),
    PRESENT(R.string.noctule_person_present, R.color.noctule_yes),
    MISSING(R.string.noctule_person_missing, R.color.noctule_no),
    CLOCK_WRONG(R.string.noctule_person_clock, R.color.noctule_no),
}

internal data class ScreenState(
    val scene: Scene,
    val title: Words,
    val message: Words? = null,
    /** What is going on. Not shown together with [buttons]. */
    val status: Words? = null,
    val buttons: List<ScreenButton> = emptyList(),
    val people: Map<Long, Presence> = emptyMap(),
)

/** Decides what the screen shows. Knows nothing about views, and is used on one thread. */
internal class ScreenFlow(
    private val client: NoctuleClient,
    private val screen: NoctuleScreen,
    private val profile: ModemProfile,
) {
    private val presses = Channel<ScreenButton>(Channel.CONFLATED)
    private val people = (screen as? NoctuleScreen.TakeAttendance)?.people.orEmpty()
        .mapValuesTo(LinkedHashMap()) { Presence.WAITING }
    private var called: Long? = null
    private val letIn = LinkedHashSet<Long>()
    private var askedForMicrophone = false
    private var outcome: ScreenResult = ScreenResult.Closed

    private val states = MutableStateFlow(
        when (screen) {
            is NoctuleScreen.ShowTicket -> sendingTicket()
            is NoctuleScreen.ShowPresence -> waitingForCall()
            is NoctuleScreen.CheckTickets -> readyForTickets()
            is NoctuleScreen.TakeAttendance -> attendance()
        },
    )
    val state: StateFlow<ScreenState> = states.asStateFlow()

    /** Right at any time, because the user can leave whenever they want. */
    val result: ScreenResult
        get() = when (screen) {
            is NoctuleScreen.ShowTicket, is NoctuleScreen.ShowPresence -> outcome
            is NoctuleScreen.CheckTickets -> ScreenResult.Checked(letIn.toList())
            is NoctuleScreen.TakeAttendance ->
                ScreenResult.Checked(people.filterValues { it == Presence.PRESENT }.keys.toList())
        }

    fun press(button: ScreenButton) {
        presses.trySend(button)
    }

    /**
     * Returns when the screen should close. May be cancelled and run again, for example while the user looks at
     * another app.
     *
     * @param askForMicrophone suspends until the user has answered. Gets true if they pressed the button for it, and
     *   may then open the settings if Android does not ask any more.
     */
    suspend fun run(askForMicrophone: suspend (pressed: Boolean) -> Unit) {
        if (outcome == ScreenResult.Verified) return
        do {
            waitUntilReady(askForMicrophone)
            val over = try {
                when (screen) {
                    is NoctuleScreen.ShowTicket -> showTicket(screen)
                    is NoctuleScreen.ShowPresence -> showPresence(screen)
                    is NoctuleScreen.CheckTickets -> checkTickets(screen)
                    is NoctuleScreen.TakeAttendance -> takeAttendance(screen)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showFailure(e)
            }
        } while (!over)
    }

    private suspend fun waitUntilReady(askForMicrophone: suspend (pressed: Boolean) -> Unit) {
        while (true) {
            val problem = client.preflight() ?: return
            states.value = problem.toState()
            when {
                problem == AudioProblem.MicrophonePermissionMissing -> {
                    if (askedForMicrophone) press()
                    askForMicrophone(askedForMicrophone)
                    askedForMicrophone = true
                }
                // Goes on by itself when they are unplugged.
                problem is AudioProblem.AudioRouteBlocked -> delay(500.milliseconds)
                else -> press()
            }
        }
    }

    // Visitor

    private suspend fun showTicket(screen: NoctuleScreen.ShowTicket): Boolean {
        states.value = sendingTicket()
        val answer = client.sendToken(screen.key, profile) { step ->
            when (step) {
                is SessionState.Transmitting -> states.value =
                    sendingTicket(if (step.attempt > 1) R.string.noctule_ticket_repeating else R.string.noctule_ticket_sending)
                is SessionState.AwaitingAck -> states.value =
                    sendingTicket(R.string.noctule_ticket_listening, Scene.HEARING)
                else -> Unit
            }
        }
        return showAnswer(answer, R.string.noctule_ticket_accepted, R.string.noctule_ticket_accepted_message)
    }

    private suspend fun showPresence(screen: NoctuleScreen.ShowPresence): Boolean {
        states.value = waitingForCall()
        val answer = client.waitForCall(screen.key, waitFor = 10.minutes, profile = profile) { step ->
            states.value = when (step) {
                is SessionState.Transmitting -> waitingForCall(R.string.noctule_presence_answering, Scene.SPEAKING)
                is SessionState.AwaitingAck -> waitingForCall(R.string.noctule_presence_answering)
                else -> waitingForCall()
            }
        }
        // The next round of the call may still come.
        if (answer is SessionState.Failed && answer.reason.isSilence) return false
        return showAnswer(answer, R.string.noctule_presence_accepted, R.string.noctule_presence_accepted_message)
    }

    private suspend fun showAnswer(answer: SessionState.Terminal, title: Int, message: Int): Boolean {
        val reason = (answer as? SessionState.Failed)?.reason
        if (reason == null) {
            outcome = ScreenResult.Verified
            states.value = ScreenState(Scene.YES, words(title), words(message), buttons = listOf(ScreenButton.DONE))
            withTimeoutOrNull(SHOW_SUCCESS) { press() }
            return true
        }
        if (reason is FailureReason.Rejected) outcome = ScreenResult.Refused(reason.status)
        reason.audioError?.let { return showFailure(it) }
        states.value = reason.toState()
        return press() == ScreenButton.DONE
    }

    private fun sendingTicket(status: Int = R.string.noctule_ticket_sending, scene: Scene = Scene.SPEAKING) =
        ScreenState(scene, words(R.string.noctule_ticket_title), words(R.string.noctule_ticket_message), words(status))

    private fun waitingForCall(status: Int = R.string.noctule_presence_waiting, scene: Scene = Scene.HEARING) =
        ScreenState(
            scene, words(R.string.noctule_presence_title), words(R.string.noctule_presence_message), words(status),
        )

    private fun FailureReason.toState(): ScreenState {
        val isTicket = screen is NoctuleScreen.ShowTicket
        fun no(title: Int, message: Int, button: ScreenButton) =
            ScreenState(Scene.NO, words(title), words(message), buttons = listOf(button))
        return when ((this as? FailureReason.Rejected)?.status) {
            null -> no(R.string.noctule_no_answer, R.string.noctule_no_answer_message, ScreenButton.TRY_AGAIN)
            AckStatus.ALREADY_REDEEMED ->
                if (isTicket) no(R.string.noctule_ticket_used, R.string.noctule_ticket_used_message, ScreenButton.DONE)
                else no(R.string.noctule_presence_used, R.string.noctule_presence_used_message, ScreenButton.DONE)
            AckStatus.EXPIRED ->
                no(R.string.noctule_clock_wrong, R.string.noctule_clock_wrong_message, ScreenButton.TRY_AGAIN)
            else -> no(R.string.noctule_refused, R.string.noctule_refused_message, ScreenButton.DONE)
        }
    }

    // Staff

    private suspend fun checkTickets(screen: NoctuleScreen.CheckTickets): Boolean {
        val tickets = client.listen(
            screen.keys, screen.domainId, policy = screen.policy, profiles = profile.withSlower,
        ).filterNot { it is ResponderEvent.DuplicateSuppressed || it is ResponderEvent.AckFailed }
        merge(tickets, client.listeningInterruption).collectLatest { event ->
            val decision = when (event) {
                is ResponderEvent.Accepted -> {
                    letIn += event.subjectId
                    decision(R.string.noctule_check_accepted, nameOf(event.subjectId), Scene.YES)
                }
                is ResponderEvent.Rejected -> event.toState()
                is ResponderEvent.Dropped -> event.reason.toState()
                is AudioProblem -> {
                    states.value = event.toState().copy(buttons = emptyList()) // Goes on by itself.
                    return@collectLatest
                }
                else -> null
            }
            if (decision != null) {
                states.value = decision
                delay(SHOW_DECISION)
            }
            states.value = readyForTickets()
        }
        return true
    }

    private fun readyForTickets() = ScreenState(
        Scene.HEARING, words(R.string.noctule_check_title), words(R.string.noctule_check_message), letInCount(),
    )

    private fun letInCount() = words(R.string.noctule_check_count, letIn.size)

    private fun decision(title: Int, message: Words, scene: Scene = Scene.NO) =
        ScreenState(scene, words(title), message, letInCount())

    private fun ResponderEvent.Rejected.toState(): ScreenState = when (status) {
        AckStatus.ALREADY_REDEEMED -> decision(R.string.noctule_check_used, nameOf(subjectId))
        AckStatus.EXPIRED -> decision(R.string.noctule_check_clock, words(R.string.noctule_check_clock_message))
        else -> decision(R.string.noctule_check_denied, nameOf(subjectId))
    }

    private fun DropReason.toState(): ScreenState? = when (this) {
        DropReason.OTHER_DOMAIN ->
            decision(R.string.noctule_check_other_event, words(R.string.noctule_check_try_again_message))
        DropReason.UNAUTHENTIC ->
            decision(R.string.noctule_check_invalid, words(R.string.noctule_check_try_again_message))
        DropReason.CORRUPT, DropReason.UNSUPPORTED -> null // Half-heard. The phone repeats it.
    }

    private suspend fun takeAttendance(screen: NoctuleScreen.TakeAttendance): Boolean {
        while (true) {
            val uncalled = people.filterValues { it == Presence.WAITING || it == Presence.CALLING }.keys
            if (uncalled.isNotEmpty()) call(screen, uncalled)
            states.value = attendance()
            if (press() == ScreenButton.DONE) return true
            people.replaceAll { _, presence -> if (presence == Presence.PRESENT) presence else Presence.WAITING }
        }
    }

    private suspend fun call(screen: NoctuleScreen.TakeAttendance, subjectIds: Set<Long>) {
        // Someone who was marked present but did not hear so may answer again.
        client.rollCall(
            screen.keys, screen.domainId, subjectIds, policy = RedemptionPolicy.MultiUse, profile = profile,
        ).collect { event ->
            people.replaceAll { _, presence -> if (presence == Presence.CALLING) Presence.WAITING else presence }
            people[event.subjectId] = when (event) {
                is RollCallEvent.Calling -> Presence.CALLING
                is RollCallEvent.Missing -> Presence.MISSING
                is RollCallEvent.Answered -> when (event.status) {
                    AckStatus.VERIFIED -> Presence.PRESENT
                    AckStatus.EXPIRED -> Presence.CLOCK_WRONG
                    else -> Presence.MISSING
                }
            }
            called = event.subjectId
            states.value = attendance()
        }
    }

    private fun attendance(): ScreenState {
        val present = people.count { it.value == Presence.PRESENT }
        val count = words(R.string.noctule_attendance_count, present, people.size)
        val isRunning = people.any { it.value == Presence.WAITING || it.value == Presence.CALLING }
        val state = when {
            isRunning -> ScreenState(
                Scene.CALLING,
                called?.let { words(R.string.noctule_attendance_calling, nameOf(it)) }
                    ?: words(R.string.noctule_attendance_title),
                words(R.string.noctule_attendance_message), count,
            )
            present == people.size -> ScreenState(
                Scene.YES, words(R.string.noctule_attendance_everyone), count, buttons = listOf(ScreenButton.DONE),
            )
            else -> ScreenState(
                Scene.YES, words(R.string.noctule_attendance_finished), count,
                buttons = listOf(ScreenButton.DONE, ScreenButton.CALL_AGAIN),
            )
        }
        return state.copy(people = people.toMap())
    }

    private fun nameOf(subjectId: Long): Words {
        val names = when (screen) {
            is NoctuleScreen.CheckTickets -> screen.people
            is NoctuleScreen.TakeAttendance -> screen.people
            else -> emptyMap()
        }
        return screenName(names, subjectId)
    }

    // Everyone

    private suspend fun showFailure(cause: Throwable): Boolean {
        val problem = cause.audioProblem
        states.update { shown ->
            (problem?.toState() ?: blocked(R.string.noctule_failed_title, R.string.noctule_failed_message))
                .copy(people = shown.people)
        }
        // The next look at the phone finds these too, and knows when they are over.
        val isFound = problem is AudioProblem.AudioRouteBlocked || problem == AudioProblem.MicrophonePermissionMissing
        if (!isFound) press()
        return false
    }

    private fun AudioProblem.toState(): ScreenState = when (this) {
        AudioProblem.MicrophonePermissionMissing ->
            blocked(R.string.noctule_microphone_title, R.string.noctule_microphone_message, ScreenButton.ALLOW)
        is AudioProblem.AudioRouteBlocked ->
            blocked(R.string.noctule_headphones_title, R.string.noctule_headphones_message, button = null)
        AudioProblem.SpeakerMuted -> blocked(R.string.noctule_volume_title, R.string.noctule_volume_message)
        AudioProblem.AudioFocusDenied, AudioProblem.AudioFocusLost, AudioProblem.PlaybackStopped,
        is AudioProblem.MicrophoneUnavailable, is AudioProblem.SpeakerUnavailable,
        -> blocked(R.string.noctule_busy_title, R.string.noctule_busy_message)
    }

    private fun blocked(title: Int, message: Int, button: ScreenButton? = ScreenButton.TRY_AGAIN) =
        ScreenState(Scene.PAUSED, words(title), words(message), buttons = listOfNotNull(button))

    /** Waits for the next press. Earlier ones were for something else. */
    private suspend fun press(): ScreenButton {
        presses.tryReceive()
        return presses.receive()
    }

    private val FailureReason.isSilence get() = this is FailureReason.AckTimeout || this == FailureReason.ChannelBusy

    private val FailureReason.audioError: Throwable?
        get() = (this as? FailureReason.AudioUnavailable)?.cause ?: (this as? FailureReason.ModemError)?.cause

    private companion object {
        val SHOW_SUCCESS = 3.seconds
        val SHOW_DECISION = 2.5.seconds
    }
}

/** The name on the list, or the number for people without one. */
internal fun screenName(names: Map<Long, String>, subjectId: Long): Words =
    names[subjectId]?.takeIf { it.isNotBlank() }?.let { words(R.string.noctule_name, it) }
        ?: words(R.string.noctule_number, subjectId.toString())
