package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.media.VideoFrameTimes
import com.hoiekim.turnip.pose.PoseFixture
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.trickdetection.ClipExportTransform
import com.hoiekim.turnip.trickdetection.CropMargin
import com.hoiekim.turnip.trickdetection.CropRectCalculator
import com.hoiekim.turnip.trickdetection.TrickWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// `testFrameTimesAreReadOffTheTrack` reads a real movie's samples, so it is in androidTest's `FollowCropDeviceTests`.
class FollowCropTests {
    // MonotoneCubic

    @Test
    fun testTheCurvePassesThroughEveryKnotAndHoldsOutsideThem() {
        val curve = MonotoneCubic(times = listOf(1.0, 2.0, 4.0), values = listOf(10.0, 30.0, 20.0))

        assertEquals(10.0, curve.value(1.0), 1e-9)
        assertEquals(30.0, curve.value(2.0), 1e-9)
        assertEquals(20.0, curve.value(4.0), 1e-9)
        assertEquals(10.0, curve.value(0.0), 0.0)
        assertEquals(20.0, curve.value(9.0), 0.0)
    }

    /**
     * With two knots the curve is the ease-in-out cubic: still at both ends, halfway at the midpoint, a quarter of the
     * way in at 3/32 of the move.
     */
    @Test
    fun testTwoKnotsAreTheEaseInOutCubic() {
        val curve = MonotoneCubic(times = listOf(0.0, 1.0), values = listOf(0.0, 1.0))

        assertEquals(0.5, curve.value(0.5), 1e-9)
        assertEquals(3 * 0.0625 - 2 * 0.015625, curve.value(0.25), 1e-9)
        assertEquals("the move starts from rest", 0.0, curve.value(0.001), 1e-5)
        assertEquals("and comes to rest", 1.0, curve.value(0.999), 1e-5)
    }

    /**
     * A crop that eased in and out of every keyframe would stop at each one while the athlete kept moving. Through a
     * steady run of knots the curve keeps its speed instead.
     */
    @Test
    fun testTheCurvePassesThroughAMiddleKnotWithoutStopping() {
        val curve = MonotoneCubic(times = listOf(0.0, 1.0, 2.0, 3.0), values = listOf(0.0, 10.0, 20.0, 30.0))

        val speedAtMiddleKnot = (curve.value(1.01) - curve.value(0.99)) / 0.02
        assertEquals(10.0, speedAtMiddleKnot, 0.5)
    }

    /**
     * Never past a knot: between two knots the value stays within theirs, so a crop whose keyframes all lie inside the
     * frame stays inside between them, and a turning knot is a stop rather than an overshoot.
     */
    @Test
    fun testTheCurveNeverOvershootsAKnot() {
        val curve = MonotoneCubic(
            times = listOf(0.0, 0.3, 1.0, 1.2, 3.0),
            values = listOf(0.0, 50.0, 52.0, 0.0, 0.0),
        )
        for (step in 0..300) {
            val time = step.toDouble() / 100
            val value = curve.value(time)
            assertTrue("at $time", value >= -1e-9)
            assertTrue("at $time", value <= 52 + 1e-9)
        }
        // One-sided on either side: the curve is smooth through a knot in its speed but not in its acceleration,
        // which a centered difference would read as speed.
        assertEquals(0.0, (curve.value(1 + 1e-6) - curve.value(1.0)) / 1e-6, 0.05)
        assertEquals(0.0, (curve.value(1.0) - curve.value(1 - 1e-6)) / 1e-6, 0.05)
    }

    // FollowPath

    @Test
    fun testAPathWithNoKeyframesHoldsItsRestingCenter() {
        val resting = FollowFraming(center = CGPoint(5.0, 6.0), scale = 1.5, rotationRadians = 0.2)
        val path = FollowPath(keyframes = emptyList(), resting = resting)

        assertEquals(CGPoint(5.0, 6.0), path.center(3.0))
        assertEquals(resting, path.framing(3.0))
        assertNull(path.movingSpan)
    }

    @Test
    fun testAPathMovesFromItsFirstKeyframeToItsLast() {
        val path = FollowPath(
            keyframes = listOf(
                FollowKeyframe(time = 4.0, center = CGPoint(30.0, 0.0)),
                FollowKeyframe(time = 2.0, center = CGPoint(10.0, 0.0)),
            ),
            resting = FollowFraming(center = CGPoint.zero, scale = 1.0, rotationRadians = 0.0),
        )

        assertEquals(2.0..4.0, path.movingSpan)
        assertEquals(10.0, path.center(1.0).x, 1e-9)
        assertEquals(20.0, path.center(3.0).x, 1e-9)
        assertEquals(30.0, path.center(5.0).x, 1e-9)
    }

    /**
     * The zoom moves in proportion: on a curve through 1× and 4×, halfway in time is 2×, not 2.5×, so 1× to 2× takes as
     * long as 2× to 4×.
     */
    @Test
    fun testAPathZoomsInProportion() {
        val path = FollowPath(
            keyframes = listOf(
                FollowKeyframe(time = 0.0, center = CGPoint.zero, scale = 1.0),
                FollowKeyframe(time = 2.0, center = CGPoint.zero, scale = 4.0),
            ),
            resting = FollowFraming(center = CGPoint.zero, scale = 1.0, rotationRadians = 0.0),
        )

        assertEquals(2.0, path.framing(1.0).scale, 1e-9)
        assertEquals(1.0, path.framing(-1.0).scale, 1e-9)
        assertEquals(4.0, path.framing(3.0).scale, 1e-9)
    }

