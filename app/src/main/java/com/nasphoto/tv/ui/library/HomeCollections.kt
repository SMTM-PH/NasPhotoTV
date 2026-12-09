/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.library

import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType
import com.nasphoto.tv.ui.LibraryState
import java.time.LocalDate

/**
 * 首页「客厅相册」的一项。
 *
 * 智能分类可能包含几百上千张照片，首页只拿分类名、数量和封面（分类接口自带 poster），
 * 真正的媒体列表等用户点开分类或点「播放这组照片」时再按需拉取 ——
 * 80 个分类若在启动时各拉一次 magic-search，既拖慢首屏也会把低内存电视压垮。
 */
internal data class HomeCollection(
    val id: String,
    val title: String,
    val subtitle: String,
    /** 只有回忆类集合才预置媒体；智能分类为空，播放时再加载。 */
    val items: List<MediaItem> = emptyList(),
    /** 非空表示这是飞牛 AI 场景/事物分类，值为分类 id。 */
    val smartAlbumId: String? = null,
    val coverUrl: String = "",
    val itemCount: Int = items.size,
) {
    /** 封面占位媒体：分类没有封面 URL 时也能走统一的占位样式。 */
    val cover: MediaItem
        get() = items.firstOrNull() ?: MediaItem(
            id = "cover:$id",
            title = title,
            type = MediaType.PHOTO,
            url = coverUrl,
            thumbnailUrl = coverUrl,
        )
}

/** 首页和分类网格共用飞牛 AI 分类封面。 */
internal fun smartHomeCollections(state: LibraryState): List<HomeCollection> =
    state.smartAlbums.map { album ->
        HomeCollection(
            id = "smart:${album.id}",
            title = album.name,
            subtitle = if (album.itemCount > 0) "${album.itemCount} 项" else "",
            smartAlbumId = album.id,
            coverUrl = album.coverUrl,
            itemCount = album.itemCount,
        )
    }

/** 从当前账号的图库时间线生成「哪年今日」照片集。 */
internal fun onThisDayCollections(libraryItems: List<MediaItem>, today: LocalDate): List<HomeCollection> {
    return buildMemories(libraryItems, today).map { memory ->
        HomeCollection(memory.key, memory.title, memory.subtitle, items = memory.items)
    }
}
