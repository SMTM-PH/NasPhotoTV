/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.zIndex
import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType
import com.nasphoto.tv.ui.theme.NasPhotoTvTheme
import com.nasphoto.tv.ui.theme.TvColor
import com.nasphoto.tv.ui.theme.TvDimen
import com.nasphoto.tv.ui.theme.TvType
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun GalleryTimelineTab(
    items: List<MediaItem>,
    columns: Int,
    loading: Boolean,
    error: String?,
    contentFocus: PendingFocus,
    onUpToMenu: () -> Unit,
    onRetry: () -> Unit,
    onOpenPhoto: (List<MediaItem>, Int, String) -> Unit,
    onOpenVideo: (List<MediaItem>, Int, String) -> Unit,
) {
    val timeline by produceState<GalleryTimeline?>(null, items, columns) {
        value = withContext(Dispatchers.Default) { GalleryTimeline(items, columns.coerceAtLeast(1)) }
    }
    val gridState = rememberLazyGridState()
    val retryRequester = remember { FocusRequester() }
    val attachedMedia = remember { mutableMapOf<String, FocusRequester>() }
    val scope = rememberCoroutineScope()
    var moveJob by remember { mutableStateOf<Job?>(null) }
    var focusedMediaId by rememberSaveable { mutableStateOf<String?>(null) }
    var focusedMediaIndex by rememberSaveable { mutableIntStateOf(0) }
    val data = timeline
    val failure = error?.takeUnless { loading }
    val hasMedia = data != null && data.items.isNotEmpty()

    fun moveToMedia(target: Int) {
        if (data == null) return
        moveJob?.cancel()
        moveJob = scope.launch { focusTimelineMedia(data, target, gridState, attachedMedia) }
    }

    fun restoreMediaFocus() {
        data?.restoreIndex(focusedMediaId, focusedMediaIndex)?.let(::moveToMedia)
    }

    val token = contentFocus.token
    LaunchedEffect(token, data, loading, failure) {
        val direct = contentFocus.direct
        if (direct == null && contentFocus.block?.first != BLOCK_CONTENT) return@LaunchedEffect
        // 完整图库尚未到达时，避免用较新的预览项覆盖此前保存的旧媒体 ID。
        val savedId = focusedMediaId
        if (direct == null && loading && savedId != null && data?.contains(savedId) != true) return@LaunchedEffect
        val restoreIndex = data?.restoreIndex(savedId, focusedMediaIndex)
        when {
            direct != null -> focusWhenAttached { direct }
            data != null && restoreIndex != null -> focusTimelineMedia(data, restoreIndex, gridState, attachedMedia)
            failure != null -> focusWhenAttached { retryRequester }
            loading || data == null -> return@LaunchedEffect
            else -> onUpToMenu()
        }
        contentFocus.consume(token)
    }

    Column(Modifier.fillMaxSize()) {
        if (failure != null) {
            LibraryRetryNotice(
                message = failure,
                focusRequester = retryRequester,
                onRetry = {
                    if (hasMedia) restoreMediaFocus() else onUpToMenu()
                    onRetry()
                },
                onUp = onUpToMenu,
                onDown = if (hasMedia) ::restoreMediaFocus else null,
            )
        }
        if (data == null || data.items.isEmpty()) {
            EmptyState(
                title = when {
                    failure != null -> "图库暂时无法读取"
                    loading || data == null -> "正在读取图库…"
                    else -> "图库还没有照片或视频"
                },
                modifier = Modifier.weight(1f),
            )
        } else {
            if (loading) {
                Text(
                    "正在读取完整图库 · 已加载 ${data.items.size} 项",
                    color = TvColor.TextSecondary,
                    fontSize = TvType.Caption,
                    modifier = Modifier.padding(horizontal = TvDimen.ScreenPadding, vertical = TvDimen.SpaceXs),
                )
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val usableWidth = maxWidth - TvDimen.ScreenPadding * 2 - TvDimen.SpaceS * (data.columns - 1)
                val tileWidth = (usableWidth / data.columns).value.toInt().coerceAtLeast(1)
                val tileHeight = (tileWidth * 2f / 3).roundToInt().coerceAtLeast(1)
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(data.columns),
                    contentPadding = GridContentPadding,
                    horizontalArrangement = Arrangement.spacedBy(TvDimen.SpaceS),
                    verticalArrangement = Arrangement.spacedBy(TvDimen.SpaceS),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(
                        count = data.entries.size,
                        key = { data.entries[it].key },
                        span = { GridItemSpan(if (data.entries[it] is TimelineEntry.Day) maxLineSpan else 1) },
                        contentType = { data.entries[it] is TimelineEntry.Day },
                    ) { gridIndex ->
                        when (val entry = data.entries[gridIndex]) {
                            is TimelineEntry.Day -> TimelineDayHeading(entry.date, first = gridIndex == 0)
                            is TimelineEntry.Media -> {
                                val index = entry.index
                                val item = data.items[index]
                                val requester = remember { FocusRequester() }
                                DisposableEffect(item.id, requester) {
                                    attachedMedia[item.id] = requester
                                    onDispose { if (attachedMedia[item.id] === requester) attachedMedia.remove(item.id) }
                                }
                                var tileFocused by remember { mutableStateOf(false) }
                                LaunchedEffect(tileFocused, gridIndex) {
                                    if (tileFocused && gridState.layoutInfo.visibleItemsInfo.any { it.index == gridIndex }) {
                                        scrollGridTo(gridState, gridIndex, data.columns)
                                    }
                                }
                                val row = data.rowOf(index)
                                val focusModifier = if (tileFocused) {
                                    Modifier.zIndex(1f).shadow(
                                        elevation = TvDimen.FocusElevation,
                                        shape = RoundedCornerShape(TvDimen.RadiusM),
                                        clip = false,
                                        ambientColor = TvColor.FocusRingGlow,
                                        spotColor = TvColor.FocusRingGlow,
                                    )
                                } else Modifier
                                MediaCard(
                                    item = item,
                                    width = tileWidth,
                                    height = tileHeight,
                                    focusRequester = requester,
                                    modifier = focusModifier.focusProperties {
                                        if (index == row.start) left = FocusRequester.Cancel
                                        if (index == row.endExclusive - 1) right = FocusRequester.Cancel
                                    },
                                    showMetaOnFocus = false,
                                    onClick = {
                                        focusedMediaId = item.id
                                        focusedMediaIndex = index
                                        openMedia(item, data.items, "图库", onOpenPhoto, onOpenVideo)
                                    },
                                    onFocusChanged = { focused ->
                                        tileFocused = focused
                                        if (focused) {
                                            focusedMediaId = item.id
                                            focusedMediaIndex = index
                                        }
                                    },
                                    onUp = {
                                        val preceding = data.adjacentRow(index, -1)
                                        when {
                                            preceding != null -> moveToMedia(preceding)
                                            failure != null -> retryRequester.requestFocus()
                                            else -> onUpToMenu()
                                        }
                                    },
                                    onDown = { data.adjacentRow(index, 1)?.let(::moveToMedia) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TimelineDayHeading(date: LocalDate, first: Boolean) {
    Row(
        Modifier.fillMaxWidth()
            .padding(top = if (first) TvDimen.SpaceXs else TvDimen.SpaceM, bottom = TvDimen.SpaceXs)
            .semantics(mergeDescendants = true) { heading() },
        horizontalArrangement = Arrangement.spacedBy(TvDimen.SpaceS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(formatHeroDate(date), color = TvColor.TextPrimary, fontSize = TvType.CardTitle, fontWeight = FontWeight.SemiBold)
        Text(formatWeekdayShort(date), color = TvColor.TextSecondary, fontSize = TvType.Caption)
    }
}

private suspend fun focusTimelineMedia(
    data: GalleryTimeline,
    index: Int,
    grid: LazyGridState,
    attachedMedia: Map<String, FocusRequester>,
) {
    val id = data.items[index].id
    val lazyIndex = data.lazyIndex(index)
    if (grid.layoutInfo.visibleItemsInfo.none { it.index == lazyIndex }) {
        grid.scrollToItem(data.rowOf(index).scrollAnchor)
    }
    focusWhenAttached { attachedMedia[id] }
}

/** 等待刚滚入视口的媒体格挂载，再按 ID 请求焦点。 */
private suspend fun focusWhenAttached(requester: () -> FocusRequester?) {
    repeat(4) {
        withFrameMillis { }
        val target = requester() ?: return@repeat
        if (runCatching { target.requestFocus() }.isSuccess) return
    }
}

private sealed interface TimelineEntry {
    val key: String

    data class Day(val date: LocalDate) : TimelineEntry {
        override val key = "date:$date"
    }

    data class Media(val index: Int, val id: String) : TimelineEntry {
        override val key = "media:$id"
    }
}

private data class MediaRowRange(val start: Int, val endExclusive: Int, val scrollAnchor: Int)

/** 每个日期从新行开始。保存媒体行号，让上下键始终跳过日期标题。 */
private class GalleryTimeline(source: List<MediaItem>, val columns: Int) {
    val items = source.asSequence().filter { it.type != MediaType.AUDIO }.distinctBy { it.id }
        .sortedWith(compareByDescending<MediaItem> { it.dateTaken }.thenByDescending { it.captureTime })
        .toList()

    private val indicesById = items.withIndex().associate { (index, item) -> item.id to index }
    private val rows = mutableListOf<MediaRowRange>()
    private val rowIndices = IntArray(items.size)
    private val lazyIndices = IntArray(items.size)
    val entries: List<TimelineEntry> = buildList {
        var start = 0
        while (start < items.size) {
            val date = items[start].dateTaken
            val dayEnd = (start + 1 until items.size).firstOrNull { items[it].dateTaken != date } ?: items.size
            val heading = size
            add(TimelineEntry.Day(date))
            val dayStart = start
            while (start < dayEnd) {
                val rowEnd = (start + columns).coerceAtMost(dayEnd)
                val rowIndex = rows.size
                rows += MediaRowRange(start, rowEnd, if (start == dayStart) heading else size)
                for (index in start until rowEnd) {
                    rowIndices[index] = rowIndex
                    lazyIndices[index] = size
                    add(TimelineEntry.Media(index, items[index].id))
                }
                start = rowEnd
            }
        }
    }

    fun restoreIndex(id: String?, fallback: Int): Int? =
        if (items.isEmpty()) null else indicesById[id] ?: fallback.coerceIn(items.indices)

    fun contains(id: String): Boolean = id in indicesById

    fun rowOf(index: Int): MediaRowRange = rows[rowIndices[index]]

    fun lazyIndex(index: Int): Int = lazyIndices[index]

    fun adjacentRow(index: Int, direction: Int): Int? {
        val rowIndex = rowIndices[index]
        val target = rows.getOrNull(rowIndex + direction) ?: return null
        val column = index - rows[rowIndex].start
        return (target.start + column).coerceAtMost(target.endExclusive - 1)
    }
}

@Preview(widthDp = 1920, heightDp = 1080)
@Composable
private fun GalleryTimelinePreview() {
    val items = remember {
        LibraryPreviewData.recent.mapIndexed { index, item ->
            item.copy(dateTaken = LocalDate.of(2025, 12, 4 - index / 5), captureTime = LocalTime.of(18 - index, 0))
        }
    }
    NasPhotoTvTheme {
        Box(Modifier.fillMaxSize()) {
            LibraryBackdrop()
            GalleryTimelineTab(items, 4, false, null, remember { PendingFocus() }, {}, {}, { _, _, _ -> }, { _, _, _ -> })
        }
    }
}
