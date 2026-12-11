package com.hoiekim.turnip.app

import androidx.compose.runtime.Composable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.UUID

/**
 * Which of the Profile's pushed screens has its top controls drawn down the vertical bar ([VerticalBarSlot]), as
 * screens appear and disappear in the orders a navigation stack tells them in.
 */
class VerticalBarSlotTests {
    private val lower = UUID.randomUUID()
    private val upper = UUID.randomUUID()
    private val controls: @Composable () -> Unit = {}

    @Test
    fun testNothingShowsBeforeAScreenAppears() {
        val slot = VerticalBarSlot()
        assertNull(slot.owner)
        assertNull(slot.controls)
    }

    /** A push that tells the arriving screen first. */
    @Test
    fun testAPushedScreenKeepsTheColumnWhenTheOneUnderItDisappearsAfter() {
        val slot = VerticalBarSlot()
        slot.show(controls, lower)
        slot.show(controls, upper)
        slot.clear(lower)
        assertEquals(upper, slot.owner)
        assertNotNull(slot.controls)
    }

    /** A push that tells the leaving screen first. */
    @Test
    fun testAPushedScreenTakesTheColumnAfterTheOneUnderItDisappears() {
        val slot = VerticalBarSlot()
        slot.show(controls, lower)
        slot.clear(lower)
        slot.show(controls, upper)
        assertEquals(upper, slot.owner)
    }

    /**
     * A cancelled swipe back: the screen underneath appears, then disappears again, and the top screen, which never
     * disappeared, is told nothing.
     */
    @Test
    fun testACancelledSwipeBackHandsTheColumnBack() {
        val slot = VerticalBarSlot()
        slot.show(controls, upper)
        slot.show(controls, lower)
        slot.clear(lower)
        assertEquals(upper, slot.owner)
        assertNotNull(slot.controls)
    }

    @Test
    fun testTheLastScreenDisappearingEmptiesTheColumn() {
        val slot = VerticalBarSlot()
        slot.show(controls, upper)
        slot.clear(upper)
        assertNull(slot.owner)
        assertNull(slot.controls)
    }

    /** A screen under another changes what it shows: the column keeps the top screen's. */
    @Test
    fun testAScreenUnderAnotherCantTakeTheColumnBack() {
        val slot = VerticalBarSlot()
        slot.show(controls, lower)
        slot.show(controls, upper)
        slot.update(controls, lower)
        assertEquals(upper, slot.owner)
    }

    /** A screen that never appeared, or already disappeared, changes nothing. */
    @Test
    fun testAScreenNotUpChangesNothing() {
        val slot = VerticalBarSlot()
        slot.show(controls, upper)
        slot.update(controls, lower)
        slot.clear(lower)
        assertEquals(upper, slot.owner)
        assertNotNull(slot.controls)
    }
}
