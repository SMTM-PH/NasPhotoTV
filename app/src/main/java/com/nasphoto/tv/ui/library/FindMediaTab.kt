/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.style.TextOverflow
import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType
import com.nasphoto.tv.ui.common.rememberBackgroundState
import com.nasphoto.tv.ui.settings.SettingsDialog
import com.nasphoto.tv.ui.settings.TextEntryOverlay
import com.nasphoto.tv.ui.theme.TvColor
import com.nasphoto.tv.ui.theme.TvDimen
import com.nasphoto.tv.ui.theme.TvType
import kotlinx.coroutines.ensureActive

@Composable
internal fun FindMediaTab(
    timeline: List<MediaItem>,
    availableYears: List<Int>,
    loadedYears: Set<Int>,
    failedYears: Set<Int>,
    onPrioritizeYear: (Int?) -> Unit,
    loading: Boolean,
    error: String?,
    contentFocus: PendingFocus,
    onUpToMenu: () -> Unit,
    onRetry: () -> Unit,
    onOpenPhoto: (List<MediaItem>, Int, String) -> Unit,
    onOpenVideo: (List<MediaItem>, Int, String) -> Unit,
    columns: Int,
) {
    var year by rememberSaveable { mutableStateOf<Int?>(null) }
    var kind by rememberSaveable { mutableStateOf(FindMediaKind.ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    var focusedId by rememberSaveable { mutableStateOf<String?>(null) }
    var lastIndex by rememberSaveable { mutableIntStateOf(0) }
    var chooseYear by remember { mutableStateOf(false) }
    var enterQuery by remember { mutableStateOf(false) }
    var restoreResultFocus by remember { mutableStateOf(false) }
    LaunchedEffect(year) { onPrioritizeYear(year) }
    // 日期索引到达后即允许选择全部年份，不需要先下载对应的媒体列表。
    val previewYears by rememberBackgroundState(timeline, availableYears) {
        if (availableYears.isEmpty()) timeline.map { it.dateTaken.year }.distinct().sortedDescending()
        else emptyList()
    }
    val years = availableYears.ifEmpty { previewYears.orEmpty() }
    val filters = FindMediaFilters(year, kind.type, query)
    val input = remember(timeline, filters) { FindMediaInput(timeline, filters) }
    val matches by rememberBackgroundState(input) {
        val results = input.timeline.filter { item ->
            ensureActive()
            input.filters.matches(item)
        }
        FindMediaResults(input, results)
    }
    val results = matches?.takeIf { it.input.filters == filters }?.items
    val filtering = matches?.input !== input
    val coverage = searchCoverage(year, availableYears, loadedYears, failedYears, loading, error)
    val failure = coverage.error
    val focusedIndex = remember(results, focusedId, lastIndex) {
        if (focusedId == null) 0 else results?.restoreCardIndex(focusedId, lastIndex) { it.id } ?: 0
    }
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = focusedIndex / columns * columns)
    val yearRequester = remember { FocusRequester() }
    val kindRequester = remember { FocusRequester() }
    val queryRequester = remember { FocusRequester() }
    val retryRequester = remember { FocusRequester() }
    val gridFocus = remember { PendingFocus() }
    val mediaFocus = remember { PendingFocus() }

    fun focusResult() {
        if (!results.isNullOrEmpty()) mediaFocus.requestBlock(BLOCK_CONTENT)
    }

    val token = contentFocus.token
    LaunchedEffect(token) {
        val direct = contentFocus.direct
        if (direct == null && contentFocus.block?.first != BLOCK_CONTENT) return@LaunchedEffect
        when {
            direct != null -> gridFocus.request(direct)
            focusedId == null -> gridFocus.request(yearRequester)
            else -> restoreResultFocus = true
        }
        contentFocus.consume(token)
    }
    LaunchedEffect(restoreResultFocus, filtering, coverage, results) {
        if (!restoreResultFocus || filtering) return@LaunchedEffect
        if (coverage.loading && focusedId != null && results?.getOrNull(focusedIndex)?.id != focusedId) {
            return@LaunchedEffect
        }
        restoreResultFocus = false
        if (results.isNullOrEmpty()) gridFocus.request(yearRequester) else focusResult()
    }
    ConsumeBlockRequest(gridFocus, BLOCK_CONTENT) { yearRequester }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = TvDimen.ScreenPadding, vertical = TvDimen.SpaceS),
            horizontalArrangement = Arrangement.spacedBy(TvDimen.SpaceM),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("找照片", color = TvColor.TextPrimary, fontSize = TvType.Section)
                Text(
                    when {
                        filtering || results == null -> "正在筛选…"
                        failure != null -> "未读完 · 已找到 ${results.size} 项"
                        coverage.loading -> {
                            val scopeLabel = when {
                                year != null -> "正在读取 $year 年"
                                availableYears.isEmpty() -> "图库加载中"
                                else -> "已读 ${loadedYears.size}/${availableYears.size} 年"
                            }
                            "$scopeLabel · 已找到 ${results.size} 项"
                        }
                        else -> "${results.size} 项"
                    },
                    color = TvColor.TextSecondary,
                    fontSize = TvType.Caption,
                )
            }
            val onDown: () -> Unit = {
                if (failure != null) retryRequester.requestFocus() else focusResult()
            }
            val filterNav = Modifier.verticalNav(onUp = onUpToMenu, onDown = onDown)
            DetailAction(year?.let { "$it 年" } ?: "全部年份", filterNav, yearRequester) { chooseYear = true }
            DetailAction(kind.label, filterNav, kindRequester) {
                focusedId = null
                kind = FindMediaKind.entries[(kind.ordinal + 1) % FindMediaKind.entries.size]
            }
            DetailAction(if (query.isBlank()) "输入关键词" else "关键词 ${query.take(10)}", filterNav, queryRequester) {
                enterQuery = true
            }
        }
        if (failure != null) LibraryRetryNotice(
            message = failure,
            focusRequester = retryRequester,
            onRetry = { queryRequester.requestFocus(); onRetry() },
            onUp = { queryRequester.requestFocus() },
            onDown = ::focusResult,
        )
        when {
            !results.isNullOrEmpty() -> MediaGrid(
                items = results,
                columns = columns,
                gridState = gridState,
                focusRequest = mediaFocus,
                focusedIndex = focusedIndex,
                onFocused = {
                    lastIndex = it
                    focusedId = results[it].id
                },
                onFirstRowUp = { if (failure == null) queryRequester.requestFocus() else retryRequester.requestFocus() },
                onClick = { index, item ->
                    lastIndex = index
                    focusedId = item.id
                    openMedia(item, results, "找照片", onOpenPhoto, onOpenVideo, index)
                },
            )
            filtering || coverage.loading -> EmptyState("正在读取照片和视频…", modifier = Modifier.fillMaxSize())
            failure != null -> EmptyState("读取未完成，请重试", modifier = Modifier.fillMaxSize())
            else -> EmptyState("没有匹配的照片或视频", "可以更换年份、媒体类型或关键词", Modifier.fillMaxSize())
        }
    }
    if (chooseYear) FindYearDialog(
        years = years,
        selected = year,
        onDismiss = { chooseYear = false; gridFocus.request(yearRequester) },
        onPick = { value ->
            if (year != value) focusedId = null
            year = value
            chooseYear = false
            gridFocus.request(yearRequester)
        },
    )
    if (enterQuery) TextEntryOverlay(
        title = "查找照片或视频",
        subtitle = "输入文件名、拍摄日期（如 2024-06）或扩展名（如 JPG）",
        masked = false,
        initial = query,
        emptyHint = "留空可清除关键词",
        onCancel = { enterQuery = false; gridFocus.request(queryRequester) },
        onDone = { value ->
            val next = value.trim()
            if (next != query) focusedId = null
            query = next
            enterQuery = false
            gridFocus.request(queryRequester)
        },
    )
}

