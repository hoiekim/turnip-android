package com.hoiekim.turnip.cliplist

import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.LabelOrigin
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.pose.LabColor
import com.hoiekim.turnip.pose.PoseFixture
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseKeypoint
import com.hoiekim.turnip.pose.TorsoSample
import com.hoiekim.turnip.processing.ProcessingPipeline
import com.hoiekim.turnip.settings.TurnipSettings
import com.hoiekim.turnip.trickdetection.MotionSample
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickdetection.TrickWindowDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID

// Colour

class LabColorTests {
    @Test
    fun convertsSRGBToLab() {
        val red = LabColor.red(red = 1f, green = 0f, blue = 0f)
        assertEquals(53.24f, red.lightness, 0.05f)
        assertEquals(80.09f, red.greenRed, 0.05f)
        assertEquals(67.20f, red.blueYellow, 0.05f)

        val white = LabColor.red(red = 1f, green = 1f, blue = 1f)
        assertEquals(100f, white.lightness, 0.01f)
        assertEquals(0f, white.greenRed, 0.01f)
        assertEquals(0f, white.blueYellow, 0.01f)

        assertEquals(0f, LabColor.red(red = 0f, green = 0f, blue = 0f).lightness, 0.01f)
    }

    /** A swatch shows the colour it was read as, and a colour picked by hand reads back as itself. */
    @Test
    fun roundTripsThroughCGColor() {
        val color = LabColor.red(red = 0.2f, green = 0.5f, blue = 0.7f)

        val back = LabColor(color.cgColor)
        assertNotNull(back)

        assertTrue(back!!.distance(color) < 0.1f)
    }

    /** One shirt in shade and in sun differs mostly in lightness, so lightness counts half. */
    @Test
    fun lightnessCountsHalfAsMuchAsHue() {
        val base = LabColor(lightness = 50f, greenRed = 10f, blueYellow = 10f)

        assertEquals(5f, base.distance(LabColor(lightness = 60f, greenRed = 10f, blueYellow = 10f)), 0.0001f)
        assertEquals(10f, base.distance(LabColor(lightness = 50f, greenRed = 20f, blueYellow = 10f)), 0.0001f)
    }

    /** A logo or an arm across the chest is outvoted by the shirt around it. */
    @Test
    fun medianIsTakenChannelByChannel() {
        val colors = listOf(
            LabColor(lightness = 10f, greenRed = 50f, blueYellow = -5f),
            LabColor(lightness = 90f, greenRed = 0f, blueYellow = -4f),
            LabColor(lightness = 20f, greenRed = 40f, blueYellow = 30f),
        )

        assertEquals(LabColor(lightness = 20f, greenRed = 40f, blueYellow = -4f), LabColor.median(colors))
        assertNull(LabColor.median(emptyList()))
    }
}

// Torso

class TorsoSampleTests {
    @Test
    fun needsAllFourCornersOfTheTorso() {
        assertNotNull(TorsoSample(frame = PoseFixture.body(index = 0, hip = 0.5f to 0.6f)))
        assertNull(TorsoSample(frame = PoseFixture.body(index = 0, hip = 0.5f to 0.6f, dropped = setOf("right_hip"))))
    }

    /** The grid sits inside the torso, kept in from the shoulders' edges and above the waistband. */
    @Test
    fun readsAGridKeptInsideTheTorso() {
        val sample = TorsoSample(
            timestamp = 0.0,
            leftShoulder = CGPoint(0.4, 0.2),
            rightShoulder = CGPoint(0.6, 0.2),
            leftHip = CGPoint(0.4, 0.6),
            rightHip = CGPoint(0.6, 0.6),
            confidence = 0.9f,
        )

        val points = sample.readingPoints

        assertEquals(25, points.size)
        assertEquals(0.44, points[0].x, 0.0001)
        assertEquals(0.26, points[0].y, 0.0001)
        assertEquals(0.56, points[24].x, 0.0001)
        assertEquals(0.5, points[24].y, 0.0001)
        assertTrue(points.all { it.x in 0.4..0.6 && it.y in 0.2..0.6 })
    }

