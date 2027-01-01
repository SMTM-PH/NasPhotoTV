/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.common

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.nasphoto.tv.data.MusicTrack
import com.nasphoto.tv.data.SettingsStore
import com.nasphoto.tv.data.SlideshowMusic
import com.nasphoto.tv.data.SlideshowProfile

/** 只有前台放映、屏保或用户主动试听时才占用音频焦点。 */
@Composable
fun SlideshowMusicEffect(active: Boolean, profile: SlideshowProfile? = null) {
    val settings = SettingsStore.screensaver
    val selection = profile ?: SlideshowProfile.from(settings)
    if (!active || !selection.musicEnabled) return
    val context = LocalContext.current
    val uri = remember(context, selection.trackName) {
        when (val track = SlideshowMusic.selected(context, selection.trackName)) {
            is MusicTrack.BuiltIn -> Uri.parse("android.resource://${context.packageName}/${track.resource}")
            is MusicTrack.Uploaded -> Uri.fromFile(track.file)
            null -> null
        }
    } ?: return
    val volume = settings.musicVolume
    LifecycleResumeEffect(uri, volume) {
        var player: ExoPlayer? = null
        runCatching {
            ExoPlayer.Builder(context).build().apply {
                player = this
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(),
                    /* handleAudioFocus = */ true,
                )
                setMediaItem(ExoMediaItem.fromUri(uri))
                repeatMode = Player.REPEAT_MODE_ONE
                this.volume = volume
                prepare()
                playWhenReady = true
            }
        }.onFailure {
            player?.release()
            player = null
        }
        onPauseOrDispose {
            runCatching { player?.release() }
            player = null
        }
    }
}
