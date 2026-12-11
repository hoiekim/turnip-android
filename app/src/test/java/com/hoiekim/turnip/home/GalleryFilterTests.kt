package com.hoiekim.turnip.home

import com.hoiekim.turnip.photos.MediaAssetCollection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `GalleryFilter`'s predicate mapping is the reachable, testable seam: the MediaStore selection each filter puts
 * on the fetch. (`media_type = 3` is MediaStore's video type, PhotoKit's `mediaType == 2`; `is_favorite` is
 * PhotoKit's `favorite`.) The iOS suite leaves `.album`'s identifier-only equality to the compiler, because a
 * `PHAssetCollection` can't be built without a library; an album here is a plain value, so the last test pins it.
 */
class GalleryFilterTests {
    @Test
    fun allRestrictsToVideosOnly() {
        val format = GalleryFilter.All.predicate.predicateFormat
        assertTrue(format, format.contains("media_type = 3"))
        assertFalse(format, format.contains("favorite"))
    }

    @Test
    fun favoritesRestrictsToVideosAndFavorited() {
        val format = GalleryFilter.Favorites.predicate.predicateFormat
        assertTrue(format, format.contains("media_type = 3"))
        assertTrue(format, format.contains("is_favorite = 1"))
    }

    @Test
    fun allEqualsItself() {
        assertEquals(GalleryFilter.All, GalleryFilter.All)
    }

    @Test
    fun favoritesEqualsItself() {
        assertEquals(GalleryFilter.Favorites, GalleryFilter.Favorites)
    }

    @Test
    fun allIsNotEqualToFavorites() {
        assertNotEquals(GalleryFilter.All, GalleryFilter.Favorites)
    }

    @Test
    fun allLabelIsAllItems() {
        assertEquals("All Items", GalleryFilter.All.label)
    }

    @Test
    fun favoritesLabelIsFavorites() {
        assertEquals("Favorites", GalleryFilter.Favorites.label)
    }

    /** Android only: an album filter is the same filter by identifier, whatever the album's title reads by now. */
    @Test
    fun albumsAreEqualByIdentifierAlone() {
        val camera = GalleryFilter.Album(MediaAssetCollection("17", "Camera"))
        assertEquals(camera, GalleryFilter.Album(MediaAssetCollection("17", "DCIM")))
        assertNotEquals(camera, GalleryFilter.Album(MediaAssetCollection("18", "Camera")))
        assertNotEquals(camera, GalleryFilter.All)
        assertEquals("Camera", camera.label)
        assertEquals("Album", GalleryFilter.Album(MediaAssetCollection("19", null)).label)
    }
}
