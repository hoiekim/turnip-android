package com.hoiekim.turnip.uitests

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hoiekim.turnip.app.HarnessIdentifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Screenshot automation for UI-change PRs (CONTRIBUTING.md asks for screenshots on UI changes): launches the app into
 * scripted states via launch arguments (see the debug harnesses, ported from `ScreenshotHarness.swift`) and captures
 * screenshots. Each test saves its PNG as `screenshots/<name>.png` under the app's external files directory and logs
 * the path (`TURNIP_SCREENSHOT:<name>:<path>`), so screenshots can be pulled from a local emulator run.
 */
@RunWith(AndroidJUnit4::class)
class ScreenshotTests {
    @get:Rule
    val app = HarnessApp()

    /**
     * Home's gallery-denied empty state, one of the Home states scriptable without the gallery — a populated grid
     * isn't, since it needs real media-store videos, and the real HomeView fetching would raise the system
     * permission prompt (see testGalleryFilterMenuOpen below for another such state).
     */
    @Test
    fun testHomeAccessDenied() {
        app.launchArguments = listOf("-screenshotHome")
        app.launch()
        assertTrue(app.staticTexts("Turnip needs access to your videos").waitForExistence(15.0))
        addScreenshot(named = "home-access-denied")
    }

    /**
     * Guards the settings gear's touch target with a real touch, not just its presence — `waitForExistence` (what
     * `testHomeAccessDenied` above checks) is true whether or not a real tap can reach the element. The tap goes
     * through the window's actual dispatch, and asserting the sheet it opens is the one thing a presence check cannot
     * prove: that this exact button, wired to its real action (not a no-op), is reachable end to end.
     */
    @Test
    fun testHomeSettingsButtonOpensSettings() {
        app.launchArguments = listOf("-screenshotHome")
        app.launch()
        val button = app.buttons("settings-button")
        assertTrue(button.waitForExistence(15.0))
        button.tap()
        assertTrue(app.navigationBars("Settings").waitForExistence(15.0))
    }

    /**
     * The filter button's neighbor in the same top-trailing overlay, in the denied-access Home state (a populated
     * grid is what's actually unscriptable without real gallery access — see `testGalleryFilterMenuOpen` below for
     * another state that sidesteps that the same way). Here `GalleryFilterButton` is deliberately dimmed and disabled
     * rather than hidden (`HomeView.kt`) — a Favorites tap that silently changed nothing while access is denied would
     * be worse than an unavailable control. A real touch is the only way to prove disabling actually blocks the menu
     * rather than just looking dimmed: `isEnabled` alone doesn't show whether the menu still opens under a real tap,
     * the same reason `testHomeSettingsButtonOpensSettings` above taps rather than trusting presence.
     */
    @Test
    fun testGalleryFilterButtonIsDisabledWithoutPhotosAccess() {
        app.launchArguments = listOf("-screenshotHome")
        app.launch()
        val button = app.buttons("gallery-filter-button")
        assertTrue(button.waitForExistence(15.0))
        assertFalse(button.isEnabled)
        button.tap()
        assertFalse(app.buttons("All Items").waitForExistence(2.0))
    }

    /**
     * The actual filter feature, open (`-screenshotGalleryFilter`, CONTRIBUTING.md's screenshots-on-UI-change ask) —
     * the button being present-but-disabled above doesn't show what the feature itself looks like. "All Items"
     * carries a checkmark as the default selection; asserting on it (not just the button) proves the menu's real
     * content rendered.
     */
    @Test
    fun testGalleryFilterMenuOpen() {
        app.launchArguments = listOf("-screenshotGalleryFilter")
        app.launch()
        val button = app.buttons("gallery-filter-button")
        assertTrue(button.waitForExistence(15.0))
        button.tap()
        assertTrue(app.buttons("All Items").waitForExistence(15.0))
        assertTrue(app.buttons("Favorites").exists)
        addScreenshot(named = "gallery-filter-menu")
    }