    /** Upright moments first, then the surest, spread out, inside the window, in time order. */
    @Test
    fun picksUprightSureMomentsSpreadAcrossTheWindow() {
        val frames = listOf(
            torsoFrame(0.5, confidence = 0.99f),
            torsoFrame(1.0, confidence = 0.99f, isUpright = false),
            torsoFrame(1.1, confidence = 0.9f),
            torsoFrame(1.2, confidence = 0.95f),
            torsoFrame(1.4, confidence = 0.6f),
            torsoFrame(2.0, confidence = 0.7f),
        )

        val picks = TorsoSample.picks(frames, TrickWindow(startTime = 1.0, endTime = 3.0))

        assertEquals(listOf(1.2, 2.0), picks.map { it.timestamp })
    }

    @Test
    fun fallsBackToAnInvertedMomentWhenNoneIsUpright() {
        val frames = listOf(torsoFrame(1.0, confidence = 0.9f, isUpright = false))

        assertEquals(
            listOf(1.0),
            TorsoSample.picks(frames, TrickWindow(startTime = 0.0, endTime = 2.0)).map { it.timestamp },
        )
    }

    private fun torsoFrame(time: TimeInterval, confidence: Float, isUpright: Boolean = true): PoseFrameResult {
        val shoulderY = if (isUpright) 0.3f else 0.7f
        val hipY = if (isUpright) 0.6f else 0.4f
        val keypoints = listOf(
            PoseKeypoint(name = "left_shoulder", y = shoulderY, x = 0.4f, confidence = confidence),
            PoseKeypoint(name = "right_shoulder", y = shoulderY, x = 0.6f, confidence = 0.99f),
            PoseKeypoint(name = "left_hip", y = hipY, x = 0.42f, confidence = 0.99f),
            PoseKeypoint(name = "right_hip", y = hipY, x = 0.58f, confidence = 0.99f),
        )
        return PoseFrameResult(frameIndex = (time * 10).toInt(), timestamp = time, keypoints = keypoints)
    }
}

// TorsoColorReaderTests reads a real bitmap: in androidTest (`TorsoColorReaderTests`).

// Filter rules

class ClipFilterTests {
    private val fullFrame = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f)
    private val red = LabColor.red(red = 0.8f, green = 0.1f, blue = 0.1f)
    private val blue = LabColor.red(red = 0.1f, green = 0.2f, blue = 0.8f)

    private fun clip(confidence: Float?): ClipListItem = ClipListItem(
        window = TrickWindow(startTime = 0.0, endTime = 2.0),
        cropRect = fullFrame,
        confidence = confidence,
    )

    @Test
    fun confidenceHidesTheClipsBelowIt() {
        val filter = ClipFilter(minimumConfidence = 0.5f)

        assertTrue(filter.admits(clip(confidence = 0.5f), torsoColor = null))
        assertFalse(filter.admits(clip(confidence = 0.49f), torsoColor = null))
        assertTrue("0 lets every clip through", ClipFilter().admits(clip(confidence = 0f), torsoColor = null))
    }

    /** The user made a clip added by hand, so no filter hides it, whatever its top. */
    @Test
    fun aClipAddedByHandPassesEveryFilter() {
        val filter = ClipFilter(minimumConfidence = 1f, shirtColor = ShirtColorMatch.picked(red))

        assertTrue(filter.admits(clip(confidence = null), torsoColor = TorsoColorReading(color = blue)))
        assertTrue(filter.admits(clip(confidence = null), torsoColor = TorsoColorReading(color = null)))
    }

    @Test
    fun shirtColorKeepsMatchingAndUnreadClipsOnly() {
        val filter = ClipFilter(shirtColor = ShirtColorMatch.picked(red))
        val item = clip(confidence = 0.9f)

        assertTrue(filter.admits(item, torsoColor = TorsoColorReading(color = red)))
        assertFalse(filter.admits(item, torsoColor = TorsoColorReading(color = blue)))
        assertFalse("nothing to match", filter.admits(item, torsoColor = TorsoColorReading(color = null)))
        assertTrue("not read yet", filter.admits(item, torsoColor = null))
    }

    @Test
    fun isActiveWhileEitherFilterIsSet() {
        assertFalse(ClipFilter().isActive)
        assertTrue(ClipFilter(minimumConfidence = 0.1f).isActive)
        assertTrue(ClipFilter(shirtColor = ShirtColorMatch.picked(red)).isActive)
    }

    /**
     * Every clip the user picked as theirs matches the colour read from them, however far apart they are, and one
     * picked clip matches at the default tolerance.
     */
    @Test
    fun aColourReadFromClipsMatchesEveryOneOfThem() {
        // 61 apart, so their median is 30 from each: past the default tolerance.
        val lit = LabColor(lightness = 50f, greenRed = 60f, blueYellow = 40f)
        val shaded = LabColor(lightness = 30f, greenRed = 0f, blueYellow = 40f)
        val sources = mapOf(UUID.randomUUID() to lit, UUID.randomUUID() to shaded)

        val match = ShirtColorMatch.readFrom(sources)
        assertNotNull(match)

        assertEquals(sources.keys, match!!.sourceClipIDs)
        assertEquals(LabColor(lightness = 40f, greenRed = 30f, blueYellow = 40f), match.color)
        assertTrue(sources.values.all(match::matches))
        assertTrue(match.tolerance > ShirtColorMatch.defaultTolerance)
        assertFalse(match.matches(blue))

        val single = ShirtColorMatch.readFrom(mapOf(UUID.randomUUID() to red))
        assertNotNull(single)
        assertEquals(ShirtColorMatch.defaultTolerance, single!!.tolerance, 0f)
        assertNull(ShirtColorMatch.readFrom(emptyMap()))
    }
}

