/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 在后台计算图库派生数据。输入改变时取消旧任务，保留已展示的结果直到新结果就绪。 */
@Composable
internal fun <T> rememberBackgroundState(
    vararg keys: Any?,
    calculate: suspend CoroutineScope.() -> T,
): State<T?> {
    val state = remember { mutableStateOf<T?>(null) }
    LaunchedEffect(*keys) {
        state.value = withContext(Dispatchers.Default, calculate)
    }
    return state
}
