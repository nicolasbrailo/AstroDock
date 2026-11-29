package com.nicobrailo.astrodock.wakeword

import com.nicobrailo.astrodock.wakeword.SpeechStream.Companion.CONTEXT
import com.nicobrailo.astrodock.wakeword.SpeechStream.Companion.FRAME
import com.nicobrailo.astrodock.wakeword.WakeWordDetector.Companion.CHUNK
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechStreamTest {
    // Hands back the probabilities it is given, frame by frame, and keeps
    // what it was asked
    class FakeModel(private val probabilities: (Int) -> Float = { 0f }) : SpeechStream.Model {
        val inputs = mutableListOf<FloatArray>()
        var resets = 0

        override fun probability(input: FloatArray): Float {
            inputs += input
            return probabilities(inputs.size - 1)
        }

        override fun reset() {
            resets++
        }

        companion object {
            // The chunk a frame counts for: the one it ends in
            fun chunkOf(frame: Int) = ((frame + 1) * FRAME - 1) / CHUNK
        }
    }

    private fun chunk(value: Int) = ShortArray(CHUNK) { value.toShort() }

    @Test
    fun cutsChunksIntoFramesWithTheSoundBefore() {
        val model = FakeModel()
        val stream = SpeechStream(model)
        assertEquals(1, model.resets)
        stream.chunk(chunk(16384))
        stream.chunk(chunk(-16384))
        // 2560 samples make five frames, whatever the chunks
        assertEquals(5, model.inputs.size)
        assertTrue(model.inputs.all { it.size == CONTEXT + FRAME })
        // Silence before the first, scaled samples after
        assertArrayEquals(FloatArray(CONTEXT), model.inputs[0].copyOf(CONTEXT), 0f)
        assertEquals(0.5f, model.inputs[0][CONTEXT], 0f)
        // Each frame's context is the end of the one before
        assertArrayEquals(model.inputs[1].copyOfRange(FRAME, FRAME + CONTEXT), model.inputs[2].copyOf(CONTEXT), 0f)
        // The third frame straddles the two chunks
        assertEquals(0.5f, model.inputs[2][CONTEXT], 0f)
        assertEquals(-0.5f, model.inputs[2][CONTEXT + FRAME - 1], 0f)
    }

    @Test
    fun aChunkIsSpeechIfAnyOfItsFramesIs() {
        // Only the second frame of the first chunk
        val stream = SpeechStream(FakeModel { if (it == 1) 0.9f else 0.1f })
        assertTrue(stream.chunk(chunk(0)))
        assertEquals(0.9f, stream.lastProbability, 0f)
        assertFalse(stream.chunk(chunk(0)))
    }

    @Test
    fun carriesSpeechOnDownToTheLowerThreshold() {
        val levels = listOf(0.4f, 0.6f, 0.4f, 0.3f)
        // Every frame of a chunk the same
        val stream = SpeechStream(FakeModel { levels[minOf(FakeModel.chunkOf(it), levels.size - 1)] })
        val heard = levels.map { stream.chunk(chunk(0)) }
        // Not yet at 0.4, then speech, still speech at 0.4, over at 0.3
        assertEquals(listOf(false, true, true, false), heard)
    }
}
