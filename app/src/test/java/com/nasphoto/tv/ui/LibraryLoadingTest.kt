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
