package io.github.aman0007.noctule.eeko

import io.github.aman0007.noctule.audio.AudioProblem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay

class EekoTest {
    private suspend fun Room.twoPhones(): Pair<Eeko, Eeko> {
        val eeko = Phone().eeko
        eeko.startListening()
        until("listening") { eeko.listen.on }
        delay(200)
        return Phone().eeko to eeko
    }

    private suspend fun Room.say(eep: Eeko, text: String): Talk {
        eep.send(text)
        until("sending") { eep.talk.busy }
        until("sent") { !eep.talk.busy }
        return eep.talk
    }

    @Test
    fun aShortTextIsToldOnBothPhones() = Room.simulate { room ->
        val (eep, eeko) = room.twoPhones()
        val talk = room.say(eep, "Hi")
        assertEquals(TalkStep.ANSWER to Answer.YES, talk.step to talk.answer)
        room.until("story") { eeko.listen.told }
        assertEquals(ListenStep.MESSAGE to "Hi", eeko.listen.step to eeko.lastMessage)
        // What one phone shows is what the other one sent.
        assertEquals(talk.parcels.single().bytes.toList(), eeko.listen.parcels.single().bytes.toList())
        assertTrue(eeko.listen.notes.isNotEmpty())
    }

    @Test
    fun aLongTextArrivesInParts() = Room.simulate { room ->
        val (eep, eeko) = room.twoPhones()
        val text = "The noctule is one of the largest bats in Europe. ".repeat(5).trim()
        val seen = mutableSetOf<String>()
        eep.send(text)
        room.until("text") { eeko.listen.progress?.let(seen::add); eeko.lastMessage != null }
        assertEquals(text, eeko.lastMessage)
        assertEquals((1..7).map { "$it of 8" }.toSet(), seen)
        room.until("sent") { !eep.talk.busy }
        assertEquals(Answer.YES, eep.talk.answer)
    }

    @Test
    fun repeatsGetLouderAndTheStoryIsToldOnce() = Room.simulate { room ->
        val sender = room.Phone()
        val eeko = room.Phone().eeko
        eeko.startListening()
        delay(200)
        // The first shout and the first answer are lost.
        room.air.channel = { index, pcm -> pcm.takeIf { index != 0 && index != 2 } }
        val talk = room.say(sender.eeko, "Hi")
        assertEquals(Answer.YES, talk.answer)
        assertEquals(3, talk.attempt)
        assertEquals(listOf(0.5f, 0.8f, 1f), sender.port.volumes)
        assertTrue(eeko.listen.showing, "still telling the first copy")
    }

    @Test
    fun givesUpWhenNobodyListens() = Room.simulate { room ->
        val talk = room.say(room.Phone().eeko, "Hello?")
        assertEquals(Answer.NONE, talk.answer)
        assertTrue(talk.attempt > 2)
    }

    @Test
    fun listeningGoesOnAfterAPhoneCall() = Room.simulate { room ->
        val phone = room.Phone()
        phone.lost = 3_000L..20_000L
        phone.eeko.startListening()
        room.until("call") { phone.eeko.listen.paused != null }
        room.until("back") { room.air.now > 20_000 && phone.eeko.listen.paused == null }
        assertEquals(Answer.YES, room.say(room.Phone().eeko, "Back?").answer)
        assertEquals("Back?", phone.eeko.lastMessage)
    }

    @Test
    fun aProblemIsExplainedBeforeTheStoryStarts() = Room.simulate { room ->
        val phone = room.Phone()
        phone.preflight = AudioProblem.MicrophonePermissionMissing
        phone.eeko.send("Hi")
        delay(100)
        assertEquals(AudioProblem.MicrophonePermissionMissing.advice, assertNotNull(phone.stage.problem))
        assertEquals(TalkStep.WRITE, phone.eeko.talk.step)
        phone.preflight = null
        phone.eeko.startListening()
        delay(100)
        assertNull(phone.stage.problem)
    }
}
