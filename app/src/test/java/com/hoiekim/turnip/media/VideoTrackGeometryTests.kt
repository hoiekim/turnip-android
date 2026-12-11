package com.hoiekim.turnip.media

import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.pose.PendingStubRule
import com.hoiekim.turnip.trickdetection.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import kotlin.math.PI

class VideoTrackGeometryTests {
    /** `NormalizedRect.denormalized` is the trickdetection part's; the crop-rect cases wait for it. */
    @get:Rule
    val pendingStubs = PendingStubRule()

    /**
     * Landscape-encoded portrait video, encoded (0,0) at the displayed top-right — the discriminating case for every
     * mapping here, since identity can't tell encoded space from displayed space.
     */
    private val rotate90 = CGAffineTransform(a = 0.0, b = 1.0, c = -1.0, d = 0.0, tx = 1080.0, ty = 0.0)
    private val landscape = CGSize(1920.0, 1080.0)

    @Test
    fun testDisplayedSizeAppliesPreferredTransform() {
        assertEquals(
            CGSize(1080.0, 1920.0),
            VideoTrackGeometry(naturalSize = landscape, preferredTransform = rotate90).displayedSize,
        )
        assertEquals(
            landscape,
            VideoTrackGeometry(naturalSize = landscape, preferredTransform = CGAffineTransform.identity).displayedSize,
        )
    }

    @Test
    fun testUprightTransformLandsAnOffOriginRotationAtTheOrigin() {
        // A bare rotation about the origin (no normalizing translation) puts the content at negative x; the upright
        // transform must bring it back to [0, displayedSize].
        val bareRotation = CGAffineTransform.rotation(PI / 2)
        val geometry = VideoTrackGeometry(naturalSize = landscape, preferredTransform = bareRotation)

        val upright = CGRect(CGPoint.zero, landscape).applying(geometry.uprightTransform)

        assertEquals(0.0, upright.minX, 0.001)
        assertEquals(0.0, upright.minY, 0.001)
        assertEquals(1080.0, upright.width, 0.001)
        assertEquals(1920.0, upright.height, 0.001)
    }

    @Test
    fun testDisplayedCropRectWithIdentityTransformIsUnchanged() {
        // Fractions chosen exactly representable in Float so the assertion is exact — the point here is the space
        // mapping, not float dust.
        val crop = NormalizedRect(minX = 0.25f, maxX = 0.75f, minY = 0.5f, maxY = 0.75f)
        val geometry = VideoTrackGeometry(
            naturalSize = CGSize(200.0, 100.0),
            preferredTransform = CGAffineTransform.identity,
        )

        assertEquals(CGRect(50.0, 50.0, 100.0, 25.0), geometry.displayedCropRect(crop))
    }

    @Test
    fun testDisplayedCropRectMapsARotatedTrackIntoDisplayedSpace() {
        val geometry = VideoTrackGeometry(naturalSize = landscape, preferredTransform = rotate90)

        assertEquals(
            CGRect(0.0, 0.0, 1080.0, 1920.0),
            geometry.displayedCropRect(NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f)),
        )
    }

    @Test
    fun testDisplayedCropRectUsesTheDisplayedSizeForPartialRects() {
        // A partial rect discriminates the encoded-vs-displayed denormalization: denormalizing in the encoded size and
        // then mapping through the transform would land this display-normalized rect at (0, 480, 1080, 960) instead
        // of (270, 0, 540, 1920).
        val geometry = VideoTrackGeometry(naturalSize = landscape, preferredTransform = rotate90)

        assertEquals(
            CGRect(270.0, 0.0, 540.0, 1920.0),
            geometry.displayedCropRect(NormalizedRect(minX = 0.25f, maxX = 0.75f, minY = 0f, maxY = 1f)),
        )
    }

    @Test
    fun testDisplayedCropRectReturnsNilForDegenerateInputs() {
        assertNull(
            VideoTrackGeometry(naturalSize = CGSize.zero, preferredTransform = CGAffineTransform.identity)
                .displayedCropRect(NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f)),
        )

        assertNull(
            VideoTrackGeometry(naturalSize = CGSize(100.0, 100.0), preferredTransform = CGAffineTransform.identity)
                .displayedCropRect(NormalizedRect(minX = 0.5f, maxX = 0.5f, minY = 0f, maxY = 1f)),
        )
    }
}
