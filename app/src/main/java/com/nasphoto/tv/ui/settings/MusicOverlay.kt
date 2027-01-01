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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.nasphoto.tv.data.MusicTrack
import com.nasphoto.tv.data.MusicUploadServer
import com.nasphoto.tv.data.SettingsStore
import com.nasphoto.tv.data.SlideshowMusic
import com.nasphoto.tv.data.SlideshowProfile
import com.nasphoto.tv.ui.common.SlideshowMusicEffect
import com.nasphoto.tv.ui.library.DetailAction
import com.nasphoto.tv.ui.theme.TvColor
import com.nasphoto.tv.ui.theme.TvDimen
import com.nasphoto.tv.ui.theme.TvType

/** 全局与单相册共用选择器。仅在用户选择手机上传时开放本机上传端口。 */
@Composable
fun MusicOverlay(
    store: SettingsStore,
    feedback: SettingsFeedback,
    onClose: () -> Unit,
    albumProfile: SlideshowProfile? = null,
    onAlbumProfileChange: ((SlideshowProfile) -> SlideshowProfile) -> Unit = {},
) {
    val context = LocalContext.current
    val profile = albumProfile ?: SlideshowProfile.from(store.screensaver)
    val uploads = remember(context, feedback.musicVersion) { SlideshowMusic.tracks(context) }
    val track = SlideshowMusic.selected(profile.trackName) { uploads }
    val firstFocus = remember { FocusRequester() }
    var preview by remember { mutableStateOf(false) }
    var uploading by remember { mutableStateOf(false) }

    fun close() {
        if (uploading) feedback.musicVersion++
        onClose()
    }

    fun select(name: String?, enabled: Boolean = true) {
        if (albumProfile == null) {
            store.updateScreensaver { it.copy(musicEnabled = enabled, musicTrackName = name) }
        } else {
            onAlbumProfileChange { it.copy(musicEnabled = enabled, trackName = name) }
        }
        if (!enabled || name == null && uploads.isEmpty()) preview = false
    }

    SettingsDialog(::close) {
        LaunchedEffect(Unit) {
            withFrameMillis { }
            firstFocus.requestFocus()
        }
        if (preview && track != null) {
            // “最新上传”会随刷新变化，同名上传也可能替换文件。试听跟随当前列表，不改已保存的选择。
            val modified = remember(track.key, feedback.musicVersion) {
                (track as? MusicTrack.Uploaded)?.file?.lastModified()
            }
            key(track.key, modified) {
                SlideshowMusicEffect(active = true, profile = profile.copy(trackName = track.key))
            }
        }
        Box(
            Modifier.fillMaxSize().padding(horizontal = TvDimen.ScreenPadding, vertical = TvDimen.SpaceM),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth()
                    .background(TvColor.BgElevated, RoundedCornerShape(TvDimen.RadiusL))
                    .verticalScroll(rememberScrollState())
                    .padding(TvDimen.SpaceL),
                verticalArrangement = Arrangement.spacedBy(TvDimen.SpaceM),
            ) {
                Text(
                    if (albumProfile == null) "幻灯片和屏保配乐" else "此相册的配乐",
                    fontSize = TvType.Section, fontWeight = FontWeight.SemiBold, color = TvColor.TextPrimary,
                )
                val status = when {
                    !profile.musicEnabled -> "音乐已关闭"
                    track != null -> (if (preview) "正在试听  ·  " else "已选择  ·  ") + track.title
                    profile.trackName == null -> "还没有上传音乐，可直接选用内置配乐"
                    else -> "已选曲目不可用，请重新选择"
                }
                Text(status, fontSize = TvType.Caption, color = TvColor.TextSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TvDimen.SpaceM)) {
                    SlideshowMusic.builtIns.forEachIndexed { index, item ->
                        val checked = profile.trackName == item.key
                        DetailAction(
                            (if (checked) "✓  " else "") + item.title + "  ·  " + item.style,
                            Modifier.weight(1f), focusRequester = if (index == 0) firstFocus else null,
                        ) { select(item.key) }
                    }
                    DetailAction(
                        if (profile.trackName == null) "✓  最新上传" else "最新上传",
                        Modifier.weight(1f),
                    ) { select(null) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(TvDimen.SpaceS)) {
                    DetailAction(if (profile.musicEnabled) "关闭音乐" else "开启音乐") {
                        select(profile.trackName, !profile.musicEnabled)
                    }
                    if (track != null && profile.musicEnabled) {
                        DetailAction(if (preview) "停止试听" else "试听") { preview = !preview }
                    }
                    DetailAction(if (uploading) "结束上传" else "手机上传") {
                        if (uploading) feedback.musicVersion++
                        uploading = !uploading
                    }
                    if (uploading) DetailAction("刷新列表") { feedback.musicVersion++ }
                    DetailAction("完成", onClick = ::close)
                }
                if (uploading) MusicUploadAddress()
                if (uploads.isNotEmpty()) {
                    Text("已上传的音乐", fontSize = TvType.Caption, color = TvColor.TextSecondary)
                    uploads.forEach { file ->
                        SettingsFocusRow(onConfirm = { select(file.name) }) { focused ->
                            Text(
                                (if (profile.trackName == file.name) "✓  " else "") + file.name,
                                Modifier.padding(horizontal = TvDimen.SpaceM), maxLines = 1,
                                overflow = TextOverflow.Ellipsis, fontSize = TvType.Caption,
                                color = if (focused) TvColor.TextPrimary else TvColor.TextSecondary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MusicUploadAddress() {
    val context = LocalContext.current
    var urls by remember { mutableStateOf(emptyList<String>()) }
    LifecycleResumeEffect(context) {
        val server = MusicUploadServer(context)
        urls = if (server.start()) server.urls else emptyList()
        onPauseOrDispose {
            server.stop()
            urls = emptyList()
        }
    }
    if (urls.isEmpty()) {
        Text("暂时无法上传，请检查电视的局域网连接", color = TvColor.Danger, fontSize = TvType.Caption)
    } else {
        Text("手机连同一 Wi-Fi，用浏览器打开下面的地址上传音频，完成后刷新列表。",
            color = TvColor.TextSecondary, fontSize = TvType.Caption)
        urls.forEach { Text(it, color = TvColor.Accent, fontSize = TvType.Body) }
    }
}