    /**
     * Clip List: three detected windows as a grid of tiles over the `/dev/null` asset, which decodes nothing, so the
     * tiles show their placeholder. The wait is on a tile's own accessibility node, which proves the grid laid its
     * tiles out, not just that the header appeared; its placeholder clause is there from the first render, so it says
     * nothing about the loader. The first clip's names, shown as chips in its caption, are in its label, and the bar
     * saves.
     */
    @Test
    fun testClipListTriage() {
        app.launchArguments = listOf("-screenshotClipList")
        app.launch()
        assertTrue(app.navigationBars("Clips").waitForExistence(15.0))
        val placeholder = app.element(hasTestTagPrefix("clip-tile-") and hasLabelContaining("thumbnail placeholder"))
        assertTrue(placeholder.waitForExistence(15.0))
        assertTrue("the grid doesn't hold a tile per clip", app.clipTile(3).exists)
        assertTrue(app.clipTile(1).label, app.clipTile(1).label.contains("named cork and gainer"))
        val save = app.buttons("clip-list-save")
        assertTrue(save.exists)
        assertEquals("Save Clips", save.label)
        addScreenshot(named = "clip-list-triage")
    }

    /**
     * "Select" marks tiles rather than opening them, the back chevron and Save Clips stand down, and the bar deletes
     * the marked clips together with no dialog in between; the grid then leaves selecting with the unmarked clip
     * alone.
     */
    @Test
    fun testSelectDeletesTheMarkedClipsTogether() {
        app.launchArguments = listOf("-screenshotClipList")
        app.launch()
        assertTrue(app.navigationBars("Clips").waitForExistence(15.0))
        assertTrue(app.clipTile(3).waitForExistence(15.0))
        val select = app.buttons("clip-list-select")
        assertTrue(select.waitForExistence(5.0))
        select.tap()
        assertTrue(app.navigationBars("Select Clips").waitForExistence(5.0))
        assertFalse("Save Clips stayed up while selecting", app.buttons("clip-list-save").exists)
        assertFalse("the back chevron stayed up while selecting", app.buttons("Back to Home").exists)

        app.clipTile(1).tap()
        app.clipTile(3).tap()
        assertTrue("a tile tap didn't mark it", app.navigationBars("2 Selected").waitForExistence(5.0))
        assertFalse("a tile tap opened Name Clips while selecting", app.navigationBars("1 of 3").exists)
        addScreenshot(named = "clip-list-selecting")

        val delete = app.buttons("clip-list-delete")
        assertEquals("Delete 2 Clips", delete.label)
        delete.tap()

        assertTrue("the grid stayed selecting", app.navigationBars("Clips").waitForExistence(5.0))
        assertTrue("the marked clips are still on the grid", app.waitUntil { !app.clipTile(2).exists })
        assertTrue(app.clipTile(1).label, app.clipTile(1).label.startsWith("Clip 1 of 1"))
    }

    /**
     * Clip List over real media: the `/dev/null` asset in `testClipListTriage` never loads a duration, so its tiles'
     * read-only range timeline stays hidden behind its duration guard — this proves the timeline actually renders
     * once the asset loads for real. The tile is one accessibility node, and carries the timeline's words as its
     * value (state description).
     */
    @Test
    fun testClipListMedia() {
        app.launchArguments = listOf("-screenshotClipListMedia")
        app.launch()
        assertTrue(app.navigationBars("Clips").waitForExistence(15.0))
        val rangeTimeline = app.element(hasTestTag("clip-tile-1") and hasValuePrefix("Clip from"))
        assertTrue(rangeTimeline.waitForExistence(15.0))
        addScreenshot(named = "clip-list-media")
    }

    /**
     * A tile opens Name Clips on its own clip, not the first one, and Name Clips' back chevron comes back to the list
     * rather than leaving for Home.
     */
    @Test
    fun testATileOpensNameClipsOnItsClipAndBackReturnsToTheList() {
        app.launchArguments = listOf("-screenshotClipListMedia")
        app.launch()
        assertTrue("the second tile didn't open Name Clips on it", app.openNameClips(atClip = 2, of = 2))
        assertTrue("the last clip has no Save Clips", app.buttons("name-clips-save").waitForExistence(5.0))
        addScreenshot(named = "name-clips-from-tile")

        val back = app.buttons("Back to all clips")
        assertTrue(back.waitForExistence(5.0))
        back.tap()
        assertTrue("back didn't return to the list", app.navigationBars("Clips").waitForExistence(5.0))
        assertTrue(app.clipTile(1).waitForExistence(5.0))
    }