@Composable
private fun FindYearDialog(years: List<Int>, selected: Int?, onDismiss: () -> Unit, onPick: (Int?) -> Unit) {
    val choices = remember(years) { listOf(null) + years }
    val index = choices.indexOf(selected).coerceAtLeast(0)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (index - 1).coerceAtLeast(0))
    val initialRequester = remember { FocusRequester() }
    SettingsDialog(onClose = onDismiss) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val availableHeight = maxHeight - TvDimen.SpaceXl * 2
            Column(
                Modifier.fillMaxWidth(0.48f).heightIn(max = availableHeight)
                    .background(TvColor.BgElevated, RoundedCornerShape(TvDimen.RadiusL))
                    .padding(TvDimen.SpaceL),
                verticalArrangement = Arrangement.spacedBy(TvDimen.SpaceS),
            ) {
                Text("选择年份", color = TvColor.TextPrimary, fontSize = TvType.Section, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(TvDimen.SpaceXs),
                ) {
                    itemsIndexed(choices, key = { _, year -> year ?: Int.MIN_VALUE }) { position, year ->
                        DetailAction(
                            label = if (year == null) "全部年份" else "$year 年",
                            modifier = Modifier.fillMaxWidth(),
                            focusRequester = initialRequester.takeIf { position == index },
                            onClick = { onPick(year) },
                        )
                    }
                }
            }
        }
        LaunchedEffect(index) {
            listState.scrollToItem((index - 1).coerceAtLeast(0))
            withFrameMillis { }
            runCatching { initialRequester.requestFocus() }
        }
    }
}

