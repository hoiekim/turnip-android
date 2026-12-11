package com.hoiekim.turnip.profile

import java.util.UUID

/** A screen pushed from the Profile page (`docs/PROFILE_DESIGN.md` §5.2). */
sealed class ProfileRoute {
    /** The clips saved without a name, in the order "Needs a name" opened them. */
    data class NeedsAName(val value: List<UUID>) : ProfileRoute()

    /** A gallery row's clips: the gallery's filter, narrowed to the row's day and trick. */
    data class Gallery(val value: TrickGallery.Scope) : ProfileRoute()

    /**
     * A saved clip, played full screen, among the clips a swipe sideways reaches: its row's grid in the grid's order,
     * as it was when the clip was opened.
     */
    data class Clip(val value: UUID, val among: List<UUID>) : ProfileRoute()

    /** Every achievement as tiles: the achievements carousel's "Show More". */
    data object Achievements : ProfileRoute()
}
