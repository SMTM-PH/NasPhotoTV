/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.library

import com.nasphoto.tv.data.model.Album
import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType
import com.nasphoto.tv.data.model.isPanoramaPhoto
import com.nasphoto.tv.data.model.isRawPhoto
import com.nasphoto.tv.data.model.pixelSize

private enum class MediaAlbumType(val title: String, val matches: (MediaItem) -> Boolean) {
    PHOTOS("照片", { it.type == MediaType.PHOTO }),
    VIDEOS("视频", { it.type == MediaType.VIDEO }),
    LIVE("实况 / 动态照片", { it.type == MediaType.PHOTO && it.isLive }),
    SCREENSHOTS("屏幕截图", { it.isScreenshot() }),
    RAW("RAW", MediaItem::isRawPhoto),
    PANORAMA("全景 / 360°", { it.isPanoramaPhoto() || it.isProbably360Video() }),
}

internal data class MediaTypeAlbum(val album: Album, val items: List<MediaItem>)

internal class MediaTypeSnapshot(val source: List<MediaItem>, val groups: List<MediaTypeAlbum>)

/** 输入使用图库已去重的媒体快照。同一张照片可出现在照片及细分类中。 */
internal fun mediaTypeAlbums(items: List<MediaItem>): List<MediaTypeAlbum> =
    MediaAlbumType.entries.map { type ->
        val matches = items.filter(type.matches)
        val cover = matches.firstOrNull { it.thumbnailUrl.isNotBlank() || it.url.isNotBlank() }
        MediaTypeAlbum(
            album = Album(
                id = "media-type:${type.name.lowercase()}",
                name = type.title,
                coverUrl = cover?.let { it.thumbnailUrl.ifBlank { it.url } }.orEmpty(),
                itemCount = matches.size,
            ),
            items = matches,
        )
    }

private val screenshotName = Regex(
    """^(?:(?:screen[ _-]?shot|screen[ _-]?capture)(?=$|[\s_.\-(\d])|屏幕截图|螢幕截圖|截屏|截图|截圖)""",
    RegexOption.IGNORE_CASE,
)
private val screenshotFolders = setOf("screenshots", "screen shots", "屏幕截图", "螢幕截圖", "截屏", "截图", "截圖")

private fun MediaItem.isScreenshot(): Boolean =
    type == MediaType.PHOTO && (
        screenshotName.containsMatchIn(title) ||
            filePath.replace('\\', '/').substringBeforeLast('/', "").split('/').any {
                it.lowercase() in screenshotFolders
            }
        )

private val video360Name = Regex(
    """(?:^|[^\p{L}\p{N}])(?:360(?:°|vr)?|equirectangular)(?:$|[^\p{L}\p{N}])""",
    RegexOption.IGNORE_CASE,
)

/** 仅当文件名和等距柱状图的比例均吻合时纳入，避免将常见的 2:1 电影当作 360°。 */
private fun MediaItem.isProbably360Video(): Boolean {
    if (type != MediaType.VIDEO || !video360Name.containsMatchIn(title)) return false
    val (w, h) = pixelSize() ?: return false
    return w.toLong() == h.toLong() * 2
}
