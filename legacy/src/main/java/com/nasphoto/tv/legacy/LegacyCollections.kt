/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.legacy

import com.nasphoto.tv.data.firstNonBlank
import com.nasphoto.tv.data.resolveMediaUrls
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal data class PersonDay(val date: String, val count: Int)
internal data class PlacePoint(val lat: Double, val lon: Double) {
    // 与主版单点区域一致，扩大边界会选中相邻的另一组坐标。
    fun bounds() = mapBounds(lat, lon, lat, lon)
}

/** 不保留 NAS 的 JSON、位图或子页，翻到某一页时才构造该页的卡片。 */
internal class LegacyCategory(
    private val id: Long, private val title: String, private val cover: String,
    private val count: Int = 0, private val point: PlacePoint? = null,
) {
    fun tile(): Tile {
        val child = if (point == null) Shelf(Section.PERSON, title, album = id)
            else Shelf(Section.PLACE, title, expected = count, point = point)
        return Tile(id, title, cover, child = child)
    }
}

private fun mapBounds(north: Double, east: Double, south: Double, west: Double) = mapOf(
    "north" to north.toString(), "east" to east.toString(), "south" to south.toString(),
    "west" to west.toString(), "lonVert" to "0",
)

private fun JSONObject.rows(): JSONArray = optJSONArray("list")
    ?: if (optInt("total", -1) == 0) JSONArray() else throw NasFailure("没有收到有效的分类列表")

/** 分类目录只保留轻量索引，打开人物或地点后按页请求媒体。 */
internal class LegacyCollections(private val get: (String, Map<String, String>) -> JSONObject) {
    fun directory(shelf: Shelf, offset: Int): Page {
        val items = shelf.directory ?: if (shelf.section == Section.PEOPLE) people() else places()
        if (offset !in 0..items.size) throw NasFailure("目录已变化，请重新打开")
        val end = offset + minOf(LegacyLibrary.PAGE_SIZE, items.size - offset)
        val tiles = items.subList(offset, end).map { it.tile() }
        return Page(shelf.copy(directory = items), offset, tiles, end.takeIf { it < items.size })
    }

