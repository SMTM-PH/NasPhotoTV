/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.settings

import com.nasphoto.tv.data.SettingsStore
import com.nasphoto.tv.data.ViewerPhotoQuality
import com.nasphoto.tv.data.model.PlaybackSettings
import com.nasphoto.tv.data.model.PortraitFit
import com.nasphoto.tv.data.model.ScreensaverSettings
import com.nasphoto.tv.data.model.VideoOutput
import com.nasphoto.tv.data.model.VideoRotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsVideoOutputTest {
    @Test
    fun outputChoiceIsAlwaysAvailableInVideoSettings() {
        val key = SettingsKey.PB_VIDEO_OUTPUT
        assertTrue(key in SettingsRowsByGroup.getValue(SettingsGroup.PLAYBACK))
        assertTrue(ScreensaverSettings.Mode.entries.all { key.isAvailableInMode(it) })
        assertEquals(VideoOutput.STANDARD, SettingsStore.defaultPlayback.videoOutput)
    }

    @Test
    fun selectingThumbnailAndHidingInitialProgressAreIndependent() {
        assertTrue(SettingsKey.PHOTO_QUALITY in SettingsRowsByGroup.getValue(SettingsGroup.SLIDESHOW))
        assertTrue(SettingsKey.PB_SHOW_PROGRESS in SettingsRowsByGroup.getValue(SettingsGroup.PLAYBACK))
        assertTrue(SettingsStore.defaultPlayback.showProgressOnStart)
        val previous = SettingsStore.playback
        val quality = SettingsStore.photoQuality
        val feedback = SettingsFeedback()
        val actions = SettingsActions(SettingsStore, feedback) {}
        try {
            val initial = PlaybackSettings(videoOutput = VideoOutput.COMPATIBLE)
            SettingsStore.updatePlayback { initial }
            SettingsStore.updatePhotoQuality(ViewerPhotoQuality.ORIGINAL)
            actions.togglePhotoQuality()
            assertEquals(initial, SettingsStore.playback)
            actions.toggleStartProgress()
            assertEquals(initial.copy(showProgressOnStart = false), SettingsStore.playback)
            assertEquals(ViewerPhotoQuality.THUMBNAIL, SettingsStore.photoQuality)
            actions.togglePhotoQuality()
            actions.toggleStartProgress()
            assertEquals(ViewerPhotoQuality.ORIGINAL, SettingsStore.photoQuality)
            assertEquals(initial, SettingsStore.playback)
        } finally {
            SettingsStore.updatePlayback { previous }
            SettingsStore.updatePhotoQuality(quality)
            feedback.release()
        }
    }

    @Test
    fun togglingOutputPreservesAllOtherPlaybackPreferences() {
        val previous = SettingsStore.playback
        val feedback = SettingsFeedback()
        val actions = SettingsActions(SettingsStore, feedback) {}
        val initial = PlaybackSettings(
            autoPlayNext = false,
            loopMode = true,
            portraitFit = PortraitFit.FILL,
            rotation = VideoRotation.CW_90,
        )
        try {
            SettingsStore.updatePlayback { initial }
            actions.toggleVideoOutput()
            assertEquals(initial.copy(videoOutput = VideoOutput.COMPATIBLE), SettingsStore.playback)
            actions.toggleVideoOutput()
            assertEquals(initial, SettingsStore.playback)
        } finally {
            SettingsStore.updatePlayback { previous }
            feedback.release()
        }
    }
}