    /**
     * Each value moves on its own curve through the keyframes: the turn eases in and out of its keyframes like the
     * center, independently of it, and isn't wrapped to a half turn.
     */
    @Test
    fun testAPathTurnsOnItsOwnCurve() {
        val path = FollowPath(
            keyframes = listOf(
                FollowKeyframe(time = 0.0, center = CGPoint(0.0, 0.0), rotationRadians = 0.0),
                FollowKeyframe(time = 1.0, center = CGPoint(100.0, 0.0), rotationRadians = 0.0),
                FollowKeyframe(time = 2.0, center = CGPoint(100.0, 0.0), rotationRadians = 4.0),
            ),
            resting = FollowFraming(center = CGPoint.zero, scale = 1.0, rotationRadians = 0.0),
        )

        assertEquals(0.0, path.framing(0.5).rotationRadians, 1e-9)
        assertEquals(2.0, path.framing(1.5).rotationRadians, 1e-9)
        assertEquals(100.0, path.framing(1.5).center.x, 1e-9)
        assertEquals("a turn past π stays unwrapped", 4.0, path.framing(2.0).rotationRadians, 1e-9)
    }

    // FollowKeyframe

    /**
     * A keyframe is Auto follow's while its position, zoom and turn are all as Auto follow wrote them; a change to any
     * one fills it.
     */
    @Test
    fun testAKeyframeIsAutoFollowsUntilAnyOfItsThreeValuesChanges() {
        val auto = FollowKeyframe(
            time = 1.0,
            framing = FollowFraming(center = CGPoint(10.0, 20.0), scale = 2.0, rotationRadians = 0.1),
            isAuto = true,
        )
        assertTrue(auto.isAutoFollows)

        val moved = auto.copy(center = CGPoint(auto.center.x + 1, auto.center.y))
        val zoomed = auto.copy(scale = auto.scale * 1.1)
        val turned = auto.copy(rotationRadians = auto.rotationRadians + 0.01)
        for (changed in listOf(moved, zoomed, turned)) {
            assertFalse(changed.isAutoFollows)
            assertEquals(auto.framing, changed.autoFraming)
        }
        assertFalse("one the user added", FollowKeyframe(time = 1.0, center = CGPoint.zero).isAutoFollows)
        assertNull(FollowKeyframe(time = 1.0, center = CGPoint.zero).autoFraming)
    }

    /**
     * Auto rotate and Reset rotate turn every keyframe and the resting framing; a keyframe Auto follow wrote takes the
     * turn as Auto follow's, so it stays hollow.
     */
    @Test
    fun testSettingTheRotationTurnsEveryKeyframe() {
        var crop = FollowCrop(
            keyframes = listOf(
                FollowKeyframe(
                    time = 0.0,
                    framing = FollowFraming(center = CGPoint.zero, scale = 2.0, rotationRadians = 0.0),
                    isAuto = true,
                ),
                FollowKeyframe(time = 1.0, center = CGPoint(5.0, 0.0), scale = 3.0, rotationRadians = 0.4),
            ),
            resting = FollowFraming(center = CGPoint.zero, scale = 1.0, rotationRadians = 0.0),
            isAutoFollow = true,
        )

        crop = crop.settingRotation(-0.05)

        assertEquals(listOf(-0.05, -0.05), crop.keyframes.map { it.rotationRadians })
        assertEquals(-0.05, crop.resting.rotationRadians, 0.0)
        assertTrue(crop.keyframes[0].isAutoFollows)
        assertNull(crop.keyframes[1].autoRotationRadians)
        assertEquals(listOf(2.0, 3.0), crop.keyframes.map { it.scale })
        assertTrue(crop.isAutoFollow)
    }

    // AutoFollow

    private val landscape = CGSize(1920.0, 1080.0)
    private val fullFrame = CGRect(0.0, 0.0, 1920.0, 1080.0)

    /** An athlete crossing the landscape frame left to right over 3 s, sampled every 0.1 s. */
    private fun crossingAthlete(): List<PoseFrameResult> = (0 until 30).map { index ->
        val x: Float = 0.2f + 0.02f * index.toFloat()
        PoseFixture.frame(index = index, hip = Pair(x, 0.6f), upperBody = Pair(x, 0.3f))
    }

    @Test
    fun testAutoFollowReducesTheAthletesPathToAFewKeyframes() {
        val fit = unwrap(
            AutoFollow().fit(
                frames = crossingAthlete(),
                cropRect = fullFrame,
                videoSize = landscape,
                rotationRadians = 0.0,
            ),
        )

        assertTrue(fit.moves)
        val crop = fit.crop
        assertTrue(crop.isAutoFollow)
        assertTrue(crop.isUntouchedAutoFollow)
        assertTrue(crop.keyframes.size >= 2)
        assertTrue(crop.keyframes.size < 10)
        assertEquals(crop.keyframes.map { it.time }.sorted(), crop.keyframes.map { it.time })
        assertTrue(crop.keyframes.all { it.autoCenter == it.center })
    }

    /**
     * The reduced curve keeps every joint inside the crop that the per-sample path kept, and stays within the drift
     * tolerance of every sample's own center.
     */
    @Test
    fun testAutoFollowsCurveHoldsTheAthleteAtEverySample() {
        val frames = crossingAthlete()
        val fit = unwrap(
            AutoFollow().fit(frames = frames, cropRect = fullFrame, videoSize = landscape, rotationRadians = 0.0),
        )
        val path = fit.crop.path
        val marker = ClipEditorViewModel.markerBox(fullFrame, aspectRatio = 9.0 / 16.0)
        for (frame in frames) {
            val framing = path.framing(frame.timestamp)
            val box = CGSize(marker.width / framing.scale, marker.height / framing.scale)
            val center = framing.center
            for (point in CropRectCalculator.locatedPoints(listOf(frame))) {
                assertTrue(abs(point.x * landscape.width - center.x) <= box.width / 2 + 0.5)
                assertTrue(abs(point.y * landscape.height - center.y) <= box.height / 2 + 0.5)
            }
        }
    }

