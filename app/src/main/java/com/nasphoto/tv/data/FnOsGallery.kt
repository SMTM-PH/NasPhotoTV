/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data

import com.nasphoto.tv.data.model.MediaItem
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class TimelineProgress(
    val years: List<Int>,
    val completedYears: Set<Int>,
    val failedYears: Set<Int>,
    val items: List<MediaItem>,
)

private typealias YearDates = List<Map.Entry<LocalDate, Long>>

/**
 * fnOS 图库：timeline 提供完整日期及 itemCount，getList 提供日期范围内的媒体。
 *
 * 全库按年分段读取，避免最新照片占满一次全库查询后旧年份被截断。某些版本不能
 * 对跨日范围正确翻页时，退回官方 Web 端使用的单日范围，并核对时间线的数量。
 * 不以短页、hasNext 或 getList.total 推断全库完整性，也不静默返回重复页前的半份库。
 */
internal class FnOsGallery(
    private val getJson: suspend (String, List<Pair<String, String>>) -> JSONObject,
    private val parseMedia: (JSONObject) -> MediaItem?,
) {
    suspend fun getRecent(limit: Int): List<MediaItem> {
        if (limit <= 0) return emptyList()
        return if (limit == Int.MAX_VALUE) loadLibrary() else recentRange(limit, singlePage = false)
    }

    suspend fun getRecentPreview(limit: Int): List<MediaItem> =
        withContext(Dispatchers.Default) { recentRange(limit, singlePage = true) }

    private suspend fun recentRange(limit: Int, singlePage: Boolean): List<MediaItem> =
        loadRange(
            start = LocalDate.of(1970, 1, 1),
            end = LocalDate.of(2099, 12, 31),
            requestedLimit = limit,
            singlePage = singlePage,
        ).take(limit)

    private suspend fun yearIndex(): Map<Int, YearDates> {
        val timeline = getJson(TIMELINE, emptyList())
        val list = timeline.optJSONArray("list")
            ?: throw IllegalStateException("飞牛图库时间线格式异常（缺少日期列表）")
        val days = sortedMapOf<LocalDate, Long>(compareByDescending { it })
        for (i in 0 until list.length()) {
            coroutineContext.ensureActive()
            val entry = list.optJSONObject(i)
                ?: throw IllegalStateException("飞牛图库时间线格式异常（日期无效）")
            val date = runCatching {
                LocalDate.of(entry.getInt("year"), entry.getInt("month"), entry.getInt("day"))
            }.getOrElse { throw IllegalStateException("飞牛图库时间线格式异常（日期无效）", it) }
            val count = entry.optLong("itemCount", -1)
            if (count < 0) throw IllegalStateException("飞牛图库时间线格式异常（缺少照片数量）")
            if (count > 0) days[date] = maxOf(days[date] ?: 0L, count)
        }

        return days.entries.groupBy { it.key.year }
    }

    private suspend fun loadLibrary(): List<MediaItem> {
        val index = yearIndex()
        val library = LinkedHashMap<String, MediaItem>()
        for ((year, dates) in index) {
            coroutineContext.ensureActive()
            val items = LinkedHashMap<String, MediaItem>()
            loadYear(year, dates, items)
            for (item in items.values) library.putIfAbsent(item.id, item)
        }
        val expected = index.values.sumOf { dates -> dates.sumOf { it.value } }
        check(library.size.toLong() == expected) {
            "图库未读取完整（时间线 $expected 项，已读取 ${library.size} 项），请刷新后重试"
        }
        return library.values.sortedWith(NEWEST_FIRST)
    }

    private suspend fun loadYear(year: Int, dates: YearDates, items: LinkedHashMap<String, MediaItem>) {
        val expected = dates.sumOf { it.value }
        try {
            loadRange(
                LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31),
                expectedCount = expected, collected = items,
            )
        } catch (_: IncompleteRange) {
            // 跨日查询翻页异常时，丢弃不可信的年范围，逐日核对时间线。
            items.clear()
            for ((date, count) in dates) {
                try {
                    for (item in loadRange(date, date, expectedCount = count)) {
                        items.putIfAbsent(item.id, item)
                    }
                } catch (incomplete: IncompleteRange) {
                    throw IllegalStateException("图库未读取完整（$date），请刷新后重试", incomplete)
                }
            }
        }
        check(items.size.toLong() == expected) { "图库未读取完整（$year 年），请重试" }
    }

    private data class Timeline(
        val index: Map<Int, YearDates>,
        val byYear: Map<Int, List<MediaItem>> = emptyMap(),
        val progress: TimelineProgress = TimelineProgress(index.keys.toList(), emptySet(), emptySet(), emptyList()),
    ) {
        // 整个快照在后台生成，再由父协程一次替换。取消后立即重试也不会读到一半的更新。
        suspend fun merge(result: YearResult): Timeline = withContext(Dispatchers.Default) {
            val year = result.year
            val ids = HashSet<String>()
            for (loaded in progress.completedYears) byYear.getValue(loaded).mapTo(ids) { it.id }
            // 每年皆达标但跨年有重复 ID 时，总数仍不完整。保留已确认的年份，让冲突年份重试。
            val verified = result.complete && result.items.none { it.id in ids }
            val completed = if (verified) progress.completedYears + year else progress.completedYears
            val failed = if (verified) progress.failedYears else progress.failedYears + year
            val next = if (verified || result.items.size > byYear[year].orEmpty().size) {
                byYear + (year to result.items)
            } else byYear
            if (verified) result.items.mapTo(ids) { it.id }
            val items = buildList {
                for (y in index.keys) {
                    ensureActive()
                    val batch = next[y].orEmpty()
                    if (y in completed) addAll(batch) else batch.filterTo(this) { ids.add(it.id) }
                }
            }
            copy(byYear = next, progress = TimelineProgress(progress.years, completed, failed, items))
        }
    }

    private data class YearResult(val year: Int, val items: List<MediaItem>, val complete: Boolean)

    private val generation = AtomicLong()
    @Volatile private var timeline: Timeline? = null

    /**
     * 一条后台队列按年倒序补齐，另留一个并发位给遥控器刚选择的年份。
     * 进度只在父协程合并与提交，切年不会让旧请求改写筛选；重试复用本轮已完成的年份。
     */
    suspend fun loadTimeline(
        priorityYear: StateFlow<Int?>,
        resume: Boolean = false,
        retries: ReceiveChannel<Unit>? = null,
        onProgress: (TimelineProgress) -> Unit,
    ): TimelineProgress = coroutineScope {
        val request = generation.incrementAndGet()
        fun checkCurrent() {
            ensureActive()
            if (request != generation.get()) throw CancellationException("图库已刷新")
        }
        if (!resume) timeline = null
        var state = timeline?.let { it.copy(progress = it.progress.copy(failedYears = emptySet())) }
            ?: Timeline(withContext(Dispatchers.Default) { yearIndex() })
        checkCurrent()
        timeline = state
        val index = state.index
        val pending = (index.keys - state.progress.completedYears).toMutableSet()
        val running = linkedMapOf<Int, Deferred<YearResult>>()
        var prioritySlot: Int? = null
        val changed = Channel<Unit>(Channel.CONFLATED)
        val watch = launch { priorityYear.collect { changed.trySend(Unit) } }

        fun start(year: Int) {
            running[year] = async(Dispatchers.Default) {
                val items = LinkedHashMap<String, MediaItem>()
                val complete = try {
                    loadYear(year, index.getValue(year), items)
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                YearResult(year, items.values.sortedWith(NEWEST_FIRST), complete)
            }
        }

        try {
            onProgress(state.progress)
            while (pending.isNotEmpty()) {
                checkCurrent()
                val priority = priorityYear.value?.takeIf { it in pending }
                if (priority != null && priority !in running) {
                    // 恢复筛选或上一批后台加载先完成时，优先请求可能先于后台请求启动。
                    // 只让出上一个优先位，后台年份保留已读的分页。
                    if (running.size == 2) running.remove(prioritySlot)?.cancel()
                    start(priority)
                    prioritySlot = priority
                }
                if (running.isEmpty() || running.size == 1 && priority in running) {
                    prioritySlot = priority
                    pending.firstOrNull { it !in running }?.let(::start)
                }
                val result = select<YearResult?> {
                    changed.onReceive { null }
                    // 只把失败年份放回队列，保留其他年份的读取进度。
                    if (retries != null) retries.onReceive {
                        checkCurrent()
                        pending.addAll(state.progress.failedYears)
                        state = state.copy(progress = state.progress.copy(failedYears = emptySet()))
                        timeline = state
                        onProgress(state.progress)
                        null
                    }
                    for (task in running.values) task.onAwait { it }
                } ?: continue
                checkCurrent()
                val year = result.year
                running.remove(year)
                pending.remove(year)
                val next = state.merge(result)
                checkCurrent()
                state = next
                timeline = state
                onProgress(state.progress)
            }
            state.progress
        } finally {
            watch.cancel()
        }
    }

    private suspend fun loadRange(
        start: LocalDate,
        end: LocalDate,
        expectedCount: Long? = null,
        requestedLimit: Int = Int.MAX_VALUE,
        singlePage: Boolean = false,
        collected: LinkedHashMap<String, MediaItem> = LinkedHashMap(),
    ): Collection<MediaItem> {
        var offset = 0L
        while (collected.size < requestedLimit) {
            coroutineContext.ensureActive()
            val data = getJson(
                LIST,
                listOf(
                    "start_time" to "${start.format(API_DATE)} 00:00:00",
                    "end_time" to "${end.format(API_DATE)} 23:59:59",
                    "limit" to minOf(PAGE_SIZE, requestedLimit).toString(),
                    "offset" to offset.toString(),
                    "mode" to "index",
                ),
            )
            val page = data.optJSONArray("list")
                ?: throw IllegalStateException("飞牛图库返回格式异常（缺少媒体列表）")
            if (page.length() == 0) {
                if (expectedCount != null && collected.size.toLong() < expectedCount) throw IncompleteRange()
                break
            }
            val before = collected.size
            for (i in 0 until page.length()) {
                coroutineContext.ensureActive()
                val json = page.optJSONObject(i) ?: continue
                val item = parseMedia(json) ?: continue
                if (expectedCount != null && (item.dateTaken < start || item.dateTaken > end)) {
                    throw IncompleteRange()
                }
                collected.putIfAbsent(item.id, item)
            }
            if (expectedCount != null && collected.size.toLong() > expectedCount) throw IncompleteRange()
            if (singlePage) break
            // 原始条目占用服务端位置，解析失败或边界重复都不能让 offset 回退。
            offset += page.length()
            if (collected.size >= requestedLimit || expectedCount != null && collected.size.toLong() >= expectedCount) break
            if (collected.size == before) {
                if (expectedCount != null) throw IncompleteRange()
                throw IllegalStateException("飞牛图库未正确翻页，请刷新后重试")
            }
            // 服务端可能把 limit=500 限成更小的页，而且不提供 hasNext/total。
            // 非空且有新增就继续，直到读满时间线数量/调用方数量，或收到空页。
        }
        return collected.values
    }

    private class IncompleteRange : Exception()

    private companion object {
        val NEWEST_FIRST = compareByDescending<MediaItem> { it.dateTaken }.thenByDescending { it.captureTime }
        const val TIMELINE = "/p/api/v1/gallery/timeline"
        const val LIST = "/p/api/v1/gallery/getList"
        const val PAGE_SIZE = 500
        val API_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd")
    }
}
