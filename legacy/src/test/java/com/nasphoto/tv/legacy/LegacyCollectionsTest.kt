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
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyCollectionsTest {
    private fun rows(items: List<JSONObject>) = JSONObject().put("list", JSONArray(items))
    private fun ids(range: IntRange) = rows(range.map { JSONObject().put("id", it) })
    private fun day(day: Int, count: Int) = JSONObject()
        .put("year", 2026).put("month", 1).put("day", day).put("itemCount", count)

    @Test
    fun peopleKeepStablePaginationWithoutExposingHiddenOrDuplicateFaces() {
        var reads = 0
        val get: (String, Map<String, String>) -> JSONObject = { path, params ->
            assertTrue(path.endsWith("/ai-person/list"))
            assertEquals("true", params["getAll"])
            reads++
            if (reads > 1) ids(77..77) else rows(
                (1..28).map { JSONObject().put("id", it).put("faceId", 100 + it) } + listOf(
                    JSONObject().put("id", 2).put("isHide", 1),
                    JSONObject().put("id", 3).put("isHide", true),
                    JSONObject().put("id", 3).put("name", "仍隐藏"),
                    JSONObject().put("id", 4).put("isHide", "1"),
                ),
            )
        }
        val first = LegacyLibrary(get).read(Shelf(Section.PEOPLE), 0, emptySet())
        assertEquals(24, first.tiles.size)
        assertEquals("/p/api/v1/stream/face/101", first.tiles.first().thumb)
        val person = first.tiles.first().child!!
        assertEquals(Section.PERSON, person.section)
        assertEquals(1L, person.album)
        assertNull(person.directory)
        val last = LegacyLibrary(get).read(first.shelf, first.next!!, emptySet())
        assertEquals(listOf(1L) + (5L..28L), (first.tiles + last.tiles).map { it.id })
        assertNull(last.next)
        val back = LegacyLibrary(get).read(last.shelf, 0, emptySet())
        assertSame(first.shelf.directory, back.shelf.directory)
        assertEquals(first.tiles, back.tiles)
        assertEquals(1, reads)
        val reopened = LegacyLibrary(get).read(Shelf(Section.PEOPLE), 0, emptySet())
        assertEquals(77L, reopened.tiles.single().id)
        assertEquals(2, reads)
    }

    @Test
    fun personCursorContinuesOnTheSameDayThenStartsTheOlderDayAtZero() {
        var timelines = 0
        val library = LegacyLibrary { path, args ->
            if (path.endsWith("/timeLine")) {
                assertEquals("42", args["id"])
                timelines++
                rows(listOf(day(1, 2), day(2, 26)))
            } else {
                assertTrue(path.endsWith("/photoLibrary/list"))
                assertEquals("42", args["album_id"])
                assertEquals("42", args["personId"])
                assertEquals(args["start_time"], args["startTime"])
                assertEquals(args["end_time"], args["endTime"])
                when (args["startTime"] to args["offset"]) {
                    "2026:01:02 00:00:00" to "0" -> ids(1..20)
                    "2026:01:02 00:00:00" to "20" -> ids(21..24)
                    "2026:01:02 00:00:00" to "24" -> ids(25..26)
                    "2026:01:01 00:00:00" to "0" -> ids(27..28)
                    else -> error("意外的时间范围或偏移")
                }
            }
        }
        val first = library.read(Shelf(Section.PERSON, album = 42), 0, emptySet())
        val rest = library.read(first.shelf, first.next!!, first.tiles.map { it.id }.toSet())
        assertEquals((1L..28L).toList(), (first.tiles + rest.tiles).map { it.id })
        assertEquals(1, timelines)
        assertNull(rest.next)
    }

    @Test
    fun sparsePersonTimelineLimitsEachPageToSixRequests() {
        var reads = 0
        val library = LegacyLibrary { path, args ->
            if (path.endsWith("/timeLine")) rows((1..7).map { day(it, 1) })
            else {
                reads++
                val id = args.getValue("startTime").substring(8, 10).toInt()
                ids(id..id)
            }
        }
        val first = library.read(Shelf(Section.PERSON, album = 5), 0, emptySet())
        assertEquals(6, reads)
        assertEquals((7L downTo 2L).toList(), first.tiles.map { it.id })
        val rest = library.read(first.shelf, first.next!!, first.tiles.map { it.id }.toSet())
        assertEquals(1L, rest.tiles.single().id)
        assertNull(rest.next)
    }

    @Test
    fun peopleRejectStaleOrIncompleteResultsInsteadOfSkippingToTheNextDay() {
        val library = LegacyLibrary { path, _ ->
            if (path.endsWith("/timeLine")) rows(listOf(day(1, 3))) else ids(8..8)
        }
        assertThrows(NasFailure::class.java) {
            library.read(Shelf(Section.PERSON, album = 12), 0, emptySet())
        }
    }

    @Test
    fun mapIndexSurvivesForwardAndBackAndOnlyFetchesTheSelectedPoint() {
        val points = (0..24).map {
            JSONObject().put("lat", 30.0).put("lon", 120.0 + it / 100000.0).put("count", 3)
                .put("poster", JSONObject().put("photoId", it + 8).put("uuid", "p$it").put("city", "杭州"))
        }
        var bounds = 0
        var directories = 0
        val get: (String, Map<String, String>) -> JSONObject = { path, args ->
            when {
                path.endsWith("/mapBoundary") -> {
                    bounds++
                    JSONObject().put("minLat", 30).put("maxLat", 30).put("minLon", 60).put("maxLon", 121)
                }
                path.endsWith("/previewAllPoint") -> {
                    directories++
                    if (args["west"] == "60.0") rows(points.take(1)) else rows(points)
                }
                else -> {
                    assertTrue(path.endsWith("/photoList"))
                    assertEquals("30.0", args["north"])
                    assertEquals(args["north"], args["south"])
                    assertEquals("120.0", args["west"])
                    assertEquals(args["west"], args["east"])
                    assertEquals("24", args["limit"])
                    when (args["offset"]) {
                        "0" -> ids(1..2)
                        "2" -> rows(listOf(JSONObject().put("id", 3).put("fileType", "video")))
                        else -> error("地点照片翻页错误")
                    }
                }
            }
        }
        val first = LegacyLibrary(get).read(Shelf(Section.PLACES), 0, emptySet())
        val last = LegacyLibrary(get).read(first.shelf, first.next!!, emptySet())
        assertEquals(1, last.tiles.size)
        assertNull(last.next)
        val back = LegacyLibrary(get).read(last.shelf, 0, emptySet())
        assertSame(first.shelf.directory, back.shelf.directory)
        assertEquals(1, bounds)
        assertEquals(2, directories)
        val card = first.tiles.first()
        assertTrue(card.title.contains("杭州"))
        assertEquals("/p/api/v1/stream/p/t/8/s/p0", card.thumb)
        assertNull(card.child!!.directory)
        val current = LegacyLibrary(get).read(card.child, 0, emptySet())
        assertFalse(current.tiles.first().video)
        val older = LegacyLibrary(get).read(current.shelf, current.next!!, setOf(1L, 2L))
        assertTrue(older.tiles.single().video)
        assertNull(older.next)
    }
}
