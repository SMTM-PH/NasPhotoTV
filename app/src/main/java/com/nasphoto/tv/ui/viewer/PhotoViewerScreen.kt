/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.viewer

import android.content.Context
import android.graphics.drawable.Drawable
import com.nasphoto.tv.ui.common.SlideshowMusicEffect
import com.nasphoto.tv.data.SettingsStore
import com.nasphoto.tv.data.SlideshowProfile
import com.nasphoto.tv.data.SlideshowProfile.Frame
import com.nasphoto.tv.data.ViewerPhotoQuality
import com.nasphoto.tv.data.model.ScreensaverSettings.SlideshowTransition

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.focusable
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil.request.SuccessResult
import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType
import com.nasphoto.tv.data.model.isPanoramaPhoto
import com.nasphoto.tv.data.model.pixelSize
import com.nasphoto.tv.ui.common.LivePhotoVideo
import com.nasphoto.tv.ui.common.MediaImage
import com.nasphoto.tv.ui.common.MediaPlaceholder
import com.nasphoto.tv.ui.common.LocalNasMedia
import com.nasphoto.tv.ui.common.NasImageLoader
import com.nasphoto.tv.ui.theme.NasPhotoTvTheme
import com.nasphoto.tv.ui.theme.TvColor
import com.nasphoto.tv.ui.theme.TvDimen
import com.nasphoto.tv.ui.theme.TvType
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate

/** 控制栏无操作自动隐藏时长 */
private const val ChromeAutoHideMs = 3000L

/**
 * 左上角相片信息面板的自动隐藏时长。
 * 它比底部控制栏更早收起：用户打开照片是来看图的，这块信息（来源/拍摄/标题/序号）
 * 面积不小、又压在画面左上，停留 3 秒明显挡图。1.5 秒足够扫一眼，需要细看按 UP 展开会常驻。
 * 底部工具条仍保持 [ChromeAutoHideMs]，否则遥控器还没按到「下一张」就消失了。
 */
private const val HudAutoHideMs = 1500L

private const val PhotoLoadTimeoutMs = 8_000L
private const val PhotoLoadHintDelayMs = 600L

/** 放大平移的步进（0.5 倍：一次方向键平移半张图） */
private const val PanStep = 0.5f

/** 放大查看的固定倍率：2× 时画面正好外扩一屏，±0.5 的平移量不会露出黑边 */
private const val ZoomFactor = 2f

/** 全屏舞台按 1080p 电视请求解码尺寸（竖屏素材以高度为准，Coil 会保比例降采样） */
private const val FullScreenTargetWidth = 1920

/** 全景平移步长：一次方向键挪三分之一屏 */
private const val PanoramaStep = 0.33f

/** 全景横向细节多，按 4K 宽度请求解码 */
private const val PanoramaTargetWidth = 4096

/** 图片区背景：固定暗场常量，不随外观模式变化（顶层 val 不能读 TvColor）。 */
private val StageBackground = Brush.verticalGradient(
    listOf(Color(0xFF06131E), Color(0xFF0E1016), Color(0xFF06131E)),
)

/** 控制栏浮层的 Scrim：图片铺满整屏时，保证信息条 / 按钮 / 胶片条上的文字依然清晰可读 */
private val ChromeScrim = Brush.verticalGradient(
    0.0f to Color.Transparent,
    0.28f to Color.Black.copy(alpha = 0.55f),
    0.62f to Color.Black.copy(alpha = 0.88f),
    1.0f to Color(0xFF06131E),
)

private data class PageRequest(
    val index: Int,
    val item: MediaItem,
    val direction: Int,
    val quality: ViewerPhotoQuality,
)

private data class StageFrame(
    val item: MediaItem,
    val quality: ViewerPhotoQuality,
    val motion: SlideshowTransition,
    val image: Drawable? = null,
)

/** 保留解码结果供舞台直接绘制，即使这张图超过 Coil 的内存缓存额度。 */
private suspend fun decodeStageImage(context: Context, media: NasImageLoader, item: MediaItem): Drawable? {
    if (item.url.isBlank()) return null
    val target = if (item.isPanoramaPhoto()) PanoramaTargetWidth else FullScreenTargetWidth
    val request = media.request(context, item.url)
        .size(target)
        .build()
    return withTimeoutOrNull(PhotoLoadTimeoutMs) {
        (media.get(context).execute(request) as? SuccessResult)?.drawable
    }
}

