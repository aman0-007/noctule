package io.github.aman0007.noctule.android.bridge

import io.github.aman0007.noctule.android.NoctuleClient
import io.github.aman0007.noctule.android.NoctuleConfig
import io.github.aman0007.noctule.audio.AudioDiagnostics
import io.github.aman0007.noctule.audio.AudioProblem
import io.github.aman0007.noctule.audio.AudioProblemException
import io.github.aman0007.noctule.auth.InMemoryReplayStore
import io.github.aman0007.noctule.core.fakes.FakeAir
import io.github.aman0007.noctule.core.fakes.FakeModem
import io.github.aman0007.noctule.core.fakes.FakePort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NoctuleBridgeTest {
    /** One phone, used the way the Flutter and React Native packages use it. */
    private inner class Phone(test: TestScope, air: FakeAir) {
        val port: FakePort = air.port()
        val configs = mutableListOf<NoctuleConfig>()
        private val events = mutableListOf<Map<String, Any?>>()
        private val dispatcher = StandardTestDispatcher(test.testScheduler)
        private val store = InMemoryReplayStore()
        private var lastId = 0

        val bridge = NoctuleBridge({ events += it }, dispatcher) { config ->
            configs += config
            NoctuleClient(
                FakeModem(), port, store, MutableStateFlow(AudioDiagnostics()), MutableStateFlow(null), emptyFlow(),
                preflightCheck = { port.playFailure?.let { AudioProblem.SpeakerMuted } },
                sensorFactory = { air.sensor() },
                closeOwnedResources = {},
                clock = air.clock,
                dispatcher = dispatcher,
                messageConfig = config.messages,
            )
        }

        fun start(method: String, vararg args: Pair<String, Any?>): Int =
            (++lastId).also { bridge.start(it, method, mapOf(*args)) }

        fun of(id: Int, type: String) = events.filter { it["id"] == id && it["type"] == type }.map { it["value"] }

        fun values(id: Int) = of(id, "value").map { if (it is Map<*, *>) it["type"] ?: it["step"] else it }

        fun result(id: Int): Any? = of(id, "done").single().let { if (it is Map<*, *>) it["status"] else it }

        fun error(id: Int) = (of(id, "error").single() as Map<*, *>)["code"]

        fun isOver(id: Int) = of(id, "done").size + of(id, "error").size == 1
    }

    // Numbers as JavaScript sends them.
    private val issuer = mapOf(
        "domainId" to 7.0,
        "secret" to Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() }),
    )

    private fun TestScope.key(phone: Phone, subjectId: Any, purpose: String = "ticket"): Any? {
        val id = phone.start("deriveKey", "issuer" to issuer, "subjectId" to subjectId, "purpose" to purpose)
        testScheduler.runCurrent()
        return phone.of(id, "done").single()
    }

    private fun test(block: suspend TestScope.(Phone, Phone) -> Unit) = runTest {
        val air = FakeAir(testScheduler)
        val phones = List(2) { Phone(this, air) }
        block(phones[0], phones[1])
        phones.forEach { it.bridge.close() }
        advanceTimeBy(1_000)
        phones.forEach { assertEquals(0, it.port.openMics, "the microphone was left on") }
    }

    @Test
    fun `a text arrives, with progress and a reply`() = test { a, b ->
        val listening = b.start("messages")
        advanceTimeBy(100)
        val sending = a.start("send", "text" to "नमस्ते")
        advanceTimeBy(10_000)

        assertEquals(listOf<Any?>("नमस्ते"), b.values(listening))
        assertEquals("delivered", a.result(sending))
        assertEquals(listOf<Any?>("waiting", "playing", "listening"), a.values(sending))
        assertFalse(b.isOver(listening))
    }

    @Test
    fun `a ticket is accepted once`() = test { a, b ->
        val gate = b.start("listen", "keys" to listOf(issuer))
        advanceTimeBy(100)
        val key = key(a, 42.0)
        val first = a.start("sendToken", "key" to key)
        advanceTimeBy(10_000)
        val second = a.start("sendToken", "key" to key)
        advanceTimeBy(10_000)

        assertEquals("verified", a.result(first))
        assertEquals("alreadyUsed", a.result(second))
        assertEquals(listOf<Any?>("accepted", "alreadyUsed"), b.values(gate).filter { it != "repeated" })
        assertEquals(42L, (b.of(gate, "value").first() as Map<*, *>)["subjectId"])

        val unsynced = b.start("unsynced").also { advanceTimeBy(1) }
        val redemptions = b.of(unsynced, "done").single() as List<*>
        assertEquals(1, redemptions.size)
        b.start("markSynced", "redemptions" to redemptions)
        val after = b.start("unsynced").also { advanceTimeBy(1) }
        assertEquals(emptyList<Any?>(), b.result(after))
    }

    @Test
    fun `a broadcast is played once and heard with the room's own key`() = test { a, b ->
        val key = key(a, 5, "broadcast")
        val listening = b.start("listen", "keys" to listOf(key))
        advanceTimeBy(100)
        val sending = a.start("sendToken", "key" to key)
        advanceTimeBy(10_000)

        assertEquals("sent", a.result(sending))
        assertEquals(listOf<Any?>("accepted"), b.values(listening))
    }

    @Test
    fun `roll call and crowds`() = test { a, b ->
        val waiting = a.start("waitForCall", "key" to key(a, 2))
        val rollCall = b.start("rollCall", "keys" to listOf(issuer), "subjectIds" to listOf(1.0, 2.0), "rounds" to 1.0)
        advanceTimeBy(60_000)
        assertEquals("verified", a.result(waiting))
        assertEquals(null, b.result(rollCall))
        assertEquals(setOf<Any?>("calling", "accepted", "missing"), b.values(rollCall).toSet())

        val crowd = b.start("admitCrowd", "keys" to listOf(issuer), "singleUse" to false)
        val again = a.start("waitForCall", "key" to key(a, 2))
        advanceTimeBy(60_000)
        assertEquals("verified", a.result(again))
        assertTrue("accepted" in b.values(crowd))

        b.start("stop")
        val uncalled = a.start("waitForCall", "key" to key(a, 2), "waitForMs" to 3_000)
        advanceTimeBy(10_000)
        assertEquals("notCalled", a.result(uncalled))
    }

    @Test
    fun `challenge and response`() = test { a, b ->
        val gate = b.start("listenForChallenges", "keys" to listOf(issuer))
        val answering = a.start("respondToChallenge", "key" to key(a, 9))
        advanceTimeBy(500)
        b.start("challenge", "listener" to gate)
        advanceTimeBy(20_000)

        assertEquals("verified", a.result(answering))
        assertEquals(listOf<Any?>("challenged", "accepted"), b.values(gate).filter { it != "repeated" })
    }

    /** The example in docs/KEYS.md, which was computed with Node.js. */
    @Test
    fun `keys are the same as on a server`() = test { a, _ ->
        val issuer = mapOf("domainId" to 1, "secret" to "bm9jdHVsZS1leGFtcGxlLWtleS1kby1ub3QtdXNlLWl0IQ==")
        val id = a.start("deriveKey", "issuer" to issuer, "subjectId" to 42).also { advanceTimeBy(1) }
        val key = a.of(id, "done").single() as Map<*, *>
        assertEquals("2QJigMW7k002m5DwmBhafGk9/O7Fvo4hoh9Lycx49QA=", key["secret"])
    }

    @Test
    fun `one thing at a time, except texts both ways`() = test { a, _ ->
        val messages = a.start("messages")
        advanceTimeBy(100)
        val send = a.start("send", "text" to "hi", "waitForReply" to false)
        val gate = a.start("listen", "keys" to listOf(issuer))
        val secondMessages = a.start("messages")
        advanceTimeBy(10_000)
        assertEquals("sent", a.result(send))
        assertEquals("busy", a.error(gate))
        assertEquals("busy", a.error(secondMessages))
        assertFalse(a.isOver(messages))

        // As when one screen replaces another.
        a.bridge.cancel(messages)
        val next = a.start("listen", "keys" to listOf(issuer))
        advanceTimeBy(1_000)
        assertEquals("cancelled", a.error(messages))
        assertFalse(a.isOver(next))
        assertEquals(1, a.port.openMics)
    }

    @Test
    fun `stop ends calls and the phone can be used again`() = test { a, _ ->
        val sending = a.start("send", "text" to "anyone?")
        val interruptions = a.start("interruptions")
        advanceTimeBy(1_000)
        val stop = a.start("stop")
        advanceTimeBy(100)
        assertEquals("cancelled", a.error(sending))
        assertEquals(null, a.result(stop))
        assertEquals(0, a.port.openMics)
        assertFalse(a.isOver(interruptions))

        val again = a.start("send", "text" to "again", "waitForReply" to false)
        advanceTimeBy(10_000)
        assertEquals("sent", a.result(again))
        assertEquals(1, a.configs.size)
    }

    @Test
    fun `configure ends everything and applies the settings`() = test { a, _ ->
        val messages = a.start("messages")
        advanceTimeBy(100)
        a.start("configure", "channel" to 3.0, "volume" to 1.0, "profile" to "robust", "keepUntilSynced" to true)
        val again = a.start("messages")
        advanceTimeBy(1_000)
        assertEquals("cancelled", a.error(messages))
        assertFalse(a.isOver(again))
        with(a.configs.last()) {
            assertEquals(3, this.messages.channel)
            assertEquals("ROBUST", this.messages.profile.name)
            assertEquals(1f, audio.targetVolume)
            assertTrue(keepReplayUntilSynced)
        }
    }

    @Test
    fun `mistakes and audio problems are told apart`() = test { a, _ ->
        val short = issuer + ("secret" to "AAAA")
        val mistakes = listOf<Pair<String, Map<String, Any?>>>(
            "send" to emptyMap(),
            "send" to mapOf("text" to ""),
            "dance" to emptyMap(),
            "sendToken" to mapOf("key" to issuer),
            "listen" to mapOf("keys" to emptyList<Any>()),
            "listen" to mapOf("keys" to listOf(short)),
            "listen" to mapOf("keys" to listOf(issuer + ("secret" to "not base64!"))),
            "deriveKey" to mapOf("issuer" to issuer, "subjectId" to 1.5),
            "configure" to mapOf("channel" to 70_000),
            "openScreen" to mapOf("type" to "dance", "keys" to listOf(issuer)),
            "openScreen" to mapOf("type" to "showTicket", "keys" to listOf(issuer)),
            "openScreen" to mapOf("type" to "takeAttendance", "keys" to listOf(issuer)),
            "openScreen" to mapOf("type" to "takeAttendance", "keys" to listOf(issuer), "people" to emptyList<Any>()),
        )
        for ((method, args) in mistakes) {
            val id = a.start(method, *args.toList().toTypedArray())
            advanceTimeBy(100)
            assertEquals("invalidArgument", a.error(id), "$method $args")
        }

        // All is well, but there is no activity to show it over.
        val people = listOf(mapOf("subjectId" to 1.0, "name" to "Asha"))
        val hidden = a.start("openScreen", "type" to "takeAttendance", "keys" to listOf(issuer), "people" to people)
        advanceTimeBy(100)
        assertEquals("failed", a.error(hidden))

        a.port.playFailure = AudioProblemException(AudioProblem.SpeakerMuted)
        val preflight = a.start("preflight")
        val sending = a.start("send", "text" to "hi")
        advanceTimeBy(10_000)
        assertEquals("speakerMuted", (a.of(preflight, "done").single() as Map<*, *>)["code"])
        val result = a.of(sending, "done").single() as Map<*, *>
        assertEquals("failed", result["status"])
        assertEquals("Turn up the media volume and try again.", (result["error"] as Map<*, *>)["message"])
    }

    @Test
    fun `close is silent`() = test { a, _ ->
        val messages = a.start("messages")
        advanceTimeBy(100)
        a.bridge.close()
        a.bridge.close()
        a.start("messages")
        advanceTimeBy(1_000)
        assertFalse(a.isOver(messages))
        assertEquals(0, a.port.openMics)
    }
}
