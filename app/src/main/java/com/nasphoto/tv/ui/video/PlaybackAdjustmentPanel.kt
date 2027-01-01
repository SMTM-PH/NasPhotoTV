/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.video

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import com.nasphoto.tv.BuildConfig
import com.nasphoto.tv.data.model.VideoOutput
import com.nasphoto.tv.ui.theme.NasPhotoTvTheme
import com.nasphoto.tv.ui.theme.TvColor
import com.nasphoto.tv.ui.theme.TvDimen
import com.nasphoto.tv.ui.theme.TvType
import com.nasphoto.tv.ui.theme.tvFocusRing
import kotlin.math.roundToInt

/** 只从标准视频字段提取规格，不渲染文件名、媒体地址或容器中的自定义标签。 */
internal fun videoSummary(mime: String?, size: Pair<Int, Int>?, fps: Float?): String {
    val codec = when (mime) {
        "video/avc" -> "H.264"
        "video/hevc" -> "HEVC"
        "video/av01" -> "AV1"
        "video/x-vnd.on2.vp9" -> "VP9"
        "video/x-vnd.on2.vp8" -> "VP8"
        "video/dolby-vision" -> "Dolby Vision"
        "video/mp4v-es" -> "MPEG-4"
        else -> "编码未知"
    }
    return listOfNotNull(
        codec,
        size?.let { "${it.first}×${it.second}" },
        fps?.takeIf { it.isFinite() && it > 0f }?.let { "${it.roundToInt()} fps" },
    ).joinToString(" · ")
}

/** 反馈时可拍摄这个页面，隐藏私人视频、标题和相册名。上方报告实际输出，下面显示待确认选项。 */
@Composable
internal fun PlaybackOutputInfo(
    edit: PlaybackAdjustments,
    active: VideoOutput,
    rotation: Int,
    decoder: String?,
    video: String,
) {
    val layer = if (active.usesTexture(rotation)) "TextureView" else "SurfaceView"
    Column(
        modifier = Modifier.fillMaxSize().background(TvColor.Stage),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(TvDimen.SpaceXs, Alignment.CenterVertically),
    ) {
        Text(
            "${Build.MANUFACTURER} ${Build.MODEL}  ·  Android ${Build.VERSION.RELEASE}  ·  NAS 相册 TV ${BuildConfig.VERSION_NAME}",
            fontSize = TvType.Label, color = TvColor.TextPrimary, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = TvDimen.ScreenPadding),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(
            "$video  ·  当前${active.label}输出  ·  $layer  ·  ${rotation}°",
            fontSize = TvType.Caption, color = TvColor.TextSecondary,
        )
        Text(
            "解码器  ${decoder ?: "等待启动"}",
            fontSize = TvType.Caption, color = TvColor.TextSecondary,
            modifier = Modifier.padding(horizontal = TvDimen.ScreenPadding),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        PlaybackAdjustmentPanel(
            edit, Modifier.fillMaxWidth(0.66f).padding(top = TvDimen.SpaceXs),
        )
    }
}

@Composable
internal fun PlaybackAdjustmentPanel(edit: PlaybackAdjustments, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .background(TvColor.CinemaPanel, RoundedCornerShape(TvDimen.RadiusL))
            .padding(TvDimen.SpaceM),
        verticalArrangement = Arrangement.spacedBy(TvDimen.SpaceS),
    ) {
        val target = edit.targetMs ?: edit.positionMs
        if (edit.canSeek) ProgressTrack(target, edit.durationMs)
        val progress = if (edit.canSeek) {
            val percent = (100.0 * target / edit.durationMs).roundToInt().coerceIn(0, 100)
            "$percent% · ${formatTime(target)} / ${formatTime(edit.durationMs)}"
        } else "当前暂不可跳转"
        val quality = when {
            edit.canSelectQuality -> edit.quality?.label ?: "自动"
            edit.resolutions.isNotEmpty() -> "仅原片 · ${edit.resolutions.first().label}"
            else -> "暂无可切换画质"
        }
        AdjustmentRow(edit, VideoSetting.POSITION, progress, edit.canSeek)
        AdjustmentRow(edit, VideoSetting.SPEED, if (edit.canSetSpeed) edit.speed.speedLabel else "仅原速", edit.canSetSpeed)
        AdjustmentRow(edit, VideoSetting.QUALITY, quality, edit.canSelectQuality)
        AdjustmentRow(edit, VideoSetting.OUTPUT, edit.output.label, true)
        if (edit.focus == VideoSetting.OUTPUT) {
            Text(
                "画面偏移可试用兼容输出，默认模式可在「设置 → 视频」更改",
                color = TvColor.TextSecondary,
                fontSize = TvType.Caption,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
        Text(
            "↑↓ 选择    ←→ 调节    确定 应用    返回 取消",
            color = TvColor.TextSecondary,
            fontSize = TvType.Caption,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
    }
}

@Composable
private fun AdjustmentRow(edit: PlaybackAdjustments, setting: VideoSetting, value: String, adjustable: Boolean) {
    val shape = RoundedCornerShape(TvDimen.RadiusS)
    val focused = edit.focus == setting
    val focusStyle = if (focused) {
        Modifier.scale(TvDimen.FocusScale)
            .shadow(TvDimen.FocusElevation, shape, ambientColor = TvColor.FocusRingGlow, spotColor = TvColor.FocusRingGlow)
            .tvFocusRing(TvDimen.RadiusS)
    } else Modifier
    Row(
        Modifier
            .fillMaxWidth()
            .height(TvDimen.ControlHeight)
            .semantics(mergeDescendants = true) { selected = focused }
            .then(focusStyle)
            .background(if (focused) TvColor.SurfaceHigh else TvColor.Surface, shape)
            .padding(horizontal = TvDimen.SpaceM),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(setting.label, fontSize = TvType.Label, color = TvColor.TextPrimary)
        Text(
            if (focused && adjustable) "‹  $value  ›" else value,
            fontSize = TvType.Label,
            color = if (adjustable) TvColor.Accent else TvColor.TextSecondary,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Preview(widthDp = 1920, heightDp = 1080)
@Composable
private fun PlaybackAdjustmentPreview() {
    NasPhotoTvTheme {
        Box(Modifier.fillMaxSize().background(TvColor.Stage), contentAlignment = Alignment.Center) {
            PlaybackAdjustmentPanel(
                PlaybackAdjustments(
                    resume = true,
                    positionMs = 27_000L,
                    durationMs = 90_000L,
                    canSetSpeed = true,
                    resolutions = listOf(Resolution(1280, 720), Resolution(1920, 1080)),
                ),
                modifier = Modifier.fillMaxWidth(0.6f),
            )
        }
    }
}
