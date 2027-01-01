/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.nasphoto.tv.data.SettingsStore
import com.nasphoto.tv.data.model.MediaType
import com.nasphoto.tv.ui.common.MediaImage
import com.nasphoto.tv.ui.common.Placeholder
import com.nasphoto.tv.ui.common.colorForUrl
import com.nasphoto.tv.ui.theme.TvColor
import com.nasphoto.tv.ui.theme.TvDimen
import com.nasphoto.tv.ui.theme.TvImage
import com.nasphoto.tv.ui.theme.TvType

/** 用当前账号的首条视频作封面，在设置栏旁直接显示本机默认输出。 */
@Composable
fun SettingsPlaybackPanel(store: SettingsStore, modifier: Modifier = Modifier) {
    val p = store.playback
    val sample = store.currentMediaCache()?.recent?.firstOrNull { it.type == MediaType.VIDEO }

    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(TvDimen.SpaceS)) {
        PanelTitle("播放摘要", "默认画面输出 · ${p.videoOutput.label}")

        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(TvDimen.RadiusL))
                .background(TvColor.BgElevated),
        ) {
            if (sample != null) {
                MediaImage(
                    url = sample.thumbnailUrl,
                    contentDescription = sample.title,
                    modifier = Modifier.fillMaxSize(),
                    targetWidth = TvImage.AlbumCoverPx,
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(TvDimen.SpaceXxl + TvDimen.SpaceM)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.80f)),
                            ),
                        ),
                )
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(TvDimen.CinemaHeaderHeight)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.42f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Outlined.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(TvDimen.IconSize),
                        tint = Color.White.copy(alpha = 0.92f),
                    )
                }
                Column(
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(TvDimen.SpaceM),
                ) {
                    Text(
                        text = sample.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = TvType.Caption,
                        fontWeight = FontWeight.Medium,
                        color = Color.White.copy(alpha = 0.94f),
                    )
                    Text(
                        text = listOfNotNull(
                            sample.resolution.takeIf { it.isNotBlank() },
                            sample.extension.takeIf { it.isNotBlank() },
                        ).joinToString(" · "),
                        fontSize = TvType.Tiny,
                        color = Color.White.copy(alpha = 0.62f),
                    )
                }
            } else {
                Placeholder(colorForUrl("no-video"), Modifier.fillMaxSize())
                Text(
                    text = "NAS 上还没有视频",
                    fontSize = TvType.Caption,
                    color = Color.White.copy(alpha = 0.75f),
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }
        val summary = buildList {
            add(when {
                p.loopMode -> "单条循环"
                p.autoPlayNext -> "自动连播"
                else -> "播完停止"
            })
            add("竖屏 ${p.portraitFit.label}")
            add("画面 ${p.rotation.label}")
        }.joinToString(" · ")

        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(TvDimen.RadiusM))
                .background(TvColor.BgElevated)
                .padding(horizontal = TvDimen.SpaceM, vertical = TvDimen.SpaceS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.Info,
                contentDescription = null,
                modifier = Modifier.size(TvDimen.SpaceM),
                tint = TvColor.AccentAlt.copy(alpha = 0.85f),
            )
            Spacer(Modifier.width(TvDimen.SpaceS))
            Text(summary, fontSize = TvType.Tiny, color = TvColor.TextSecondary)
        }
    }
}
