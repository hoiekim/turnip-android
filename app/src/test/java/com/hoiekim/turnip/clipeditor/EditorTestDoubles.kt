package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.designsystem.AccessibilityAnnouncing
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.VideoFrameTimes
import com.hoiekim.turnip.trickdetection.CropRectCalculator

/**
 * The player the editor's JVM tests run against, standing in for ExoPlayer as the Swift tests' `AVPlayer` over
 * `/dev/null` does: no item until the editor attaches one, so the playhead reads as the window's start until then;
 * with one, a seek lands at once and play and pause set the rate.
 */
class FakeEditorPlayer : EditorPlayer {
    private var time: TimeInterval = 0.0
    override val currentTime: TimeInterval? get() = if (hasItem) time else null
    override var rate: Double = 0.0
        private set
    override var isMuted: Boolean = false
    override var hasItem: Boolean = false
        private set
    var released: Boolean = false
        private set

    override fun replaceCurrentItem(asset: String) {
        hasItem = true
        time = 0.0
    }

    override fun play() {
        rate = 1.0
    }

    override fun pause() {
        rate = 0.0
    }

    override fun seek(time: TimeInterval) {
        if (hasItem) this.time = time
    }

    override suspend fun seekAndWait(time: TimeInterval) {
        seek(time)
    }

    override fun addPeriodicTimeObserver(interval: TimeInterval, block: (TimeInterval) -> Unit): AutoCloseable =
        AutoCloseable {}

    override fun addDidPlayToEndObserver(block: () -> Unit): AutoCloseable = AutoCloseable {}

    override fun setFrameListener(listener: ((time: TimeInterval, releaseNanos: Long) -> Unit)?) {}

    override fun release() {
        released = true
    }
}

/** Media info the editor's JVM tests never load, as the Swift tests' `/dev/null` asset: they inject it directly. */
object FakeEditorMedia : EditorMedia {
    override suspend fun mediaInfo(asset: String): EditorMediaInfo? = null

    override suspend fun frameTimes(asset: String, range: ClosedFloatingPointRange<Double>): VideoFrameTimes? = null
}

/**
 * `ClipEditorViewModel(source:…)` as the Swift tests build it, with the platform's defaults swapped for the fakes:
 * [FakeEditorPlayer] and [FakeEditorMedia], the system allowing auto-play unless `mayAutoplayLoops` says otherwise,
 * and no announcements unless `announce` collects them.
 */
fun makeEditorViewModel(
    source: ClipEditorSource,
    levelingRotation: LevelingRotation = { _, _ -> null },
    mayAutoplayLoops: () -> Boolean = { true },
    announce: AccessibilityAnnouncing = {},
): ClipEditorViewModel = ClipEditorViewModel(
    source = source,
    calculator = CropRectCalculator(),
    levelingRotation = levelingRotation,
    mayAutoplayLoops = mayAutoplayLoops,
    announce = announce,
    player = FakeEditorPlayer(),
    media = FakeEditorMedia,
)
