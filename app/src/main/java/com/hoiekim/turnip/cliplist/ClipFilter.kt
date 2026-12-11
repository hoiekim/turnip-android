package com.hoiekim.turnip.cliplist

import com.hoiekim.turnip.pose.LabColor
import java.util.UUID

/**
 * What Clip List's filters let through (`docs/UIUX.md` § "Clip List"): clips detection was at least
 * [minimumConfidence] sure of, of a person whose top matches [shirtColor]. A clip detection didn't propose — one
 * added by hand — passes both, since the user made it.
 *
 * A filter only hides. A hidden clip is still the video's: loosening the filter brings it back, and until then
 * the grid, Name Clips and Save Clips leave it out. It isn't removed, so the personal layer doesn't keep it as a
 * dismissed proposal (`docs/PERSONALIZATION_DESIGN.md` §3): another person's trick, hidden by colour, is still a
 * trick.
 */
data class ClipFilter(
    /** The confidence a clip needs ([ClipListItem.confidence]); 0 lets every clip through. */
    val minimumConfidence: Float = 0f,
    /** The top a clip's person has to wear, `null` for any. */
    val shirtColor: ShirtColorMatch? = null,
) {
    val isActive: Boolean get() = minimumConfidence > 0 || shirtColor != null

    /**
     * Whether [item] is shown. [torsoColor] is what reading its person's top found, `null` until it has been read:
     * an unread clip stays until its reading says otherwise, and one whose top couldn't be read — no frame shows
     * the person's whole torso — has nothing to match.
     */
    fun admits(item: ClipListItem, torsoColor: TorsoColorReading?): Boolean {
        val confidence = item.confidence ?: return true
        if (confidence < minimumConfidence) return false
        val shirtColor = shirtColor ?: return true
        if (torsoColor == null) return true
        return torsoColor.color?.let { shirtColor.matches(it) } ?: false
    }
}

/**
 * What reading a clip's person's top found (`TorsoColorReader`): its colour, or `null` when no frame of the clip
 * shows their whole torso.
 */
data class TorsoColorReading(val color: LabColor?)

/**
 * The top Clip List keeps the clips of: a colour picked by hand ([picked]), or the one read from clips the user
 * picked ([readFrom]).
 */
data class ShirtColorMatch(
    val color: LabColor,
    /** How far (`LabColor.distance`) a top can be from [color] and still match. */
    val tolerance: Float,
    /** The clips [color] was read from; empty when it was picked by hand. */
    val sourceClipIDs: Set<UUID>,
) {
    fun matches(top: LabColor): Boolean = top.distance(color) <= tolerance

    companion object {
        /**
         * How far a top can be from the colour and still match, unless the clips it was read from differ by
         * more. Worked out from example colours, not measured on labelled footage: a red, blue or green shirt 40%
         * darker in shade sits 23-25 from itself in sun, while neighbouring colours sit further apart — navy from
         * black 27, red from orange 34, red from pink 36.
         */
        const val defaultTolerance: Float = 24f

        /** A colour picked by hand: `init(picked:)`. */
        fun picked(color: LabColor): ShirtColorMatch = ShirtColorMatch(color, defaultTolerance, emptySet())

        /**
         * The colour read from [sources], each clip's top by its id: their median, matching at least as loosely
         * as [defaultTolerance] and loosely enough that every source matches, so a clip the user picked as theirs
         * never hides. Picking a clip in shade and one in sun widens the match to the tops in between. `null` for
         * no sources: `init?(readFrom:)`.
         */
        fun readFrom(sources: Map<UUID, LabColor>): ShirtColorMatch? {
            val color = LabColor.median(sources.values.toList()) ?: return null
            val tolerance = sources.values.map { it.distance(color) }.fold(defaultTolerance) { a, b -> maxOf(a, b) }
            return ShirtColorMatch(color, tolerance, sources.keys.toSet())
        }
    }
}
