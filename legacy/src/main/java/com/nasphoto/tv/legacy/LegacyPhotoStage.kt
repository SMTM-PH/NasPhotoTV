/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.legacy

import android.app.Activity
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import android.view.animation.AnimationSet
import android.view.animation.ScaleAnimation
import android.view.animation.TranslateAnimation
import android.widget.FrameLayout
import android.widget.ImageView

/** 保持上一张可见直至新图解码成功。使用 API 14 已有的视图动画，在旧机上最多叠两帧。 */
internal class LegacyPhotoStage(
    private val activity: Activity,
    private val t: LegacyTheme,
    private val options: LegacyOptions,
    private val images: LegacyImages,
    private val items: List<Tile>,
    private val onSelected: (Int) -> Unit,
    private val settings: () -> Unit,
) {
    private val root = FrameLayout(activity).apply { setBackgroundColor(t.stage) }
    private val status = t.label("").apply { gravity = Gravity.CENTER; setBackgroundColor(t.stage) }
    private val music = LegacyMusic(activity)
    private val motions = LegacyMotions()
    private var image: ImageView? = null
    private var index = 0
    private var shown = -1
    private var displayingOriginal = false
    private var playing = false
    private var foreground = true
    private var loading = false
    private var loadingSlide = false
    private var closed = false
    private val next = Runnable { if (playing && foreground && !closed) advance(1, automatic = true) }
    private val hide = Runnable { status.visibility = View.GONE }

    fun show(start: Int, autoplay: Boolean) {
        root.addView(status, FrameLayout.LayoutParams(t.fill, t.dp(36), Gravity.BOTTOM))
        activity.setContentView(root)
        playing = autoplay
        load(start)
        if (playing) music.play(options.playback.track)
    }

    private fun message(text: String, temporary: Boolean = false) {
        root.removeCallbacks(hide)
        status.text = text
        status.visibility = View.VISIBLE
        if (temporary) root.postDelayed(hide, 2400L)
    }

    private fun info() {
        val quality = when {
            !items[shown].hasTwoPhotoSizes -> "仅一种画质"
            displayingOriginal -> "原图"
            else -> "缩略图"
        }
        val action = if (playing) "暂停" else "放映"
        message("${shown + 1} / ${items.size}    $quality     左右切换    确认$action    ↑ 画质    ↓ 看图与播放", true)
    }

    private fun schedule() {
        root.removeCallbacks(next)
        if (foreground && playing && !closed && !loading) {
            root.postDelayed(next, if (shown == index) options.playback.seconds * 1000L else 2000L)
        }
    }

    private fun load(
        target: Int,
        original: Boolean = options.playback.original,
        switch: Boolean = false,
        automatic: Boolean = false,
    ) {
        root.removeCallbacks(next)
        images.clearPage()
        loading = true
        loadingSlide = automatic
        index = target
        val tile = items[target]
        val incoming = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = tile.title
        }
        val distinct = tile.hasTwoPhotoSizes
        if (!playing || image == null) message("正在读取照片…")
        fun finish(ok: Boolean, full: Boolean) {
            if (closed) return
            loading = false
            loadingSlide = false
            if (ok) {
                if (switch) options.savePlayback(options.playback.copy(original = original))
                val animate = playing && foreground && shown >= 0 && shown != target
                image?.clearAnimation()
                while (root.childCount > 1) root.removeViewAt(0)
                val old = image
                if (animate && old != null) root.addView(old, 0, FrameLayout.LayoutParams(t.fill, t.fill))
                root.addView(incoming, root.childCount - 1, FrameLayout.LayoutParams(t.fill, t.fill))
                image = incoming
                shown = target
                displayingOriginal = full
                onSelected(target)
                if (animate && old != null) transition(old, incoming)
                when {
                    switch && !distinct -> message("仅有一种画质，后续优先使用" + if (original) "原图" else "缩略图", true)
                    !playing && distinct && original && !full -> message("原图暂不可用，正在显示缩略图    ↑ 画质    ↓ 设置", true)
                    playing -> status.visibility = View.GONE
                    else -> info()
                }
            } else {
                message(if (switch && image != null) "切换失败，已保留当前画质" else "照片无法显示，按左右键切换或返回")
            }
            schedule()
        }
        val path = if (original) tile.full else tile.thumb
        images.load(incoming, path, true) { ok ->
            if (!ok && !switch && original && distinct) {
                images.load(incoming, tile.thumb, true) { finish(it, false) }
            } else finish(ok, original && distinct)
        }
    }

    private fun transition(old: ImageView, incoming: ImageView) {
        val motion = motions.next(options.playback.motion)
        if (motion == LegacyMotion.CUT) { root.removeView(old); return }
        val self = Animation.RELATIVE_TO_SELF
        val effect = AnimationSet(true).apply {
            addAnimation(AlphaAnimation(0f, 1f))
            when (motion) {
                LegacyMotion.SLIDE -> addAnimation(TranslateAnimation(self, 1f, self, 0f, self, 0f, self, 0f))
                LegacyMotion.LIFT -> addAnimation(TranslateAnimation(self, 0f, self, 0f, self, 1f, self, 0f))
                LegacyMotion.PUSH, LegacyMotion.PULL -> {
                    val scale = if (motion == LegacyMotion.PUSH) 0.9f else 1.15f
                    addAnimation(ScaleAnimation(scale, 1f, scale, 1f, self, .5f, self, .5f))
                }
                else -> Unit
            }
            duration = 820L
        }
        incoming.startAnimation(effect)
        root.postDelayed({ if (image == incoming && !closed) root.removeView(old) }, effect.duration + 80L)
    }

    private fun advance(step: Int, automatic: Boolean = false) {
        var target = index
        repeat(items.size) {
            target = (target + step + items.size) % items.size
            if (!items[target].video && items[target].child == null) {
                load(target, automatic = automatic)
                return
            }
        }
    }

    // 暂停时作废已发出的自动翻页。用户手动翻页和画质切换仍可完成。
    private fun cancelSlide() {
        root.removeCallbacks(next)
        if (!loadingSlide || shown < 0) return
        images.clearPage()
        loadingSlide = false
        loading = false
        index = shown
    }

    private fun play(enabled: Boolean) {
        if (!enabled) cancelSlide()
        playing = enabled
        if (enabled) music.play(options.playback.track) else music.stop()
        if (shown == index && !loading) info()
        schedule()
    }

    fun handle(key: Int, event: KeyEvent): Boolean {
        if (event.repeatCount != 0) return false
        when (key) {
            KeyEvent.KEYCODE_DPAD_LEFT -> advance(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> advance(1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> play(!playing)
            KeyEvent.KEYCODE_DPAD_UP -> {
                play(false)
                load(index, !options.playback.original, switch = true)
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> { play(false); settings() }
            else -> return false
        }
        return true
    }

    fun updateQuality() = load(index)
    fun foreground(active: Boolean) {
        if (closed || foreground == active) return
        foreground = active
        if (!active) {
            cancelSlide()
            music.stop()
        } else if (playing) music.play(options.playback.track)
        schedule()
    }

    fun close() {
        closed = true
        music.stop()
        root.removeCallbacks(next)
        root.removeCallbacks(hide)
        images.clearPage()
        image?.clearAnimation()
        root.removeAllViews()
        image = null
    }
}
