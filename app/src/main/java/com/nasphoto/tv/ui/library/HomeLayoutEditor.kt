/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.tooling.preview.Preview
import com.nasphoto.tv.data.HomeLayout
import com.nasphoto.tv.data.HomeSection
import com.nasphoto.tv.ui.theme.NasPhotoTvTheme
import com.nasphoto.tv.ui.theme.TvColor
import com.nasphoto.tv.ui.theme.TvDimen
import com.nasphoto.tv.ui.theme.TvType

/** 草稿只在确定保存时写回。移动栏目时焦点随栏目走，连续按左、右即可调整排序。 */
@Composable
internal fun HomeLayoutEditor(layout: HomeLayout, onSave: (HomeLayout) -> Unit, onCancel: () -> Unit) {
    var draft by remember(layout) { mutableStateOf(layout) }
    val rows = remember { HomeSection.entries.associateWith { FocusRequester() } }
    val save = remember { FocusRequester() }
    var lastSection by remember { mutableStateOf(layout.order.first()) }
    var warn by remember { mutableStateOf(false) }
    BackHandler(onBack = onCancel)
    LaunchedEffect(Unit) { rows.getValue(lastSection).requestFocus() }

    Column(
        Modifier.fillMaxSize().background(TvColor.Bg)
            .padding(horizontal = TvDimen.ScreenPadding, vertical = TvDimen.SpaceM),
        verticalArrangement = Arrangement.spacedBy(TvDimen.SpaceS, Alignment.CenterVertically),
    ) {
        Text("自定义首页", color = TvColor.TextPrimary, fontSize = TvType.Section, maxLines = 1)
        Text(
            if (warn) "请至少保留一个显示的栏目" else "上下选择栏目   ·   确认显示或隐藏   ·   左右调整显示顺序   ·   第 1 位优先打开",
            color = if (warn) TvColor.Warn else TvColor.TextSecondary, fontSize = TvType.Caption, maxLines = 1,
        )
        draft.order.forEachIndexed { index, section ->
            key(section) {
                val visible = section in draft.visible
                val rank = draft.sections.indexOf(section) + 1
                TvFocusBox(
                    focusRequester = rows.getValue(section),
                    focusedScale = TvDimen.FocusScaleHero,
                    cornerRadiusDp = TvDimen.RadiusS.value.toInt(),
                    onFocusChanged = { if (it) { lastSection = section; warn = false } },
                    onUp = {
                        draft.order.getOrNull(index - 1)?.let { rows.getValue(it).requestFocus() }
                    },
                    onDown = {
                        val next = draft.order.getOrNull(index + 1)
                        (next?.let(rows::getValue) ?: save).requestFocus()
                    },
                    onConfirm = {
                        val next = draft.toggle(section)
                        warn = next == draft
                        draft = next
                    },
                    modifier = Modifier.fillMaxWidth().height(TvDimen.CinemaHeaderHeight)
                        .onPreviewKeyEvent { event ->
                            val direction = when (event.key) {
                                Key.DirectionLeft -> -1
                                Key.DirectionRight -> 1
                                else -> return@onPreviewKeyEvent false
                            }
                            if (event.type == KeyEventType.KeyDown) draft = draft.move(section, direction)
                            true
                        }
                        .semantics(mergeDescendants = true) {
                            role = Role.Checkbox
                            toggleableState = ToggleableState(visible)
                        },
                ) { focused ->
                    Row(
                        Modifier.fillMaxSize()
                            .background(if (focused) TvColor.SurfaceHigh else TvColor.Surface, RoundedCornerShape(TvDimen.RadiusS))
                            .padding(horizontal = TvDimen.SpaceM),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(TvDimen.SpaceM),
                    ) {
                        Text(section.label, color = TvColor.TextPrimary, fontSize = TvType.Body, modifier = Modifier.weight(1f))
                        if (focused) {
                            Text(
                                when {
                                    !visible -> "按确定显示后可排序"
                                    draft.sections.size == 1 -> "显示其他栏目后可排序"
                                    rank == 1 -> "降低优先级 →"
                                    rank == draft.sections.size -> "← 提高优先级"
                                    else -> "← 提高优先级    降低优先级 →"
                                },
                                color = TvColor.TextSecondary, fontSize = TvType.Caption,
                            )
                        }
                        Text(
                            if (visible) "第 $rank 位显示" else "已隐藏",
                            color = if (visible) TvColor.Accent else TvColor.TextSecondary, fontSize = TvType.Label,
                        )
                    }
                }
            }
        }
        val backToRows = Modifier.verticalNav(onUp = { rows.getValue(lastSection).requestFocus() })
        Row(horizontalArrangement = Arrangement.spacedBy(TvDimen.SpaceM)) {
            DetailAction("保存并返回", backToRows, save) { onSave(draft) }
            DetailAction("恢复默认", backToRows) { draft = HomeLayout.Default; warn = false }
            DetailAction("取消", backToRows, onClick = onCancel)
        }
    }
}

@Preview(widthDp = 1920, heightDp = 1080)
@Composable
private fun HomeLayoutEditorPreview() {
    NasPhotoTvTheme { HomeLayoutEditor(HomeLayout.Default, {}, {}) }
}