/**
 * ================= 全屏图片浏览器（原 viewer-dev，现由 viewer-fixer 维护） =================
 *
 * 遥控器交互总览（图片全屏优先，信息都是瞬态浮层）：
 * ┌ 图片区（默认焦点在这里，整屏即画框）
 * │   LEFT / RIGHT 或 PREV/NEXT    上一张 / 下一张（带方向滑动动画，首尾循环）
 * │   ENTER                        视频 -> onOpenVideo；图片 -> 切换浮层显隐
 * │   UP                           展开 / 收起详细信息（尺寸、文件、ID）
 * │   DPAD_DOWN                    进入工具按钮行（同时弹出控制栏）
 * │   放大模式下 LEFT RIGHT UP DOWN 以 0.5 倍步进平移画面
 * ├ 按钮行（焦点在按钮之间自由移动）
 * │   LEFT RIGHT 工具之间移动；UP 回到图片区；ENTER 触发；BACK 关闭
 * └ 全局
 *      BACK                       关闭浏览器
 *      PLAY_PAUSE                 幻灯片播放/暂停
 *      任意方向键                  立刻暂停幻灯片
 *      任意按键                    重新显示控制栏（且同一个 key 事件继续执行原动作，不被吞掉）
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalAnimationApi::class)
@Composable
fun PhotoViewerScreen(
    items: List<MediaItem>,
    initialIndex: Int,
    contextTitle: String,
    onClose: () -> Unit,
    onOpenVideo: (MediaItem, List<MediaItem>) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    startSlideshow: Boolean = false,
    slideshowProfile: SlideshowProfile? = null,
) {
    // ---- 空列表直接退出（不能崩） ----
    LaunchedEffect(items.isEmpty()) {
        if (items.isEmpty()) onClose()
    }
    if (items.isEmpty()) {
        Box(modifier.fillMaxSize().background(TvColor.Bg))
        return
    }

    val slideshowSettings = slideshowProfile ?: SlideshowProfile.from(SettingsStore.screensaver)
    val slideshowIntervalMs = slideshowSettings.intervalSec * 1_000
    val state = rememberPhotoViewerState(items = items, initialIndex = initialIndex, startSlideshow = startSlideshow)
    // 幻灯片播放时循环播放背景音乐（无音乐文件时自动静默）
    SlideshowMusicEffect(active = state.slideshowPlaying, profile = slideshowSettings)
    val filmState = rememberLazyListState()
    val imageFocus = remember { FocusRequester() }
    val tabFocus = remember { FocusRequester() }

    val currentOnClose by rememberUpdatedState(onClose)
    val currentOnOpenVideo by rememberUpdatedState(onOpenVideo)

    /**
     * 控制栏里的按钮 / 胶片条是否持有焦点：此时左右键交给 Compose 焦点系统处理，
     * 且 3 秒自动隐藏暂停（别把用户正在操作的按钮藏掉）。舞台自身不算。
     * 用布尔而非计数：onFocusChanged 首次回调会带一个初始 false，计数会减成负数。
     */
    var toolbarHasFocus by remember { mutableStateOf(false) }
    var filmHasFocus by remember { mutableStateOf(false) }
    val inToolbar = toolbarHasFocus || filmHasFocus

    // ---- 进入页面：焦点落到图片区 ----
    LaunchedEffect(Unit) {
        runCatching { imageFocus.requestFocus() }
    }

    // ---- 翻页后把焦点留在图片区 ----
    // AnimatedContent 换页会销毁旧舞台节点：若焦点正好在旧节点上，Compose 会把它丢给
    // 控制栏第一个按钮，之后左右键变成在按钮之间移动，看图就「卡住」了。
    // 工具栏主动翻页时（焦点在按钮行）不抢，避免用户按完「下一张」焦点又跳回画面。
    LaunchedEffect(state.index) {
        if (inToolbar) return@LaunchedEffect
        repeat(2) { withFrameMillis {} }
        runCatching { imageFocus.requestFocus() }
    }

    // ---- 下键 / TAB / MENU 进工具行 ----
    // 控制栏刚弹出的那几帧里 AnimatedVisibility 还没组合出按钮节点，等两帧再抢焦点，
    // 否则 requestFocus 必然抛异常（这正是「按下键进不去工具行」的原因）。
    var toolbarEnter by remember { mutableIntStateOf(0) }
    var filmEnter by remember { mutableIntStateOf(0) }
    var controlsInteraction by remember { mutableIntStateOf(0) }
    var photoHint by remember { mutableIntStateOf(0) }
    var pendingPage by remember { mutableStateOf<PageRequest?>(null) }
    var failedPage by remember { mutableStateOf<PageRequest?>(null) }
    var preparedFrame by remember { mutableStateOf<StageFrame?>(null) }
    var loadingPage by remember { mutableStateOf<PageRequest?>(null) }
    var pageError by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val media = LocalNasMedia.current
    val quality = SettingsStore.photoQuality
    val transitions = remember(slideshowSettings.transition) { SlideshowTransitions(slideshowSettings.transition) }

    fun showPage(
        request: PageRequest,
        decodedImage: Drawable? = null,
        motion: SlideshowTransition = slideshowSettings.transition,
    ) {
        failedPage = null
        if (request.quality != quality) SettingsStore.updatePhotoQuality(request.quality)
        preparedFrame = StageFrame(request.item, request.quality, motion, decodedImage)
        state.showPage(request.index, request.direction)
    }

    // 复用翻页的解码与超时逻辑。切换失败保留当前画面和原来的偏好。
    fun toggleQuality() {
        val item = state.current ?: return
        state.pauseSlideshow()
        failedPage = null
        pageError = null
        val next = quality.other()
        if (item.thumbnailUrl == item.url) {
            // RAW 的两个地址可能是同一张 NAS 预览，避免重复解码。
            pendingPage = null
            preparedFrame = preparedFrame?.takeIf { it.item == item }?.copy(quality = next)
            SettingsStore.updatePhotoQuality(next)
            pageError = "这张照片只有一种画质，后续优先使用${next.label}"
        } else {
            pendingPage = if (pendingPage?.quality == next) null else PageRequest(state.index, item, 0, next)
        }
    }

    fun requestPage(index: Int, direction: Int) {
        val item = state.items.getOrNull(index) ?: return
        state.pauseSlideshow()
        failedPage = null
        pageError = null
        if (index == state.index) {
            pendingPage = null
            return
        }
        val request = PageRequest(index, item, direction, quality)
        if (item.type == MediaType.PHOTO) {
            pendingPage = request
        } else {
            pendingPage = null
            showPage(request)
        }
        photoHint += 1
    }

    fun stepPage(direction: Int) {
        val count = state.items.size
        if (count == 0) return
        val requested = pendingPage ?: failedPage
        val from = requested?.takeIf { state.items.getOrNull(it.index) == it.item }?.index ?: state.index
        requestPage((from + direction).mod(count), direction)
    }

    fun pickPage(index: Int) = requestPage(index, if (index > state.index) 1 else -1)

    LaunchedEffect(pendingPage, state.slideshowPlaying) {
        val request = pendingPage ?: return@LaunchedEffect
        if (state.slideshowPlaying) {
            pendingPage = null
            return@LaunchedEffect
        }
        val image = decodeStageImage(context, media, request.quality.forDisplay(request.item))
        if (pendingPage != request || state.slideshowPlaying) return@LaunchedEffect
        pendingPage = null
        if (state.items.getOrNull(request.index) != request.item) return@LaunchedEffect
        if (image != null) {
            showPage(request, image)
        } else if (request.quality != quality) {
            pageError = "暂时无法读取${request.quality.label}，已保留当前画质"
        } else {
            failedPage = request
            pageError = "这张照片的${quality.label}暂时无法读取"
        }
    }
    LaunchedEffect(pendingPage) {
        loadingPage = null
        val request = pendingPage ?: return@LaunchedEffect
        delay(PhotoLoadHintDelayMs)
        loadingPage = request
    }
    LaunchedEffect(pageError) {
        if (pageError != null) {
            delay(2_500)
            pageError = null
        }
    }
    LaunchedEffect(toolbarEnter) {
        if (toolbarEnter == 0) return@LaunchedEffect
        repeat(2) { withFrameMillis {} }
        runCatching { tabFocus.requestFocus() }
    }

    // 初次进入保持纯净；主动翻图只短暂显示标题与日期，不弹出整组工具。
    var hudVisible by remember { mutableStateOf(false) }
    LaunchedEffect(state.chromeVisible, state.index, state.infoExpanded, photoHint, state.slideshowPlaying) {
        hudVisible = state.infoExpanded || state.chromeVisible || (photoHint > 0 && !state.slideshowPlaying)
        if (hudVisible && !state.infoExpanded) {
            delay(HudAutoHideMs)
            hudVisible = false
        }
    }

    // 三秒无操作后收起工具。工具或胶片条持有焦点时始终保留可见焦点。
    LaunchedEffect(state.chromeVisible, state.infoExpanded, inToolbar, controlsInteraction) {
        if (!state.chromeVisible) return@LaunchedEffect
        delay(ChromeAutoHideMs)
        if (!inToolbar && !state.infoExpanded) state.hideChromeIfIdle()
    }

    // Home 只取消当前轮计时和解码，保留播放意图。回到前台后从当前照片重新计满一个间隔。
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, state.slideshowPlaying, slideshowIntervalMs, quality, transitions) {
        if (!state.slideshowPlaying) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            state.runSlideshow(
                intervalMs = slideshowIntervalMs.toLong(),
                decode = { item -> decodeStageImage(context, media, quality.forDisplay(item)) },
            ) { index, item, image ->
                showPage(PageRequest(index, item, direction = 1, quality = quality), image, transitions.next())
            }
        }
    }

    // ---- 全局按键：返回、播放和空闲计时；方向键不再自动弹出工具 ----
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(TvColor.Bg)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                controlsInteraction += 1
                if (event.key == Key.DirectionLeft || event.key == Key.DirectionRight ||
                    event.key == Key.DirectionUp || event.key == Key.DirectionDown) {
                    state.pauseSlideshow()
                }

                when (event.key) {
                    Key.Back, Key.Escape -> {
                        currentOnClose()
                        true
                    }

                    Key.MediaPlayPause -> { state.toggleSlideshow(); true }
                    Key.MediaPlay -> {
                        if (!state.slideshowPlaying) state.toggleSlideshow()
                        true
                    }
                    Key.MediaPause -> { state.pauseSlideshow(); true }

                    else -> false
                }
            },
    ) {
        // ================= 全屏舞台：整屏都是画框，信息只以浮层出现 =================
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(StageBackground),
            contentAlignment = Alignment.Center,
        ) {
            // 动画期间每一帧都有自己的媒体项和已解码图像，独立于正在变化的索引。
            AnimatedContent(
                targetState = state.current?.let { item ->
                    preparedFrame?.takeIf { it.item == item && it.quality == quality }
                        ?: StageFrame(item, quality, slideshowSettings.transition)
                },
                // 固定成屏幕大小：AnimatedContent 默认按内容测量，全景舞台比屏幕宽时
                // 会把整个 Stage 撑大，舞台内的坐标随之偏移。
                modifier = Modifier.fillMaxSize(),
                transitionSpec = {
                    if (state.slideshowPlaying) {
                        slideshowTransition(targetState?.motion ?: slideshowSettings.transition)
                    } else {
                        // 手动翻页：按切换方向从左右滑入滑出 + 淡入
                        val d = if (state.direction >= 0) 1 else -1
                        val spec = tween<androidx.compose.ui.unit.IntOffset>(durationMillis = 320, easing = FastOutSlowInEasing)
                        (slideInHorizontally(spec) { w -> d * w / 3 } + fadeIn(tween(220)))
                            .togetherWith(
                                slideOutHorizontally(spec) { w -> -d * w / 3 } + fadeOut(tween(160)),
                            )
                    }
                },
                contentAlignment = Alignment.Center,
                contentKey = { it?.item },
                label = "viewerSlide",
            ) { frame ->
                if (frame == null) return@AnimatedContent
                val item = frame.item
                val photoFrame = if (state.slideshowPlaying && !state.zoomed && item.type == MediaType.PHOTO) {
                    slideshowSettings.frame
                } else {
                    Frame.NONE
                }
                val aspectRatio = frame.image?.let { image ->
                    val width = image.intrinsicWidth
                    val height = image.intrinsicHeight
                    if (width > 0 && height > 0) width.toFloat() / height else null
                } ?: item.pixelSize()?.let { (width, height) -> width.toFloat() / height } ?: (16f / 9f)
                SlideshowPhotoFrame(photoFrame, aspectRatio, Modifier.fillMaxSize()) {
                    ShowcaseZoom(
                        enabled = state.slideshowPlaying && !state.zoomed &&
                            frame.motion == SlideshowTransition.SHOWCASE,
                        key = item.id,
                        intervalMs = slideshowIntervalMs,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        StageContent(
                            item = remember(item, frame.quality) { frame.quality.forDisplay(item) },
                            decodedImage = frame.image,
                            onDecoded = if (photoFrame != Frame.NONE && frame.image == null) {
                                { drawable ->
                                    if (state.slideshowPlaying && state.current == item) {
                                        preparedFrame = frame.copy(image = drawable)
                                    }
                                }
                            } else {
                                null
                            },
                            active = item == state.current,
                            state = state,
                            fitPanorama = photoFrame != Frame.NONE,
                            imageFocus = imageFocus,
                            onOpenVideo = { currentOnOpenVideo(item, items) },
                            onToggleChrome = { state.toggleChrome() },
                            onPauseSlideshow = { state.pauseSlideshow() },
                            onNext = { stepPage(1) },
                            onPrev = { stepPage(-1) },
                            onEnterToolbar = {
                                state.showChrome()
                                toolbarEnter += 1
                            },
                            onToggleInfo = { state.toggleInfo() },
                            onFocusChanged = { },
                            inToolbar = { inToolbar },
                        )
                    }
                }
            }

            // ================= 左上浮层：LIVE 徽标常驻，其余信息随控制栏出现 =================
            ViewerHud(
                state = state,
                contextTitle = contextTitle,
                visible = hudVisible,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = TvDimen.ScreenPadding, top = TvDimen.SpaceL),
            )

            // ================= 右上：幻灯片状态 =================
            if (state.chromeVisible) SlideshowIndicator(
                state = state,
                intervalMs = slideshowIntervalMs,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = TvDimen.ScreenPadding, top = TvDimen.SpaceM),
            )

            // ================= 右上其下：实况播放提示 =================
            if (state.livePlaying) Text(
                text = "实况播放中 · 播完自动回到静态",
                fontSize = TvType.Tiny,
                color = TvColor.TextSecondary,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = TvDimen.ScreenPadding, top = TvDimen.SpaceL + TvDimen.SpaceL),
            )
            val photoLoadMessage = pageError ?: "正在读取照片…".takeIf {
                pendingPage != null && loadingPage == pendingPage
            }
            if (photoLoadMessage != null) Text(
                text = photoLoadMessage,
                color = TvColor.TextPrimary,
                fontSize = TvType.Caption,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = TvDimen.SpaceL)
                    .background(TvColor.BgElevated, RoundedCornerShape(TvDimen.RadiusM))
                    .padding(horizontal = TvDimen.SpaceM, vertical = TvDimen.SpaceS)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }

        // ================= 底部浮层（按钮行 + 胶片条） =================
        // 浮层是瞬时的（3 秒自动隐藏 / 确认键切换），全屏图片只在需要操作时被暂时盖住。
        AnimatedVisibilityCompat(
            visible = state.chromeVisible,
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(ChromeScrim)
                    .padding(top = TvDimen.SpaceL),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = TvDimen.ScreenPadding)
                        .onFocusChanged { toolbarHasFocus = it.hasFocus },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ViewerToolBar(
                        state = state,
                        photoQualityLabel = pendingPage?.quality?.takeIf { it != quality }?.let {
                            "切换${it.label}…"
                        } ?: "画质 · ${quality.label}",
                        onTogglePhotoQuality = ::toggleQuality,
                        onToggleInfo = { state.pauseSlideshow(); state.toggleInfo() },
                        onToggleStar = { state.toggleStar() },
                        onToggleSlideshow = {
                            state.toggleSlideshow()
                            if (state.slideshowPlaying) runCatching { imageFocus.requestFocus() }
                        },
                        onToggleZoom = {
                            state.pauseSlideshow()
                            state.toggleZoom()
                            runCatching { imageFocus.requestFocus() }
                        },
                        onClose = { currentOnClose() },
                        onOpenVideo = { state.current?.let { currentOnOpenVideo(it, items) } },
                        onReturnToImage = { runCatching { imageFocus.requestFocus() } },
                        onEnterFilmStrip = { filmEnter += 1 },
                        tabFocus = tabFocus,
                    )
                }
                Spacer(Modifier.height(TvDimen.SpaceXs))
                FilmStrip(
                    state = state,
                    listState = filmState,
                    onSelect = ::pickPage,
                    onConfirm = { idx ->
                        pickPage(idx)
                        state.hideAllChrome()
                        runCatching { imageFocus.requestFocus() }
                    },
                    enterToken = filmEnter,
                    onReturnToToolbar = { toolbarEnter += 1 },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(80.dp)
                        .onFocusChanged { filmHasFocus = it.hasFocus },
                )
                Spacer(Modifier.height(TvDimen.SpaceM))
            }
        }


    }
}

