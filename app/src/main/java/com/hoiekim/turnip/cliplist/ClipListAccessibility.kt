package com.hoiekim.turnip.cliplist

import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.truncate

/**
 * What the Clip List says out loud, and what its cards are called.
 *
 * Three of this screen's states are otherwise purely visual. A card conveys its clip by position in a grid and its
 * length by a "2.4s" caption; the save puts a silent spinner over a disabled grid and then pops to Home; and the
 * zero-tricks notice fades itself out after a few seconds. Each gets a spoken form here, as plain functions, so
 * the wording is assertable without a screen reader. The iOS copy, with "Photos" read as "your gallery".
 */
object ClipListAccessibility {
    /**
     * One card's label. [clipNumber] is `null` for an item that isn't among the clips, whose label then goes
     * without a position.
     *
     * [hasThumbnail] appends the placeholder state: a card whose frame has not decoded shows a grey square, which
     * is information a listener otherwise has no way to reach.
     */
    fun cardLabel(clipNumber: Int?, clipCount: Int, spokenDuration: String, hasThumbnail: Boolean): String {
        val parts = mutableListOf<String>()
        if (clipNumber != null) parts.add("Clip $clipNumber of $clipCount")
        parts.add(spokenDuration)
        if (!hasThumbnail) parts.add("thumbnail placeholder")
        return parts.joinToString(", ")
    }

    /**
     * The names a Clip List tile's clip has been given, read after the card's label: the tile's caption shows
     * them, and TalkBack skips the caption.
     */
    fun namesLabel(names: List<String>): String = "named ${joinedAsList(names)}"

    /** The selection's delete button: "Delete 3 Clips". */
    fun deleteClips(count: Int): String = if (count == 1) "Delete 1 Clip" else "Delete $count Clips"

    /**
     * What Save Clips is going to do, as its state description. The button says only "Save Clips", so without
     * this the count it commits to is visible only by counting tiles.
     */
    fun saveClipsValue(clipCount: Int): String =
        if (clipCount == 1) "Saves 1 clip to your gallery" else "Saves $clipCount clips to your gallery"

    /**
     * Save Clips' value, Clip List's and Name Clips' alike: the clips it writes, then [andOriginalValue] when it
     * saves a draft's take too.
     */
    fun saveClipsValue(clipCount: Int, savesOriginal: Boolean): String {
        val clipsValue = saveClipsValue(clipCount)
        return if (savesOriginal) "$clipsValue $andOriginalValue" else clipsValue
    }

    /**
     * What a draft's Save Clips does with the take itself while the Original tile is on Keep, read after
     * [saveClipsValue]: "and the original video".
     */
    val andOriginalValue: String get() = "and the original video"

    /** A failed save of a draft's take, which stops the save before any clip. */
    fun originalSaveFailure(reason: String): String = "Original video: $reason"

    /**
     * The Original tile's label, value and hint: what it is, what Save Clips does with the take, and what a tap
     * changes. Once Save Clips has saved anything of the draft, the choice holds and the tile has no hint.
     */
    val originalLabel: String get() = "Original video"

    fun originalValue(keeps: Boolean, isSaved: Boolean): String {
        if (isSaved) return "Saved to your gallery"
        return if (keeps) "Keep, saved to your gallery with the clips" else "Discard"
    }

    fun originalHint(keeps: Boolean): String =
        if (keeps) "Discards the original video" else "Keeps the original video"

    /**
     * Spoken when Save Clips starts working, because the overlay that replaces the grid is a progress spinner with
     * no accessible text of its own.
     */
    fun saveStarting(clipCount: Int): String =
        if (clipCount == 1) "Saving 1 clip to your gallery" else "Saving $clipCount clips to your gallery"

    /**
     * Spoken once every clip has landed. Without it the only completion signal is the spinner leaving.
     */
    fun saveFinished(clipCount: Int): String =
        if (clipCount == 1) "Saved 1 clip to your gallery" else "Saved $clipCount clips to your gallery"

    /**
     * One clip's failure, numbered like its card. A run reports its failures together, so without the number a
     * listener hearing two reasons cannot tell which clips they belong to — but a grid of one clip has nothing to
     * disambiguate, and "Clip 1 of 1" there is pure noise.
     */
    fun saveFailure(clipNumber: Int, clipCount: Int, reason: String): String {
        if (clipCount <= 1) return reason
        return "Clip $clipNumber of $clipCount: $reason"
    }

    /**
     * "1 clip" / "N clips", read on entering the grid. A run's result is otherwise reachable only by swiping every
     * card and counting, and a run that found nothing has to say so rather than read as an empty screen.
     */
    fun gridLabel(clipCount: Int): String = when (clipCount) {
        0 -> "No clips"
        1 -> "1 clip"
        else -> "$clipCount clips"
    }

    /** The zero-tricks notice's text, shared by the visible notice and its announcement so the two cannot drift. */
    val noTricksFound: String get() = "No tricks found"

    // Filters

    /**
     * How many clips the filters leave of how many there are: the grid's status line and its label, and the
     * filter sheet's count. "23 of 97 clips shown".
     */
    fun shownClips(shown: Int, total: Int): String =
        if (total == 1) "$shown of 1 clip shown" else "$shown of $total clips shown"

    /**
     * The confidence filter's setting, beside its slider and as the slider's value: "Any", or the least a clip
     * needs, "60% or more".
     */
    fun minimumConfidence(value: Float): String {
        val percent = roundedHalfAwayFromZero(value * 100).toInt()
        return if (percent == 0) "Any" else "$percent% or more"
    }

    /** The filter button's value, so its filled glyph isn't the only sign that a filter is on. */
    fun filterState(isActive: Boolean): String = if (isActive) "On" else "Off"

    /** How far reading the clips' shirt colours has got: "Reading shirt colors, 34 of 97". */
    fun readingShirtColors(read: Int, total: Int): String = "Reading shirt colors, $read of $total"

    /**
     * One clip in the filter sheet's picker: its length, and that its top couldn't be read when it couldn't, since
     * a disabled tile otherwise says nothing about why.
     */
    fun shirtColorClipLabel(spokenDuration: String, isUnreadable: Boolean): String {
        if (!isUnreadable) return spokenDuration
        return "$spokenDuration, no shirt color found"
    }

    /** `ListFormatter`'s English join: "a", "a and b", "a, b, and c". */
    private fun joinedAsList(items: List<String>): String = when (items.size) {
        0 -> ""
        1 -> items[0]
        2 -> "${items[0]} and ${items[1]}"
        else -> items.dropLast(1).joinToString(", ") + ", and " + items.last()
    }

    /** Swift's `rounded()`: to the nearest, halves away from zero. */
    private fun roundedHalfAwayFromZero(value: Float): Float {
        val whole = truncate(value)
        return if (abs(value - whole) >= 0.5f) whole + sign(value) else whole
    }
}
