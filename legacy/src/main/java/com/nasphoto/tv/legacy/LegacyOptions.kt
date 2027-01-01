/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.legacy

import android.content.Context
import kotlin.random.Random

internal data class LegacyHome private constructor(val order: List<Section>, val shown: Set<Section>) {
    val tabs = order.filter { it in shown }
    fun toggle(item: Section): LegacyHome = when {
        item !in order -> this
        item !in shown -> copy(shown = shown + item)
        shown.size == 1 -> this
        else -> copy(shown = shown - item)
    }

    fun move(item: Section, step: Int): LegacyHome {
        val rank = tabs.indexOf(item)
        if (rank < 0 || step !in listOf(-1, 1)) return this
        val neighbor = tabs.getOrNull(rank + step) ?: return this
        val next = order.toMutableList()
        next[order.indexOf(neighbor)] = item
        next[order.indexOf(item)] = neighbor
        return copy(order = next)
    }

    fun encode() = order.joinToString(",") { if (it in shown) it.name else "-" + it.name }

    companion object {
        private val entries = listOf(Section.GALLERY, Section.YEARS, Section.PERSONAL, Section.SHARED,
            Section.PEOPLE, Section.PLACES)
        val default = LegacyHome(entries, entries.take(4).toSet())

        fun decode(saved: String?): LegacyHome {
            val order = linkedSetOf<Section>()
            val visible = mutableSetOf<Section>()
            for (token in saved.orEmpty().split(',')) {
                val section = entries.find { it.name == token.removePrefix("-") } ?: continue
                if (order.add(section) && !token.startsWith("-")) visible.add(section)
            }
            order.addAll(entries)
            return if (visible.isEmpty()) default else LegacyHome(order.toList(), visible)
        }
    }
}

internal enum class LegacyMotion(val label: String) {
    CUT("直接切换"), FADE("叠化"), PUSH("缓慢推近"), SLIDE("横向推移"), LIFT("向上揭幕"),
    PULL("镜头拉远"), RANDOM("随机变化")
}

internal class LegacyMotions(private val random: Random = Random.Default) {
    private val remaining = mutableListOf<LegacyMotion>()
    private var previous: LegacyMotion? = null
    fun next(mode: LegacyMotion): LegacyMotion {
        if (mode != LegacyMotion.RANDOM) return mode
        if (remaining.isEmpty()) {
            remaining += LegacyMotion.entries.filter { it != LegacyMotion.RANDOM && it != LegacyMotion.CUT }
            remaining.shuffle(random)
            if (remaining.first() == previous) java.util.Collections.swap(remaining, 0, random.nextInt(1, remaining.size))
        }
        return remaining.removeAt(0).also { previous = it }
    }
}

internal enum class LegacyMusicTrack(val title: String, val resource: Int) {
    OFF("关闭", 0), DAWN("晨光 · 钢琴", R.raw.slide_dawn), BREEZE("微风 · 吉他", R.raw.slide_breeze)
}

internal data class LegacyPlayback(
    val original: Boolean = true,
    val seconds: Int = 6,
    val motion: LegacyMotion = LegacyMotion.FADE,
    val track: LegacyMusicTrack = LegacyMusicTrack.OFF,
    val showProgress: Boolean = true,
) {
    companion object { val durations = listOf(3, 5, 6, 10, 15, 30, 60) }
}

/** 首页按端点与账号分开保存，播放偏好由本机共用，不保存任何媒体内容。 */
internal class LegacyOptions(context: Context) {
    private val prefs = context.getSharedPreferences("presentation", Context.MODE_PRIVATE)
    private var owner: String? = null
    var home: LegacyHome = LegacyHome.default
        private set
    var playback = LegacyPlayback(
        original = prefs.getBoolean("original", true),
        seconds = prefs.getInt("seconds", 6).takeIf { it in LegacyPlayback.durations } ?: 6,
        motion = LegacyMotion.entries.find { it.name == prefs.getString("motion", null) } ?: LegacyMotion.FADE,
        track = LegacyMusicTrack.entries.find { it.name == prefs.getString("track", null) } ?: LegacyMusicTrack.OFF,
        showProgress = prefs.getBoolean("progress", true),
    )
        private set

    fun connect(address: String, account: String) {
        val site = LegacyEndpoint(address)
        val key = "home.${site.secure}.${site.authority}.${site.prefix.length}.${site.prefix}$account"
        owner = key
        home = LegacyHome.decode(prefs.getString(key, null))
    }

    fun saveHome(value: LegacyHome) {
        val key = owner ?: return
        home = value
        prefs.edit().putString(key, value.encode()).apply()
    }

    fun savePlayback(value: LegacyPlayback) {
        playback = value
        prefs.edit().putBoolean("original", value.original).putInt("seconds", value.seconds)
            .putString("motion", value.motion.name).putString("track", value.track.name)
            .putBoolean("progress", value.showProgress).apply()
    }
}
