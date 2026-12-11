package com.hoiekim.turnip.home

import com.hoiekim.turnip.photos.MediaAssetCollection
import com.hoiekim.turnip.photos.MediaColumnNames
import com.hoiekim.turnip.photos.MediaPredicate

/**
 * Home's gallery filter selection — mirrors a gallery app's own filter menu: All Items, Favorites, or a specific
 * album. "Edited" is deliberately not offered: the media library has no fetch-level predicate for it, only a
 * per-asset scan, which would make every filter change scale with library size instead of staying fetch-level
 * like the other cases.
 */
sealed class GalleryFilter {
    data object All : GalleryFilter()

    data object Favorites : GalleryFilter()

    /** Equal to another album filter by the album's identifier alone, whatever its title says by now. */
    class Album(val value: MediaAssetCollection) : GalleryFilter() {
        override fun equals(other: Any?): Boolean =
            other is Album && other.value.localIdentifier == value.localIdentifier

        override fun hashCode(): Int = value.localIdentifier.hashCode()

        override fun toString(): String = "Album(${value.localIdentifier})"
    }

    /**
     * The fetch's predicate for this filter, always restricted to videos. Pure and separated from
     * `VideoLibraryViewModel` so the mapping is unit-testable without a real media library. An album's own
     * restriction is the fetch itself (`PhotoLibrary.fetchAssets(collection:options:)`), as on iOS. Favorites
     * reads `IS_FAVORITE`, which MediaStore has from Android 11: on Android 10 the favorites fetch is empty.
     */
    val predicate: MediaPredicate
        get() {
            val video = MediaPredicate(
                "${MediaColumnNames.MEDIA_TYPE} = ?",
                listOf(MediaColumnNames.MEDIA_TYPE_VIDEO.toString()),
            )
            return when (this) {
                All, is Album -> video
                Favorites -> MediaPredicate.and(
                    listOf(video, MediaPredicate("${MediaColumnNames.IS_FAVORITE} = ?", listOf("1"))),
                )
            }
        }

    /** Display text for the filter menu's rows and the empty-state message. */
    val label: String
        get() = when (this) {
            All -> "All Items"
            Favorites -> "Favorites"
            is Album -> value.localizedTitle ?: "Album"
        }
}
