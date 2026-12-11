package com.hoiekim.turnip.livepose

import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.livepose.LivePoseThermalPolicy.Response
import com.hoiekim.turnip.pose.LetterboxMapping
import com.hoiekim.turnip.pose.MultiPoseFrame
import com.hoiekim.turnip.pose.PoseError
import com.hoiekim.turnip.pose.PoseInputPreparer
import com.hoiekim.turnip.pose.PoseKeypoint
import com.hoiekim.turnip.pose.PoseModelInput
import com.hoiekim.turnip.pose.VideoFrameSampler
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.round

/**
 * The live pose path's pure pieces (docs/LIVE_POSE.md "Tradeoffs recorded"): the frame gate, the queue bound and
 * drop policy, the timestamp offset, the thermal policy, the keypoint rotation and the channel hand-off. The capture
 * side itself needs a device.
 */
class LivePoseTests {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Before
    fun setUp() {
        AppDirectories.useRootForTests(temporaryFolder.root)
    }

    @After
    fun tearDown() {
        AppDirectories.useRootForTests(null)
    }

    // region Bounded queue

    @Test
    fun testQueueIsFIFOAndDropsOldestOnOverflow() {
        val queue = BoundedSampleQueue<Int>(capacity = 3)

        assertNull(queue.push(1))
        assertNull(queue.push(2))
        assertNull(queue.push(3))
        assertEquals("the oldest element is the one shed", 1, queue.push(4))
        assertEquals(2, queue.push(5))

        assertEquals(2, queue.dropCount)
        assertEquals(5, queue.pushCount)
        assertEquals(3, queue.pop())
        assertEquals(4, queue.pop())
        assertEquals(5, queue.pop())
        assertNull(queue.pop())
    }

    @Test
    fun testQueueTracksItsHighWaterMark() {
        val queue = BoundedSampleQueue<Int>(capacity = 10)

        queue.push(1)
        queue.push(2)
        queue.push(3)
        queue.pop()
        queue.pop()
        queue.push(4)

        assertEquals("max depth is the deepest the queue ever got, not its current size", 3, queue.maxDepth)
        assertEquals(0, queue.dropCount)
    }

    // endregion

    // region Thermal policy

    @Test
    fun testThermalPolicyHalvesAtSeriousAndStopsAtCritical() {
        assertEquals(LivePoseThermalPolicy.Response.normal, LivePoseThermalPolicy.response(ThermalState.nominal))
        assertEquals(LivePoseThermalPolicy.Response.normal, LivePoseThermalPolicy.response(ThermalState.fair))
        assertEquals(LivePoseThermalPolicy.Response.halved, LivePoseThermalPolicy.response(ThermalState.serious))
        assertEquals(LivePoseThermalPolicy.Response.stopped, LivePoseThermalPolicy.response(ThermalState.critical))

        assertEquals(0.1, LivePoseThermalPolicy.sampleInterval(base = 0.1, response = Response.normal))
        assertEquals(0.2, LivePoseThermalPolicy.sampleInterval(base = 0.1, response = Response.halved))
        assertNull(LivePoseThermalPolicy.sampleInterval(base = 0.1, response = Response.stopped))
    }

    // endregion

    // region Frame gate

    /** The default interval is the file sampler's rate, so the two paths sample alike. */
    @Test
    fun testGateDefaultsToTheFileSamplerRate() {
        assertEquals(1.0 / VideoFrameSampler.targetSamplesPerSecond.toDouble(), LivePoseFrameGate.defaultInterval, 0.0)
    }

    /**
     * 240 fps frames, 4.1667 ms apart: the gate keeps one per 100 ms and is insensitive to the per-frame jitter that
     * a frame-counting stride would compound.
     */
    @Test
    fun testGateKeepsTenPerSecondAt240fps() {
        val gate = LivePoseFrameGate()
        val frameDuration = 1.0 / 240
        val kept = (0 until 480).filter { frame -> gate.admits(presentationTime = frame.toDouble() * frameDuration) }

        assertEquals("two seconds at 10 samples/sec", 20, kept.size)
        assertEquals(0, kept.first())
        // Every kept frame is 24 frames after the last, the stride the file path uses at 240 fps.
        for ((earlier, later) in kept.zipWithNext()) {
            assertEquals("kept frames $earlier and $later are not one slot apart", 24, later - earlier)
        }
    }

