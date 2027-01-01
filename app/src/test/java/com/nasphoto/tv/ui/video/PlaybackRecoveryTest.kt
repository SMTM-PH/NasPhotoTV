/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.video

import androidx.media3.common.PlaybackException
import com.nasphoto.tv.data.model.VideoOutput
import org.junit.Assert.*
import org.junit.Test

class PlaybackRecoveryTest {
    private val risky = VideoCapabilityProbe.Assessment(true, "4K 风险")
    private val hd = Resolution(1280, 720)
    private val start = VideoStart(VideoOutput.COMPATIBLE, 12_000, play = false, quality = hd)

    @Test
    fun retryUsesOnlyConfirmedStateAndRestoresThePauseBeforeEditing() {
        val draft = PlaybackAdjustments(
            resume = false, positionMs = 28_000, durationMs = 60_000, canSetSpeed = true,
            resolutions = listOf(hd, Resolution(640, 360)), quality = Resolution(640, 360), targetMs = 50_000,
        )
        val attempt = PlaybackAttempt(start)
        assertEquals(start, attempt.retryState(0, draft))
        attempt.wasReady = true
        assertEquals(start.copy(positionMs = 28_000), attempt.retryState(28_000, draft))
        assertEquals(start.copy(positionMs = 0, play = true), attempt.retryState(0, draft.copy(resume = true)))
        attempt.quality = null
        attempt.requestedPlay = true
        assertEquals(VideoStart(VideoOutput.COMPATIBLE, 100), attempt.retryState(100, null))
    }

    @Test
    fun homeAndReturnRespectTheUserAndDoNotCommitAnEditOrRetryAnError() {
        val attempt = PlaybackAttempt(VideoStart())
        assertFalse(attempt.canPlay(editing = false, failed = false))
        attempt.foreground = true
        assertTrue(attempt.canPlay(editing = false, failed = false))
        attempt.foreground = false
        assertFalse(attempt.canPlay(editing = false, failed = false))
        assertTrue(attempt.retryState(5000, null).play)
        attempt.foreground = true
        assertFalse(attempt.canPlay(editing = true, failed = false))
        assertFalse(attempt.canPlay(editing = false, failed = true))
        assertTrue(attempt.canPlay(editing = false, failed = false))
        attempt.requestedPlay = false
        attempt.foreground = false
        attempt.foreground = true
        assertFalse(attempt.canPlay(editing = false, failed = false))
        assertFalse(attempt.retryState(5000, null).play)
    }

    @Test
    fun networkAndHttpFailuresNeverRecommendChangingOutputOrBlameVideoFormat() {
        for ((status, message) in listOf(401 to "登录", 403 to "权限", 404 to "没有找到", 410 to "没有找到",
            429 to "频繁", 503 to "服务暂时不可用", null to "未能提供视频")) {
            val failure = playbackFailure(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, status, false, start, risky)
            assertTrue(failure.reason, message in failure.reason)
            if (status != null) assertTrue("HTTP $status" in failure.reason)
            assertFalse(failure.canSwitchOutput)
            assertEquals(start, failure.retry)
        }
        val timeout = playbackFailure(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, null, false, start, risky,
        )
        assertTrue("超时" in timeout.reason)
        assertFalse(timeout.canSwitchOutput)
    }

    @Test
    fun badPositionRetriesFromStartAndKeepsOtherSettings() {
        val failure = playbackFailure(
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, null, false, start, risky,
        )
        assertEquals(start.copy(positionMs = 0), failure.retry)
        assertFalse(failure.canSwitchOutput)
    }

    @Test
    fun decoderFailureOffersAnAlternatePathForVideoOnly() {
        val code = PlaybackException.ERROR_CODE_DECODING_FAILED
        val video = playbackFailure(code, null, false, start, risky)
        assertTrue(video.canSwitchOutput)
        assertEquals(VideoOutput.STANDARD, video.retry.output.alternate())
        assertEquals(VideoOutput.COMPATIBLE, VideoOutput.STANDARD.alternate())
        val audio = playbackFailure(code, null, true, start, risky)
        assertFalse(audio.canSwitchOutput)
        assertTrue("音轨" in audio.reason)
        assertFalse("4K" in audio.reason)
    }

    @Test
    fun summaryOnlyIncludesKnownVideoFields() {
        assertEquals("HEVC · 1280×720 · 24 fps", videoSummary("video/hevc", 1280 to 720, 23.976f))
        assertEquals("编码未知", videoSummary("private-title.mov", null, Float.NaN))
        assertEquals("H.264", videoSummary("video/avc", null, -1f))
    }
}