    /**
     * The header's "More" menu removes the clip on screen outright, with no restore: the pager counts one clip fewer
     * and the one after it takes its place. The menu holds nothing about the original video, and the card carries no
     * trash button of its own. Removing the last clip goes back to the list, which then has none.
     */
    @Test
    fun testMoreMenuRemovesTheClipOnScreen() {
        app.launchArguments = listOf("-screenshotClipListMedia")
        app.launch()
        assertTrue(app.openNameClips(atClip = 1, of = 2))
        assertTrue(app.descendants("clip-card-1").waitForExistence(15.0))
        assertFalse(app.element(hasClickAction() and hasTestTag("name-clips-trash")).exists)
        val more = app.buttons("name-clips-more")
        assertTrue(more.waitForExistence(5.0))
        more.tap()
        assertFalse(app.buttons("Delete original after saving").exists)
        val remove = app.buttons("Remove this clip")
        assertTrue(remove.waitForExistence(5.0))
        addScreenshot(named = "name-clips-more-menu")
        remove.tap()

        assertTrue(app.navigationBars("1 of 1").waitForExistence(5.0))
        assertFalse(app.buttons("Restore clip").exists)

        more.tap()
        val removeLast = app.buttons("Remove this clip")
        assertTrue(removeLast.waitForExistence(5.0))
        removeLast.tap()
        val notice = app.staticTexts("no-tricks-notice")
        assertTrue("removing the last clip didn't return to the list", notice.waitForExistence(5.0))
        assertEquals("No clips yet", notice.label)
    }

    /**
     * The bottom bar pages: the first clip has Next and no Previous, the last has Previous and "Save Clips" in Next's
     * corner, and each button lands on its neighbor.
     */
    @Test
    fun testNameClipsBarPagesAndSavesOnTheLastClip() {
        app.launchArguments = listOf("-screenshotClipListMedia")
        app.launch()
        assertTrue(app.openNameClips(atClip = 1, of = 2))
        val previous = app.buttons("name-clips-previous")
        val next = app.buttons("name-clips-next")
        val save = app.buttons("name-clips-save")
        assertTrue(next.waitForExistence(5.0))
        assertEquals("Next", next.label)
        assertFalse("the first clip offers Previous", previous.exists)
        assertFalse("the first clip of two offers Save Clips", save.exists)
        val nextFrame = next.frame

        next.tap()
        assertTrue(app.navigationBars("2 of 2").waitForExistence(5.0))
        assertTrue(save.waitForExistence(5.0))
        assertEquals("Save Clips", save.label)
        assertEquals("Save Clips left Next's corner", nextFrame.maxX, save.frame.maxX, 1f)
        assertTrue(previous.exists)
        assertTrue("Previous isn't on the leading side", previous.frame.midX < app.frame.midX)
        assertTrue("the last clip still offers Next", app.waitUntil { !next.exists })
        addScreenshot(named = "name-clips-last")

        previous.tap()
        assertTrue(app.navigationBars("1 of 2").waitForExistence(5.0))
        assertTrue("Previous stayed on the first clip", app.waitUntil { !previous.exists })
    }

    /**
     * The keyboard sets the bottom bar aside and the page keeps every naming control above it, who's in it included;
     * Return adds a name and keeps the keyboard, and Return on an empty field puts it away and brings the bar back.
     */
    @Test
    fun testTheKeyboardSetsTheBarAsideAndKeepsTheNamingControlsInView() {
        app.launchArguments = listOf("-screenshotClipListMedia")
        app.launch()
        assertTrue(app.openNameClips(atClip = 1, of = 2))
        val primary = app.buttons("name-clips-next")
        assertTrue(primary.waitForExistence(5.0))
        val field = app.textFields("name-clips-field").allElementsBoundByIndex.firstOrNull { it.isHittable }
            ?: throw AssertionError("no name field on screen")

        field.tap()
        assertTrue(app.waitUntil(timeout = 5.0) { app.keyboard != null })
        assertTrue("the bar stayed over the keyboard", app.waitUntil { !primary.exists })

        fun whoIsIn(): Element? {
            val window = app.frame
            return app.segmentedControls("name-clips-who").allElementsBoundByIndex
                .firstOrNull { it.frame.minX >= window.minX && it.frame.maxX <= window.maxX }
        }

        fun whoIsInClearsTheKeyboard(): Boolean {
            val keyboard = app.keyboard ?: return false
            return (whoIsIn()?.frame?.maxY ?: Float.POSITIVE_INFINITY) <= keyboard.minY
        }
        assertTrue("who's in it is under the keyboard", app.waitUntil { whoIsInClearsTheKeyboard() })
        addScreenshot(named = "name-clips-keyboard")

        field.typeText("cork\n")
        assertTrue(app.descendants("name-clips-names").waitForExistence(5.0))
        assertTrue("Return on a name put the keyboard away", app.keyboard != null)
        assertFalse(primary.exists)
        assertTrue(app.waitUntil { whoIsInClearsTheKeyboard() })

        field.typeText("\n")
        assertTrue("Return on an empty field kept the keyboard", app.waitUntil { app.keyboard == null })
        assertTrue("the bar didn't come back", primary.waitForExistence(5.0))
    }