    /**
     * Skipped frames do not shift the grid: when the capture output discards the frames after a kept one, the next
     * kept frame is still the one at the next slot.
     */
    @Test
    fun testGateStaysOnItsGridWhenFramesAreSkipped() {
        val gate = LivePoseFrameGate(baseInterval = 0.1)

        assertTrue(gate.admits(presentationTime = 0.0))
        // The frames at 0.004..0.03 were discarded while frame 0 was being preprocessed.
        assertFalse(gate.admits(presentationTime = 0.033))
        assertFalse(gate.admits(presentationTime = 0.096))
        assertTrue(gate.admits(presentationTime = 0.104))
        // Still anchored at 0: the next slot is 0.2, not 0.204.
        assertFalse(gate.admits(presentationTime = 0.196))
        assertTrue(gate.admits(presentationTime = 0.2))
    }

    /** A gap longer than one interval re-anchors instead of admitting a burst to catch up. */
    @Test
    fun testGateReanchorsAfterAGapInsteadOfBursting() {
        val gate = LivePoseFrameGate(baseInterval = 0.1)

        assertTrue(gate.admits(presentationTime = 0.0))
        assertTrue(gate.admits(presentationTime = 1.0))
        assertFalse(
            "a burst of catch-up samples is what a queue drains into",
            gate.admits(presentationTime = 1.004),
        )
        assertFalse(gate.admits(presentationTime = 1.096))
        assertTrue(gate.admits(presentationTime = 1.1))
    }

    @Test
    fun testGateDoublesItsIntervalUnderSeriousAndStopsUnderCritical() {
        val gate = LivePoseFrameGate(baseInterval = 0.1)

        assertTrue(gate.admits(presentationTime = 0.0))
        gate.thermal = LivePoseThermalPolicy.Response.halved
        assertFalse(gate.admits(presentationTime = 0.1))
        assertTrue(gate.admits(presentationTime = 0.2))
        gate.thermal = LivePoseThermalPolicy.Response.stopped
        assertNull(gate.currentInterval)
        // stride(from: 0.3, through: 2.0, by: 0.1)
        var step = 0
        while (true) {
            val time = 0.3 + step * 0.1
            if (time > 2.0 + 1e-9) break
            assertFalse("t=$time: nothing is kept under critical", gate.admits(presentationTime = time))
            step += 1
        }
        gate.thermal = LivePoseThermalPolicy.Response.normal
        assertTrue("sampling resumes when the state cools", gate.admits(presentationTime = 2.1))
    }

    // endregion

    // region Thermal stop latch

    /**
     * A thermal stop is terminal for the recording (#203): once `apply` sees `stopped`, later cool-down responses
     * must not revive the gate. The serious-time accounting below the latch still closes, so `secondsAtSerious` stays
     * accurate for the rejected outcome.
     */
    @Test
    fun testThermalStopStaysLatchedWhenTheDeviceCools() {
        val channel = LivePoseSampleChannel(capacity = 10)
        val recording = LivePoseRecording(inference = { emptyList() }, channel = channel)
        val session = LivePoseFrameTap.Session(
            recording = recording,
            preparer = PoseInputPreparer(longSide = 256),
            frameRate = 30.0,
            rotationDegrees = 0,
            gate = LivePoseFrameGate(baseInterval = 0.1),
        )

        session.apply(LivePoseThermalPolicy.Response.halved, now = 0.0)
        assertEquals(0.2, session.gate.currentInterval)
        session.apply(LivePoseThermalPolicy.Response.stopped, now = 1.0)
        assertNull(session.gate.currentInterval)
        assertTrue(session.metrics.stoppedForThermal)
        session.apply(LivePoseThermalPolicy.Response.halved, now = 2.0)
        assertNull("cooling to serious must not revive sampling", session.gate.currentInterval)
        session.apply(LivePoseThermalPolicy.Response.normal, now = 3.0)
        assertNull("cooling to normal must not revive sampling", session.gate.currentInterval)
        // Serious windows [0, 1] and [2, 3]: the latch must not disturb them.
        assertEquals(2.0, session.metrics.secondsAtSerious, 1e-9)

        session.recording.finish(metrics = session.metrics)
        // Not in the Swift test: wait for the drain so it does not outlive this test's scratch directory.
        runBlocking { session.recording.outcome() }.results.discard()
    }

