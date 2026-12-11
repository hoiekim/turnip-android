package com.hoiekim.turnip.uitests

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.util.Log
import android.view.View
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hoiekim.turnip.app.LaunchArguments
import com.hoiekim.turnip.app.MainActivity
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * The app under test, XCUITest's `XCUIApplication` for the ported `TurnipUITests`: a JUnit rule a test class holds as
 * `@get:Rule val app = HarnessApp()`, which sets [launchArguments] (the DEBUG harness flags `-screenshotHome`,
 * `-screenshotClipListMedia`, `-browseHeld`, `-noticesStay`, …, read by `MainActivity` through [LaunchArguments]) and
 * calls [launch], as the Swift tests do.
 *
 * Elements are found the way XCUITest finds them, by accessibility identifier (here the test tag, the same string) or
 * label (content description, else text), through Compose's semantics tree: [buttons], [staticTexts],
 * [navigationBars], [segmentedControls], [textFields], [descendants] and [element] return an [Element] whose
 * [Element.exists], [Element.label], [Element.value], [Element.frame] and gestures read and act on the first node
 * that matches at that moment. Every read waits for Compose to be idle first, as XCUITest waits for the app to be
 * idle, and the waits ([waitUntil], [Element.waitForExistence]) keep Compose's clock running while they poll.
 *
 * Frames are in dp on the screen, iOS's points, so the Swift tests' geometry carries over unchanged; touches go to
 * whichever window is topmost at the point touched, as a real touch would (a full-screen cover's dialog window over
 * the activity, a menu's popup). Unlike XCUITest's, the app runs in the test's own process: each test launches a
 * fresh activity, but process-wide state (the harnesses' encoded sample movies, for one) lasts from one test to the
 * next, as `HarnessMovieFile` keeps them on iOS between launches of one build.
 */
class HarnessApp : TestRule {
    /** The Compose rule driving the activity [launch] starts: idle synchronization, the clock, the semantics tree. */
    val compose: ComposeTestRule = createEmptyComposeRule()

    /** The flags the next [launch] passes the app, iOS's `XCUIApplication.launchArguments`. */
    var launchArguments: List<String> = emptyList()

    private var scenario: ActivityScenario<MainActivity>? = null
    private var activity: MainActivity? = null

    override fun apply(base: Statement, description: Description): Statement = compose.apply(
        object : Statement() {
            override fun evaluate() {
                try {
                    base.evaluate()
                } finally {
                    terminate()
                }
            }
        },
        description,
    )

    /** Starts the app's activity with [launchArguments], closing one an earlier launch left running. */
    fun launch() {
        terminate()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(LaunchArguments.EXTRA, launchArguments.toTypedArray())
        scenario = ActivityScenario.launch<MainActivity>(intent).also { launched ->
            launched.onActivity { activity = it }
        }
    }

    /** Closes the activity, if one is running. */
    fun terminate() {
        scenario?.close()
        scenario = null
        activity = null
    }

    // Queries

    /**
     * XCUITest's `buttons[name]`: a node that takes a tap, identified by [name] as its test tag — on itself, or on the
     * bar or row around it that carries the tag (`PrimaryActionBar` tags its bar) — or labelled [name].
     */
    fun buttons(name: String): Element = element(
        hasClickAction() and
            (hasTestTag(name) or hasAnyAncestor(hasTestTag(name)) or hasContentDescription(name) or hasText(name)),
    )

    /** `buttons` matching any of [identifiers], XCUITest's `identifier IN %@`. */
    fun buttons(identifiers: List<String>): Element = element(
        hasClickAction() and identifiers.map { hasTestTag(it) }.reduce { matcher, next -> matcher or next },
    )

    /** XCUITest's `staticTexts[name]`: text identified by [name] as its test tag, or reading [name]. */
    fun staticTexts(name: String): Element = element(hasTestTag(name) or (hasText(name) and hasClickAction().not()))

    /**
     * XCUITest's `navigationBars[title]`: the screen's header titled [title]. The ported screens draw their own
     * header in place of a navigation bar, its title a heading.
     */
    fun navigationBars(title: String): Element = element(isHeading() and hasText(title))

    /** XCUITest's `segmentedControls[identifier]`. */
    fun segmentedControls(identifier: String): Element = element(hasTestTag(identifier))

    /** XCUITest's `textFields.matching(identifier:)`: an editable node with the test tag [identifier]. */
    fun textFields(identifier: String): Element = element(hasTestTag(identifier) and hasSetTextAction())

    /** XCUITest's `descendants(matching: .any).matching(identifier:)`: any node with the test tag [identifier]. */
    fun descendants(identifier: String): Element = element(hasTestTag(identifier))

    /** Any node [matcher] matches, XCUITest's `descendants(matching: .any).matching(predicate)`. */
    fun element(matcher: SemanticsMatcher): Element = Element(this, matcher)

    // The window

    /** The activity's window on screen, in dp: XCUITest's `app.frame` and `app.windows.firstMatch.frame`. */
    val frame: Frame
        get() = onActivity { activity ->
            val decor = activity.window.decorView
            val location = IntArray(2).also { decor.getLocationOnScreen(it) }
            val density = activity.resources.displayMetrics.density
            Frame(location[0] / density, location[1] / density, decor.width / density, decor.height / density)
        }

    /**
     * The soft keyboard over the activity, in dp on screen, or `null` while it is down: XCUITest's
     * `keyboards.firstMatch`. Read off the window's IME insets, which is where the app itself learns of it.
     */
    val keyboard: Frame?
        get() = onActivity { activity ->
            val decor = activity.window.decorView
            val insets = ViewCompat.getRootWindowInsets(decor)
            if (insets == null || !insets.isVisible(WindowInsetsCompat.Type.ime())) {
                null
            } else {
                val height = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                val location = IntArray(2).also { decor.getLocationOnScreen(it) }
                val density = activity.resources.displayMetrics.density
                Frame(
                    location[0] / density,
                    (location[1] + decor.height - height) / density,
                    decor.width / density,
                    height / density,
                )
            }
        }

    /** XCUITest's `app.coordinate(withNormalizedOffset:)`: a point in the activity's window, as fractions of it. */
    fun coordinate(dx: Float, dy: Float): Coordinate = Coordinate(this, frame.point(dx, dy))

    // Waiting

    /**
     * Polls [condition] until it holds or [timeout] seconds pass, keeping Compose's clock and the app running in
     * between; whether it held, checked once more at the end. The Swift tests' `waitUntil`.
     */
    fun waitUntil(timeout: Double = 10.0, condition: () -> Boolean): Boolean = try {
        compose.waitUntil(timeoutMillis = (timeout * 1000).roundToLong()) { condition() }
        true
    } catch (_: ComposeTimeoutException) {
        condition()
    }

    /**
     * Lets [seconds] of real time go by with the app running and Compose's clock advancing, where a Swift test sleeps
     * to let a settle or a mistaken action play out before it looks. A plain `Thread.sleep` would freeze Compose's
     * test clock, so nothing on screen would move in the meantime.
     */
    fun pause(seconds: Double) {
        val start = System.nanoTime()
        waitUntil(timeout = seconds + 5) { System.nanoTime() - start >= (seconds * 1e9).toLong() }
    }

    /**
     * Polls [element]'s frame until two reads [interval] seconds apart agree, so a read doesn't land mid-animation;
     * the last read when [timeout] runs out first.
     */
    fun settledFrame(element: Element, timeout: Double = 5.0, interval: Double = 0.15): Frame {
        var previous = element.frame
        var previousAt = System.nanoTime()
        var settled: Frame? = null
        waitUntil(timeout) {
            if (System.nanoTime() - previousAt < (interval * 1e9).toLong()) return@waitUntil false
            val current = element.frame
            if (current == previous) {
                settled = current
                true
            } else {
                previous = current
                previousAt = System.nanoTime()
                false
            }
        }
        return settled ?: previous
    }

    // Pixels and screenshots

    /**
     * The colour at the center of the activity's window, as 0–255 red, green and blue: the Swift tests read the
     * screenshot's center pixel. Captured from the Compose root topmost there (a full-screen cover's, if one is up),
     * which reaches edge to edge.
     */
    fun centerPixel(): Pixel? = runCatching {
        val center = frame.center
        val root = rootAt(center)
        val density = root.node.layoutInfo.density.density
        val origin = root.node.positionOnScreen
        val image = root.interaction.captureToImage().toPixelMap()
        val x = (center.x * density - origin.x).toInt().coerceIn(0, image.width - 1)
        val y = (center.y * density - origin.y).toInt().coerceIn(0, image.height - 1)
        val color = image[x, y]
        Pixel((color.red * 255).toInt(), (color.green * 255).toInt(), (color.blue * 255).toInt())
    }.getOrNull()

    /**
     * Saves what is on screen as `screenshots/<name>.png` under the app's external files directory, XCUITest's
     * kept `XCTAttachment`, and logs where (`TURNIP_SCREENSHOT:<name>:<path>`), the iOS run's stdout line. The whole
     * screen, menus, sheets and the keyboard included, as `XCUIScreen.main.screenshot()` takes it; the activity's
     * own Compose root when the system can't take one.
     */
    fun saveScreenshot(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val screen = instrumentation.uiAutomation.takeScreenshot()
        val bitmap = screen ?: activityRoot().interaction.captureToImage().asAndroidBitmap()
        val software =
            if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
        val directory = instrumentation.targetContext.getExternalFilesDir("screenshots")
            ?: File(instrumentation.targetContext.filesDir, "screenshots")
        directory.mkdirs()
        val file = File(directory, "$name.png")
        file.outputStream().use { software.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Log.i(TAG, "TURNIP_SCREENSHOT:$name:${file.absolutePath}")
    }

    // Touches

    /** A Compose root: one window's semantics tree, and how to act on it. */
    internal class Root(val interaction: SemanticsNodeInteraction, val node: SemanticsNode)

    /** The activity window's own Compose root. */
    internal fun activityRoot(): Root {
        val roots = compose.onAllNodes(isRoot(), useUnmergedTree = true)
        val nodes = roots.fetchSemanticsNodes()
        val decor = onActivity { it.window.decorView }
        val index = nodes.indexOfFirst { it.isIn(decor) }.coerceAtLeast(0)
        return Root(roots[index], nodes[index])
    }

    /**
     * The Compose root a real touch at [point] would reach: the topmost window there — a dialog's (a full-screen
     * cover, a sheet) or a popup's (a menu) — or else the activity's.
     */
    internal fun rootAt(point: ScreenPoint): Root {
        val roots = compose.onAllNodes(isRoot(), useUnmergedTree = true)
        val nodes = roots.fetchSemanticsNodes()
        val decor = onActivity { it.window.decorView }
        val activityIndex = nodes.indexOfFirst { it.isIn(decor) }
        val index = nodes.indices.lastOrNull { it != activityIndex && nodes[it].frame.contains(point) }
            ?: activityIndex.coerceAtLeast(0)
        return Root(roots[index], nodes[index])
    }

    /**
     * Runs a gesture [block] in the window topmost at [point], with `at` turning a point on screen, in dp, into that
     * window's coordinates, where Compose injects it.
     */
    internal fun inject(point: ScreenPoint, block: TouchInjectionScope.(at: (ScreenPoint) -> Offset) -> Unit) {
        val root = rootAt(point)
        val density = root.node.layoutInfo.density.density
        val origin = root.node.positionOnScreen
        root.interaction.performTouchInput {
            block { screen -> Offset(screen.x * density - origin.x, screen.y * density - origin.y) }
        }
    }

    private fun <T> onActivity(block: (MainActivity) -> T): T {
        val current = checkNotNull(activity) { "The app isn't running: launch() it first." }
        return compose.runOnUiThread { block(current) }
    }

    private fun SemanticsNode.isIn(decor: View): Boolean = (root as? ViewRootForTest)?.view?.rootView === decor

    companion object {
        const val TAG: String = "TurnipUITests"
    }
}

/**
 * An element of the app, XCUITest's `XCUIElement`: whatever node [matcher] matches when it is read — the first, or
 * the one at [index] for an element from [allElementsBoundByIndex]. Found in the merged semantics tree, the one
 * TalkBack reads, or else among unmerged nodes, for a tag on a node merged into its parent.
 */
class Element internal constructor(
    private val app: HarnessApp,
    val matcher: SemanticsMatcher,
    private val index: Int = 0,
) {
    private class Found(val interaction: SemanticsNodeInteraction, val node: SemanticsNode)

    private fun resolve(): Found? {
        for (unmerged in listOf(false, true)) {
            val collection = app.compose.onAllNodes(matcher, useUnmergedTree = unmerged)
            val nodes = collection.fetchSemanticsNodes(atLeastOneRootRequired = false)
            if (nodes.isNotEmpty()) return nodes.getOrNull(index)?.let { Found(collection[index], it) }
        }
        return null
    }

    private fun found(): Found = resolve() ?: throw AssertionError("No element matches ${matcher.description}")

    /** Whether a node matches now. */
    val exists: Boolean get() = resolve() != null

    /** Waits up to [timeout] seconds for a node to match; whether one did. */
    fun waitForExistence(timeout: Double): Boolean = app.waitUntil(timeout) { exists }

    /**
     * What TalkBack reads it as: its content description, else its text. Empty while nothing matches, so a wait on a
     * label rides out a moment the element is being replaced rather than ending the test.
     */
    val label: String get() = resolve()?.node?.label.orEmpty()

    /**
     * Its accessibility value, iOS's `accessibilityValue`: the state description; `null` without one, or while
     * nothing matches.
     */
    val value: String? get() = resolve()?.node?.config?.getOrNull(SemanticsProperties.StateDescription)

    /** Its frame on screen in dp, unclipped, as XCUITest reports an element's frame. */
    val frame: Frame get() = found().node.frame

    /** Whether it exists and isn't disabled. */
    val isEnabled: Boolean get() = resolve()?.node?.config?.contains(SemanticsProperties.Disabled) == false

    /**
     * XCUITest's `isHittable`: it exists, is laid out on screen with its hit point inside the window, and no other
     * window (a cover, a sheet) is over that point.
     */
    val isHittable: Boolean
        get() {
            val found = resolve() ?: return false
            if (!runCatching { found.interaction.isDisplayed() }.getOrDefault(false)) return false
            val point = found.node.visibleFrame.center
            if (!app.frame.contains(point)) return false
            return app.rootAt(point).node.root === found.node.root
        }

    /** Every node it matches now, each bound to its place in the list: XCUITest's `allElementsBoundByIndex`. */
    val allElementsBoundByIndex: List<Element>
        get() {
            for (unmerged in listOf(false, true)) {
                val count = app.compose.onAllNodes(matcher, useUnmergedTree = unmerged)
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).size
                if (count > 0) return List(count) { Element(app, matcher, it) }
            }
            return emptyList()
        }

    /** A point in it, as fractions of its frame: XCUITest's `coordinate(withNormalizedOffset:)`. */
    fun coordinate(dx: Float, dy: Float): Coordinate = Coordinate(app, frame.point(dx, dy))

    /** Taps the middle of what of it is on screen, its hit point, through whatever window is topmost there. */
    fun tap() {
        Coordinate(app, found().node.visibleFrame.center).tap()
    }

    /**
     * Types [text] into it, a text field holding the keyboard's focus: the characters as the keyboard would enter
     * them, and each `\n` as Return, the field's IME action.
     */
    fun typeText(text: String) {
        val parts = text.split("\n")
        parts.forEachIndexed { position, part ->
            if (part.isNotEmpty()) found().interaction.performTextInput(part)
            if (position < parts.lastIndex) found().interaction.performImeAction()
        }
    }

    /**
     * XCUITest's `pinch(withScale:velocity:)`: two fingers either side of its middle spreading to [scale] times
     * their distance apart, at [velocity] scale factor per second.
     */
    fun pinch(withScale: Float, velocity: Float) {
        val frame = frame
        val center = frame.center
        val startHalf = min(frame.width, frame.height) * PINCH_START_FRACTION
        val endHalf = startHalf * withScale
        val durationMillis = max(MIN_GESTURE_MILLIS, (abs(withScale - 1) / abs(velocity) * 1000).roundToLong())
        app.inject(center) { at ->
            pinch(
                start0 = at(ScreenPoint(center.x - startHalf, center.y)),
                end0 = at(ScreenPoint(center.x - endHalf, center.y)),
                start1 = at(ScreenPoint(center.x + startHalf, center.y)),
                end1 = at(ScreenPoint(center.x + endHalf, center.y)),
                durationMillis = durationMillis,
            )
        }
    }

    /**
     * XCUITest's `rotate(_:withVelocity:)`: two fingers either side of its middle turning [radians] about it, at
     * [velocity] radians per second.
     */
    fun rotate(radians: Float, withVelocity: Float) {
        val frame = frame
        val center = frame.center
        val radius = min(frame.width, frame.height) * PINCH_START_FRACTION
        val durationMillis = max(MIN_GESTURE_MILLIS, (abs(radians) / abs(withVelocity) * 1000).roundToLong())
        app.inject(center) { at ->
            fun finger(angle: Float, side: Int) =
                at(ScreenPoint(center.x + side * radius * cos(angle), center.y + side * radius * sin(angle)))
            down(0, finger(0f, 1))
            down(1, finger(0f, -1))
            val steps = max(1, (durationMillis / EVENT_PERIOD_MILLIS).toInt())
            var elapsed = 0L
            for (step in 1..steps) {
                val time = durationMillis * step / steps
                val angle = radians * step / steps
                updatePointerTo(0, finger(angle, 1))
                updatePointerTo(1, finger(angle, -1))
                move(time - elapsed)
                elapsed = time
            }
            up(0)
            up(1)
        }
    }

    override fun toString(): String = matcher.description

    private companion object {
        /** How far from the middle each finger of a pinch or turn starts, as a share of the element's shorter side. */
        const val PINCH_START_FRACTION = 0.15f
    }
}

/** A point on screen, in dp from the screen's top-left: XCUITest's `XCUICoordinate`'s screen point. */
data class ScreenPoint(val x: Float, val y: Float)

/** A frame on screen in dp, iOS's `CGRect` in points, with its names. */
data class Frame(val minX: Float, val minY: Float, val width: Float, val height: Float) {
    val maxX: Float get() = minX + width
    val maxY: Float get() = minY + height
    val midX: Float get() = minX + width / 2
    val midY: Float get() = minY + height / 2
    val center: ScreenPoint get() = ScreenPoint(midX, midY)

    /** The point [dx] and [dy] of the way across and down. */
    fun point(dx: Float, dy: Float): ScreenPoint = ScreenPoint(minX + dx * width, minY + dy * height)

    fun contains(point: ScreenPoint): Boolean = point.x in minX..maxX && point.y in minY..maxY

    override fun toString(): String = "(x: $minX, y: $minY, width: $width, height: $height)"
}

/** One pixel's red, green and blue, 0–255. */
data class Pixel(val red: Int, val green: Int, val blue: Int)

/**
 * A point to touch, XCUITest's `XCUICoordinate`: on screen, in dp, reached through whichever window is topmost there.
 * Velocities are in dp per second, iOS's `XCUIGestureVelocity` in points per second.
 */
class Coordinate internal constructor(private val app: HarnessApp, val point: ScreenPoint) {
    /** The point [dx] and [dy] dp along: `withOffset(CGVector(dx:dy:))`. */
    fun withOffset(dx: Float, dy: Float): Coordinate = Coordinate(app, ScreenPoint(point.x + dx, point.y + dy))

    fun tap() {
        app.inject(point) { at -> click(at(point)) }
    }

    /** A touch held still for [forDuration] seconds, then lifted: `press(forDuration:)`. */
    fun press(forDuration: Double) {
        app.inject(point) { at ->
            val position = at(point)
            down(position)
            holdStill(position, (forDuration * 1000).roundToLong())
            up()
        }
    }

    /**
     * `press(forDuration:thenDragTo:withVelocity:thenHoldForDuration:)`: a touch held still for [forDuration] seconds,
     * dragged in a straight line to [thenDragTo] at [withVelocity] dp per second, held still there for
     * [thenHoldForDuration] seconds — so a velocity read at the lift sees the finger at rest — and lifted.
     */
    fun press(forDuration: Double, thenDragTo: Coordinate, withVelocity: Float, thenHoldForDuration: Double) {
        app.inject(point) { at ->
            val start = at(point)
            val end = at(thenDragTo.point)
            down(start)
            holdStill(start, (forDuration * 1000).roundToLong())
            val distance = (end - start).getDistance()
            val durationMillis = max(EVENT_PERIOD_MILLIS, (distance / (withVelocity * density) * 1000).roundToLong())
            val steps = max(1, (durationMillis / EVENT_PERIOD_MILLIS).toInt())
            var elapsed = 0L
            for (step in 1..steps) {
                val time = durationMillis * step / steps
                moveTo(lerp(start, end, step.toFloat() / steps), delayMillis = time - elapsed)
                elapsed = time
            }
            holdStill(end, (thenHoldForDuration * 1000).roundToLong())
            up()
        }
    }
}

/** Keeps the pointer at [position] for [millis], reporting it there every event period, as a finger at rest does. */
private fun TouchInjectionScope.holdStill(position: Offset, millis: Long) {
    var left = millis
    while (left > 0) {
        val step = min(EVENT_PERIOD_MILLIS, left)
        moveTo(position, delayMillis = step)
        left -= step
    }
}

/** How often a moving or resting finger reports, as a 100 Hz touchscreen does. */
private const val EVENT_PERIOD_MILLIS = 10L

/** The shortest pinch or turn: one quicker than this reads as a jump rather than a gesture. */
private const val MIN_GESTURE_MILLIS = 200L

// Semantics reads

/** Every string a node could be read as: its content descriptions and texts, each alone and joined. */
private val SemanticsNode.labelCandidates: List<String>
    get() {
        val descriptions = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        val texts = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        return buildList {
            addAll(descriptions)
            addAll(texts)
            if (descriptions.size > 1) add(descriptions.joinToString(", "))
            if (texts.size > 1) {
                add(texts.joinToString(", "))
                add(texts.joinToString(" "))
            }
        }
    }

/** XCUITest's `label`: the content description, else the text, joined when there are several. */
internal val SemanticsNode.label: String
    get() {
        val descriptions = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        if (descriptions.isNotEmpty()) return descriptions.joinToString(", ")
        return config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(", ") { it.text }
    }

/** The node's frame on screen in dp, unclipped. */
internal val SemanticsNode.frame: Frame
    get() {
        val density = layoutInfo.density.density
        val position = positionOnScreen
        return Frame(position.x / density, position.y / density, size.width / density, size.height / density)
    }

/** The part of the node its ancestors leave on screen, in dp. */
internal val SemanticsNode.visibleFrame: Frame
    get() {
        val density = layoutInfo.density.density
        val rootOrigin = positionOnScreen - positionInRoot
        val bounds = boundsInRoot
        return Frame(
            (rootOrigin.x + bounds.left) / density,
            (rootOrigin.y + bounds.top) / density,
            bounds.width / density,
            bounds.height / density,
        )
    }

/** XCUITest's `label == text`. */
fun hasLabel(text: String): SemanticsMatcher =
    SemanticsMatcher("label == '$text'") { node -> node.labelCandidates.any { it == text } }

/** XCUITest's `label BEGINSWITH prefix`. */
fun hasLabelPrefix(prefix: String): SemanticsMatcher =
    SemanticsMatcher("label BEGINSWITH '$prefix'") { node -> node.labelCandidates.any { it.startsWith(prefix) } }

/** XCUITest's `label CONTAINS part`. */
fun hasLabelContaining(part: String): SemanticsMatcher =
    SemanticsMatcher("label CONTAINS '$part'") { node -> node.labelCandidates.any { it.contains(part) } }

/** XCUITest's `value BEGINSWITH prefix`: the state description. */
fun hasValuePrefix(prefix: String): SemanticsMatcher = SemanticsMatcher("value BEGINSWITH '$prefix'") { node ->
    node.config.getOrNull(SemanticsProperties.StateDescription)?.startsWith(prefix) == true
}

/** XCUITest's `identifier BEGINSWITH prefix`: the test tag. */
fun hasTestTagPrefix(prefix: String): SemanticsMatcher = SemanticsMatcher("identifier BEGINSWITH '$prefix'") { node ->
    node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
}