    /**
     * Auto follow and Auto rotate are toggles: each tap puts its fit on screen and the same button then offers to put
     * back what the fit replaced, independently of the other. The clip opens on Auto follow's crop. Auto rotate
     * levels the harness clip by the roll track its sample movie carries, so this also proves the track reader works
     * inside the app, not just in the unit tests.
     */
    @Test
    fun testClipEditorAutoFitsToggleToResets() {
        app.launchArguments = listOf("-screenshotClipEditor")
        app.launch()
        waitForClipEditorToLoad()
        val follow = app.buttons("auto-follow-button")
        val rotate = app.buttons("auto-rotate-button")
        assertTrue(waitUntilHittable(follow))
        assertTrue("the clip didn't open on Auto follow", app.waitUntil { follow.value == "On" })
        assertEquals("Off", rotate.value)

        rotate.tap()
        assertTrue("Auto rotate did not turn on", app.waitUntil { rotate.value == "On" })
        assertEquals("On", follow.value)
        // The fit moves the video over 0.4 s; the screenshot is of the settled result.
        app.pause(1.0)
        addScreenshot(named = "clip-editor-resets")

        follow.tap()
        assertTrue("a second tap did not turn Auto follow off", app.waitUntil { follow.value == "Off" })
        assertEquals("resetting the follow crop must leave the rotate button alone", "On", rotate.value)
    }

    /** What a test that lands on the editor's load-failure state reports. */
    private fun sampleMovieFailureMessage(): String =
        "editor reached its load-failure state: ${app.harnessMovieState}"

    /**
     * Waits for the clip editor harness to reach its loaded state (the trim range label), failing fast with a reason
     * if its sample movie failed to encode — see `testClipEditor`.
     */
    private fun waitForClipEditorToLoad() {
        val trimRange = app.element(hasLabel("Trim range 2 seconds to 5 seconds"))
        val loadFailure = app.element(hasLabelPrefix("Couldn't load this clip"))
        app.waitUntil(timeout = 45.0) { trimRange.exists || loadFailure.exists }
        if (!trimRange.exists && loadFailure.exists) fail(sampleMovieFailureMessage())
        assertTrue("the editor never reached its loaded state: ${app.harnessMovieState}", trimRange.exists)
    }

    /**
     * Tapping Name Clips' card opens the full `ClipEditorView` directly — the card itself is the single entry point
     * into editing, not a separate expand icon. Reached by test tag rather than by label, since a card's label counts
     * off its position and duration.
     */
    @Test
    fun testNameClipsCardOpensEditor() {
        app.launchArguments = listOf("-screenshotClipListMedia")
        app.launch()
        assertTrue(app.openNameClips(atClip = 1, of = 2))
        val tile = app.descendants("clip-card-1")
        assertTrue(tile.waitForExistence(15.0))
        tile.tap()
        assertTrue(app.staticTexts("clip-editor-title").waitForExistence(15.0))
        addScreenshot(named = "clip-list-expand-to-editor")
    }

