/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui

import com.nasphoto.tv.data.AlbumSource
import com.nasphoto.tv.data.TimelineProgress
import com.nasphoto.tv.data.deniesAlbumAccess
import com.nasphoto.tv.data.fn.FnOsException
import com.nasphoto.tv.data.model.Album
import com.nasphoto.tv.data.model.MediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** 只在当前登录与刷新周期内合并两个来源。成功的来源结束任务，失败的来源等待单独重试。 */
internal suspend fun loadAlbumLists(
    retries: StateFlow<Int>,
    load: suspend (AlbumSource, Boolean, (List<Album>) -> Unit) -> List<Album>,
    publish: (albums: List<Album>, finished: Boolean, error: String?) -> Unit,
) = coroutineScope {
    val pages = mutableMapOf<AlbumSource, List<Album>>()
    val loading = AlbumSource.entries.toMutableSet()
    val failed = mutableSetOf<AlbumSource>()

    // 两个子协程均回到调用方的主线程发布，顺序固定，避免两个来源先后返回导致重复卡片。
    fun emit() {
        val albums = AlbumSource.entries.flatMap { pages[it].orEmpty() }.distinctBy { it.id }
        val error = when {
            failed.size == AlbumSource.entries.size -> "个人和共享相册未读完"
            AlbumSource.SHARED in failed -> "共享相册未读完"
            AlbumSource.OWN in failed -> "个人相册未读完"
            else -> null
        }
        publish(albums, loading.isEmpty(), error)
    }

    AlbumSource.entries.forEach { source ->
        launch {
            var resume = false
            while (true) {
                val result = libraryRequest {
                    load(source, resume) { partial ->
                        pages[source] = partial
                        emit()
                    }
                }
                currentCoroutineContext().ensureActive()
                loading.remove(source)
                if (result != null) {
                    pages[source] = result
                    emit()
                    break
                }
                val attempt = retries.value
                failed.add(source)
                emit()
                retries.first { it != attempt }
                failed.remove(source)
                loading.add(source)
                emit()
                resume = true
            }
        }
    }
}

/** 预览和年份索引同时读取。两个协程都在调用方的主线程合并、发布同一轮结果。 */
internal suspend fun loadLibraryTimeline(
    needsPreview: Boolean,
    retries: ReceiveChannel<Unit>,
    loadPreview: suspend () -> List<MediaItem>,
    load: suspend (resume: Boolean, progress: (TimelineProgress) -> Unit) -> TimelineProgress,
    publish: ((LibraryState) -> LibraryState) -> Unit,
) = coroutineScope {
    var preview = emptyList<MediaItem>()
    var latest: TimelineProgress? = null
    val previewJob = if (needsPreview) launch {
        val photos = libraryRequest { loadPreview() }.orEmpty()
        ensureActive()
        if (photos.isEmpty()) return@launch
        preview = photos
        // 预览可能晚于优先年份或失败提示，只补照片，不覆盖已发布的加载状态。
        val items = latest?.withPreview(photos) ?: photos
        publish { it.copy(recent = items) }
    } else null

    var resume = false
    while (true) {
        if (resume) publish {
            it.copy(timelineLoading = true, timelineError = null, timelineFailedYears = emptySet())
        }
        val result = libraryRequest {
            load(resume) { progress ->
                ensureActive()
                latest = progress
                publish { it.withTimeline(progress, preview, finished = false) }
            }
        }
        ensureActive()
        if (result != null) latest = result
        publish {
            if (result == null) it.copy(timelineLoading = false, timelineError = "暂时无法读取完整图库")
            else it.withTimeline(result, preview, finished = true)
        }
        if (result != null && result.failedYears.isEmpty()) {
            previewJob?.cancel()
            break
        }
        retries.receive()
        resume = true
    }
}

/** 只补索引里尚未读完的年份。重复 ID 保留时间线里的正式记录。 */
private fun TimelineProgress.withPreview(preview: List<MediaItem>): List<MediaItem> {
    val pending = preview.filter { it.dateTaken.year !in completedYears && it.dateTaken.year in years }
    if (pending.isEmpty()) return items
    return (items + pending).distinctBy { it.id }.sortedWith(
        compareByDescending<MediaItem> { it.dateTaken }.thenByDescending { it.captureTime },
    )
}

internal fun LibraryState.withTimeline(
    progress: TimelineProgress,
    preview: List<MediaItem>,
    finished: Boolean,
): LibraryState {
    // 主动刷新时可以沿用上一轮内容，直到第一批结果就绪。空索引则立即清空。
    val keepPrevious = preview.isEmpty() && !finished && progress.years.isNotEmpty() &&
        progress.items.isEmpty() && progress.failedYears.isEmpty()
    return copy(
        recent = if (keepPrevious) recent else progress.withPreview(preview),
        timelineYears = progress.years,
        timelineLoadedYears = progress.completedYears,
        timelineFailedYears = progress.failedYears,
        timelineLoading = !finished,
        timelineError = if (progress.failedYears.isEmpty()) null else "部分年份未读完",
    )
}

/** 同一轮目录或屏保请求可能晚于详情的拒绝响应，不能重新放回失效封面和照片。 */
internal fun LibraryState.excludingAlbums(denied: Set<String>): LibraryState =
    if (denied.isEmpty()) this else copy(
        albums = albums.filterNot { it.id in denied },
        mediaByAlbum = mediaByAlbum - denied,
    )

internal suspend fun <T> libraryRequest(
    onAlbumDenied: (() -> Unit)? = null,
    block: suspend () -> T,
): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: FnOsException) {
    currentCoroutineContext().ensureActive()
    if (onAlbumDenied != null && failure.deniesAlbumAccess()) onAlbumDenied()
    null
} catch (_: Exception) {
    null
}
