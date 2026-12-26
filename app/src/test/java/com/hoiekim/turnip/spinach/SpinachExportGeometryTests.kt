package com.hoiekim.turnip.spinach

import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import org.junit.Assert.assertEquals
import org.junit.Test

class SpinachExportGeometryTests {
    @Test
    fun testOutputSizeCapsLongEdgeAt1920AndStaysEven() {
        val portrait4K = SpinachExportGeometry.outputSize(CGSize(2160.0, 3840.0))
        assertEquals(CGSize(1080.0, 1920.0), portrait4K)

        val landscape4K = SpinachExportGeometry.outputSize(CGSize(3840.0, 2160.0))
        assertEquals(CGSize(1920.0, 1080.0), landscape4K)
    }

    @Test
    fun testOutputSizeDoesNotUpscaleSmallerSources() {
        val portraitHD = SpinachExportGeometry.outputSize(CGSize(720.0, 1280.0))
        assertEquals(CGSize(720.0, 1280.0), portraitHD)
    }

    @Test
    fun testOutputSizeFallsBackOnDegenerateInput() {
        val fallback = SpinachExportGeometry.outputSize(CGSize.zero)
        assertEquals(SpinachExportGeometry.fallbackSize, fallback)
    }

    @Test
    fun testAspectFitTransformLetterboxesLandscapeIntoPortraitCanvas() {
        val canvas = CGSize(1080.0, 1920.0)
        val transform = SpinachExportGeometry.aspectFitTransform(
            naturalSize = CGSize(1920.0, 1080.0),
            preferredTransform = CGAffineTransform.identity,
            outputSize = canvas,
        )
        val fitted = CGRect(CGPoint.zero, CGSize(1920.0, 1080.0)).applying(transform)
        assertEquals(1080.0, fitted.width, 0.5)
        assertEquals(607.5, fitted.height, 0.5)
        assertEquals(0.0, fitted.minX, 0.5)
        assertEquals(canvas.height / 2.0, fitted.midY, 0.5)
    }

    @Test
    fun testAspectFitTransformUprightsRotatedPortraitTrack() {
        val rotate90 = CGAffineTransform(0.0, 1.0, -1.0, 0.0, 1080.0, 0.0)
        val canvas = CGSize(1080.0, 1920.0)
        val transform = SpinachExportGeometry.aspectFitTransform(
            naturalSize = CGSize(1920.0, 1080.0),
            preferredTransform = rotate90,
            outputSize = canvas,
        )
        val fitted = CGRect(CGPoint.zero, CGSize(1920.0, 1080.0)).applying(transform)
        assertEquals(0.0, fitted.minX, 0.5)
        assertEquals(0.0, fitted.minY, 0.5)
        assertEquals(1080.0, fitted.width, 0.5)
        assertEquals(1920.0, fitted.height, 0.5)
    }
}
