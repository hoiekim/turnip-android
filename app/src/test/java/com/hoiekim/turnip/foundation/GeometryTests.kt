package com.hoiekim.turnip.foundation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class GeometryTests {
    @Test
    fun rectStandardizesANegativeSize() {
        val rect = CGRect(10.0, 20.0, -4.0, -6.0)
        assertEquals(6.0, rect.minX, 0.0)
        assertEquals(14.0, rect.minY, 0.0)
        assertEquals(4.0, rect.width, 0.0)
        assertEquals(CGRect(6.0, 14.0, 4.0, 6.0), rect.standardized)
    }

    @Test
    fun unionAndIntersectionTreatNullAsCoreGraphicsDoes() {
        val a = CGRect(0.0, 0.0, 10.0, 10.0)
        val b = CGRect(5.0, 5.0, 10.0, 10.0)
        assertEquals(CGRect(0.0, 0.0, 15.0, 15.0), a.union(b))
        assertEquals(CGRect(5.0, 5.0, 5.0, 5.0), a.intersection(b))
        assertEquals(a, CGRect.nullRect.union(a))
        assertTrue(a.intersection(CGRect(20.0, 20.0, 1.0, 1.0)).isNull)
    }

    @Test
    fun containsExcludesTheMaxEdges() {
        val rect = CGRect(0.0, 0.0, 10.0, 10.0)
        assertTrue(rect.contains(CGPoint(0.0, 0.0)))
        assertFalse(rect.contains(CGPoint(10.0, 5.0)))
    }

    @Test
    fun concatenatingAppliesTheReceiverFirst() {
        val t = CGAffineTransform.translation(10.0, 0.0).concatenating(CGAffineTransform.scale(2.0, 2.0))
        val p = CGPoint(1.0, 1.0).applying(t)
        assertEquals(22.0, p.x, 1e-12)
        assertEquals(2.0, p.y, 1e-12)
    }

    @Test
    fun rotationTurnsXTowardY() {
        val p = CGPoint(1.0, 0.0).applying(CGAffineTransform.rotation(PI / 2))
        assertEquals(0.0, p.x, 1e-12)
        assertEquals(1.0, p.y, 1e-12)
    }

    @Test
    fun invertedUndoesATransform() {
        val t = CGAffineTransform.rotation(0.3).concatenating(CGAffineTransform.translation(4.0, -2.0))
            .concatenating(CGAffineTransform.scale(1.5, 0.5))
        val p = CGPoint(3.0, 7.0)
        val back = p.applying(t).applying(t.inverted())
        assertEquals(p.x, back.x, 1e-9)
        assertEquals(p.y, back.y, 1e-9)
    }

    @Test
    fun rectApplyingIsTheBoundingBoxOfItsCorners() {
        val rect = CGRect(0.0, 0.0, 2.0, 1.0).applying(CGAffineTransform.rotation(PI / 2))
        assertEquals(-1.0, rect.minX, 1e-12)
        assertEquals(1.0, rect.width, 1e-12)
        assertEquals(2.0, rect.height, 1e-12)
    }
}
