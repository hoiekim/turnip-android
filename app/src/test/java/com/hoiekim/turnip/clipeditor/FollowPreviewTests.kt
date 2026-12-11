package com.hoiekim.turnip.clipeditor

import androidx.media3.common.C
import androidx.media3.common.Format
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.media.VideoTrackGeometry
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The editor's follow preview: the pan a blend of generations draws for a frame, the weights the view animates between
 * them, and where the video layer goes.
 *
 * Of the Swift suite's three composition and compositor cases, the composition's size and the compositor's choice of
 * tone mapping are here; drawing a frame needs the GPU, so the orientation case and the drawn colours are
 * `FollowPreviewDeviceTests`'.
 */
class FollowPreviewTests {
    /** A pan that moves the picture 200 px left between 1 s and 2 s, one step per 30 fps frame. */
    private val pan: FollowPan = run {
        val crop = FollowCrop.uniform(
            scale = 1.0,
            rotationRadians = 0.0,
            keyframes = listOf(
                FollowKeyframe(time = 1.0, center = CGPoint(100.0, 50.0)),
                FollowKeyframe(time = 2.0, center = CGPoint(300.0, 50.0)),
            ),
            restingCenter = CGPoint.zero,
            isAutoFollow = false,
        )
        val frames = (30..60).map { it.toDouble() / 30 }
        FollowPan(crop = crop, cropCenter = CGPoint(200.0, 50.0), frames = frames)
    }

    /** A pan that holds the picture at `shift` and `scale` throughout. */
    private fun still(shift: CGPoint, scale: CGFloat = 1.0): FollowPan {
        val crop = FollowCrop.uniform(
            scale = scale,
            rotationRadians = 0.0,
            keyframes = emptyList(),
            restingCenter = CGPoint(-shift.x, -shift.y),
            isAutoFollow = false,
        )
        return FollowPan(crop = crop, cropCenter = CGPoint.zero, frames = emptyList())
    }

    /**
     * A crop whose zoom and turn change between keyframes steps them with its center, frame by frame, each at the
     * frame's own time.
     */
    @Test
    fun testAPanStepsTheZoomAndTurnWithTheCenter() {
        val crop = FollowCrop(
            keyframes = listOf(
                FollowKeyframe(time = 1.0, center = CGPoint(100.0, 50.0), scale = 1.0, rotationRadians = 0.0),
                FollowKeyframe(time = 2.0, center = CGPoint(300.0, 50.0), scale = 2.0, rotationRadians = 0.4),
            ),
            resting = FollowFraming(center = CGPoint.zero, scale = 1.0, rotationRadians = 0.0),
            isAutoFollow = false,
        )
        val frames = (30..60).map { it.toDouble() / 30 }
        val pan = FollowPan(crop = crop, cropCenter = CGPoint(200.0, 50.0), frames = frames)

        assertEquals(PreviewFraming(shift = CGPoint(100.0, 0.0), scale = 1.0, rotationRadians = 0.0), pan.initial)
        for (time in frames) {
            val expected = crop.path.framing(time)
            val framing = pan.framing(time + 0.4 / 30)
            assertEquals(200 - expected.center.x, framing.shift.x, 1e-9)
            assertEquals(expected.scale, framing.scale, 1e-9)
            assertEquals(expected.rotationRadians, framing.rotationRadians, 1e-9)
        }
        assertEquals(2.0, pan.framing(9.0).scale, 1e-9)
    }

    /**
     * Each generation's framing counts by its weight, at the frame's own time; a generation without a pan draws the
     * unshifted frame.
     */
    @Test
    fun testABlendDrawsEachPanByItsWeight() {
        val steady = PreviewPanBlend(pans = mapOf(3 to pan), weights = PreviewPanWeights(mapOf(3 to 1.0)))
        assertEquals(pan.framing(1.5), steady.framing(1.5))
        assertEquals(
            PreviewFraming.identity,
            PreviewPanBlend(pans = emptyMap(), weights = PreviewPanWeights(mapOf(0 to 1.0))).framing(1.5),
        )

        val zoomed = still(CGPoint(40.0, 0.0), scale = 3.0)
        val easing = PreviewPanBlend(
            pans = mapOf(3 to zoomed),
            weights = PreviewPanWeights(mapOf(2 to 0.25, 3 to 0.75)),
        )
        val framing = easing.framing(1.5)
        assertEquals(40 * 0.75, framing.shift.x, 1e-9)
        assertEquals(0.25 * 1 + 0.75 * 3, framing.scale, 1e-9)
    }