    /**
     * A card whose video is already in the gallery says so, and tapping the saved badge's corner still opens the
     * editor: `testNameClipsCardOpensEditor` above taps the card's centre, so it cannot see a dead zone in the corner
     * — and a decorative overlay sibling that took touches is what would create one. The badge sits 8 dp in from the
     * card's top-leading corner, 32 dp across.
     */
    @Test
    fun testSavedBadgeRendersAndLeavesItsCornerTappable() {
        app.launchArguments = listOf("-screenshotClipListMedia")
        app.launch()
        assertTrue(app.openNameClips(atClip = 1, of = 2))
        val card = app.element(hasTestTag("clip-card-1") and hasLabelContaining("saved to your gallery"))
        assertTrue(card.waitForExistence(15.0))
        card.coordinate(0f, 0f).withOffset(24f, 24f).tap()
        assertTrue(app.staticTexts("clip-editor-title").waitForExistence(15.0))
    }

    /**
     * Clip editor over a generated sample movie: the preview with the live crop rect and the trim slider. The trim
     * range's accessibility label ("Trim range 2 seconds to 5 seconds") only appears once the movie's duration loads,
     * so it also proves the editor reached its loaded state.
     *
     * The wait is longer than this file's usual 15 s: unlike every other wait here, which is on UI state already
     * computed in memory, this element waits on the harness's sample-movie encode plus the player's duration load —
     * real wall-clock work whose duration swings with host CPU contention on a shared runner.
     */
    @Test
    fun testClipEditor() {
        app.launchArguments = listOf("-screenshotClipEditor")
        app.launch()
        val trimRange = app.element(hasLabel("Trim range 2 seconds to 5 seconds"))
        // Fail fast, and with a reason, if the harness degraded to its load-failure fallback: without this, a
        // sample-movie encode that failed on a loaded runner showed up only as this wait silently running out its
        // full 45 s — indistinguishable from "slow".
        val loadFailure = app.element(hasLabelPrefix("Couldn't load this clip"))
        app.waitUntil(timeout = 45.0) { trimRange.exists || loadFailure.exists }
        if (!trimRange.exists && loadFailure.exists) fail(sampleMovieFailureMessage())
        assertTrue("trim range never loaded within 45s: ${app.harnessMovieState}", trimRange.exists)
        addScreenshot(named = "clip-editor")
    }

    /**
     * Processing mid-run: the stub runner reports "Analyzing frame 400 of 1200" and holds the run open (the test ends
     * the activity before the hold expires). No inference, no model, no video file.
     */
    @Test
    fun testProcessingProgress() {
        app.launchArguments = listOf("-screenshotProcessing")
        app.launch()
        val progress = app.element(hasLabel("Analysis progress"))
        assertTrue(progress.waitForExistence(15.0))
        addScreenshot(named = "processing-progress")
    }

    /**
     * Processing's resting state: the picked video full-screen with the custom scrub bar and "Clip it" in the
     * top-trailing corner — no player chrome, no caption text, and no analyze button of its own.
     */
    @Test
    fun testProcessingIdle() {
        app.launchArguments = listOf("-screenshotProcessingIdle")
        app.launch()
        val clipIt = app.buttons("processing-clip-it")
        assertTrue(clipIt.waitForExistence(15.0))
        assertTrue("Clip it isn't in the trailing corner", clipIt.frame.midX > app.frame.midX)
        assertTrue("Clip it isn't at the top", clipIt.frame.midY < app.frame.midY)
        assertFalse(app.buttons("Analyze clips").exists)
        assertFalse(app.buttons("Clip manually").exists)
        assertFalse(
            "an analysis here always follows everyone",
            app.segmentedControls("person-mode-picker").exists,
        )
        addScreenshot(named = "processing-idle")
    }

    /**
     * "Clip it" pushes Clip List straight from the idle state with the result marked as skipped — the real push, not
     * just the view model's state — where the empty state offers "Analyze clips" and "Clip manually".
     */
    @Test
    fun testProcessingClipItPushesTheEmptyClipList() {
        app.launchArguments = listOf("-screenshotProcessingIdle")
        app.launch()
        val clipIt = app.buttons("processing-clip-it")
        assertTrue(clipIt.waitForExistence(15.0))
        clipIt.tap()
        val notice = app.staticTexts("no-tricks-notice")
        assertTrue("Clip it never pushed the clip list", notice.waitForExistence(15.0))
        assertEquals("a skipped video read as one that found nothing", "No clips yet", notice.label)
        assertTrue(app.buttons("Analyze clips").waitForExistence(5.0))
        assertTrue(app.buttons("Clip manually").exists)
        addScreenshot(named = "clip-list-empty")
    }

