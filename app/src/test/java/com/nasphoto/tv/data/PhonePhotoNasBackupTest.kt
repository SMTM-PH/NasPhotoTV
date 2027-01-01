/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data

import com.nasphoto.tv.data.fn.FnOsPhotoImportUncertain
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhonePhotoNasBackupTest {
    @get:Rule val files = TemporaryFolder()

    private fun photo(name: String) = files.newFile("$name.jpg").apply { writeText("sample") }

    private fun queue(vararg photos: File) = PhonePhotoNasBackup("qa") { photos.filter(File::isFile) }

    private suspend fun PhonePhotoNasBackup.awaitState(expected: PhoneNasBackupState) {
        withTimeout(5_000) { state.first { it == expected } }
    }

    @Test
    fun retryBeforeImportSendsFileAgainButLostNoticeOnlyVerifies() = runBlocking {
        val photo = photo("test")
        val backup = queue(photo)
        var sent = 0
        var verified = 0
        val firstCheck = CompletableDeferred<Unit>()
        val worker = launch {
            backup.run(checkImported = {
                firstCheck.complete(Unit)
                ++verified == 2
            }) { _, submit ->
                if (++sent == 1) throw IOException("原图传输中断")
                submit()
                throw FnOsPhotoImportUncertain()
            }
        }
        try {
            backup.awaitState(PhoneNasBackupState(pendingCount = 1, retryRequired = true))
            assertFalse(PhonePhotoFiles.nasImportMarker(photo).exists())
            backup.requestSave()
            val pending = PhoneNasBackupState(pendingCount = 1, verificationCount = 1)
            backup.awaitState(pending)
            assertTrue(PhonePhotoFiles.nasImportMarker(photo).isFile)
            backup.requestSave()
            withTimeout(5_000) { firstCheck.await() }
            backup.requestSave()
            backup.awaitState(PhoneNasBackupState(savedCount = 1))
            assertEquals(2, sent)
            assertEquals(2, verified)
            assertTrue(PhonePhotoFiles.nasReceipt(photo).isFile)
            assertFalse(PhonePhotoFiles.nasImportMarker(photo).exists())
        } finally {
            worker.cancelAndJoin()
        }
    }

    @Test
    fun cancellationAfterNoticeSurvivesQueueRecreation() = runBlocking {
        val photo = photo("switched")
        val started = CompletableDeferred<Unit>()
        val first = launch {
            queue(photo).run(checkImported = { error("no existing marker") }) { _, submit ->
                submit()
                started.complete(Unit)
                awaitCancellation()
            }
        }
        try {
            withTimeout(5_000) { started.await() }
        } finally {
            first.cancelAndJoin()
        }
        val restored = queue(photo)
        val second = launch {
            restored.run(checkImported = { it == photo }) { _, _ -> error("duplicate upload") }
        }
        try {
            restored.awaitState(PhoneNasBackupState(savedCount = 1))
            assertTrue(PhonePhotoFiles.nasReceipt(photo).isFile)
        } finally {
            second.cancelAndJoin()
        }
    }

    @Test
    fun singleRejectedImageDoesNotBlockLaterPhotos() = runBlocking {
        val first = photo("rejected")
        val second = photo("valid")
        val backup = queue(first, second)
        val worker = launch {
            backup.run(checkImported = { false }) { file, submit ->
                submit()
                if (file == first) throw FnOsPhotoRejected()
            }
        }
        try {
            backup.awaitState(PhoneNasBackupState(savedCount = 1, pendingCount = 1, retryRequired = true))
            assertFalse(PhonePhotoFiles.nasImportMarker(first).exists())
            assertFalse(PhonePhotoFiles.nasReceipt(first).exists())
            assertTrue(PhonePhotoFiles.nasReceipt(second).isFile)
        } finally {
            worker.cancelAndJoin()
        }
    }

    @Test
    fun overlappingWorkersCannotSubmitAnImportTwice() {
        val photo = photo("pending")
        PhonePhotoFiles.beginNasImport(photo)
        assertThrows(IOException::class.java) { PhonePhotoFiles.beginNasImport(photo) }
        assertTrue(PhonePhotoFiles.nasImportMarker(photo).isFile)
        PhonePhotoFiles.completeNasImport(photo)
        assertThrows(IOException::class.java) { PhonePhotoFiles.beginNasImport(photo) }
        assertTrue(PhonePhotoFiles.nasReceipt(photo).isFile)
    }

    @Test
    fun clearOnlyDeletesConfirmedPhotosAndReceiptsOfThatOwner() {
        val local = photo("local")
        files.newFolder("A")
        val b = files.newFolder("B")
        val other = photo("A/same")
        val pending = photo("A/pending")
        val confirmed = photo("B/same")
        val late = photo("B/late")
        PhonePhotoFiles.completeNasImport(other)
        PhonePhotoFiles.beginNasImport(pending)
        PhonePhotoFiles.completeNasImport(confirmed)
        PhonePhotoFiles.clear(b, listOf(local, other, pending, confirmed))
        PhonePhotoFiles.completeNasImport(confirmed)
        assertFalse(confirmed.exists())
        assertFalse(PhonePhotoFiles.nasReceipt(confirmed).exists())
        assertTrue(PhonePhotoFiles.nasReceipt(other).isFile)
        assertTrue(PhonePhotoFiles.nasImportMarker(pending).isFile)
        assertTrue(listOf(local, other, pending, late).all(File::isFile))
    }

    @Test
    fun clearRefreshesCountBeforeLateNetworkResponse() = runBlocking {
        val photo = photo("inflight")
        val backup = queue(photo)
        val started = CompletableDeferred<Unit>()
        val worker = launch {
            backup.run(checkImported = { false }) { _, submit ->
                submit()
                started.complete(Unit)
                awaitCancellation()
            }
        }
        try {
            withTimeout(5_000) { started.await() }
            assertTrue(backup.state.value.saving)
            PhonePhotoFiles.clear(files.root, listOf(photo))
            backup.photosChanged()
            assertEquals(PhoneNasBackupState(), backup.state.value)
            assertFalse(PhonePhotoFiles.nasImportMarker(photo).exists())
            assertThrows(IOException::class.java) { PhonePhotoFiles.beginNasImport(photo) }
        } finally {
            worker.cancelAndJoin()
        }
        Unit
    }
}
