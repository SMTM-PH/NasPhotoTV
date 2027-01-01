/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.legacy

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.media.AudioManager
import android.media.MediaPlayer
import android.view.Gravity
import android.view.KeyEvent
import android.view.Window
import android.widget.LinearLayout
import android.widget.TextView

@Suppress("DEPRECATION")
internal class LegacyMusic(private val context: Context) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var player: MediaPlayer? = null
    private val listener = AudioManager.OnAudioFocusChangeListener { focus ->
        if (focus < 0) stop()
    }

    fun play(track: LegacyMusicTrack): Boolean {
        stop()
        if (track == LegacyMusicTrack.OFF) return false
        if (audio.requestAudioFocus(listener, AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        return try {
            val next = MediaPlayer.create(context, track.resource)
            player = next
            if (next == null) {
                audio.abandonAudioFocus(listener)
                false
            } else {
                next.setOnErrorListener { failed, _, _ ->
                    if (failed === player) stop()
                    true
                }
                next.isLooping = true
                next.setVolume(0.5f, 0.5f)
                next.start()
                true
            }
        } catch (_: RuntimeException) {
            stop()
            audio.abandonAudioFocus(listener)
            false
        }
    }

    fun stop() {
        val active = player ?: return
        player = null
        active.release()
        audio.abandonAudioFocus(listener)
    }
}

/** 弹层保留原网格和焦点。全部修改先在草稿中进行，返回键直接放弃。 */
internal class LegacyMenu(
    private val activity: Activity,
    private val t: LegacyTheme,
    private val options: LegacyOptions,
) {
    private val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
    private val panel = t.row(true).apply {
        setBackgroundColor(t.stage)
        setPadding(t.padding, t.space, t.padding, t.space)
    }
    private val preview = LegacyMusic(activity)
    private val hint = t.label("").apply { setTextColor(t.muted) }

    private fun header(title: String, help: String) {
        panel.addView(t.label(title, 24), t.dp(740), t.height)
        hint.text = help
        panel.addView(hint, t.dp(740), t.dp(36))
    }

    private fun row(step: (Int) -> Unit, confirm: () -> Unit): TextView {
        val button = t.button("", click = confirm)
        button.setOnKeyListener { _, code, event ->
            if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) false else {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    step(if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1)
                }
                true
            }
        }
        panel.addView(button, LinearLayout.LayoutParams(t.dp(740), t.height).apply { bottomMargin = t.xs })
        return button
    }

    private fun show(actions: List<Pair<String, () -> Unit>>, dismissed: () -> Unit) {
        val bar = t.row()
        for ((text, click) in actions) {
            bar.addView(t.button(text, click = click), LinearLayout.LayoutParams(0, t.height, 1f).apply {
                leftMargin = t.xs
                rightMargin = t.xs
            })
        }
        panel.addView(bar, t.dp(740), t.height)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(panel)
        dialog.setOnDismissListener { preview.stop(); dismissed() }
        dialog.show()
        dialog.window?.setLayout(t.fill, t.fill)
        panel.getChildAt(2).requestFocus()
    }

    fun close() {
        preview.stop()
        dialog.dismiss()
    }

    fun home(saved: (Section) -> Unit) {
        val help = "上下选择栏目    确认显示或隐藏    左右调整优先级    第 1 位优先打开"
        header("自定义首页", help)
        var draft = options.home
        var apply = false
        val buttons = mutableListOf<TextView>()
        fun render() {
            buttons.forEachIndexed { i, button ->
                val section = draft.order[i]
                val rank = draft.tabs.indexOf(section)
                val caption = if (rank < 0) "已隐藏，按确定显示" else "第 ${rank + 1} 位显示"
                button.text = "${section.title}        $caption"
                button.setTextColor(if (rank < 0) t.muted else t.ink)
            }
        }
        for (i in draft.order.indices) {
            buttons += row({ direction ->
                val item = draft.order[i]
                draft = draft.move(item, direction)
                hint.text = help
                render()
                buttons[draft.order.indexOf(item)].requestFocus()
            }) {
                val next = draft.toggle(draft.order[i])
                hint.text = if (next == draft) "请至少保留一个显示的栏目" else help
                draft = next
                render()
            }
        }
        render()
        show(listOf(
            "保存并返回" to { apply = true; close() },
            "恢复默认" to { draft = LegacyHome.default; hint.text = help; render() },
            "取消" to ::close,
        )) {
            if (apply && !activity.isFinishing) {
                options.saveHome(draft)
                saved(draft.tabs.first())
            }
        }
    }

    fun playback(dismissed: (Boolean) -> Unit) {
        val help = "上下选择项目    左右或确认调整    返回取消"
        header("看图与播放", help)
        var draft = options.playback
        var apply = false
        var playing = false
        val buttons = mutableListOf<TextView>()
        fun render() {
            val values = listOf(
                "照片画质" to if (draft.original) "原图" else "缩略图",
                "幻灯片停留" to "${draft.seconds} 秒",
                "换片动效" to draft.motion.label,
                "背景音乐" to draft.track.title,
                "开播显示进度" to if (draft.showProgress) "开" else "关",
            )
            values.forEachIndexed { i, (name, value) -> buttons[i].text = "$name        ‹  $value  ›" }
        }
        fun adjust(i: Int, step: Int) {
            fun <T> List<T>.cycle(value: T) = this[(indexOf(value) + step + size) % size]
            preview.stop()
            playing = false
            hint.text = help
            draft = when (i) {
                0 -> draft.copy(original = !draft.original)
                1 -> draft.copy(seconds = LegacyPlayback.durations.cycle(draft.seconds))
                2 -> draft.copy(motion = LegacyMotion.entries.cycle(draft.motion))
                3 -> draft.copy(track = LegacyMusicTrack.entries.cycle(draft.track))
                else -> draft.copy(showProgress = !draft.showProgress)
            }
            render()
        }
        repeat(5) { i -> buttons += row({ adjust(i, it) }) { adjust(i, 1) } }
        render()
        fun listen() {
            if (playing) {
                preview.stop()
                playing = false
                hint.text = help
            } else {
                playing = preview.play(draft.track)
                hint.text = when {
                    playing -> "正在试听《${draft.track.title}》，再按一次停止"
                    draft.track == LegacyMusicTrack.OFF -> "请先选择背景音乐"
                    else -> "这台设备暂时无法试听"
                }
            }
        }
        show(listOf(
            "保存并返回" to { apply = true; close() },
            "试听 / 停止" to ::listen,
            "取消" to ::close,
        )) {
            val changed = apply && draft.original != options.playback.original
            if (apply) options.savePlayback(draft)
            dismissed(changed)
        }
    }
}