    /**
     * The empty clip list's "Analyze clips" returns to Processing and runs the analysis there, under its progress,
     * rather than leaving for Home.
     */
    @Test
    fun testClipListAnalyzeReturnsToProcessingAndRuns() {
        app.launchArguments = listOf("-screenshotProcessingIdle")
        app.launch()
        val clipIt = app.buttons("processing-clip-it")
        assertTrue(clipIt.waitForExistence(15.0))
        clipIt.tap()
        val analyze = app.buttons("Analyze clips")
        assertTrue(analyze.waitForExistence(15.0))
        analyze.tap()
        val progress = app.element(hasLabel("Analysis progress"))
        assertTrue("the analysis never showed its progress", progress.waitForExistence(15.0))
        assertTrue(app.buttons("processing-cancel").exists)
        assertFalse("Clip it stayed up during the run", app.buttons("processing-clip-it").exists)
        assertFalse(
            "leaving the list for the run also left for Home",
            app.staticTexts(HarnessIdentifier.poppedToRoot).exists,
        )
    }

    /**
     * A camera take that lands on Clip List with nothing found has no Processing screen under it to analyze on, so
     * its empty state offers "Clip manually" alone.
     */
    @Test
    fun testCameraTakeEmptyStateOffersClipManuallyAlone() {
        app.launchArguments = listOf("-screenshotClipListCameraEmpty")
        app.launch()
        val notice = app.staticTexts("no-tricks-notice")
        assertTrue(notice.waitForExistence(15.0))
        assertEquals("No tricks found", notice.label)
        val clipManually = app.buttons("clip-list-clip-manually")
        assertTrue(clipManually.waitForExistence(5.0))
        assertEquals("Clip manually", clipManually.label)
        assertFalse("a camera take offered an analysis it has no screen for", app.buttons("Analyze clips").exists)
    }

    /**
     * A swipe on Processing browses to the neighboring video — the whole page follows the finger and the neighbor
     * lands — rather than paging the app's Profile/Home container or doing nothing. Driven with real drags against
     * the harness's page container, because that pager's own drag is exactly what Processing's swipe has to win
     * against, and only a real touch sequence exercises it. The harness's stand-in videos carry solid red/green/blue
     * posters, so the screen's center color says which one is showing; the stand-in Profile page is gray, so a swipe
     * that reached the pager reads as neither.
     */
    @Test
    fun testProcessingSwipeBrowsesNeighborsInsteadOfPaging() {
        app.launchArguments = listOf("-screenshotProcessingBrowse")
        app.launch()
        assertTrue(app.buttons("processing-clip-it").waitForExistence(15.0))
        assertTrue("did not start on the middle (green) stand-in video", waitForCenterColor(Primary.green))

        // Left, from the middle of the screen: the next (blue) video.
        drag(fromX = 0.7f, toX = 0.05f, y = 0.5f)
        assertTrue("left swipe did not land on the next video", waitForCenterColor(Primary.blue))
        assertTrue(
            "the landed screen's controls never arrived",
            waitUntilHittable(app.buttons("processing-clip-it")),
        )

        // Right, starting at the leading edge where a back gesture would otherwise claim it: back to green.
        drag(fromX = 0.01f, toX = 0.7f, y = 0.5f)
        assertTrue("right swipe from the leading edge did not land on the previous", waitForCenterColor(Primary.green))

        // Right, from the top band under the status bar: the previous (red) video.
        drag(fromX = 0.5f, toX = 0.98f, y = 0.09f)
        assertTrue("right swipe from the top band did not land on the previous video", waitForCenterColor(Primary.red))

        // Right again at the newest end of the grid: nothing that way, and in particular not the Profile page.
        drag(fromX = 0.3f, toX = 0.95f, y = 0.5f)
        app.pause(1.0)
        assertTrue("right swipe at the end of the grid left the video", waitForCenterColor(Primary.red))
        assertTrue("the screen's controls did not settle", waitUntilHittable(app.buttons("processing-clip-it")))
        addScreenshot(named = "processing-browse")

        // Left, starting on "Clip it": a drag from a corner control swipes like any other. It lifts well off the
        // button, so it checks the browse only; the tap standing down is
        // `testProcessingCornerControlsStandDownWhileABrowseIsPending`.
        val clipIt = app.buttons("processing-clip-it")
        clipIt.coordinate(0.5f, 0.5f).press(
            forDuration = 0.05,
            thenDragTo = app.coordinate(0.05f, 0.1f),
            withVelocity = 900f,
            thenHoldForDuration = 0.05,
        )
        assertTrue("a swipe starting on Clip it did not browse to the next video", waitForCenterColor(Primary.green))
        assertTrue("the landed screen's controls never arrived", waitUntilHittable(clipIt))
    }

