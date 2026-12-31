package io.github.aman0007.noctule.android.screen

import io.github.aman0007.noctule.android.NoctuleClient
import io.github.aman0007.noctule.android.R
import io.github.aman0007.noctule.audio.AudioDiagnostics
import io.github.aman0007.noctule.audio.AudioProblem
import io.github.aman0007.noctule.audio.AudioProblemException
import io.github.aman0007.noctule.audio.OutputDeviceType
import io.github.aman0007.noctule.auth.InMemoryReplayStore
import io.github.aman0007.noctule.auth.IssuerKey
import io.github.aman0007.noctule.auth.IssuerKeyRing
import io.github.aman0007.noctule.auth.TokenPurpose
import io.github.aman0007.noctule.core.fakes.FakeAir
import io.github.aman0007.noctule.core.fakes.FakeModem
import io.github.aman0007.noctule.core.fakes.FakePort
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.wire.AckStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScreenFlowTest {
    private val issuer = IssuerKey(7, ByteArray(32) { it.toByte() }, 0, Long.MAX_VALUE)
    private val otherEvent = IssuerKey(8, ByteArray(32) { it.toByte() }, 0, Long.MAX_VALUE)
    private val stranger = IssuerKey(7, ByteArray(32) { 9 }, 0, Long.MAX_VALUE)
    private val keys = IssuerKeyRing(listOf(issuer))

    private fun ticket(subjectId: Long, from: IssuerKey = issuer) =
        NoctuleScreen.ShowTicket(from.derive(TokenPurpose.TICKET, subjectId))

    private fun presence(subjectId: Long) = NoctuleScreen.ShowPresence(issuer.derive(TokenPurpose.TICKET, subjectId))

    /** One phone with the screen open. */
    private class Phone(private val test: TestScope, air: FakeAir, screen: NoctuleScreen) {
        val port: FakePort = air.port()
        var problem: AudioProblem? = null
        val questions = mutableListOf<Boolean>()
        val seen = mutableListOf<Int>()
        val scenes = mutableListOf<Scene>()
        private val dispatcher = StandardTestDispatcher(test.testScheduler)
        private val client = NoctuleClient(
            FakeModem(), port, InMemoryReplayStore(), MutableStateFlow(AudioDiagnostics()), MutableStateFlow(null),
            emptyFlow(), { problem }, { air.sensor() }, {}, air.clock, dispatcher,
        )
        val flow = ScreenFlow(client, screen, ModemProfile.DEFAULT)
        val state get() = flow.state.value
        val title get() = state.title.id
        private val watching = test.launch {
            flow.state.collect {
                seen += it.title.id
                if (scenes.lastOrNull() != it.scene) scenes += it.scene
            }
        }
        var running: Job = open()

        fun open(): Job = test.launch { flow.run { questions += it } }.also { running = it }

        fun press(button: ScreenButton) = flow.press(button)

        fun close() {
            running.cancel()
            watching.cancel()
        }
    }

    /** Phones that hear each other. */
    private class Room(private val test: TestScope) {
        private val air = FakeAir(test.testScheduler)
        private val phones = mutableListOf<Phone>()

        fun open(screen: NoctuleScreen) = Phone(test, air, screen).also { phones += it }

        fun pass(milliseconds: Long) = test.advanceTimeBy(milliseconds)

        fun closeAll() {
            phones.forEach { it.close() }
            pass(1_000)
            phones.forEach { assertEquals(0, it.port.openMics, "the microphone was left on") }
        }
    }

    private fun test(block: suspend Room.() -> Unit) = runTest {
        Room(this).run {
            block()
            closeAll()
        }
    }

    @Test
    fun `a visitor gets in and the screen closes by itself`() = test {
        val visitor = open(ticket(42))
        val gate = open(NoctuleScreen.CheckTickets(keys, 7, people = mapOf(42L to "Asha")))
        pass(100)
        assertEquals(R.string.noctule_ticket_title, visitor.title)
        assertEquals(R.string.noctule_check_title, gate.title)
        assertEquals(ScreenResult.Closed, visitor.flow.result)

        pass(15_000)
        assertEquals(R.string.noctule_ticket_accepted, visitor.title)
        assertEquals(Scene.YES, visitor.state.scene)
        assertEquals(ScreenResult.Verified, visitor.flow.result)
        assertTrue(visitor.running.isCompleted)

        assertEquals(listOf(Scene.SPEAKING, Scene.HEARING, Scene.YES), visitor.scenes)
        assertEquals(listOf(Scene.HEARING, Scene.YES, Scene.HEARING), gate.scenes)

        assertTrue(R.string.noctule_check_accepted in gate.seen)
        assertEquals(R.string.noctule_check_title, gate.title, "ready for the next one")
        assertEquals(listOf<Any>(1), gate.state.status?.args)
        assertEquals(ScreenResult.Checked(listOf(42)), gate.flow.result)

        // Opened once more, for example after a look at another app.
        val plays = visitor.port.volumes.size
        visitor.open()
        pass(5_000)
        assertTrue(visitor.running.isCompleted)
        assertEquals(plays, visitor.port.volumes.size, "the ticket was sent again")
    }

    @Test
    fun `used, foreign and forged tickets are refused`() = test {
        val gate = open(NoctuleScreen.CheckTickets(keys, 7))
        // Each visitor leaves before the next one comes.
        fun visit(screen: NoctuleScreen) = open(screen).also {
            pass(30_000)
            it.close()
        }
        visit(ticket(1))
        val again = visit(ticket(1))
        assertEquals(R.string.noctule_ticket_used, again.title)
        assertEquals(ScreenResult.Refused(AckStatus.ALREADY_REDEEMED), again.flow.result)
        assertTrue(R.string.noctule_check_used in gate.seen)

        val foreign = visit(ticket(2, otherEvent))
        assertEquals(R.string.noctule_no_answer, foreign.title)
        assertEquals(ScreenResult.Closed, foreign.flow.result)
        assertTrue(R.string.noctule_check_other_event in gate.seen)

        visit(ticket(3, stranger))
        assertTrue(R.string.noctule_check_invalid in gate.seen)
        assertEquals(ScreenResult.Checked(listOf(1)), gate.flow.result)
    }

    @Test
    fun `without a gate the visitor can try again`() = test {
        val visitor = open(ticket(1))
        pass(40_000)
        assertEquals(R.string.noctule_no_answer, visitor.title)
        assertEquals(listOf(ScreenButton.TRY_AGAIN), visitor.state.buttons)
        visitor.press(ScreenButton.TRY_AGAIN)
        pass(1_000)
        assertEquals(R.string.noctule_ticket_title, visitor.title)
    }

    @Test
    fun `attendance marks who is there and can call the missing again`() = test {
        val teacher = open(NoctuleScreen.TakeAttendance(keys, 7, mapOf(1L to "Asha", 2L to "", 3L to "Chen")))
        val first = open(presence(1))
        val second = open(presence(2))
        pass(60_000)
        assertEquals(R.string.noctule_attendance_finished, teacher.title)
        assertEquals(listOf(Presence.PRESENT, Presence.PRESENT, Presence.MISSING), teacher.state.people.values.toList())
        assertEquals(listOf<Any>(2, 3), teacher.state.message?.args)
        assertEquals(ScreenResult.Checked(listOf(1, 2)), teacher.flow.result)
        for (student in listOf(first, second)) {
            assertEquals(ScreenResult.Verified, student.flow.result)
            assertEquals(R.string.noctule_presence_accepted, student.title)
            assertEquals(listOf(Scene.HEARING, Scene.SPEAKING, Scene.HEARING, Scene.YES), student.scenes)
        }

        val late = open(presence(3))
        teacher.press(ScreenButton.CALL_AGAIN)
        pass(20_000)
        assertEquals(R.string.noctule_attendance_everyone, teacher.title)
        assertEquals(ScreenResult.Verified, late.flow.result)
        teacher.press(ScreenButton.DONE)
        pass(100)
        assertTrue(teacher.running.isCompleted)
    }

    @Test
    fun `attendance goes on where it stopped`() = test {
        val teacher = open(NoctuleScreen.TakeAttendance(keys, 7, mapOf(1L to "Asha", 2L to "Ben")))
        open(presence(1))
        open(presence(2))
        while (teacher.state.people.values.none { it == Presence.PRESENT }) pass(100)
        teacher.running.cancel()
        pass(1_000)
        assertEquals(0, teacher.port.openMics)
        teacher.open()
        pass(20_000)
        assertEquals(R.string.noctule_attendance_everyone, teacher.title)
        assertEquals(ScreenResult.Checked(listOf(1, 2)), teacher.flow.result)
    }

    @Test
    fun `a student keeps waiting for as long as it takes`() = test {
        val student = open(presence(1))
        pass(45 * 60_000L)
        assertEquals(R.string.noctule_presence_title, student.title)
        assertEquals(1, student.port.openMics)
        assertFalse(student.running.isCompleted)
    }

    @Test
    fun `the microphone is asked for once, and then only when pressed`() = test {
        val phone = open(presence(1))
        phone.problem = AudioProblem.MicrophonePermissionMissing
        pass(5_000)
        assertEquals(listOf(false), phone.questions)
        assertEquals(R.string.noctule_microphone_title, phone.title)
        assertEquals(listOf(ScreenButton.ALLOW), phone.state.buttons)

        phone.press(ScreenButton.ALLOW)
        pass(100)
        assertEquals(listOf(false, true), phone.questions)
        phone.problem = null
        phone.press(ScreenButton.ALLOW)
        pass(1_000)
        assertEquals(R.string.noctule_presence_title, phone.title)
    }

    @Test
    fun `headphones are waited for, and other problems have a button`() = test {
        val phone = open(ticket(1))
        phone.problem = AudioProblem.AudioRouteBlocked(OutputDeviceType.WIRED_HEADPHONES)
        pass(5_000)
        assertEquals(R.string.noctule_headphones_title, phone.title)
        assertEquals(emptyList(), phone.state.buttons)
        phone.problem = null
        phone.port.playFailure = AudioProblemException(AudioProblem.SpeakerMuted)
        pass(5_000)
        assertEquals(R.string.noctule_volume_title, phone.title)
        phone.port.playFailure = null
        phone.press(ScreenButton.TRY_AGAIN)
        pass(1_000)
        assertEquals(R.string.noctule_ticket_title, phone.title)
    }

    @Test
    fun `mistakes are found before the screen opens`() {
        assertFailsWith<IllegalArgumentException> { NoctuleScreen.TakeAttendance(keys, 7, emptyMap()) }
        val broadcast = issuer.derive(TokenPurpose.BROADCAST, 1)
        assertFailsWith<IllegalArgumentException> { NoctuleScreen.ShowTicket(broadcast) }
        assertFailsWith<IllegalArgumentException> { NoctuleScreen.ShowPresence(broadcast) }
    }
}
