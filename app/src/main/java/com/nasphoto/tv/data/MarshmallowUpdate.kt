/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import androidx.core.app.PendingIntentCompat
import androidx.core.content.IntentCompat
import java.io.File

/** Android 6 的部分系统安装器仅识别 file://。用安装会话传送私有文件，保留系统确认。 */
@Suppress("DEPRECATION") // 此路径仅用于 API 23，当时只有 GET_SIGNATURES。
internal fun requestMarshmallowUpdate(context: Context, file: File) {
    val pm = context.packageManager
    val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
    val archive = pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNATURES)
    val signers = installed.signatures?.toSet().orEmpty()
    check(archive != null && archive.packageName == context.packageName &&
        signers.isNotEmpty() && archive.signatures?.toSet() == signers) {
        "更新包与已安装应用的包名或签名不匹配"
    }

    val installer = pm.packageInstaller
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
        setAppPackageName(context.packageName)
        setSize(file.length())
    }
    val id = installer.createSession(params)
    try {
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0L, file.length()).use { output ->
                file.inputStream().use { it.copyTo(output) }
                session.fsync(output)
            }
            // 系统会填入安装状态和确认 Intent，使用明确的应用内接收器。
            val callback = Intent(context, UpdateInstallReceiver::class.java)
            val result = checkNotNull(PendingIntentCompat.getBroadcast(context, id, callback, 0, true))
            session.commit(result.intentSender)
        }
    } catch (failure: Exception) {
        runCatching { installer.abandonSession(id) }
        throw failure
    }
}

class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> runCatching {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                context.startActivity(checkNotNull(confirm).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { AppUpdateState.error = "无法打开系统安装确认界面" }
            PackageInstaller.STATUS_SUCCESS -> AppUpdateState.error = null
            PackageInstaller.STATUS_FAILURE_ABORTED -> AppUpdateState.error = "已取消安装"
            else -> AppUpdateState.error = "系统未能安装更新包"
        }
    }
}
