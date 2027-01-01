/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.viewer

import com.nasphoto.tv.data.SlideshowProfile
import com.nasphoto.tv.data.ViewerPhotoQuality
import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType
import com.nasphoto.tv.data.model.ScreensaverSettings.SlideshowTransition
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ViewerPresentationTest {
    private val photo = MediaItem(
        "a", "全景", MediaType.PHOTO, "https://nas/o/a",
        thumbnailUrl = "https://nas/m/a", resolution = "4000x1800",
    )

    @Test
    fun defaultAndUnknownQualityKeepExistingOriginalBehavior() {
        assertEquals(ViewerPhotoQuality.ORIGINAL, ViewerPhotoQuality.fromName(null))
        assertEquals(ViewerPhotoQuality.ORIGINAL, ViewerPhotoQuality.fromName("UNKNOWN"))
        for (quality in ViewerPhotoQuality.entries) {
            assertEquals(quality, ViewerPhotoQuality.fromName(quality.name))
            assertEquals(quality, quality.other().other())
        }
    }

    @Test
    fun selectingThumbnailOnlyChangesTheDisplayedStill() {
        val live = photo.copy(isLive = true, liveUrl = "https://nas/live")
        val display = ViewerPhotoQuality.THUMBNAIL.forDisplay(live)
        assertEquals(live.copy(url = live.thumbnailUrl), display)
        assertSame(live, ViewerPhotoQuality.ORIGINAL.forDisplay(live))
        assertEquals("https://nas/o/a", live.url)
        val video = photo.copy(type = MediaType.VIDEO, url = "https://nas/video")
        assertSame(video, ViewerPhotoQuality.THUMBNAIL.forDisplay(video))
    }

    @Test
    fun missingThumbnailDoesNotTriggerAnOriginalRequest() {
        val missing = photo.copy(thumbnailUrl = "")
        assertEquals("", ViewerPhotoQuality.THUMBNAIL.forDisplay(missing).url)
        val oneSize = photo.copy(url = photo.thumbnailUrl)
        assertSame(oneSize, ViewerPhotoQuality.THUMBNAIL.forDisplay(oneSize))
    }

    @Test
    fun everyMotionCanBeSelectedAndRestoredWithoutChangingTheOtherOptions() {
        var profile = SlideshowProfile(10, SlideshowTransition.SHOWCASE, true, "旅行.wav")
        val seen = mutableSetOf<SlideshowTransition>()
        repeat(SlideshowTransition.entries.size) {
            seen += profile.transition
            assertEquals(profile, SlideshowProfile.decode(profile.encode()))
            assertEquals(profile, profile.stepTransition(reverse = false).stepTransition(reverse = true))
            if (profile.transition != SlideshowTransition.RANDOM) {
                val transitions = SlideshowTransitions(profile.transition)
                repeat(10) { assertEquals(profile.transition, transitions.next()) }
            }
            profile = profile.stepTransition(reverse = false)
        }
        assertEquals(SlideshowTransition.entries.toSet(), seen)
        assertEquals(SlideshowTransition.SHOWCASE, profile.transition)
    }

    @Test
    fun everyRandomRoundUsesAllFiveAnimationsOnceWithoutRepeatingAtTheBoundary() {
        val transitions = SlideshowTransitions(SlideshowTransition.RANDOM, Random(42))
        val expected = SlideshowTransition.entries.toSet() - SlideshowTransition.RANDOM - SlideshowTransition.CUT
        assertEquals(5, expected.size)
        var previous: SlideshowTransition? = null
        val rounds = List(20) {
            val round = List(expected.size) { transitions.next() }
            assertEquals(expected, round.toSet())
            assertNotEquals(previous, round.first())
            previous = round.last()
            round
        }
        assertNotEquals(1, rounds.distinct().size)
    }
}
