package com.hoiekim.turnip.uitests

import android.util.Log
import androidx.compose.ui.test.hasTestTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verification of the expansion transitions in `docs/EXPANSION_TRANSITIONS.md`: the containers' geometry, and what
 * their close paths hand back. Instrumented, so it runs on a device or emulator, not on CI's JVM tests. Reads node
 * frames off the semantics tree (reported whatever a node's current opacity) rather than screenshots or pixels, since
 * that gives an exact rect instead of a color guess.
 */
@RunWith(AndroidJUnit4::class)
class ExpansionTransitionVerificationTests {
    @get:Rule
    val app = HarnessApp()

    /** The first detected clip's card, once its thumbnail has decoded: a tap hands the flight that thumbnail. */
    private fun firstClipCard(): Element =
        app.element(hasTestTag("clip-card-1") and hasLabelContaining("thumbnail placeholder").not())

    /**
     * Polls a frame until two consecutive reads agree, rather than a fixed sleep — the flight settles in well under a
     * second, but a fixed sleep risks sampling mid-flight on a loaded runner.
     */
    private fun settledFrame(element: Element, timeout: Double = 5.0): Frame = app.settledFrame(element, timeout)

    /**
     * `HomeExpansionContainer.fallbackDestination` with a known non-square `initialAspectRatio` and a `content` that
     * never reports a measurement — isolates the letterboxed fallback from a blind full-screen rect. If this regresses
     * to the full screen, the card's settled height will be close to the whole window instead of a letterboxed band.
     */
    @Test
    fun testHomeExpansionFallbackDestinationLetterboxesInsteadOfFullScreen() {
        app.launchArguments = listOf("-screenshotHomeExpansion")
        app.launch()
        val card = app.descendants("expansion-card")
        assertTrue(card.waitForExistence(10.0))
        val windowHeight = app.frame.height
        val cardFrame = settledFrame(card)
        Log.i(HarnessApp.TAG, "VERIFY_HOME_CARD_FRAME:$cardFrame")
        Log.i(HarnessApp.TAG, "VERIFY_HOME_WINDOW_HEIGHT:$windowHeight")
        assertTrue(
            "card settled near the full window height — the fallback regressed to full screen",
            cardFrame.height < windowHeight * 0.6f,
        )
    }

    /**
     * `ClipExpansionContainer`'s focus measurement, over the real `-screenshotClipListMedia` flow
     * `testNameClipsCardOpensEditor` already exercises for reachability. The card is laid out at the editor's crop
     * marker, so its reported frame is that marker rect. Comparing it against the editor's own marker node proves
     * `measuredMarker` converged to the real marker rather than staying on the container's fallback; a mismatch is a
     * picture that pops at the cut. The editor's crop gesture surface, by contrast, covers the whole band between the
     * header and the controls, so it and the marker are different things on purpose.
     */
    @Test
    fun testClipExpansionCardLandsOnTheEditorsCropMarker() {
        app.launchArguments = listOf("-screenshotClipListMedia")
        app.launch()
        assertTrue(app.openNameClips(atClip = 1, of = 2))
        val tile = firstClipCard()
        assertTrue(tile.waitForExistence(15.0))
        tile.tap()
        assertTrue(app.staticTexts("clip-editor-title").waitForExistence(15.0))

        val preview = app.element(hasLabel("Clip preview with crop area"))
        assertTrue(preview.waitForExistence(5.0))
        val card = app.descendants("expansion-card")
        assertTrue(card.waitForExistence(5.0))

        val marker = app.descendants("crop-marker")
        assertTrue(marker.waitForExistence(5.0))

        val window = app.frame
        val previewFrame = settledFrame(preview)
        val markerFrame = settledFrame(marker)
        val cardFrame = settledFrame(card)
        Log.i(HarnessApp.TAG, "VERIFY_CLIP_PREVIEW_FRAME:$previewFrame")
        Log.i(HarnessApp.TAG, "VERIFY_CLIP_MARKER_FRAME:$markerFrame")
        Log.i(HarnessApp.TAG, "VERIFY_CLIP_CARD_FRAME:$cardFrame")
        // A marker drawn as a 2 dp stroke may report its frame up to that stroke outside the rect it outlines on
        // every side; hence the tolerance.
        assertEquals(markerFrame.minX, cardFrame.minX, 3f)
        assertEquals(markerFrame.minY, cardFrame.minY, 3f)
        assertEquals(markerFrame.width, cardFrame.width, 3f)
        assertEquals(markerFrame.height, cardFrame.height, 3f)
        // The marker is the export's 9:16, centered in the gesture surface, which is the stage band: full width,
        // strictly between the header and the controls.
        assertEquals(9.0 / 16.0, (markerFrame.width / markerFrame.height).toDouble(), 0.01)
        assertEquals(previewFrame.midX, markerFrame.midX, 1f)
        assertEquals(previewFrame.midY, markerFrame.midY, 1f)
        assertEquals(window.width, previewFrame.width, 2f)
        assertTrue(previewFrame.minY > window.minY + 44)
        assertTrue(previewFrame.maxY < window.maxY - 44)
    }

    /**
     * The editor's own top row (`ScreenHeaderBand`) against Name Clips' titled header it flies open from: the back
     * chevron cross-fades over Name Clips' through the flight, so it has to sit at the same place or the header
     * visibly jumps at the cut. Compares the two screens' frames in one flow. The row holds the chevron alone: no mode
     * switch, no Delete.
     */
    @Test
    fun testClipEditorHeaderLinesUpWithNameClipsBar() {
        app.launchArguments = listOf("-screenshotClipListMedia")
        app.launch()
        assertTrue(app.openNameClips(atClip = 1, of = 2))
        val listBack = settledFrame(app.buttons("Back to all clips"))
        val tile = firstClipCard()
        assertTrue(tile.waitForExistence(15.0))
        tile.tap()
        assertTrue(app.staticTexts("clip-editor-title").waitForExistence(15.0))
        val editorBack = settledFrame(app.buttons("Back to clips"))
        Log.i(HarnessApp.TAG, "VERIFY_LIST_BACK:$listBack VERIFY_EDITOR_BACK:$editorBack")
        assertFalse(app.segmentedControls("framing-mode-switch").exists)
        assertFalse(app.buttons("clip-editor-delete").exists)
        assertEquals(listBack.midY, editorBack.midY, 1f)
        // Both are the same `ScrimIconButton` circle, so the frames match outright, not just the glyph.
        assertEquals(listBack.midX, editorBack.midX, 1f)
        assertEquals(listBack.width, editorBack.width, 1f)
        assertEquals(listBack.height, editorBack.height, 1f)
    }

    /**
     * Where a swipe-to-dismiss starts: in the top row's band, which the dismiss gesture owns (the video surface keeps
     * a downward drag for its own crop gesture), midway between the back chevron and the framing toggles centered
     * beside it — each claims a touch that starts on it. Read off the controls, so it doesn't depend on the device's
     * status-bar height.
     */
    private fun headerSwipeStart(): Coordinate {
        val back = settledFrame(app.buttons("Back to clips"))
        val follow = settledFrame(app.buttons(listOf("auto-follow-button", "reset-follow-button")))
        val window = app.frame
        return app.coordinate(0f, 0f)
            .withOffset((back.maxX + follow.minX) / 2 - window.minX, back.midY - window.minY)
    }

    /**
     * The flight lands on the marker the editor reports for a clip whose crop moves too, over the follow harness's
     * landscape take: the marker the editor lays out above its lane.
     */
    @Test
    fun testAMovingFollowCropFliesOntoTheEditorsMarker() {
        app.launchArguments = listOf("-screenshotClipListFollow")
        app.launch()
        assertTrue(app.openNameClips(atClip = 1, of = 1))
        val tile = firstClipCard()
        assertTrue(tile.waitForExistence(15.0))
        tile.tap()
        assertTrue(app.descendants("follow-lane").waitForExistence(15.0))
        val card = app.descendants("expansion-card")
        val marker = app.descendants("crop-marker")
        assertTrue(marker.waitForExistence(5.0))
        val cardFrame = settledFrame(card)
        val markerFrame = settledFrame(marker)
        Log.i(HarnessApp.TAG, "VERIFY_FOLLOW_CARD_FRAME:$cardFrame VERIFY_FOLLOW_MARKER_FRAME:$markerFrame")
        assertEquals(markerFrame.minY, cardFrame.minY, 3f)
        assertEquals(markerFrame.height, cardFrame.height, 3f)
        assertEquals(markerFrame.width, cardFrame.width, 3f)
    }

    /**
     * Swipe-to-dismiss is the editor's back-navigation by another route, so it has to hand the edits back the way the
     * back chevron does: trim the clip, swipe down from the header band, and the card's timeline must describe the new
     * window. Dragging the end handle right lengthens the harness's first clip.
     */
    @Test
    fun testSwipeToDismissCommitsTheEdit() {
        app.launchArguments = listOf("-screenshotClipListMedia")
        app.launch()
        assertTrue(app.openNameClips(atClip = 1, of = 2))
        val tile = firstClipCard()
        assertTrue(tile.waitForExistence(15.0))
        val timeline = app.element(hasTestTag("clip-card-1") and hasValuePrefix("Clip from"))
        assertTrue(timeline.waitForExistence(15.0))
        val windowBefore = timeline.value
        tile.tap()
        assertTrue(app.staticTexts("clip-editor-title").waitForExistence(15.0))
        val trimEnd = app.element(hasLabel("Trim end"))
        // Longer than the usual wait: the handle only exists once the sample movie's duration has loaded, the same
        // real wall-clock work `testClipEditor` waits on.
        assertTrue(trimEnd.waitForExistence(45.0))
        app.pause(1.0)
        // Strictly horizontal: vertical travel slows the handle (`ScrubCalculator`).
        val grab = trimEnd.coordinate(0.5f, 0.5f)
        grab.press(
            forDuration = 0.1,
            thenDragTo = grab.withOffset(80f, 0f),
            withVelocity = 300f,
            thenHoldForDuration = 0.2,
        )
        val trimmed = app.element(hasLabelPrefix("Trim range"))
        assertTrue(trimmed.waitForExistence(5.0))
        assertNotEquals(
            "the drag didn't move the end handle",
            "Trim range 0.5 seconds to 2 seconds",
            trimmed.label,
        )

        val start = headerSwipeStart()
        start.press(
            forDuration = 0.05,
            thenDragTo = start.withOffset(0f, 550f),
            withVelocity = 900f,
            thenHoldForDuration = 0.05,
        )
        // The close flight runs its course before Name Clips is the screen again.
        app.pause(2.0)
        assertTrue(app.navigationBars("1 of 2").waitForExistence(10.0))
        val windowAfter = timeline.value
        Log.i(HarnessApp.TAG, "VERIFY_WINDOW_BEFORE:${windowBefore ?: "-"} VERIFY_WINDOW_AFTER:${windowAfter ?: "-"}")
        assertNotEquals("the swipe-dismissed edit never reached the card", windowBefore, windowAfter)
    }

    /**
     * A swipe that stops short of `ExpansionFlightGeometry.dismissCommitDistance` and is held still before lifting
     * (no flick) springs back: the editor stays open.
     */
    @Test
    fun testShortSwipeSpringsBackToTheEditor() {
        app.launchArguments = listOf("-screenshotClipListMedia")
        app.launch()
        assertTrue(app.openNameClips(atClip = 1, of = 2))
        val tile = firstClipCard()
        assertTrue(tile.waitForExistence(15.0))
        tile.tap()
        val title = app.staticTexts("clip-editor-title")
        assertTrue(title.waitForExistence(15.0))
        app.pause(1.0)

        val start = headerSwipeStart()
        start.press(
            forDuration = 0.05,
            thenDragTo = start.withOffset(0f, 60f),
            withVelocity = 300f,
            thenHoldForDuration = 0.4,
        )
        app.pause(2.0)
        val back = app.buttons("Back to clips")
        assertTrue("a short swipe closed the editor", back.exists && back.isHittable)
    }

    // No close-direction counterpart (sampling the card mid-flight after tapping "Back to clips"), as on iOS: `close()`
    // flies back through the same `measuredMarker` `testClipExpansionCardLandsOnTheEditorsCropMarker` already proved
    // converges to the real frame, and the same `ExpansionFlightGeometry`/`sourceFrame`, so the close direction has no
    // separate computation left to doubt. (On iOS it also can't be observed: the container turns UIKit animations off
    // around the close, which stalls XCUITest's accessibility queries.)
}
