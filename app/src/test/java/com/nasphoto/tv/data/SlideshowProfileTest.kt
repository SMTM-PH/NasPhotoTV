/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data

import com.nasphoto.tv.data.model.NasAccount
import com.nasphoto.tv.data.model.NasConnection
import com.nasphoto.tv.data.model.ScreensaverSettings
import com.nasphoto.tv.data.model.ScreensaverSettings.SlideshowTransition
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SlideshowProfileTest {
    @Test
    fun builtInMusicSurvivesProfileStorageWithoutReadingUploads() {
        assertEquals(2, SlideshowMusic.builtIns.distinctBy { it.key }.size)
        for (track in SlideshowMusic.builtIns) {
            val profile = SlideshowProfile.from(ScreensaverSettings(musicTrackName = track.key))
            val restored = requireNotNull(SlideshowProfile.decode(profile.encode()))
            assertEquals(track, SlideshowMusic.selected(restored.trackName) { error("无需读取手机上传目录") })
            assertNotEquals(track.key, SlideshowMusic.sanitizeName(track.key))
        }
    }

    @Test
    fun noImplicitMusicAndNoFallbackWhenNamedUploadDisappears() {
        val uploads = listOf(File("最新.mp3"), File("旧曲.wav"))
        val default = SlideshowProfile.from(ScreensaverSettings())
        assertNull(SlideshowMusic.selected(default.trackName) { emptyList() })
        assertEquals("最新.mp3", SlideshowMusic.selected(null) { uploads }?.title)
        assertEquals("旧曲.wav", SlideshowMusic.selected("旧曲.wav") { uploads }?.title)
        assertNull(SlideshowMusic.selected("已删除.mp3") { uploads })
        assertNull(SlideshowMusic.selected("builtin:unknown") { uploads })
    }

    @Test
    fun restoresNamedTrackAndMuteAfterSerialization() {
        val profile = SlideshowProfile(15, SlideshowTransition.CUT, false, "旅行 · 现场.wav", SlideshowProfile.Frame.WHITE)
        assertEquals(profile, SlideshowProfile.decode(profile.encode()))
    }

    @Test
    fun restoresLatestTrackModeAndIgnoresUnreadableProfiles() {
        val profile = SlideshowProfile(5, SlideshowTransition.SHOWCASE, true)
        assertEquals(profile, SlideshowProfile.decode(profile.encode()))
        assertNull(SlideshowProfile.decode("""{"transition":"UNKNOWN"}"""))
    }

    @Test
    fun legacyProfilesUseNoFrameAndKeepExistingSettings() {
        val legacy = """{"interval":10,"transition":"DISSOLVE","music":false,"track":"旅行.wav"}"""
        assertEquals(
            SlideshowProfile(10, SlideshowTransition.DISSOLVE, false, "旅行.wav"),
            SlideshowProfile.decode(legacy),
        )
    }

    @Test
    fun ownerSeparatesNasAndAccountButSurvivesCredentialChanges() {
        val account = NasAccount(id = "saved-account", username = "viewer", password = "first")
        val nas = NasConnection(host = "example.test", accounts = listOf(account), activeAccountId = account.id)
        val owner = nas.localMediaOwnerKey()

        assertEquals(owner, nas.withAccount(account.copy(password = "second", accessCode = "changed")).localMediaOwnerKey())
        assertNotEquals(owner, nas.withAccount(account.copy(username = "another")).localMediaOwnerKey())
        assertNotEquals(owner, nas.copy(host = "other.test").localMediaOwnerKey())
        assertNotEquals(owner, nas.copy(basePath = "/other").localMediaOwnerKey())
        val upper = nas.copy(basePath = "/Family")
        val lower = nas.copy(basePath = "/family")
        assertNotEquals(upper.localMediaOwnerKey(), lower.localMediaOwnerKey())
        assertNotEquals(upper.mediaIdentityKey(), lower.mediaIdentityKey())
    }
}