// Confidence

class DetectionConfidenceTests {
    private val detector = TrickWindowDetector()

    @Test
    fun confidenceIsTheShareOfThePeakPastTheSpeedFloor() {
        val floor = detector.minimumSpeed

        assertEquals(0f, detector.confidence(peakSpeed = floor), 0f)
        assertEquals(0f, detector.confidence(peakSpeed = floor / 2), 0f)
        assertEquals(0.5f, detector.confidence(peakSpeed = floor * 2), 0.0001f)
        assertEquals(0.75f, detector.confidence(peakSpeed = floor * 4), 0.0001f)
    }

    /** A faster burst is a surer trick: the slow one is someone walking off. */
    @Test
    fun aFasterBurstIsSurer() {
        val speeds = List(30) { 0f } + List(3) { 5f } + List(30) { 0f } + List(3) { 20f } + List(30) { 0f }
        val samples = speeds.mapIndexed { index, speed ->
            MotionSample(
                startTime = index * PoseFixture.frameInterval,
                endTime = (index + 1) * PoseFixture.frameInterval,
                speed = speed,
            )
        }

        val detected = detector.detect(samples)

        assertEquals(listOf(0.5f, 0.875f), detected.map { it.confidence })
        assertEquals(detector.detectWindows(samples), detected.map { it.window })
    }

    /** The pipeline's clips carry the confidence Clip List's filter reads. */
    @Test
    fun theHeuristicsClipsCarryTheirConfidence() {
        val frames = PoseFixture.bodies(
            hipXPositions = PoseFixture.slide(
                quietFrames = 15,
                start = 0.2f,
                perFrame = 0.2f,
                movingFrames = 6,
                tailFrames = 14,
            ),
        )

        val clips = ProcessingPipeline().detectClips(frames, renderedPixelSize = CGSize(1000.0, 1000.0))

        assertEquals(1, clips.size)
        // 2 torso lengths a frame, 20 a second, against a floor of 2.5.
        assertEquals(0.875f, clips.firstOrNull()?.confidence ?: 0f, 0.01f)
    }
}

// Clip List

/** The tops the fake reader reads. */
private val readRed = LabColor.red(red = 0.8f, green = 0.1f, blue = 0.1f)
private val readBlue = LabColor.red(red = 0.1f, green = 0.2f, blue = 0.8f)

/** What a fake was asked for, in order. */
private class ReadLog {
    val times = mutableListOf<TimeInterval>()