    // endregion

    // region Timestamp anchor

    @Test
    fun testAnchorRebasesOntoTheFirstTimestampItSees() {
        val anchor = LivePoseTimestampAnchor()

        assertNull(anchor.anchor)
        assertEquals(0.0, anchor.fileRelative(1234.5), 0.0)
        assertEquals(1234.5, anchor.anchor)
        assertEquals(0.1, anchor.fileRelative(1234.6), 1e-9)
        assertEquals(3.0, anchor.fileRelative(1237.5), 1e-9)
    }

    // endregion

    // region Keypoint rotation

    @Test
    fun testRelativeDegreesWrapsAround() {
        assertEquals(90, LivePoseKeypointRotation.relativeDegrees(producer = 0, consumer = 90))
        assertEquals(270, LivePoseKeypointRotation.relativeDegrees(producer = 90, consumer = 0))
        assertEquals(0, LivePoseKeypointRotation.relativeDegrees(producer = 180, consumer = 180))
        assertEquals(180, LivePoseKeypointRotation.relativeDegrees(producer = 270, consumer = 90))
    }

    /**
     * A joint near the top-left of a landscape sensor frame lands near the top-right after the quarter-turn
     * clockwise that makes the frame portrait; the other turns follow.
     */
    @Test
    fun testRotatedPointFollowsAClockwiseQuarterTurn() {
        val (x90, y90) = LivePoseKeypointRotation.rotatedPoint(x = 0.1f, y = 0.2f, degrees = 90)
        assertEquals(0.8f, x90, 1e-6f)
        assertEquals(0.1f, y90, 1e-6f)

        val (x180, y180) = LivePoseKeypointRotation.rotatedPoint(x = 0.1f, y = 0.2f, degrees = 180)
        assertEquals(0.9f, x180, 1e-6f)
        assertEquals(0.8f, y180, 1e-6f)

        val (x270, y270) = LivePoseKeypointRotation.rotatedPoint(x = 0.1f, y = 0.2f, degrees = 270)
        assertEquals(0.2f, x270, 1e-6f)
        assertEquals(0.9f, y270, 1e-6f)

        val fullTurn = LivePoseKeypointRotation.rotatedPoint(x = 0.1f, y = 0.2f, degrees = 360)
        assertEquals(0.1f, fullTurn.x, 0f)
        assertEquals(0.2f, fullTurn.y, 0f)
    }

    /** Four quarter-turns compose to the identity, which pins the four cases against each other. */
    @Test
    fun testFourQuarterTurnsComposeToIdentity() {
        var point = LivePoseKeypointRotation.Point(x = 0.3f, y = 0.7f)
        repeat(4) {
            point = LivePoseKeypointRotation.rotatedPoint(x = point.x, y = point.y, degrees = 90)
        }
        assertEquals(0.3f, point.x, 1e-6f)
        assertEquals(0.7f, point.y, 1e-6f)
    }

    @Test
    fun testRotatedKeypointsKeepNameAndConfidence() {
        val source = listOf(PoseKeypoint(name = "nose", y = 0.2f, x = 0.1f, confidence = 0.85f))

        val rotated = LivePoseKeypointRotation.rotated(source, degrees = 90)

        assertEquals(1, rotated.size)
        assertEquals("nose", rotated[0].name)
        assertEquals(0.85f, rotated[0].confidence, 0f)
        assertEquals(0.8f, rotated[0].x, 1e-6f)
        assertEquals(0.1f, rotated[0].y, 1e-6f)
    }

    // endregion

    // region Metrics

