package com.hoiekim.turnip.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.hoiekim.turnip.clipeditor.*
import com.hoiekim.turnip.cliplist.*
import com.hoiekim.turnip.foundation.*
import com.hoiekim.turnip.pose.*
import com.hoiekim.turnip.trickdetection.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A take with something to follow, for the follow harnesses and their UI tests: a landscape movie in which a white bar
 * — the athlete — crosses a grey frame, with pose frames tracking it. The bar carries the frame's index in eight binary
 * blocks, four on each side of it, so a recording shows which source frame is on screen next to where the follow crop
 * put it: a pan in step with the picture holds the bar still in the marker frame by frame.
 *
 * - `-screenshotClipEditorFollow`: the editor over the take's middle, on Auto follow's crop, the way Name Clips opens a
 *   detected clip (add `-keyframedZoom` to open it on [keyframedCrop] instead, whose zoom and turn change from keyframe
 *   to keyframe).
 * - `-screenshotClipListFollow`: Clip List with that clip, whose tile opens Name Clips on it, for the card, its poster
 *   and the expansion flight's card.
 */
internal object FollowHarness {
    val size = CGSize(width = 640.0, height = 360.0)
    const val fps = 30
    const val seconds = 6
    val window = TrickWindow(startTime = 0.5, endTime = 5.5)

    /**
     * The bar's center across the frame at [time]: still until 1 s, then across at a steady pace with an ease at either
     * end, still again from 5 s.
     */
    fun barCenterX(time: TimeInterval): CGFloat {
        val progress = min(max((time - 1) / 4, 0.0), 1.0)
        val eased = progress * progress * (3 - 2 * progress)
        return 120 + eased * 400
    }

    /**
     * The take, encoded once per build ([HarnessMovieFile]), or why it couldn't be: the failure is drawn over the
     * harness ([HarnessMovieGate]) and logged, and the file falls back to `/dev/null`, the editor's load-failure state.
     * The time it took is logged either way. Lazy, like the sample movie, and started early by [warmUp].
     */
    val movie: ScreenshotSampleMovie by lazy { makeMovie() }

    /** Starts the take's encode on a background thread ahead of first use (`MainActivity.onCreate`). */
    fun warmUp() {
        AppEnvironment.appScope.launch(Dispatchers.IO) { movie }
    }

    /** The stick figure around the bar, ten samples a second. */
    val poseFrames: List<PoseFrameResult> = (0..seconds * 10).map { index ->
        val time = index.toDouble() / 10
        val centerX = barCenterX(time)
        val keypoints = ScreenshotProcessingPoseRunner.sampleKeypoints.map { point ->
            PoseKeypoint(
                name = point.name,
                y = ((180 + (point.y.toDouble() - 0.52) * 200) / size.height).toFloat(),
                x = ((centerX + (point.x.toDouble() - 0.5) * 70) / size.width).toFloat(),
                confidence = point.confidence,
            )
        }
        PoseFrameResult(frameIndex = index * 3, timestamp = time, keypoints = keypoints)
    }

    /**
     * A follow crop on the bar whose zoom and turn change between its keyframes: 0.8x level, then 1.5x turned 0.5 rad
     * clockwise, then 1x turned 0.3 rad back past level, then 0.8x level. The whole bar stays inside the marker
     * throughout.
     */
    val keyframedCrop: FollowCrop
        get() {
            val zooms = listOf(0.8 to 0.0, 1.5 to 0.5, 1.0 to -0.3, 0.8 to 0.0)
            return FollowCrop(
                keyframes = listOf(1.5, 2.5, 3.5, 4.5).zip(zooms).map { (time, zoom) ->
                    FollowKeyframe(
                        time = time,
                        center = CGPoint(x = barCenterX(time), y = 180.0),
                        scale = zoom.first,
                        rotationRadians = zoom.second,
                    )
                },
                resting = FollowFraming(
                    center = CGPoint(x = size.width / 2, y = 180.0),
                    scale = 1.0,
                    rotationRadians = 0.0,
                ),
                isAutoFollow = false,
            )
        }

