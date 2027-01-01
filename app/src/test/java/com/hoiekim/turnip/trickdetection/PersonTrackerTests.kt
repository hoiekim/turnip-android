package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.DetectedPerson
import com.hoiekim.turnip.pose.MultiPoseFrame
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseKeypoint
import com.hoiekim.turnip.pose.PoseTrack
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `PersonTracker` links each frame's people into people followed across the take. Standing bodies from `PoseFixture`
 * are 0.1 wide and about 0.33 tall, so in a 1000×1000 frame a body size is about 330 pixels.
 */
class PersonTrackerTests {
    private val size = CGSize(width = 1000.0, height = 1000.0)

    @Test
    fun testTwoPeopleStandingApartAreTwoTracksThatKeepTheirOwnPoses() {
        val frames = (0 until 10).map { index ->
            frame(index, listOf(person(index, x = 0.2f), person(index, x = 0.7f)))
        }

        val tracks = PersonTracker().tracks(frames = frames, renderedPixelSize = size)

        assertEquals(listOf(10, 10), tracks.map { it.frames.size })
        assertEquals(List(10) { 0.2f }, hipXs(tracks[0]))
        assertEquals(List(10) { 0.7f }, hipXs(tracks[1]))
    }

    /** The model lists people in whatever order it likes; a person's track follows the person. */
    @Test
    fun testTheOrderTheModelListsPeopleInDoesNotSwapTracks() {
        val frames = (0 until 10).map { index ->
            val left = person(index, x = 0.2f)
            val right = person(index, x = 0.7f)
            frame(index, if (index % 2 == 0) listOf(left, right) else listOf(right, left))
        }

        val tracks = PersonTracker().tracks(frames = frames, renderedPixelSize = size)

        assertEquals(2, tracks.size)
        assertEquals(List(10) { 0.2f }, hipXs(tracks[0]))
        assertEquals(List(10) { 0.7f }, hipXs(tracks[1]))
    }

    /**
     * Lost for half a second and found 500 px (1.5 body sizes) further on, with no overlap left between the boxes:
     * within reach (0.5 + 3 × 0.5 = 2 body sizes), so the same person. The frames they were lost in stay in the track,
     * with no pose.
     */
    @Test
    fun testSomeoneLostBrieflyAndFoundFurtherOnStaysOneTrack() {
        val frames = (0 until 10).map { index ->
            when (index) {
                in 0..4 -> frame(index, listOf(person(index, x = 0.3f)))
                9 -> frame(index, listOf(person(index, x = 0.8f)))
                else -> frame(index, emptyList())
            }
        }

        val tracks = PersonTracker().tracks(frames = frames, renderedPixelSize = size)

        assertEquals(1, tracks.size)
        assertEquals(frames.map { it.timestamp }, tracks[0].frames.map { it.timestamp })
        assertEquals(
            listOf(false, false, false, false, false, true, true, true, true, false),
            tracks[0].frames.map { it.keypoints.isEmpty() },
        )
    }

    /**
     * Gone for longer than the one-second gap, they come back as someone new, even in the same spot: telling a
     * returning person from another arriving there is beyond position alone.
     */
    @Test
    fun testSomeoneGoneLongerThanTheGapComesBackAsANewTrack() {
        val frames = (0 until 17).map { index ->
            frame(index, if (index <= 4 || index == 16) listOf(person(index, x = 0.5f)) else emptyList())
        }

        val tracks = PersonTracker().tracks(frames = frames, renderedPixelSize = size)

        assertEquals(listOf(5, 1), tracks.map { it.frames.size })
    }

    /**
     * Someone appearing 800 px (about 2.4 body sizes) from where the only other person vanished a tenth of a second
     * earlier is out of reach (0.5 + 3 × 0.1 = 0.8): a new person.
     */
    @Test
    fun testSomeoneAppearingOutOfReachIsANewTrack() {
        val frames = (0 until 10).map { index ->
            frame(index, listOf(person(index, x = if (index < 5) 0.1f else 0.9f)))
        }

        val tracks = PersonTracker().tracks(frames = frames, renderedPixelSize = size)

        assertEquals(listOf(5, 5), tracks.map { it.frames.size })
        assertEquals(0.5, tracks[1].frames.firstOrNull()?.timestamp ?: -1.0, 1e-9)
    }

    /**
     * A tiny background bystander cannot link to a foreground athlete at the same spot when their box areas differ by
     * more than `maximumAreaRatio`, preventing bystander tracks from hijacking a landing athlete (even when the
     * smaller box overlaps by >= `minimumOverlap`).
     */
    @Test
    fun testCrossScaleDetectionsDoNotLinkAcrossBystanderAndAthlete() {
        // torso 0.05 vs 0.11 at the same center: IoU = 0.207 >= 0.15 and distance = 0,
        // but area ratio = 4.84 > maximumAreaRatio (3.0), so neither overlap nor reach may link them.
        val frames = listOf(
            frame(0, listOf(fixture(PoseFixture.body(index = 0, hip = 0.5f to 0.5f, torso = 0.05f).keypoints))),
            frame(1, listOf(fixture(PoseFixture.body(index = 1, hip = 0.5f to 0.5f, torso = 0.11f).keypoints))),
        )

        val tracks = PersonTracker().tracks(frames = frames, renderedPixelSize = size)

        assertEquals(2, tracks.size)
        assertEquals(listOf(1, 1), tracks.map { it.frames.size })
    }