    @Test
    fun testMetricsSummaryLeadsWithTheGateFigures() {
        val metrics = LivePoseMetrics()
        metrics.framesKept = 1800
        metrics.framesInferred = 1798
        metrics.recordingDuration = 180.0
        metrics.queueDrops = 2
        metrics.maxQueueDepth = 5
        metrics.lateFrameDrops = 3
        metrics.preprocess = metrics.preprocess.record(0.006)
        metrics.inference = metrics.inference.record(0.040)
        metrics.inference = metrics.inference.record(0.060)

        val line = metrics.summaryLine

        assertEquals(10.0, metrics.samplesPerSecond, 1e-9)
        assertTrue(line, line.startsWith("Live: 1800 samples in 180.0 s (10.0/s)"))
        assertTrue(line, line.contains("inferred 1798"))
        assertTrue(line, line.contains("queue drops 2 (max depth 5)"))
        assertTrue(line, line.contains("late frames 3"))
        assertTrue(line, line.contains("preprocess 6.0 ms avg / 6.0 max"))
        assertTrue(line, line.contains("inference 50.0 ms avg / 60.0 max"))
        assertFalse(line, line.contains("cancelled"))
        assertFalse(line, line.contains("critical"))
    }

    @Test
    fun testMetricsSummaryNamesTheAbnormalEndings() {
        val metrics = LivePoseMetrics()
        metrics.stoppedForThermal = true
        metrics.wasCancelled = true
        metrics.preprocessFailures = 1

        val line = metrics.summaryLine

        assertTrue(line, line.contains("stopped: critical thermal state"))
        assertTrue(line, line.contains("cancelled"))
        assertTrue(line, line.contains("preprocess failures 1"))
        assertEquals("no duration means no rate, not a division by zero", 0.0, metrics.samplesPerSecond, 0.0)
    }

    // endregion

    // region Channel

    @Test
    fun testChannelDeliversInOrderAndDrainsAfterFinish() = runTest {
        val channel = LivePoseSampleChannel(capacity = 10)
        for (index in 0 until 3) {
            channel.push(sample(index))
        }
        channel.finish()

        val received = mutableListOf<Int>()
        while (true) {
            val next = channel.next() ?: break
            received.add(next.frameIndex)
        }

        assertEquals("finish() lets the consumer drain what was queued", listOf(0, 1, 2), received)
        assertFalse(channel.isCancelled)
        assertEquals(LivePoseSampleChannel.Stats(dropCount = 0, maxDepth = 3, pushCount = 3), channel.stats)
    }

    @Test
    fun testChannelWakesAParkedConsumerWithTheNextPush() = runTest {
        val channel = LivePoseSampleChannel(capacity = 10)

        val consumer = async { channel.next()?.frameIndex }
        // Let the consumer park before anything is pushed. If it had not parked yet, push() would simply queue and
        // next() would find the element — either way the assertion holds.
        delay(20)
        channel.push(sample(7))

        val received = consumer.await()
        assertEquals(7, received)
    }

    @Test
    fun testChannelCancelDropsWhatIsQueued() = runTest {
        val channel = LivePoseSampleChannel(capacity = 10)
        channel.push(sample(0))
        channel.push(sample(1))

        channel.cancel()
        channel.push(sample(2))

        val next = channel.next()
        assertNull("cancel() discards queued samples and refuses later ones", next)
        assertTrue(channel.isCancelled)
        assertEquals("a push after cancel is not counted as queued work", 2, channel.stats.pushCount)
    }

    @Test
    fun testChannelShedsTheOldestSampleWhenFull() = runTest {
        val channel = LivePoseSampleChannel(capacity = 2)
        channel.push(sample(0))
        channel.push(sample(1))
        channel.push(sample(2))
        channel.finish()

        val received = mutableListOf<Int>()
        while (true) {
            val next = channel.next() ?: break
            received.add(next.frameIndex)
        }

        assertEquals(listOf(1, 2), received)
        assertEquals(1, channel.stats.dropCount)
        assertEquals(2, channel.stats.maxDepth)
    }

    // endregion

    // region Recording (drain loop)