private enum class FindMediaKind(val label: String, val type: MediaType?) {
    ALL("照片与视频", null),
    PHOTO("仅照片", MediaType.PHOTO),
    VIDEO("仅视频", MediaType.VIDEO),
}

private class FindMediaInput(val timeline: List<MediaItem>, val filters: FindMediaFilters)

private data class FindMediaResults(val input: FindMediaInput, val items: List<MediaItem>)

internal data class SearchCoverage(val loading: Boolean, val error: String?)

/** 判断当前查询范围。某一年已完整时，其他年份仍在读取或失败都不影响它。 */
internal fun searchCoverage(
    year: Int?,
    available: List<Int>,
    loaded: Set<Int>,
    failed: Set<Int>,
    loading: Boolean,
    error: String?,
): SearchCoverage {
    if (year != null && year in loaded) return SearchCoverage(false, null)
    if (year != null && year in failed) return SearchCoverage(false, "${year} 年未读完")
    if (loading) return SearchCoverage(true, null)
    val incomplete = if (year == null) available.any { it !in loaded } else year in available
    return SearchCoverage(false, error ?: "图库未读完".takeIf { incomplete })
}

internal data class FindMediaFilters(val year: Int?, val kind: MediaType?, val query: String) {
    private val dateQuery = query.replace('/', '-').takeIf { text -> text.any(Char::isDigit) }
    private val extensionQuery = query.trimStart('.')

    fun matches(item: MediaItem): Boolean {
        if (item.type == MediaType.AUDIO || kind != null && item.type != kind) return false
        if (year != null && item.dateTaken.year != year) return false
        if (query.isEmpty()) return true
        val fileName = item.filePath.substringAfterLast('/').substringAfterLast('\\').ifBlank {
            if (item.extension.isBlank()) item.title else "${item.title}.${item.extension}"
        }
        val date = item.dateTaken.toString()
        return item.title.contains(query, ignoreCase = true) ||
            fileName.contains(query, ignoreCase = true) ||
            extensionQuery.isNotBlank() && item.extension.equals(extensionQuery, ignoreCase = true) ||
            dateQuery != null && (date.startsWith(dateQuery) || date.replace("-", "").startsWith(dateQuery))
    }
}
