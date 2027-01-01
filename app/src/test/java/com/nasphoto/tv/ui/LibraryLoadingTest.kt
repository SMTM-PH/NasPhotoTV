/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui

import com.nasphoto.tv.data.AlbumSource
import com.nasphoto.tv.data.TimelineProgress
import com.nasphoto.tv.data.fn.FnOsException
import com.nasphoto.tv.data.model.Album
import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class LibraryLoadingTest {
    private fun album(id: String) = Album(id, id, "", 1)
    private fun photo(id: String, year: Int) = MediaItem(
        id, id, MediaType.PHOTO, "", dateTaken = LocalDate.of(year, 1, 1),
    )

    @Test
    fun transitionKeysNeverTraverseTheMediaQueue() {
        val queue = object : AbstractList<MediaItem>() {
            override val size = 10_001
            override fun get(index: Int): MediaItem = error("Transition read media item $index")
        }
        val photo = AppContent("A", AppRoute.Library, ViewerRequest(queue, 9500, "图库"), null)
        val video = AppContent("A", AppRoute.Library, null, PlayerRequest(queue, 9500, "图库"))
        val states = setOf(photo, video)
        assertTrue(photo.copy() in states)
        assertTrue(video.copy() in states)
        assertFalse(photo.copy(identityKey = "B") in states)
        assertFalse(photo.copy(viewer = ViewerRequest(emptyList(), 9500, "图库")) in states)
    }

    @Test
    fun retryOnlyReadsIncompleteSourceAndMergesWithoutDuplicates() = runBlocking {
        val calls = mutableListOf<Pair<AlbumSource, Boolean>>()
        val retry = MutableStateFlow(0)
        val snapshots = mutableListOf<Pair<List<String>, String?>>()
        withTimeout(3_000) {
            loadAlbumLists(retry, load = { source, resume, progress ->
                calls.add(source to resume)
                when {
                    source == AlbumSource.OWN -> listOf(album("a"), album("b"))
                    !resume -> {
                        progress(listOf(album("b"), album("c")))
                        throw IOException("offline")
                    }
                    else -> listOf(album("b"), album("c"), album("d"))
                }
            }) { albums, finished, error ->
                if (finished) {
                    snapshots.add(albums.map { it.id } to error)
                    if (error != null) retry.value++
                }
            }
        }
        assertEquals(listOf("a", "b", "c"), snapshots.first().first)
        assertEquals("共享相册未读完", snapshots.first().second)
        assertEquals(listOf("a", "b", "c", "d"), snapshots.last().first)
        assertNull(snapshots.last().second)
        assertEquals(listOf(false), calls.filter { it.first == AlbumSource.OWN }.map { it.second })
        assertEquals(listOf(false, true), calls.filter { it.first == AlbumSource.SHARED }.map { it.second })
    }

    @Test(expected = CancellationException::class)
    fun cancellationIsNeverInterpretedAsAnEmptyDirectory() {
        runBlocking { libraryRequest<Unit> { throw CancellationException("switch") } }
    }

    @Test
    fun albumDenialUsesBusinessCodeEvenWhenTheServerMessageIsUnknown() = runBlocking {
        val denied = mutableListOf<Int>()
        for (code in listOf(401, 403, 404, 410, 5001, 503)) {
            libraryRequest<Unit>({ denied.add(code) }) {
                throw FnOsException("QA_SCOPE_GONE", businessCode = code)
            }
        }
        assertEquals(listOf(401, 403, 404, 410, 5001), denied)
    }

    @Test
    fun denialRemovesTheAlbumAndItsDisplayPhotosEvenAfterALateDirectoryResponse() = runBlocking {
        val initial = LibraryState(
            albums = listOf(album("own"), album("shared")),
            mediaByAlbum = mapOf("own" to listOf(photo("a", 2024)), "shared" to listOf(photo("b", 2015))),
        )
        val denied = mutableSetOf<String>()
        val onDenied: () -> Unit = { denied.add("shared") }
        libraryRequest<Unit>(onDenied) { throw FnOsException("断网", httpStatus = 503) }
        assertSame(initial, initial.excludingAlbums(denied))
        libraryRequest<Unit>(onDenied) { throw FnOsException("无权访问", httpStatus = 403) }
        val afterDenial = initial.excludingAlbums(denied)
        assertEquals(listOf("own"), afterDenial.albums.map { it.id })
        assertEquals(setOf("own"), afterDenial.mediaByAlbum.keys)
        val late = afterDenial.copy(albums = initial.albums, mediaByAlbum = initial.mediaByAlbum)
        assertEquals(afterDenial, late.excludingAlbums(denied))
    }

    @Test
    fun priorityYearCanFinishBeforePreviewWithoutLosingItsPhotos() = runBlocking {
        val old = photo("old", 2015)
        val recent = photo("recent", 2026)
        val partial = TimelineProgress(listOf(2026, 2015), setOf(2015), emptySet(), listOf(old))
        val selected = CompletableDeferred<Unit>()
        val merged = CompletableDeferred<Unit>()
        var state = LibraryState(timelineLoading = true)
        withTimeout(5_000) {
            loadLibraryTimeline(true, Channel(), loadPreview = {
                selected.await()
                listOf(recent, old, photo("removed", 2015), photo("unknown", 2010))
            }, load = { _, progress ->
                progress(partial)
                assertEquals(listOf(old), state.recent)
                selected.complete(Unit)
                merged.await()
                assertEquals(listOf(recent, old), state.recent)
                assertEquals(setOf(2015), state.timelineLoadedYears)
                assertTrue(state.timelineLoading)
                partial.copy(completedYears = partial.years.toSet(), items = listOf(recent, old))
            }) {
                state = it(state)
                if (recent in state.recent) merged.complete(Unit)
            }
        }
        assertFalse(state.timelineLoading)
    }

    @Test
    fun previewIsUsableWhileWaitingButAnEmptyIndexClearsIt() = runBlocking {
        val visible = CompletableDeferred<Unit>()
        var state = LibraryState(timelineLoading = true)
        withTimeout(5_000) {
            loadLibraryTimeline(true, Channel(), loadPreview = { listOf(photo("preview", 2026)) },
                load = { _, _ ->
                    visible.await()
                    TimelineProgress(emptyList(), emptySet(), emptySet(), emptyList())
                }) {
                state = it(state)
                if (state.recent.isNotEmpty()) visible.complete(Unit)
            }
        }
        assertTrue(state.recent.isEmpty())
        assertFalse(state.timelineLoading)
    }

    @Test
    fun latePreviewKeepsIndexFailureVisibleAndRetryUsesSamePreview() = runBlocking {
        val failed = CompletableDeferred<Unit>()
        val retries = Channel<Unit>(Channel.CONFLATED)
        val newest = photo("newest", 2026)
        var state = LibraryState(timelineLoading = true)
        var previewCount = 0
        withTimeout(5_000) {
            loadLibraryTimeline(true, retries, loadPreview = {
                previewCount++
                failed.await()
                listOf(newest)
            }, load = { resume, _ ->
                if (!resume) throw IOException("offline")
                assertTrue(state.timelineLoading)
                assertNull(state.timelineError)
                TimelineProgress(listOf(2026), setOf(2026), emptySet(), listOf(newest))
            }) {
                state = it(state)
                if (state.timelineError != null) {
                    failed.complete(Unit)
                    if (state.recent == listOf(newest)) retries.trySend(Unit)
                }
            }
        }
        assertEquals(1, previewCount)
        assertNull(state.timelineError)
        assertFalse(state.timelineLoading)
    }

    @Test
    fun completedTimelineCancelsHungPreviewAndRefreshSkipsPreview() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var cancelled = false
        val complete = TimelineProgress(listOf(2026), setOf(2026), emptySet(), listOf(photo("full", 2026)))
        var state = LibraryState()
        withTimeout(5_000) {
            loadLibraryTimeline(true, Channel(), loadPreview = {
                started.complete(Unit)
                try { awaitCancellation() } finally { cancelled = true }
            }, load = { _, _ -> started.await(); complete }) { state = it(state) }
            assertTrue(cancelled)
            loadLibraryTimeline(false, Channel(), loadPreview = { fail("重复请求预览"); emptyList() },
                load = { _, progress ->
                    progress(complete.copy(items = emptyList(), completedYears = emptySet()))
                    assertEquals(complete.items, state.recent)
                    complete
                }) { state = it(state) }
        }
        assertEquals(complete.items, state.recent)
    }

    @Test
    fun prioritizedYearPreservesPreviewAndNeverDuplicatesPartialMedia() {
        val old = photo("old", 2015)
        val newest = photo("a", 2026)
        val other = photo("b", 2026)
        val preview = listOf(newest, other)
        val progress = TimelineProgress(listOf(2026, 2015), setOf(2015), emptySet(), listOf(old))
        val loading = LibraryState(recent = preview).withTimeline(progress, preview, finished = false)
        assertEquals(listOf(newest, other, old), loading.recent)
        assertEquals(setOf(2015), loading.timelineLoadedYears)
        assertTrue(loading.timelineLoading)
        val failed = loading.withTimeline(
            progress.copy(failedYears = setOf(2026), items = listOf(newest, old)), preview, finished = true,
        )
        assertEquals(listOf(newest, other, old), failed.recent)
        assertEquals(setOf(2026), failed.timelineFailedYears)
        assertNotNull(failed.timelineError)
        val done = failed.withTimeline(
            progress.copy(completedYears = setOf(2026, 2015), items = listOf(other, old)), preview, finished = true,
        )
        assertEquals(listOf(other, old), done.recent)
        assertNull(done.timelineError)
        assertFalse(done.timelineLoading)
    }
}
