package io.github.aman0007.noctule.core.session

import io.github.aman0007.noctule.core.fakes.FakeAir
import io.github.aman0007.noctule.core.fakes.FakeModem
import io.github.aman0007.noctule.core.fakes.FakePort
import io.github.aman0007.noctule.core.modem.ModemException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.currentTime

class MessageSessionTest {
    private class Phone(
        private val scope: TestScope, air: FakeAir, seed: Int, config: MessageConfig = MessageConfig(),
        val port: FakePort = air.port(),
    ) {
        val modem = FakeModem()
        val heard = mutableListOf<String>()
        val session = MessageSession(
            modem, port, air.sensor(), config, air.clock, Random(seed), StandardTestDispatcher(scope.testScheduler),
        )

        fun listen(): Job = scope.backgroundScope.launch { session.messages().collect { heard += it } }

        fun assertReleased() {
            assertEquals(0, port.openMics, "microphone still open")
            assertEquals(port.stopCount, port.stopCompleted, "cleanup was interrupted")
            assertTrue(modem.decoders.all { it.closeCount == 1 }, "each decoder must be closed exactly once")
        }
    }

    private class World(val scope: TestScope) {
        val air = FakeAir(scope.testScheduler)
        fun phone(seed: Int, config: MessageConfig = MessageConfig()) = Phone(scope, air, seed, config)
    }

    private fun simulate(block: suspend TestScope.(World) -> Unit) = runTest { block(World(this)) }

    @Test
    fun `short and long texts are delivered and confirmed`() = simulate { world ->
        val a = world.phone(1)
        val b = world.phone(2)
        val job = b.listen()
        val texts = listOf("Hello", "x".repeat(36), "नमस्ते")
        for (text in texts) assertEquals(SendResult.Delivered, a.session.send(text))
        assertEquals(texts, b.heard)
        assertEquals(6, world.air.bursts.size)
        job.cancelAndJoin()
        a.assertReleased()
        b.assertReleased()
    }

    @Test
    fun `two listening phones can chat and never hear themselves`() = simulate { world ->
        val a = world.phone(1)
        val b = world.phone(2)
        val jobs = listOf(a.listen(), b.listen())
        delay(100)
        assertEquals(SendResult.Delivered, a.session.send("ping"))
        assertEquals(SendResult.Delivered, b.session.send("pong"))
        assertEquals(SendResult.Delivered, a.session.send("ping"))
        delay(5_000)
        assertEquals(listOf("ping", "ping"), b.heard)
        assertEquals(listOf("pong"), a.heard)
        assertEquals(1, a.port.openMics)
        jobs.forEach { it.cancelAndJoin() }
        a.assertReleased()
        b.assertReleased()
    }

    @Test
    fun `events carry the real frames, pieces and repeats`() = simulate { world ->
        val a = world.phone(1)
        val b = world.phone(2)
        val events = mutableListOf<TextEvent>()
        backgroundScope.launch { b.session.events().collect { events += it } }
        val message = a.session.prepare("x".repeat(60))
        assertEquals(2, message.frames.size)
        repeat(2) { assertEquals(SendResult.Delivered, a.session.send(message)) }
        assertEquals(
            listOf(
                TextEvent.PartHeard(message.frames[0], 1, 2),
                TextEvent.TextHeard(message.text, message.frames),
                TextEvent.Repeated(message.frames[0]),
                TextEvent.Repeated(message.frames[1]),
            ),
            events,
        )
    }

    @Test
    fun `an app may answer from inside its collector without cutting the reply off`() = simulate { world ->
        val a = world.phone(1)
        val b = world.phone(2)
        val results = mutableListOf<SendResult>()
        a.listen()
        backgroundScope.launch {
            b.session.messages().collect { results += b.session.send("re: $it") }
        }
        delay(100)
        assertEquals(SendResult.Delivered, a.session.send("hi"))
        delay(10_000)
        assertEquals(listOf("re: hi"), a.heard)
        assertEquals(listOf<SendResult>(SendResult.Delivered), results)
    }