    /**
     * A track seen on the immediately preceding frame keeps its moving athlete instead of losing them to a stale track
     * that vanished earlier at a higher-overlap position.
     */
    @Test
    fun testActiveTrackBeatsStaleTrackAtDestination() {
        // Frame 0: Track 0 at x = 0.50 (stale ghost) and Track 1 at x = 0.32 (active athlete).
        // Frame 1: Track 0 disappears; Track 1 moves to x = 0.38 (IoU 0.25 with 0.32).
        // Frame 2: Athlete moves to x = 0.45, which overlaps stale Track 0 (0.50, IoU 0.33) more than active
        // Track 1 (0.38, IoU 0.18), yet stays on Track 1 because Track 1 is recent.
        val frames = listOf(
            frame(0, listOf(person(0, x = 0.50f), person(0, x = 0.32f))),
            frame(1, listOf(person(1, x = 0.38f))),
            frame(2, listOf(person(2, x = 0.45f))),
        )

        val tracks = PersonTracker().tracks(frames = frames, renderedPixelSize = size)

        assertEquals(2, tracks.size)
        assertEquals(1, tracks[0].frames.size)
        assertEquals(3, tracks[1].frames.size)
        assertEquals(listOf(0.32f, 0.38f, 0.45f), hipXs(tracks[1]))
    }

    // Fixtures

    private fun person(index: Int, x: Float, y: Float = 0.5f): DetectedPerson =
        fixture(PoseFixture.body(index = index, hip = x to y).keypoints)

    private fun frame(index: Int, people: List<DetectedPerson>): MultiPoseFrame = MultiPoseFrame(
        frameIndex = index * 3,
        timestamp = index.toDouble() * PoseFixture.frameInterval,
        people = people,
    )

    /** The hip midpoint's x in each frame the person was seen in, rounded to keep float noise out. */
    private fun hipXs(track: PoseTrack): List<Float> = track.frames.mapNotNull { frame ->
        val hips = frame.keypoints.filter { it.name.endsWith("_hip") }
        if (hips.size != 2) return@mapNotNull null
        ((hips[0].x + hips[1].x) / 2 * 100).toDouble().roundedAwayFromZero().toFloat() / 100
    }

    /**
     * A fixture pose as one person the model found, boxed around its confident joints (or every joint, when none is
     * confident): the pose part's `DetectedPerson.fixture` test helper, copied privately so this file compiles without
     * that part.
     */
    private fun fixture(keypoints: List<PoseKeypoint>, score: Float = 0.9f): DetectedPerson {
        val confident = keypoints.filter { it.confidence > PoseKeypoint.confidenceThreshold }
        val points = confident.ifEmpty { keypoints }
        return DetectedPerson(
            score = score,
            box = NormalizedRect(
                minX = points.minOfOrNull { it.x } ?: 0f,
                maxX = points.maxOfOrNull { it.x } ?: 0f,
                minY = points.minOfOrNull { it.y } ?: 0f,
                maxY = points.maxOfOrNull { it.y } ?: 0f,
            ),
            keypoints = keypoints,
        )
    }

    /** The pose part's `PoseFixture.body` test helper, copied privately so this file compiles without that part. */
    private object PoseFixture {
        /** 30 fps sampled at the pipeline's stride of 3. */
        const val frameInterval: TimeInterval = 0.1

        /** Where each joint of a standing athlete sits relative to the hip midpoint, in torso lengths, y down. */
        private val standingLayout: Map<String, Pair<Float, Float>> = mapOf(
            "nose" to (0f to -1.4f), "left_eye" to (-0.1f to -1.5f), "right_eye" to (0.1f to -1.5f),
            "left_ear" to (-0.2f to -1.45f), "right_ear" to (0.2f to -1.45f),
            "left_shoulder" to (-0.4f to -1f), "right_shoulder" to (0.4f to -1f),
            "left_elbow" to (-0.5f to -0.5f), "right_elbow" to (0.5f to -0.5f),
            "left_wrist" to (-0.5f to 0f), "right_wrist" to (0.5f to 0f),
            "left_hip" to (-0.25f to 0f), "right_hip" to (0.25f to 0f),
            "left_knee" to (-0.25f to 0.9f), "right_knee" to (0.25f to 0.9f),
            "left_ankle" to (-0.25f to 1.8f), "right_ankle" to (0.25f to 1.8f),
        )

        /** A whole athlete with every joint confident, laid out around the hip midpoint [hip], torso 0.1 long. */
        fun body(index: Int, hip: Pair<Float, Float>, torso: Float = 0.1f): PoseFrameResult {
            val keypoints = PoseKeypoint.names.map { name ->
                val layout = standingLayout[name] ?: (0f to 0f)
                PoseKeypoint(
                    name = name,
                    y = hip.second + layout.second * torso,
                    x = hip.first + layout.first * torso,
                    confidence = 0.9f,
                )
            }
            return PoseFrameResult(
                frameIndex = index * 3,
                timestamp = index.toDouble() * frameInterval,
                keypoints = keypoints,
            )
        }
    }
}