    @Test
    fun testRecordingScoresEverySampleInOrderAndMergesMetrics() = runBlocking {
        val channel = LivePoseSampleChannel(capacity = 10)
        val streamed = StreamedResults()
        // Queued before the consumer exists, so the queue's high-water mark is deterministic: a parked consumer takes
        // a push directly and it never counts as depth.
        for (index in 0 until 3) {
            channel.push(sample(index))
        }
        val recording = LivePoseRecording(
            inference = {
                listOf(fixturePerson(listOf(PoseKeypoint(name = "nose", y = 0.2f, x = 0.1f, confidence = 0.9f))))
            },
            channel = channel,
            onResult = { result -> streamed.append(result) },
        )
        val producer = LivePoseMetrics()
        producer.recordingDuration = 0.3
        recording.finish(metrics = producer)

        val outcome = recording.outcome()
        val frames = outcome.results.loadAll()

        assertEquals(listOf(0, 1, 2), frames.map { it.frameIndex })
        // Each result also went to the live consumer, unmodified, as it was scored.
        assertEquals(listOf(0, 1, 2), streamed.frameIndices)
        assertEquals(0.1f, streamed.firstKeypointX, 1e-6f)
        assertEquals(listOf(0.0, 0.1, 0.2), frames.map { it.timestamp })
        assertNull(outcome.errorMessage)
        assertFalse(outcome.metrics.wasCancelled)
        assertEquals("the capture side's figures survive the merge", 0.3, outcome.metrics.recordingDuration, 0.0)
        assertEquals("kept is what the queue accepted", 3, outcome.metrics.framesKept)
        assertEquals(3, outcome.metrics.framesInferred)
        assertEquals(3, outcome.metrics.inference.count)
        assertEquals(3, outcome.metrics.maxQueueDepth)
        // Keypoints pass through the drain unmodified: uprighting happens in PoseInputPreparer, before inference, not
        // as a post-hoc rotation here.
        assertEquals(0.1f, frames[0].primary.keypoints[0].x, 1e-6f)
        assertEquals(0.2f, frames[0].primary.keypoints[0].y, 1e-6f)
        assertEquals("everyone found is kept for the hand-off", 1, frames[0].people.size)
    }

    /**
     * A model failure is a reviewable ending, not an abandoned one: the error is reported and `wasCancelled` stays
     * false so the camera screen presents the review instead of skipping it.
     */
    @Test
    fun testRecordingReportsAnInferenceFailureWithoutClaimingCancellation() = runBlocking {
        val channel = LivePoseSampleChannel(capacity = 10)
        val recording = LivePoseRecording(
            inference = { input ->
                if (input.tensor.isNotEmpty()) throw PoseError.InferenceFailed("op unsupported")
                emptyList()
            },
            channel = channel,
        )
        channel.push(sample(0))
        channel.push(
            LivePoseSample(
                frameIndex = 1,
                timestamp = 0.1,
                input = PoseModelInput(tensor = byteArrayOf(1), mapping = sample(0).input.mapping),
            ),
        )
        channel.push(sample(2))
        recording.finish(metrics = LivePoseMetrics())

        val outcome = recording.outcome()
        val frames = outcome.results.loadAll()

        assertEquals("scoring stops at the failure", listOf(0), frames.map { it.frameIndex })
        assertEquals("Pose inference failed: op unsupported", outcome.errorMessage)
        assertFalse(outcome.metrics.wasCancelled)
        assertEquals(1, outcome.metrics.framesInferred)
    }

    @Test
    fun testRecordingCancelledMidDrainIsMarkedCancelled() = runBlocking {
        val channel = LivePoseSampleChannel(capacity = 10)
        val recording = LivePoseRecording(inference = { emptyList() }, channel = channel)
        val producer = LivePoseMetrics()
        producer.framesDelivered = 5
        recording.cancel(metrics = producer)

        val outcome = recording.outcome()

        assertTrue(outcome.metrics.wasCancelled)
        assertNull(outcome.errorMessage)
        assertEquals("what the capture side measured is kept", 5, outcome.metrics.framesDelivered)
        assertTrue(outcome.results.isEmpty)
    }

