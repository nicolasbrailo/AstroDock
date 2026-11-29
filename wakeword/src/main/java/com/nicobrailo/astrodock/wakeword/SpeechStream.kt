package com.nicobrailo.astrodock.wakeword

// Whether the microphone hears speech, chunk by chunk, from a voice activity
// detector (Model, which is Silero VAD on the device, see SileroVad). It
// tells a voice from typing, clatter or music, which a level can't: measured
// on a Portal+ recording (2026-11-29), a command scored 0.99 to 1.00, and the
// -27 dBFS noise after it, as loud as the voice, no more than 0.32.
//
// Silero takes FRAME samples at a time with the CONTEXT before them, and
// keeps its own state from one frame to the next, so the stream is fed
// chunks in order: the wake word detector feeds it until it hears the
// phrase, and the recording after it from then on. The detector skips it
// while the room is quiet, and resets it when the sound comes back. A chunk
// (80ms) holds two or three frames, and counts as speech if any of them
// does. The thresholds are Silero's own: a chunk starts speech at THRESHOLD, and once
// it has started, carries it on down to THRESHOLD_OFF, so a voice dipping
// for a moment isn't taken for its end.
//
// Used on the microphone's thread.
class SpeechStream(private val model: Model) {
    interface Model {
        // The probability that a frame is speech, given CONTEXT + FRAME
        // samples as floats from -1 to 1, the frame last
        fun probability(input: FloatArray): Float
        // Forget the frames before, as for a stream that starts again
        fun reset()
    }

    private val input = FloatArray(CONTEXT + FRAME)
    private var filled = 0
    private var speaking = false

    // The highest probability in the last chunk, for the log and the screen
    var lastProbability = 0f
        private set

    init {
        model.reset()
    }

    // Starts again, as for sound that doesn't follow on from what came before
    fun reset() {
        input.fill(0f)
        filled = 0
        speaking = false
        lastProbability = 0f
        model.reset()
    }

    // Whether this chunk is speech
    fun chunk(samples: ShortArray, count: Int = samples.size): Boolean {
        var best = 0f
        for (i in 0 until count) {
            input[CONTEXT + filled++] = samples[i] / 32768f
            if (filled == FRAME) {
                best = maxOf(best, model.probability(input.copyOf()))
                // The end of this frame is the next one's context
                System.arraycopy(input, FRAME, input, 0, CONTEXT)
                filled = 0
            }
        }
        lastProbability = best
        speaking = best >= if (speaking) THRESHOLD_OFF else THRESHOLD
        return speaking
    }

    companion object {
        // 32ms at 16 kHz, and the 4ms before it: Silero v5 and later's
        const val FRAME = 512
        const val CONTEXT = 64
        const val THRESHOLD = 0.5f
        const val THRESHOLD_OFF = 0.35f
    }
}
