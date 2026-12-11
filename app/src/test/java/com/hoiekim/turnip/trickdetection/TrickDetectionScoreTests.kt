package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.processing.ProcessedClip
import com.hoiekim.turnip.trickdetection.TrickDetectionScore.Outcome
import org.junit.Assert.assertEquals
import org.junit.Test

class TrickDetectionScoreTests {
    private val trick: ClosedFloatingPointRange<TimeInterval> = 7.3..10.5
    private val leftHalf = NormalizedRect(minX = 0f, maxX = 0.5f, minY = 0f, maxY = 1f)
    private val rightHalf = NormalizedRect(minX = 0.5f, maxX = 1f, minY = 0f, maxY = 1f)

    @Test
    fun testAClipCoveringMostOfATrickCatchesIt() {
        val score = TrickDetectionScore(windows = listOf(window(6.9, 11.9)), tricks = listOf(trick))

        assertEquals(listOf(Outcome.caught), score.outcomes)
        assertEquals(0, score.falsePositives)
    }

    /** A clip that opens 1.6 s into a 3.2 s trick holds half of it: the user gets the landing without the take-off. */
    @Test
    fun testAClipThatStartsLateOnlyPartlyCatchesTheTrick() {
        val score = TrickDetectionScore(windows = listOf(window(8.9, 13.6)), tricks = listOf(trick))

        assertEquals(listOf(Outcome.partial), score.outcomes)
    }

    @Test
    fun testCoverageAtExactlyTheThresholdCatches() {
        // 80% of the 3.2 s trick is 2.56 s.
        val score = TrickDetectionScore(windows = listOf(window(7.3 + 0.64, 12.0)), tricks = listOf(trick))

        assertEquals(listOf(Outcome.caught), score.outcomes)
    }

    /** Two clips that each hold half the trick are two partial clips, not one caught trick. */
    @Test
    fun testCoverageIsPerClipNotTheUnionOfClips() {
        val score = TrickDetectionScore(windows = listOf(window(7.0, 8.9), window(8.9, 11.0)), tricks = listOf(trick))

        assertEquals(listOf(Outcome.partial), score.outcomes)
    }

    @Test
    fun testATrickNoClipTouchesIsMissed() {
        val score = TrickDetectionScore(windows = emptyList(), tricks = listOf(trick))

        assertEquals(listOf(Outcome.missed), score.outcomes)
        assertEquals(0.0, score.clipSeconds, 0.0)
    }

    @Test
    fun testAClipTouchingNoTrickIsAFalsePositive() {
        val score = TrickDetectionScore(windows = listOf(window(1.7, 6.0), window(9.0, 12.0)), tricks = listOf(trick))

        assertEquals(1, score.falsePositives)
        assertEquals(4.3 + 3, score.clipSeconds, 1e-9)
    }

    /**
     * The shipped detector's IMG_4639 windows against that clip's labels, as the investigation that built this scorer
     * scored them — pins the rules to the numbers it reported.
     */
    @Test
    fun testReproducesAKnownScore() {
        val windows = listOf(
            window(1.7, 6.0),
            window(8.9, 13.6),
            window(15.3, 20.8),
            window(30.9, 35.8),
            window(36.2, 44.9),
        )
        val tricks = listOf(7.3..10.5, 14.5..17.0, 24.0..26.3, 30.7..33.0, 36.3..39.7)

        val score = TrickDetectionScore(windows = windows, tricks = tricks)

        assertEquals("PPMCC+1fp+0dup", score.summary)
    }

    @Test
    fun testATrickTwoClipsTouchIsOneDuplicate() {
        val score = TrickDetectionScore(windows = listOf(window(7.0, 8.9), window(8.9, 11.0)), tricks = listOf(trick))

        assertEquals(1, score.duplicates)
        assertEquals("P+0fp+1dup", score.summary)
    }

    /**
     * A caught trick is still a duplicate when a second clip, of the same person or another, covers it too: the user
     * gets two clips of one trick.
     */
    @Test
    fun testDuplicatesCountTricksNotSurplusClips() {
        val windows = listOf(
            window(6.9, 11.9),
            window(7.0, 11.0),
            window(9.0, 10.0),
            window(14.0, 17.5),
            window(20.0, 22.0),
        )

        val score = TrickDetectionScore(windows = windows, tricks = listOf(trick, 14.5..17.0))

        assertEquals(listOf(Outcome.caught, Outcome.caught), score.outcomes)
        assertEquals(1, score.duplicates)
        assertEquals(1, score.falsePositives)
    }

    /** Clips that only meet a trick at its ends don't touch it. */
    @Test
    fun testClipsEndingWhereATrickStartsAreNotDuplicates() {
        val score = TrickDetectionScore(
            windows = listOf(window(4.0, 7.3), window(7.3, 10.5), window(10.5, 12.0)),
            tricks = listOf(trick),
        )

        assertEquals(0, score.duplicates)
        assertEquals(2, score.falsePositives)
    }

    @Test
    fun testACaughtTrickWhosePersonIsInTheCropIsCaught() {
        val score = TrickDetectionScore(
            clips = listOf(clip(6.9, 11.9, crop = leftHalf)),
            tricks = listOf(positioned(0.3f, 0.6f)),
        )

        assertEquals(listOf(Outcome.caught), score.outcomes)
    }