    /**
     * Stop can land while the capture queue is still letterboxing a frame the gate admitted: the queue closes first
     * and that frame's push is refused. It was never queued, so it must not count as a kept sample the model failed
     * to score, or a fully scored take falls back to Processing.
     */
    @Test
    fun testASampleRefusedAfterStopDoesNotCountAgainstCoverage() = runBlocking {
        val channel = LivePoseSampleChannel(capacity = 10)
        val recording = LivePoseRecording(inference = { emptyList() }, channel = channel)
        for (index in 0 until 3) {
            channel.push(sample(index))
        }
        val producer = LivePoseMetrics()
        producer.framesDelivered = 3
        producer.recordingDuration = 0.2
        recording.finish(metrics = producer)
        channel.push(sample(3))

        val outcome = recording.outcome()
        val frames = outcome.results.loadAll()

        assertEquals(listOf(0, 1, 2), frames.map { it.frameIndex })
        assertEquals("the refused push is not a kept sample", 3, outcome.metrics.framesKept)
        assertEquals(3, outcome.metrics.framesInferred)
        assertTrue("every sample the queue accepted was scored", LivePoseCoverage.isComplete(outcome))
    }

    // endregion

    // region Coverage

    /**
     * A clean 3 s take at 10 samples/s lays down 31 grid slots; 29 or more scored counts as complete, since the
     * first and last slots can straddle the file's own start and end.
     */
    @Test
    fun testCoverageAcceptsACleanRecordingWithinTheSampleTolerance() {
        assertEquals(31, LivePoseCoverage.expectedSamples(duration = 3.0))
        assertEquals(0, LivePoseCoverage.expectedSamples(duration = 0.0))

        assertTrue(LivePoseCoverage.isComplete(outcome(kept = 31, inferred = 31, duration = 3.0)))
        assertTrue(LivePoseCoverage.isComplete(outcome(kept = 29, inferred = 29, duration = 3.0)))
        assertFalse(
            "three missing slots is a gap the detector would feel",
            LivePoseCoverage.isComplete(outcome(kept = 28, inferred = 28, duration = 3.0)),
        )
    }

    /** Every way a recording can fall short of the file path sends it through Processing. */
    @Test
    fun testCoverageRejectsEveryIncompleteEnding() {
        val clean = outcome(kept = 31, inferred = 31, duration = 3.0)
        assertTrue(
            "the baseline must pass for the rejections to mean anything",
            LivePoseCoverage.isComplete(clean),
        )

        val rejected: List<Pair<String, LivePoseOutcome>> = listOf(
            "a queue drop" to outcome(kept = 31, inferred = 31, duration = 3.0) { it.queueDrops = 1 },
            "a preprocess failure" to outcome(kept = 31, inferred = 31, duration = 3.0) { it.preprocessFailures = 1 },
            "a thermal stop" to outcome(kept = 31, inferred = 31, duration = 3.0) { it.stoppedForThermal = true },
            "time at serious" to outcome(kept = 31, inferred = 31, duration = 3.0) { it.secondsAtSerious = 0.5 },
            "cancellation" to outcome(kept = 31, inferred = 31, duration = 3.0) { it.wasCancelled = true },
            "a kept sample never scored" to outcome(kept = 31, inferred = 30, duration = 3.0),
            "an inference error" to outcome(kept = 31, inferred = 31, duration = 3.0, errorMessage = "op unsupported"),
            "nothing scored" to outcome(kept = 0, inferred = 0, duration = 0.0),
        )
        for ((reason, outcome) in rejected) {
            assertFalse("$reason must send the take through Processing", LivePoseCoverage.isComplete(outcome))
        }
    }

    /**
     * The sensor is landscape; a portrait movie connection turns it a quarter-turn, so the size the live keypoints
     * are normalized against transposes.
     */
    @Test
    fun testRenderedPixelSizeTransposesForAQuarterTurn() {
        assertEquals(
            CGSize(width = 1080.0, height = 1920.0),
            LivePoseCoverage.renderedPixelSize(sensorWidth = 1920, sensorHeight = 1080, movieRotationDegrees = 90),
        )
        assertEquals(
            CGSize(width = 1080.0, height = 1920.0),
            LivePoseCoverage.renderedPixelSize(sensorWidth = 1920, sensorHeight = 1080, movieRotationDegrees = 270),
        )
        assertEquals(
            CGSize(width = 1920.0, height = 1080.0),
            LivePoseCoverage.renderedPixelSize(sensorWidth = 1920, sensorHeight = 1080, movieRotationDegrees = 0),
        )
        assertEquals(
            CGSize(width = 1920.0, height = 1080.0),
            LivePoseCoverage.renderedPixelSize(sensorWidth = 1920, sensorHeight = 1080, movieRotationDegrees = 180),
        )
    }

