package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseKeypoint
import com.hoiekim.turnip.trickdetection.CropRectCalculator
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.PersonTracker
import kotlin.math.abs

/**
 * The pose Auto follow fits a person's clip to (`docs/MULTI_PERSON.md` "Auto follow"): the person's own track, with
 * the stretches where it has nothing filled in from the take's other poses.
 *
 * A track runs from its person's first sighting to their last, so any part of the clip's window outside that, a trim
 * pulled out past it or a track that started partway through because the tracker lost the athlete for a moment, has
 * no pose at all, and inside it a frame where the tracker didn't see them is empty. Auto follow holds the crop still
 * over every such frame, at the framing of the nearest one it does know, so a clip whose first half falls outside the
 * track never follows the athlete there. Here those frames take the pose of whoever, in the other poses at that
 * frame, is nearest where the person was last seen and within reach of it, walking out from the track in both
 * directions, the way the tracker links a person from frame to frame (`PersonTracker`). The reach is the tracker's,
 * and the gap it bridges is longer: a framing that follows the wrong person for a moment costs less than one that
 * stops following, and only frames the track itself has nothing for are filled.
 *
 * The other poses are what a run keeps: the pose the model was surest of in every frame, and the tracks of the other
 * people who own a clip. Someone the model found in neither, a bystander it was less sure of than the athlete, can't
 * be borrowed from.
 */
object FollowPose {
    /**
     * How far a sighting may be from where the person was last seen, in body sizes:
     * `reachBase + reachPerSecond × seconds since`, as the tracker measures it.
     */
    val reachBase: Double = PersonTracker().reachBase
    val reachPerSecond: Double = PersonTracker().reachPerSecond

    /**
     * How long the person may go without any sighting before the walk stops: twice the tracker's, since a stretch
     * Auto follow can't follow is the failure this exists for.
     */
    const val maximumGap: TimeInterval = 2.0

    /** The fewest located joints a borrowed sighting needs: one stray joint is not a person. */
    const val minimumJoints = 3

    /**
     * `own`, the person's track, filled in from `others` (each a sequence of pose frames, in any order), measured in a
     * frame of `renderedPixelSize`. In time order, from the first frame anything was found for to the last; `own`
     * unchanged when it locates nothing, so there is nowhere to start from, or when the frame size is unknown.
     */
    fun frames(
        own: List<PoseFrameResult>,
        others: List<List<PoseFrameResult>>,
        renderedPixelSize: CGSize,
    ): List<PoseFrameResult> {
        if (!(renderedPixelSize.width > 0 && renderedPixelSize.height > 0) || others.isEmpty()) return own
        val timestamps = mutableMapOf<Int, TimeInterval>()
        val sightings = mutableMapOf<Int, MutableList<Sighting>>()
        for (frame in others.flatten()) {
            timestamps[frame.frameIndex] = frame.timestamp
            val sighting = Sighting.of(frame.keypoints, minimumJoints = minimumJoints)
            if (sighting != null) {
                sightings.getOrPut(frame.frameIndex) { mutableListOf() }.add(sighting)
            }
        }
        val ownSightings = mutableMapOf<Int, Sighting>()
        for (frame in own) {
            timestamps[frame.frameIndex] = frame.timestamp
            val sighting = Sighting.of(frame.keypoints, minimumJoints = 1)
            if (sighting != null) {
                ownSightings[frame.frameIndex] = sighting
            }
        }
        val timeline = timestamps.keys.sorted()
        val start = timeline.indexOfFirst { ownSightings[it] != null }
        if (start < 0) return own

        val found = mutableMapOf<Int, List<PoseKeypoint>>()
        fun walk(positions: List<Int>) {
            var anchorBox: NormalizedRect? = null
            var anchorTime = 0.0
            for (position in positions) {
                val index = timeline[position]
                val time = timestamps[index] ?: 0.0
                val sighting = ownSightings[index]
                if (sighting != null) {
                    found[index] = sighting.keypoints
                    anchorBox = sighting.box
                    anchorTime = time
                    continue
                }
                val lastBox = anchorBox ?: continue
                // Past the gap, nothing more is borrowed until the track itself sees them again.
                val elapsed = abs(time - anchorTime)
                if (!(elapsed <= maximumGap + 1e-6)) continue
                val reach = reachBase + reachPerSecond * elapsed
                val nearest = (sightings[index] ?: emptyList())
                    .map { it to PersonTracker.distanceInBodySizes(it.box, lastBox, pixelSize = renderedPixelSize) }
                    .filter { it.second <= reach }
                    .minByOrNull { it.second }
                if (nearest != null) {
                    found[index] = nearest.first.keypoints
                    anchorBox = nearest.first.box
                    anchorTime = time
                }
            }
        }
        walk((start until timeline.size).toList())
        walk((0..start).reversed().toList())

        val located = timeline.filter { found[it] != null }
        val first = located.firstOrNull() ?: return own
        val last = located.last()
        return timeline.filter { it >= first && it <= last }.map { index ->
            PoseFrameResult(
                frameIndex = index,
                timestamp = timestamps[index] ?: 0.0,
                keypoints = found[index] ?: emptyList(),
            )
        }
    }

    /** One person's pose in one frame, with the box around their located joints. */
    private class Sighting(val keypoints: List<PoseKeypoint>, val box: NormalizedRect) {
        companion object {
            fun of(keypoints: List<PoseKeypoint>, minimumJoints: Int): Sighting? {
                val points = CropRectCalculator.locatedPoints(
                    listOf(PoseFrameResult(frameIndex = 0, timestamp = 0.0, keypoints = keypoints)),
                )
                if (points.size < minimumJoints || points.isEmpty()) return null
                val minX = points.minOf { it.x }
                val maxX = points.maxOf { it.x }
                val minY = points.minOf { it.y }
                val maxY = points.maxOf { it.y }
                return Sighting(
                    keypoints,
                    NormalizedRect(
                        minX = minX.toFloat(),
                        maxX = maxX.toFloat(),
                        minY = minY.toFloat(),
                        maxY = maxY.toFloat(),
                    ),
                )
            }
        }
    }
}