// ---------------------------------------------------------------------------
// 舞台内容：图片（全屏 Fit / 2× 放大平移）或视频封面
// ---------------------------------------------------------------------------

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun StageContent(
    item: MediaItem,
    decodedImage: Drawable?,
    onDecoded: ((Drawable) -> Unit)?,
    active: Boolean,
    state: PhotoViewerState,
    fitPanorama: Boolean,
    imageFocus: FocusRequester,
    onOpenVideo: () -> Unit,
    onToggleChrome: () -> Unit,
    onPauseSlideshow: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onEnterToolbar: () -> Unit,
    onToggleInfo: () -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    inToolbar: () -> Boolean,
) {
    val zoomed = active && state.zoomed
    val stage = Modifier
        .fillMaxSize()
        .then(if (active) Modifier.focusRequester(imageFocus) else Modifier)
        .onFocusChanged { onFocusChanged(it.isFocused) }
        .focusable()
        .onPreviewKeyEvent { event ->
            if (!active || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (event.key) {
                Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown,
                Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Tab, Key.Menu,
                -> Unit
                else -> return@onPreviewKeyEvent false
            }
            // 焦点在按钮行时，方向键交给 Compose 焦点系统（让按钮之间能走）
            if (inToolbar() && event.key != Key.DirectionCenter &&
                event.key != Key.Enter && event.key != Key.NumPadEnter &&
                event.key != Key.Tab && event.key != Key.Menu
            ) {
                return@onPreviewKeyEvent false
            }

            // 任意方向键：暂停幻灯片（同一按键继续执行切换动作）
            if (event.key == Key.DirectionLeft || event.key == Key.DirectionRight ||
                event.key == Key.DirectionUp || event.key == Key.DirectionDown
            ) {
                onPauseSlideshow()
            }

            if (item.isVideo()) {
                // 视频：ENTER 打开播放器；左右仍可切到上一张/下一张（不能被视频卡住）。
                // 必须 return：否则同一个按键会继续落到下面的图片分支，一次 LEFT 跳两张。
                return@onPreviewKeyEvent when (event.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        onOpenVideo()
                        true
                    }

                    Key.DirectionLeft -> {
                        onPrev()
                        true
                    }

                    Key.DirectionRight -> {
                        onNext()
                        true
                    }

                    Key.DirectionDown -> {
                        onEnterToolbar()
                        true
                    }

                    Key.DirectionUp -> true
                    else -> false
                }
            }

            // 全景：左右键在画面内平移，贴边后再切上一张/下一张（不把用户卡住）
            val panoramic = item.isPanoramaPhoto()
            when (event.key) {
                Key.DirectionLeft -> {
                    when {
                        panoramic -> if (!state.panPanorama(-PanoramaStep)) onPrev()
                        zoomed -> state.panBy(-PanStep, 0f)
                        else -> onPrev()
                    }
                    true
                }

                Key.DirectionRight -> {
                    when {
                        panoramic -> if (!state.panPanorama(PanoramaStep)) onNext()
                        zoomed -> state.panBy(PanStep, 0f)
                        else -> onNext()
                    }
                    true
                }

                Key.DirectionUp -> {
                    if (zoomed && !panoramic) state.panBy(0f, -PanStep) else onToggleInfo()
                    true
                }

                Key.DirectionDown -> {
                    if (zoomed && !panoramic) {
                        state.panBy(0f, PanStep)
                        true
                    } else {
                        onEnterToolbar()
                        true
                    }
                }

                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                    when {
                        zoomed && !panoramic -> {
                            state.toggleZoom()
                            onEnterToolbar()
                        }
                        // 实况照片：确认键播放一次动态片段（播完自动回静态，再按再播）
                        item.isLive && item.liveUrl.isNotBlank() -> state.playLiveOnce()
                        else -> onToggleChrome()
                    }
                    true
                }

                Key.Tab, Key.Menu -> {
                    onEnterToolbar()
                    true
                }

                else -> false
            }
        }

    Box(stage, contentAlignment = Alignment.Center) {
        when {
            item.isVideo() -> VideoStage(item = item)

            item.isLive && item.liveUrl.isNotBlank() -> LivePhotoStage(
                item = item,
                decodedImage = decodedImage,
                onDecoded = onDecoded,
                active = active,
                zoomed = zoomed,
                panX = state.panX,
                panY = state.panY,
                playRequest = state.livePlaybackRequest,
                onPlayingChanged = { state.livePlaying = it },
            )

            item.isPanoramaPhoto() && !fitPanorama -> PanoramaStage(
                item = item,
                offset = state.panoramaOffset,
                decodedImage = decodedImage,
            )

            else -> PhotoStage(item, zoomed, state.panX, state.panY, decodedImage, onDecoded)
        }
    }
}

