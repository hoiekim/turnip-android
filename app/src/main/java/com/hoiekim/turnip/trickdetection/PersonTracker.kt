package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.DetectedPerson
import com.hoiekim.turnip.pose.MultiPoseFrame
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseTrack
import kotlin.math.sqrt

/**
 * Links the people the pose model finds in each frame into people followed across a take (`docs/MULTI_PERSON.md`
 * "Tracking"). Runs once over a take's frames, after sampling or at the camera's hand-off, never per frame on the
 * capture path.
 *
 * Each frame's people are matched to the tracks still alive, best match first: by how much their boxes overlap, then,
 * for anyone overlap left unclaimed, by how far a person could have moved since the track was last seen. Anyone still
 * unclaimed starts a track of their own.
 */
data class PersonTracker(
    /**
     * Box overlap, as intersection over union, that a match needs. The reference implementation's own box tracker
     * uses 0.15.
     */
    val minimumOverlap: Double = 0.15,
    /**
     * How far an unclaimed person may be from where a track was last seen, in body sizes: `reachBase +
     * reachPerSecond × seconds since`. Without it, a flip carries a far athlete further between two samples than
     * their boxes overlap, and the trick splits across two tracks.
     */
    val reachBase: Double = 0.5,
    val reachPerSecond: Double = 3.0,
    /**
     * A track ends once its person has gone unseen for longer than this. A longer gap would re-link someone who walks
     * out of frame and back, but it also hands a track from one person to another at the same spot, and crowds are
     * what following everyone is for.
     */
    val maximumGap: TimeInterval = 1.0,
    /**
     * Maximum ratio between a track's last box area and a candidate detection's box area. Prevents a tiny background
     * bystander from hijacking a foreground athlete (or vice versa) when their boxes touch or fall within reach.
     */
    val maximumAreaRatio: Double = 3.0,
) {
    /**
     * Every person found in [frames], in the order they first appeared. [renderedPixelSize] is what the
     * frame-normalized boxes are measured against, so a distance means the same thing across a portrait frame as down
     * it. [frames] is walked once, in order — the pipeline streams it from the store, so a long take never sits in
     * memory as a list; a list call site reads the same.
     */
    fun tracks(frames: Iterable<MultiPoseFrame>, renderedPixelSize: CGSize): List<PoseTrack> =
        tracks(frames.iterator(), renderedPixelSize)

    /** [tracks] over a lazily produced sequence, walked once. */
    fun tracks(frames: Sequence<MultiPoseFrame>, renderedPixelSize: CGSize): List<PoseTrack> =
        tracks(frames.iterator(), renderedPixelSize)

    private fun tracks(frames: Iterator<MultiPoseFrame>, renderedPixelSize: CGSize): List<PoseTrack> {
        val open = mutableListOf<OpenTrack>()
        // Each walked position's frame index and timestamp, in order: the tracks are built from this plus the
        // sightings, so the take's frames are never held.
        val timeline = mutableListOf<TimelineEntry>()
        var position = 0
        for (frame in frames) {
            timeline.add(TimelineEntry(frame.frameIndex, frame.timestamp))
            for (track in open) {
                if (!track.isClosed && frame.timestamp - track.lastSeen > maximumGap + 1e-6) {
                    track.isClosed = true
                }
            }
            val live = open.indices.filter { !open[it].isClosed }
            // Tracks seen on the immediately preceding frame match before stale tracks so a briefly-vanished bystander
            // or ghost box cannot hijack an actively moving athlete.
            val recent = live.filter { open[it].lastPosition == position - 1 }
            val stale = live.filter { open[it].lastPosition < position - 1 }
            val claimedPeople = mutableSetOf<Int>()
            val claimedTracks = mutableSetOf<Int>()

            fun apply(candidates: List<Candidate>) {
                for (match in candidates) {
                    if (match.person !in claimedPeople && match.track !in claimedTracks) {
                        claimedPeople.add(match.person)
                        claimedTracks.add(match.track)
                        open[match.track].see(frame.people[match.person], position, frame.timestamp)
                    }
                }
            }

            apply(overlapMatches(frame.people, claimedPeople.toSet(), recent, open))
            apply(overlapMatches(frame.people, claimedPeople.toSet(), stale, open))
            apply(
                reachMatches(
                    frame, claimedPeople.toSet(), recent.filter { it !in claimedTracks }, open, renderedPixelSize,
                ),
            )
            apply(
                reachMatches(
                    frame, claimedPeople.toSet(), stale.filter { it !in claimedTracks }, open, renderedPixelSize,
                ),
            )

            for (person in frame.people.indices) {
                if (person in claimedPeople) continue
                val track = OpenTrack(
                    id = open.size, lastPosition = position, lastSeen = frame.timestamp, box = frame.people[person].box,
                )
                track.see(frame.people[person], position, frame.timestamp)
                open.add(track)
            }
            position += 1
        }
        return open.map { it.track(timeline) }
    }

    /** A possible match: a person in the frame, a track, and how good a match they are. */
    private data class Candidate(
        val measure: Double,
        val person: Int,
        val track: Int,
    )

    /**
     * Unclaimed person–track pairs whose boxes overlap enough and have compatible area, best first. Ties go to the
     * later person and then the later track, which keeps the order fully determined.
     */
    private fun overlapMatches(
        people: List<DetectedPerson>,
        claimed: Set<Int>,
        live: List<Int>,
        open: List<OpenTrack>,
    ): List<Candidate> {
        val candidates = mutableListOf<Candidate>()
        for (person in people.indices) {
            if (person in claimed) continue
            for (track in live) {
                val overlap = overlap(people[person].box, open[track].box)
                if (overlap >= minimumOverlap && areaRatio(people[person].box, open[track].box) <= maximumAreaRatio) {
                    candidates.add(Candidate(measure = overlap, person = person, track = track))
                }
            }
        }
        return candidates.sortedWith(
            compareByDescending<Candidate> { it.measure }.thenByDescending { it.person }.thenByDescending { it.track },
        )
    }

    /** Unclaimed person–track pairs within reach and with compatible area, nearest first. */
    private fun reachMatches(
        frame: MultiPoseFrame,
        claimed: Set<Int>,
        live: List<Int>,
        open: List<OpenTrack>,
        pixelSize: CGSize,
    ): List<Candidate> {
        val candidates = mutableListOf<Candidate>()
        for (person in frame.people.indices) {
            if (person in claimed) continue
            for (track in live) {
                if (areaRatio(frame.people[person].box, open[track].box) > maximumAreaRatio) continue
                val distance = distanceInBodySizes(frame.people[person].box, open[track].box, pixelSize)
                if (distance <= reachBase + reachPerSecond * (frame.timestamp - open[track].lastSeen)) {
                    candidates.add(Candidate(measure = distance, person = person, track = track))
                }
            }
        }
        return candidates.sortedWith(compareBy<Candidate> { it.measure }.thenBy { it.person }.thenBy { it.track })
    }

    companion object {
        /**
         * Intersection over union. Scaling an axis scales both areas alike, so frame-normalized boxes give the same
         * answer pixels would.
         */
        fun overlap(first: NormalizedRect, second: NormalizedRect): Double {
            val width = maxOf(0.0, (minOf(first.maxX, second.maxX) - maxOf(first.minX, second.minX)).toDouble())
            val height = maxOf(0.0, (minOf(first.maxY, second.maxY) - maxOf(first.minY, second.minY)).toDouble())
            val intersection = width * height
            val union = (first.width * first.height + second.width * second.height).toDouble() - intersection
            return if (union > 0) intersection / union else 0.0
        }

        /**
         * Ratio of the larger box area to the smaller (`max / min`), or [Double.POSITIVE_INFINITY] when either box has
         * non-positive area. Scaling an axis scales both areas alike, so frame-normalized boxes give the same ratio
         * pixels would.
         */
        fun areaRatio(first: NormalizedRect, second: NormalizedRect): Double {
            val firstArea = maxOf(0f, first.width).toDouble() * maxOf(0f, first.height).toDouble()
            val secondArea = maxOf(0f, second.width).toDouble() * maxOf(0f, second.height).toDouble()
            val smaller = minOf(firstArea, secondArea)
            if (smaller <= 0.0) return Double.POSITIVE_INFINITY
            return maxOf(firstArea, secondArea) / smaller
        }

        /**
         * The distance between two boxes' centres, in units of the longest side of either box, in pixels: a person's
         * own size, so the same move reads the same near the camera or far from it.
         */
        fun distanceInBodySizes(first: NormalizedRect, second: NormalizedRect, pixelSize: CGSize): Double {
            val width = pixelSize.width
            val height = pixelSize.height
            val dx = ((first.minX + first.maxX) - (second.minX + second.maxX)).toDouble() / 2 * width
            val dy = ((first.minY + first.maxY) - (second.minY + second.maxY)).toDouble() / 2 * height
            val size = maxOf(
                maxOf(second.width.toDouble() * width, second.height.toDouble() * height),
                maxOf(first.width.toDouble() * width, first.height.toDouble() * height),
            )
            return sqrt(dx * dx + dy * dy) / maxOf(size, 1e-6)
        }
    }
}

