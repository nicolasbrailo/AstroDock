package com.nicobrailo.astrodock.wakeword

import com.nicobrailo.astrodock.wakeword.Utterance.Companion.END_QUIET_CHUNKS
import com.nicobrailo.astrodock.wakeword.Utterance.Companion.IGNORED_CHUNKS
import com.nicobrailo.astrodock.wakeword.Utterance.Companion.MAX_CHUNKS
import com.nicobrailo.astrodock.wakeword.Utterance.Companion.NO_SPEECH_CHUNKS
import com.nicobrailo.astrodock.wakeword.WakeWordDetector.Companion.CHUNK
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class UtteranceTest {
    // A room at -70 dBFS, so speech is anything over -60
    private val floor = -70.0
    private val quietChunk = ShortArray(CHUNK) { if (it % 2 == 0) 5 else -5 }
    // About -21 dBFS, someone speaking close by
    private val loudChunk = ShortArray(CHUNK) { if (it % 2 == 0) 3000 else -3000 }
    // About -35: quieter, but within the same voice
    private val softChunk = ShortArray(CHUNK) { if (it % 2 == 0) 600 else -600 }
    // About -50: the room around the speaker, well over its floor
    private val roomChunk = ShortArray(CHUNK) { if (it % 2 == 0) 104 else -104 }

    private fun Utterance.feed(chunk: ShortArray, times: Int): Boolean {
        var ended = false
        repeat(times) { ended = accept(chunk, chunk.size) }
        return ended
    }

    @Test
    fun endsAPauseAfterTheSpeech() {
        val utterance = Utterance(floor)
        // The chime, loud but not speech
        assertFalse(utterance.feed(loudChunk, IGNORED_CHUNKS))
        assertFalse(utterance.feed(loudChunk, 20))
        // A shorter pause is within the sentence
        assertFalse(utterance.feed(quietChunk, END_QUIET_CHUNKS - 1))
        assertFalse(utterance.feed(loudChunk, 5))
        assertFalse(utterance.feed(quietChunk, END_QUIET_CHUNKS - 1))
        assertTrue(utterance.feed(quietChunk, 1))
        assertEquals(Utterance.End.SILENCE, utterance.end)
        val chunks = IGNORED_CHUNKS + 20 + END_QUIET_CHUNKS - 1 + 5 + END_QUIET_CHUNKS
        assertEquals(chunks * CHUNK * 2, utterance.pcm().size)
        assertEquals(chunks * 80L, utterance.durationMillis)
    }

    @Test
    fun aSpikeDoesNotStartThePauseAgain() {
        val utterance = Utterance(floor)
        utterance.feed(loudChunk, IGNORED_CHUNKS + 20)
        assertFalse(utterance.feed(quietChunk, 4))
        assertFalse(utterance.feed(loudChunk, 1))
        // Two of the last ten were speech, the rest quiet: that's the end
        assertTrue(utterance.feed(quietChunk, 4))
        assertEquals(Utterance.End.SILENCE, utterance.end)
    }

    @Test
    fun takesTheRoomUnderTheSpeakerForQuiet() {
        val utterance = Utterance(floor)
        utterance.feed(loudChunk, IGNORED_CHUNKS + 20)
        // Over the floor, so speech for the floor alone, but far under the voice
        assertTrue(utterance.feed(roomChunk, END_QUIET_CHUNKS))
        assertEquals(Utterance.End.SILENCE, utterance.end)
    }

    @Test
    fun keepsTheQuieterPartsOfTheSameVoice() {
        val utterance = Utterance(floor)
        utterance.feed(loudChunk, IGNORED_CHUNKS + 20)
        assertFalse(utterance.feed(softChunk, 30))
        assertNull(utterance.end)
    }

    // A detector that says speech for the chunks `voice` says, and nothing else
    private fun detector(voice: (Int) -> Boolean) =
        SpeechStream(SpeechStreamTest.FakeModel { frame -> if (voice(SpeechStreamTest.FakeModel.chunkOf(frame))) 1f else 0f })

    @Test
    fun takesANoiseAsLoudAsTheVoiceForQuietWhenTheDetectorSaysSo() {
        // Speech for the chime and the 20 chunks after it, then noise
        val utterance = Utterance(floor, detector { it < IGNORED_CHUNKS + 20 })
        utterance.feed(loudChunk, IGNORED_CHUNKS + 20)
        // As loud as the voice, which the level alone takes for more of it
        assertFalse(utterance.feed(loudChunk, END_QUIET_CHUNKS - 1))
        assertTrue(utterance.feed(loudChunk, 1))
        assertEquals(Utterance.End.SILENCE, utterance.end)
    }

    @Test
    fun stillKeepsOutTheRoomUnderTheSpeakerWithADetector() {
        // Everything is speech to the detector, as voices around the speaker are
        val utterance = Utterance(floor, detector { true })
        utterance.feed(loudChunk, IGNORED_CHUNKS + 20)
        assertTrue(utterance.feed(roomChunk, END_QUIET_CHUNKS))
    }

    @Test
    fun hearsNothingSaidInANoiseTheDetectorSaysIsntSpeech() {
        val utterance = Utterance(floor, detector { false })
        utterance.feed(loudChunk, Utterance.NO_SPEECH_CHUNKS)
        assertEquals(Utterance.End.NOTHING_SAID, utterance.end)
    }

    @Test
    fun countsWhatIsSaidBeforeALateChime() {
        // The chime waits for zmw_homeboard: what is said before it is speech
        val utterance = Utterance(floor, chimeAtStart = false)
        utterance.feed(loudChunk, 4)
        utterance.chimeStarted()
        // The chime, loud but neither speech nor silence
        assertFalse(utterance.feed(loudChunk, IGNORED_CHUNKS))
        // Then the pause after the speech before it ends it
        assertTrue(utterance.feed(quietChunk, END_QUIET_CHUNKS))
        assertEquals(Utterance.End.SILENCE, utterance.end)
    }

    @Test
    fun ignoresQuietUnderALateChime() {
        val utterance = Utterance(floor, chimeAtStart = false)
        utterance.feed(loudChunk, 20)
        utterance.chimeStarted()
        // Quiet chunks while the chime plays don't count towards the end
        assertFalse(utterance.feed(quietChunk, IGNORED_CHUNKS))
        assertFalse(utterance.feed(quietChunk, END_QUIET_CHUNKS - 1))
        assertTrue(utterance.feed(quietChunk, 1))
    }

    @Test
    fun givesUpWhenNothingIsSaid() {
        val utterance = Utterance(floor)
        // The chime alone isn't speech, so the silence after it doesn't end it
        assertFalse(utterance.feed(loudChunk, IGNORED_CHUNKS))
        assertFalse(utterance.feed(quietChunk, NO_SPEECH_CHUNKS - IGNORED_CHUNKS - 1))
        assertNull(utterance.end)
        assertTrue(utterance.feed(quietChunk, 1))
        assertEquals(Utterance.End.NOTHING_SAID, utterance.end)
    }

    @Test
    fun stopsAtTheLongestItTakes() {
        val utterance = Utterance(floor)
        assertFalse(utterance.feed(loudChunk, MAX_CHUNKS - 1))
        assertTrue(utterance.feed(loudChunk, 1))
        assertEquals(Utterance.End.TOO_LONG, utterance.end)
        // Nothing after the end is kept
        utterance.feed(loudChunk, 5)
        assertEquals(MAX_CHUNKS * CHUNK * 2, utterance.pcm().size)
    }

    @Test
    fun takesSamplesInAnySizeOfRead() {
        val utterance = Utterance(floor)
        val samples = ShortArray(3 * CHUNK + 100) { it.toShort() }
        utterance.accept(samples, 1000)
        utterance.accept(samples.copyOfRange(1000, samples.size), samples.size - 1000)
        // Only whole chunks, in order
        val pcm = ByteBuffer.wrap(utterance.pcm()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        assertEquals(3 * CHUNK, pcm.remaining())
        assertEquals(1500.toShort(), pcm.get(1500))
    }

    @Test
    fun writesSamplesAsTheRecordingIs() {
        val samples = ShortArray(CHUNK) { (it * 7 - 3000).toShort() }
        val utterance = Utterance(floor)
        utterance.accept(samples, samples.size)
        assertArrayEquals(utterance.pcm(), Utterance.pcm(samples))
    }

    @Test
    fun writesAWavHeader() {
        val wav = Utterance.wav(ByteArray(8), 16000)
        assertEquals(52, wav.size)
        assertArrayEquals("RIFF".toByteArray(), wav.copyOfRange(0, 4))
        val header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(44, header.getInt(4))
        assertArrayEquals("WAVEfmt ".toByteArray(), wav.copyOfRange(8, 16))
        assertEquals(1.toShort(), header.getShort(22))
        assertEquals(16000, header.getInt(24))
        assertEquals(32000, header.getInt(28))
        assertEquals(16.toShort(), header.getShort(34))
        assertArrayEquals("data".toByteArray(), wav.copyOfRange(36, 40))
        assertEquals(8, header.getInt(40))
    }
}
