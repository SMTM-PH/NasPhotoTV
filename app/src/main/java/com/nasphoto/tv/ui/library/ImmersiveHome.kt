/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.library

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.pixelSize
import com.nasphoto.tv.ui.common.MediaImage
import com.nasphoto.tv.ui.theme.LocalTvPalette
import com.nasphoto.tv.ui.theme.TvColor
import com.nasphoto.tv.ui.theme.TvDimen
import com.nasphoto.tv.ui.theme.TvType
import kotlinx.coroutines.launch

/** 全屏照片始终在导航及内容的下方，不参与焦点树。 */
@Composable
internal fun CinemaBackdrop(item: MediaItem, modifier: Modifier = Modifier) {
    val size = item.pixelSize()
    val isWide = size != null && size.first.toFloat() / size.second >= 1.6f
    Box(modifier.fillMaxSize().background(TvColor.Bg)) {
        Crossfade(
            targetState = item.thumbnailUrl.ifBlank { item.url } to isWide,
            animationSpec = tween(280),
            label = "cinemaPhoto",
        ) { (url, wide) ->
            Box(Modifier.fillMaxSize()) {
                if (!wide) MediaImage(url, null, Modifier.fillMaxSize().alpha(0.18f),
                    contentScale = ContentScale.Crop, targetWidth = 1280)
                MediaImage(url, null,
                    if (wide) Modifier.fillMaxSize() else Modifier.align(Alignment.CenterEnd)
                        .fillMaxHeight().fillMaxWidth(0.7f),
                    contentScale = if (wide) ContentScale.Crop else ContentScale.Fit, targetWidth = 1920)
            }
        }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
            0f to TvColor.Bg.copy(alpha = 0.96f),
            0.25f to TvColor.Bg.copy(alpha = 0.86f),
            0.5f to TvColor.Bg.copy(alpha = 0.46f),
            0.8f to Color.Transparent,
            1f to TvColor.Bg.copy(alpha = 0.08f),
        )))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to TvColor.Bg.copy(alpha = 0.68f),
            0.2f to Color.Transparent,
            0.5f to Color.Transparent,
            0.78f to TvColor.Bg.copy(alpha = 0.45f),
            1f to TvColor.Bg.copy(alpha = 0.93f),
        )))
    }
}

/**
 * 选中内容由 LibraryScreen 按 ID 保存，
 * 聚焦缩略图只更新展示数据；显式导航请求才移动焦点。
 */
