/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.video

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException

/** 即使在同一位置重试同一输出，也要建立新播放器。仅保留已经应用的参数。 */
internal class PlaybackAttempt(val start: VideoStart) {
    var quality = start.quality
    var wasReady = false

    // 按主页键、打开调节面板都要暂停播放器，只有用户选择暂停才改变播放意图。
    var requestedPlay = start.play
    var foreground = false

    fun canPlay(editing: Boolean, failed: Boolean) = foreground && requestedPlay && !editing && !failed

    fun retryState(positionMs: Long, draft: PlaybackAdjustments?): VideoStart {
        // 新输出还在准备时可能先报错，此时播放器会暂时返回 0。已经起播后允许用户退回开头。
        val position = if (positionMs <= 0 && !wasReady) start.positionMs else positionMs.coerceAtLeast(0L)
        return start.copy(positionMs = position, play = draft?.resume ?: requestedPlay, quality = quality)
    }
}

internal data class PlaybackFailure(
    val reason: String,
    val retry: VideoStart,
    val canSwitchOutput: Boolean,
)

internal fun PlaybackException.toFailure(
    retry: VideoStart,
    assessment: VideoCapabilityProbe.Assessment,
): PlaybackFailure {
    val mime = (this as? ExoPlaybackException)?.rendererFormat?.sampleMimeType
    val audio = mime?.startsWith("audio/") == true
    val status = generateSequence(cause) { it.cause }.take(8)
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
    return playbackFailure(errorCode, status, audio, retry, assessment)
}

/** 只显示按错误码生成的文案，不向电视输出请求地址、服务端响应正文或原始异常。 */
internal fun playbackFailure(
    code: Int,
    httpStatus: Int?,
    audio: Boolean,
    retry: VideoStart,
    assessment: VideoCapabilityProbe.Assessment,
): PlaybackFailure {
    val fallback = when (code) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> when (httpStatus) {
            401 -> "登录状态已失效，请重新连接 NAS"
            403 -> "NAS 拒绝访问，请检查视频权限"
            404, 410 -> "NAS 上没有找到这个视频文件"
            429 -> "请求过于频繁，请稍后重试"
            in 500..599 -> "NAS 服务暂时不可用，请稍后重试"
            else -> "NAS 未能提供视频，请检查连接和权限"
        }
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "没有找到这个视频文件"
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "没有权限读取视频"
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> "无法连接 NAS，请检查网络"
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "连接 NAS 超时，请稍后重试"
        PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE -> "NAS 返回的内容无法作为视频播放"
        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE -> "视频位置已失效，请从头重试"
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> "读取视频数据失败，请检查连接"
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "无法读取视频格式，请检查文件是否完整"
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED -> if (audio) "音轨解码失败" else "视频解码失败，可尝试切换画面输出"
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
            if (audio) "这台电视不支持该音轨格式" else "这台电视不支持该视频格式"
        PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED -> "系统已收回解码资源，请重试"
        PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSOR_INIT_FAILED,
        PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED -> "视频画面处理失败，可尝试切换画面输出"
        else -> "播放中断，请重试"
    }
    val reason = if (audio) fallback else VideoCapabilityProbe.describeFailure(code, fallback, assessment)
    val detail = if (code == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS && httpStatus != null) {
        "HTTP $httpStatus"
    } else "错误码 $code"
    return PlaybackFailure(
        reason = "$reason（$detail）",
        retry = if (code == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) retry.copy(positionMs = 0) else retry,
        canSwitchOutput = !audio && VideoCapabilityProbe.canTryAlternateOutput(code),
    )
}