    @Test
    fun `a lost reply causes a repeat that is answered but not delivered twice`() = simulate { world ->
        val a = world.phone(1)
        val b = world.phone(2)
        b.listen()
        world.air.channel = { index, pcm -> pcm.takeIf { index != 1 } }
        assertEquals(SendResult.Delivered, a.session.send("once"))
        assertEquals(listOf("once"), b.heard)
        assertEquals(4, world.air.bursts.size)
    }

    @Test
    fun `without a listener the sender keeps trying until its time is up`() = simulate { world ->
        val a = world.phone(1)
        for ((limit, tries) in listOf(1 to 1..1, 20 to 3..4, 60 to 10..13)) {
            val from = currentTime
            val before = world.air.bursts.size
            assertEquals(SendResult.NoReply, a.session.send("anyone?", tryFor = limit.seconds))
            assertTrue(world.air.bursts.size - before in tries, "$limit s: ${world.air.bursts.size - before} tries")
            if (limit > 1) assertTrue(currentTime - from <= limit * 1000 + 100, "took ${currentTime - from} ms")
        }
        a.assertReleased()
    }

    @Test
    fun `many phones hear a message sent without waiting and stay silent`() = simulate { world ->
        val crowd = List(5) { world.phone(it + 2) }.onEach { it.listen() }
        assertEquals(SendResult.Sent, world.phone(1).session.send("all aboard", waitForReply = false))
        delay(5_000)
        assertTrue(crowd.all { it.heard == listOf("all aboard") })
        assertEquals(1, world.air.bursts.size)
    }

    @Test
    fun `a listener that arrives late still gets the message once`() = simulate { world ->
        val b = world.phone(2)
        backgroundScope.launch { delay(9_000); b.listen() }
        assertEquals(SendResult.Delivered, world.phone(1).session.send("wait for me"))
        delay(5_000)
        assertEquals(listOf("wait for me"), b.heard)
    }

    @Test
    fun `half a message is never shown and is sent again in full`() = simulate { world ->
        val b = world.phone(2)
        b.listen()
        world.air.channel = { index, pcm ->
            if (index < 2) pcm.also { it.fill(0f, if (index == 0) pcm.size / 2 else 0, if (index == 0) pcm.size else pcm.size / 2) }
            else pcm
        }
        assertEquals(SendResult.Delivered, world.phone(1).session.send("all of it, all thirty-six bytes!"))
        assertEquals(listOf("all of it, all thirty-six bytes!"), b.heard)
        assertEquals(4, world.air.bursts.size)
    }

    @Test
    fun `a send waits out noise that ends in time`() = simulate { world ->
        world.air.noiseMs += 0L..10_000L
        world.phone(2).listen()
        assertEquals(SendResult.Delivered, world.phone(1).session.send("x"))
    }

    @Test
    fun `other channels are ignored`() = simulate { world ->
        val b = world.phone(2, MessageConfig(channel = 8))
        b.listen()
        assertEquals(SendResult.NoReply, world.phone(1, MessageConfig(channel = 7)).session.send("psst"))
        assertTrue(b.heard.isEmpty())
    }

    @Test
    fun `sends started together wait their turn`() = simulate { world ->
        val a = world.phone(1)
        val b = world.phone(2)
        a.listen()
        b.listen()
        delay(100)
        val results = listOf("1", "2", "3").map { async { a.session.send(it) } }.awaitAll()
        assertTrue(results.all { it == SendResult.Delivered })
        assertEquals(listOf("1", "2", "3"), b.heard)
        assertTrue(a.heard.isEmpty())
    }

    @Test
    fun `cancelling a send stops the sound and lets listening resume`() = simulate { world ->
        val a = world.phone(1)
        val b = world.phone(2)
        a.listen()
        delay(100)
        val sending = launch { a.session.send("never mind") }
        while (!a.port.playing) delay(10)
        sending.cancelAndJoin()
        assertEquals(false, a.port.playing)
        delay(1_000)
        assertEquals(SendResult.Delivered, b.session.send("still there?"))
        assertEquals(listOf("still there?"), a.heard)
    }