@Composable
internal fun ImmersiveHome(
    collections: List<HomeCollection>,
    title: String,
    emptyMessage: String,
    selectedIndex: Int,
    onSelect: (HomeCollection) -> Unit,
    lastZone: HomeFocusZone,
    onZoneChange: (HomeFocusZone) -> Unit,
    primaryPlays: Boolean,
    onPrimaryAction: (HomeCollection) -> Unit,
    onOpenCollection: ((HomeCollection) -> Unit)?,
    secondaryLabel: String?,
    onSecondaryAction: () -> Unit,
    onDownFromStrip: (() -> Unit)?,
    contentFocus: PendingFocus,
    onUpToTopBar: () -> Unit,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
) {
    if (collections.isEmpty()) {
        EmptyImmersiveHome(
            title, emptyMessage, secondaryLabel, onSecondaryAction, contentFocus, onUpToTopBar,
            loading, error, onRetry, onZoneChange,
        )
        return
    }
    val safeIndex = selectedIndex.coerceIn(0, collections.lastIndex)
    val collection = collections[safeIndex]
    val showStrip = collections.size > 1
    val canRetry = error != null && !loading
    val primaryRequester = remember { FocusRequester() }
    val displayRequester = remember { FocusRequester() }
    val retryRequester = remember { FocusRequester() }
    val thumbnailRequesters = remember { mutableMapOf<String, FocusRequester>() }
    fun thumbnailRequester(id: String) = thumbnailRequesters.getOrPut(id) { FocusRequester() }
    val stripState = rememberLazyListState(initialFirstVisibleItemIndex = (safeIndex - 1).coerceAtLeast(0))
    val scope = rememberCoroutineScope()
    val typography = MaterialTheme.typography

    fun focusStrip() {
        scope.launch {
            stripState.scrollToItem((safeIndex - 1).coerceAtLeast(0))
            withFrameMillis { }
            runCatching { thumbnailRequester(collection.id).requestFocus() }
        }
    }

    // 此页是 contentFocus 的唯一消费者。恢复屏幕外项目时先滚动，再请求焦点。
    val token = contentFocus.token
    LaunchedEffect(token) {
        if (token == 0) return@LaunchedEffect
        val direct = contentFocus.direct
        val block = contentFocus.block
        val target = when {
            direct != null -> direct
            block?.first == BLOCK_CONTENT -> when (lastZone) {
                HomeFocusZone.OPEN -> primaryRequester
                HomeFocusZone.ALBUMS, HomeFocusZone.SMART ->
                    if (secondaryLabel != null) displayRequester else primaryRequester
                HomeFocusZone.STRIP -> if (showStrip) {
                    stripState.scrollToItem((safeIndex - 1).coerceAtLeast(0))
                    withFrameMillis { }
                    thumbnailRequester(collection.id)
                } else primaryRequester
            }
            else -> null
        }
        if (target != null) {
            repeat(3) {
                if (runCatching { target.requestFocus() }.isSuccess) {
                    contentFocus.consume(token)
                    return@LaunchedEffect
                }
                withFrameMillis { }
            }
        }
        contentFocus.consume(token)
    }
    // 选中改变可滚动胶片条，但不会触发 requestFocus 或打断上方操作。
    LaunchedEffect(collection.id, showStrip) {
        if (showStrip) scrollRowTo(stripState, safeIndex)
    }
    val onDownToStrip = if (showStrip) ::focusStrip else null
    val onUpFromActions: () -> Unit = {
        if (canRetry) retryRequester.requestFocus() else onUpToTopBar()
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxWidth < 1500.dp || maxHeight < 720.dp
        val titleSize = when {
            maxWidth < 1200.dp -> TvType.CinemaCompactDisplay
            compact -> TvType.Display
            else -> TvType.CinemaDisplay
        }
        val thumbnailWidth = ((maxWidth - TvDimen.ScreenPadding * 2 -
            TvDimen.CinemaRailInset * 2 - TvDimen.SpaceS * 4) / 5).coerceAtLeast(144.dp)
        val thumbnailHeight = thumbnailWidth * 0.56f
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth(if (compact) 0.62f else 0.55f)
                        .padding(start = TvDimen.ScreenPadding, end = TvDimen.SpaceM)
                        .padding(top = if (compact) TvDimen.SpaceXs else TvDimen.SpaceXl),
                ) {
                    Text(collection.title, color = TvColor.TextPrimary,
                        style = typography.displayLarge, fontSize = titleSize,
                        lineHeight = titleSize * 1.14f,
                        maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
                    if (collection.subtitle.isNotBlank()) {
                        Spacer(Modifier.height(TvDimen.SpaceXs))
                        Text(collection.subtitle, color = TvColor.TextSecondary,
                            style = typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (canRetry) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("部分内容读取失败", color = TvColor.Warn, fontSize = TvType.Caption,
                                modifier = Modifier.padding(end = TvDimen.SpaceS))
                            DetailAction("重试", focusRequester = retryRequester,
                                modifier = Modifier.verticalNav(onUpToTopBar, { primaryRequester.requestFocus() }),
                                onClick = { primaryRequester.requestFocus(); onRetry() })
                        }
                    }
                    Spacer(Modifier.height(if (compact) TvDimen.SpaceM else TvDimen.SpaceL))
                    Row(horizontalArrangement = Arrangement.spacedBy(TvDimen.SpaceM),
                        verticalAlignment = Alignment.CenterVertically) {
                        CinemaAction(
                            label = if (primaryPlays) "放映" else "查看",
                            icon = if (primaryPlays) Icons.Outlined.PlayArrow else Icons.Outlined.Collections,
                            focusRequester = primaryRequester,
                            onClick = { onPrimaryAction(collection) },
                            onFocus = { onZoneChange(HomeFocusZone.OPEN) },
                            onUp = onUpFromActions,
                            onDown = onDownToStrip,
                        )
                        if (secondaryLabel != null) {
                            CinemaAction(secondaryLabel, Icons.Outlined.Collections, displayRequester,
                                onSecondaryAction, { onZoneChange(HomeFocusZone.ALBUMS) }, onUpFromActions, onDownToStrip)
                        }
                    }
                }
            }
            if (!showStrip) return@Column
            Spacer(Modifier.height(if (compact) TvDimen.SpaceXs else TvDimen.SpaceM))
            Box(Modifier.fillMaxWidth().padding(horizontal = TvDimen.ScreenPadding)
                .clip(RoundedCornerShape(TvDimen.RadiusM)).background(TvColor.CinemaPanel)) {
                LazyRow(
                    state = stripState,
                    contentPadding = PaddingValues(horizontal = TvDimen.CinemaRailInset,
                        vertical = TvDimen.SpaceS),
                    horizontalArrangement = Arrangement.spacedBy(TvDimen.SpaceS),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    itemsIndexed(collections, key = { _, media -> media.id }) { index, media ->
                        val selected = index == safeIndex
                        val shape = RoundedCornerShape(TvDimen.CinemaThumbnailRadius)
                        TvFocusBox(
                            focusRequester = thumbnailRequester(media.id), cornerRadiusDp = 8,
                            focusedScale = 1.04f,
                            onFocusChanged = { focused -> if (focused) {
                                onZoneChange(HomeFocusZone.STRIP)
                                onSelect(media)
                            } },
                            onConfirm = { (onOpenCollection ?: onPrimaryAction)(media) },
                            onUp = { primaryRequester.requestFocus() },
                            onDown = onDownFromStrip,
                            modifier = Modifier.width(thumbnailWidth).height(thumbnailHeight)
                                .semantics(mergeDescendants = true) {
                                    this.selected = selected
                                    role = Role.Button
                                }
                                .clip(shape)
                                .border(if (selected) 1.dp else 0.dp,
                                    if (selected) TvColor.Accent else Color.Transparent, shape),
                        ) {
                            Box(Modifier.fillMaxSize().blockPointer()) {
                                MediaImage(media.cover.thumbnailUrl.ifBlank { media.cover.url }, null,
                                    Modifier.fillMaxSize(), targetWidth = 640)
                                Text(
                                    media.title, color = TvColor.TextPrimary, style = typography.titleMedium,
                                    modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                                        .background(TvColor.Bg.copy(alpha = 0.8f)).padding(TvDimen.SpaceXs),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(TvDimen.SpaceXs))
        }
    }
}

@Composable
private fun CinemaAction(
    label: String, icon: ImageVector, focusRequester: FocusRequester,
    onClick: () -> Unit, onFocus: () -> Unit, onUp: () -> Unit, onDown: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(TvDimen.RadiusS)
    val background = if (LocalTvPalette.current.isLight) TvColor.Surface else TvColor.CinemaPanel
    TvFocusBox(focusRequester = focusRequester, cornerRadiusDp = 10,
        focusedScale = 1.025f, onConfirm = onClick, onUp = onUp, onDown = onDown,
        onFocusChanged = { if (it) onFocus() },
        modifier = Modifier.height(TvDimen.ControlHeight)
            .semantics(mergeDescendants = true) { role = Role.Button }
            .clip(shape)
            .background(background)
            .padding(horizontal = TvDimen.SpaceM)) { focused ->
        val contentColor = if (focused) TvColor.Accent else TvColor.TextPrimary
        Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TvDimen.SpaceXs)) {
            Icon(icon, null, tint = contentColor, modifier = Modifier.size(TvDimen.IconSize))
            Text(label, color = contentColor,
                style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun EmptyImmersiveHome(
    title: String,
    emptyMessage: String,
    secondaryLabel: String?,
    onSecondaryAction: () -> Unit,
    contentFocus: PendingFocus,
    onUp: () -> Unit,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onZoneChange: (HomeFocusZone) -> Unit,
) {
    val displayRequester = remember { FocusRequester() }
    val retryRequester = remember { FocusRequester() }
    val canRetry = error != null && !loading
    ConsumeBlockRequest(contentFocus, BLOCK_CONTENT) {
        when {
            secondaryLabel != null -> displayRequester
            canRetry -> retryRequester
            else -> {
                onUp()
                null
            }
        }
    }
    Column(Modifier.fillMaxSize().padding(TvDimen.ScreenPadding),
        verticalArrangement = Arrangement.Center) {
        Text(title, color = TvColor.TextPrimary, style = MaterialTheme.typography.displayLarge)
        Spacer(Modifier.height(TvDimen.SpaceS))
        Text(
            when {
                loading -> "正在加载…"
                error != null -> error
                else -> emptyMessage
            },
            color = TvColor.TextSecondary, fontSize = TvType.Body,
        )
        Spacer(Modifier.height(TvDimen.SpaceM))
        Row(horizontalArrangement = Arrangement.spacedBy(TvDimen.SpaceM)) {
            if (secondaryLabel != null) {
                CinemaAction(secondaryLabel, Icons.Outlined.Collections, displayRequester,
                    onSecondaryAction, { onZoneChange(HomeFocusZone.ALBUMS) }, onUp)
            }
            if (canRetry) {
                DetailAction("重试", focusRequester = retryRequester, modifier = Modifier.verticalNav(onUp = onUp),
                    onClick = {
                        if (secondaryLabel != null) displayRequester.requestFocus() else onUp()
                        onRetry()
                    })
            }
        }
    }
}

// SMART 保留给仍保存着旧版「浏览全部」焦点的 Activity 状态。
internal enum class HomeFocusZone { OPEN, ALBUMS, STRIP, SMART }
