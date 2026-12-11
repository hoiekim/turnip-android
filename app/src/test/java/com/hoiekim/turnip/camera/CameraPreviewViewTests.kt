package com.hoiekim.turnip.camera

import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

/**
 * The camera preview's geometry: where the picture sits in the view, where a pose keypoint lands on it, and when the
 * level reads level. iOS has these from `AVCaptureVideoPreviewLayer`; on Android the preview computes them itself.
 */
class CameraPreviewViewTests {
    private val accuracy = 1e-9

    // Level

    @Test
    fun testTheLevelReadsLevelWithinADegree() {
        assertTrue(CameraPreviewView.isLevel(tiltDegrees = 1.0, wasLevel = false))
        assertTrue(CameraPreviewView.isLevel(tiltDegrees = -0.4, wasLevel = false))
        assertFalse(CameraPreviewView.isLevel(tiltDegrees = 1.2, wasLevel = false))
    }

    /** Once level, it stays so until the tilt passes a degree and a half, so a hand at the threshold can't flicker. */
    @Test
    fun testTheLevelHoldsUntilATiltPassesTheExitThreshold() {
        assertTrue(CameraPreviewView.isLevel(tiltDegrees = 1.2, wasLevel = true))
        assertTrue(CameraPreviewView.isLevel(tiltDegrees = -1.5, wasLevel = true))
        assertFalse(CameraPreviewView.isLevel(tiltDegrees = 1.6, wasLevel = true))
    }

    @Test
    fun testTheMarksFollowTheNearestWayOfHoldingAndTheLineTheHorizon() {
        val tilted = CameraPreviewView.levelAngles(CameraLevel(rollRadians = PI / 2 + 0.1), isLevel = false)
        assertEquals(-PI / 2, tilted.marks, accuracy)
        assertEquals(-(PI / 2 + 0.1), tilted.line, accuracy)

        val level = CameraPreviewView.levelAngles(CameraLevel(rollRadians = PI / 2 + 0.01), isLevel = true)
        assertEquals(-PI / 2, level.line, accuracy)
    }

    // Picture

    @Test
    fun testAQuarterTurnSwapsThePicturesSides() {
        assertEquals(CGSize(1080.0, 1920.0), CameraPreviewView.pictureSize(1920, 1080, rotationDegrees = 90))
        assertEquals(CGSize(1080.0, 1920.0), CameraPreviewView.pictureSize(1920, 1080, rotationDegrees = 270))
        assertEquals(CGSize(1920.0, 1080.0), CameraPreviewView.pictureSize(1920, 1080, rotationDegrees = 180))
    }

    /** The letterbox falls below the picture: it fits across and sits at the top. */
    @Test
    fun testThePictureFitsAcrossPinnedToTheTop() {
        val rect = CameraPreviewView.pictureRect(CGSize(9.0, 16.0), CGSize(360.0, 800.0))
        assertEquals(CGRect(0.0, 0.0, 360.0, 640.0), rect)
    }

    @Test
    fun testAPictureNarrowerThanTheViewIsCentredAcross() {
        val rect = CameraPreviewView.pictureRect(CGSize(9.0, 16.0), CGSize(400.0, 640.0))
        assertEquals(CGRect(20.0, 0.0, 360.0, 640.0), rect)
    }

    @Test
    fun testNoPictureShapeIsNoRect() {
        assertNull(CameraPreviewView.pictureRect(CGSize(0.0, 0.0), CGSize(360.0, 800.0)))
        assertNull(CameraPreviewView.pictureRect(CGSize(9.0, 16.0), CGSize(0.0, 800.0)))
    }

    // Keypoints

    /** A sensor turned a quarter clockwise: its top-left corner shows at the picture's top-right. */
    @Test
    fun testAKeypointIsTurnedUprightOntoThePicture() {
        val picture = CGRect(20.0, 0.0, 360.0, 640.0)
        val point = CameraPreviewView.viewPoint(0f, 0f, rotationDegrees = 90, isMirrored = false, picture = picture)
        assertEquals(CGPoint(380.0, 0.0), point)
    }

    @Test
    fun testTheFrontCameraMirrorsKeypointsAcross() {
        val picture = CGRect(0.0, 0.0, 360.0, 640.0)
        val point = CameraPreviewView.viewPoint(0f, 0f, rotationDegrees = 90, isMirrored = true, picture = picture)
        assertEquals(CGPoint(0.0, 0.0), point)
    }

    @Test
    fun testTheGridCutsThePictureIntoThirds() {
        val lines = CameraPreviewView.gridLines(CGRect(0.0, 30.0, 300.0, 600.0))
        assertEquals(4, lines.size)
        assertEquals(CameraPreviewView.Line(CGPoint(100.0, 30.0), CGPoint(100.0, 630.0)), lines[0])
        assertEquals(CameraPreviewView.Line(CGPoint(0.0, 230.0), CGPoint(300.0, 230.0)), lines[1])
        assertEquals(CameraPreviewView.Line(CGPoint(200.0, 30.0), CGPoint(200.0, 630.0)), lines[2])
        assertEquals(CameraPreviewView.Line(CGPoint(0.0, 430.0), CGPoint(300.0, 430.0)), lines[3])
    }
}