    fun add(time: TimeInterval) {
        times.add(time)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ClipListFilteringTests {
    private val fullFrame: NormalizedRect get() = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f)

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun clip(start: TimeInterval, confidence: Float?): ClipListItem = ClipListItem(
        window = TrickWindow(startTime = start, endTime = start + 2),
        cropRect = fullFrame,
        confidence = confidence,
    )

    /**
     * An athlete standing through 25 s, so every clip has its torso to read. The fake reader reads red before 5 s and
     * from 10 s on, and blue between.
     */
    private fun makeViewModel(
        items: List<ClipListItem>,
        log: ReadLog = ReadLog(),
        exportClip: ExportOneClip = { _, _, _, _ -> File("/tmp/fake.mp4") },
    ): ClipListViewModel = ClipListViewModel(
        items = items,
        poseFrames = (0 until 250).map { PoseFixture.body(index = it, hip = 0.5f to 0.6f) },
        asset = File("/dev/null").toURI(),
        assetIdentifier = "asset-1",
        duration = 30.0,
        assetReader = UnreadableClipAsset,
        exportClip = exportClip,
        saveToPhotos = { url, _ -> url.name },
        recordSaved = { emptyList() },
        storePose = { _, _ -> null },
        readTorsoColor = { samples, _ ->
            val time = samples.firstOrNull()?.timestamp
            if (time == null) {
                null
            } else {
                log.add(time)
                if (time < 5 || time >= 10) readRed else readBlue
            }
        },
        makeDirectory = {
            File(System.getProperty("java.io.tmpdir"), "turnip-test-${UUID.randomUUID().uuidString}")
        },
        settingsProvider = { TurnipSettings() },
        announce = { },
        announceAfterScreenChange = { },
    )

    private fun ClipListViewModel.setMinimumConfidence(value: Float) {
        filter = filter.copy(minimumConfidence = value)
    }

    @Test
    fun theGridNameClipsAndTheCountsTakeOnlyTheClipsShown() {
        val unsure = clip(0.0, confidence = 0.2f)
        val sure = clip(5.0, confidence = 0.9f)
        val byHand = clip(10.0, confidence = null)
        val viewModel = makeViewModel(items = listOf(unsure, sure, byHand))

        viewModel.setMinimumConfidence(0.5f)

        assertEquals(listOf(sure.id, byHand.id), viewModel.clipsToName.map { it.id })
        assertEquals(3, viewModel.allClips.size)
        assertEquals(2, viewModel.unsavedClipCount)
        assertEquals(1, viewModel.clipPosition(sure)?.number)
        assertEquals(2, viewModel.clipPosition(byHand)?.count)
        assertNull("a hidden clip has no place on the grid", viewModel.clipPosition(unsure))
        assertEquals(listOf(unsure.id, sure.id), viewModel.filterableClips.map { it.id })

        viewModel.clearFilter()

        assertEquals(3, viewModel.clipsToName.size)
    }

    /** Save Clips writes what the grid shows; a hidden clip stays the video's, unsaved. */
    @Test
    fun saveLeavesOutTheClipsTheFilterHides() = runTest {
        val exported = ReadLog()
        val viewModel = makeViewModel(
            items = listOf(clip(0.0, confidence = 0.2f), clip(5.0, confidence = 0.9f), clip(10.0, confidence = null)),
            exportClip = { spec, _, directory, _ ->
                exported.add(spec.window.startTime)
                directory.resolve("clip.mp4")
            },
        )
        viewModel.setMinimumConfidence(0.5f)

        val saved = viewModel.save()

        assertTrue(saved)
        assertEquals(listOf(5.0, 10.0), exported.times)
        assertEquals(listOf(false, true, true), viewModel.allClips.map { it.isSaved })
    }

    /** The clips the confidence filter shows are read first; a clip added by hand never is. */
    @Test
    fun readsTheShownClipsFirstAndNeverOneAddedByHand() = runTest {
        val log = ReadLog()
        val viewModel = makeViewModel(
            items = listOf(clip(0.0, confidence = 0.2f), clip(5.0, confidence = 0.9f), clip(10.0, confidence = null)),
            log = log,
        )
        viewModel.setMinimumConfidence(0.5f)

        viewModel.readTorsoColors()

        val reads = log.times
        assertEquals(2, reads.size)
        assertTrue("the shown clip first, read at ${reads[0]}", reads[0] in 5.0..7.0)
        assertTrue("then the hidden one, read at ${reads[1]}", reads[1] in 0.0..2.0)
        assertEquals(2, viewModel.readTorsoColorCount)
    }

    /**
     * Picking a clip keeps the clips of whoever wears its top once they are read, and taking it back shows every clip
     * again.
     */
    @Test
    fun pickingAClipKeepsTheClipsOfWhoeverWearsItsTop() = runTest {
        val mine = clip(0.0, confidence = 0.9f)
        val theirs = clip(5.0, confidence = 0.9f)
        val mineAgain = clip(12.0, confidence = 0.9f)
        val byHand = clip(20.0, confidence = null)
        val viewModel = makeViewModel(items = listOf(mine, theirs, mineAgain, byHand))

        viewModel.toggleShirtColorSource(mine)

        assertTrue(viewModel.isShirtColorSource(mine.id))
        assertEquals("a clip not read yet stays until it is", 4, viewModel.clipsToName.size)

        viewModel.readTorsoColors()

        assertEquals(listOf(mine.id, mineAgain.id, byHand.id), viewModel.clipsToName.map { it.id })

        viewModel.toggleShirtColorSource(mine)

        assertNull(viewModel.filter.shirtColor)
        assertEquals(4, viewModel.clipsToName.size)
    }

    /**
     * The colour picker showing the clips' colour hands it back unchanged: the clips stay picked. A new colour
     * replaces them.
     */
    @Test
    fun aPickedColourReplacesTheClipsOnlyWhenItIsNew() = runTest {
        val mine = clip(0.0, confidence = 0.9f)
        val viewModel = makeViewModel(items = listOf(mine, clip(5.0, confidence = 0.9f)))
        viewModel.toggleShirtColorSource(mine)
        val shirtColor = viewModel.filter.shirtColor
        assertNotNull(shirtColor)
        val shown = shirtColor!!.color.cgColor

        viewModel.pickShirtColor(shown, shown = shown)

        assertTrue(viewModel.isShirtColorSource(mine.id))

        viewModel.pickShirtColor(readBlue.cgColor, shown = shown)

        assertFalse(viewModel.isShirtColorSource(mine.id))
        val picked = viewModel.filter.shirtColor
        assertNotNull(picked)
        assertTrue(picked!!.color.distance(readBlue) < 1f)
        assertEquals(ShirtColorMatch.defaultTolerance, picked.tolerance, 0f)
    }

    /**
     * Who is in a clip carries from the person's first clip in the video, hidden or not: a hidden clip comes back with
     * "Clear" and is saved with the rest, so it must not be left behind.
     */
    @Test
    fun whoIsInItCarriesFromThePersonsFirstClipEvenWhileItIsHidden() {
        val hiddenFirst = ClipListItem(
            window = TrickWindow(startTime = 0.0, endTime = 2.0),
            cropRect = fullFrame,
            personID = 1,
            confidence = 0.2f,
        )
        val shown = ClipListItem(
            window = TrickWindow(startTime = 5.0, endTime = 7.0),
            cropRect = fullFrame,
            personID = 1,
            confidence = 0.8f,
        )
        val shownLater = ClipListItem(
            window = TrickWindow(startTime = 10.0, endTime = 12.0),
            cropRect = fullFrame,
            personID = 1,
            confidence = 0.8f,
        )
        val viewModel = makeViewModel(items = listOf(hiddenFirst, shown, shownLater))
        viewModel.setMinimumConfidence(0.5f)

        viewModel.setIsMe(false, shown.id)

        assertEquals("the hidden clip is the first", listOf(true, false, true), viewModel.allClips.map { it.isMe })

        viewModel.setIsMe(false, hiddenFirst.id)

        assertEquals(listOf(false, false, false), viewModel.allClips.map { it.isMe })
    }

    /** A name given on a clip the filter now hides is still one given on the video. */
    @Test
    fun namesGivenOnAHiddenClipStillCount() {
        val named = ClipListItem(
            window = TrickWindow(startTime = 0.0, endTime = 2.0),
            cropRect = fullFrame,
            names = listOf(ClipName(name = "cork", origin = LabelOrigin.typed)),
            confidence = 0.2f,
        )
        val viewModel = makeViewModel(items = listOf(named, clip(5.0, confidence = 0.9f)))
        viewModel.setMinimumConfidence(0.5f)

        assertEquals(listOf("cork"), viewModel.namesUsedOnVideo)
    }

    /**
     * Reading stops with the sheet's coroutine: a reading kept after the sheet has gone could hide a clip under Name
     * Clips.
     */
    @Test
    fun aCancelledReadKeepsNothing() = runTest {
        val viewModel = makeViewModel(items = listOf(clip(0.0, confidence = 0.9f)))
        val task = launch { viewModel.readTorsoColors() }
        task.cancel()

        task.join()

        assertEquals(0, viewModel.readTorsoColorCount)
    }
}

class ClipFilterAccessibilityTests {
    @Test
    fun saysHowManyClipsTheFiltersLeave() {
        assertEquals("23 of 97 clips shown", ClipListAccessibility.shownClips(shown = 23, total = 97))
        assertEquals("0 of 1 clip shown", ClipListAccessibility.shownClips(shown = 0, total = 1))
    }

    @Test
    fun saysTheConfidenceSettingAsAPercentOrAny() {
        assertEquals("Any", ClipListAccessibility.minimumConfidence(0f))
        assertEquals("60% or more", ClipListAccessibility.minimumConfidence(0.604f))
    }
}
