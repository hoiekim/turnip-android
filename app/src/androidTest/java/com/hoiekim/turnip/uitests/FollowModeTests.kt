package com.hoiekim.turnip.uitests

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * The clip editor's follow crop, the framing every clip has (`docs/UIUX.md` § "Clip Detail / Editor"), over the
 * follow harness's take, an athlete crossing a landscape frame (`-screenshotClipEditorFollow`).
 */
@RunWith(AndroidJUnit4::class)
class FollowModeTests {
    @get:Rule
    val app = HarnessApp()

    private fun launchEditor(arguments: List<String> = listOf("-screenshotClipEditorFollow")) {
        app.launchArguments = arguments
        app.launch()
        // Enabled once the editor has its media, as every framing button is.
        val rotate = app.buttons("auto-rotate-button")
        assertTrue(rotate.waitForExistence(45.0))
        assertTrue(
            "the editor never loaded its media: ${app.harnessMovieState}",
            app.waitUntil(timeout = 45.0) { rotate.isEnabled },
        )
    }

    private fun element(identifier: String): Element = app.descendants(identifier)

    /** Polls a frame until two reads agree, so a read doesn't land mid-animation. */
    private fun settledFrame(element: Element): Frame = app.settledFrame(element, timeout = 4.5)

    /**
     * A clip opens in Follow on Auto follow's crop, with no mode to switch to: the lane holds Auto follow's keyframes,
     * its toggle reads on, and the marker is Follow's 9:16.
     */
    @Test
    fun testAClipOpensInFollowOnAutoFollow() {
        launchEditor()
        assertFalse(app.segmentedControls("framing-mode-switch").exists)
        assertFalse(app.buttons("clip-editor-delete").exists)
        val follow = app.buttons("auto-follow-button")
        assertTrue(follow.waitForExistence(5.0))
        assertTrue("the clip didn't open on Auto follow", app.waitUntil { follow.value == "On" })
        val lane = element("follow-lane")
        assertTrue(lane.waitForExistence(5.0))
        val keyframes = (lane.value ?: "").takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        assertTrue("lane reads ${lane.value ?: "nothing"}", keyframes >= 2)
        val marker = element("crop-marker")
        assertTrue(marker.waitForExistence(5.0))
        val frame = settledFrame(marker)
        assertEquals(9.0 / 16.0, (frame.width / frame.height).toDouble(), 0.01)
    }

    /**
     * A drag on the marker's bottom-trailing corner reshapes it: the marker settles at the drawn shape, the clip
     * pauses, and the reshape is the user's change, so Auto follow turns off.
     */
    @Test
    fun testACornerDragReshapesTheMarker() {
        launchEditor()
        val follow = app.buttons("auto-follow-button")
        assertTrue(app.waitUntil { follow.value == "On" })
        val marker = element("crop-marker")
        assertTrue(marker.waitForExistence(5.0))
        val before = settledFrame(marker)
        val origin = app.coordinate(0f, 0f)
        val window = app.frame
        val corner = origin.withOffset(before.maxX - window.minX - 2, before.maxY - window.minY - 2)

        corner.press(
            forDuration = 0.1,
            thenDragTo = corner.withOffset(0f, -before.height / 2),
            withVelocity = 300f,
            thenHoldForDuration = 0.1,
        )

        val drawnRatio = before.width / (before.height / 2)
        assertTrue(
            "the marker settled at ${marker.frame}, not at the drawn shape",
            app.waitUntil {
                val frame = marker.frame
                abs(frame.width / frame.height - drawnRatio) < 0.05f
            },
        )
        assertTrue("the reshape wasn't the user's change", app.waitUntil { follow.value == "Off" })
        assertEquals("touch-down on a handle didn't pause", "Play", app.buttons("playback-play-pause").label)
    }

    /** Auto follow toggles on and off, and a pinch turns it off. */
    @Test
    fun testFollowsButtonTogglesAndAPinchHandsItBack() {
        launchEditor()
        val follow = app.buttons("auto-follow-button")
        assertTrue(follow.waitForExistence(10.0))
        assertEquals("a clip opening in Follow shows Auto follow's crop", "On", follow.value)

        follow.tap()
        assertTrue(app.waitUntil { follow.value == "Off" })
        val lane = element("follow-lane")
        assertTrue(app.waitUntil { (lane.value ?: "").startsWith("0 keyframes") })

        follow.tap()
        assertTrue(app.waitUntil { follow.value == "On" })

        element("clip-editor-crop-surface").pinch(withScale = 1.4f, velocity = 1f)
        assertTrue("a pinch left Auto follow on", app.waitUntil { follow.value == "Off" })
    }