    /**
     * An athlete who stays put leaves nothing to follow: one framing, around every joint in the window at once with
     * Auto follow's margin, at a keyframe mid-window and at one on each end of the 2.9 s of samples, more than a second
     * from it. Small in the frame, 108 px tall, they get Auto follow's floor, a region 768 px tall, around the center
     * the margin's own rect has.
     */
    @Test
    fun testAutoFollowOnAStandingAthleteHoldsOneFraming() {
        val frames = (0 until 30).map {
            PoseFixture.frame(index = it, hip = Pair(0.5f, 0.6f), upperBody = Pair(0.5f, 0.5f))
        }
        val fit = unwrap(
            AutoFollow().fit(frames = frames, cropRect = fullFrame, videoSize = landscape, rotationRadians = 0.0),
        )
        val wholeWindow = unwrap(
            ClipEditorViewModel.autoCropAdjustment(
                normalizedKeypoints = CropRectCalculator.locatedPoints(frames),
                cropRect = fullFrame,
                videoSize = landscape,
                rotationRadians = 0.0,
                calculator = CropRectCalculator(margin = CropMargin.follow),
            ),
        )

        assertFalse(fit.moves)
        val keyframes = fit.crop.keyframes
        assertEquals(3, keyframes.size)
        assertEquals(frames.first().timestamp, keyframes.first().time, 0.0)
        assertEquals(frames.last().timestamp, keyframes.last().time, 0.0)
        assertTrue(keyframes.all { it.framing == keyframes[1].framing })
        // The full frame's marker box is 1920 wide; the floor's region is 432 × 768.
        assertTrue("the margin alone would frame tighter than the floor", wholeWindow.scale > 1920.0 / 432)
        assertEquals(1920.0 / 432, keyframes[1].scale, 1e-9)
        assertEquals(960.0, keyframes[1].center.x, 0.01)
        // The joints span 540 to 648, and their box is floored to 54 px wide. The margin's own rect is 108 × 192, its
        // center 14 px above their middle: a sixth of its spare height.
        assertEquals(594.0 - 14, keyframes[1].center.y, 0.05)
    }

    /**
     * An athlete too large for the frame to give the margin gets the widest crop the frame holds, here its whole
     * height: 864 px tall, they need a rect 1,123 px tall.
     */
    @Test
    fun testAutoFollowOnALargeStandingAthleteIsTheWidestCrop() {
        val frames = (0 until 30).map {
            PoseFixture.frame(index = it, hip = Pair(0.5f, 0.9f), upperBody = Pair(0.5f, 0.1f))
        }
        val fit = unwrap(
            AutoFollow().fit(frames = frames, cropRect = fullFrame, videoSize = landscape, rotationRadians = 0.0),
        )

        assertFalse(fit.moves)
        val keyframes = fit.crop.keyframes
        val first = unwrap(keyframes.firstOrNull())
        assertTrue(keyframes.all { it.framing == first.framing })
        assertEquals(1920 / 607.5, first.scale, 1e-6)
        assertEquals(960.0, first.center.x, 0.01)
        assertEquals(540.0, first.center.y, 0.01)
    }

    /**
     * Where the frame holds a crop narrower than the margin's rect but taller than the athlete, the crop is lowered so
     * the air it has isn't all above them. A square crop of a portrait frame is 1080 px a side; the athlete, laid out
     * 972 px wide and 96 tall from 1056 to 1152, would have a rect 1944 px a side centered at 796. Kept there, the crop
     * would leave 800 px above the athlete and 184 below. Lowered, its center is no more than a sixth plus a tenth of
     * its 984 px of spare height above the athlete's middle, 1104: at 841.6, with 754.4 px above and 229.6 below.
     */
    @Test
    fun testACropNarrowerThanTheMarginKeepsAirBelowTheAthlete() {
        val frames = (0 until 30).map {
            PoseFixture.frame(index = it, hip = Pair(0.05f, 0.6f), upperBody = Pair(0.95f, 0.55f))
        }
        val frame = CGRect(CGPoint.zero, portrait)
        val fit = unwrap(
            AutoFollow().shaped(1.0).fit(
                frames = frames,
                cropRect = frame,
                videoSize = portrait,
                rotationRadians = 0.0,
            ),
        )

        assertFalse(fit.moves)
        val keyframe = unwrap(fit.crop.keyframes.firstOrNull())
        assertTrue(fit.crop.keyframes.all { it.framing == keyframe.framing })
        val marker = ClipEditorViewModel.markerBox(frame, aspectRatio = 1.0)
        assertEquals(1080.0, marker.height / keyframe.scale, 0.01)
        assertEquals(841.6, keyframe.center.y, 0.5)
    }

    /**
     * Where the frame has the room, the crop the curves draw leaves less air on either side of the athlete than their
     * box is wide, about half of it, at every sample, and twice as much above them as below. The athlete's box is
     * 324 × 192 px, crossing a portrait frame; the curves may stray from a sample's own center by a tenth of the crop's
     * width, so the lower bound on the air beside them is loose.
     */
    @Test
    fun testAutoFollowLeavesLessAirBesideTheAthleteThanTheirWidth() {
        val frames = (0 until 30).map { index ->
            val x = 0.3f + 0.4f * index.toFloat() / 29
            PoseFixture.frame(index = index, hip = Pair(x - 0.15f, 0.6f), upperBody = Pair(x + 0.15f, 0.5f))
        }
        val frame = CGRect(CGPoint.zero, portrait)
        val fit = unwrap(
            AutoFollow().fit(frames = frames, cropRect = frame, videoSize = portrait, rotationRadians = 0.0),
        )

        assertTrue(fit.moves)
        val marker = ClipEditorViewModel.markerBox(frame, aspectRatio = 9.0 / 16.0)
        val width = 0.3 * portrait.width
        for (sample in frames) {
            val framing = fit.crop.path.framing(sample.timestamp)
            val box = CGSize(marker.width / framing.scale, marker.height / framing.scale)
            val jointXs = CropRectCalculator.locatedPoints(listOf(sample)).map { it.x * portrait.width }
            val minX = unwrap(jointXs.minOrNull())
            val maxX = unwrap(jointXs.maxOrNull())
            val left = minX - (framing.center.x - box.width / 2)
            val right = framing.center.x + box.width / 2 - maxX
            val above = 0.5 * portrait.height - (framing.center.y - box.height / 2)
            val below = framing.center.y + box.height / 2 - 0.6 * portrait.height
            for ((side, air) in listOf("left" to left, "right" to right)) {
                assertTrue("$side at ${sample.timestamp} s", air < width)
                assertTrue("$side at ${sample.timestamp} s", air >= 0.3 * width)
            }
            assertEquals("at ${sample.timestamp} s", 2.0, above / below, 0.25)
        }
    }

