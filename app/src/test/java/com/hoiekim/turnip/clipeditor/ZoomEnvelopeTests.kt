package com.hoiekim.turnip.clipeditor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln

/**
 * Auto follow's zoom envelope: the room the athlete needs, reached for ahead, held through small changes, and eased,
 * closing in slower than it opens.
 */
class ZoomEnvelopeTests {
    private val envelope = ZoomEnvelope()
    private val times = (0 until 80).map { it.toDouble() / 10 }

    @Test
    fun testASteadyNeedHoldsOneWidth() {
        val widths = envelope.widths(times = times, needs = times.map { 400.0 })

        assertEquals(times.size, widths.size)
        for (width in widths) assertEquals(400.0, width, 1e-6)
        assertEquals(0, envelope.zoomCount(times = times, needs = times.map { 400.0 }))
    }

    /** Changes smaller than the dead zone are ignored. */
    @Test
    fun testSmallChangesAreIgnored() {
        val needs: List<Double?> = times.indices.map { if (it % 2 == 0) 400.0 else 440.0 }

        assertEquals(0, envelope.zoomCount(times = times, needs = needs))
        val widths = envelope.widths(times = times, needs = needs)
        assertEquals(widths.minOrNull() ?: 0.0, widths.maxOrNull() ?: 0.0, 1e-6)
    }

    /** A reach for room widens the crop before it, takes it all at its height, and lets go more slowly than it came. */
    @Test
    fun testAReachWidensTheCropAheadOfIt() {
        val needs: List<Double?> = times.map { if (it >= 3 && it < 3.3) 600.0 else 400.0 }

        val widths = envelope.widths(times = times, needs = needs)

        assertEquals(2, envelope.zoomCount(times = times, needs = needs))
        assertTrue("widening half a second ahead", widths[25] > 440)
        assertEquals(600.0, widths.maxOrNull() ?: 0.0, 60.0)
        val peak = widths.indexOf(widths.maxOrNull() ?: 0.0).takeIf { it >= 0 } ?: 0
        assertTrue(peak > 25)
    }

    /** The crop closes in at most half as fast as it opens out (to within the overlap of the two eases' tails). */
    @Test
    fun testAZoomInIsAtMostHalfAsFastAsAZoomOut() {
        val needs: List<Double?> = times.map { if (it >= 1.5 && it < 5) 600.0 else 400.0 }
        val fine = strideThrough(0.0, 7.9, 0.01)
        val widths = envelope.widths(times = times, needs = needs)
        assertEquals(times.size, widths.size)
        // The envelope's shape between samples, from the same steps on a finer grid.
        val fineNeeds: List<Double?> = fine.map { if (it >= 1.5 && it < 5) 600.0 else 400.0 }
        val fineWidths = envelope.widths(times = fine, needs = fineNeeds)
        val rates = fineWidths.zipWithNext { a, b -> ln(b / a) / 0.01 }

        val opening = rates.maxOrNull() ?: 0.0
        val closing = -(rates.minOrNull() ?: 0.0)
        assertTrue(opening > 0)
        assertTrue(closing <= opening * 0.5 * 1.01)
        assertTrue("and closes in", closing > opening * 0.4)
    }

    /** A sample that located nothing takes its neighbours' room; with nothing located there is no envelope. */
    @Test
    fun testUnlocatedSamplesTakeTheirNeighbours() {
        val needs: MutableList<Double?> = times.map { 500.0 }.toMutableList()
        needs[10] = null
        needs[0] = null

        val widths = envelope.widths(times = times, needs = needs)

        assertEquals(500.0, widths[10], 1e-6)
        assertEquals(500.0, widths[0], 1e-6)
        assertTrue(envelope.widths(times = times, needs = times.map { null }).isEmpty())
    }
}
