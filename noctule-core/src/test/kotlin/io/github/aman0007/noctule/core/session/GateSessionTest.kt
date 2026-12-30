package io.github.aman0007.noctule.core.session

import io.github.aman0007.noctule.core.fakes.FakeAir
import io.github.aman0007.noctule.core.fakes.FakeAuthenticator
import io.github.aman0007.noctule.core.fakes.FakeModem
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.CallBody
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameType
import io.github.aman0007.noctule.core.wire.HelloBody
import io.github.aman0007.noctule.core.wire.TokenBody
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class GateSessionTest {
    private class World(private val scope: TestScope) {
        val air = FakeAir(scope.testScheduler)
        val auth = FakeAuthenticator()
        val modem = FakeModem()
        val port = air.port()
        val gate = GateSession(
            modem, port, air.sensor(), auth, ResponderConfig(domainId = 7), clock = air.clock, random = Random(1),
            dispatcher = StandardTestDispatcher(scope.testScheduler),
        )

        fun phone(id: Long, status: AckStatus = AckStatus.VERIFIED, waitMinutes: Int = 2) = scope.async {
            CallSession(
                FakeModem(), air.port(), auth, clock = air.clock, random = Random(id),
                dispatcher = StandardTestDispatcher(scope.testScheduler),
            ).answer(7, id, waitFor = waitMinutes.minutes) { auth.token(id, status = status) }
        }
    }

    private fun simulate(block: suspend TestScope.(World) -> Unit) = runTest { block(World(this)) }

    @Test
    fun `roll call lists who answered and who is missing`() = simulate { w ->
        val phones = listOf(w.phone(1), w.phone(3, AckStatus.EXPIRED), w.phone(9))
        delay(100)
        val events = w.gate.rollCall(listOf(1, 2, 3)).toList()

        assertEquals(
            listOf(
                RollCallEvent.Answered(1, AckStatus.VERIFIED),
                RollCallEvent.Answered(3, AckStatus.EXPIRED),
                RollCallEvent.Missing(2),
            ),
            events.filter { it !is RollCallEvent.Calling },
        )
        assertEquals(listOf(1L, 2L, 3L, 2L, 2L), events.filterIsInstance<RollCallEvent.Calling>().map { it.subjectId })
        assertEquals(SessionState.Verified, phones[0].await())
        assertEquals(SessionState.Failed(FailureReason.Rejected(AckStatus.EXPIRED)), phones[1].await())
        assertEquals(SessionState.Failed(FailureReason.AckTimeout(0)), phones[2].await())
        assertEquals(0, w.port.openMics)
    }

    @Test
    fun `a phone whose ack was lost is told on the next call and admitted once`() = simulate { w ->
        val phone = w.phone(1)
        w.air.channel = { index, pcm -> pcm.takeIf { index != 2 } }
        val events = mutableListOf<ResponderEvent>()
        val gate = launch { w.gate.admit().collect { events += it } }
        assertEquals(SessionState.Verified, phone.await())
        gate.cancelAndJoin()
        assertEquals(1, events.count { it is ResponderEvent.Accepted })
        assertEquals(0, w.port.openMics)
    }

    @Test
    fun `a crowd is admitted one by one, without anyone talking over anyone else's token`() = simulate { w ->
        val events = mutableListOf<ResponderEvent>()
        val gate = launch { w.gate.admit().collect { events += it } }
        val results = (1L..20L).map { w.phone(it, waitMinutes = 5) }.awaitAll()
        val took = currentTime
        gate.cancelAndJoin()

        assertTrue(results.all { it == SessionState.Verified }, "$results")
        assertEquals((1L..20L).toSet(), events.filterIsInstance<ResponderEvent.Accepted>().map { TokenBody.parse(it.token).subjectId }.toSet())
        assertEquals(20, w.auth.verified.size)
        println("CROWD of 20 took $took ms")
        assertTrue(took < 180_000, "took $took ms")
    }

    @Test
    fun `the gate also accepts a phone that sends without being called`() = simulate { w ->
        val events = mutableListOf<ResponderEvent>()
        val gate = launch { w.gate.admit().collect { events += it } }
        val sender = SenderSession(
            FakeModem(), w.air.port(), w.air.sensor(), w.auth, clock = w.air.clock, random = Random(5),
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        assertEquals(SessionState.Verified, sender.send(w.auth.token(5), AckMode.AcousticOffline(tryFor = 60.seconds)))
        gate.cancelAndJoin()
        assertEquals(1, events.count { it is ResponderEvent.Accepted })
    }

    @Test
    fun `calls and hellos survive the trip`() {
        val named = CallBody(0x1234_5678_9ABC).toFrame(7)
        assertEquals(0x1234_5678_9ABC, CallBody.parse(named)?.subjectId)
        assertEquals(0, CallBody.parse(named)?.turns)
        assertEquals(32, CallBody.parse(CallBody(0, 32).toFrame(7))?.turns)
        assertNull(CallBody.parse(Frame(FrameType.CALL, 7, ByteArray(7) { 0x7F })))
        assertEquals(77, HelloBody.parse(HelloBody(77).toFrame(7)).subjectId)
    }

    @Test
    fun `the crowd size is estimated from how busy the turns were`() {
        assertEquals(0, GateSession.estimate(4, 0.0))
        assertEquals(6, GateSession.estimate(8, 0.5))
        assertTrue(GateSession.estimate(16, 1.0) in 30..40)
    }
}