    // AutoFollow's zoom

    private val fourK = CGSize(3840.0, 2160.0)
    private val fourKFrame: CGRect get() = CGRect(CGPoint.zero, fourK)

    /** An athlete `heights(time)` of the frame tall, centered at `x(time)`, sampled every 0.1 s for `seconds`. */
    private fun athlete(
        seconds: Double,
        x: (Double) -> Float = { 0.5f },
        height: (Double) -> Float,
    ): List<PoseFrameResult> = (0 until (seconds * 10).toInt()).map { index ->
        val time = index.toDouble() / 10
        val half = height(time) / 2
        PoseFixture.frame(index = index, hip = Pair(x(time), 0.5f + half), upperBody = Pair(x(time), 0.5f - half))
    }

    /** Each keyframe's crop width in source pixels. */
    private fun widths(crop: FollowCrop, cropRect: CGRect): List<CGFloat> {
        val marker = ClipEditorViewModel.markerBox(cropRect, aspectRatio = 9.0 / 16.0)
        return crop.keyframes.map { marker.width / it.scale }
    }

    /**
     * An athlete coming toward the camera in place: the crop zooms out with them, which is a move even though the
     * center holds.
     */
    @Test
    fun testAutoFollowZoomsOutAsTheAthleteComesCloser() {
        val frames = athlete(seconds = 5.0) { time -> (0.35 + 0.25 * min(max((time - 1) / 3, 0.0), 1.0)).toFloat() }
        val follower = AutoFollow()

        val fit = unwrap(
            follower.fit(frames = frames, cropRect = fourKFrame, videoSize = fourK, rotationRadians = 0.0),
        )

        assertTrue("a zoom with the center still is a move", fit.moves)
        val widths = widths(fit.crop, cropRect = fourKFrame)
        assertTrue(widths.size >= 2)
        assertEquals("the crop only widens", widths.sorted(), widths)
        // The room around the athlete with Auto follow's margin, at 0.35 of the frame tall and at 0.6: 553 px and
        // 948 px wide. The dead zone lets the crop sit up to 12% short of a room it has stopped growing toward.
        val needs = follower.pathCalculator.athletes(frames, renderedPixelSize = fourK)
            .mapNotNull { athlete -> athlete?.let { (it.room.maxX - it.room.minX).toDouble() * fourK.width } }
        val rooms = listOf(unwrap(needs.firstOrNull()), unwrap(needs.lastOrNull()))
        assertEquals(552.8, rooms[0], 0.5)
        assertEquals(947.7, rooms[1], 0.5)
        for ((width, room) in listOf(widths[0], widths[widths.size - 1]).zip(rooms)) {
            assertTrue(width >= room / 1.12 - 1)
            assertTrue(width <= room * 1.05)
        }
    }

    /**
     * A need for room, with the center still, takes a keyframe of its own when it lasts long enough for one a spacing
     * from the others, here 3 s: there the curve draws the envelope's own zoom, wider than at either end.
     */
    @Test
    fun testALongNeedForRoomTakesAKeyframeOfItsOwn() {
        val frames = athlete(seconds = 12.0) { time -> if (time >= 4.5 && time < 7.5) 0.6f else 0.35f }
        val follower = AutoFollow(keyframeSpacing = 3.0)

        val fit = unwrap(
            follower.fit(frames = frames, cropRect = fourKFrame, videoSize = fourK, rotationRadians = 0.0),
        )

        assertTrue(fit.crop.keyframes.size >= 3)
        val needs = follower.pathCalculator.athletes(frames, renderedPixelSize = fourK)
            .map { athlete -> athlete?.let { (it.room.maxX - it.room.minX).toDouble() * fourK.width } }
        val expected = follower.zoom.widths(times = frames.map { it.timestamp }, needs = needs)
            .map { min(max(it, follower.tightestLongerSide * 9 / 16), 1215.0) }
        val marker = ClipEditorViewModel.markerBox(fourKFrame, aspectRatio = 9.0 / 16.0)
        for (keyframe in fit.crop.keyframes) {
            val index = frames.indexOfFirst { it.timestamp == keyframe.time }
            assertTrue(index >= 0)
            assertEquals("at ${keyframe.time} s", expected[index], marker.width / keyframe.scale, 1e-6)
        }
        val widths = widths(fit.crop, cropRect = fourKFrame)
        assertTrue(
            "it widens between",
            (widths.maxOrNull() ?: 0.0) > max(widths[0], widths[widths.size - 1]) * 1.15,
        )
    }

    /**
     * However much the athlete moves, Auto follow's keyframes sit at least a second apart: fewer diamonds, each worth
     * adjusting by hand.
     */
    @Test
    fun testAutoFollowsKeyframesSitAtLeastASecondApart() {
        val follower = AutoFollow()
        assertEquals(1.0, follower.keyframeSpacing, 0.0)
        val takes = listOf(
            athlete(
                seconds = 12.0,
                x = { (0.2 + 0.05 * it).toFloat() },
                height = { (0.3 + 0.2 * abs(sin(it))).toFloat() },
            ),
            athlete(seconds = 8.0, x = { (0.5 + 0.3 * sin(it * 2)).toFloat() }, height = { 0.4f }),
            athlete(seconds = 5.0, x = { (0.25 + 0.13 * it).toFloat() }, height = { (0.35 + 0.12 * it).toFloat() }),
        )
        for ((index, frames) in takes.withIndex()) {
            val fit = unwrap(
                follower.fit(frames = frames, cropRect = fourKFrame, videoSize = fourK, rotationRadians = 0.1),
            )
            val times = fit.crop.keyframes.map { it.time }
            assertTrue("take $index", times.size >= 2)
            for ((earlier, later) in times.zipWithNext()) {
                assertTrue("take $index: $earlier s and $later s", later - earlier >= 1 - 1e-6)
            }
        }
    }

