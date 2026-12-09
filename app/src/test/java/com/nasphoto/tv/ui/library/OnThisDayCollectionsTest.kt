/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.library

import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class OnThisDayCollectionsTest {
    @Test
    fun groupsPhotosWithinSevenDaysFromEarlierYears() {
        val today = LocalDate.of(2026, 12, 9)
        val newer = photo("newer", today.minusYears(1)).copy(captureTime = LocalTime.of(20, 0))
        val older = photo("older", today.minusYears(1)).copy(captureTime = LocalTime.of(8, 0))
        val oldest = photo("oldest", today.minusYears(3))
        val firstDay = photo("first-day", today.minusYears(1).minusDays(7))
        val lastDay = photo("last-day", today.minusYears(1).plusDays(7))
        val photos = listOf(
            oldest, older, newer, newer, firstDay, lastDay,
            photo("too-early", today.minusYears(1).minusDays(8)),
            photo("too-late", today.minusYears(1).plusDays(8)),
            photo("today", today),
            photo("future", today.plusYears(1)),
            photo("video", today.minusYears(1)).copy(type = MediaType.VIDEO),
        )

        val collections = onThisDayCollections(photos, today)

        assertEquals(listOf("2025 年这几天", "2023 年这几天"), collections.map { it.title })
        assertEquals(listOf(lastDay, newer, older, firstDay), collections.first().items)
        assertEquals(listOf(oldest), collections.last().items)
    }

    @Test
    fun usesFebruary28AsTheAnniversaryInNonLeapYears() {
        val today = LocalDate.of(2028, 2, 29)
        val nearby = photo("nearby", LocalDate.of(2027, 2, 28))
        val match = photo("leap-day", LocalDate.of(2024, 2, 29))

        val collections = onThisDayCollections(listOf(nearby, match), today)
        assertEquals(listOf("2027 年这几天", "2024 年这几天"), collections.map { it.title })
        assertEquals(listOf(nearby, match), collections.flatMap { it.items })
    }

    @Test
    fun crossesYearBoundaryButExcludesPhotosFromTheCurrentYear() {
        val today = LocalDate.of(2026, 1, 2)
        val before = photo("december", LocalDate.of(2024, 12, 31))
        val after = photo("january", LocalDate.of(2025, 1, 9))
        val current = photo("current", LocalDate.of(2026, 1, 1))

        val collections = onThisDayCollections(listOf(before, after, current), today)

        assertEquals("2025 年这几天", collections.single().title)
        assertEquals(listOf(after, before), collections.single().items)
        assertTrue(onThisDayCollections(listOf(current), today).isEmpty())
    }

    private fun photo(id: String, date: LocalDate) =
        MediaItem(id, id, MediaType.PHOTO, url = "photo/$id", dateTaken = date)
}