/**
 * 实况照片：静图铺底；确认键才播放一次动态片段（静音，播完停在最后一帧回到静态，再按再播）。
 * 两者共用同一个全屏 Fit 画框，尺寸天然对齐；放大到 2× 时暂停片段、只留静图（平移查看仍有效）。
 */
@Composable
private fun LivePhotoStage(
    item: MediaItem,
    decodedImage: Drawable?,
    onDecoded: ((Drawable) -> Unit)?,
    active: Boolean,
    zoomed: Boolean,
    panX: Float,
    panY: Float,
    playRequest: Int,
    onPlayingChanged: (Boolean) -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        PhotoStage(item, zoomed, panX, panY, decodedImage, onDecoded)
        if (!zoomed) {
            LivePhotoVideo(
                url = item.liveUrl,
                active = active,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
                playRequest = playRequest,
                onPlayingChanged = onPlayingChanged,
            )
        }
    }
}

/**
 * 图片舞台：整屏即画框。
 *
 * MediaImage 内部是 `Box(modifier) { Image(Modifier.fillMaxSize()) }`，尺寸完全由调用方给出 ——
 * 不给确定尺寸时内部 Image 会被量成 0x0（整片黑）。所以这里直接 `fillMaxSize()` + Fit：
 * 图片按屏幕比例放大到最大，竖构图也不会再被副框二次缩小。
 *
 * 「放大查看」用 graphicsLayer 做：倍率 2 时画面正好向外扩出一整屏，
 * panX/panY ∈ [-0.5, 0.5] 映射成 ±0.5 屏平移，拖到底也刚好不会露出黑边。
 */