    private fun people(): List<LegacyCategory> {
        val rows = get("/p/api/v1/ai-person/list", mapOf(
            "getAll" to "true", "limit" to "-1", "orderBy" to "0",
        )).rows()
        val items = linkedMapOf<Long, LegacyCategory>()
        val hidden = hashSetOf<Long>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val id = row.optLong("id")
            if (id <= 0 || id in hidden) continue
            if (row.optInt("isHide") == 1 || row.optBoolean("isHide")) {
                hidden.add(id)
                items.remove(id)
                continue
            }
            val title = firstNonBlank(row, "name", "personName", "tagName").ifBlank { "未命名人物" }
            val face = row.optLong("faceId")
            val thumb = firstNonBlank(row, "coverUrl", "cover", "avatarUrl", "posterUrl")
                .ifBlank { if (face > 0) "/p/api/v1/stream/face/$face" else "" }
            items[id] = LegacyCategory(id, title, thumb)
        }
        return items.values.toList()
    }

    /** 飞牛人物接口按单日分页。全局 offset 映射到某天，限制每次最多请求 6 批。 */
    fun person(shelf: Shelf, offset: Int, previous: Set<Long>, parse: (Long, JSONObject) -> Tile): Page {
        val person = shelf.album.toString()
        val days = shelf.days ?: run {
            val rows = get("/p/api/v1/ai-person/photoLibrary/timeLine", mapOf("id" to person)).rows()
            (0 until rows.length()).mapNotNull { i ->
                val row = rows.optJSONObject(i) ?: return@mapNotNull null
                val year = row.optInt("year")
                val month = row.optInt("month")
                val day = row.optInt("day")
                val count = row.optInt("itemCount")
                if (year !in 1..9999 || month !in 1..12 || day !in 1..31 || count < 1) null
                else PersonDay(String.format(Locale.ROOT, "%04d:%02d:%02d", year, month, day), count)
            }.sortedByDescending { it.date }
        }
        val items = linkedMapOf<Long, Tile>()
        var skip = offset
        var cursor = offset
        var requests = 0
        for ((date, count) in days) {
            if (skip >= count) { skip -= count; continue }
            while (skip < count && items.size < LegacyLibrary.PAGE_SIZE && requests < 6) {
                val start = "$date 00:00:00"
                val end = "$date 23:59:59"
                val limit = minOf(LegacyLibrary.PAGE_SIZE - items.size, count - skip)
                val rows = get("/p/api/v1/ai-person/photoLibrary/list", mapOf(
                    "album_id" to person, "personId" to person, "startTime" to start, "endTime" to end,
                    "start_time" to start, "end_time" to end, "limit" to limit.toString(), "offset" to skip.toString(),
                )).rows()
                requests++
                val before = items.size
                for (i in 0 until minOf(rows.length(), limit)) {
                    val row = rows.optJSONObject(i) ?: throw NasFailure("人物照片信息不完整")
                    val id = row.optLong("id")
                    if (id <= 0) throw NasFailure("人物照片信息不完整")
                    if (id !in previous) items[id] = parse(id, row)
                    skip++
                    cursor++
                }
                if (items.size == before) throw NasFailure("人物时间线已变化，请重新打开")
            }
            if (items.size >= LegacyLibrary.PAGE_SIZE || requests >= 6) break
            skip = 0
        }
        val next = cursor.takeIf { it < days.sumOf(PersonDay::count) }
        return Page(shelf.copy(days = days), offset, items.values.toList(), next)
    }

    // 老电视直接使用飞牛地图聚合点，避免加载主版的离线城市边界库。
    private fun places(): List<LegacyCategory> {
        val base = "/p/api/v1/map"
        val region = get("$base/preview/mapBoundary", emptyMap())
        val north = region.optDouble("maxLat", 90.0).coerceIn(-90.0, 90.0)
        val south = region.optDouble("minLat", -90.0).coerceIn(-90.0, 90.0)
        val east = region.optDouble("maxLon", 180.0).coerceIn(-180.0, 180.0)
        val west = region.optDouble("minLon", -180.0).coerceIn(-180.0, 180.0)
        if (!(north >= south && east >= west)) throw NasFailure("地图范围无效")
        val tiles = linkedMapOf<PlacePoint, LegacyCategory>()
        var y = south
        do {
            var x = west
            do {
                val rows = get("$base/previewAllPoint", mapBounds(minOf(y + 45, north), minOf(x + 60, east), y, x)).rows()
                for (i in 0 until rows.length()) {
                    val row = rows.optJSONObject(i) ?: continue
                    val p = PlacePoint(row.optDouble("lat"), row.optDouble("lon"))
                    val count = row.optInt("count")
                    if (p.lat !in -90.0..90.0 || p.lon !in -180.0..180.0 || count < 1 || p in tiles) continue
                    val poster = row.optJSONObject("poster")
                    val label = listOfNotNull(row, poster).flatMap {
                        listOfNotNull(it, it.optJSONObject("location"), it.optJSONObject("address"),
                            it.optJSONObject("additional")?.optJSONObject("location"))
                    }.firstNotNullOfOrNull {
                        firstNonBlank(it, "city", "locality", "cityName", "province", "region").takeIf(String::isNotBlank)
                    } ?: String.format(Locale.ROOT, "%.3f°, %.3f°", p.lat, p.lon)
                    val cover = poster?.let {
                        resolveMediaUrls(it, it.optLong("id", it.optLong("photoId")), "").thumbnailUrl
                    }.orEmpty()
                    val title = "$label · $count 项"
                    tiles[p] = LegacyCategory(tiles.size + 1L, title, cover, count, p)
                }
                x += 60
            } while (x < east)
            y += 45
        } while (y < north)
        return tiles.values.toList()
    }
}
