/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data

import com.nasphoto.tv.data.fn.FnOsException
import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FnOsAlbumsTest {
    @Test
    fun personalAndSharedReachAlbum301DespiteShortPagesAndMissingCounts() = runBlocking<Unit> {
        val offsets = mutableMapOf<String, MutableList<Int>>()
        val albums = albums { path, offset ->
            offsets.getOrPut(path) { mutableListOf() }.add(offset)
            // 第 301 本同时出现在我的相册和分享给我中。
            val first = if (path == OWN) 1 else 301
            albumPage((offset until minOf(301, offset + 50)).map { first + it })
        }
        val own = albums.loadAlbums(AlbumSource.OWN)
        val shared = albums.loadAlbums(AlbumSource.SHARED)
        assertEquals(301, own.size)
        assertEquals(301, shared.size)
        assertEquals("301", own.last().id)
        assertEquals("601", shared.last().id)
        assertEquals(601, (own + shared).distinctBy { it.id }.size)
        val expected = listOf(0, 50, 100, 150, 200, 250, 300, 301)
        assertEquals(expected, offsets[OWN])
        assertEquals(expected, offsets[SHARED])
    }

    @Test
    fun sharedRetryContinuesAtFailedPageWhileOwnRemainsAvailable() = runBlocking<Unit> {
        val error = IOException("offline")
        val offsets = mutableListOf<Int>()
        var offline = true
        val albums = albums { path, offset ->
            if (path == OWN) return@albums albumPage(listOf(10)).put("total", 1)
            offsets += offset
            when (offset) {
                0 -> albumPage(listOf(1, 2)).put("total", 4)
                2 -> if (offline) throw error else albumPage(listOf(2, 3))
                4 -> albumPage(listOf(4))
                else -> error("offset $offset")
            }
        }
        var visible = emptyList<String>()
        assertSame(error, failure {
            albums.loadAlbums(AlbumSource.SHARED) { items -> visible = items.map { it.id } }
        })
        assertEquals(listOf("1", "2"), visible)
        assertEquals("10", albums.loadAlbums(AlbumSource.OWN).single().id)
        offline = false
        val resumed = albums.loadAlbums(AlbumSource.SHARED, resume = true)
        assertEquals(listOf("1", "2", "3", "4"), resumed.map { it.id })
        assertEquals(listOf(0, 2, 2, 4), offsets)
    }

    @Test
    fun missingMediaTotalUsesAlbumCountToDetectAnEarlyEmptyPage() = runBlocking<Unit> {
        var fixed = false
        val albums = albums { path, offset ->
            if (path == OWN) {
                val row = JSONObject().put("albumId", 1).put("photoCount", 2)
                JSONObject().put("list", JSONArray().put(row)).put("total", 1)
            } else when {
                offset == 0 -> mediaPage(listOf(1))
                offset == 1 && fixed -> mediaPage(listOf(2))
                else -> mediaPage(emptyList())
            }
        }
        albums.loadAlbums(AlbumSource.OWN)
        assertTrue(failure { albums.loadMedia("1", fresh = true) } is IllegalStateException)
        assertNull(albums.findMedia("1"))
        fixed = true
        val items = albums.loadMedia("1", fresh = false, resume = true)
        assertEquals(listOf("1", "2"), items.map { it.id })
        assertSame(items, albums.loadMedia("1", fresh = false, resume = true))
    }

    @Test
    fun partialDirectoryStillGuardsAgainstTruncatedAlbums() = runBlocking<Unit> {
        for (reported in listOf(null, 1)) {
            var fixed = false
            val albums = albums { path, offset ->
                when {
                    path == SHARED && offset == 0 -> {
                        val row = JSONObject().put("albumId", 1).put("photoCount", 2)
                        JSONObject().put("list", JSONArray().put(row)).put("total", 3)
                    }
                    path == SHARED -> throw IOException("offline")
                    fixed -> mediaPage(listOf(1, 2)).put("total", 2)
                    offset == 0 -> mediaPage(listOf(1)).put("total", reported)
                    else -> mediaPage(emptyList())
                }
            }
            var published = false
            assertTrue(failure {
                albums.loadAlbums(AlbumSource.SHARED) { published = it.single().itemCount == 2 }
            } is IOException)
            assertTrue(published)
            assertTrue(failure { albums.loadMedia("1", true) } is IllegalStateException)
            assertNull(albums.findMedia("1"))
            fixed = true
            assertEquals(2, albums.loadMedia("1", false).size)
        }
    }

    @Test
    fun longAlbumContinuesToItem20001AndOnlyThenCachesTheCompleteResult() = runBlocking<Unit> {
        var pages = 0
        val albums = albums { path, offset ->
            assertEquals(MEDIA, path)
            pages++
            mediaPage((offset until minOf(20_001, offset + 500)).map { it + 1 }).put("total", "20001")
        }
        val progress = mutableListOf<Int>()
        val items = albums.loadMedia("9", fresh = false) {
            progress += it.size
            if (it.size < 20_001) assertNull(albums.findMedia("1"))
        }
        assertEquals(20_001, items.size)
        assertEquals("20001", items.last().id)
        assertEquals("9", items.last().albumId)
        assertEquals(500, progress.first())
        assertEquals(20_001, progress.last())
        assertSame(items, albums.loadMedia("9", fresh = false))
        assertEquals(41, pages)
    }

    @Test
    fun repeatedAndPrematureEmptyPagesFailWithoutCommittingPhotosAndCanResume() = runBlocking<Unit> {
        for (brokenPage in listOf(mediaPage(listOf(1, 2)), mediaPage(emptyList()))) {
            var broken = true
            val offsets = mutableListOf<Int>()
            val albums = albums { _, offset ->
                offsets += offset
                when {
                    offset == 0 -> mediaPage(listOf(1, 2)).put("total", 4)
                    broken -> brokenPage
                    offset == 2 -> mediaPage(listOf(2, 3))
                    offset == 4 -> mediaPage(listOf(4))
                    else -> error("offset $offset")
                }
            }
            assertTrue(failure { albums.loadMedia("10", fresh = true) } is IllegalStateException)
            assertNull(albums.findMedia("1"))
            assertEquals(listOf(0, 2), offsets)
            broken = false
            val complete = albums.loadMedia("10", fresh = true, resume = true)
            assertEquals(listOf("1", "2", "3", "4"), complete.map { it.id })
            assertEquals(listOf(0, 2, 2, 4), offsets)
        }
    }

    @Test
    fun interruptedAlbumOnlyUsesItsCheckpointForExplicitRetry() = runBlocking<Unit> {
        var valid = false
        val offsets = mutableListOf<Int>()
        val albums = albums { _, offset ->
            offsets += offset
            if (valid) mediaPage(listOf(5)).put("total", 1)
            else if (offset == 0) mediaPage(listOf(1))
            else throw IOException("offline")
        }
        assertTrue(failure { albums.loadMedia("1", fresh = false) } is IOException)
        assertNull(albums.findMedia("1"))
        valid = true
        assertEquals("5", albums.loadMedia("1", fresh = false).single().id)
        assertEquals(listOf(0, 1, 0), offsets)
    }

    @Test
    fun accessChangesClearDisplayedItemsAndDropPreviousCheckpoints() = runBlocking<Unit> {
        var revoked = false
        val offsets = mutableListOf<Int>()
        val albums = albums { _, offset ->
            offsets += offset
            if (revoked) throw FnOsException("拒绝访问", httpStatus = 403)
            if (offset == 0) mediaPage(listOf(1)) else throw IOException("offline")
        }
        val visible = mutableListOf<Int>()
        assertTrue(failure { albums.loadMedia("1", true) { visible += it.size } } is IOException)
        revoked = true
        assertTrue(failure { albums.loadMedia("1", true, resume = true) { visible += it.size } } is FnOsException)
        assertEquals(listOf(1, 0), visible)
        assertTrue(failure { albums.loadMedia("1", true, resume = true) } is FnOsException)
        assertEquals(listOf(0, 1, 1, 0), offsets)
    }

    @Test
    fun invalidatingDuringARefreshSuppressesLateProgressAndCacheWrites() = runBlocking<Unit> {
        val firstRequested = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        var first = true
        val albums = albums { _, _ ->
            if (first) {
                first = false
                firstRequested.complete(Unit)
                releaseFirst.await()
                mediaPage(listOf(1)).put("total", 1)
            } else mediaPage(listOf(2)).put("total", 1)
        }
        val late = async {
            failure { albums.loadMedia("1", true) { throw AssertionError("stale progress") } }
        }
        firstRequested.await()
        albums.invalidateMedia()
        assertEquals("2", albums.loadMedia("1", false).single().id)
        releaseFirst.complete(Unit)
        assertTrue(late.await() is IllegalStateException)
        assertNull(albums.findMedia("1"))
        assertEquals("2", albums.findMedia("2")?.id)
    }

    @Test
    fun invalidPagesAreNotEmptyAndCancellationIsNotSwallowed() = runBlocking<Unit> {
        val canceled = CancellationException("switched")
        assertSame(canceled, failure { albums { _, _ -> throw canceled }.loadAlbums(AlbumSource.OWN) })
        val broken = albums { _, _ -> JSONObject() }
        assertTrue(failure { broken.loadMedia("42", true) } is IllegalStateException)
        val empty = albums { _, _ -> JSONObject().put("total", 0) }
        assertTrue(empty.loadAlbums(AlbumSource.SHARED).isEmpty())
    }

    @Test
    fun unboundedUnknownTotalStopsWithoutPretendingToFinishAndCanContinue() = runBlocking<Unit> {
        var exhausted = false
        var requests = 0
        val albums = albums { _, offset ->
            check(++requests < 10_000) { "pagination did not stop" }
            if (exhausted) mediaPage(emptyList()) else mediaPage(listOf(offset + 1))
        }
        assertTrue(failure { albums.loadMedia("42", true) } is IllegalStateException)
        val batch = requests
        assertTrue(batch in 2..9_998)
        assertNull(albums.findMedia("1"))
        exhausted = true
        val resumed = albums.loadMedia("42", fresh = true, resume = true)
        assertEquals(batch + 1, requests)
        assertEquals(batch, resumed.size)
        assertEquals(batch.toString(), resumed.last().id)
    }

    private fun albums(get: suspend (String, Int) -> JSONObject) = FnOsAlbums(
        getJson = { path, params -> get(path, params.toMap().getValue("offset").toInt()) },
        parseMedia = { json ->
            val id = json.getString("id")
            MediaItem(id = id, title = id, type = MediaType.PHOTO, url = "")
        },
        absolute = { it },
    )

    private fun albumPage(ids: List<Int>) =
        JSONObject().put("list", JSONArray(ids.map { JSONObject().put("albumId", it) }))

    private fun mediaPage(ids: List<Int>) =
        JSONObject().put("list", JSONArray(ids.map { JSONObject().put("id", it.toString()) }))

    private suspend fun failure(block: suspend () -> Unit): Exception {
        try {
            block()
        } catch (error: Exception) {
            return error
        }
        throw AssertionError("Expected failure")
    }

    private companion object {
        const val OWN = "/p/api/v1/album/list"
        const val SHARED = "/p/api/v1/album_grant/list_to_me"
        const val MEDIA = "/p/api/v1/album/photos"
    }
}
