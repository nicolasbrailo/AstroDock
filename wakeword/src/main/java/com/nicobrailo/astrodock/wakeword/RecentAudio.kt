package com.nicobrailo.astrodock.wakeword

// The last `capacity` samples heard, oldest first, kept so that what made the
// wake word detector fire can be sent along with what was said after it: the
// recording only starts once the phrase has been heard, and without this a
// false alarm can't be told from a real one, or the threshold tuned.
//
// Used on the microphone's thread.
class RecentAudio(private val capacity: Int) {
    private val ring = ShortArray(capacity)
    // Where the next sample goes, and how many there are
    private var next = 0
    private var size = 0

    fun add(samples: ShortArray, count: Int) {
        // Only the last capacity of them can stay
        val from = maxOf(0, count - capacity)
        for (i in from until count) {
            ring[next] = samples[i]
            next = (next + 1) % capacity
        }
        size = minOf(capacity, size + count - from)
    }

    fun snapshot(): ShortArray {
        val start = (next - size + capacity) % capacity
        return ShortArray(size) { ring[(start + it) % capacity] }
    }

    fun clear() {
        next = 0
        size = 0
    }
}
