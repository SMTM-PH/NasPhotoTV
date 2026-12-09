/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nasphoto.tv.data.model.MediaItem

/**
 * ================= 本地收藏（星标） =================
 *
 * fnOS 协议里没有收藏增删接口，所以收藏先落在本机 SharedPreferences：
 * 跨启动保留，但多设备不同步。等 NAS 侧接口确认后，在 [toggle] 里补双写即可，
 * UI 不需要改。
 *
 * [ids] 是不可变集合 + Compose 快照状态：UI 读它就会在切换时重组，
 * 也可以直接当成 `remember` 的 key 用。
 *
 * 多账号：按 NAS 与账号身份分区。旧版按本机账号槽位保存的星标在首次打开该槽位时迁移。
 */
object FavoritesStore {
    private const val PREFS = "nas_photo_tv_favorites"
    private const val KEY_IDS = "ids"
    private const val KEY_LEGACY_CLAIMED = "legacy_ids_claimed"
    private fun keyFor(accountId: String) = if (accountId.isBlank()) KEY_IDS else "ids_$accountId"

    var ids: Set<String> by mutableStateOf(emptySet())
        private set

    /** 当前星标属于哪个账号（toggle 时按它写回，避免写到别人的分区里） */
    private var scopeKey: String = KEY_IDS

    /** 启动时恢复：优先读单账号时代的旧 key，账号加载完成后会被 [load] 覆盖 */
    fun restore() {
        ids = prefs()?.getStringSet(KEY_IDS, emptySet()).orEmpty().toSet()
        scopeKey = KEY_IDS
    }

    /** 换账号（或首次进入）时切到该账号的星标分区 */
    fun load(accountId: String, ownerKey: String? = null) {
        val accountKey = keyFor(accountId)
        scopeKey = ownerKey?.let { "owner_$it" } ?: accountKey
        val p = prefs()
        val scoped = p?.getStringSet(scopeKey, null)
        if (scoped != null || ownerKey == null || p == null) {
            ids = scoped.orEmpty().toSet()
            return
        }
        val slotClaimed = "claimed_$accountKey"
        val oldAccountIds = if (p.getBoolean(slotClaimed, false)) null else p.getStringSet(accountKey, null)
        val oldGlobalIds = if (p.getBoolean(KEY_LEGACY_CLAIMED, false)) null else p.getStringSet(KEY_IDS, null)
        ids = (oldAccountIds ?: oldGlobalIds).orEmpty().toSet()
        p.edit()
            .putStringSet(scopeKey, ids)
            .putBoolean(slotClaimed, true)
            .putBoolean(KEY_LEGACY_CLAIMED, true)
            .apply()
    }

    fun isFavorite(id: String): Boolean = id in ids

    fun toggle(id: String) {
        ids = if (id in ids) ids - id else ids + id
        persist()
    }

    private fun persist() {
        prefs()?.edit()?.putStringSet(scopeKey, ids)?.apply()
    }

    private fun prefs(): android.content.SharedPreferences? {
        val context = AppContextHolder.context ?: return null
        return context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
    }
}

/** NAS 自己带 isCollect 时与本地星标取并集 */
fun List<MediaItem>.favoriteItems(): List<MediaItem> = filter { it.starred || it.id in FavoritesStore.ids }
