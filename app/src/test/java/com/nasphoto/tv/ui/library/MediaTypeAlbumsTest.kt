/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.library

import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaTypeAlbumsTest {
    @Test
    fun groupsSpecialFormatsAlongsideTheirBaseMediaType() {
        val live = item("live").copy(isLive = true)
        val raw = item("raw").copy(extension = "dng")
        val screenshot = item("Screenshot_20261209")
        val screenshotByFolder = item("saved-image").copy(filePath = "/photos/Screenshots/saved-image.png")
        val photo360 = item("panorama").copy(resolution = "6000x3000")
        val video360 = item("park_360", MediaType.VIDEO).copy(resolution = "3840x1920")
        val movie = item("cinema", MediaType.VIDEO).copy(resolution = "3840x1920")
        val other = item("Screenshotter")
        val audio = item("audio", MediaType.AUDIO)

        val albums = mediaTypeAlbums(listOf(live, raw, screenshot, screenshotByFolder, photo360, video360, movie, other, audio))
        val groups = albums.associate { it.album.name to it.items }

        assertEquals(listOf(live, raw, screenshot, screenshotByFolder, photo360, other), groups["照片"])
        assertEquals(listOf(video360, movie), groups["视频"])
        assertEquals(listOf(live), groups["实况 / 动态照片"])
        assertEquals(listOf(screenshot, screenshotByFolder), groups["屏幕截图"])
        assertEquals(listOf(raw), groups["RAW"])
        assertEquals(listOf(photo360, video360), groups["全景 / 360°"])
        assertEquals(albums.map { it.items.size }, albums.map { it.album.itemCount })
    }

    @Test
    fun keepsEmptyCategoriesAndUsesAUsableCover() {
        val missing = item("missing").copy(url = "", thumbnailUrl = "")
        val preview = item("preview").copy(thumbnailUrl = "photo/thumbnail")
        val albums = mediaTypeAlbums(listOf(missing, preview))

        assertEquals(6, albums.size)
        assertEquals("photo/thumbnail", albums.first().album.coverUrl)
        assertEquals(List(5) { 0 }, albums.drop(1).map { it.album.itemCount })
    }

    private fun item(name: String, type: MediaType = MediaType.PHOTO) =
        MediaItem(name, name, type, url = "media/$name")
}