    /**
     * A move shorter than the spacing, between two stretches where the crop holds against the frame's edges, spreads
     * its two keyframes into the holds: a second apart, framing each hold.
     */
    @Test
    fun testAShortMoveSpreadsItsKeyframesIntoTheHolds() {
        val frames = athlete(seconds = 7.0, x = ::edgeToEdge, height = { 0.1f })

        val fit = unwrap(
            AutoFollow().fit(frames = frames, cropRect = fourKFrame, videoSize = fourK, rotationRadians = 0.0),
        )

        val keyframes = fit.crop.keyframes
        assertTrue(fit.moves)
        assertTrue(keyframes.size >= 2)
        for ((earlier, later) in keyframes.zipWithNext()) {
            assertTrue(later.time - earlier.time >= 1 - 1e-6)
        }
        // The crop, held against each edge.
        val marker = ClipEditorViewModel.markerBox(fourKFrame, aspectRatio = 9.0 / 16.0)
        val first = keyframes[0]
        val last = keyframes[keyframes.size - 1]
        assertEquals(marker.width / first.scale / 2, first.center.x, 1e-6)
        assertEquals(3840 - marker.width / last.scale / 2, last.center.x, 1e-6)
    }

    /**
     * The athlete holding against the left edge until 3.4 s, crossing in 0.2 s, and holding against the right edge
     * after.
     */
    private fun edgeToEdge(time: Double): Float = when {
        time < 3.4 -> 0.02f
        time < 3.6 -> (0.02 + 0.96 * (time - 3.4) / 0.2).toFloat()
        else -> 0.98f
    }

    /**
     * A window shorter than the spacing still follows: its two keyframes sit at its first and last samples, as far
     * apart as it allows. Here a 2.9 s window under a 3 s spacing.
     */
    @Test
    fun testAWindowShorterThanTheSpacingKeepsKeyframesAtItsEnds() {
        val frames = crossingAthlete()

        val fit = unwrap(
            AutoFollow(keyframeSpacing = 3.0).fit(
                frames = frames,
                cropRect = fullFrame,
                videoSize = landscape,
                rotationRadians = 0.0,
            ),
        )

        assertTrue(fit.moves)
        assertEquals(listOf(frames[0].timestamp, frames[frames.size - 1].timestamp), fit.crop.keyframes.map { it.time })
    }

    /**
     * Where the crop holds still for more than a second at either end of the clip, a keyframe goes in at that end with
     * the framing of the one beside it, so the follow lane has a diamond within a second of each end. Here the crop
     * holds against the frame's left edge until a move at 3.4 s and against its right edge after it, in a 7.5 s window
     * whose samples stop at 6.9 s: the closing keyframe sits at the window's end, not the last sample's. Neither
     * changes what the crop draws.
     */
    @Test
    fun testAutoFollowsKeyframesReachWithinASecondOfTheClipsEnds() {
        val frames = athlete(seconds = 7.0, x = ::edgeToEdge, height = { 0.1f })
        val window = TrickWindow(startTime = 0.0, endTime = 7.5)

        val fit = unwrap(
            AutoFollow().fit(
                frames = frames,
                cropRect = fourKFrame,
                videoSize = fourK,
                rotationRadians = 0.0,
                window = window,
            ),
        )

        val keyframes = fit.crop.keyframes
        assertTrue(keyframes.size >= 4)
        val opening = keyframes[0]
        val closing = keyframes[keyframes.size - 1]
        assertEquals(window.startTime, opening.time, 0.0)
        assertEquals(window.endTime, closing.time, 0.0)
        assertTrue("the move's own are further in", keyframes[1].time - window.startTime > AutoFollow.endReach)
        assertTrue(window.endTime - keyframes[keyframes.size - 2].time > AutoFollow.endReach)
        assertEquals(keyframes[1].framing, opening.framing)
        assertEquals(keyframes[keyframes.size - 2].framing, closing.framing)
        assertTrue(fit.crop.isUntouchedAutoFollow)
        val without = FollowPath(keyframes = keyframes.drop(1).dropLast(1), resting = fit.crop.resting)
        for (time in strideThrough(0.0, window.endTime, 1.0 / 60)) {
            val framing = fit.crop.path.framing(time)
            val was = without.framing(time)
            assertEquals("at $time s", was.center.x, framing.center.x, 1e-6)
            assertEquals("at $time s", was.center.y, framing.center.y, 1e-6)
            assertEquals("at $time s", was.scale, framing.scale, 1e-9)
        }
    }

    /**
     * A second is the limit, and a second exactly is within it: a keyframe that far from an end, or nearer, takes no
     * companion there, and one any further does. Over 2 s of an athlete standing still, Auto follow's one keyframe
     * sits at 1 s. In a window from 0 to 1.9 s it is exactly a second from the start and 0.9 s from the end, so it
     * stays alone; with the window's end at 2.1 s it is 1.1 s from that end, which gets a keyframe.
     */
    @Test
    fun testAKeyframeASecondOrLessFromAnEndTakesNoKeyframeThere() {
        val frames = (0 until 20).map {
            PoseFixture.frame(index = it, hip = Pair(0.5f, 0.6f), upperBody = Pair(0.5f, 0.5f))
        }
        val follower = AutoFollow()
        assertEquals(1.0, AutoFollow.endReach, 0.0)

        val within = unwrap(
            follower.fit(
                frames = frames,
                cropRect = fullFrame,
                videoSize = landscape,
                rotationRadians = 0.0,
                window = TrickWindow(startTime = 0.0, endTime = 1.9),
            ),
        )
        val beyond = unwrap(
            follower.fit(
                frames = frames,
                cropRect = fullFrame,
                videoSize = landscape,
                rotationRadians = 0.0,
                window = TrickWindow(startTime = 0.0, endTime = 2.1),
            ),
        )

        assertFalse(within.moves)
        assertEquals(listOf(1.0), within.crop.keyframes.map { it.time })
        assertEquals(listOf(1.0, 2.1), beyond.crop.keyframes.map { it.time })
        assertEquals("the end's keyframe holds the framing", 1, beyond.crop.keyframes.map { it.framing }.toSet().size)
    }

