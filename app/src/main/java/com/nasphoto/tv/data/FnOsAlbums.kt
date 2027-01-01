/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data

import com.nasphoto.tv.data.fn.FnOsException
import com.nasphoto.tv.data.model.Album
import com.nasphoto.tv.data.model.MediaItem
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal enum class AlbumSource { OWN, SHARED }

private val deniedAlbumCodes = setOf(401, 403, 404, 410)

internal fun FnOsException.deniesAlbumAccess(): Boolean =
    if (httpStatus != null) httpStatus in deniedAlbumCodes
    else businessCode in deniedAlbumCodes || businessCode == 5001 || listOf(
        "权限", "无权", "取消分享", "取消共享", "已撤销", "不存在", "已失效", "已删除",
        "permission", "denied", "forbidden", "not found", "code 403", "code 404",
    ).any { message.orEmpty().contains(it, ignoreCase = true) }

/** 目录和单册共用 fnOS 的 offset 分页。所有缓存与断点只属于创建它们的仓库会话。 */
internal class FnOsAlbums(
    private val getJson: suspend (String, List<Pair<String, String>>) -> JSONObject,
    private val parseMedia: (JSONObject) -> MediaItem?,
    private val absolute: (String) -> String,
) {
    private val directories = AlbumSource.entries.associateWith { ReadState<Album>() }
    private val listedAlbums = ConcurrentHashMap<AlbumSource, List<Album>>()
    private val media = ConcurrentHashMap<String, ReadState<MediaItem>>()

    suspend fun loadAlbums(
        source: AlbumSource,
        resume: Boolean = false,
        onProgress: ((List<Album>) -> Unit)? = null,
    ): List<Album> {
        val shared = source == AlbumSource.SHARED
        if (!resume) listedAlbums.remove(source)
        return directories.getValue(source).read(
            resume = resume,
            onProgress = { albums ->
                // 目录尚未读完时首屏就可以打开，先保存该批相册的计数。
                listedAlbums[source] = albums
                onProgress?.invoke(albums)
            },
            getPage = { offset ->
                getJson(
                    if (shared) "/p/api/v1/album_grant/list_to_me" else "/p/api/v1/album/list",
                    listOf(
                        "sort_direction" to "desc",
                        "sort_by" to if (shared) "share_mod_time" else "date_time",
                        "offset" to offset.toString(),
                        "limit" to "300",
                    ),
                )
            },
            parse = ::parseAlbum,
            key = Album::id,
        )
    }

    suspend fun loadMedia(
        albumId: String,
        fresh: Boolean,
        resume: Boolean = false,
        onProgress: ((List<MediaItem>) -> Unit)? = null,
    ): List<MediaItem> {
        val state = media.computeIfAbsent(albumId) { ReadState() }
        // album/photos 有时不带 total，此时不能把早到的空页当成已读完整。
        val listedCount = AlbumSource.entries.firstNotNullOfOrNull { source ->
            listedAlbums[source]?.firstOrNull { it.id == albumId }?.itemCount
        } ?: 0
        return state.read(
            resume = resume,
            onProgress = onProgress,
            useCache = !fresh,
            listedCount = listedCount,
            current = { media[albumId] === state },
            getPage = { offset ->
                getJson(
                    "/p/api/v1/album/photos",
                    listOf(
                        "album_id" to albumId,
                        "sort_by" to "date_time",
                        "sort_direction" to "desc",
                        "offset" to offset.toString(),
                        "limit" to "500",
                    ),
                )
            },
            parse = { parseMedia(it)?.copy(albumId = albumId) },
            key = MediaItem::id,
        )
    }

    fun findMedia(id: String): MediaItem? =
        media.values.firstNotNullOfOrNull { state -> state.complete?.firstOrNull { it.id == id } }

    /** 重新读取授权前立即断开旧缓存和断点，先前的请求即使晚到也不能写进新会话。 */
    fun invalidateMedia() {
        media.clear()
        listedAlbums.clear()
    }

    private fun parseAlbum(json: JSONObject): Album? {
        val id = json.optLong("albumId", 0L).takeIf { it > 0 } ?: return null
        val owner = json.optString("ownerName")
        return Album(
            id = id.toString(),
            name = json.optString("albumName").ifBlank { "未命名相册" },
            coverUrl = absolute(json.optString("posterImgUrl").ifBlank { json.optString("posterUrl") }),
            itemCount = json.optInt("photoCount", 0) + json.optInt("videoCount", 0),
            subtitle = if (owner.isNotBlank()) "来自 $owner" else "",
        )
    }

    /** 同一相册的展示授权核验与详情加载串行，不同相册与目录互不阻塞。 */
    private class ReadState<T> {
        private val lock = Mutex()
        private var checkpoint: Cursor<T>? = null
        @Volatile var complete: List<T>? = null
            private set

        suspend fun read(
            resume: Boolean,
            onProgress: ((List<T>) -> Unit)?,
            useCache: Boolean = false,
            listedCount: Int = 0,
            current: () -> Boolean = { true },
            getPage: suspend (Long) -> JSONObject,
            parse: (JSONObject) -> T?,
            key: (T) -> String,
        ): List<T> = lock.withLock {
            check(current()) { "相册授权已更新" }
            if (useCache) complete?.takeIf { it.size >= listedCount }?.let { return@withLock it }
            complete = null
            val cursor = checkpoint?.takeIf { resume } ?: Cursor()
            checkpoint = null
            var published = 0
            try {
                repeat(MAX_PAGES_PER_ATTEMPT) {
                    coroutineContext.ensureActive()
                    check(current()) { "相册授权已更新" }
                    val response = getPage(cursor.offset)
                    val finished = withContext(Dispatchers.Default) { cursor.append(response, parse, key, listedCount) }
                    coroutineContext.ensureActive()
                    check(current()) { "相册授权已更新" }
                    if (finished) {
                        val result = cursor.snapshot()
                        check(current()) { "相册授权已更新" }
                        complete = result
                        onProgress?.invoke(result)
                        return@withLock result
                    }
                    // 先给出第一屏。大相册分批发布，避免对每个缩页都复制完整列表。
                    if (onProgress != null && (published == 0 || cursor.items.size - published >= PROGRESS_STEP)) {
                        val visible = cursor.snapshot()
                        check(current()) { "相册授权已更新" }
                        onProgress(visible)
                        published = cursor.items.size
                    }
                }
                throw Incomplete()
            } catch (failure: Exception) {
                coroutineContext.ensureActive()
                // 只有明确可续的网络和分页中断保留断点。权限等业务错误一律重新核验。
                if (current() && failure is FnOsException && failure.deniesAlbumAccess()) {
                    onProgress?.invoke(emptyList())
                } else if (current() && (failure is IOException || failure is Incomplete ||
                        failure is FnOsException && (failure.httpStatus ?: 0) >= 500)) {
                    checkpoint = cursor
                    if (onProgress != null && cursor.items.size > published) {
                        val visible = cursor.snapshot()
                        if (current()) onProgress(visible)
                    }
                }
                throw failure
            }
        }

    }

    private class Cursor<T> {
        val items = LinkedHashMap<String, T>()
        private var total = -1
        var offset = 0L
            private set

        suspend fun snapshot(): List<T> = withContext(Dispatchers.Default) { items.values.toList() }

        suspend fun append(data: JSONObject, parse: (JSONObject) -> T?, key: (T) -> String, listedCount: Int): Boolean {
            val reported = positiveTotal(data)
            if (reported > 0) {
                check(reported >= listedCount) { "相册数量少于目录记录，请刷新" }
                check(total <= 0 || reported == total) { "相册数量已变化，请重新读取" }
                total = reported
            }
            val page = data.optJSONArray("list")
                ?: if (data.optInt("total", -1) == 0 && data.isNull("list")) JSONArray()
                else error("飞牛相册返回格式异常（缺少列表）")
            if (page.length() == 0) {
                if (total > items.size || total <= 0 && listedCount > items.size) throw Incomplete()
                return true
            }
            val previousSize = items.size
            for (i in 0 until page.length()) {
                coroutineContext.ensureActive()
                val item = page.optJSONObject(i)?.let(parse) ?: error("飞牛相册返回格式异常（条目无效）")
                items.putIfAbsent(key(item), item)
            }
            if (items.size == previousSize) throw Incomplete()
            check(total <= 0 || items.size <= total) { "相册数量已变化，请重新读取" }
            // 包括分页边界的重复记录，服务端按原始记录条数计 offset。
            offset += page.length()
            return total == items.size
        }
    }

    private class Incomplete : IllegalStateException("相册未读完，请重试")

    private companion object {
        // 用每次操作的请求次数防止无穷翻页。到达保护线保留断点，不能当作完整列表。
        const val MAX_PAGES_PER_ATTEMPT = 2_048
        const val PROGRESS_STEP = 2_000
    }
}
