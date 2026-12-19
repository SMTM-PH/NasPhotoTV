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

/** 已选年份可能先于最新年份返回，此时保留首屏预览，直到对应年份完成。 */
internal fun LibraryState.withTimeline(
    progress: TimelineProgress,
    preview: List<MediaItem>,
    finished: Boolean,
): LibraryState {
    val pending = preview.filter { it.dateTaken.year !in progress.completedYears && it.dateTaken.year in progress.years }
    val items = when {
        progress.items.isEmpty() && !finished && progress.failedYears.isEmpty() -> recent
        pending.isEmpty() -> progress.items
        // 某年可能只读了一部分，首屏预览与这批数据会重叠。网格 key 不能重复。
        else -> (progress.items + pending).distinctBy { it.id }.sortedWith(
            compareByDescending<MediaItem> { it.dateTaken }.thenByDescending { it.captureTime },
        )
    }
    return copy(
        recent = items,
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