    /** Detection's crop for the window: the static rect around every joint in it. */
    val cropRect: NormalizedRect
        get() {
            val framesInWindow = poseFrames.filter { it.timestamp in window.startTime..window.endTime }
            return CropRectCalculator().cropRect(frames = framesInWindow, renderedPixelSize = size)
                ?: NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f)
        }

    private fun makeMovie(): ScreenshotSampleMovie {
        val logger = TurnipLog("FollowHarness")
        val started = System.nanoTime()
        return try {
            val file = HarnessMovieFile.movie("FollowHarness") { encodeMovie(it) }
            val how = if (file.reused) "reused" else "encoded"
            logger.notice("follow movie $how in ${secondsSince(started)} s")
            ScreenshotSampleMovie(file.file, failure = null)
        } catch (e: Exception) {
            val failure = "follow movie encode failed: $e after ${secondsSince(started)} s"
            logger.error(failure)
            ScreenshotSampleMovie(File("/dev/null"), failure)
        }
    }

    private fun encodeMovie(file: File) {
        encodeHarnessMovie(
            file = file,
            width = size.width.toInt(),
            height = size.height.toInt(),
            fps = fps,
            frameCount = seconds * fps,
            draw = ::draw,
        )
    }

    /**
     * Grey, the bar 24 px wide and 200 tall at mid-height, and beside it the frame index's eight bits, low bit
     * leftmost, as 8 px blocks.
     */
    private fun draw(frame: Int, gray: ByteArray) {
        val width = size.width.toInt()
        val height = size.height.toInt()
        gray.fill(BACKGROUND)
        fun fill(x: Int, y: Int, fillWidth: Int, fillHeight: Int) {
            val left = max(x, 0)
            val right = min(x + fillWidth, width)
            if (right <= left) return
            for (row in max(y, 0) until min(y + fillHeight, height)) {
                gray.fill(WHITE, fromIndex = row * width + left, toIndex = row * width + right)
            }
        }
        val center = barCenterX(frame.toDouble() / fps).roundToInt()
        fill(x = center - 12, y = 80, fillWidth = 24, fillHeight = 200)
        for (bit in 0 until 8) {
            if (frame and (1 shl bit) == 0) continue
            fill(x = center - 44 + bit * 8 + (if (bit < 4) 0 else 24), y = 140, fillWidth = 8, fillHeight = 8)
        }
    }

    /** The frame's grey, as the iOS harness fills every byte of a 32BGRA pixel with 70. */
    private const val BACKGROUND: Byte = 70

    /** The bar and its bits. */
    private const val WHITE: Byte = -1 // 255 as an unsigned byte
}

/** `-screenshotClipEditorFollow`: see [FollowHarness]. */
@Composable
internal fun ScreenshotFollowEditorHarness() {
    HarnessMovieGate(movie = { FollowHarness.movie }) { movie ->
        val source = remember(movie) {
            ClipEditorSource(
                window = FollowHarness.window,
                cropRect = FollowHarness.cropRect,
                followCrop = if (ScreenshotFollowEditorHarness.isKeyframed) FollowHarness.keyframedCrop else null,
                asset = movie.asset.url.toString(),
                poseFrames = FollowHarness.poseFrames,
            )
        }
        ClipEditorView(source = source, onCommit = {})
    }
}

/** [ScreenshotFollowEditorHarness]'s statics. */
internal object ScreenshotFollowEditorHarness {
    /** `-keyframedZoom`: open on [FollowHarness.keyframedCrop] rather than on Auto follow's crop. */
    val isKeyframed: Boolean by lazy { LaunchArguments.contains("-keyframedZoom") }
}

/** `-screenshotClipListFollow`: see [FollowHarness]. */
@Composable
internal fun ScreenshotFollowClipListHarness() {
    HarnessMovieGate(movie = { FollowHarness.movie }) { movie ->
        val items = remember { listOf(ClipListItem(window = FollowHarness.window, cropRect = FollowHarness.cropRect)) }
        ClipListView(
            items = items,
            poseFrames = FollowHarness.poseFrames,
            asset = movie.asset,
            assetIdentifier = "screenshot",
            duration = FollowHarness.seconds.toDouble(),
        )
    }
}
