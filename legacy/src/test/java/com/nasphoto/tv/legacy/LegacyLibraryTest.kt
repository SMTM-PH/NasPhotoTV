/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.legacy

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyLibraryTest {
    private fun page(vararg ids: Int, total: Int? = null) = JSONObject().apply {
        put("list", JSONArray(ids.map { JSONObject().put("id", it).put("albumId", it) }))
        if (total != null) put("total", total)
    }

    @Test
    fun bothDirectoriesReachTheLastAlbumOnShortAndOverlappingPages() {
        for ((section, suffix) in listOf(
            Section.PERSONAL to "album/list", Section.SHARED to "album_grant/list_to_me",
        )) {
            val offsets = mutableListOf<Int>()
            val library = LegacyLibrary { path, params ->
                assertEquals("/p/api/v1/$suffix", path)
                assertEquals("24", params["limit"])
                val offset = params.getValue("offset").toInt()
                offsets.add(offset)
                when (offset) {
                    0 -> page(1, 2).put("total", "4")
                    2 -> page(2, 3)
                    4 -> page(1, 4, 4, total = 0)
                    else -> error("多余的请求")
                }
            }
            val seen = linkedSetOf<Long>()
            var result = library.read(Shelf(section), 0, seen)
            while (true) {
                assertEquals(4, result.shelf.expected)
                for (tile in result.tiles) assertTrue(seen.add(tile.id))
                result = library.read(result.shelf, result.next ?: break, seen)
            }
            assertEquals(listOf(0, 2, 4), offsets)
            assertEquals(listOf(1L, 2L, 3L, 4L), seen.toList())
        }
    }

    @Test
    fun missingTotalRequiresAnEmptyPageEvenWhenTheServerShrinksPages() {
        val library = LegacyLibrary { _, params ->
            if (params["offset"] == "0") page(9, 9) else page()
        }
        val first = library.read(Shelf(Section.PERSONAL), 0, emptySet())
        assertEquals(2, first.next)
        assertEquals(9L, first.tiles.single().id)
        val end = library.read(first.shelf, 2, setOf(9L))
        assertTrue(end.tiles.isEmpty())
        assertNull(end.next)
    }

    @Test
    fun incompleteOrDuplicateAlbumPageCanRetryAtTheSameRawOffset() {
        val existing = setOf(1L, 2L, 3L)
        val shelf = Shelf(Section.ALBUM, album = 87, expected = 4)
        var response = page()
        val library = LegacyLibrary { path, params ->
            assertEquals("/p/api/v1/album/photos", path)
            assertEquals("87", params["album_id"])
            assertEquals("4", params["offset"])
            response
        }
        for (bad in listOf(page(), page(1, 2), page(4, total = 3), page(0), JSONObject())) {
            response = bad
            assertThrows(NasFailure::class.java) { library.read(shelf, 4, existing) }
        }
        response = page(4)
        val last = library.read(shelf, 4, existing)
        assertEquals(4L, last.tiles.single().id)
        assertNull(last.next)
    }

    @Test
    fun galleryUsesTimelineCountAndKeepsVideoClassificationConsistentWithStreamUrl() {
        val library = LegacyLibrary { path, params ->
            if (path.endsWith("/timeline")) {
                val day = JSONObject().put("year", 2015).put("itemCount", 3)
                JSONObject().put("list", JSONArray().put(day))
            } else {
                assertEquals("2015:01:01 00:00:00", params["start_time"])
                assertEquals("2015:12:31 23:59:59", params["end_time"])
                val file = JSONObject().put("id", 1).put("category", "other").put("fileType", "VIDEO")
                val photo = JSONObject().put("id", 2).put("photoUUID", "sample")
                JSONObject().put("list", JSONArray().put(file).put(photo)).put("total", 2)
            }
        }
        val byYear = library.read(Shelf(Section.YEARS), 0, emptySet())
        val photos = library.read(byYear.tiles.single().child!!, 0, emptySet())
        assertEquals(3, photos.shelf.expected)
        assertEquals(2, photos.next)
        assertTrue(photos.tiles.first().video)
        assertEquals("/p/api/v1/stream/v/1", photos.tiles.first().full)
        assertFalse(photos.tiles.last().video)
        assertEquals("/p/api/v1/stream/p/t/2/o/sample", photos.tiles.last().full)
    }
}
