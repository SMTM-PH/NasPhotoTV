/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.transfer

import com.nasphoto.tv.data.PhoneNasBackupState
import org.junit.Assert.assertEquals
import org.junit.Test

class PhonePhotoScreenTest {
    @Test
    fun localAndSavedPhotosHaveNoPendingWarning() {
        val expected = "将移除本机接收的 2 张照片。"
        assertEquals(expected, clearPhonePhotosMessage(2, null))
        assertEquals(expected, clearPhonePhotosMessage(2, PhoneNasBackupState(savedCount = 2)))
    }

    @Test
    fun pendingWarningIncludesPhotosAwaitingVerification() {
        val state = PhoneNasBackupState(savedCount = 1, pendingCount = 2, verificationCount = 1)
        assertEquals("将移除本机接收的 3 张照片，其中 2 张尚未确认入库。", clearPhonePhotosMessage(3, state))
    }

    @Test
    fun lateUploadsAndStaleReceiptsCannotChangeTheConfirmedCount() {
        val expected = "将移除本机接收的 1 张照片。部分照片可能尚未入库。"
        assertEquals(expected, clearPhonePhotosMessage(1, PhoneNasBackupState(pendingCount = 2)))
        assertEquals(expected, clearPhonePhotosMessage(1, PhoneNasBackupState()))
    }
}
