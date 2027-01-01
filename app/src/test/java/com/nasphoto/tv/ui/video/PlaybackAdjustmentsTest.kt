/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.video

import androidx.media3.common.C
import com.nasphoto.tv.data.model.VideoOutput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackAdjustmentsTest {
    private val hd = Resolution(1280, 720)
    private val fullHd = Resolution(1920, 1080)
    private val original = PlaybackAdjustments(
        resume = true,
        positionMs = 13_000L,
        durationMs = 100_000L,
        canSetSpeed = true,
        resolutions = listOf(hd, fullHd),
    )

    @Test
    fun draftMovesByFivePercentAndClampsToTheClip() {
        assertEquals(18_000L, original.adjust(1).targetMs)
        assertEquals(8_000L, original.adjust(-1).targetMs)
        assertEquals(0L, original.adjust(-1).adjust(-1).adjust(-1).targetMs)
        assertEquals(100_000L, original.copy(positionMs = 99_000L).adjust(1).targetMs)
        assertEquals(101L, original.copy(positionMs = 0L, durationMs = 2_001L).adjust(1).targetMs)
        assertNull(original.targetMs)
    }

    @Test
    fun changingSpeedPreservesPauseAndDoesNotSeek() {
        val speed = original.copy(resume = false).move(1)
        assertEquals(VideoSetting.SPEED, speed.focus)
        assertEquals("1.25×", speed.adjust(1).speed.speedLabel)
        assertEquals("0.75×", speed.adjust(-1).speed.speedLabel)
        val maximum = speed.adjust(1).adjust(1).adjust(1).adjust(1)
        assertEquals("2×", maximum.speed.speedLabel)
        assertFalse(maximum.resume)
        assertNull(maximum.targetMs)
        assertEquals("0.5×", speed.adjust(-1).adjust(-1).adjust(-1).speed.speedLabel)
        assertEquals(speed.speed, speed.copy(canSetSpeed = false).adjust(1).speed)
    }

    @Test
    fun onlyActualResolutionsCanBeSelectedAndAutomaticIsRecoverable() {
        val quality = original.move(1).move(1)
        assertEquals(VideoSetting.OUTPUT, quality.move(1).focus)
        assertEquals(hd, quality.adjust(1).quality)
        assertEquals(fullHd, quality.adjust(1).adjust(1).quality)
        assertNull(quality.adjust(1).adjust(-1).quality)
        for (choices in listOf(emptyList(), listOf(fullHd))) {
            val single = quality.copy(resolutions = choices)
            assertFalse(single.canSelectQuality)
            assertNull(single.adjust(1).quality)
        }
    }

    @Test
    fun outputSwitchKeepsSeekPauseAndAvailableTrackOnlyForTheCurrentClip() {
        val draft = original.copy(resume = false, quality = hd).adjust(1).move(1).move(1).move(1)
        assertEquals(VideoSetting.OUTPUT, draft.move(1).focus)
        assertNull(draft.restartForOutput(VideoOutput.STANDARD))
        val changed = draft.adjust(1)
        assertEquals(
            VideoStart(VideoOutput.COMPATIBLE, 18_000L, play = false, quality = hd),
            changed.restartForOutput(VideoOutput.STANDARD),
        )
        assertNull(changed.adjust(-1).restartForOutput(VideoOutput.STANDARD))
        assertEquals(
            VideoStart(VideoOutput.COMPATIBLE, play = false),
            changed.refresh(0L, false, listOf(fullHd)).restartForOutput(VideoOutput.STANDARD),
        )
        val standard = original.restartForOutput(VideoOutput.COMPATIBLE)
        assertEquals(VideoStart(positionMs = 13_000L), standard)
        assertFalse(VideoStart().output.usesTexture(0))
        assertTrue(VideoOutput.STANDARD.usesTexture(90))
        assertTrue(VideoOutput.COMPATIBLE.usesTexture(0))
    }

    @Test
    fun trackUpdatesPreserveValidDraftValuesAndDropStaleSelections() {
        val preparing = original.refresh(0L, false, emptyList())
        assertFalse(preparing.canSeek)
        assertNull(preparing.adjust(1).targetMs)
        val ready = preparing.refresh(100_000L, true, listOf(hd, fullHd))
        val draft = ready.adjust(1).move(1).adjust(-1).move(1).adjust(1)
        val changed = draft.refresh(16_000L, true, listOf(fullHd))
        assertNull(changed.quality)
        assertEquals(16_000L, changed.targetMs)
        assertEquals("0.75×", changed.speed.speedLabel)
        assertTrue(changed.resume)
        assertNull(changed.refresh(0L, false, emptyList()).targetMs)
    }

    @Test
    fun ignoresTrickAndAuxiliaryTracksAndAccountsForDisplayRotation() {
        assertNull(playbackResolution(320, 180, 0, C.ROLE_FLAG_TRICK_PLAY or C.ROLE_FLAG_MAIN))
        assertNull(playbackResolution(1920, 1080, 0, C.ROLE_FLAG_AUXILIARY))
        assertNull(playbackResolution(0, -1, 0, C.ROLE_FLAG_MAIN))
        assertEquals(fullHd, playbackResolution(1080, 1920, 90, C.ROLE_FLAG_MAIN))
        assertEquals("1920×1080", fullHd.label)
    }
}
