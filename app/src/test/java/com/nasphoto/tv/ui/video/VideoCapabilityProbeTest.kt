/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.video

import androidx.media3.common.PlaybackException
import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 解码能力预检与诊断。
 *
 * 背景：飞牛相册 API 只返回原片、没有转码流，所以失败时要靠设备能力给出
 * 针对性原因。这里验证「分辨率硬超」「4K 10bit 高风险」两条判定的边界。
 */
class VideoCapabilityProbeTest {

    private fun item(resolution: String) = MediaItem(
        id = "1",
        title = "clip",
        type = MediaType.VIDEO,
        url = "https://nas/p/api/v1/stream/v/1",
        resolution = resolution,
    )

    private fun device(
        hevc10: Boolean = true,
        hevcSupported: Boolean = true,
        avcSupported: Boolean = true,
        maxPixels: Long = 8_294_400L, // 3840×2160
    ) = VideoCapabilityProbe.DeviceProfile(
        hevc = VideoCapabilityProbe.CodecProfile("hevc", hevcSupported, hevc10, maxPixels),
        avc = VideoCapabilityProbe.CodecProfile("avc", avcSupported, false, maxPixels),
        av1 = VideoCapabilityProbe.CodecProfile("av1", false, false, 0),
        vp9 = VideoCapabilityProbe.CodecProfile("vp9", true, false, maxPixels),
    )

    @Test
    fun normal1080pIsNeverRisky() {
        val a = VideoCapabilityProbe.assess(item("1920x1080"), device())
        assertFalse(a.risky)
        assertNull(a.reason)
    }

    @Test
    fun resolutionBeyondEveryDecoderIsRisky() {
        // 8K 竖屏原片（4320×7680 ≈ 33M）远超设备 4K 上限
        val a = VideoCapabilityProbe.assess(item("4320x7680"), device(maxPixels = 8_294_400L))
        assertTrue(a.risky)
        assertTrue(a.reason!!.contains("超过"))
    }

    @Test
    fun fourKWithoutHevc10BitIsRisky() {
        // 4K 竖屏（2160×3840）+ 设备不支持 10bit HEVC → 高风险（最常见的失败场景）
        val a = VideoCapabilityProbe.assess(
            item("2160x3840"),
            device(hevc10 = false, maxPixels = 33_177_600L), // 分辨率够大，但不支持 10bit
        )
        assertTrue(a.risky)
        assertTrue(a.reason!!.contains("10bit"))
    }

    @Test
    fun fourKWithHevc10BitSupportIsNotRisky() {
        val a = VideoCapabilityProbe.assess(
            item("3840x2160"),
            device(hevc10 = true),
        )
        assertFalse(a.risky)
    }

    @Test
    fun noDecoderAtAllIsRiskyFor4K() {
        val a = VideoCapabilityProbe.assess(
            item("3840x2160"),
            device(hevcSupported = false, avcSupported = false, maxPixels = 8_294_400L),
        )
        assertTrue(a.risky)
        assertTrue(a.reason!!.contains("没有可用"))
    }

    @Test
    fun unknownResolutionIsNeverRisky() {
        // 元数据缺失宽高时不猜，交给 ExoPlayer 的真实结果
        assertFalse(VideoCapabilityProbe.assess(item(""), device()).risky)
    }

    @Test
    fun decodeErrorUsesAssessmentReason() {
        val assessment = VideoCapabilityProbe.assess(item("3840x2160"), device(hevc10 = false))
        for (code in listOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        )) {
            assertEquals("code=$code", assessment.reason, VideoCapabilityProbe.describeFailure(code, "解码失败", assessment))
        }
    }

    @Test
    fun networkContainerAndAudioErrorsKeepTheirActualCauseEvenForRiskyVideo() {
        val assessment = VideoCapabilityProbe.assess(item("3840x2160"), device(hevc10 = false))
        assertTrue(assessment.risky)
        for (code in listOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        )) {
            assertEquals("原始提示", VideoCapabilityProbe.describeFailure(code, "原始提示", assessment))
            assertFalse("code=$code", VideoCapabilityProbe.canTryAlternateOutput(code))
        }
    }

    @Test
    fun outputRetryDoesNotMisdiagnoseFrameProcessingOrResourceReclamation() {
        val assessment = VideoCapabilityProbe.Assessment(true, "设备不支持 10bit")
        for (code in listOf(
            PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
            PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSOR_INIT_FAILED,
            PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED,
        )) {
            assertEquals("当前输出失败", VideoCapabilityProbe.describeFailure(code, "当前输出失败", assessment))
            assertTrue("code=$code", VideoCapabilityProbe.canTryAlternateOutput(code))
        }
        assertTrue(VideoCapabilityProbe.canTryAlternateOutput(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertFalse(VideoCapabilityProbe.canTryAlternateOutput(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
        assertFalse(VideoCapabilityProbe.canTryAlternateOutput(PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES))
    }

    @Test
    fun decodeErrorWithoutAssessmentUsesFallback() {
        val result = VideoCapabilityProbe.describeFailure(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            "通用解码失败",
            VideoCapabilityProbe.Assessment(false, null),
        )
        assertEquals("通用解码失败", result)
    }

    @Test
    fun maxResolutionLabelIsReadable() {
        val label = VideoCapabilityProbe.formatMaxResolution(8_294_400L)
        assertTrue(label.contains("×"))
        assertTrue(label.startsWith("38") || label.startsWith("39"))
    }
}
