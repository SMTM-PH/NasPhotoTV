/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data

import com.nasphoto.tv.data.model.NasConnection
import java.security.MessageDigest
import java.util.Locale

/**
 * Runtime ownership key for media snapshots. Connection status and display labels do not
 * change identity; endpoint, account and authentication changes invalidate old media.
 * The key contains a digest, never the credentials themselves, and is not persisted.
 */
fun NasConnection.mediaIdentityKey(): String = identityDigest(includeCredentials = true)

/** Stable local media scope for the same NAS account after a password or access code change. */
internal fun NasConnection.localMediaOwnerKey(): String = identityDigest(includeCredentials = false)

private fun NasConnection.identityDigest(includeCredentials: Boolean): String {
    val fields = listOf(
        scheme.trim().lowercase(Locale.ROOT),
        host.trim().lowercase(Locale.ROOT),
        port.toString(),
        // 反代的路径区分大小写，主机名才可以忽略大小写。
        basePath.trim(),
        activeAccountId,
        username,
    ) + if (includeCredentials) listOf(password, accessCode) else emptyList()
    val source = buildString { fields.forEach { append(it.length).append(':').append(it) } }
    val digest = MessageDigest.getInstance("SHA-256").digest(source.toByteArray(Charsets.UTF_8))
    val hex = "0123456789abcdef"
    return buildString(digest.size * 2) {
        digest.forEach { byte ->
            val value = byte.toInt() and 0xff
            append(hex[value ushr 4])
            append(hex[value and 0x0f])
        }
    }
}
