/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.video

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import com.nasphoto.tv.data.model.VideoOutput

internal enum class VideoSetting(val label: String) {
    POSITION("播放进度"), SPEED("播放倍速"), QUALITY("清晰度"), OUTPUT("画面输出"),
}

// SurfaceView 不跟随父级的旋转。手动旋转和兼容输出都走 TextureView。
internal fun VideoOutput.usesTexture(degrees: Int) = this == VideoOutput.COMPATIBLE || degrees != 0

internal fun VideoOutput.alternate() =
    if (this == VideoOutput.COMPATIBLE) VideoOutput.STANDARD else VideoOutput.COMPATIBLE

/** 从上一条视频切过来时使用默认值。只有同一条视频切输出时才带回播放状态。 */
internal data class VideoStart(
    val output: VideoOutput = VideoOutput.STANDARD,
    val positionMs: Long = 0L,
    val play: Boolean = true,
    val quality: Resolution? = null,
)

internal data class Resolution(val width: Int, val height: Int) {
    val label get() = "${width}×$height"
}

private val playbackSpeeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
internal val Float.speedLabel get() = toString().removeSuffix(".0") + "×"

/** 预览调整值，确认之前不向 NAS 发起跳转，也不切换解码轨道。 */
internal data class PlaybackAdjustments(
    val resume: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val canSetSpeed: Boolean,
    val resolutions: List<Resolution>,
    val speed: Float = 1f,
    val quality: Resolution? = null,
    val targetMs: Long? = null,
    val focus: VideoSetting = VideoSetting.POSITION,
    val output: VideoOutput = VideoOutput.STANDARD,
) {
    val canSeek get() = durationMs > 0L
    val canSelectQuality get() = resolutions.size > 1

    fun restartForOutput(previous: VideoOutput): VideoStart? {
        if (output == previous) return null
        return VideoStart(
            output = output,
            positionMs = if (canSeek) (targetMs ?: positionMs).coerceIn(0L, durationMs) else 0L,
            play = resume,
            quality = quality.takeIf { canSelectQuality && it in resolutions },
        )
    }

    fun refresh(duration: Long, allowSpeed: Boolean, choices: List<Resolution>) = copy(
        durationMs = duration,
        canSetSpeed = allowSpeed,
        resolutions = choices,
        quality = quality?.takeIf { choices.size > 1 && it in choices },
        targetMs = targetMs?.takeIf { duration > 0 }?.coerceAtMost(duration),
    )

    fun move(direction: Int): PlaybackAdjustments {
        val fields = VideoSetting.entries
        return copy(focus = fields[(focus.ordinal + direction).coerceIn(fields.indices)])
    }

    fun adjust(direction: Int): PlaybackAdjustments = when (focus) {
        VideoSetting.POSITION -> if (!canSeek) this else {
            // 20 次可走完全片，短片也保留毫秒精度。
            val step = (durationMs + 19L) / 20
            copy(targetMs = ((targetMs ?: positionMs) + step * direction).coerceIn(0L, durationMs))
        }
        VideoSetting.SPEED -> if (!canSetSpeed) this else {
            val index = (playbackSpeeds.indexOf(speed) + direction).coerceIn(playbackSpeeds.indices)
            copy(speed = playbackSpeeds[index])
        }
        VideoSetting.QUALITY -> if (!canSelectQuality) this else {
            // -1 对应自动选择，保留系统对尺寸和设备能力的判断。
            val current = quality?.let(resolutions::indexOf) ?: -1
            val index = (current + direction).coerceIn(-1, resolutions.lastIndex)
            copy(quality = resolutions.getOrNull(index))
        }
        VideoSetting.OUTPUT -> copy(output = if (direction > 0) VideoOutput.COMPATIBLE else VideoOutput.STANDARD)
    }
}

internal fun playbackResolution(width: Int, height: Int, rotation: Int, roles: Int): Resolution? {
    if (roles and (C.ROLE_FLAG_TRICK_PLAY or C.ROLE_FLAG_AUXILIARY) != 0) return null
    val (w, h) = displayVideoSize(width, height, rotation) ?: return null
    return Resolution(w, h)
}

/** 飞牛一般只返回一个视频地址。只列出当前资源内本机能播放的实际分辨率。 */
private fun Player.videoTracks(): Map<Resolution, TrackSelectionOverride> {
    if (!isCommandAvailable(Player.COMMAND_GET_TRACKS)) return emptyMap()
    val tracks = linkedMapOf<Resolution, TrackSelectionOverride>()
    for (group in currentTracks.groups) {
        if (group.type != C.TRACK_TYPE_VIDEO) continue
        for (i in 0 until group.length) {
            if (!group.isTrackSupported(i)) continue
            val format = group.getTrackFormat(i)
            val size = playbackResolution(format.width, format.height, format.rotationDegrees, format.roleFlags) ?: continue
            if (size !in tracks) tracks[size] = TrackSelectionOverride(group.mediaTrackGroup, i)
        }
    }
    return tracks
}

/** 允许在缓冲时打开。待时长和轨道就绪再启用对应的选项，保留尚未提交的修改。 */
internal fun Player.adjustments(previous: PlaybackAdjustments? = null): PlaybackAdjustments {
    val tracks = videoTracks()
    val choices = if (isCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS)) {
        tracks.keys.sortedBy { it.width.toLong() * it.height }
    } else emptyList()
    val duration = if (isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) this.duration.coerceAtLeast(0L) else 0L
    val allowSpeed = isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)
    if (previous != null) return previous.refresh(duration, allowSpeed, choices)
    return PlaybackAdjustments(
        resume = playWhenReady && playbackState != Player.STATE_ENDED,
        positionMs = currentPosition.coerceAtLeast(0L),
        durationMs = duration,
        canSetSpeed = allowSpeed,
        resolutions = choices,
        speed = playbackParameters.speed,
        quality = if (choices.size > 1) {
            tracks.entries.find { it.value in trackSelectionParameters.overrides.values }?.key
        } else null,
    )
}

internal fun Player.selectResolution(size: Resolution?) {
    if (!isCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS)) return
    val override = size?.let { videoTracks()[it] }
    val selection = trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO)
    if (override != null) selection.setOverrideForType(override)
    trackSelectionParameters = selection.build()
}
