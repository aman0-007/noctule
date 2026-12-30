package io.github.aman0007.noctule.eeko

import io.github.aman0007.noctule.audio.AudioProblem
import io.github.aman0007.noctule.audio.AudioProblemException
import io.github.aman0007.noctule.audio.MicrophoneGuard
import io.github.aman0007.noctule.core.audio.PcmPort
import io.github.aman0007.noctule.core.fakes.FakeAir
import io.github.aman0007.noctule.core.fakes.FakeModem
import io.github.aman0007.noctule.core.fakes.FakePort
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout

/** Phones that run the app in one simulated room, in virtual time. */
class Room(private val test: TestScope) {
    val air = FakeAir(test.testScheduler)
    private val dispatcher = StandardTestDispatcher(test.testScheduler)
    private val scope = CoroutineScope(dispatcher)

    inner class Phone {
        /** Another app has the microphone during this time. */
        var lost = LongRange.EMPTY
        var preflight: AudioProblem? = null
        val port: FakePort = air.port()
        private val source = object : PcmPort by port {
            override val input = port.input.onEach {
                if (air.now in lost) throw AudioProblemException(AudioProblem.MicrophoneUnavailable("in a call"))
            }
        }
        private val radio = Radio(
            FakeModem(), MicrophoneGuard(source, flowOf(false)) { preflight }, { preflight }, air::sensor, air.clock, dispatcher,
        )
        val stage = Stage(scope, radio)
        val eeko = Eeko(scope, radio, stage)
        val booth = Booth(radio, stage)
    }

    suspend fun until(what: String, condition: () -> Boolean) = try {
        withTimeout(10.minutes) { while (!condition()) delay(10) }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError("Never happened: $what", e)
    }

    companion object {
        fun simulate(block: suspend TestScope.(Room) -> Unit) = runTest {
            val room = Room(this)
            try {
                block(room)
            } finally {
                room.scope.cancel()
            }
        }
    }
}
