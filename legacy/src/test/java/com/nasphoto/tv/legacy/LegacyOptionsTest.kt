/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nasphoto.tv.legacy

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class LegacyOptionsTest {
    @Test fun onePhotoUrlIsNotTwoQualityChoices() {
        val photo = Tile(1, "单张", "/only", "/only")
        assertEquals(false, photo.hasTwoPhotoSizes)
        assertEquals(false, photo.copy(thumb = "").hasTwoPhotoSizes)
        assertEquals(false, photo.copy(full = "").hasTwoPhotoSizes)
        assertEquals(true, photo.copy(full = "/original").hasTwoPhotoSizes)
        assertEquals(false, photo.copy(full = "/movie", video = true).hasTwoPhotoSizes)
    }

    @Test fun orderSkipsHiddenCategoriesAndRoundTrips() {
        val layout = LegacyHome.default.toggle(Section.PLACES).move(Section.PLACES, -1)
        assertEquals(listOf(Section.GALLERY, Section.YEARS, Section.PERSONAL,
            Section.PLACES, Section.SHARED), layout.tabs)
        assertEquals(layout, LegacyHome.decode(layout.encode()))
        assertEquals(layout, layout.move(Section.PEOPLE, -1))
        assertEquals(Section.PEOPLE, layout.toggle(Section.PEOPLE).tabs[4])
    }

    @Test fun oldAndCorruptLayoutsKeepAnEntryAndRejectDetailRoutes() {
        assertEquals(LegacyHome.default, LegacyHome.decode("-GALLERY,PERSON,unknown"))
        val layout = LegacyHome.decode("PEOPLE,PEOPLE,ALBUM,-YEARS,PLACE")
        assertEquals(listOf(Section.PEOPLE), layout.tabs)
        assertEquals(layout, layout.toggle(Section.PEOPLE))
        assertEquals(layout, layout.toggle(Section.ALBUM))
        assertEquals(layout, layout.move(Section.PEOPLE, 1))
    }

    @Test fun everyRoundUsesAllFiveAnimationsWithoutRepeating() {
        val choices = LegacyMotions(Random(352))
        val expected = LegacyMotion.entries.toSet() - LegacyMotion.CUT - LegacyMotion.RANDOM
        assertEquals(5, expected.size)
        var previous: LegacyMotion? = null
        repeat(100) {
            val round = List(5) { choices.next(LegacyMotion.RANDOM) }
            assertEquals(expected, round.toSet())
            assertNotEquals(previous, round.first())
            previous = round.last()
        }
        for (mode in LegacyMotion.entries - LegacyMotion.RANDOM) assertEquals(mode, choices.next(mode))
    }
}
