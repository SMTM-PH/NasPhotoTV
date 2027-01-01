/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.legacy

internal enum class LegacyVideoField(val label: String) {
    POSITION("播放进度"), SPEED("播放倍速"), QUALITY("清晰度"),
}

internal data class LegacyVideoAdjustments(
    val resume: Boolean,
    val position: Int,
    val duration: Int,
    val canChangeSpeed: Boolean,
    val speed: Float,
    val size: String,
    val tracks: List<LegacyTrack>,
    val track: LegacyTrack?,
    val target: Int? = null,
    val field: LegacyVideoField = LegacyVideoField.POSITION,
) {
    fun move(step: Int): LegacyVideoAdjustments {
        val fields = LegacyVideoField.entries
        return copy(field = fields[(field.ordinal + step).coerceIn(fields.indices)])
    }

    fun adjust(step: Int): LegacyVideoAdjustments = when (field) {
        LegacyVideoField.POSITION -> if (duration <= 0) this else {
            val delta = (duration + 19L) / 20
            copy(target = ((target ?: position) + step * delta).coerceIn(0L, duration.toLong()).toInt())
        }
        LegacyVideoField.SPEED -> if (!canChangeSpeed) this else {
            val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
            copy(speed = speeds[(speeds.indexOf(speed) + step).coerceIn(speeds.indices)])
        }
        LegacyVideoField.QUALITY -> if (track == null || tracks.size < 2) this else {
            copy(track = tracks[(tracks.indexOf(track) + step).coerceIn(tracks.indices)])
        }
    }

    fun value(row: LegacyVideoField): String = when (row) {
        LegacyVideoField.POSITION -> if (duration <= 0) "当前视频无法定位" else {
            val time = target ?: position
            "${100L * time / duration}%   ${legacyTime(time)} / ${legacyTime(duration)}"
        }
        LegacyVideoField.SPEED -> if (canChangeSpeed) speed.legacyRate else "1× · 系统不支持调速"
        LegacyVideoField.QUALITY -> track?.label ?: if (size.isEmpty()) "仅原片" else "仅原片 · $size"
    }
}

internal val Float.legacyRate get() = toString().removeSuffix(".0") + "×"

internal fun legacyTime(ms: Int): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
