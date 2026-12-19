/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui

import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import com.nasphoto.tv.data.AppContextHolder
import com.nasphoto.tv.data.AppUpdateController
import com.nasphoto.tv.data.displayPhotos
import com.nasphoto.tv.data.mediaIdentityKey
import com.nasphoto.tv.data.FavoritesStore
import com.nasphoto.tv.data.FnOsMediaRepository
import com.nasphoto.tv.data.MediaCache
import com.nasphoto.tv.data.PhonePhotoNasBackup
import com.nasphoto.tv.data.SettingsStore
import com.nasphoto.tv.data.localMediaOwnerKey
import com.nasphoto.tv.data.fn.FnOsStats
import com.nasphoto.tv.data.fn.FnOsTransport
import com.nasphoto.tv.data.fn.FnOsTwoFactorChallenge
import com.nasphoto.tv.data.fn.FnOsTwoFactorRequired
import com.nasphoto.tv.data.fn.LanNasDevice
import com.nasphoto.tv.data.model.NasConnection
import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType
import com.nasphoto.tv.data.model.ScreensaverSettings
import com.nasphoto.tv.ui.book.ArtAlbumScreen
import com.nasphoto.tv.ui.connection.ConnectionMode
import com.nasphoto.tv.ui.connection.ConnectionScreen
import com.nasphoto.tv.ui.connection.NasSetupScreen
import com.nasphoto.tv.ui.library.LibraryScreen
import com.nasphoto.tv.ui.library.folderAlbum
import com.nasphoto.tv.ui.common.NasImageLoader
import com.nasphoto.tv.ui.common.ScreenIdleGuard
import com.nasphoto.tv.ui.screensaver.ScreensaverScreen
import com.nasphoto.tv.ui.settings.SettingsKey
import com.nasphoto.tv.ui.settings.SettingsScreen
import com.nasphoto.tv.ui.settings.TextEntryOverlay
import com.nasphoto.tv.ui.theme.NasPhotoTvTheme
import com.nasphoto.tv.ui.theme.ProvideTvStage
import com.nasphoto.tv.ui.theme.TvColor
import com.nasphoto.tv.ui.transfer.PhonePhotoScreen
import com.nasphoto.tv.ui.video.VideoPlayerScreen
import com.nasphoto.tv.ui.viewer.PhotoViewerScreen
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * ================= 应用外壳 =================
 *
 * 负责：真实数据加载、路由、屏保待机与空闲检测。
 * 图库的数据来自飞牛相册，手机传图可通过局域网独立使用。
 */