@Composable
private fun PhotoStage(
    item: MediaItem,
    zoomed: Boolean,
    panX: Float,
    panY: Float,
    decodedImage: Drawable?,
    onDecoded: ((Drawable) -> Unit)? = null,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        MediaImage(
            url = item.url,
            contentDescription = item.title,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val s = if (zoomed) ZoomFactor else 1f
                    scaleX = s
                    scaleY = s
                    translationX = panX * size.width
                    translationY = panY * size.height
                },
            contentScale = ContentScale.Fit,
            targetWidth = FullScreenTargetWidth,
            placeholder = MediaPlaceholder.HOLD,
            decodedImage = decodedImage,
            onDecoded = onDecoded,
        )
        if (zoomed) {
            ZoomHint(
                panX = panX,
                panY = panY,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = TvDimen.SpaceS),
            )
        }
    }
}

/**
 * 全景舞台：按高度铺满、按原始宽高比展开，左右键在画面内横向平移。
 * 360° 等距柱状图按平面展开浏览（端侧没有 GL 球面渲染，先把「能看完」做对）。
 * 普通照片不会走到这里：宽高比 < 1.9 的都在 [PhotoStage]。
 */
@Composable
private fun PanoramaStage(item: MediaItem, offset: Float, decodedImage: Drawable?) {
    val size = item.pixelSize()
    if (size == null) {
        PhotoStage(item, zoomed = false, panX = 0f, panY = 0f, decodedImage)
        return
    }
    val aspect = size.first.toFloat() / size.second
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val imageWidth = maxHeight * aspect
        if (imageWidth <= maxWidth) {
            PhotoStage(item, zoomed = false, panX = 0f, panY = 0f, decodedImage)
        } else {
            val travel = imageWidth - maxWidth
            // 用 Layout 显式摆放：Box 对齐对「比父级宽」的子项会把它居中，
            // 平移到底时右侧会露出半幅溢出量。这里自己算 x，边缘才对得齐。
            Layout(
                content = {
                    MediaImage(
                        url = item.url,
                        contentDescription = item.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.FillBounds,
                        targetWidth = PanoramaTargetWidth,
                        placeholder = MediaPlaceholder.HOLD,
                        decodedImage = decodedImage,
                    )
                },
                modifier = Modifier.fillMaxSize(),
            ) { measurables, constraints ->
                val placeable = measurables.first().measure(
                    Constraints.fixed(imageWidth.roundToPx(), constraints.maxHeight),
                )
                layout(constraints.maxWidth, constraints.maxHeight) {
                    placeable.place((-travel * offset).roundToPx(), 0)
                }
            }
        }
    }
}

