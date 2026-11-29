package com.nicobrailo.astrodock.wakeword

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class RecentAudioTest {
    private fun samples(from: Int, count: Int) = ShortArray(count) { (from + it).toShort() }

    @Test
    fun keepsEverythingUntilFull() {
        val recent = RecentAudio(10)
        recent.add(samples(0, 4), 4)
        recent.add(samples(4, 3), 3)
        assertArrayEquals(samples(0, 7), recent.snapshot())
    }

    @Test
    fun keepsTheLastOnesOldestFirst() {
        val recent = RecentAudio(10)
        recent.add(samples(0, 7), 7)
        recent.add(samples(7, 6), 6)
        assertArrayEquals(samples(3, 10), recent.snapshot())
    }

    @Test
    fun takesAReadLongerThanItHolds() {
        val recent = RecentAudio(10)
        recent.add(samples(0, 3), 3)
        // Only part of the buffer is valid, as MicReader's reads are
        val read = samples(3, 30)
        recent.add(read, 25)
        assertArrayEquals(samples(18, 10), recent.snapshot())
    }

    @Test
    fun startsAgainWhenCleared() {
        val recent = RecentAudio(10)
        recent.add(samples(0, 7), 7)
        recent.clear()
        recent.add(samples(100, 2), 2)
        assertArrayEquals(samples(100, 2), recent.snapshot())
    }
}
