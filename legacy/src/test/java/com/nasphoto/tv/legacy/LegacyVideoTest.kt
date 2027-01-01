/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.legacy

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyVideoTest {
    private val initial = LegacyVideoAdjustments(
        resume = false, position = 5000, duration = 30_000, canChangeSpeed = false,
        speed = 1f, size = "1280×720", tracks = emptyList(), track = null,
    )

    @Test
    fun draftKeepsPauseAndRejectsUnavailableOptions() {
        val progress = initial.adjust(1)
        assertEquals(6500, progress.target)
        assertFalse(progress.resume)
        assertNull(initial.target)
        val speed = progress.move(1)
        assertEquals(speed, speed.adjust(1))
        val quality = speed.move(1)
        assertEquals(quality, quality.adjust(-1))
        assertEquals("仅原片 · 1280×720", quality.value(quality.field))
        assertEquals(quality, quality.move(1))
        val live = initial.copy(duration = -1)
        assertEquals(live, live.adjust(1))
    }

    @Test
    fun progressClampsAtBothEndsWithoutOverflow() {
        assertEquals(0, initial.copy(position = 100).adjust(-1).target)
        val long = initial.copy(duration = Int.MAX_VALUE, position = Int.MAX_VALUE - 1)
        assertEquals(Int.MAX_VALUE, long.adjust(1).target)
        assertEquals(1, initial.copy(duration = 1, position = 0).adjust(1).target)
    }

    @Test
    fun realTrackSelectionAndSpeedDoNotMoveThePlayhead() {
        val tracks = requireNotNull(parse(sample)).tracks
        val edits = initial.copy(canChangeSpeed = true, tracks = tracks, track = tracks.last())
            .move(1).adjust(1).move(1).adjust(-1)
        assertEquals("640×360", edits.track?.label)
        assertEquals("1.25×", edits.speed.legacyRate)
        assertNull(edits.target)
        assertEquals(initial.position, edits.position)
        assertFalse(edits.resume)
    }

    @Test
    fun splitRequestsOnlyChangeUnwantedVideoBoxAndSelectedTrackFlag() {
        val probe = LegacyMp4Probe()
        var movie: LegacyMp4? = null
        for (i in sample.indices) {
            movie = probe.feed(i.toLong(), byteArrayOf(sample[i]), 1, sample.size.toLong())
            if (movie != null) break
        }
        val tracks = requireNotNull(movie).tracks
        assertEquals(listOf("640×360", "1280×720"), tracks.map { it.label })
        val selection = movie.select(tracks.first())
        val patched = ByteArray(sample.size)
        for (i in sample.indices.reversed()) {
            val chunk = byteArrayOf(sample[i])
            assertTrue(selection.apply(i.toLong(), chunk, 1, sample.size.toLong()))
            patched[i] = chunk.single()
        }
        val expected = sample.clone()
        "free".toByteArray().copyInto(expected, ftyp.size + 8 + 4)
        expected[ftyp.size + 8 + hd.size + audio.size + 8 + 11] = 3
        assertArrayEquals(expected, patched)
        assertNotNull(parse(sample))
    }

    @Test
    fun staleOrOutOfBoundsInputIsNeverPatched() {
        val movie = requireNotNull(parse(sample))
        val selection = movie.select(movie.tracks.first())
        val size = sample.size.toLong()
        val changed = sample.clone().apply { this[4] = 0 }
        val original = changed.clone()
        assertFalse(selection.apply(0, changed, changed.size, size))
        assertFalse(selection.apply(0, changed, changed.size, size - 1))
        assertFalse(selection.apply(Long.MAX_VALUE, changed, 1, size))
        assertFalse(selection.apply(-1L, changed, 1, size))
        assertArrayEquals(original, changed)
    }

    @Test
    fun singleTrackAmbiguousFragmentedOrInvalidMoviesKeepOriginalVideo() {
        assertNull(parse(ftyp + box("moov", hd + audio) + payload))
        assertNull(parse(ftyp + box("moov", hd + hd) + payload))
        assertNull(parse(ftyp + box("moov", hd + sd + box("mvex")) + payload))
        assertNull(parse(ftyp + box("moov", hd + video(640, 360, duration = 1)) + payload))
        assertNull(parse(ftyp + box("moov", hd + video(640, 360, codec = "encv")) + payload))
        assertNull(parse(sample.copyOf(64)))
        assertNull(parse(ftyp + box("moov", ByteArray(LegacyMp4Probe.LIMIT)) + payload))
        for (size in listOf(-1, 0, 1, 7, Int.MAX_VALUE)) {
            val broken = sample.clone()
            ByteBuffer.wrap(broken).putInt(ftyp.size + 8, size)
            assertNull(parse(broken))
        }
    }

    private fun box(type: String, data: ByteArray = byteArrayOf()) =
        ByteBuffer.allocate(data.size + 8).putInt(data.size + 8).put(type.toByteArray()).put(data).array()

    private fun handler(type: String) = box("hdlr", ByteArray(8) + type.toByteArray())

    private fun video(w: Int, h: Int, duration: Int = 30_000, codec: String = "avc1"): ByteArray {
        val tkhd = box("tkhd", ByteBuffer.allocate(84).putInt(2).putInt(20, duration).array())
        val desc = box(codec, ByteBuffer.allocate(78).putShort(24, w.toShort()).putShort(26, h.toShort()).array())
        val stsd = box("stsd", ByteBuffer.allocate(8).putInt(4, 1).array() + desc)
        return box("trak", tkhd + box("mdia", handler("vide") + box("minf", box("stbl", stsd))))
    }

    private val hd = video(1280, 720)
    private val sd = video(640, 360)
    private val audio = box("trak", box("mdia", handler("soun")))
    private val ftyp = box("ftyp", "isom".toByteArray())
    private val payload = box("mdat", byteArrayOf(1, 2, 3))
    private val sample = ftyp + box("moov", hd + audio + sd) + payload
    private fun parse(bytes: ByteArray) = LegacyMp4Probe().feed(0, bytes, bytes.size, bytes.size.toLong())
}