@Composable
private fun VideoStage(item: MediaItem) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        MediaImage(
            url = item.thumbnailUrl,
            contentDescription = item.title,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
            targetWidth = FullScreenTargetWidth,
            placeholder = MediaPlaceholder.HOLD,
        )
        // 播放遮罩
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.radialGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.45f)))),
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier
                    .size(112.dp)
                    .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(56.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = "播放视频",
                    tint = TvColor.TextPrimary,
                    modifier = Modifier.size(56.dp),
                )
            }
            Spacer(Modifier.height(TvDimen.SpaceM))
            Text(
                text = "按「确认」键播放视频",
                color = TvColor.TextPrimary,
                fontSize = TvType.Body,
                fontWeight = FontWeight.Medium,
            )
            val dur = formatDuration(item.durationMs)
            if (dur.isNotEmpty()) {
                Spacer(Modifier.height(TvDimen.SpaceXs))
                Text(text = dur, color = TvColor.TextSecondary, fontSize = TvType.Caption)
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 小部件
// ---------------------------------------------------------------------------

@Composable
private fun SlideshowIndicator(state: PhotoViewerState, intervalMs: Int, modifier: Modifier = Modifier) {
    if (!state.slideshowPlaying) return
    Row(
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(TvDimen.RadiusM))
            .padding(horizontal = TvDimen.SpaceM, vertical = TvDimen.SpaceS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Filled.Pause,
            contentDescription = "幻灯片播放中",
            tint = TvColor.Accent,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(TvDimen.SpaceXs))
        Text(
            text = "幻灯片播放中 · 按方向键暂停",
            color = TvColor.TextPrimary,
            fontSize = TvType.Caption,
            maxLines = 1,
            softWrap = false,
        )
        SlideshowProgressBar(intervalMs)
    }
}

