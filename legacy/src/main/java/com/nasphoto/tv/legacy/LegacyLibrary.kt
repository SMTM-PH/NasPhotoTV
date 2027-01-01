/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.legacy

import com.nasphoto.tv.data.firstNonBlank
import com.nasphoto.tv.data.isVideoRecord
import com.nasphoto.tv.data.resolveMediaUrls
import org.json.JSONObject

internal enum class Section(val title: String) {
    GALLERY("图库"), YEARS("时间"), PERSONAL("个人相册"), SHARED("共享相册"),
    PEOPLE("人物"), PLACES("地点"), ALBUM("相册"), PERSON("人物照片"), PLACE("地点照片")
}

internal data class Shelf(
    val section: Section,
    val title: String = section.title,
    val album: Long = 0,
    val year: Int = 0,
    val expected: Int = 0,
    val point: PlacePoint? = null,
    val days: List<PersonDay>? = null,
    /** 随当前目录及其子页保留。切换栏目、重新进入或退出账号时，新的 Shelf 从头加载。 */
    val directory: List<LegacyCategory>? = null,
)

internal data class Tile(
    val id: Long,
    val title: String,
    val thumb: String,
    val full: String = "",
    val video: Boolean = false,
    val child: Shelf? = null,
) {
    val hasTwoPhotoSizes: Boolean
        get() = !video && child == null && full.isNotBlank() && thumb.isNotBlank() && thumb != full
}

internal data class Page(val shelf: Shelf, val offset: Int, val tiles: List<Tile>, val next: Int?)

/** 老电视每页只保留一屏附近的图和元数据。offset 始终按原始行数前进。 */
internal class LegacyLibrary(private val get: (String, Map<String, String>) -> JSONObject) {
    fun read(shelf: Shelf, offset: Int, previous: Set<Long>): Page {
        if (shelf.section == Section.YEARS) return years(shelf)
        if (shelf.section == Section.PEOPLE || shelf.section == Section.PLACES) {
            return LegacyCollections(get).directory(shelf, offset)
        }
        if (shelf.section == Section.PERSON) {
            return LegacyCollections(get).person(shelf, offset, previous, ::media)
        }
        val params = mutableMapOf("limit" to PAGE_SIZE.toString(), "offset" to offset.toString())
        val directory = shelf.section == Section.PERSONAL || shelf.section == Section.SHARED
        if (shelf.section != Section.GALLERY && shelf.section != Section.PLACE) {
            params["sort_direction"] = "desc"
            params["sort_by"] = if (shelf.section == Section.SHARED) "share_mod_time" else "date_time"
        }
        val path = when (shelf.section) {
            Section.PERSONAL -> "album/list"
            Section.SHARED -> "album_grant/list_to_me"
            Section.ALBUM -> {
                params["album_id"] = shelf.album.toString()
                "album/photos"
            }
            Section.GALLERY -> {
                val year = shelf.year.takeIf { it > 0 }
                params["mode"] = "index"
                params["start_time"] = "${year ?: 1970}:01:01 00:00:00"
                params["end_time"] = "${year ?: 2099}:12:31 23:59:59"
                "gallery/getList"
            }
            Section.PLACE -> {
                params.putAll(requireNotNull(shelf.point).bounds())
                params["startTime"] = "1970:01:01 00:00:00"
                params["endTime"] = "2099:12:31 23:59:59"
                "map/photoList"
            }
            else -> error("索引单独加载")
        }
        val data = get("/p/api/v1/$path", params)
        // getList 的 total 可能仅指当前页。按年浏览采用时间线计数，全库则读到空页。
        val reported = data.optInt("total", -1)
        val total = when {
            shelf.section == Section.PLACE -> maxOf(shelf.expected, reported)
            shelf.section == Section.GALLERY || reported <= 0 -> shelf.expected
            reported < shelf.expected -> throw NasFailure("项目数量已变化，请重新打开列表")
            else -> reported
        }
        val rows = data.optJSONArray("list")
        if (rows == null && (reported != 0 || !data.isNull("list"))) {
            throw NasFailure("未收到有效列表，请重试")
        }
        val count = rows?.length() ?: 0
        if (count == 0 && previous.size < total) throw NasFailure("列表未读完，请重试")
        val tiles = linkedMapOf<Long, Tile>()
        for (index in 0 until count) {
            val row = rows!!.optJSONObject(index) ?: throw NasFailure("媒体信息不完整，请重试")
            val id = row.optLong(if (directory) "albumId" else "id")
            if (id <= 0L) throw NasFailure("媒体信息不完整，请重试")
            if (id in previous || id in tiles) continue
            tiles[id] = if (directory) album(id, row) else media(id, row)
        }
        if (count > 0 && tiles.isEmpty()) throw NasFailure("NAS 返回重复页，请稍后重试")
        // 重叠记录占用服务端偏移，但不计入已读取的项目数量。
        val loaded = previous.size + tiles.size
        if (total > 0 && loaded > total && shelf.section != Section.PLACE) throw NasFailure("项目数量已变化，请重新打开列表")
        val next = (offset + count).takeIf { count > 0 && (total <= 0 || loaded < total) }
        return Page(shelf.copy(expected = total), offset, tiles.values.toList(), next)
    }

    private fun years(shelf: Shelf): Page {
        val days = get("/p/api/v1/gallery/timeline", emptyMap()).optJSONArray("list")
            ?: throw NasFailure("未收到年份索引，请重试")
        val years = sortedMapOf<Int, Int>(reverseOrder())
        for (i in 0 until days.length()) {
            val day = days.getJSONObject(i)
            val year = day.optInt("year")
            val count = day.optInt("itemCount")
            if (year in 1..9999 && count > 0) years[year] = (years[year] ?: 0) + count
        }
        val tiles = years.map { (year, count) ->
            Tile(year.toLong(), "$year 年 · $count 项", "", child = Shelf(
                Section.GALLERY, "$year 年", year = year, expected = count,
            ))
        }
        return Page(shelf, 0, tiles, null)
    }

    private fun album(id: Long, row: JSONObject): Tile {
        val title = firstNonBlank(row, "albumName").ifBlank { "未命名相册" }
        val items = row.optInt("photoCount") + row.optInt("videoCount")
        return Tile(id, title, firstNonBlank(row, "posterImgUrl", "posterUrl"),
            child = Shelf(Section.ALBUM, title, album = id, expected = items))
    }

    private fun media(id: Long, row: JSONObject): Tile {
        val urls = resolveMediaUrls(row, id, "")
        val video = isVideoRecord(row)
        val name = firstNonBlank(row, "fileName", "name").substringBeforeLast('.')
        return Tile(id, name.ifBlank { if (video) "视频" else "照片" }, urls.thumbnailUrl, urls.fullUrl, video)
    }

    companion object { const val PAGE_SIZE = 24 }
}
