/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data

import com.nasphoto.tv.data.fn.FnOsApi
import com.nasphoto.tv.data.fn.FnOsProbeResult
import com.nasphoto.tv.data.fn.FnOsStats
import com.nasphoto.tv.data.fn.toFnOsAccess
import com.nasphoto.tv.data.model.Album
import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType
import com.nasphoto.tv.data.model.NasConnection
import com.nasphoto.tv.data.model.NasFolder
import com.nasphoto.tv.data.model.Person
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.LocalTime

/**
 * ================= 飞牛相册数据源 =================
 *
 * 直接消费飞牛相册官方接口：
 *  - 时间线 / 相册 / 共享相册；
 *  - 服务端缩略图（m）与原图（o）；
 *  - 视频串流、实况照片动态片段（`additional.thumbnail.videoUrl`）。
 *
 * 所有图片/视频地址都是绝对 URL，鉴权由 [com.nasphoto.tv.data.fn.FnOsTransport]
 * 统一注入 AccessToken。
 */
class FnOsMediaRepository(
    override val connection: NasConnection,
) : MediaRepository, AutoCloseable {

    private val access = connection.toFnOsAccess()
    private val api = FnOsApi(access)
    internal val transport get() = api.transport
    private val baseUrl = access.baseUrl

    private var recentCache: List<MediaItem> = emptyList()
    private val albums = FnOsAlbums(api::getJson, ::parseMedia, ::absolute)
    private val smartAlbums = FnOsSmartAlbums(api::getJson, api::postJson, ::parseMedia, ::absolute)
    private val gallery = FnOsGallery(api::getJson, ::parseMedia)
    private val mapPlaces = FnOsMapPlaces(api::getJson, ::parseMedia, baseUrl)
    private val folders = FnOsFolders(api::getJson, ::parseMedia, api::postJson, baseUrl)
    private val phonePhotos = FnOsPhonePhotoUpload(api)

    internal suspend fun uploadPhonePhoto(file: File, onImportStarting: suspend () -> Unit = {}) {
        phonePhotos.upload(file, onImportStarting)
    }

    internal suspend fun isPhonePhotoImported(file: File): Boolean = phonePhotos.isImported(file)

    suspend fun probe(): FnOsProbeResult = api.testConnection()

    internal suspend fun authenticate() = api.authenticate()

    /**
     * 账号开启两步验证时，密码登录只算「半程」：调用这里提交 6 位动态码，
     * 同一个 [FnOsApi] 会话（含未关闭的 WebSocket）随即转为已登录。
     */
    suspend fun verifyTwoFactor(code: String) = api.verifyTwoFactor(code)

    fun hasPendingTwoFactor(): Boolean = api.hasPendingTwoFactor()

    /** 放弃两步验证（用户按 BACK）：下次加载会重新走密码登录 */
    fun cancelTwoFactor() = api.cancelTwoFactor()

    override suspend fun ping(): Boolean = probe().ok

    suspend fun stats(): FnOsStats = api.stat()

    override suspend fun getRecent(limit: Int): List<MediaItem> =
        gallery.getRecent(limit).also { recentCache = it }

    internal suspend fun getRecentPreview(limit: Int): List<MediaItem> =
        gallery.getRecentPreview(limit)

    internal suspend fun loadTimeline(
        priorityYear: StateFlow<Int?>,
        resume: Boolean = false,
        retries: ReceiveChannel<Unit>,
        onProgress: (TimelineProgress) -> Unit,
    ): TimelineProgress = gallery.loadTimeline(priorityYear, resume, retries) {
        recentCache = it.items
        onProgress(it)
    }

    internal suspend fun getPlaceAlbums(revision: Int): List<Album> = mapPlaces.getAlbums(revision)

    internal suspend fun getPlaceMedia(id: String, revision: Int): List<MediaItem> = mapPlaces.getMedia(id, revision)

    override suspend fun getAlbums(): List<Album> =
        (loadAlbums(AlbumSource.OWN) + loadAlbums(AlbumSource.SHARED)).distinctBy { it.id }

    internal suspend fun loadAlbums(
        source: AlbumSource,
        resume: Boolean = false,
        onProgress: ((List<Album>) -> Unit)? = null,
    ): List<Album> = albums.loadAlbums(source, resume, onProgress)

    override suspend fun getSmartAlbums(): List<Album> = smartAlbums.getAlbums()

    override suspend fun getSmartAlbumMedia(albumId: String): List<MediaItem> = smartAlbums.getMedia(albumId)

    override suspend fun getMedia(albumId: String): List<MediaItem> =
        albums.loadMedia(albumId, fresh = false)

    /** 屏保和新打开的相册重新核验。原图返回可复用同一轮的完整结果，失败页则从断点重试。 */
    internal suspend fun refreshAlbumMedia(
        albumId: String,
        resume: Boolean = false,
        onProgress: ((List<MediaItem>) -> Unit)? = null,
    ): List<MediaItem> = albums.loadMedia(albumId, fresh = !resume, resume = resume, onProgress = onProgress)

    internal fun invalidateAlbumMedia() = albums.invalidateMedia()

    override suspend fun search(query: String): List<MediaItem> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val pool = recentCache.ifEmpty { getRecent(300) }
        return pool.filter { item ->
            item.title.lowercase().contains(q) ||
                item.dateTaken.toString().contains(q) ||
                item.extension.lowercase() == q
        }
    }

    /** 屏保照片池：最近的照片（不含视频），实况照片会带动态片段 */
    override suspend fun getScreensaverPhotos(): List<MediaItem> {
        val data = api.getJson(
            path = GALLERY_LIST,
            params = listOf(
                "start_time" to "1970:01:01 00:00:00",
                "end_time" to "2099:12:31 23:59:59",
                "limit" to "300",
                "offset" to "0",
                "mode" to "index",
            ),
        )
        return parseMediaList(data).filter { it.type == MediaType.PHOTO }
    }

    /**
     * 人物列表：`ai-person/list`（一次全量）。
     * 返回字段在端上做过防御：不同版本的飞牛用 `name`/`personName`、`coverUrl`/`cover` 等
     * 多种命名，这里按优先级依次尝试，全都没有就留空（UI 会画首字头像兜底）。
     */
    override suspend fun getPeople(): List<Person> {
        val data = api.getJson(
            path = PERSON_LIST,
            params = listOf("getAll" to "true", "limit" to "-1", "orderBy" to "0"),
        )
        val list = data.optJSONArray("list") ?: return emptyList()
        return buildList {
            for (i in 0 until list.length()) {
                val json = list.optJSONObject(i) ?: continue
                if (json.optInt("isHide", 0) == 1) continue
                val id = json.optLong("id", 0L)
                if (id <= 0L) continue
                val name = json.optString("name")
                    .ifBlank { json.optString("personName") }
                    .ifBlank { json.optString("tagName") }
                // ai-person 列表只返回 faceId，不带任何封面字段；人物头像就是
                // /p/api/v1/stream/face/{faceId} 这张人脸裁图（实测返回 image/jpeg）。
                val faceId = json.optLong("faceId", 0L)
                val cover = absolute(
                    json.optString("coverUrl")
                        .ifBlank { json.optString("cover") }
                        .ifBlank { json.optString("avatarUrl") }
                        .ifBlank { json.optString("posterUrl") }
                        .ifBlank { if (faceId > 0L) "/p/api/v1/stream/face/$faceId" else "" },
                )
                add(
                    Person(
                        id = id.toString(),
                        name = name,
                        coverUrl = cover,
                        itemCount = json.optInt("itemCount", json.optInt("photoCount", 0)),
                    ),
                )
            }
        }.sortedByDescending { it.itemCount }
    }

    /**
     * 人物照片池：取照片最多的前 8 个人，每人最近 3 天 → 逐日取图（屏保用）。
     * 真实接口的 photoLibrary/list 只接受单日范围，且需要 album_id（填 personId）
     * 与 camelCase/snake_case 两套时间参数，这里严格按该约束请求。
     */
    override suspend fun getPeoplePhotos(limit: Int): List<MediaItem> {
        val people = getPeople()
        if (people.isEmpty()) return emptyList()

        val pools = coroutineScope {
            people.take(8)
                .map { person -> async { fetchPersonPhotos(person.id, maxDays = 3, perDay = 60) } }
                .awaitAll()
        }
        return pools.flatten()
            .distinctBy { it.id }
            .sortedByDescending { it.dateTaken }
            .take(limit)
    }

    /**
     * 轻量版：只取时间线前 [maxDays] 天、每天最多 [perDay] 张，用于人物卡片封面聚合。
     * 详情页请用 [getPersonPhotos]（它会遍历完整时间线并翻页）。
     */
    private suspend fun fetchPersonPhotos(
        personId: String,
        maxDays: Int,
        perDay: Int,
        stopAt: Int = 0,
    ): List<MediaItem> {
        val timeline = runCatching {
            api.getJson(PERSON_TIMELINE, listOf("id" to personId))
        }.getOrNull() ?: return emptyList()
        val days = timeline.optJSONArray("list") ?: return emptyList()
        val out = ArrayList<MediaItem>()
        for (i in 0 until minOf(days.length(), maxDays)) {
            if (stopAt > 0 && out.size >= stopAt) break
            val day = days.optJSONObject(i) ?: continue
            val ymd = "%04d:%02d:%02d".format(
                day.optInt("year", 0), day.optInt("month", 0), day.optInt("day", 0),
            )
            if (ymd.startsWith("0000")) continue
            val photos = runCatching {
                api.getJson(
                    path = PERSON_PHOTOS,
                    params = listOf(
                        "album_id" to personId,
                        "endTime" to "$ymd 23:59:59",
                        "end_time" to "$ymd 23:59:59",
                        "limit" to perDay.toString(),
                        "offset" to "0",
                        "personId" to personId,
                        "startTime" to "$ymd 00:00:00",
                        "start_time" to "$ymd 00:00:00",
                    ),
                )
            }.getOrNull() ?: continue
            out += parseMediaList(photos).filter { it.type == MediaType.PHOTO }
        }
        return out
    }

    /**
     * 某个人的照片：先拿他/她的时间线（按天聚合），再逐日拉取。
     *
     * 性能约束（实机踩过）：这里是**串行**请求，每天一次。早先写死「60 天 × 每天 200 张」，
     * 结果一个只有 16 张照片的人也要发满 60 次请求——电视端要等十几秒，模拟器直接 OOM。
     * 现在改成：逐日拉取，凑够 [limit] 就停；再留一个 30 天的硬上限兜底，
     * 保证「照片少的人很快返回、照片多的人拿到足够填满网格的量」。
     */
    override suspend fun getPersonPhotos(personId: String, limit: Int): List<MediaItem> {
        // 旧实现只看时间线前 30 天、每天最多 200 张，所以几千张的人物只显示出一两百张。
        // 现在遍历完整时间线，并在单日内按 offset 继续翻页，直到该天取完或达到上限。
        val timeline = runCatching {
            api.getJson(PERSON_TIMELINE, listOf("id" to personId))
        }.getOrNull() ?: return emptyList()
        val days = timeline.optJSONArray("list") ?: return emptyList()
        val out = ArrayList<MediaItem>()
        for (i in 0 until days.length()) {
            if (out.size >= limit) break
            val day = days.optJSONObject(i) ?: continue
            val year = day.optInt("year", 0)
            val month = day.optInt("month", 0)
            val date = day.optInt("day", 0)
            if (year <= 0 || month <= 0 || date <= 0) continue
            // 服务端只接受冒号格式（"2026:10:24 00:00:00"）；用短横线会报 invalid params。
            val ymd = "%04d:%02d:%02d".format(year, month, date)
            val dayCount = day.optInt("itemCount", 0)
            var offset = 0
            var gotInDay = 0
            while (out.size < limit && (dayCount <= 0 || gotInDay < dayCount)) {
                val photos = runCatching {
                    api.getJson(
                        path = PERSON_PHOTOS,
                        params = listOf(
                            "album_id" to personId,
                            "endTime" to "$ymd 23:59:59",
                            "end_time" to "$ymd 23:59:59",
                            "limit" to PERSON_PAGE_SIZE.toString(),
                            "offset" to offset.toString(),
                            "personId" to personId,
                            "startTime" to "$ymd 00:00:00",
                            "start_time" to "$ymd 00:00:00",
                        ),
                    )
                }.getOrNull() ?: break
                val page = parseMediaList(photos).filter { it.type == MediaType.PHOTO }
                if (page.isEmpty()) break
                out += page
                offset += page.size
                gotInDay += page.size
                if (page.size < PERSON_PAGE_SIZE) break
            }
        }
        return out.sortedByDescending { it.dateTaken }
    }

    // ------------------------------------------------------------------ 文件夹视图

    override suspend fun getFolders(): List<NasFolder> = folders.getFolders()

    override suspend fun getFolderMedia(folderId: String, limit: Int): List<MediaItem> =
        folders.getMedia(folderId, limit)

    override suspend fun getMediaItem(id: String): MediaItem? =
        recentCache.firstOrNull { it.id == id }
            ?: albums.findMedia(id)

    override fun close() = api.close()

    // ------------------------------------------------------------------ 解析

    private fun parseMediaList(data: JSONObject): List<MediaItem> {
        val list = data.optJSONArray("list") ?: return emptyList()
        return buildList {
            for (i in 0 until list.length()) {
                list.optJSONObject(i)?.let(::parseMedia)?.let { add(it) }
            }
        }
    }

    /**
     * 解析一条飞牛媒体记录。地址解析交给 [resolveMediaUrls]：
     * 文件夹视图的条目常缺少 additional.thumbnail，必须按 id + photoUUID 拼 stream 地址，
     * 否则目录里的照片卡片与全屏大图都会是空白（1.2.8 用户反馈）。
     */
    private fun parseMedia(json: JSONObject): MediaItem? {
        val id = json.optLong("id", 0L)
        if (id <= 0L) return null

        val urls = resolveMediaUrls(json, id, baseUrl)
        val fileName = firstNonBlank(json, "fileName", "name")
        val isVideo = isVideoRecord(json)
        val extension = fileName.substringAfterLast('.', "").uppercase()
        val width = json.optInt("width", 0)
        val height = json.optInt("height", 0)
        val captured = firstNonBlank(json, "dateTime", "photoDateTime", "createTime", "mtime").trim()

        return MediaItem(
            id = id.toString(),
            title = fileName.substringBeforeLast('.').ifBlank {
                if (isVideo) "未命名视频" else "未命名照片"
            },
            type = if (isVideo) MediaType.VIDEO else MediaType.PHOTO,
            url = urls.fullUrl,
            thumbnailUrl = urls.thumbnailUrl,
            isLive = urls.liveUrl.isNotBlank(),
            liveUrl = urls.liveUrl,
            dateTaken = parseDate(captured),
            durationMs = MediaDuration.fromJson(json),
            sizeBytes = json.optLong("fileSize", 0L),
            resolution = if (width > 0 && height > 0) "${width}x${height}" else "",
            albumId = "",
            starred = json.optInt("isCollect", 0) == 1,
            extension = extension,
            filePath = firstNonBlank(json, "filePath", "path", "showFilePath"),
            location = parseFnOsPhotoLocation(json),
            captureTime = parseCaptureTime(captured),
        )
    }

    private fun parseDate(raw: String): LocalDate {
        if (raw.isBlank()) return LocalDate.now()
        val head = raw.trim().take(10).replace(':', '-')
        return runCatching { LocalDate.parse(head) }.getOrDefault(LocalDate.now())
    }

    private fun parseCaptureTime(raw: String): LocalTime? {
        val separator = raw.getOrNull(10)
        if (separator != ' ' && separator != 'T') return null
        val time = raw.drop(11).takeWhile { it.isDigit() || it == ':' || it == '.' }
        return runCatching { LocalTime.parse(time) }.getOrNull()
    }

    private fun absolute(relative: String): String = absoluteUrl(relative, baseUrl)

    private companion object {
        const val PERSON_PAGE_SIZE = 200

        const val GALLERY_LIST = "/p/api/v1/gallery/getList"
        const val PERSON_LIST = "/p/api/v1/ai-person/list"
        const val PERSON_TIMELINE = "/p/api/v1/ai-person/photoLibrary/timeLine"
        const val PERSON_PHOTOS = "/p/api/v1/ai-person/photoLibrary/list"
    }
}
