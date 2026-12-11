package com.hoiekim.turnip.media

import com.hoiekim.turnip.foundation.CGSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cbrt

class ScrubCalculatorTests {
    private val epsilon = 1e-9

    // Basic normalization

    @Test
    fun testHalfScreenRightIsHalfTheTimeline() {
        val result = ScrubCalculator.calculate(
            translation = CGSize(500.0, 0.0),
            viewportSize = CGSize(1000.0, 800.0),
        )
        assertEquals(1.0, result.timelineDelta, epsilon)
    }

    @Test
    fun testOneScreenRightIsTheWholeTimeline() {
        val result = ScrubCalculator.calculate(
            translation = CGSize(1000.0, 0.0),
            viewportSize = CGSize(1000.0, 800.0),
        )
        assertEquals(2.0, result.timelineDelta, epsilon)
    }

    @Test
    fun testTwoScreensRightClampsToTheWholeTimeline() {
        val result = ScrubCalculator.calculate(
            translation = CGSize(2000.0, 0.0),
            viewportSize = CGSize(1000.0, 800.0),
        )
        assertEquals(2.0, result.timelineDelta, epsilon)
    }

    @Test
    fun testAZeroWidthViewportProducesNoMovement() {
        val result = ScrubCalculator.calculate(
            translation = CGSize(500.0, 0.0),
            viewportSize = CGSize.zero,
        )
        assertEquals(0.0, result.timelineDelta, epsilon)
    }

    // Left/right symmetry

    @Test
    fun testHorizontalDirectionIsSymmetric() {
        val right = ScrubCalculator.calculate(
            translation = CGSize(500.0, 0.0),
            viewportSize = CGSize(1000.0, 800.0),
        )
        val left = ScrubCalculator.calculate(
            translation = CGSize(-500.0, 0.0),
            viewportSize = CGSize(1000.0, 800.0),
        )
        assertEquals(-left.timelineDelta, right.timelineDelta, epsilon)
    }

    // Vertical sensitivity

    @Test
    fun testDownwardDragDoesNotAffectSensitivity() {
        val horizontalOnly = ScrubCalculator.calculate(
            translation = CGSize(500.0, 0.0),
            viewportSize = CGSize(1000.0, 800.0),
        )
        val downward = ScrubCalculator.calculate(
            translation = CGSize(500.0, 300.0),
            viewportSize = CGSize(1000.0, 800.0),
        )
        assertEquals(downward.timelineDelta, horizontalOnly.timelineDelta, epsilon)
    }

    @Test
    fun testUpwardMovementReducesSensitivity() {
        val low = ScrubCalculator.calculate(
            translation = CGSize(500.0, -100.0),
            viewportSize = CGSize(1000.0, 800.0),
        )
        val high = ScrubCalculator.calculate(
            translation = CGSize(500.0, -1000.0),
            viewportSize = CGSize(1000.0, 800.0),
        )
        assertTrue(low.timelineDelta > high.timelineDelta)
    }

    // Range

    @Test
    fun testMagnitudeNeverExceedsTheClampedRange() {
        val result = ScrubCalculator.calculate(
            translation = CGSize(10_000.0, 0.0),
            viewportSize = CGSize(1000.0, 800.0),
        )
        assertEquals(2.0, result.timelineDelta, epsilon)
    }

    // No vertical movement: t = x, unbounded by t = 2

    @Test
    fun testCalculateNormalizedIsDirectlyProportionalBelowTheTrack() {
        assertEquals(0.25, ScrubCalculator.calculateNormalized(horizontal = 0.25, vertical = 0.0), epsilon)
        assertEquals(1.5, ScrubCalculator.calculateNormalized(horizontal = 1.5, vertical = 0.0), epsilon)
        assertEquals(2.0, ScrubCalculator.calculateNormalized(horizontal = 2.0, vertical = 0.0), epsilon)
    }

    // Mathematical line tests
    //
    // The design doc's diagram defines, for the upward branch, lines of constant t:
    //   y³ = ((2 - t) / t) * x - (2 - t)
    // Each line only enters the upward branch (y > 0) where x > t; points are chosen there.

    @Test
    fun testPointsOnTheConstantTLinesReturnThatT() {
        for (eighths in 1..7) {
            val expectedT = eighths.toDouble() / 8
            val slope = (2 - expectedT) / expectedT
            val intercept = -(2 - expectedT)
            // Swift's `stride(from:through:by:)`: x = start + i * step while x <= 2.
            val start = expectedT + 0.05
            var index = 0
            while (true) {
                val x = start + index * 0.2
                if (x > 2.0) break
                index += 1
                val yCubed = slope * x + intercept
                if (!(yCubed > 0)) continue
                val y = cbrt(yCubed)
                val calculated = ScrubCalculator.calculateNormalized(horizontal = x, vertical = y)
                assertEquals("x=$x y=$y expected t=$expectedT got $calculated", expectedT, calculated, 1e-6)
            }
        }
    }

    /**
     * `t = 2` is the `y = 0` line's other root, which belongs to the `y <= 0` rule rather than the upward branch — so
     * it's exercised as the limit of the upward branch as `y` approaches zero, at the one point (`x = 2`) where that
     * branch's smaller root equals `2` in the limit.
     */
    @Test
    fun testTEqualsTwoIsTheLimitOfTheUpwardBranchAsYApproachesZero() {
        val calculated = ScrubCalculator.calculateNormalized(horizontal = 2.0, vertical = 1e-9)
        assertEquals(2.0, calculated, 1e-4)
    }

    // The x > 2 discontinuity at y = 0 is intentional

    @Test
    fun testXGreaterThanTwoAtYZeroUsesXDirectly() {
        assertEquals(2.5, ScrubCalculator.calculateNormalized(horizontal = 2.5, vertical = 0.0), epsilon)
    }

    @Test
    fun testXGreaterThanTwoJustAboveYZeroDropsTowardTwo() {
        val calculated = ScrubCalculator.calculateNormalized(horizontal = 2.5, vertical = 1e-6)
        assertEquals(2.0, calculated, 1e-3)
    }
}