    /**
     * A drag on the lane scrubs and pauses: the play button then offers Play, and a second drag moves the paused
     * playhead. The two scrubs are compared with each other, not with the playing preview: a drag lands on the same
     * frame whenever it starts, so the frame playing beforehand can be the one it lands on.
     */
    @Test
    fun testScrubbingTheLanePausesPlayback() {
        launchEditor()
        val lane = element("follow-lane")
        assertTrue(lane.waitForExistence(10.0))
        val playPause = app.buttons("playback-play-pause")
        assertTrue("the preview never started playing", app.waitUntil { playPause.label == "Pause" })

        scrub(lane, from = 0.2f, by = 120f)
        assertTrue("scrubbing the lane didn't pause", app.waitUntil { playPause.label == "Play" })
        val scrubbed = lane.value

        scrub(lane, from = 0.85f, by = -40f)
        assertTrue(
            "a second scrub left the playhead at ${scrubbed ?: ""}",
            app.waitUntil { lane.value != scrubbed },
        )
    }

    private fun scrub(lane: Element, from: Float, by: Float) {
        val start = lane.coordinate(from, 0.5f)
        start.press(
            forDuration = 0.05,
            thenDragTo = start.withOffset(by, 0f),
            withVelocity = 300f,
            thenHoldForDuration = 0.1,
        )
    }

    private fun keyframeCount(lane: Element): Int =
        (lane.value ?: "").takeWhile { it.isDigit() }.toIntOrNull() ?: -1

    /**
     * A one-finger drag in Follow pauses at touch-down and sets the framing at that moment: the clip stays paused,
     * and the keyframe it set or moved turns Auto follow off.
     */
    @Test
    fun testADragInFollowSetsTheFramingAtThePlayhead() {
        launchEditor()
        val follow = app.buttons("auto-follow-button")
        assertTrue(follow.waitForExistence(10.0))
        assertEquals("On", follow.value)
        val playPause = app.buttons("playback-play-pause")
        assertTrue(app.waitUntil { playPause.label == "Pause" })

        val surface = element("clip-editor-crop-surface")
        val start = surface.coordinate(0.5f, 0.4f)
        start.press(
            forDuration = 0.05,
            thenDragTo = start.withOffset(60f, 0f),
            withVelocity = 300f,
            thenHoldForDuration = 0.05,
        )

        assertTrue("touch-down in Follow didn't pause", app.waitUntil { playPause.label == "Play" })
        assertTrue("the drag set no keyframe", app.waitUntil { follow.value == "Off" })
    }

    /**
     * The lane's button adds a keyframe at the playhead and then, with one there, removes it. From Reset follow's
     * empty lane, so the playhead can't already sit on a keyframe.
     */
    @Test
    fun testTheLaneButtonAddsAndRemovesAKeyframe() {
        launchEditor()
        val lane = element("follow-lane")
        assertTrue(lane.waitForExistence(10.0))
        val follow = app.buttons("auto-follow-button")
        assertTrue(app.waitUntil { follow.value == "On" })
        follow.tap()
        assertTrue(app.waitUntil { keyframeCount(lane) == 0 })
        lane.coordinate(0.33f, 0.5f).tap()
        val button = app.buttons("follow-keyframe-button")
        assertTrue(app.waitUntil { button.label == "Add keyframe" })

        button.tap()

        assertTrue(app.waitUntil { keyframeCount(lane) == 1 })
        assertTrue(app.waitUntil { button.label == "Remove keyframe" })
        button.tap()
        assertTrue(app.waitUntil { keyframeCount(lane) == 0 })
    }

    /**
     * A pinch in Follow sets the framing at the playhead the way a drag does: from Reset follow's empty lane, it
     * leaves one keyframe where the playhead is.
     */
    @Test
    fun testAPinchInFollowSetsAKeyframeAtThePlayhead() {
        launchEditor()
        val lane = element("follow-lane")
        assertTrue(lane.waitForExistence(10.0))
        val follow = app.buttons("auto-follow-button")
        assertTrue(app.waitUntil { follow.value == "On" })
        follow.tap()
        assertTrue(app.waitUntil { keyframeCount(lane) == 0 })
        lane.coordinate(0.5f, 0.5f).tap()

        element("clip-editor-crop-surface").pinch(withScale = 1.5f, velocity = 1f)

        assertTrue("lane reads ${lane.value ?: "nothing"}", app.waitUntil { keyframeCount(lane) == 1 })
        assertTrue(app.waitUntil { app.buttons("follow-keyframe-button").label == "Remove keyframe" })
    }

