/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data.fn

/**
 * WebSocket 登录请求 id：28 位十六进制 = 8 位前置 + 16 位 backId + 4 位后缀。
 *
 * 握手第一步必须用全零 backId；登录成功后换成服务端返回的 backId。
 * 每个 API 实例单独持有生成器，重登前 [reset]，避免连接测试和图库登录互相影响。
 */
internal class FnOsReqId {

    private companion object { const val ZERO_BACK_ID = "0000000000000000" }

    @Volatile
    private var backId: String = ZERO_BACK_ID

    fun reset() {
        backId = ZERO_BACK_ID
    }

    fun setBackId(value: String) {
        if (value.length == 16) backId = value
    }

    fun next(): String = FnOsCrypto.randomHex(4) + backId + FnOsCrypto.randomHex(2)
}
