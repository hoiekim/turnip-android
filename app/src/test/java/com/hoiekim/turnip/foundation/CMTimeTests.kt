package com.hoiekim.turnip.foundation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CMTimeTests {
    @Test
    fun secondsRoundToTheNearestTick() {
        assertEquals(CMTime(1001, 30000), CMTime.of(1001.0 / 30000.0, 30000))
        assertEquals(0.5, CMTime.of(0.5, 600).seconds, 0.0)
    }

    @Test
    fun equalityIsByInstantAcrossTimescales() {
        assertEquals(CMTime(1, 2), CMTime(300, 600))
        assertTrue(CMTime(1, 30) < CMTime(1001, 30000))
    }

    @Test
    fun arithmeticStaysExactOnACommonTimescale() {
        val frame = CMTime(1001, 30000)
        assertEquals(CMTime(3003, 30000), frame * 3)
        val sum = CMTime(1, 30) + CMTime(1, 25)
        assertEquals(11.0 / 150.0, sum.seconds, 1e-15)
    }

    @Test
    fun rangeIsHalfOpen() {
        val range = CMTimeRange(CMTime(1, 1), CMTime(2, 1))
        assertTrue(range.containsTime(CMTime(1, 1)))
        assertTrue(!range.containsTime(CMTime(3, 1)))
        assertEquals(CMTime(3, 1), range.end)
    }

    @Test
    fun microsecondsRoundHalfAwayFromZero() {
        assertEquals(33367L, CMTime(1001, 30000).microseconds)
        assertEquals(-33367L, CMTime(-1001, 30000).microseconds)
    }
}