@Composable
fun NasPhotoTvApp() {
    // 根主题读取可观察偏好；改动外观时整棵树自动重组，无需重启 Activity。
    NasPhotoTvTheme(appearance = SettingsStore.appearance) {
        var route by remember { mutableStateOf<AppRoute>(AppRoute.Library) }
        var setupDraft by remember { mutableStateOf<NasConnection?>(null) }
        var openDisplayAlbumsFromLibrary by remember { mutableStateOf(false) }

        val screensaverSettings = SettingsStore.screensaver
        val playbackSettings = SettingsStore.playback
        val updateSettings = SettingsStore.update
        val nas = SettingsStore.nas
        val identityKey = remember(
            nas.host, nas.port, nas.scheme, nas.basePath,
            nas.activeAccountId, nas.username, nas.password, nas.accessCode,
        ) {
            nas.mediaIdentityKey()
        }
        var viewer by remember(identityKey) { mutableStateOf<ViewerRequest?>(null) }
        var player by remember(identityKey) { mutableStateOf<PlayerRequest?>(null) }

        var lastInteractionMs by remember { mutableStateOf(System.currentTimeMillis()) }
        var screensaverVisible by remember(identityKey) { mutableStateOf(false) }
        var refreshToken by remember { mutableIntStateOf(0) }
        val uiScope = rememberCoroutineScope()
        // Reset during composition, before effects run: the previous identity is never Ready for a new one.
        var loadState by remember(identityKey) {
            mutableStateOf<LibraryLoad>(
                if (nas.isConfigured) LibraryLoad.Ready(connectingLibrary(nas)) else LibraryLoad.NeedsSetup,
            )
        }
        // 账号开启两步验证时，首屏登录只走到「半程」，这里保存等待输入动态码的状态
        var startupTwoFactor by remember(identityKey) {
            mutableStateOf<StartupTwoFactor?>(null)
        }
        // 看图/播放/设置都走 AnimatedContent 换内容，库页会被移出组合：
        // 用 SaveableStateHolder 保住 Tab、年/月层级和滚动位置，BACK 才能回到原处。
        val libraryStateHolder = rememberSaveableStateHolder()

        // 只有连接参数变化才重建仓库；「测试连接」只改 connected/latency，不应触发重连。
        // activeAccountId 必须进 key：两个账号可能共用同一套地址，只比较 username/password
        // 也能区分，但显式带上账号 id 能保证"切回同一个账号"也会走一遍重建（token 已过期）。
        val repository = remember(
            nas.name,
            nas.host,
            nas.port,
            nas.scheme,
            nas.basePath,
            nas.activeAccountId,
            nas.username,
            nas.password,
            nas.accessCode,
        ) {
            if (nas.isConfigured) FnOsMediaRepository(nas) else null
        }
        DisposableEffect(repository) {
            onDispose { repository?.close() }
        }
        val appContext = LocalContext.current.applicationContext
        val photoOwnerKey = nas.localMediaOwnerKey().takeIf { repository != null }
        val phonePhotoBackup = remember(appContext, photoOwnerKey) {
            photoOwnerKey?.let { PhonePhotoNasBackup(appContext, it) }
        }
        LaunchedEffect(phonePhotoBackup, repository) {
            if (phonePhotoBackup != null && repository != null) {
                phonePhotoBackup.run(repository::isPhonePhotoImported, repository::uploadPhonePhoto)
            }
        }
        LaunchedEffect(phonePhotoBackup, nas.connected) {
            if (nas.connected) phonePhotoBackup?.requestSave()
        }

        // 完整身份变化也覆盖同一账号槽位更换用户名/服务器；设置路由同样清理。
        // 顺序很重要 —— 先清 MediaCache/图片缓存、丢掉旧 AccessToken，再重建仓库，最后才发请求，
        // 否则旧账号的照片会在新账号的界面上闪现。这不是显示问题，是隐私问题：
        // 家人切到自己账号后，不能看到上一个账号的缓存缩略图和星标。
        val activeAccountId = nas.activeAccountId
        var previousIdentityKey by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(identityKey) {
            val switched = (previousIdentityKey != null && previousIdentityKey != identityKey) ||
                (MediaCache.ownerAccountId.isNotBlank() && MediaCache.ownerIdentityKey != identityKey)
            // 首次进入只加载该账号的星标，不做破坏性清理（冷启动没有旧数据可清）
            if (switched) {
                MediaCache.clear()
                NasImageLoader.clearCaches(AppContextHolder.context)
                // token 是全局单例，仓库 close() 不会带走它：不清的话新账号登录前
                // 图片请求会带着旧账号的 token 打到 NAS 上
                FnOsTransport.token = null
                previousIdentityKey?.let(libraryStateHolder::removeState)
            }
            previousIdentityKey = identityKey
            FavoritesStore.load(activeAccountId, photoOwnerKey)
        }

        var libraryStats by remember(identityKey) { mutableStateOf<FnOsStats?>(null) }
        var libraryOpened by remember(identityKey) { mutableStateOf(false) }
        var hasAuthenticated by remember(identityKey) { mutableStateOf(false) }
        val deniedAlbumIds = remember(repository, refreshToken) { mutableSetOf<String>() }

        fun publishLibrary(update: (LibraryState) -> LibraryState) {
            if (SettingsStore.nas.mediaIdentityKey() != identityKey) return
            val current = (loadState as? LibraryLoad.Ready)?.library ?: connectingLibrary(nas)
            loadState = LibraryLoad.Ready(update(current).excludingAlbums(deniedAlbumIds))
        }

        suspend fun loadReadableAlbum(
            id: String,
            resume: Boolean = false,
            onProgress: ((List<MediaItem>) -> Unit)? = null,
        ): List<MediaItem>? {
            val repo = repository ?: return null
            return libraryRequest(onAlbumDenied = {
                publishLibrary { current ->
                    deniedAlbumIds.add(id)
                    current
                }
            }) { repo.refreshAlbumMedia(id, resume, onProgress) }
        }

        fun showConnectionError(message: String) {
            if (SettingsStore.nas.mediaIdentityKey() != identityKey) return
            SettingsStore.updateNas { it.copy(connected = false) }
            if (hasAuthenticated) {
                publishLibrary {
                    it.copy(
                        isOnline = false,
                        isConnecting = false,
                        timelineLoading = false,
                        timelineError = message,
                        albumsLoaded = true,
                        albumsError = message,
                        peopleLoaded = true,
                        peopleError = message,
                        smartAlbumsLoaded = true,
                        smartAlbumsError = message,
                        foldersLoaded = true,
                        foldersError = message,
                    )
                }
            } else {
                loadState = LibraryLoad.Error(message)
            }
        }

        val canLoadLibrary = libraryOpened || route == AppRoute.Library
        val priorityYear = remember(identityKey) { MutableStateFlow<Int?>(null) }
        val timelineRetries = remember(repository, refreshToken) { Channel<Unit>(Channel.CONFLATED) }
        val albumRetries = remember(repository, refreshToken) { MutableStateFlow(0) }
        LaunchedEffect(identityKey, repository, refreshToken, canLoadLibrary) {
            if (!canLoadLibrary) return@LaunchedEffect
            libraryOpened = true
            if (repository == null) {
                MediaCache.clear()
                SettingsStore.updateNas { it.copy(connected = false) }
                loadState = LibraryLoad.NeedsSetup
                return@LaunchedEffect
            }
            // 主动刷新重新核验共享权限，局部重试则保留同轮的分页断点。
            repository.invalidateAlbumMedia()
            publishLibrary {
                it.copy(
                    isConnecting = true,
                    timelineLoading = true,
                    timelineError = null,
                    timelineYears = emptyList(),
                    timelineLoadedYears = emptySet(),
                    timelineFailedYears = emptySet(),
                    albums = emptyList(),
                    mediaByAlbum = emptyMap(),
                    albumsLoaded = false,
                    albumsError = null,
                    peopleLoaded = false,
                    peopleError = null,
                    smartAlbumsLoaded = false,
                    smartAlbumsError = null,
                    foldersLoaded = false,
                    foldersError = null,
                )
            }
            try {
                repository.authenticate()
                currentCoroutineContext().ensureActive()
                if (SettingsStore.nas.mediaIdentityKey() != identityKey) return@LaunchedEffect
                hasAuthenticated = true
                SettingsStore.updateNas { it.copy(connected = true) }
                startupTwoFactor = null
                publishLibrary { it.copy(
                    isOnline = true,
                    isConnecting = false,
                ) }

                coroutineScope {
                    launch {
                        val smart = libraryRequest { repository.getSmartAlbums() }
                        currentCoroutineContext().ensureActive()
                        publishLibrary { it.copy(
                            smartAlbums = smart ?: it.smartAlbums,
                            smartAlbumsLoaded = true,
                            smartAlbumsError = if (smart == null) "暂时无法读取智能分类" else null,
                        ) }
                    }
                    launch {
                        val previous = (loadState as? LibraryLoad.Ready)?.library?.recent.orEmpty()
                        val preview = if (previous.isEmpty()) {
                            libraryRequest { repository.getRecentPreview(48) }.orEmpty()
                        } else emptyList()
                        currentCoroutineContext().ensureActive()
                        if (preview.isNotEmpty()) publishLibrary { it.copy(recent = preview) }
                        var resume = false
                        while (true) {
                            if (resume) publishLibrary {
                                it.copy(timelineLoading = true, timelineError = null, timelineFailedYears = emptySet())
                            }
                            val result = libraryRequest {
                                repository.loadTimeline(priorityYear, resume, timelineRetries) { progress ->
                                    publishLibrary { it.withTimeline(progress, preview, finished = false) }
                                }
                            }
                            currentCoroutineContext().ensureActive()
                            publishLibrary {
                                if (result == null) it.copy(timelineLoading = false, timelineError = "暂时无法读取完整图库")
                                else it.withTimeline(result, preview, finished = true)
                            }
                            if (result != null && result.failedYears.isEmpty()) break
                            timelineRetries.receive()
                            resume = true
                        }
                    }
                    launch {
                        val stats = libraryRequest { repository.stats() }
                        currentCoroutineContext().ensureActive()
                        if (SettingsStore.nas.mediaIdentityKey() == identityKey) libraryStats = stats
                    }
                    launch {
                        loadAlbumLists(albumRetries, repository::loadAlbums) { albums, finished, error ->
                            publishLibrary {
                                if (finished && error == null) SettingsStore.retainReadablePins(albums)
                                it.copy(albums = albums, albumsLoaded = finished, albumsError = error)
                            }
                        }
                    }
                    launch {
                        val people = libraryRequest { repository.getPeople() }
                        currentCoroutineContext().ensureActive()
                        publishLibrary { it.copy(
                            people = people ?: it.people,
                            peopleLoaded = true,
                            peopleError = if (people == null) "暂时无法读取人物" else null,
                        ) }
                    }
                    launch {
                        val folders = libraryRequest { repository.getFolders().map(::folderAlbum) }
                        currentCoroutineContext().ensureActive()
                        publishLibrary { it.copy(
                            folders = folders ?: it.folders,
                            foldersLoaded = true,
                            foldersError = if (folders == null) "请检查目录权限和网络连接" else null,
                        ) }
                    }
                }
            } catch (e: FnOsTwoFactorRequired) {
                if (SettingsStore.nas.mediaIdentityKey() != identityKey) return@LaunchedEffect
                // 密码已通过，只差动态码：WebSocket 由仓库里的 FnOsApi 继续持有
                startupTwoFactor = StartupTwoFactor(challenge = e.challenge)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showConnectionError(error.message ?: "无法连接 NAS")
            }
        }

        val approvedDisplayIds = SettingsStore.displayAlbumIds
        val currentLibrary = (loadState as? LibraryLoad.Ready)?.library
        val recentCounts = remember(currentLibrary?.recent) {
            val items = currentLibrary?.recent.orEmpty()
            val photos = items.count { it.type == MediaType.PHOTO }
            photos to (items.size - photos)
        }
        LaunchedEffect(identityKey, currentLibrary, libraryStats) {
            val library = currentLibrary ?: return@LaunchedEffect
            if (!library.isOnline || SettingsStore.nas.mediaIdentityKey() != identityKey) return@LaunchedEffect
            MediaCache.update(
                recent = library.recent,
                albums = library.albums,
                screensaverPhotos = emptyList(),
                photoCount = libraryStats?.photoCount ?: recentCounts.first,
                videoCount = libraryStats?.videoCount ?: recentCounts.second,
                people = library.people,
                ownerAccountId = nas.activeAccountId,
                ownerIdentityKey = identityKey,
            )
        }
        val validDisplayAlbumIds = remember(currentLibrary?.albums, approvedDisplayIds) {
            currentLibrary?.albums.orEmpty().map { it.id }.filter { it in approvedDisplayIds }.toSet()
        }
        val canLoadDisplayAlbums = currentLibrary?.let { it.isOnline && it.albumsLoaded && it.albumsError == null } == true
        var displayAlbumResult by remember(identityKey) { mutableStateOf<DisplayAlbumResult?>(null) }
        LaunchedEffect(canLoadDisplayAlbums, validDisplayAlbumIds, repository, refreshToken) {
            if (!canLoadDisplayAlbums) return@LaunchedEffect
            if (repository == null) return@LaunchedEffect
            val fetched = coroutineScope {
                validDisplayAlbumIds.map { id ->
                    async { id to loadReadableAlbum(id) }
                }.awaitAll().toMap()
            }
            currentCoroutineContext().ensureActive()
            if (SettingsStore.nas.mediaIdentityKey() != identityKey) return@LaunchedEffect
            val readable = fetched.mapNotNull { (id, items) -> items?.let { id to it } }.toMap()
            publishLibrary { it.copy(mediaByAlbum = readable) }
            displayAlbumResult = DisplayAlbumResult(validDisplayAlbumIds, refreshToken, readable.size < fetched.size)
        }

        // 客厅照片严格来自当前账号明确授权的相册；空、失效、切账号均不回退。
        val familyReviewPhotos = remember(currentLibrary?.albums, currentLibrary?.mediaByAlbum, validDisplayAlbumIds) {
            displayPhotos(currentLibrary?.albums.orEmpty(), currentLibrary?.mediaByAlbum.orEmpty(), validDisplayAlbumIds)
        }
        val familyReviewPhotoIds = remember(familyReviewPhotos) { familyReviewPhotos.map { it.id }.toSet() }
        val completedDisplayLoad = displayAlbumResult?.takeIf {
            it.albumIds == validDisplayAlbumIds && it.revision == refreshToken
        }
        val familyReviewLoading = approvedDisplayIds.isNotEmpty() && (
            currentLibrary?.albumsLoaded == false || (validDisplayAlbumIds.isNotEmpty() &&
                canLoadDisplayAlbums && completedDisplayLoad == null)
        )
        val familyReviewError = if (approvedDisplayIds.isNotEmpty()) {
            currentLibrary?.albumsError ?: "暂时无法读取部分展示相册".takeIf { completedDisplayLoad?.failed == true }
        } else null
        val scopedSaverPhotos = if (screensaverSettings.photoSource == ScreensaverSettings.PhotoSource.ALBUM) {
            val selectedId = screensaverSettings.albumId
            remember(currentLibrary?.albums, currentLibrary?.mediaByAlbum, validDisplayAlbumIds, selectedId) {
                displayPhotos(
                    currentLibrary?.albums.orEmpty(),
                    currentLibrary?.mediaByAlbum.orEmpty(),
                    validDisplayAlbumIds.intersect(setOf(selectedId)),
                )
            }
        } else {
            familyReviewPhotos
        }

        val activeViewer = viewer?.takeIf { request ->
            !request.requiresDisplayAuthorization || request.items.all { it.id in familyReviewPhotoIds }
        }
        LaunchedEffect(viewer, activeViewer) {
            if (activeViewer == null) viewer = null
        }

        var peopleIds by remember(identityKey, repository) { mutableStateOf<Set<String>>(emptySet()) }
        LaunchedEffect(repository, refreshToken, approvedDisplayIds, screensaverSettings.photoSource, scopedSaverPhotos) {
            peopleIds = emptySet()
            if (screensaverSettings.photoSource == ScreensaverSettings.PhotoSource.PEOPLE && scopedSaverPhotos.isNotEmpty()) {
                val ids = runCatching { repository?.getPeoplePhotos().orEmpty().map { it.id }.toSet() }
                    .getOrDefault(emptySet())
                currentCoroutineContext().ensureActive()
                if (SettingsStore.nas.mediaIdentityKey() == identityKey) peopleIds = ids
            }
        }
        val photoPool = if (screensaverSettings.photoSource == ScreensaverSettings.PhotoSource.PEOPLE)
            scopedSaverPhotos.filter { it.id in peopleIds } else scopedSaverPhotos
        val saverPhotos = if (screensaverSettings.needsPhotoPool) photoPool else emptyList()

        // 任何设置变更立即落盘（含外观模式、在线更新偏好）
        val appearance = SettingsStore.appearance
        LaunchedEffect(screensaverSettings, playbackSettings, updateSettings, nas, appearance) {
            SettingsStore.persist()
        }

        // 在线更新：启动时静默检查，每天最多一次，失败不提示、不下载、不打断看图。
        // 用户可在「设置 → 关于 → 启动时自动检查」关掉。
        LaunchedEffect(Unit) {
            AppContextHolder.context?.let { ctx ->
                runCatching { AppUpdateController.silentCheck(ctx) }
            }
        }

        // 首次连接页搜到 NAS：先填地址和端口，再进设置补账号密码
        val selectDiscoveredNas: (LanNasDevice) -> Unit = { device ->
            setupDraft = nas.copy(host = device.host, port = device.port, scheme = "https", basePath = "")
            route = AppRoute.Setup
        }

        // 显式预览不改变自动屏保开关，退出计时重新起算
        val enterScreensaver = {
            lastInteractionMs = System.currentTimeMillis()
            screensaverVisible = true
        }

        // 同一次按键从按下到松开都由屏保消费，包含按住时的重复事件。
        var screensaverExitKey by remember { mutableStateOf<Int?>(null) }
        fun handleKey(event: android.view.KeyEvent): Boolean {
            lastInteractionMs = System.currentTimeMillis()
            if (screensaverExitKey == event.keyCode) {
                if (event.action == android.view.KeyEvent.ACTION_UP) screensaverExitKey = null
                return true
            }
            if (!screensaverVisible || event.action != android.view.KeyEvent.ACTION_DOWN) return false
            screensaverExitKey = event.keyCode
            screensaverVisible = false
            return true
        }

        val view = LocalView.current
        DisposableEffect(view, identityKey) {
            val handler = View.OnKeyListener { _, _, event -> handleKey(event) }
            view.setOnKeyListener(handler)
            onDispose { view.setOnKeyListener(null) }
        }

        // 空闲检测：有真实照片时才进入屏保
        LaunchedEffect(screensaverSettings, saverPhotos, loadState) {
            while (true) {
                delay(1000)
                val idleSec = screensaverSettings.idleTimeoutSec
                if (!screensaverSettings.enabled || idleSec <= 0) continue
                if (screensaverVisible) continue
                // 软件输入法打字、语音输入不产生按键事件，会被误判空闲；
                // 输入层持有豁免期内跳过（见 ScreenIdleGuard）
                if (ScreenIdleGuard.isHeld()) continue
                val idle = (System.currentTimeMillis() - lastInteractionMs) / 1000
                val eligible = route != AppRoute.ScreensaverPreview &&
                    route != AppRoute.PhonePhotos &&
                    route != AppRoute.ArtAlbum &&
                    player == null &&
                    viewer == null &&
                    loadState is LibraryLoad.Ready
                if (eligible && idle >= idleSec && (!screensaverSettings.needsPhotoPool || saverPhotos.isNotEmpty())) {
                    screensaverVisible = true
                }
            }
        }

        Surface(color = TvColor.Bg, modifier = Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .onPreviewKeyEvent { handleKey(it.nativeKeyEvent) },
            ) {
                AnimatedContent(
                    targetState = AppContent(identityKey, route, activeViewer, player),
                    contentKey = { content ->
                        when (content.route) {
                            AppRoute.Settings, AppRoute.Accounts -> content.route
                            else -> content
                        }
                    },
                    transitionSpec = {
                        fadeIn(tween(220)) togetherWith fadeOut(tween(160))
                    },
                    label = "route",
                ) { (contentIdentity, r, v, p) ->
                    // 在路由退场动画开始前切断旧账号或已撤销授权的图片。
                    if (contentIdentity != identityKey ||
                        (v?.requiresDisplayAuthorization == true && v.items.any { it.id !in familyReviewPhotoIds })
                    ) return@AnimatedContent
                    when {
                        // 固定暗场：播放 / 看图不随外观模式变化，照片始终是主角。
                        p != null -> ProvideTvStage {
                            VideoPlayerScreen(
                                items = p.items,
                                initialIndex = p.initialIndex,
                                contextTitle = p.contextTitle,
                                settings = playbackSettings,
                                onClose = { player = null },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        v != null -> ProvideTvStage {
                            PhotoViewerScreen(
                                items = v.items,
                                initialIndex = v.initialIndex,
                                contextTitle = v.contextTitle,
                                startSlideshow = v.startSlideshow,
                                slideshowProfile = SettingsStore.albumSlideshow(v.slideshowKey),
                                onClose = { viewer = null },
                                onOpenVideo = { item, list ->
                                    viewer = null
                                    player = PlayerRequest(
                                        items = list,
                                        initialIndex = list.indexOf(item).coerceAtLeast(0),
                                        contextTitle = v.contextTitle,
                                    )
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        r is AppRoute.Setup -> NasSetupScreen(
                            connection = setupDraft ?: nas,
                            onBack = { setupDraft = null; route = AppRoute.Library },
                            onConnect = { connection ->
                                SettingsStore.updateNas { connection }
                                setupDraft = null
                                refreshToken += 1
                                route = AppRoute.Library
                            },
                        )

                        r == AppRoute.Settings || r == AppRoute.Accounts -> SettingsScreen(
                            store = SettingsStore,
                            onClose = { openDisplayAlbumsFromLibrary = false; route = AppRoute.Library },
                            onPreviewScreensaver = enterScreensaver,
                            onOpenLibrary = { openDisplayAlbumsFromLibrary = false; route = AppRoute.Library },
                            onRefreshLibrary = {
                                openDisplayAlbumsFromLibrary = false
                                refreshToken += 1
                                route = AppRoute.Library
                            },
                            modifier = Modifier.fillMaxSize(),
                            screensaverPhotos = saverPhotos,
                            initialFocus = when {
                                r == AppRoute.Accounts -> SettingsKey.ACC_CURRENT
                                openDisplayAlbumsFromLibrary -> SettingsKey.SS_DISPLAY_ALBUMS
                                else -> null
                            },
                            openDisplayAlbumsInitially = r == AppRoute.Settings && openDisplayAlbumsFromLibrary,
                            screensaverVisible = screensaverVisible,
                        )

                        r == AppRoute.PhonePhotos -> PhonePhotoScreen(
                            onClose = { route = AppRoute.Library },
                            nasBackup = phonePhotoBackup,
                            modifier = Modifier.fillMaxSize(),
                        )

                        // 艺术画册是满屏照片，同样走固定暗场。
                        r == AppRoute.ArtAlbum -> ProvideTvStage {
                            ArtAlbumScreen(
                                photos = currentLibrary
                                    ?.takeIf { it.ownerAccountId == nas.activeAccountId }
                                    ?.recent.orEmpty(),
                                onClose = { route = AppRoute.Library },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        else -> Box(Modifier.fillMaxSize()) {
                            when (val state = loadState) {
                            is LibraryLoad.Ready -> libraryStateHolder.SaveableStateProvider(identityKey) {
                                LibraryScreen(
                                    state = state.library.copy(
                                        familyReviewPhotos = familyReviewPhotos,
                                        familyReviewLoading = familyReviewLoading,
                                        familyReviewError = familyReviewError,
                                    ),
                                    onRetryLibrary = { refreshToken += 1 },
                                    onPrioritizeYear = { priorityYear.value = it },
                                    onRetryTimeline = {
                                        if (state.library.isOnline) timelineRetries.trySend(Unit) else refreshToken += 1
                                    },
                                    onRetryAlbums = {
                                        if (state.library.isOnline) albumRetries.value += 1 else refreshToken += 1
                                    },
                                    onLoadAlbumPages = ::loadReadableAlbum,
                                    onOpenDisplayAlbums = {
                                        openDisplayAlbumsFromLibrary = true
                                        route = AppRoute.Settings
                                    },
                                    onOpenPhoto = { items, index, title ->
                                        viewer = ViewerRequest(items, index, title)
                                    },
                                    onOpenCollectionViewer = { viewer = it },
                                    onLoadPlaceAlbums = {
                                        repository?.let { repo -> libraryRequest { repo.getPlaceAlbums(refreshToken) } }
                                    },
                                    onLoadPlaceMedia = { id ->
                                        repository?.let { repo -> libraryRequest { repo.getPlaceMedia(id, refreshToken) } }
                                    },
                                    placeRevision = refreshToken,
                                    screensaverVisible = screensaverVisible,
                                    onOpenVideo = { items, index, title ->
                                        player = PlayerRequest(items, index, title)
                                    },
                                    // 人物照片不在相册里，只能走人脸接口：把仓库的这个能力注入进去。
                                    // 返回 null = 这次请求失败了（网络/鉴权/AI 服务没响应），
                                    // 不能折叠成 emptyList —— 否则详情页会把「失败」说成「这个人没有照片」。
                                    // repository 为 null（凭据还没配好）同样算失败，让用户看到可重试的提示。
                                    onLoadPersonPhotos = { personId ->
                                        repository?.let { repo ->
                                            libraryRequest { repo.getPersonPhotos(personId) }
                                        }
                                    },
                                    onLoadSmartAlbumMedia = { categoryId ->
                                        try {
                                            repository?.getSmartAlbumMedia(categoryId)
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                            null
                                        }
                                    },
                                    onLoadAlbumMedia = { albumId ->
                                        try {
                                            if (albumId.startsWith("folder:")) {
                                                repository?.getFolderMedia(albumId.removePrefix("folder:"))
                                            } else {
                                                repository?.getMedia(albumId)
                                            }
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                            null
                                        }
                                    },
                                    onNavigate = { next ->
                                        if (next == AppRoute.ScreensaverPreview) {
                                            route = AppRoute.Library
                                            enterScreensaver()
                                        } else {
                                            route = next
                                        }
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }

                            is LibraryLoad.NeedsSetup -> ConnectionScreen(
                                mode = ConnectionMode.NeedsSetup,
                                host = nas.displayAddress,
                                onOpenSettings = { route = AppRoute.Settings },
                                onManualSetup = {
                                    setupDraft = nas
                                    route = AppRoute.Setup
                                },
                                onRetry = { refreshToken += 1 },
                                onSelectNas = selectDiscoveredNas,
                                modifier = Modifier.fillMaxSize(),
                                onPhonePhotos = { route = AppRoute.PhonePhotos },
                            )

                            is LibraryLoad.Error -> ConnectionScreen(
                                mode = ConnectionMode.Error(state.message),
                                host = nas.displayAddress,
                                onOpenSettings = { route = AppRoute.Settings },
                                onRetry = { refreshToken += 1 },
                                onSelectNas = selectDiscoveredNas,
                                modifier = Modifier.fillMaxSize(),
                                onPhonePhotos = { route = AppRoute.PhonePhotos },
                            )
                        }

                        // 两步验证覆盖在连接中的首页，不改路由
                        startupTwoFactor?.let { prompt ->
                            // key = 错误信息：验证码错误后重建输入层，用户不用先删掉 6 位旧数字
                            key(prompt.error) {
                                TextEntryOverlay(
                                    title = "两步验证",
                                    subtitle = buildString {
                                        append("该账号已开启两步验证，请输入验证器 App 中的 6 位动态码")
                                        append("；验证成功后本机会被信任")
                                        if (prompt.busy) append(" · 正在验证…")
                                        prompt.error?.let {
                                            append(" · ")
                                            append(it)
                                        }
                                    },
                                    masked = false,
                                    initial = "",
                                    numericOnly = true,
                                    maxLength = 6,
                                    onCancel = {
                                        startupTwoFactor = null
                                        repository?.cancelTwoFactor()
                                        showConnectionError("已取消两步验证，可以重新连接")
                                    },
                                    onDone = { code ->
                                        val repo = repository
                                        if (repo != null && !prompt.busy) {
                                            startupTwoFactor = StartupTwoFactor(prompt.challenge, busy = true)
                                            uiScope.launch {
                                                try {
                                                    repo.verifyTwoFactor(code)
                                                    if (SettingsStore.nas.mediaIdentityKey() != identityKey) return@launch
                                                    startupTwoFactor = null
                                                    refreshToken += 1
                                                } catch (cancelled: CancellationException) {
                                                    throw cancelled
                                                } catch (e: Exception) {
                                                    if (SettingsStore.nas.mediaIdentityKey() != identityKey) return@launch
                                                    if (repo.hasPendingTwoFactor()) {
                                                        startupTwoFactor = startupTwoFactor?.copy(
                                                            busy = false,
                                                            error = e.message ?: "验证失败",
                                                        )
                                                    } else {
                                                        // 半登录会话已失效：收起输入层，回到可重试的错误页
                                                        startupTwoFactor = null
                                                        showConnectionError(e.message ?: "两步验证失败，请重新连接")
                                                    }
                                                }
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

                // 屏保是覆盖层而非替换：下层页面保持组合，退出后焦点与滚动位置原样回来。
                // 固定暗场：夜间客厅里的白色屏保既眩光又烧屏，两套外观下都保持深色。
                if (screensaverVisible) {
                    ProvideTvStage {
                        ScreensaverScreen(
                            settings = screensaverSettings,
                            photos = saverPhotos,
                            onExit = {
                                screensaverVisible = false
                                lastInteractionMs = System.currentTimeMillis()
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}

private fun connectingLibrary(nas: NasConnection) = LibraryState(
    connectionName = nas.name.ifBlank { "Home-NAS" },
    accountName = nas.activeAccount?.displayName.orEmpty(),
    accountCount = nas.accounts.size.coerceAtLeast(1),
    ownerAccountId = nas.activeAccountId,
    peopleLoaded = false,
    foldersLoaded = false,
    timelineLoading = true,
    albumsLoaded = false,
    smartAlbumsLoaded = false,
    isConnecting = true,
)

/** 首屏两步验证提示：challenge 决定文案，busy/error 跟随验证请求更新 */
private data class StartupTwoFactor(
    val challenge: FnOsTwoFactorChallenge,
    val busy: Boolean = false,
    val error: String? = null,
)

private data class DisplayAlbumResult(
    val albumIds: Set<String>,
    val revision: Int,
    val failed: Boolean,
)

private data class AppContent(
    val identityKey: String,
    val route: AppRoute,
    val viewer: ViewerRequest?,
    val player: PlayerRequest?,
)

/** 媒体库的加载状态：所有内容都来自 NAS，没有就绪数据时显示对应引导页 */
private sealed interface LibraryLoad {
    data object NeedsSetup : LibraryLoad
    data class Error(val message: String) : LibraryLoad
    data class Ready(val library: LibraryState) : LibraryLoad
}
