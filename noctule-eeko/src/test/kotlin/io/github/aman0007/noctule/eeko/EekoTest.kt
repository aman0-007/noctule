package io.github.aman0007.noctule.eeko

import io.github.aman0007.noctule.core.audio.PcmChunk
import io.github.aman0007.noctule.core.audio.PcmPort
import io.github.aman0007.noctule.core.modem.AcousticModem
import io.github.aman0007.noctule.core.modem.DecoderConfig
import io.github.aman0007.noctule.core.modem.ModemCapabilities
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.modem.RawPayload
import io.github.aman0007.noctule.core.wire.FrameClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** The repeat-until-answered story, with sound replaced by plain bytes. */
class EekoTest {
    private object ByteModem : AcousticModem {
        override val capabilities = object : ModemCapabilities {
            override val sampleRateHz = 48_000
            override val profiles = setOf(ModemProfile.BALANCED)
            override fun airtime(frameClass: FrameClass, profile: ModemProfile): Duration = 1.milliseconds
        }

        override fun encode(payload: ByteArray, profile: ModemProfile) = FloatArray(payload.size) { payload[it].toFloat() }

        override fun openDecoder(config: DecoderConfig) = object : AcousticModem.Decoder {
            override fun decode(pcm: FloatArray, length: Int) =
                if (config.frameClasses.none { it.bytes == length }) emptyList()
                else listOf(RawPayload(ByteArray(length) { pcm[it].toInt().toByte() }, ModemProfile.BALANCED))

            override fun reset() = Unit
            override fun close() = Unit
        }

        override fun close() = Unit
    }

    private class Phone(private val lost: Set<Int> = emptySet()) : PcmPort {
        lateinit var other: Phone
        var played = 0
        private val arriving = MutableSharedFlow<FloatArray>(extraBufferCapacity = 16)
        override val input: Flow<PcmChunk> = arriving.map { PcmChunk(it, 0) }

        override suspend fun play(pcm: FloatArray) {
            if (played++ !in lost) other.arriving.emit(pcm)
            delay(20)
        }

        override suspend fun stop() = Unit
    }

    private fun conversation(a: Phone, b: Phone, check: suspend (Eeko, Eeko) -> Unit) = runBlocking(Dispatchers.Default) {
        a.other = b
        b.other = a
        val main = CoroutineScope(Dispatchers.Default.limitedParallelism(1))
        val eep = Eeko(main, ByteModem, a, replyWaitMs = 300, tryForMs = 1_000)
        val eeko = Eeko(main, ByteModem, b)
        eeko.startListening()
        until { eeko.listen.on }
        delay(100)
        eep.send("Hi", canHear = true)
        until {
            if (eep.talk.step < TalkStep.SHOUT) eep.skip()
            eep.talk.packet != null && !eep.talk.busy
        }
        check(eep, eeko)
        main.cancel()
    }

    private suspend fun until(condition: () -> Boolean) = withTimeout(20_000) { while (!condition()) delay(5) }

    @Test
    fun repeatsUntilTheMessageArrives() {
        val a = Phone(lost = setOf(0, 1))
        conversation(a, Phone()) { eep, eeko ->
            assertEquals(Answer.YES, eep.talk.answer)
            assertEquals(3, eep.talk.attempt)
            assertEquals("Hi", eeko.lastMessage)
        }
        assertEquals(3, a.played)
    }

    @Test
    fun aLostAnswerIsGivenAgainWithoutRestartingTheStory() {
        val b = Phone(lost = setOf(0))
        conversation(Phone(), b) { eep, eeko ->
            assertEquals(Answer.YES, eep.talk.answer)
            assertEquals(2, eep.talk.attempt)
            eeko.skip()
            until { eeko.listen.step == ListenStep.NUMBERS }
        }
        assertEquals(2, b.played)
    }

    @Test
    fun givesUpWhenNobodyListens() {
        val a = Phone(lost = (0..50).toSet())
        conversation(a, Phone()) { eep, eeko ->
            assertEquals(Answer.NONE, eep.talk.answer)
            assertNull(eeko.lastMessage)
        }
        // Not an exact number, because it depends on the speed of the computer.
        assertTrue(a.played in 2..4, "${a.played}")
    }
}