    /** A live pinch and turn draw what the keyframe commits: the crop's center stays put, zoomed and turned about. */
    @Test
    fun testALivePinchAndTurnKeepTheCropsCenter() {
        val followBlend = PreviewPanBlend(pans = mapOf(1 to pan), weights = PreviewPanWeights(mapOf(1 to 1.0)))
        val follow = followBlend.framing(1.5, gestureScale = 1.5, gestureRotation = 0.2)
        assertEquals(pan.framing(1.5).shift, follow.shift)
        assertEquals(pan.framing(1.5).scale * 1.5, follow.scale, 1e-9)
        assertEquals(pan.framing(1.5).rotationRadians + 0.2, follow.rotationRadians, 1e-9)
    }

    /**
     * The weights add, subtract and scale generation by generation, and a generation that comes to nothing drops out,
     * so a finished ease compares equal to its target.
     */
    @Test
    fun testWeightsWorkGenerationByGeneration() {
        val first = PreviewPanWeights(mapOf(1 to 1.0))
        val second = PreviewPanWeights(mapOf(2 to 1.0))
        assertEquals(PreviewPanWeights(mapOf(1 to 1.0, 2 to 1.0)), first + second)
        assertEquals(PreviewPanWeights(mapOf(1 to -1.0, 2 to 1.0)), second - first)
        assertEquals(PreviewPanWeights.zero, first - first)
        assertEquals(emptyMap<Int, Double>(), (first - first).values)
        val scaled = (second - first).scaled(0.5)
        assertEquals(PreviewPanWeights(mapOf(1 to -0.5, 2 to 0.5)), scaled)
        assertEquals(0.5, scaled.magnitudeSquared, 1e-12)
        assertEquals(second, PreviewPanWeights(mapOf(1 to 0.0, 2 to 1.0)))
    }

    /**
     * SwiftUI runs an animation that interrupts another by adding it to the one still running: the value is the
     * target less what each animation has yet to travel. Done to the weights, that moves the pan by the same law as a
     * zoom animated in the same transactions, and the weights always add up to the whole picture.
     */
    @Test
    fun testAnInterruptedEaseMovesThePanAsTheZoomMoves() {
        val shifts = listOf(CGPoint(0.0, 0.0), CGPoint(120.0, -30.0), CGPoint(-60.0, 90.0))
        val pans = mapOf(0 to still(shifts[0]), 1 to still(shifts[1]), 2 to still(shifts[2]))
        val targets = listOf(
            PreviewPanWeights(mapOf(0 to 1.0)),
            PreviewPanWeights(mapOf(1 to 1.0)),
            PreviewPanWeights(mapOf(2 to 1.0)),
        )

        /** A value animated from `values[0]` to `values[1]`, then on to `values[2]` partway. */
        fun animated(values: List<Double>, first: Double, second: Double): Double =
            values[2] - (values[1] - values[0]) * (1 - first) - (values[2] - values[1]) * (1 - second)
        // The second ease starts 0.15 s into the first; both run 0.4 s. Before it starts, the first's target is the
        // value's.
        for (time in strideThrough(0.0, 0.6, 0.05)) {
            val first = easeInOut(min(time / 0.4, 1.0))
            val second = if (time < 0.15) 0.0 else easeInOut(min((time - 0.15) / 0.4, 1.0))
            val firstRemaining = (targets[1] - targets[0]).scaled(1 - first)
            val secondRemaining = (targets[2] - targets[1]).scaled(1 - second)
            val weights = if (time < 0.15) {
                targets[1] - firstRemaining
            } else {
                targets[2] - firstRemaining - secondRemaining
            }
            assertEquals("at $time s", 1.0, weights.values.values.fold(0.0) { sum, value -> sum + value }, 1e-9)

            val shift = PreviewPanBlend(pans = pans, weights = weights).framing(0.0).shift
            val expected = CGPoint(
                animated(shifts.map { it.x }, first, second),
                animated(shifts.map { it.y }, first, second),
            )
            assertEquals("at $time s", expected.x, shift.x, 1e-9)
            assertEquals("at $time s", expected.y, shift.y, 1e-9)
        }
    }

