/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.library

import com.nasphoto.tv.data.model.Album
import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.Person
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
    /** 按时间和回忆分组时持有时间线上的媒体，其余集合按需加载。 */
    val items: List<MediaItem> = emptyList(),
    /** 详情页使用的原始标识，不含首页列表的命名空间。 */
    val sourceId: String = id,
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
            sourceId = album.id,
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

internal fun peopleHomeCollections(people: List<Person>): List<HomeCollection> =
    people.distinctBy { it.id }.map {
        HomeCollection(
            id = "person:${it.id}",
            sourceId = it.id,
            title = it.displayName,
            subtitle = if (it.itemCount > 0) "${it.itemCount} 项" else "",
            coverUrl = it.coverUrl,
            itemCount = it.itemCount,
        )
    }

internal fun placeHomeCollections(places: List<Album>): List<HomeCollection> =
    places.distinctBy { it.id }.map {
        HomeCollection(
            id = "place:${it.id}",
            sourceId = it.id,
            title = it.name,
            subtitle = listOfNotNull(
                it.subtitle.takeIf(String::isNotBlank),
                "${it.itemCount} 项".takeIf { _ -> it.itemCount > 0 },
            ).joinToString(" · "),
            coverUrl = it.coverUrl,
            itemCount = it.itemCount,
        )
    }

/** 时间线按拍摄时间倒序到达。仅按年份拆分，保留年内顺序和视频。 */
internal fun yearHomeCollections(timeline: List<MediaItem>): List<HomeCollection> =
    timeline.asSequence().filter { it.type != MediaType.AUDIO }.distinctBy { it.id }
        .groupBy { it.dateTaken.year }.toSortedMap(reverseOrder()).map { (year, items) ->
            HomeCollection(
                id = "year:$year",
                sourceId = year.toString(),
                title = "$year 年",
                subtitle = "${items.size} 项",
                items = items,
            )
        }