    // endregion

    // region Overlay geometry

    /**
     * Only confident joints are drawn, and a limb needs both of its joints; the conversion the caller supplies is
     * applied to every emitted point.
     */
    @Test
    fun testOverlayGeometryDrawsConfidentJointsAndFullyConfidentLimbs() {
        val keypoints = listOf(
            PoseKeypoint(name = "left_shoulder", y = 0.2f, x = 0.1f, confidence = 0.9f),
            PoseKeypoint(name = "right_shoulder", y = 0.2f, x = 0.3f, confidence = 0.9f),
            PoseKeypoint(name = "left_elbow", y = 0.4f, x = 0.05f, confidence = 0.1f),
            PoseKeypoint(name = "left_hip", y = 0.5f, x = 0.12f, confidence = 0.8f),
        )

        // Rounded: a `Float` 0.1 widened to `Double` is 0.10000000149, and the assertion is about which points are
        // emitted, not about the widening.
        val geometry = LivePoseOverlayGeometry(keypoints = keypoints) { keypoint ->
            CGPoint(x = round(keypoint.x.toDouble() * 100), y = round(keypoint.y.toDouble() * 100))
        }

        assertEquals("the low-confidence elbow is not drawn", 3, geometry.joints.size)
        assertEquals(CGPoint(x = 10.0, y = 20.0), geometry.joints[0])
        assertEquals(
            "shoulder-shoulder and left shoulder-hip are drawable; shoulder-elbow is not",
            listOf(
                LivePoseOverlayGeometry.Limb(start = CGPoint(x = 10.0, y = 20.0), end = CGPoint(x = 30.0, y = 20.0)),
                LivePoseOverlayGeometry.Limb(start = CGPoint(x = 10.0, y = 20.0), end = CGPoint(x = 12.0, y = 50.0)),
            ),
            geometry.limbs,
        )
    }

    // endregion

    // region Fixtures

    /**
     * A recording outcome with the figures the coverage rule reads, plus any single-field override for the rejection
     * cases.
     */
    private fun outcome(
        kept: Int,
        inferred: Int,
        duration: TimeInterval,
        errorMessage: String? = null,
        adjust: (LivePoseMetrics) -> Unit = {},
    ): LivePoseOutcome {
        val metrics = LivePoseMetrics()
        metrics.framesKept = kept
        metrics.framesInferred = inferred
        metrics.recordingDuration = duration
        adjust(metrics)
        return LivePoseOutcome(results = PoseFrameStore(), metrics = metrics, errorMessage = errorMessage)
    }

    /**
     * Collects what the recording's live result handler receives. A class with a lock: the handler is synchronous
     * and called from the drain's coroutine.
     */
    private class StreamedResults {
        private val lock = Any()
        private val results = mutableListOf<MultiPoseFrame>()

        fun append(result: MultiPoseFrame) {
            synchronized(lock) { results.add(result) }
        }

        val frameIndices: List<Int>
            get() = synchronized(lock) { results.map { it.frameIndex } }

        val firstKeypointX: Float
            get() = synchronized(lock) { results.firstOrNull()?.primary?.keypoints?.firstOrNull()?.x ?: Float.NaN }
    }

    private fun sample(index: Int): LivePoseSample = LivePoseSample(
        frameIndex = index,
        timestamp = index.toDouble() / 10,
        input = PoseModelInput(
            tensor = ByteArray(0),
            mapping = LetterboxMapping(
                scale = 1.0,
                offsetX = 0.0,
                offsetY = 0.0,
                inputSize = CGSize(width = 256.0, height = 256.0),
                sourceExtent = CGRect(x = 0.0, y = 0.0, width = 256.0, height = 256.0),
            ),
        ),
    )

    // endregion
}
