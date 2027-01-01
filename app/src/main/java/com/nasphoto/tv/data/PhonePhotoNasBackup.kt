/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data

import android.content.Context
import com.nasphoto.tv.data.fn.FnOsException
import com.nasphoto.tv.data.fn.FnOsPhotoImportUncertain
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class PhoneNasBackupState(
    val savedCount: Int = 0,
    val pendingCount: Int = 0,
    val verificationCount: Int = 0,
    val saving: Boolean = false,
    val retryRequired: Boolean = false,
)

/** 每个 NAS 账号有自己的待保存照片。注销或关机后仍可继续保存。 */
internal class PhonePhotoNasBackup(val ownerKey: String, private val listPhotos: () -> List<File>) {
    constructor(context: Context, ownerKey: String) : this(ownerKey, { PhonePhotoFiles.nasPhotos(context, ownerKey) })

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val worker = Mutex()
    private val mutableState = MutableStateFlow(PhoneNasBackupState())
    val state = mutableState.asStateFlow()

    fun requestSave() {
        wake.trySend(Unit)
    }

    /** 文件变更发生在接收线程或 IO 线程。即使网络请求尚未结束也要立即更新计数。 */
    @Synchronized
    fun photosChanged() {
        val previous = mutableState.value
        publish(saving = previous.saving, retryRequired = previous.retryRequired)
        requestSave()
    }

    suspend fun run(
        checkImported: suspend (File) -> Boolean,
        upload: suspend (File, suspend () -> Unit) -> Unit,
    ) = withContext(Dispatchers.IO) {
        worker.withLock {
            requestSave()
            while (true) {
                wake.receive()
                val pending = listPhotos().filterNot { PhonePhotoFiles.nasReceipt(it).isFile }
                publish(saving = pending.isNotEmpty())
                var retryRequired = false
                for (photo in pending) {
                    currentCoroutineContext().ensureActive()
                    if (!photo.isFile) continue
                    val importing = PhonePhotoFiles.nasImportMarker(photo)
                    var submitted = false
                    try {
                        if (importing.isFile) {
                            if (!checkImported(photo)) continue
                        } else {
                            upload(photo) {
                                currentCoroutineContext().ensureActive()
                                PhonePhotoFiles.beginNasImport(photo)
                                submitted = true
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: FnOsPhotoImportUncertain) {
                        continue
                    } catch (_: FnOsPhotoRejected) {
                        if (submitted) importing.delete()
                        retryRequired = true
                        continue
                    } catch (error: Exception) {
                        // 只撤销本次任务创建且被 NAS 明确拒绝的提交。无回执时只能查证。
                        if (submitted && error is FnOsException) importing.delete()
                        if (!photo.isFile) continue
                        retryRequired = true
                        break
                    }
                    // 如果写入收据失败，保留导入标记，下次只核对 NAS 上的文件。
                    try {
                        PhonePhotoFiles.completeNasImport(photo)
                    } catch (_: IOException) {
                        retryRequired = true
                    }
                    publish(saving = true)
                }
                publish(retryRequired = retryRequired)
            }
        }
    }

    @Synchronized
    private fun publish(saving: Boolean = false, retryRequired: Boolean = false) {
        val photos = listPhotos()
        val pending = photos.filterNot { PhonePhotoFiles.nasReceipt(it).isFile }
        mutableState.value = PhoneNasBackupState(
            savedCount = photos.size - pending.size,
            pendingCount = pending.size,
            verificationCount = pending.count { PhonePhotoFiles.nasImportMarker(it).isFile },
            saving = saving && pending.isNotEmpty(),
            retryRequired = retryRequired && pending.isNotEmpty(),
        )
    }
}