    @Test
    fun `failures are returned to senders and thrown to listeners`() = simulate { world ->
        val a = world.phone(1)
        a.port.playFailure = IllegalStateException("no speaker")
        assertIs<SendResult.Failed>(a.session.send("x"))
        a.port.playFailure = null
        a.modem.encodeFailure = ModemException("broken")
        assertIs<SendResult.Failed>(a.session.send("x"))
        a.port.micFailureAtMs = 0
        assertFailsWith<Exception> { a.session.messages().collect {} }
        assertFailsWith<IllegalArgumentException> { a.session.send("") }
        a.assertReleased()
    }

    @Test
    fun `a phone that cannot reply still delivers`() = simulate { world ->
        val b = world.phone(2)
        b.port.playFailure = IllegalStateException("headphones")
        b.listen()
        assertEquals(SendResult.NoReply, world.phone(1).session.send("got it?"))
        assertEquals(listOf("got it?"), b.heard)
    }

    @Test
    fun `progress shows every step of every attempt`() = simulate { world ->
        world.air.channel = { index, pcm -> pcm.takeIf { index != 0 } }
        world.phone(2).listen()
        val seen = mutableListOf<SendProgress>()
        assertEquals(SendResult.Delivered, world.phone(1).session.send("x") { seen += it })
        assertEquals((1..2).flatMap { attempt -> SendStep.entries.map { SendProgress(it, attempt) } }, seen)
    }

    @Test
    fun `a chat starts at the volume that worked last`() = simulate { world ->
        val a = world.phone(1)
        world.phone(2).listen()
        world.air.channel = { index, pcm -> pcm.takeIf { index != 0 } }
        repeat(2) { a.session.send("hi $it") }
        delay(61_000)
        a.session.send("later")
        assertEquals(listOf(0.5f, 0.8f, 0.8f, 0.5f), a.port.volumes)
    }

    @Test
    fun `a long text is split, repeated where needed and joined once`() = simulate { world ->
        val a = world.phone(1)
        val b = world.phone(2)
        b.listen()
        world.air.channel = { index, pcm -> pcm.takeIf { index != 2 && index != 4 } } // One part and one reply.
        val text = "नमस्ते दुनिया! ".repeat(5) + "The end."
        val seen = mutableListOf<SendProgress>()
        assertEquals(SendResult.Delivered, a.session.send(text) { seen += it })
        assertEquals(listOf(text), b.heard)
        assertEquals((text.encodeToByteArray().size + 34) / 35, seen.maxOf { it.part })
        assertEquals(setOf(seen.last().part), seen.map { it.parts }.toSet())
        assertEquals(SendResult.Delivered, a.session.send("x".repeat(MessageSession.MAX_TEXT_BYTES)))
        assertFailsWith<IllegalArgumentException> { a.session.send("x".repeat(MessageSession.MAX_TEXT_BYTES + 1)) }
        a.assertReleased()
    }

    @Test
    fun `a long text can go to many phones, and is dropped if a part is missing`() = simulate { world ->
        val crowd = List(3) { world.phone(it + 2) }.onEach { it.listen() }
        val a = world.phone(1)
        val text = "y".repeat(100)
        assertEquals(SendResult.Sent, a.session.send(text, waitForReply = false))
        world.air.channel = { index, pcm -> pcm.takeIf { index != 4 } }
        a.session.send("z".repeat(100), waitForReply = false)
        delay(5_000)
        assertTrue(crowd.all { it.heard == listOf(text) })
        assertEquals(6, world.air.bursts.size)
    }

    @Test
    fun `a busy channel is reported and nothing is played`() = simulate { world ->
        world.air.noiseMs += 0L..60_000L
        assertEquals(SendResult.ChannelBusy, world.phone(1).session.send("x"))
        assertEquals(0, world.air.bursts.size)
    }
}
