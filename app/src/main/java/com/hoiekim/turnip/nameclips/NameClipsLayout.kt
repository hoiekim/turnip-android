package com.hoiekim.turnip.nameclips

import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGSize

/**
 * The size of Name Clips' card (`NameClipPage.swift`'s `NameClipsLayout`), worked out once from the screen and
 * never from the page's content, so a swipe, a name added, a "did you mean" line or the keyboard can't move it.
 */
object NameClipsLayout {
    const val horizontalInset: CGFloat = 16.0

    /**
     * Room kept under the card for the naming controls before the card gives up height: the field, a row of
     * suggestions, and who's in it. More controls than that scroll rather than shrink the card.
     */
    const val controlsReserve: CGFloat = 240.0
    const val minimumSide: CGFloat = 220.0

    /**
     * The card's side for a page [size] points large, measured above the bottom bar and without the keyboard: the
     * width less its insets, unless that leaves less than [controlsReserve] below it.
     */
    fun cardSide(size: CGSize): CGFloat {
        val byWidth = size.width - 2 * horizontalInset
        val byHeight = size.height - controlsReserve
        return maxOf(minOf(byWidth, byHeight), minOf(minimumSide, byWidth))
    }

    /**
     * Whether a new measurement of the page replaces [current] as the size the card is worked out from. The
     * page's first measurements come before it settles (a pushed page is measured before its bottom bar arrives),
     * so the card follows every one — except while [isTyping], when nothing the keyboard brings, such as a bar
     * stepping aside for it, may resize the card. A new width always counts.
     */
    fun acceptsMeasurement(size: CGSize, current: CGSize, isTyping: Boolean): Boolean =
        !isTyping || current == CGSize.zero || size.width != current.width
}
