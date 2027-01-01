/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data

import android.content.Context

internal enum class HomeSection(val label: String) {
    SMART("智能分类"),
    MEMORIES("哪年今日"),
    PEOPLE("人物"),
    YEARS("时间"),
    PLACES("地点"),
}

/** 隐藏的栏目保留原位置。首页只用可见栏目的顺序，首项即默认栏目。 */
@ConsistentCopyVisibility
internal data class HomeLayout private constructor(
    val order: List<HomeSection>,
    val visible: Set<HomeSection>,
) {
    val sections = order.filter { it in visible }

    /** 初始布局只在有回忆时给出入口。用户自定义后保留所有选中栏目及其优先级。 */
    fun menuSections(showMemories: Boolean): List<HomeSection> =
        if (!showMemories && this == Default) listOf(HomeSection.SMART) else sections

    fun toggle(section: HomeSection): HomeLayout = when {
        section !in visible -> copy(visible = visible + section)
        visible.size == 1 -> this
        else -> copy(visible = visible - section)
    }

    /** 每次按键只交换相邻的两个可见栏目，隐藏栏目的位置保持不变。 */
    fun move(section: HomeSection, offset: Int): HomeLayout {
        val index = sections.indexOf(section)
        if (index < 0 || (offset != -1 && offset != 1)) return this
        val neighbor = sections.getOrNull(index + offset) ?: return this
        val next = order.toMutableList()
        next[order.indexOf(section)] = neighbor
        next[order.indexOf(neighbor)] = section
        return copy(order = next)
    }

    fun encode(): String = order.joinToString(",") { if (it in visible) it.name else "-${it.name}" }

    companion object {
        val Default = HomeLayout(HomeSection.entries.toList(), setOf(HomeSection.SMART, HomeSection.MEMORIES))

        fun decode(value: String?): HomeLayout {
            val order = linkedSetOf<HomeSection>()
            val visible = mutableSetOf<HomeSection>()
            for (token in value.orEmpty().split(',')) {
                val section = HomeSection.entries.find { it.name == token.removePrefix("-") } ?: continue
                if (order.add(section) && !token.startsWith("-")) visible.add(section)
            }
            if (visible.isEmpty()) return Default
            // 升级后新栏目放在末尾，需用户主动开启。
            order.addAll(HomeSection.entries)
            return HomeLayout(order.toList(), visible)
        }
    }
}

/** 只保存栏目开关和顺序。按 NAS 与账号分区，无照片、人物、位置或凭据。 */
internal class HomeLayoutStore(ownerKey: String) {
    private val key = "layout_$ownerKey"
    private val prefs = AppContextHolder.context?.getSharedPreferences("nas_photo_tv_home", Context.MODE_PRIVATE)

    fun read() = HomeLayout.decode(prefs?.getString(key, null))

    fun save(layout: HomeLayout) {
        prefs?.edit()?.putString(key, layout.encode())?.apply()
    }
}