    /**
     * While a committed browse is still waiting on its neighbor, the corner controls' taps stand down: "Clip it" would
     * open the clip list for the video sliding away, and the chevron would leave for Home. `-browseHeld` starts the
     * neighbor's browse but never lands it, so the swipe stays in flight with the neighbor's poster on screen, and a
     * tap that acted would push the black clip list or pop to the stand-in Home, which nothing replaces.
     */
    @Test
    fun testProcessingCornerControlsStandDownWhileABrowseIsPending() {
        app.launchArguments = listOf("-screenshotProcessingBrowse", "-browseHeld")
        app.launch()
        val clipIt = app.buttons("processing-clip-it")
        assertTrue(clipIt.waitForExistence(15.0))
        assertTrue("did not start on the middle (green) stand-in video", waitForCenterColor(Primary.green))

        drag(fromX = 0.7f, toX = 0.05f, y = 0.5f)
        assertTrue("the left swipe did not carry the next video in", waitForCenterColor(Primary.blue))

        clipIt.tap()
        app.pause(1.0)
        assertTrue("Clip it acted on the video the swipe was leaving", waitForCenterColor(Primary.blue))

        app.buttons("processing-back").tap()
        app.pause(1.0)
        assertTrue("the back chevron acted while the browse was pending", waitForCenterColor(Primary.blue))
    }

    /** Settings sheet at its defaults: the analysis-mode segmented control, the auto-add-album switch, and the rest. */
    @Test
    fun testSettings() {
        app.launchArguments = listOf("-screenshotSettings")
        app.launch()
        assertTrue(app.navigationBars("Settings").waitForExistence(15.0))
        assertTrue(app.segmentedControls("settings-analysis-mode").waitForExistence(15.0))
        addScreenshot(named = "settings")
    }

    private fun drag(fromX: Float, toX: Float, y: Float) {
        val start = app.coordinate(fromX, y)
        val end = app.coordinate(toX, y)
        start.press(forDuration = 0.05, thenDragTo = end, withVelocity = 900f, thenHoldForDuration = 0.05)
    }

    /**
     * The neighbor's poster is on screen a beat before the screen that owns it replaces the one that slid away, so a
     * color check alone can pass while the landed controls are still a frame or two out.
     */
    private fun waitUntilHittable(element: Element, timeout: Double = 5.0): Boolean =
        app.waitUntil(timeout) { element.exists && element.isHittable }

    private enum class Primary { red, green, blue }

    /**
     * Polls the screen's center pixel until its dominant channel is [primary] — the slide and the landing take a
     * moment, and a fixed sleep is either wasted or too short on a loaded runner.
     */
    private fun waitForCenterColor(primary: Primary, timeout: Double = 5.0): Boolean {
        var lastPoll = 0L
        return app.waitUntil(timeout) {
            // Every 0.2 s, as the Swift test polls: a capture waits for a drawn frame, so polling faster only queues.
            if (System.nanoTime() - lastPoll < 200_000_000L) return@waitUntil false
            lastPoll = System.nanoTime()
            val pixel = app.centerPixel() ?: return@waitUntil false
            dominant(pixel) == primary
        }
    }

    private fun dominant(pixel: Pixel): Primary? {
        val (red, green, blue) = pixel
        return when {
            red > green + 60 && red > blue + 60 -> Primary.red
            green > red + 60 && green > blue + 60 -> Primary.green
            blue > red + 60 && blue > green + 60 -> Primary.blue
            else -> null
        }
    }

    private fun addScreenshot(named: String) {
        app.saveScreenshot(named)
    }
}
