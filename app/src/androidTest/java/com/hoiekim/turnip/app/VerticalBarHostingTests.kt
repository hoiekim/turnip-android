package com.hoiekim.turnip.app

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hoiekim.turnip.home.HomeExpansionContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

/**
 * Whether a screen is handed the vertical bar ([LocalVerticalBar]) where it's presented, hosted in a real window whose
 * insets carry the bar on one side. `RootNavigationTests` covers reading a bar from a set of insets; these cover where
 * in a composition there are insets to read.
 */
@RunWith(AndroidJUnit4::class)
class VerticalBarHostingTests {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun testHomeExpansionHandsItsDestinationTheBar() {
        host { probe ->
            HomeExpansionContainer(sourceFrame = { null }, thumbnail = null, initialAspectRatio = null) { _ -> probe() }
        }

        assertBar(VerticalBar(HorizontalEdge.trailing, 84.0), barRead(leftDp = 0, rightDp = 84))
    }

    @Test
    fun testHomeExpansionHandsItsDestinationNoBarWithoutOne() {
        host { probe ->
            HomeExpansionContainer(sourceFrame = { null }, thumbnail = null, initialAspectRatio = null) { _ -> probe() }
        }

        assertNull(barRead(leftDp = 0, rightDp = 0))
    }

    /**
     * The editor's container, which has no probe to host, reads the bar the same way: a view that reaches past the
     * safe area, as both containers' frames do, is handed the bar measured around it.
     */
    @Test
    fun testAViewReachingPastTheSafeAreaIsHandedTheBarMeasuredAroundIt() {
        host { probe -> Box(Modifier.fillMaxSize()) { MeasuresVerticalBar { probe() } } }

        assertBar(VerticalBar(HorizontalEdge.trailing, 84.0), barRead(leftDp = 0, rightDp = 84))
        assertBar(VerticalBar(HorizontalEdge.leading, 84.0), barRead(leftDp = 84, rightDp = 0))
        assertNull(barRead(leftDp = 0, rightDp = 0))
    }

    /**
     * [actual] is [expected] to within half a dp: the window carries its insets in whole pixels, so 84 dp reads back as
     * 84.19 at a density of 2.625 (420 dpi).
     */
    private fun assertBar(expected: VerticalBar, actual: VerticalBar?) {
        assertNotNull("no bar read", actual)
        assertEquals(expected.edge, actual!!.edge)
        assertEquals(expected.width, actual.width, 0.5)
    }

    // Hosting

    private var bar: VerticalBar? = null

    /** Hosts the composition [root] builds around a probe that keeps the bar it last read. Once per test. */
    private fun host(root: @Composable (@Composable () -> Unit) -> Unit) {
        compose.runOnUiThread { WindowCompat.setDecorFitsSystemWindows(compose.activity.window, false) }
        compose.setContent {
            root { bar = LocalVerticalBar.current }
        }
        compose.waitForIdle()
    }

    /** Sets the window's system-bar insets to [leftDp] and [rightDp] at the sides and returns what the probe read. */
    private fun barRead(leftDp: Int, rightDp: Int): VerticalBar? {
        compose.runOnUiThread {
            val density = compose.activity.resources.displayMetrics.density
            val content = compose.activity.findViewById<ViewGroup>(android.R.id.content)
            val insets = WindowInsetsCompat.Builder()
                .setInsets(
                    WindowInsetsCompat.Type.systemBars(),
                    Insets.of((leftDp * density).roundToInt(), 0, (rightDp * density).roundToInt(), 0),
                )
                .build()
            ViewCompat.dispatchApplyWindowInsets(content.getChildAt(0), insets)
        }
        compose.waitForIdle()
        return bar
    }
}
