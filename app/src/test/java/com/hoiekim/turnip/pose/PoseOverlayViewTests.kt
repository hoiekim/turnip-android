package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PoseOverlayViewTests {
    @Test
    fun testOverlayPointScalesNormalizedKeypointsWithoutClamping() {
        val inside = PoseKeypoint(name = "nose", y = 0.25f, x = 0.5f, confidence = 0.9f)
        val padded = PoseKeypoint(name = "left_ankle", y = 1.2f, x = -0.1f, confidence = 0.9f)
        val size = CGSize(200.0, 100.0)

        assertEquals(CGPoint(100.0, 25.0), PoseOverlayView.point(inside, size))
        assertEquals(-20.0, PoseOverlayView.point(padded, size).x, 0.001)
        assertEquals(120.0, PoseOverlayView.point(padded, size).y, 0.001)
    }

    @Test
    fun testSkeletonEdgesOnlyNameRealKeypoints() {
        val names = PoseKeypoint.names.toSet()
        for (edge in PoseOverlayView.edges) {
            assertTrue("${edge.first} is not a MoveNet keypoint", names.contains(edge.first))
            assertTrue("${edge.second} is not a MoveNet keypoint", names.contains(edge.second))
        }
    }
}
