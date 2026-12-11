package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.cliplist.ClipListItem
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFrameResult

/**
 * What a contribution of one video's saved, named clips would send, worked out before anything is sent so the
 * confirmation sheet can show it (`docs/CONTRIBUTION_DESIGN.md` §2.3, §3.3).
 *
 * Only clips marked as the user (`docs/PROFILE_DESIGN.md` §4.3) are contributed: a clip marked as someone else never
 * leaves the device (`docs/CONTRIBUTION_DESIGN.md` §8). The farm keeps one pose sequence per video, and a clip's pose
 * is its own person's (`docs/MULTI_PERSON.md` "Contribution, Profile and privacy"). So the sequence sent is the
 * person of the first clip marked as the user, and any other person's clip marked as the user stays behind rather
 * than be sent against a pose that isn't theirs. *(Judgment call: a second person's clips wait for a farm shape that
 * holds more than one track per video.)*
 */
class ContributionPlan(
    items: List<ClipListItem>,
    videoID: String,
    duration: TimeInterval,
    poseFrames: (Int?) -> List<PoseFrameResult>,
) {
    enum class ClipStatus {
        ready,

        /** Marked as someone other than the user: never sent. */
        someoneElse,

        /** Marked as the user, but a different person in the same video from the one whose pose is sent. */
        otherPerson,
    }

    /** How well pose tracking followed the sent clips: the share of their frames with no pose. */
    enum class Quality {
        good,

        /** Over 30% gaps: sent, with a warning. */
        patchy,

        /** Over 60% gaps, or no pose at all: nothing is sent. */
        unusable,
    }

    /** One clip and what becomes of it (a tuple on iOS). */
    data class Entry(val item: ClipListItem, val status: ClipStatus)

    val clips: List<Entry>
    val quality: Quality

    /** What the uploader sends; null when nothing can be. */
    val source: SourceContribution?

    init {
        val person = items.firstOrNull { it.isMe }?.personID
        clips = items.map { item ->
            val status = when {
                !item.isMe -> ClipStatus.someoneElse
                item.personID == person -> ClipStatus.ready
                else -> ClipStatus.otherPerson
            }
            Entry(item, status)
        }
        val ready = items.filter { it.isMe && it.personID == person }
        val pose = if (ready.isEmpty()) null else ContributionPose.frames(poseFrames(person), duration)
        if (pose == null) {
            quality = Quality.unusable
            source = null
        } else {
            val gaps = pose.gapFraction(ready.map { it.window })
            quality = when {
                gaps > unusableGapFraction -> Quality.unusable
                gaps > patchyGapFraction -> Quality.patchy
                else -> Quality.good
            }
            source = if (quality == Quality.unusable) {
                null
            } else {
                SourceContribution(
                    videoID = videoID,
                    pose = pose,
                    clips = ready.map {
                        ClipContribution(
                            clipID = it.id,
                            window = it.window,
                            autoDetected = it.isAutoDetected,
                            names = it.names,
                            proposal = it.proposal,
                        )
                    },
                )
            }
        }
    }

    val hasClips: Boolean
        get() = clips.isNotEmpty()

    /** Whether any clip could be sent: one marked as the user, of the person whose pose is sent. */
    val hasReadyClips: Boolean
        get() = clips.any { it.status == ClipStatus.ready }

    companion object {
        const val patchyGapFraction = 0.3
        const val unusableGapFraction = 0.6
    }
}
