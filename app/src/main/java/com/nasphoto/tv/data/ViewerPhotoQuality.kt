/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data

import android.content.Context
import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType

/** 电视端看图偏好。只保存画质，不记录照片、账号或 NAS 地址。 */
internal enum class ViewerPhotoQuality(val label: String) {
    ORIGINAL("原图"),
    THUMBNAIL("缩略图");

    fun other() = if (this == ORIGINAL) THUMBNAIL else ORIGINAL

    /** 手动翻页、自动换页和首帧共用地址选择，实况视频和普通视频始终保留原地址。 */
    fun forDisplay(item: MediaItem): MediaItem =
        if (this == THUMBNAIL && item.type == MediaType.PHOTO && item.url != item.thumbnailUrl) {
            item.copy(url = item.thumbnailUrl)
        } else item

    fun save(context: Context) {
        preferences(context).edit().putString(KEY, name).apply()
    }

    companion object {
        private const val KEY = "photo_quality"

        private fun preferences(context: Context) =
            context.getSharedPreferences("photo_viewer", Context.MODE_PRIVATE)

        fun read(context: Context): ViewerPhotoQuality =
            fromName(preferences(context).getString(KEY, null))

        internal fun fromName(name: String?): ViewerPhotoQuality =
            entries.firstOrNull { it.name == name } ?: ORIGINAL
    }
}
