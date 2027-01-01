/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.library

import com.nasphoto.tv.data.model.Album
import com.nasphoto.tv.data.model.AlbumType
import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressiveLibraryTest {
    private val years = listOf(2026, 2020, 2015)

    @Test
    fun selectedYearIsReadyIndependentlyOfOtherYears() {
        val loaded = setOf(2015)
        assertEquals(SearchCoverage(false, null), searchCoverage(2015, years, loaded, emptySet(), true, null))
        assertEquals(SearchCoverage(false, null), searchCoverage(2015, years, loaded, setOf(2020), false, "未读完"))
        assertTrue(searchCoverage(2026, years, loaded, emptySet(), true, null).loading)
        assertTrue(searchCoverage(null, years, loaded, emptySet(), true, null).loading)
        assertNotNull(searchCoverage(2020, years, loaded, setOf(2020), true, null).error)
        assertNotNull(searchCoverage(null, years, loaded, setOf(2020), false, "未读完").error)
        assertNotNull(searchCoverage(2020, years, loaded, emptySet(), false, null).error)
        assertEquals(SearchCoverage(false, null), searchCoverage(null, years, years.toSet(), emptySet(), false, null))
    }

    @Test
    fun filteredMediaKeepTheirIdentityWhenNewerYearsArrive() {
        val photo = MediaItem("old", "旧照", MediaType.PHOTO, "", dateTaken = LocalDate.of(2015, 8, 1),
            filePath = "/photos/夏日旅行.jpg", extension = "jpg")
        val video = photo.copy(id = "video", type = MediaType.VIDEO, filePath = "/photos/夏日旅行.mp4", extension = "mp4")
        val newer = photo.copy(id = "new", dateTaken = LocalDate.of(2026, 8, 1))
        val mixed = listOf(newer, photo, video)
        val filters = FindMediaFilters(2015, MediaType.PHOTO, "夏日")
        assertEquals(listOf(photo), mixed.filter(filters::matches))
        assertEquals(listOf(video), mixed.filter(filters.copy(kind = MediaType.VIDEO, query = ".MP4")::matches))
        assertFalse(filters.copy(year = 2026).matches(photo))
        assertTrue(filters.copy(query = "2015/08").matches(photo))
        assertEquals(1, mixed.restoreCardIndex(photo.id, 0) { it.id })
    }

    @Test
    fun deepFocusAndOpenUseTheKnownPositionAndValidateItAfterReordering() {
        val photo = MediaItem("9500", "旧照", MediaType.PHOTO, "", dateTaken = LocalDate.of(2015, 1, 1))
        var reads = 0
        val items = object : AbstractList<MediaItem>() {
            override val size = 10_001
            override fun get(index: Int): MediaItem {
                reads++
                check(index == 9500) { "Unexpected full scan at $index" }
                return photo
            }
        }
        assertEquals(9500, items.restoreCardIndex(photo.id, 9500) { it.id })
        var opened = -1
        val show: (List<MediaItem>, Int, String) -> Unit = { _, index, _ -> opened = index }
        val play: (List<MediaItem>, Int, String) -> Unit = { _, _, _ -> error("Not a video") }
        openMedia(photo, items, "找照片", show, play, 9500)
        assertEquals(9500, opened)
        assertEquals(2, reads)
        val changed = listOf(photo.copy(id = "new"), photo)
        assertEquals(1, changed.restoreCardIndex(photo.id, 0) { it.id })
        openMedia(photo, changed, "找照片", show, play, 0)
        assertEquals(1, opened)
    }

    @Test
    fun pinAndUnpinMoveFocusWithTheSameAlbumWithoutChangingNasOrder() {
        val albums = (1..301).map { Album("$it", "相册 $it", "", 1) }
        val withPins = orderedAlbums(albums, listOf("301", "3", "301"))
        assertEquals(listOf("301", "3", "1", "2", "4"), withPins.take(5).map { it.id })
        assertEquals(albums.size, withPins.size)
        assertEquals(0, withPins.restoreCardIndex("301", 300) { it.id })
        val unpinned = orderedAlbums(albums, emptyList())
        assertEquals(albums, unpinned)
        assertEquals(300, unpinned.restoreCardIndex("301", 0) { it.id })
    }

    @Test
    fun removedOrUnauthorizedPinsCannotCreateCardsAndMissingFocusStaysNearby() {
        val first = Album("1", "当前相册", "own", 1)
        val second = Album("2", "分享给我", "shared", 2)
        val stale = second.copy(name = "重复", coverUrl = "stale")
        val inputs = listOf(first, second, stale, first.copy(id = "folder:path:/a"),
            first.copy(id = "smart", isSmart = true, type = AlbumType.SMART_CATEGORY))
        val pins = listOf("removed", "2", "smart", "folder:path:/a")
        assertEquals(listOf(second, first), orderedAlbums(inputs, pins))
        val readable = orderedAlbums(listOf(first), pins)
        assertEquals(listOf(first), readable)
        assertEquals(0, readable.restoreCardIndex("2", 1) { it.id })
        assertTrue(orderedAlbums(emptyList(), pins).isEmpty())
    }
}