    /**
     * At another shape, Auto follow fits the crop's own box, stamps the shape on the crop, and still holds the athlete
     * at every sample.
     */
    @Test
    fun testAutoFollowFitsTheCropsOwnShape() {
        val frames = crossingAthlete()
        for (ratio in listOf(1.0, 16.0 / 9.0)) {
            val follower = AutoFollow().shaped(ratio)
            assertEquals(ratio.toFloat(), follower.pathCalculator.rectCalculator.targetAspectRatio, 0f)

            val fit = unwrap(
                follower.fit(frames = frames, cropRect = fullFrame, videoSize = landscape, rotationRadians = 0.0),
            )

            assertEquals(ratio, fit.crop.aspectRatio, 0.0)
            val marker = ClipEditorViewModel.markerBox(fullFrame, aspectRatio = ratio)
            for (frame in frames) {
                val framing = fit.crop.path.framing(frame.timestamp)
                val box = CGSize(marker.width / framing.scale, marker.height / framing.scale)
                assertEquals(ratio, box.width / box.height, 1e-9)
                for (point in CropRectCalculator.locatedPoints(listOf(frame))) {
                    assertTrue("$ratio", abs(point.x * landscape.width - framing.center.x) <= box.width / 2 + 0.5)
                    assertTrue("$ratio", abs(point.y * landscape.height - framing.center.y) <= box.height / 2 + 0.5)
                }
            }
            val whole = FollowCrop.wholeFrame(
                cropRect = fullFrame,
                videoSize = landscape,
                rotationRadians = 0.0,
                aspectRatio = ratio,
            )
            assertEquals(ratio, whole.aspectRatio, 0.0)
        }
    }

    /**
     * A stretch where the athlete needs less room, with the center still, takes keyframes of its own although a crop
     * held wide would cut nothing and drift nowhere: the zoom check alone asks for them. The center moves only up and
     * down, keeping the air above the athlete twice the air below as the crop's size changes.
     */
    @Test
    fun testTheZoomCheckAloneAddsKeyframesForAZoomIn() {
        val frames = athlete(seconds = 10.0) { time -> if (time >= 2 && time < 7) 0.35f else 0.6f }

        val fit = unwrap(
            AutoFollow().fit(frames = frames, cropRect = fourKFrame, videoSize = fourK, rotationRadians = 0.0),
        )

        assertTrue(fit.crop.keyframes.size >= 3)
        val widths = widths(fit.crop, cropRect = fourKFrame)
        assertTrue("it zooms in between", (widths.minOrNull() ?: 0.0) < (widths.maxOrNull() ?: 0.0) / 1.15)
        for (keyframe in fit.crop.keyframes) {
            assertEquals("the center never moves sideways", 1920.0, keyframe.center.x, 0.5)
        }
    }

    /**
     * However small the athlete, Auto follow never frames a region shorter than 768 source pixels on its longer side:
     * export would enlarge it further and it would go soft.
     */
    @Test
    fun testAutoFollowNeverZoomsTighterThanTheFloor() {
        val frames = athlete(seconds = 3.0, x = { time -> (0.3 + 0.1 * time).toFloat() }, height = { 0.05f })

        val follower = AutoFollow()
        val fit = unwrap(
            follower.fit(frames = frames, cropRect = fourKFrame, videoSize = fourK, rotationRadians = 0.0),
        )

        assertEquals(768.0, follower.tightestLongerSide, 0.0)
        val marker = ClipEditorViewModel.markerBox(fourKFrame, aspectRatio = 9.0 / 16.0)
        for (time in strideThrough(0.0, 3.0, 0.05)) {
            val width = marker.width / fit.crop.path.framing(time).scale
            assertTrue("at $time s", width >= 768.0 * 9 / 16 - 0.01)
        }
    }

    /** An athlete taller than the frame can show gets the widest crop the turned frame allows, never wider. */
    @Test
    fun testAutoFollowNeverZoomsWiderThanTheTurnedFrame() {
        val frames = athlete(seconds = 3.0, x = { time -> (0.4 + 0.05 * time).toFloat() }, height = { 0.99f })

        val fit = unwrap(
            AutoFollow().fit(frames = frames, cropRect = fullFrame, videoSize = landscape, rotationRadians = 0.2),
        )

        val widest = AutoFollow.widestFitting(ratio = 9.0 / 16.0, rotationRadians = 0.2, frame = landscape)
        for (width in widths(fit.crop, cropRect = fullFrame)) {
            assertTrue(width <= widest + 0.01)
        }
    }

    /**
     * Where the crop zooms and moves at once, the curves keep its turned footprint inside the frame between keyframes
     * as well as at them.
     */
    @Test
    fun testAZoomingMovingCropStaysInsideTheFrameBetweenKeyframes() {
        val rotation = 0.15
        val frames = athlete(
            seconds = 5.0,
            x = { time -> (0.25 + 0.13 * time).toFloat() },
            height = { time -> (0.3 + 0.1 * time).toFloat() },
        )

        val fit = unwrap(
            AutoFollow().fit(frames = frames, cropRect = fourKFrame, videoSize = fourK, rotationRadians = rotation),
        )

        val marker = ClipEditorViewModel.markerBox(fourKFrame, aspectRatio = 9.0 / 16.0)
        val turn = CGAffineTransform.rotation(-rotation)
        for (time in strideThrough(0.0, 5.0, 1.0 / 60)) {
            val framing = fit.crop.path.framing(time)
            val box = CGSize(marker.width / framing.scale, marker.height / framing.scale)
            for (corner in listOf(-1.0 to -1.0, 1.0 to -1.0, -1.0 to 1.0, 1.0 to 1.0)) {
                val offset = CGPoint(corner.first * box.width / 2, corner.second * box.height / 2).applying(turn)
                val point = CGPoint(framing.center.x + offset.x, framing.center.y + offset.y)
                assertTrue(
                    "at $time s a corner at $point is outside the frame",
                    CGRect(CGPoint.zero, fourK).insetBy(-0.75, -0.75).contains(point),
                )
            }
        }
    }

