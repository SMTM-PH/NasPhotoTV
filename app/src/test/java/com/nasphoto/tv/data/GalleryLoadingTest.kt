/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data

import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryLoadingTest {
    @Test
    fun startupPreviewReadsExactlyOnePageEvenWhenItContainsFewerThanRequested() = runBlocking<Unit> {
        val offsets = mutableListOf<String>()
        val gallery = gallery { path, params ->
            assertEquals(LIST, path)
            offsets += params.getValue("offset")
            page(listOf(item(1, "2026-01-01")))
        }

        assertEquals(listOf("1"), gallery.getRecentPreview(48).map { it.id })
        assertEquals(listOf("0"), offsets)
    }

    @Test
    fun loadsEveryYearBackTo2000DespiteShortPagesAndAbsentPagingMetadata() = runBlocking<Unit> {
        val requestedYears = mutableListOf<Int>()
        val offsets = mutableListOf<Int>()
        val gallery = gallery { path, params ->
            if (path == TIMELINE) {
                timeline((2000..2026).map { LocalDate.of(it, 6, 1) to 3L })
            } else {
                val year = params.getValue("start_time").take(4).toInt()
                val offset = params.getValue("offset").toInt()
                requestedYears += year
                offsets += offset
                // 实际页上限 2，响应没有 total/hasNext；请求的 limit 仍是 500。
                page((offset until minOf(offset + 2, 3)).map { item(year * 10L + it, "$year-06-01") })
            }
        }
        val media = gallery.getRecent(Int.MAX_VALUE)
        assertEquals(81, media.size)
        assertEquals((2026 downTo 2000).toList(), media.map { it.dateTaken.year }.distinct())
        assertEquals((2026 downTo 2000).flatMap { listOf(it, it) }, requestedYears)
        assertEquals(List(27) { listOf(0, 2) }.flatten(), offsets)
    }

    @Test
    fun fullLibraryDoesNotSilentlyStopAtTwentyOrFiftyThousandItems() = runBlocking<Unit> {
        val count = 50_001
        var calls = 0
        val gallery = gallery { path, params ->
            if (path == TIMELINE) timeline(listOf(LocalDate.of(2000, 1, 1) to count.toLong())) else {
                calls++
                val offset = params.getValue("offset").toInt()
                // total 不可信，完整性来自 timeline，不把单页 total=500 当作全库终点。
                page((offset until minOf(offset + 500, count)).map { item(it + 1L, "2000-01-01") })
                    .put("total", 500).put("hasNext", false)
            }
        }
        val media = gallery.getRecent(Int.MAX_VALUE)
        assertEquals(count, media.size)
        assertEquals("50001", media.last().id)
        assertEquals(101, calls)
    }

    @Test
    fun ignoredYearOffsetFallsBackToDailyRangesWithoutLosingOlderYears() = runBlocking<Unit> {
        val calls = mutableListOf<Pair<String, String>>()
        val dates = listOf(LocalDate.of(2026, 1, 1) to 1L, LocalDate.of(2026, 1, 2) to 1L, LocalDate.of(2000, 1, 1) to 1L)
        val gallery = gallery { path, params ->
            if (path == TIMELINE) timeline(dates) else {
                val start = params.getValue("start_time")
                val end = params.getValue("end_time")
                calls += start to params.getValue("offset")
                when {
                    start.startsWith("2000") -> page(listOf(item(3, "2000-01-01")))
                    start.take(10) != end.take(10) -> page(listOf(item(1, "2026-01-02")))
                    start.startsWith("2026:01:02") -> page(listOf(item(1, "2026-01-02")))
                    else -> page(listOf(item(2, "2026-01-01")))
                }
            }
        }
        assertEquals(listOf("1", "2", "3"), gallery.getRecent(Int.MAX_VALUE).map { it.id })
        assertEquals(
            listOf(
                "2026:01:01 00:00:00" to "0", "2026:01:01 00:00:00" to "1",
                "2026:01:02 00:00:00" to "0", "2026:01:01 00:00:00" to "0",
                "2000:01:01 00:00:00" to "0",
            ),
            calls,
        )
    }

    @Test
    fun ignoredYearDateRangeCannotPassCountValidationWithPhotosFromAnotherYear() = runBlocking<Unit> {
        val gallery = gallery { path, params ->
            if (path == TIMELINE) timeline(listOf(LocalDate.of(2000, 6, 1) to 1L)) else {
                if (params.getValue("start_time").startsWith("2000:06:01")) {
                    page(listOf(item(2, "2000-06-01")))
                } else page(listOf(item(1, "2026-01-01")))
            }
        }
        assertEquals(listOf("2"), gallery.getRecent(Int.MAX_VALUE).map { it.id })
    }

    @Test
    fun incompleteDayIsAnErrorInsteadOfAFalseCompleteLibrary() = runBlocking<Unit> {
        var calls = 0
        val gallery = gallery { path, _ ->
            if (path == TIMELINE) timeline(listOf(LocalDate.of(2017, 1, 1) to 2L)) else {
                calls++
                page(listOf(item(1, "2017-01-01")))
            }
        }
        val failure = expectFailure<IllegalStateException> { gallery.getRecent(Int.MAX_VALUE) }
        assertTrue(failure.message.orEmpty().contains("2017-01-01"))
        assertEquals(4, calls)
    }

    @Test
    fun earlyEmptyYearPageFallsBackToDaysAndStillChecksTheCount() = runBlocking<Unit> {
        var calls = 0
        val gallery = gallery { path, params ->
            if (path == TIMELINE) timeline(listOf(LocalDate.of(2017, 6, 1) to 1L)) else {
                calls++
                if (params.getValue("start_time").startsWith("2017:06:01")) {
                    page(listOf(item(1, "2017-06-01")))
                } else page(emptyList())
            }
        }
        assertEquals(listOf("1"), gallery.getRecent(Int.MAX_VALUE).map { it.id })
        assertEquals(2, calls)
    }

    @Test
    fun finiteRecentRequestContinuesPastShortPagesAndAdvancesByRawLength() = runBlocking<Unit> {
        val offsets = mutableListOf<String>()
        val gallery = gallery { path, params ->
            assertEquals(LIST, path)
            offsets += params.getValue("offset")
            when (params.getValue("offset")) {
                "0" -> page(listOf(JSONObject(), item(1, "2026-01-01")))
                "2" -> page(listOf(item(1, "2026-01-01"), item(2, "2000-01-01")))
                else -> page(emptyList())
            }
        }
        assertEquals(listOf("1", "2"), gallery.getRecent(3).map { it.id })
        assertEquals(listOf("0", "2", "4"), offsets)
    }

    @Test
    fun finiteRecentLimitDoesNotRequestTimelineOrAdditionalPages() = runBlocking<Unit> {
        var calls = 0
        val gallery = gallery { path, params ->
            calls++
            assertEquals(LIST, path)
            assertEquals("index", params["mode"])
            assertEquals("1", params["limit"])
            page(listOf(item(1, "2026-01-01"), item(2, "2025-01-01")))
        }
        assertEquals(listOf("1"), gallery.getRecent(1).map { it.id })
        assertEquals(1, calls)
    }

    @Test
    fun emptyTimelineIsAValidEmptyLibrary() = runBlocking<Unit> {
        var calls = 0
        val gallery = gallery { path, _ ->
            calls++
            assertEquals(TIMELINE, path)
            timeline(emptyList())
        }
        assertTrue(gallery.getRecent(Int.MAX_VALUE).isEmpty())
        assertEquals(1, calls)
    }

    @Test
    fun missingListsOrInvalidTimelineEntriesAreErrors() = runBlocking<Unit> {
        for (response in listOf("{}", """{"list":[null]}""", """{"list":[{"year":2000,"month":1,"day":1}]}""")) {
            expectFailure<IllegalStateException> {
                gallery { _, _ -> JSONObject(response) }.getRecent(Int.MAX_VALUE)
            }
        }
        expectFailure<IllegalStateException> { gallery { _, _ -> JSONObject() }.getRecent(20) }
    }

    @Test
    fun requestErrorsAndCancellationPropagateWithoutReturningPartialData() = runBlocking<Unit> {
        for (failure in listOf(IOException("NAS unavailable"), CancellationException("Account changed"))) {
            var calls = 0
            val gallery = gallery { path, _ ->
                calls++
                if (path == TIMELINE) timeline(listOf(LocalDate.of(2000, 1, 1) to 2L)) else {
                    if (calls == 2) page(listOf(item(1, "2000-01-01"))) else throw failure
                }
            }
            assertSame(failure, expectFailure<Exception> { gallery.getRecent(Int.MAX_VALUE) })
            assertEquals(3, calls)
        }
    }

    @Test
    fun retrySelectedYearDoesNotWaitForBlockedBackgroundRequest() = runBlocking<Unit> {
        withTimeout(5_000) {
            val priority = MutableStateFlow<Int?>(null)
            val retries = Channel<Unit>(Channel.CONFLATED)
            val slowStarted = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val oldReady = CompletableDeferred<Unit>()
            var slowRequests = 0
            var oldRequests = 0
            val gallery = gallery { path, params ->
                if (path == TIMELINE) return@gallery timeline(listOf(2026, 2000).map { LocalDate.of(it, 1, 1) to 1L })
                val year = params.getValue("start_time").take(4).toInt()
                if (year == 2026) {
                    slowRequests++
                    slowStarted.complete(Unit)
                    release.await()
                } else if (++oldRequests == 1) throw IOException("interrupted")
                page(listOf(item(year.toLong(), "$year-01-01")))
            }
            val job = async {
                gallery.loadTimeline(priority, retries = retries) {
                    if (2000 in it.failedYears) retries.trySend(Unit)
                    if (2000 in it.completedYears) oldReady.complete(Unit)
                }
            }
            slowStarted.await()
            priority.value = 2000
            oldReady.await()
            release.complete(Unit)
            assertEquals(setOf(2026, 2000), job.await().completedYears)
            assertEquals(1, slowRequests)
            assertEquals(2, oldRequests)
        }
    }

    @Test
    fun priorityCanChangeWhileTheNewestAndPreviouslySelectedYearsAreBlocked() = runBlocking<Unit> {
        withTimeout(5_000) {
            val priority = MutableStateFlow<Int?>(null)
            val newestStarted = CompletableDeferred<Unit>()
            val olderStarted = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val selectedShown = CompletableDeferred<TimelineProgress>()
            val years = listOf(2026, 2015, 2000)
            val gallery = gallery { path, params ->
                if (path == TIMELINE) return@gallery timeline(years.map { LocalDate.of(it, 1, 1) to 1L })
                val year = params.getValue("start_time").take(4).toInt()
                when (year) {
                    2026 -> { newestStarted.complete(Unit); release.await() }
                    2015 -> { olderStarted.complete(Unit); release.await() }
                }
                page(listOf(item(year.toLong(), "$year-01-01")))
            }
            val snapshots = mutableListOf<TimelineProgress>()
            val loading = async {
                gallery.loadTimeline(priority) {
                    snapshots += it
                    if (2000 in it.completedYears) selectedShown.complete(it)
                }
            }
            newestStarted.await()
            assertEquals(years, snapshots.first().years)
            assertTrue(snapshots.first().items.isEmpty())
            priority.value = 2015
            olderStarted.await()
            priority.value = 2000
            val early = selectedShown.await()
            assertEquals(setOf(2000), early.completedYears)
            assertEquals("2000", early.items.single().id)
            release.complete(Unit)
            val full = loading.await()
            assertEquals(years.toSet(), full.completedYears)
            assertTrue(full.failedYears.isEmpty())
            assertEquals(years.map(Int::toString), full.items.map { it.id })
        }
    }

    @Test
    fun restoringAYearThenChangingItKeepsTheBackgroundRequest() = runBlocking<Unit> {
        withTimeout(5_000) {
            val priority = MutableStateFlow<Int?>(2015)
            val started = Channel<Int>(Channel.UNLIMITED)
            val cancelled = CompletableDeferred<Int>()
            val release = CompletableDeferred<Unit>()
            val years = listOf(2026, 2015, 2000)
            val gallery = gallery { path, params ->
                if (path == TIMELINE) return@gallery timeline(years.map { LocalDate.of(it, 1, 1) to 1L })
                val year = params.getValue("start_time").take(4).toInt()
                started.send(year)
                if (year != 2000) {
                    try {
                        release.await()
                    } catch (error: CancellationException) {
                        cancelled.complete(year)
                        throw error
                    }
                }
                page(listOf(item(year.toLong(), "$year-01-01")))
            }
            val loading = async { gallery.loadTimeline(priority) {} }
            assertEquals(setOf(2026, 2015), setOf(started.receive(), started.receive()))
            priority.value = 2000
            assertEquals(2015, cancelled.await())
            assertEquals(2000, started.receive())
            release.complete(Unit)
            assertEquals(years.toSet(), loading.await().completedYears)
            assertEquals(2015, started.receive())
            assertTrue(started.tryReceive().isFailure)
        }
    }

    @Test
    fun failedYearKeepsItsPagesAndRetrySkipsCompleteYearsAndIndex() = runBlocking<Unit> {
        var online = false
        val requests = mutableListOf<String>()
        val gallery = gallery { path, params ->
            if (path == TIMELINE) {
                requests += "index"
                timeline(listOf(LocalDate.of(2026, 1, 1) to 1L, LocalDate.of(2000, 1, 1) to 2L))
            } else {
                val year = params.getValue("start_time").take(4)
                val offset = params.getValue("offset").toInt()
                requests += "$year-$offset"
                when {
                    year == "2026" -> page(listOf(item(3, "2026-01-01")))
                    offset == 0 -> page(listOf(item(1, "2000-01-01")))
                    !online -> throw IOException("offline")
                    else -> page(listOf(item(2, "2000-01-01")))
                }
            }
        }
        val priority = MutableStateFlow<Int?>(null)
        val first = gallery.loadTimeline(priority) {}
        assertEquals(setOf(2026), first.completedYears)
        assertEquals(setOf(2000), first.failedYears)
        assertEquals(listOf("3", "1"), first.items.map { it.id })
        online = true
        val retried = gallery.loadTimeline(priority, resume = true) {}
        assertEquals(setOf(2026, 2000), retried.completedYears)
        assertTrue(retried.failedYears.isEmpty())
        assertEquals(listOf("3", "1", "2"), retried.items.map { it.id })
        assertEquals(listOf("index", "2026-0", "2000-0", "2000-1", "2000-0", "2000-1"), requests)
    }

    @Test
    fun yearCountAloneCannotDeclareCrossYearDuplicateIdsComplete() = runBlocking<Unit> {
        var olderId = 1L
        val gallery = gallery { path, params ->
            if (path == TIMELINE) {
                timeline(listOf(LocalDate.of(2026, 1, 1) to 1L, LocalDate.of(2000, 1, 1) to 1L))
            } else if (params.getValue("start_time").startsWith("2026")) {
                page(listOf(item(1, "2026-01-01")))
            } else page(listOf(item(olderId, "2000-01-01")))
        }
        val priority = MutableStateFlow<Int?>(null)
        val first = gallery.loadTimeline(priority) {}
        assertEquals(setOf(2000), first.failedYears)
        assertEquals(setOf(2026), first.completedYears)
        assertEquals(2026, first.items.single().dateTaken.year)
        olderId = 2L
        val fixed = gallery.loadTimeline(priority, resume = true) {}
        assertEquals(listOf("1", "2"), fixed.items.map { it.id })
        assertTrue(fixed.failedYears.isEmpty())
    }

    @Test
    fun cancellationDuringBackgroundWorkNeverPublishesStaleItemsAndRetryResumes() = runBlocking<Unit> {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val allow = CompletableDeferred<Unit>()
            val gallery = gallery { path, params ->
                if (path == TIMELINE) return@gallery timeline(listOf(
                    LocalDate.of(2026, 1, 1) to 1L, LocalDate.of(2000, 1, 1) to 1L,
                ))
                val year = params.getValue("start_time").take(4)
                if (year == "2000") {
                    started.complete(Unit)
                    allow.await()
                }
                page(listOf(item(year.toLong(), "$year-01-01")))
            }
            val old = mutableListOf<TimelineProgress>()
            val priority = MutableStateFlow<Int?>(null)
            val request = async { gallery.loadTimeline(priority) { old += it } }
            started.await()
            request.cancelAndJoin()
            assertEquals(setOf(2026), old.last().completedYears)
            allow.complete(Unit)
            val retried = gallery.loadTimeline(priority, resume = true) {}
            assertEquals(setOf(2026, 2000), retried.completedYears)
            assertEquals(2, old.size)
        }
    }

    @Test
    fun supersededIndexArrivingLastCannotOverwriteARefresh() = runBlocking<Unit> {
        withTimeout(5_000) {
            val pending = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val gallery = gallery { path, _ ->
                when {
                    path != TIMELINE -> page(listOf(item(1, "2026-01-01")))
                    pending.complete(Unit) -> {
                        release.await()
                        timeline(listOf(LocalDate.of(2000, 1, 1) to 1L))
                    }
                    else -> timeline(listOf(LocalDate.of(2026, 1, 1) to 1L))
                }
            }
            val priority = MutableStateFlow<Int?>(null)
            val stale = async {
                gallery.loadTimeline(priority) { throw AssertionError("stale index") }
            }
            pending.await()
            val refreshed = gallery.loadTimeline(priority) {}
            release.complete(Unit)
            stale.join()
            assertTrue(stale.isCancelled)
            assertEquals(setOf(2026), refreshed.completedYears)
            assertEquals(refreshed, gallery.loadTimeline(priority, resume = true) {})
        }
    }

    private fun gallery(get: suspend (String, Map<String, String>) -> JSONObject) = FnOsGallery(
        getJson = { path, params -> get(path, params.toMap()) },
        parseMedia = { json ->
            json.optLong("id").takeIf { it > 0 }?.let { id ->
                MediaItem(id = id.toString(), title = "$id", type = MediaType.PHOTO, url = "", thumbnailUrl = "", dateTaken = LocalDate.parse(json.getString("dateTime")))
            }
        },
    )

    private fun timeline(days: List<Pair<LocalDate, Long>>) = JSONObject().put("list", JSONArray().also { list ->
        for ((date, count) in days) list.put(JSONObject().put("year", date.year).put("month", date.monthValue).put("day", date.dayOfMonth).put("itemCount", count))
    })

    private fun item(id: Long, date: String) = JSONObject().put("id", id).put("dateTime", date)
    private fun page(items: List<JSONObject>) = JSONObject().put("list", JSONArray(items))

    private suspend inline fun <reified T : Throwable> expectFailure(block: suspend () -> Unit): T {
        try {
            block()
            throw AssertionError("Expected ${T::class.java.simpleName}")
        } catch (error: Throwable) {
            if (error !is T) throw error
            return error
        }
    }

    private companion object {
        const val TIMELINE = "/p/api/v1/gallery/timeline"
        const val LIST = "/p/api/v1/gallery/getList"
    }
}