/** 解码成功才换页。失败留在当前照片，下一轮从失败项之后继续找。 */
internal suspend fun <T : Any> PhotoViewerState.runSlideshow(
    intervalMs: Long,
    decode: suspend (MediaItem) -> T?,
    onReady: (Int, MediaItem, T) -> Unit,
) {
    var cursor = index
    while (slideshowPlaying) {
        delay(intervalMs)
        if (!slideshowPlaying) return
        val next = nextPhotoIndex(after = cursor) ?: continue
        cursor = next
        if (next == index) continue
        val item = items.getOrNull(next) ?: continue
        val image = decode(item) ?: continue
        currentCoroutineContext().ensureActive()
        if (slideshowPlaying && items.getOrNull(next) == item) onReady(next, item, image)
    }
}

@Composable
private fun SlideshowProgressBar(intervalMs: Int) {
    val progress = remember { Animatable(0f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, intervalMs) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                progress.snapTo(0f)
                progress.animateTo(1f, tween(intervalMs, easing = LinearEasing))
            }
        }
    }
    Spacer(Modifier.width(TvDimen.SpaceS))
    Box(
        Modifier
            .width(96.dp)
            .height(4.dp)
            .background(TvColor.Divider, RoundedCornerShape(2.dp)),
    ) {
        Box(
            Modifier
                .fillMaxWidth(progress.value)
                .height(4.dp)
                .background(TvColor.Accent, RoundedCornerShape(2.dp)),
        )
    }
}

// 注：原来的左上角 ContextBadge 已删除 —— 上下文信息并入 InfoBar 左侧，避免和标题叠字。
// 注：原来的 HintText 也并进 InfoBar 右侧（见 ViewerInfoBar.kt 的 KeyHintText），
//     否则它会和「★ 9 / 1 / 20 / ★」抢同一行剩余空间，被压成一列竖字。

