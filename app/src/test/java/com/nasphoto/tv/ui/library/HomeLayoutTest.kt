/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.library

import com.nasphoto.tv.data.HomeLayout
import com.nasphoto.tv.data.HomeSection
import com.nasphoto.tv.data.HomeSection.MEMORIES
import com.nasphoto.tv.data.HomeSection.PEOPLE
import com.nasphoto.tv.data.HomeSection.PLACES
import com.nasphoto.tv.data.HomeSection.SMART
import com.nasphoto.tv.data.HomeSection.YEARS
import com.nasphoto.tv.data.model.Album
import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType
import com.nasphoto.tv.data.model.Person
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class HomeLayoutTest {
    @Test
    fun defaultKeepsSmartCategoriesAndMemoriesAndLastVisibleCannotBeHidden() {
        val initial = HomeLayout.decode(null)
        assertEquals(listOf(SMART, MEMORIES), initial.sections)
        assertEquals(listOf(SMART), initial.menuSections(showMemories = false))
        assertEquals(initial.sections, initial.menuSections(showMemories = true))
        val only = initial.toggle(SMART)
        assertEquals(listOf(MEMORIES), only.sections)
        assertEquals(only.sections, only.menuSections(showMemories = false))
        assertEquals(only, only.toggle(MEMORIES))
        assertEquals(initial, only.toggle(SMART))
    }

    @Test
    fun priorityAndHiddenPositionsSurviveRestoringTheLayout() {
        val layout = HomeLayout.Default.toggle(PEOPLE).move(PEOPLE, -1).move(PEOPLE, -1)
            .toggle(YEARS).toggle(PLACES).toggle(SMART)
        assertEquals(listOf(PEOPLE, MEMORIES, YEARS, PLACES), layout.sections)
        assertSame(layout, layout.move(PEOPLE, -1))
        assertSame(layout, layout.move(PLACES, 1))
        val saved = HomeLayout.decode(layout.encode())
        assertEquals(layout, saved)
        assertEquals(saved.sections, saved.menuSections(showMemories = false))
        assertEquals(listOf(PEOPLE, SMART, MEMORIES, YEARS, PLACES), saved.toggle(SMART).sections)
        assertEquals(listOf(SMART, MEMORIES), HomeLayout.Default.sections)
    }

    @Test
    fun eachMoveSwapsVisibleNeighborsAndKeepsHiddenSlots() {
        val layout = HomeLayout.Default.toggle(MEMORIES).toggle(YEARS).toggle(PLACES)
        val moved = layout.move(YEARS, -1)
        assertEquals(listOf(YEARS, SMART, PLACES), moved.sections)
        assertEquals(listOf(YEARS, MEMORIES, PEOPLE, SMART, PLACES), moved.order)
        assertEquals(layout, moved.move(YEARS, 1))
        assertEquals(moved, HomeLayout.decode(moved.encode()))
        assertEquals(listOf(YEARS, PEOPLE, SMART, PLACES), moved.toggle(PEOPLE).sections)
    }

    @Test
    fun hiddenRowsAndVisibleBoundariesDoNotMove() {
        val layout = HomeLayout.Default.toggle(SMART).toggle(YEARS)
        assertEquals(listOf(MEMORIES, YEARS), layout.sections)
        assertSame(layout, layout.move(MEMORIES, -1))
        assertSame(layout, layout.move(YEARS, 1))
        assertSame(layout, layout.move(PEOPLE, -1))
        assertSame(layout, layout.move(PEOPLE, 1))
    }

    @Test
    fun onlyVisibleSectionCannotMoveOrBeHidden() {
        val only = HomeLayout.Default.toggle(SMART)
        assertSame(only, only.move(MEMORIES, -1))
        assertSame(only, only.move(MEMORIES, 1))
        assertSame(only, only.toggle(MEMORIES))
    }

    @Test
    fun unknownOrDuplicateSectionsNeverCreateBlankOrDuplicateMenus() {
        assertEquals(HomeLayout.Default, HomeLayout.decode("-SMART,OLD"))
        val restored = HomeLayout.decode("PLACES,-SMART,PLACES,UNKNOWN,YEARS")
        assertEquals(listOf(PLACES, YEARS), restored.sections)
        assertEquals(HomeSection.entries.toSet(), restored.order.toSet())
        assertEquals(HomeSection.entries.size, restored.order.size)
    }

    @Test
    fun yearsUseTimelineOrderWithinEachYearAndKeepPhotosAndVideos() {
        val old = MediaItem("a", "photo", MediaType.PHOTO, "p", dateTaken = LocalDate.of(2015, 6, 4))
        val video = old.copy(id = "b", type = MediaType.VIDEO)
        val recent = old.copy(id = "c", dateTaken = LocalDate.of(2026, 1, 1))
        val music = recent.copy(id = "d", type = MediaType.AUDIO)
        val cards = yearHomeCollections(listOf(old, video, recent, old, music))
        assertEquals(listOf("2026 年", "2015 年"), cards.map { it.title })
        assertEquals(recent, cards.first().cover)
        assertEquals(listOf(old, video), cards.last().items)
        assertEquals(2, cards.last().itemCount)
    }

    @Test
    fun peopleAndPlacesUseCurrentIndexCoversWithoutLoadingMedia() {
        val person = Person("id", "", "face", 4)
        val place = Album("id", "杭州", "city", 10, subtitle = "浙江")
        val face = peopleHomeCollections(listOf(person, person)).single()
        val city = placeHomeCollections(listOf(place)).single()
        assertEquals("未命名人物", face.title)
        assertEquals("face", face.cover.url)
        assertEquals("city", city.cover.url)
        assertEquals("浙江 · 10 项", city.subtitle)
        assertNotEquals(face.id, city.id)
        assertEquals(person.id, face.sourceId)
        assertEquals(place.id, city.sourceId)
        assertTrue(face.items.isEmpty() && city.items.isEmpty())
        assertTrue(peopleHomeCollections(emptyList()).isEmpty())
        assertTrue(placeHomeCollections(emptyList()).isEmpty())
    }
}