    @Test
    fun testACaughtTrickWhosePersonIsOutsideTheCropIsTheWrongPerson() {
        val score = TrickDetectionScore(
            clips = listOf(clip(6.9, 11.9, crop = leftHalf)),
            tricks = listOf(positioned(0.8f, 0.6f)),
        )

        assertEquals(listOf(Outcome.wrongPerson), score.outcomes)
        assertEquals(0, score.caught)
        assertEquals(1, score.wrongPerson)
        assertEquals("W+0fp+0dup", score.summary)
    }

    /** Two people's tracks both cut the trick; the clip framing the person who did it is one the user can keep. */
    @Test
    fun testOneClipFramingThePersonIsEnoughWhenSeveralCatchTheTrick() {
        val clips = listOf(clip(6.9, 11.9, crop = leftHalf), clip(7.0, 11.0, crop = rightHalf))

        val score = TrickDetectionScore(clips = clips, tricks = listOf(positioned(0.8f, 0.6f)))

        assertEquals(listOf(Outcome.caught), score.outcomes)
        assertEquals(1, score.duplicates)
    }

    /**
     * Only clips that catch the trick are checked: a partial clip framing the person doesn't rescue a caught clip
     * framing someone else.
     */
    @Test
    fun testAPartialClipFramingThePersonDoesNotCount() {
        val clips = listOf(clip(6.9, 11.9, crop = leftHalf), clip(9.0, 12.0, crop = rightHalf))

        val score = TrickDetectionScore(clips = clips, tricks = listOf(positioned(0.8f, 0.6f)))

        assertEquals(listOf(Outcome.wrongPerson), score.outcomes)
    }

    @Test
    fun testAPartlyCaughtTrickStaysPartialWhoeverItFrames() {
        val score = TrickDetectionScore(
            clips = listOf(clip(8.9, 13.6, crop = leftHalf)),
            tricks = listOf(positioned(0.8f, 0.6f)),
        )

        assertEquals(listOf(Outcome.partial), score.outcomes)
    }

    @Test
    fun testATrickWithoutAPositionIsCaughtWhateverTheCrop() {
        val score = TrickDetectionScore(
            clips = listOf(clip(6.9, 11.9, crop = leftHalf)),
            tricks = listOf(LabelledTrick(window = trick, person = "teal shirt")),
        )

        assertEquals(listOf(Outcome.caught), score.outcomes)
    }

    /** A crop that spans the person's x but not their y frames someone above or below them. */
    @Test
    fun testAPositionAboveOrBelowTheCropIsTheWrongPerson() {
        val topHalf = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 0.5f)
        val bottomHalf = NormalizedRect(minX = 0f, maxX = 1f, minY = 0.5f, maxY = 1f)

        val below = TrickDetectionScore(
            clips = listOf(clip(6.9, 11.9, crop = topHalf)),
            tricks = listOf(positioned(0.3f, 0.8f)),
        )
        val above = TrickDetectionScore(
            clips = listOf(clip(6.9, 11.9, crop = bottomHalf)),
            tricks = listOf(positioned(0.3f, 0.2f)),
        )

        assertEquals(listOf(Outcome.wrongPerson), below.outcomes)
        assertEquals(listOf(Outcome.wrongPerson), above.outcomes)
    }

    /** The crop's edges are inside it: a person labelled on the edge of the crop is framed. */
    @Test
    fun testAPositionOnTheCropsEdgeIsFramed() {
        val score = TrickDetectionScore(
            clips = listOf(clip(6.9, 11.9, crop = leftHalf)),
            tricks = listOf(positioned(0.5f, 1f)),
        )

        assertEquals(listOf(Outcome.caught), score.outcomes)
    }

    @Test
    fun testTallySumsScores() {
        val tally = TrickDetectionTally()
        tally.add(TrickDetectionScore(windows = listOf(window(6.9, 11.9)), tricks = listOf(trick)))
        tally.add(TrickDetectionScore(windows = listOf(window(1.0, 2.0)), tricks = listOf(trick)))
        tally.add(
            TrickDetectionScore(
                clips = listOf(clip(6.9, 11.9, crop = leftHalf), clip(8.0, 9.0, crop = leftHalf)),
                tricks = listOf(positioned(0.8f, 0.6f)),
            ),
        )

        assertEquals(1, tally.caught)
        assertEquals(1, tally.wrongPerson)
        assertEquals(1, tally.missed)
        assertEquals(1, tally.falsePositives)
        assertEquals(1, tally.duplicates)
        assertEquals(12.0, tally.clipSeconds, 1e-9)
        assertEquals(
            "caught 1  wrong person 1  partial 0  missed 1  false positives 1  duplicates 1  clip seconds 12",
            tally.summary,
        )
    }

    private fun window(start: TimeInterval, end: TimeInterval): TrickWindow =
        TrickWindow(startTime = start, endTime = end)

    private fun clip(start: TimeInterval, end: TimeInterval, crop: NormalizedRect): ProcessedClip =
        ProcessedClip(window = window(start, end), cropRect = crop)

    private fun positioned(x: Float, y: Float): LabelledTrick =
        LabelledTrick(window = trick, person = "teal shirt", position = LabelledTrick.Position(x = x, y = y))
}