private data class TimelineEntry(val frameIndex: Int, val timestamp: TimeInterval)

/**
 * A track while the take is being walked: where its person was last seen, and every frame they were seen in.
 */
private class OpenTrack(
    val id: Int,
    var lastPosition: Int,
    var lastSeen: TimeInterval,
    var box: NormalizedRect,
) {
    var isClosed = false

    /** Frame position in the take → that frame's sighting. */
    private val sightings = mutableMapOf<Int, DetectedPerson>()

    fun see(person: DetectedPerson, position: Int, time: TimeInterval) {
        sightings[position] = person
        lastPosition = position
        lastSeen = time
        box = person.box
    }

    /**
     * The person's pose from their first sighting to their last, empty where unseen in between. [timeline] carries
     * each position's frame index and timestamp, so the track no longer needs the take's frames to build from.
     */
    fun track(timeline: List<TimelineEntry>): PoseTrack {
        val positions = sightings.keys
        val first = positions.minOrNull() ?: return PoseTrack(id = id, frames = emptyList())
        val last = positions.max()
        return PoseTrack(
            id = id,
            frames = (first..last).map { position ->
                PoseFrameResult(
                    frameIndex = timeline[position].frameIndex,
                    timestamp = timeline[position].timestamp,
                    keypoints = sightings[position]?.keypoints ?: emptyList(),
                )
            },
        )
    }
}
