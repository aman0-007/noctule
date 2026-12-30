package io.github.aman0007.noctule.eeko

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.delay

class BoothTest {
    private suspend fun Room.checker(game: Game, count: Long = 0) = Phone().booth.also {
        it.start(game, checking = true, count)
        until("$game open") { it.show.on }
        delay(200)
    }

    private suspend fun Room.holder(game: Game, number: Long) = Phone().booth.also {
        it.start(game, checking = false, number)
        until("$number started") { it.show.on }
    }

    @Test
    fun aTicketIsLetInOnce() = Room.simulate { room ->
        val gate = room.checker(Game.TICKET)
        for ((title, mark) in listOf("You're in!" to "Number 7 is in", "Already used" to "Number 7 again?")) {
            val phone = room.holder(Game.TICKET, 7)
            room.until(title) { !phone.show.on }
            assertEquals(title, phone.show.title)
            assertEquals(mark, gate.show.title)
        }
        assertEquals(mapOf(7L to Mark.HERE), gate.show.marks)
    }

    @Test
    fun usedTicketsAreRememberedOverABreak() = Room.simulate { room ->
        val gate = room.checker(Game.TICKET)
        val first = room.holder(Game.TICKET, 7)
        room.until("in") { !first.show.on }
        assertTrue(gate.pause())
        room.until("paused") { !gate.show.on }
        gate.resume()
        room.until("resumed") { gate.show.on }
        val second = room.holder(Game.TICKET, 7)
        room.until("refused") { !second.show.on }
        assertEquals("Already used", second.show.title)
        gate.stop()
        delay(100)
        assertFalse(gate.pause())
    }

    @Test
    fun aCrowdIsCalledOneByOne() = Room.simulate { room ->
        val gate = room.checker(Game.CROWD)
        val phones = (1L..6L).map { room.holder(Game.CROWD, it) }
        room.until("everyone in") { phones.none { it.show.on } }
        assertTrue(phones.all { it.show.title == "You're in!" })
        assertEquals((1L..6L).associateWith { Mark.HERE }, gate.show.marks.toSortedMap().toMap())
    }

    @Test
    fun aRollCallListsWhoIsHere() = Room.simulate { room ->
        val students = listOf(1L, 3L).map { room.holder(Game.ROLL_CALL, it) }
        delay(100)
        val teacher = room.checker(Game.ROLL_CALL, 3)
        room.until("done") { !teacher.show.on }
        assertEquals("2 of 3 here", teacher.show.title)
        assertEquals(mapOf(1L to Mark.HERE, 2L to Mark.MISSING, 3L to Mark.HERE), teacher.show.marks)
        assertTrue(students.all { it.show.title == "You're in!" })
    }

    @Test
    fun aLiveCheckAsksEachPhone() = Room.simulate { room ->
        val gate = room.checker(Game.LIVE_CHECK)
        for (number in 1L..2L) {
            val phone = room.holder(Game.LIVE_CHECK, number)
            room.until("answered") { !phone.show.on }
            assertEquals("You're in!", phone.show.title)
        }
        assertEquals(setOf(1L, 2L), gate.show.marks.keys)
    }

    @Test
    fun aRoomTellsManyPhonesWhereTheyAre() = Room.simulate { room ->
        val phones = List(3) { room.checker(Game.ROOM) }
        val sign = room.holder(Game.ROOM, 12)
        room.until("heard") { phones.all { it.show.title == "You're in room 12" } }
        assertTrue(sign.show.on && phones.all { it.show.on })
    }
}