    private val portrait = CGSize(1080.0, 1920.0)

    /**
     * Two 5 s portrait takes of an athlete 15% of the frame tall moving away and back: out to the side and back, and
     * up most of the frame's height and down, further than the margin around them where they start reaches.
     */
    private fun awayAndBackTakes(): List<List<PoseFrameResult>> {
        val takes: List<Pair<(Double) -> Double, (Double) -> Double>> = listOf(
            Pair({ time -> 0.3 + 0.4 * sin(PI * time / 5) }, { 0.55 }),
            Pair({ 0.5 }, { time -> 0.75 - 0.6 * sin(PI * time / 5) }),
        )
        return takes.map { (x, y) ->
            (0 until 50).map { sample ->
                val time = sample.toDouble() / 10
                PoseFixture.frame(
                    index = sample,
                    hip = Pair(x(time).toFloat(), (y(time) + 0.075).toFloat()),
                    upperBody = Pair(x(time).toFloat(), (y(time) - 0.075).toFloat()),
                )
            }
        }
    }

    /**
     * Every located joint of every sample in `frames` is inside the crop `crop`'s curves draw at that sample's moment.
     */
    private fun assertHoldsEveryJoint(crop: FollowCrop, frames: List<PoseFrameResult>, label: String) {
        val frame = CGRect(CGPoint.zero, portrait)
        val marker = ClipEditorViewModel.markerBox(frame, aspectRatio = 9.0 / 16.0)
        for (sample in frames) {
            val framing = crop.path.framing(sample.timestamp)
            val box = CGSize(marker.width / framing.scale, marker.height / framing.scale)
            for (point in CropRectCalculator.locatedPoints(listOf(sample))) {
                assertTrue(
                    "$label at ${sample.timestamp} s",
                    abs(point.x * portrait.width - framing.center.x) <= box.width / 2 + 0.5,
                )
                assertTrue(
                    "$label at ${sample.timestamp} s",
                    abs(point.y * portrait.height - framing.center.y) <= box.height / 2 + 0.5,
                )
            }
        }
    }

    /**
     * With keyframes spaced further apart than a move away and back, here 3 s, the curve can't follow the athlete
     * between two of them: the crop zooms out instead, past the 432 px Auto follow's floor gives an athlete this small,
     * and holds every joint at every sample.
     */
    @Test
    fun testAMoveAwayAndBackBetweenKeyframesZoomsOutToHoldTheAthlete() {
        val frame = CGRect(CGPoint.zero, portrait)
        val marker = ClipEditorViewModel.markerBox(frame, aspectRatio = 9.0 / 16.0)
        for ((index, frames) in awayAndBackTakes().withIndex()) {
            val fit = unwrap(
                AutoFollow(keyframeSpacing = 3.0).fit(
                    frames = frames,
                    cropRect = frame,
                    videoSize = portrait,
                    rotationRadians = 0.0,
                ),
            )

            assertEquals("take $index", 2, fit.crop.keyframes.size)
            assertTrue("take $index zooms out", marker.width / fit.crop.keyframes[0].scale > 432 + 1)
            assertHoldsEveryJoint(fit.crop, frames = frames, label = "take $index")
        }
    }

    /**
     * A second apart, Auto follow's own spacing, the keyframes follow the same moves instead: more than two of them,
     * framing tighter than the 3 s spacing's zoom-out, and still holding every joint at every sample.
     */
    @Test
    fun testKeyframesASecondApartFollowAMoveAwayAndBack() {
        val frame = CGRect(CGPoint.zero, portrait)
        val marker = ClipEditorViewModel.markerBox(frame, aspectRatio = 9.0 / 16.0)
        for ((index, frames) in awayAndBackTakes().withIndex()) {
            val spaced = unwrap(
                AutoFollow().fit(frames = frames, cropRect = frame, videoSize = portrait, rotationRadians = 0.0),
            )
            val sparse = unwrap(
                AutoFollow(keyframeSpacing = 3.0).fit(
                    frames = frames,
                    cropRect = frame,
                    videoSize = portrait,
                    rotationRadians = 0.0,
                ),
            )

            assertTrue("take $index", spaced.crop.keyframes.size > 2)
            val widest = { crop: FollowCrop -> crop.keyframes.map { marker.width / it.scale }.maxOrNull() ?: 0.0 }
            assertTrue("take $index frames tighter", widest(spaced.crop) < widest(sparse.crop))
            assertHoldsEveryJoint(spaced.crop, frames = frames, label = "take $index")
        }
    }

    @Test
    fun testAutoFollowWithNothingLocatedIsNil() {
        val frames = (0 until 10).map {
            PoseFrameResult(frameIndex = it, timestamp = it.toDouble() / 10, keypoints = emptyList())
        }

        assertNull(
            AutoFollow().fit(frames = frames, cropRect = fullFrame, videoSize = landscape, rotationRadians = 0.0),
        )
    }

