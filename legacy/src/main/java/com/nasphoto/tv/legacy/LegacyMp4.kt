/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.legacy

/** 只识别头部已有完整 moov 的普通多清晰度 AVC 文件。任何未知结构都保留原片。 */
internal class LegacyMp4Probe {
    companion object { const val LIMIT = 256 * 1024 }
    private var prefix: ByteArray? = ByteArray(LIMIT)
    private var read = 0
    private var box = 0

    fun feed(offset: Long, buffer: ByteArray, count: Int, fileSize: Long): LegacyMp4? {
        val bytes = prefix ?: return null
        if (offset != read.toLong() || fileSize <= 0 || count !in 1..buffer.size) return null
        val copied = minOf(count, bytes.size - read)
        buffer.copyInto(bytes, read, 0, copied)
        read += copied
        // 只有前缀未读完时才继续保留它。完成、超限或不匹配时释放。
        prefix = null
        while (box + 8 <= read) {
            val size = bytes.int(box)
            if (size !in 8..(bytes.size - box)) return null
            val end = box + size
            if (end > read) break
            val type = bytes.tag(box + 4)
            if (box == 0 && type != "ftyp") return null
            when (type) {
                "ftyp", "free", "wide", "skip" -> box = end
                "moov" -> return LegacyMp4.parse(bytes, box, end, fileSize)
                else -> return null
            }
        }
        if (read < bytes.size) prefix = bytes
        return null
    }
}

internal data class LegacyTrack(
    val width: Int, val height: Int, val typeOffset: Int, val flagsOffset: Int,
) {
    val label get() = "${width}×$height"
}

/**
 * Android MediaPlayer.selectTrack 不能切换视频轨。仅在用户明确选轨后，在回环响应里将
 * 未选视频轨标为等长的 free，并启用所选视频轨。音轨、数据偏移、文件长度和 NAS 文件不变。
 */
internal class LegacyMp4 private constructor(
    private val header: ByteArray, private val fileSize: Long, val tracks: List<LegacyTrack>,
) {
    fun select(track: LegacyTrack): Selection {
        require(track in tracks)
        val edits = mutableMapOf<Int, Byte>()
        for (choice in tracks) {
            if (choice == track) {
                edits[choice.flagsOffset] = (header[choice.flagsOffset].toInt() or 1).toByte()
            } else {
                "free".forEachIndexed { i, c -> edits[choice.typeOffset + i] = c.code.toByte() }
            }
        }
        return Selection(edits)
    }

    inner class Selection internal constructor(private val edits: Map<Int, Byte>) {
        /** 任意 Range 都以绝对偏移处理，连四字节类型名被切成两段的情况也适用。 */
        fun apply(offset: Long, buffer: ByteArray, count: Int, size: Long): Boolean {
            if (size != fileSize || offset < 0 || count !in 0..buffer.size || offset > size - count) return false
            if (offset >= header.size) return true
            val start = offset.toInt()
            for (i in 0 until minOf(count, header.size - start)) {
                if (buffer[i] != header[start + i]) return false
            }
            for ((at, value) in edits) if (at - start in 0 until count) buffer[at - start] = value
            return true
        }
    }

    companion object {
        internal fun parse(bytes: ByteArray, moov: Int, end: Int, fileSize: Long): LegacyMp4? {
            if (end >= fileSize || end !in 8..bytes.size || moov !in 0..end - 8) return null
            val tracks = mutableListOf<LegacyTrack>()
            val movie = bytes.children(moov, end) ?: return null
            if (movie.any { bytes.tag(it + 4) in listOf("mvex", "pssh") }) return null
            var duration: Int? = null
            for (box in movie.filter { bytes.tag(it + 4) == "trak" }) {
                val media = bytes.child(box, "mdia") ?: return null
                val handler = bytes.child(media, "hdlr", 20) ?: return null
                if (bytes.tag(handler + 16) != "vide") continue
                val tkhd = bytes.child(box, "tkhd", 92) ?: return null
                if (bytes[tkhd + 8].toInt() != 0) return null
                val length = bytes.int(tkhd + 28)
                if (length <= 0 || duration != null && length != duration) return null
                duration = length
                val info = bytes.child(media, "minf") ?: return null
                val table = bytes.child(info, "stbl") ?: return null
                val desc = bytes.child(table, "stsd", 102) ?: return null
                if (bytes.int(desc + 12) != 1 || bytes.int(desc + 16) != bytes.int(desc) - 16 ||
                    bytes.tag(desc + 20) != "avc1") return null
                val width = bytes.short(desc + 48)
                val height = bytes.short(desc + 50)
                if (width == 0 || height == 0 || tracks.any { it.width == width && it.height == height }) return null
                tracks += LegacyTrack(width, height, box + 4, tkhd + 11)
                if (tracks.size > 8) return null
            }
            if (tracks.size < 2) return null
            return LegacyMp4(bytes.copyOf(end), fileSize, tracks.sortedBy { it.width.toLong() * it.height })
        }
    }
}

private fun ByteArray.int(at: Int) = (short(at) shl 16) or short(at + 2)
private fun ByteArray.short(at: Int) = ((this[at].toInt() and 255) shl 8) or (this[at + 1].toInt() and 255)
private fun ByteArray.tag(at: Int) = String(this, at, 4, Charsets.US_ASCII)

private fun ByteArray.children(parent: Int, end: Int): List<Int>? {
    val boxes = mutableListOf<Int>()
    var at = parent + 8
    while (at < end) {
        if (end - at < 8 || boxes.size >= 128) return null
        val size = int(at)
        if (size !in 8..(end - at)) return null
        boxes += at
        at += size
    }
    return boxes
}

private fun ByteArray.child(parent: Int, name: String, minSize: Int = 8): Int? =
    children(parent, parent + int(parent))?.singleOrNull { tag(it + 4) == name }?.takeIf { int(it) >= minSize }
