package com.nicobrailo.astrodock.wakeword

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

// What is said after the wake word: recorded from the moment it is heard
// until the speaker stops, judged by the level of each chunk:
// - speech is a chunk SPEECH_DB over the room's noise floor (the detector's
//   Quiet), and, once somebody has spoken, no more than BELOW_PEAK_DB under
//   the loudest chunk so far. The speaker is near and loud; what goes on
//   around them (typing, a TV, children in the distance) is well under their
//   voice, but often well over the floor too, which follows the quietest
//   moments down. Measured on a Portal+, 2026-11-29: a command at -22 to -35
//   dBFS, then a room at -45 to -70 with spikes, which the floor alone took
//   for speech until the recording ran out at 8s; this ends it at 2.1s.
// - and what the voice activity detector (speech) says is speech, when there
//   is one: the level can't tell a voice from typing or clatter as loud as
//   it, which it can (see SpeechStream), so with both, the level keeps out
//   the voices around the speaker, and the detector the noise. The stream is
//   the wake word detector's, which it was fed up to now, so it carries on
//   from the sound before.
// - it ends once END_QUIET_CHUNKS of the last END_WINDOW_CHUNKS were not
//   speech, after there was some: a spike in a pause doesn't start the pause
//   again, as it did when the quiet had to be unbroken;
// - or after NO_SPEECH_CHUNKS if nobody says anything;
// - or at MAX_CHUNKS whatever happens, since a noisy room may never be quiet.
// The IGNORED_CHUNKS from when the chime starts are the chime, which is
// recorded but is neither speech nor silence. That is the start, unless the
// chime waits for zmw_homeboard to confirm the phrase (chimeAtStart false,
// then chimeStarted()): what is said meanwhile counts as usual.
//
// Used on the microphone's thread.
class Utterance(
    private val floorDb: Double,
    private val speech: SpeechStream? = null,
    chimeAtStart: Boolean = true,
) {
    enum class End { SILENCE, NOTHING_SAID, TOO_LONG }

    private val audio = ByteArrayOutputStream()
    private val chunk = ShortArray(WakeWordDetector.CHUNK)
    private var filled = 0
    private var chunks = 0
    // The chunks that are the chime: after ignoreFrom, up to ignoreUntil
    private var ignoreFrom = 0
    private var ignoreUntil = if (chimeAtStart) IGNORED_CHUNKS else 0

    // The loudest speech so far, null before any
    private var peakDb: Double? = null
    // Whether each of the last END_WINDOW_CHUNKS was speech, oldest first
    private val recent = ArrayDeque<Boolean>()

    // Why it ended, null while it hasn't
    var end: End? = null
        private set

    // Feeds samples, of any number; returns true once it has ended. Samples
    // after the end are not kept.
    fun accept(samples: ShortArray, count: Int): Boolean {
        var i = 0
        while (i < count && end == null) {
            val n = minOf(count - i, WakeWordDetector.CHUNK - filled)
            System.arraycopy(samples, i, chunk, filled, n)
            filled += n
            i += n
            if (filled == WakeWordDetector.CHUNK) {
                filled = 0
                onChunk()
            }
        }
        return end != null
    }

    private fun onChunk() {
        val bytes = ByteBuffer.allocate(chunk.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        var sumSquares = 0.0
        for (sample in chunk) {
            bytes.putShort(sample)
            sumSquares += sample.toDouble() * sample
        }
        audio.write(bytes.array())
        chunks++

        // Every chunk, the chime's too, since the stream must be fed in order
        val voice = speech?.chunk(chunk) ?: true
        if (chunks <= ignoreFrom || chunks > ignoreUntil) {
            val db = MicReader.dbfs(sumSquares, chunk.size)
            val peak = peakDb
            val threshold = if (peak == null) floorDb + SPEECH_DB else maxOf(floorDb + SPEECH_DB, peak - BELOW_PEAK_DB)
            val spoken = voice && db > threshold
            if (spoken) peakDb = if (peak == null) db else maxOf(peak, db)
            if (peakDb != null) {
                recent.addLast(spoken)
                if (recent.size > END_WINDOW_CHUNKS) recent.removeFirst()
            }
        }
        val spoke = peakDb != null
        end = when {
            spoke && recent.size == END_WINDOW_CHUNKS && recent.count { !it } >= END_QUIET_CHUNKS -> End.SILENCE
            !spoke && chunks >= NO_SPEECH_CHUNKS -> End.NOTHING_SAID
            chunks >= MAX_CHUNKS -> End.TOO_LONG
            else -> null
        }
    }

    // The chime starts now: the next IGNORED_CHUNKS are it
    fun chimeStarted() {
        ignoreFrom = chunks
        ignoreUntil = chunks + IGNORED_CHUNKS
    }

    val durationMillis: Long get() = chunks * 1000L * WakeWordDetector.CHUNK / WakeWordDetector.SAMPLE_RATE

    // 16 bit mono PCM, little endian, at SAMPLE_RATE
    fun pcm(): ByteArray = audio.toByteArray()

    companion object {
        const val SPEECH_DB = 10.0
        const val BELOW_PEAK_DB = 20.0
        // Most of 0.8s, a pause that ends a sentence rather than one within it
        const val END_WINDOW_CHUNKS = 10
        const val END_QUIET_CHUNKS = 8
        // 3s to start talking
        const val NO_SPEECH_CHUNKS = 38
        // 8s
        const val MAX_CHUNKS = 100
        // The chime, 0.7s
        const val IGNORED_CHUNKS = 9

        // Samples as 16 bit PCM, little endian, as pcm() gives them
        fun pcm(samples: ShortArray): ByteArray {
            val bytes = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (sample in samples) bytes.putShort(sample)
            return bytes.array()
        }

        // A WAV file of 16 bit mono PCM
        fun wav(pcm: ByteArray, sampleRate: Int): ByteArray {
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
            header.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
                .putInt(sampleRate).putInt(sampleRate * 2).putShort(2).putShort(16)
            header.put("data".toByteArray()).putInt(pcm.size)
            return header.array() + pcm
        }
    }
}