@Composable
private fun ZoomHint(panX: Float, panY: Float, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(TvDimen.RadiusM))
            .padding(horizontal = TvDimen.SpaceM, vertical = TvDimen.SpaceXs),
        horizontalArrangement = Arrangement.spacedBy(TvDimen.SpaceXs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = "2× 放大", color = TvColor.Accent, fontSize = TvType.Tiny, fontWeight = FontWeight.SemiBold)
        Text(
            text = "方向键平移 · 确认退出放大",
            color = TvColor.TextSecondary,
            fontSize = TvType.Tiny,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * 左缘圆形返回按钮（常驻，不参与焦点系统）：
 * 与参考图一致，贴屏幕左缘垂直居中；遥控器 BACK 走全局按键，这里服务鼠标 / 触摸。
 */
@Composable
private fun BackChevron(onClose: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .size(52.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.32f))
            .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClose),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = "返回",
            tint = Color.White.copy(alpha = 0.84f),
            modifier = Modifier.size(24.dp),
        )
    }
}

// ---------------------------------------------------------------------------
// 兼容小工具
// ---------------------------------------------------------------------------

/** AnimatedVisibility 的简易包装（避免与 AnimatedContent 作用域混用） */
@Composable
private fun AnimatedVisibilityCompat(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    androidx.compose.animation.AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(tween(200)) + slideInVertically(tween(220)) { it / 4 },
        exit = fadeOut(tween(180)) + slideOutVertically(tween(200)) { it / 4 },
    ) {
        content()
    }
}

// ---------------------------------------------------------------------------
// Preview
// ---------------------------------------------------------------------------

@Preview(widthDp = 1920, heightDp = 1080, showBackground = true, backgroundColor = 0xFF08090D)
@Composable
private fun PhotoViewerScreenPreview() {
    NasPhotoTvTheme {
        PhotoViewerScreen(
            items = previewItems(),
            initialIndex = 1,
            contextTitle = "大理洱海",
            onClose = {},
        )
    }
}

@Preview(widthDp = 1920, heightDp = 1080, showBackground = true, backgroundColor = 0xFF08090D)
@Composable
private fun PhotoViewerScreenVideoPreview() {
    NasPhotoTvTheme {
        PhotoViewerScreen(
            items = previewItems(),
            initialIndex = 3,
            contextTitle = "最近添加",
            onClose = {},
        )
    }
}

private fun previewItems(): List<MediaItem> = listOf(
    MediaItem(
        id = "p1", title = "大理洱海 · 日出", type = MediaType.PHOTO, url = "raw/wall_sunset",
        dateTaken = LocalDate.of(2025, 5, 12), sizeBytes = 4_865_000L, resolution = "4032x3024",
        albumId = "a_dali", extension = "JPG", starred = true,
    ),
    MediaItem(
        id = "p2", title = "苍山云海", type = MediaType.PHOTO, url = "raw/wall_aurora",
        dateTaken = LocalDate.of(2025, 5, 13), sizeBytes = 6_120_000L, resolution = "6000x4000",
        albumId = "a_dali", extension = "HEIC",
    ),
    MediaItem(
        id = "p3", title = "洱海边的栈桥", type = MediaType.PHOTO, url = "raw/wall_ocean",
        dateTaken = LocalDate.of(2025, 5, 14), sizeBytes = 3_210_000L, resolution = "3840x2160",
        albumId = "a_dali", extension = "JPG",
    ),
    MediaItem(
        id = "p4", title = "海边家庭视频", type = MediaType.VIDEO, url = "raw/video_family",
        thumbnailUrl = "raw/video_family", durationMs = 96_000L,
        dateTaken = LocalDate.of(2025, 5, 15), sizeBytes = 48_200_000L, resolution = "1920x1080",
        albumId = "a_dali", extension = "MOV", starred = true,
    ),
    MediaItem(
        id = "p5", title = "暮色森林", type = MediaType.PHOTO, url = "raw/wall_forest",
        dateTaken = LocalDate.of(2025, 4, 2), sizeBytes = 2_480_000L, resolution = "4032x3024",
        albumId = "a_forest", extension = "JPG",
    ),
    MediaItem(
        id = "p6", title = "黑白街景", type = MediaType.PHOTO, url = "raw/wall_mono",
        dateTaken = LocalDate.of(2025, 3, 21), sizeBytes = 1_980_000L, resolution = "4032x3024",
        albumId = "a_street", extension = "JPG",
    ),
    MediaItem(
        id = "p7", title = "糖果色山谷", type = MediaType.PHOTO, url = "raw/wall_candy",
        dateTaken = LocalDate.of(2025, 3, 1), sizeBytes = 3_880_000L, resolution = "4032x3024",
        albumId = "a_valley", extension = "PNG",
    ),
)