    /**
     * Turned, the crop's footprint on the frame is wider than the crop: every keyframe keeps the turned footprint
     * inside the frame.
     */
    @Test
    fun testAutoFollowKeepsATurnedCropInsideTheFrame() {
        val rotation = 0.2
        val fit = unwrap(
            AutoFollow().fit(
                frames = crossingAthlete(),
                cropRect = fullFrame,
                videoSize = landscape,
                rotationRadians = rotation,
            ),
        )
        val marker = ClipEditorViewModel.markerBox(fullFrame, aspectRatio = 9.0 / 16.0)
        val scale = fit.crop.keyframes[0].scale
        val box = CGSize(marker.width / scale, marker.height / scale)
        val turn = CGAffineTransform.rotation(-rotation)
        for (keyframe in fit.crop.keyframes) {
            for (corner in listOf(-1.0 to -1.0, 1.0 to -1.0, -1.0 to 1.0, 1.0 to 1.0)) {
                val offset = CGPoint(corner.first * box.width / 2, corner.second * box.height / 2).applying(turn)
                val point = CGPoint(keyframe.center.x + offset.x, keyframe.center.y + offset.y)
                assertTrue(
                    "a turned corner at $point is outside the frame",
                    CGRect(CGPoint.zero, landscape).insetBy(-0.5, -0.5).contains(point),
                )
            }
        }
    }

    @Test
    fun testTheWholeFrameCropHoldsAtTheFramesCenterWithNoKeyframes() {
        val crop = FollowCrop.wholeFrame(
            cropRect = CGRect(600.0, 0.0, 607.5, 1080.0),
            videoSize = landscape,
            rotationRadians = 0.1,
            aspectRatio = 9.0 / 16.0,
        )

        assertTrue(crop.keyframes.isEmpty())
        assertEquals(CGPoint(960.0, 540.0), crop.resting.center)
        assertEquals(0.1, crop.resting.rotationRadians, 0.0)
        assertFalse(crop.isAutoFollow)
        // The whole landscape frame's 9:16 box is 1920 wide; the marker's is 607.5.
        assertEquals(607.5 / 1920, crop.resting.scale, 1e-9)
    }

    // FramingConversion

    /** The discriminating case is turned and zoomed: at identity any point would do. */
    @Test
    fun testAnAdjustmentsFollowCenterIsThePointItDrawsAtTheMarkersCenter() {
        val adjustment = CropAdjustment(scale = 1.6, rotationRadians = 0.4, offset = CGSize(37.0, -12.0))
        val cropCenter = CGPoint(700.0, 400.0)

        val center = FramingConversion.followCenter(adjustment, cropCenter = cropCenter)

        // An adjustment draws a source point p at R·s·(p − cropCenter) + offset from the marker's center: the follow
        // center is the point drawn at the center.
        val drawn = CGPoint((center.x - cropCenter.x) * adjustment.scale, (center.y - cropCenter.y) * adjustment.scale)
            .applying(CGAffineTransform.rotation(adjustment.rotationRadians))
        assertEquals(0.0, drawn.x + adjustment.offset.width, 1e-9)
        assertEquals(0.0, drawn.y + adjustment.offset.height, 1e-9)
    }

    // FollowPan

    /**
     * One step per frame across the moving span, each the shift that puts the crop's center on the clip's crop center
     * at that frame; before the first step the first keyframe's.
     */
    @Test
    fun testThePanStepsOncePerFrame() {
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
        val frames = VideoFrameTimes.nominalFrames(1.0..2.0, frameRate = 30.0)

        val pan = FollowPan(crop = crop, cropCenter = CGPoint(200.0, 50.0), frames = frames)

        assertEquals("thirty-one frames across the span and the first after it", 32, frames.size)
        assertEquals(CGPoint(100.0, 0.0), pan.initial.shift)
        assertEquals(CGPoint(100.0, 0.0), pan.framing(0.5).shift)
        assertEquals(0.0, pan.framing(1.5).shift.x, 1e-9)
        assertEquals("steps, not glides", pan.framing(1.5).shift.x, pan.framing(1.5 + 0.5 / 30).shift.x, 0.0)
        assertEquals(CGPoint(-100.0, 0.0), pan.framing(5.0).shift)
    }

    @Test
    fun testAStillFollowCropHasNoSteps() {
        val crop = FollowCrop.uniform(
            scale = 1.0,
            rotationRadians = 0.0,
            keyframes = listOf(FollowKeyframe(time = 1.0, center = CGPoint(10.0, 10.0))),
            restingCenter = CGPoint.zero,
            isAutoFollow = false,
        )

        val pan = FollowPan(crop = crop, cropCenter = CGPoint(30.0, 10.0), frames = listOf(1.0, 2.0, 3.0))

        assertTrue(pan.steps.isEmpty())
        assertEquals(CGPoint(20.0, 0.0), pan.initial.shift)
    }

    @Test
    fun testRealFrameTimesCoverOnlyTheRangeRead() {
        val times = VideoFrameTimes(range = 0.0..2.0, times = listOf(0.0, 0.4, 0.8, 1.2, 1.6, 2.0))

        assertEquals(listOf(0.8, 1.2, 1.6), times.frames(0.5..1.3))
        assertNull(times.frames(1.0..3.0))
    }

    // Export sampling

    @Test
    fun testExportSamplesEveryFrameWhereTheCropMovesAndTheSpansEnds() {
        val thirtieth = CMTime(1, 30)
        val times = ClipExportTransform.sampleTimes(span = 0.0..3.0, moving = 1.01..1.09, frameDuration = thirtieth)

        assertEquals(2 + 4, times.size)
        assertEquals(CMTime.zero, times[0])
        assertEquals(CMTime(30, 30), times[1])
        assertEquals(CMTime(33, 30), times[4])
        assertEquals(3.0, times[5].seconds, 0.0)
        assertEquals(
            listOf(0.0, 3.0),
            ClipExportTransform.sampleTimes(span = 0.0..3.0, moving = null, frameDuration = thirtieth)
                .map { it.seconds },
        )
    }

    /**
     * The frames are exact multiples of the frame duration, never rounded: a 29.97 fps grid isn't a whole number of
     * 600ths of a second.
     */
    @Test
    fun testExportSamplesAnNTSCGridExactly() {
        val frame = CMTime(1001, 30000)
        val times = ClipExportTransform.sampleTimes(span = 10.0..14.0, moving = 11.0..12.0, frameDuration = frame)

        for (time in times.drop(1).dropLast(1)) {
            assertEquals(30000, time.timescale)
            assertEquals("${time.value} isn't on the grid", 0L, time.value % 1001)
        }
    }
}