    /**
     * A long press on a diamond offers both of its choices: giving every keyframe its zoom and turn, and removing it.
     */
    @Test
    fun testALongPressOnADiamondOffersApplyToAllAndRemove() {
        launchEditor()
        val lane = element("follow-lane")
        assertTrue(lane.waitForExistence(10.0))
        val follow = app.buttons("auto-follow-button")
        assertTrue(app.waitUntil { follow.value == "On" })
        follow.tap()
        assertTrue(app.waitUntil { keyframeCount(lane) == 0 })
        val spot = lane.coordinate(0.4f, 0.5f)
        spot.tap()
        app.buttons("follow-keyframe-button").tap()
        assertTrue(app.waitUntil { keyframeCount(lane) == 1 })

        spot.press(forDuration = 0.9)

        // The first match: the dialog's buttons can show up twice in the tree while it presents.
        val apply = app.buttons("follow-apply-to-all-button")
        assertTrue("the long press offered no choices", apply.waitForExistence(5.0))
        assertEquals("Apply zoom and turn to all keyframes", apply.label)
        val remove = app.buttons("follow-remove-keyframe-button")
        assertTrue(remove.exists)
        remove.tap()
        assertTrue(app.waitUntil { keyframeCount(lane) == 0 })
    }

    /**
     * Following an athlete who stays put leaves one keyframe and says so: Reset follow, then Auto follow again over
     * the screenshot harness's standing athlete. The notice stays up (`-noticesStay`): on its own timer it can be gone
     * before a loaded runner answers the query.
     */
    @Test
    fun testAnAthleteWhoStaysPutHasNothingToFollow() {
        launchEditor(listOf("-screenshotClipEditor", "-noticesStay"))
        val follow = app.buttons("auto-follow-button")
        assertTrue(app.waitUntil { follow.value == "On" })
        follow.tap()
        assertTrue(app.waitUntil { follow.value == "Off" })

        follow.tap()

        assertTrue(element("nothing-to-follow-notice").waitForExistence(5.0))
    }

    /**
     * Every crop gesture keeps working after a pinch with no turn in it: the editor once ignored every drag, pinch and
     * turn that followed one. From Reset follow's empty lane, each pinch and turn is read off the crop area's
     * accessibility value, which spells out the zoom and turn at the playhead and has to change; a drag, which the
     * value doesn't spell out, at a moment of its own has to add a keyframe there.
     */
    @Test
    fun testCropGesturesKeepWorkingAfterAPinch() {
        launchEditor()
        val lane = element("follow-lane")
        assertTrue(lane.waitForExistence(10.0))
        val follow = app.buttons("auto-follow-button")
        assertTrue(app.waitUntil { follow.value == "On" })
        follow.tap()
        assertTrue(app.waitUntil { keyframeCount(lane) == 0 })
        lane.coordinate(0.3f, 0.5f).tap()
        val surface = element("clip-editor-crop-surface")
        fun framing(): String = surface.value ?: ""

        val steps: List<Pair<String, () -> Unit>> = listOf(
            "pinch" to { surface.pinch(withScale = 0.7f, velocity = -1f) },
            "pinch after the pinch" to { surface.pinch(withScale = 1.4f, velocity = 1f) },
            "turn after the pinch" to { surface.rotate(0.4f, withVelocity = 1f) },
        )
        for ((name, gesture) in steps) {
            val before = framing()
            gesture()
            assertTrue(
                "the $name left the framing at \"$before\"",
                app.waitUntil(timeout = 3.0) { framing() != before },
            )
        }
        assertTrue(app.waitUntil { keyframeCount(lane) == 1 })

        lane.coordinate(0.7f, 0.5f).tap()
        // Above the playback pill at the bottom of the marker.
        val start = surface.coordinate(0.5f, 0.4f)
        start.press(
            forDuration = 0.05,
            thenDragTo = start.withOffset(80f, 0f),
            withVelocity = 300f,
            thenHoldForDuration = 0.05,
        )

        assertTrue(
            "the drag after the pinch and turn set no keyframe; lane reads ${lane.value ?: "nothing"}",
            app.waitUntil(timeout = 3.0) { keyframeCount(lane) == 2 },
        )
    }
}