    /**
     * The video layer is the view's size, so the unshifted upright frame fills it, and a framing draws its center on
     * the crop center and the rest of the frame zoomed and turned about it, at the view's points per displayed pixel.
     */
    @Test
    fun testTheVideoLayerDrawsTheFramingAboutTheCropCenter() {
        val track = VideoTrackGeometry(
            naturalSize = CGSize(1920.0, 1080.0),
            preferredTransform = CGAffineTransform(a = 0.0, b = 1.0, c = -1.0, d = 0.0, tx = 1080.0, ty = 0.0),
        )
        val view = CGRect(0.0, 0.0, 270.0, 480.0)
        val cropCenter = CGPoint(400.0, 1100.0)
        val center = CGPoint(600.0, 900.0)
        val framing = PreviewFraming(
            shift = CGPoint(cropCenter.x - center.x, cropCenter.y - center.y),
            scale = 2.0,
            rotationRadians = 0.3,
        )

        val placement = EditorVideoPlacement(track = track, bounds = view, cropCenter = cropCenter, framing = framing)

        assertEquals(CGRect(0.0, 0.0, 270.0, 480.0), placement.bounds)

        /** Where the layer draws the source point `point`, in the view. */
        fun drawn(point: CGPoint): CGPoint {
            val inLayer = CGPoint(
                point.x * 0.25 - placement.anchorPoint.x * 270,
                point.y * 0.25 - placement.anchorPoint.y * 480,
            ).applying(placement.transform)
            return CGPoint(placement.position.x + inLayer.x, placement.position.y + inLayer.y)
        }
        val marker = CGPoint(cropCenter.x * 0.25, cropCenter.y * 0.25)
        assertEquals(marker.x, drawn(center).x, 1e-9)
        assertEquals(marker.y, drawn(center).y, 1e-9)
        // 100 displayed pixels along the turned crop's own width axis lands 100 × 2 × 0.25 points across the screen
        // from the marker's center.
        val along = CGPoint(center.x + 100 * cos(-0.3), center.y + 100 * sin(-0.3))
        assertEquals(marker.x + 50, drawn(along).x, 1e-9)
        assertEquals(marker.y, drawn(along).y, 1e-9)
        val unshifted = EditorVideoPlacement(
            track = track,
            bounds = view,
            cropCenter = cropCenter,
            framing = PreviewFraming.identity,
        )
        assertEquals(CGAffineTransform.identity, unshifted.transform)
    }

    /**
     * The editor's frames are drawn at the displayed frame's size, a frame larger than the cap scaled down to it
     * (iOS's composition render size). The decoder turns them upright, so the size follows the turned frame.
     */
    @Test
    fun testTheCompositionDrawsWithinTheCap() {
        for ((natural, scale) in listOf(CGSize(1920.0, 1080.0) to 1.0, CGSize(3840.0, 2160.0) to 0.5)) {
            val transform = CGAffineTransform(0.0, 1.0, -1.0, 0.0, 1080.0 * natural.width / 1920, 0.0)
            val track = VideoTrackGeometry(naturalSize = natural, preferredTransform = transform)
            val size = PreviewFrames.renderSize(track)
            assertEquals(track.displayedSize.width * scale, size.width, 1.0)
            assertEquals(track.displayedSize.height * scale, size.height, 1.0)
            assertEquals(size.height, maxOf(size.width, size.height), 0.0)
        }
    }

    /**
     * Only an HDR frame (HLG or PQ) is tone mapped; a standard-range frame comes through as the GPU samples it. A GPU
     * that can't read the decoded YUV draws an HDR frame untouched too. The drawing itself is
     * `FollowPreviewDeviceTests`' (`testTheCompositorKeepsAStandardRangeFrame`, `testTheCompositorTonemapsAnHDRFrame`,
     * and the orientation case, `testTheCompositorDrawsEveryOrientationUpright`).
     */
    @Test
    fun testTheCompositorTonemapsOnlyAnHDRFrame() {
        assertEquals(PreviewCompositor.Shader.STANDARD, PreviewCompositor.shader(C.COLOR_TRANSFER_SDR, true))
        assertEquals(PreviewCompositor.Shader.STANDARD, PreviewCompositor.shader(Format.NO_VALUE, true))
        assertEquals(PreviewCompositor.Shader.TONE_MAPPING, PreviewCompositor.shader(C.COLOR_TRANSFER_HLG, true))
        assertEquals(PreviewCompositor.Shader.TONE_MAPPING, PreviewCompositor.shader(C.COLOR_TRANSFER_ST2084, true))
        assertEquals(PreviewCompositor.Shader.STANDARD, PreviewCompositor.shader(C.COLOR_TRANSFER_HLG, false))
    }

    /** SwiftUI's `.easeInOut`: the cubic Bézier through (0.42, 0) and (0.58, 1). */
    private fun easeInOut(fraction: Double): Double {
        if (!(fraction > 0)) return 0.0
        if (!(fraction < 1)) return 1.0
        fun bezier(along: Double, first: Double, second: Double): Double {
            val rest = 1 - along
            return 3 * rest * rest * along * first + 3 * rest * along * along * second + along * along * along
        }
        var low = 0.0
        var high = 1.0
        repeat(40) {
            val mid = (low + high) / 2
            if (bezier(mid, 0.42, 0.58) < fraction) low = mid else high = mid
        }
        return bezier((low + high) / 2, 0.0, 1.0)
    }
}
