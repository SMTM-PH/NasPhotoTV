/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.time.LocalDate
import kotlin.math.roundToInt
import com.nasphoto.tv.ui.common.MediaImage
import com.nasphoto.tv.ui.common.rememberBackgroundState
import com.nasphoto.tv.data.SettingsStore
import com.nasphoto.tv.data.FavoritesStore
import com.nasphoto.tv.data.HomeLayoutStore
import com.nasphoto.tv.data.HomeSection
import com.nasphoto.tv.data.localMediaOwnerKey
import com.nasphoto.tv.data.model.Album
import com.nasphoto.tv.data.model.AlbumType
import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType
import com.nasphoto.tv.data.model.Person
import com.nasphoto.tv.ui.AppRoute
import com.nasphoto.tv.ui.LibraryState
import com.nasphoto.tv.ui.settings.SlideshowSettingsOverlay
import com.nasphoto.tv.ui.ViewerRequest
import com.nasphoto.tv.ui.theme.NasPhotoTvTheme
import com.nasphoto.tv.ui.theme.TvColor
import com.nasphoto.tv.ui.theme.TvImage
import com.nasphoto.tv.ui.theme.TvDimen
import com.nasphoto.tv.ui.theme.TvType

/**
 * ================= 媒体库页（首页 / 相册 / 文件夹浏览） =================
 *
 * 主导航和二级导航在聚焦时切换页面，向下才把焦点交给下一层。
 * 媒体网格保存最近聚焦的卡片，行间跳转和页面返回通过 [PendingFocus] 恢复。
 *
 * 【空数据】空列表一律走空状态分支（NAS 尚未加载/为空时显示引导页，不崩）。
 */
@Composable
fun LibraryScreen(
    state: LibraryState,
    onOpenPhoto: (items: List<MediaItem>, index: Int, contextTitle: String) -> Unit,
    onOpenVideo: (items: List<MediaItem>, index: Int, contextTitle: String) -> Unit,
    onNavigate: (AppRoute) -> Unit,
    /**
     * 拉取某个人物下的照片。人物照片不属于任何相册，只能走 NAS 的人脸接口，
     * 所以由外壳注入（本页不持有仓库）。
     *
     * 返回 null 表示**这次请求失败**（断网 / 鉴权过期 / NAS 侧异常），
     * 与「这个人确实没有照片」（空列表）必须分开：前者可在详情页重试，
     * 后者是正常结果，提示重试只会把人绕进死循环。
     */
    onLoadPersonPhotos: suspend (personId: String) -> List<MediaItem>? = { emptyList() },
    /** 按飞牛 AI 分类加载媒体；null 表示读取失败，空列表表示该分类确实没有媒体。 */
    onLoadSmartAlbumMedia: suspend (categoryId: String) -> List<MediaItem>? = { emptyList() },
    /** 普通相册按需加载，避免启动时把所有相册的全部照片都拉进内存。 */
    onLoadAlbumMedia: suspend (albumId: String) -> List<MediaItem>? = { emptyList() },
    modifier: Modifier = Modifier,
    onOpenCollectionViewer: (ViewerRequest) -> Unit = {
        onOpenPhoto(it.items, it.initialIndex, it.contextTitle)
    },
    onLoadPlaceAlbums: (suspend () -> List<Album>?)? = null,
    onLoadPlaceMedia: (suspend (String) -> List<MediaItem>?)? = null,
    placeRevision: Int = 0,
    screensaverVisible: Boolean = false,
    onRetryLibrary: () -> Unit = {},
    // 保留外壳的调用契约，客厅展示相册现在从屏保设置管理。
    @Suppress("UNUSED_PARAMETER") onOpenDisplayAlbums: () -> Unit = { onNavigate(AppRoute.Settings) },
    onPrioritizeYear: (Int?) -> Unit = {},
    onRetryTimeline: () -> Unit = onRetryLibrary,
    onRetryAlbums: () -> Unit = onRetryLibrary,
    onLoadAlbumPages: (suspend (String, Boolean, (List<MediaItem>) -> Unit) -> List<MediaItem>?)? = null,
) {
    val galleryColumns = SettingsStore.galleryColumns
    var selectedTab by rememberSaveable(state.selectedTabIndex) {
        mutableStateOf(initialTabOf(state.selectedTabIndex))
    }
    var gallerySection by rememberSaveable { mutableStateOf(selectedTab.takeIf { it in GALLERY_TABS } ?: LibraryTab.CHRONO) }
    var albumSection by rememberSaveable { mutableStateOf(selectedTab.takeIf { it in ALBUM_TABS } ?: LibraryTab.ALBUMS) }
    var returnFromShortcut by rememberSaveable { mutableStateOf<LibraryShortcut?>(null) }
    var restoreScreensaverFocus by remember { mutableStateOf(false) }
    var showCollectionWaterfall by rememberSaveable { mutableStateOf(false) }
    val nas = SettingsStore.nas
    val homeOwner = remember(nas) { nas.localMediaOwnerKey() }
    val homeStore = remember(homeOwner) { HomeLayoutStore(homeOwner) }
    var homeLayout by remember(homeStore) { mutableStateOf(homeStore.read()) }
    var editingHome by remember(homeOwner) { mutableStateOf(false) }
    var homeSection by rememberSaveable(homeOwner) { mutableStateOf(homeLayout.sections.first()) }
    var homeSelections by rememberSaveable(homeOwner) { mutableStateOf(emptyMap<HomeSection, String>()) }
    var openedYear by rememberSaveable { mutableStateOf<Int?>(null) }
    var smartPlayRequest by remember { mutableStateOf<HomeCollection?>(null) }
    var homeFocusZone by rememberSaveable { mutableStateOf(HomeFocusZone.STRIP) }
    var homeHasFocus by remember { mutableStateOf(false) }
    var openedAlbumId by rememberSaveable { mutableStateOf<String?>(null) }
    var openedMediaTypeId by rememberSaveable { mutableStateOf<String?>(null) }
    var openedPersonId by rememberSaveable { mutableStateOf<String?>(null) }
    var openedSmartAlbumId by rememberSaveable { mutableStateOf<String?>(null) }
    var openedPlaceId by rememberSaveable { mutableStateOf<String?>(null) }
    var placeFocusIndex by rememberSaveable { mutableIntStateOf(0) }
    // 从人物详情 BACK 回来时要落回原来那张脸，否则一排人里跳回第一个很别扭
    var peopleFocusIndex by rememberSaveable { mutableStateOf(0) }
    // 从相册详情 BACK 回来时要落回刚才那个相册卡片；否则焦点掉到顶栏，得重新往下找
    var albumsFocusIndex by rememberSaveable { mutableIntStateOf(0) }
    var albumsFocusId by rememberSaveable { mutableStateOf<String?>(null) }
    var mediaTypesFocusIndex by rememberSaveable { mutableIntStateOf(0) }
    // 文件夹按层级浏览：当前所在目录（null = 扫描根目录层）。详情页/切 Tab 只销毁
    // Tab 组合，状态挂在本页才不会一进相册详情就退回根目录。
    var folderNavId by rememberSaveable { mutableStateOf<String?>(null) }
    var folderFocusIndex by rememberSaveable { mutableIntStateOf(0) }
    // 进入全屏看图或设置后，继续保留目录的返回落点。
    var folderReturnIndices by rememberSaveable { mutableStateOf(emptyMap<String, Int>()) }

    // 派生数据（全部空安全）
    val showMediaTypes = selectedTab == LibraryTab.MEDIA_TYPES
    val needsAllItems = showMediaTypes || selectedTab == LibraryTab.CHRONO
    val allItems = remember(needsAllItems, state.recent, state.albums, state.mediaByAlbum) {
        when {
            !needsAllItems -> emptyList()
            state.mediaByAlbum.isEmpty() -> state.recent
            else -> allPhotos(state)
        }
    }
    // 后台补齐年份时，截图、RAW 和全景筛选会重复扫描图库。只在该页计算，并让旧网格保持可用。
    val typeData by key(state.ownerAccountId, state.mediaByAlbum.keys) {
        rememberBackgroundState(showMediaTypes, allItems) {
            if (showMediaTypes) MediaTypeSnapshot(allItems, mediaTypeAlbums(allItems)) else null
        }
    }
    val typeLoading = state.timelineLoading || typeData?.source != allItems
    val mediaTypes = typeData?.groups.orEmpty()
    val openedMediaType = mediaTypes.firstOrNull { it.album.id == openedMediaTypeId }
    val onHome = selectedTab == LibraryTab.ALL
    val trackReviewDate = onHome && HomeSection.MEMORIES in homeLayout.visible
    var reviewDate by remember { mutableStateOf(LocalDate.now()) }
    LaunchedEffect(trackReviewDate) {
        if (!trackReviewDate) return@LaunchedEffect
        // 首页在电视上持续打开时，也按当地日期更新「往年今日」。
        while (isActive) {
            reviewDate = LocalDate.now()
            delay(FAMILY_REVIEW_DATE_CHECK_MS)
        }
    }
    // recent 是当前 NAS 账号的图库时间线，完整加载后包含所有日期。
    val familyData by key(state.ownerAccountId) {
        rememberBackgroundState(trackReviewDate, state.recent, reviewDate) {
            if (trackReviewDate) onThisDayCollections(state.recent, reviewDate) else null
        }
    }
    val familyCollections = familyData.orEmpty()
    val homeSections = homeLayout.menuSections(
        showMemories = homeSection == HomeSection.MEMORIES || familyCollections.isNotEmpty() || state.timelineError != null,
    )
    val showingYears = onHome && homeSection == HomeSection.YEARS
    val yearData by key(homeOwner) {
        val source = state.recent.takeIf { showingYears }
        rememberBackgroundState(source) { source?.let(::yearHomeCollections) }
    }
    val yearCollection = openedYear?.let { year -> yearData?.find { it.sourceId == year.toString() } }
    val favorites = remember(selectedTab, state.recent, state.albums, state.mediaByAlbum, FavoritesStore.ids) {
        if (selectedTab == LibraryTab.SMART) favoriteItems(state) else emptyList()
    }
    val pinnedIds = if (selectedTab == LibraryTab.ALBUMS) SettingsStore.pinnedAlbumIds else emptyList()
    val openedAlbum = openedAlbumId?.let { id ->
        val source = if (selectedTab == LibraryTab.FOLDER) state.folders else state.albums
        source.firstOrNull { it.id == id }
    }
    val openedPerson = openedPersonId?.let { id -> state.people.firstOrNull { it.id == id } }
    val openedSmartAlbum = openedSmartAlbumId?.let { id -> state.smartAlbums.firstOrNull { it.id == id } }
    val showingPlaces = selectedTab == LibraryTab.PLACES || onHome && homeSection == HomeSection.PLACES
    var mapIndex by remember { mutableStateOf<MapPlaces>(MapPlaces.Loading) }
    LaunchedEffect(showingPlaces, state.isOnline, placeRevision) {
        if (!showingPlaces) return@LaunchedEffect
        val cached = mapIndex.albums
        mapIndex = if (onLoadPlaceAlbums == null) {
            MapPlaces.NotRequested
        } else if (state.isOnline) {
            if (cached.isEmpty()) mapIndex = MapPlaces.Loading
            onLoadPlaceAlbums()?.let(MapPlaces::Ready) ?: MapPlaces.Unavailable(cached)
        } else {
            MapPlaces.Unavailable(cached)
        }
    }
    val mapPlaces = mapIndex.albums
    val placeTimeline = state.recent.takeIf { showingPlaces && mapPlaces.isEmpty() }
    val localPlaces by rememberBackgroundState(placeTimeline) {
        placeTimeline?.let { placeAlbums(it) }
    }
    val placeCards = remember(mapPlaces, localPlaces) {
        mapPlaces.ifEmpty { localPlaces.orEmpty().map { it.album } }
    }
    val readingPlaces = mapIndex == MapPlaces.Loading ||
        mapPlaces.isEmpty() && (state.timelineLoading || localPlaces == null)
    val openedPlace = openedPlaceId?.let { id -> placeCards.firstOrNull { it.id == id } }

    val homeCollections = when {
        !onHome -> emptyList()
        homeSection == HomeSection.SMART -> remember(state.smartAlbums) { smartHomeCollections(state) }
        homeSection == HomeSection.PEOPLE -> remember(state.people) { peopleHomeCollections(state.people) }
        homeSection == HomeSection.PLACES -> remember(placeCards) { placeHomeCollections(placeCards) }
        homeSection == HomeSection.YEARS -> yearData.orEmpty()
        else -> familyCollections
    }
    val selectedHomeId = homeSelections[homeSection]
    val homeIndex = remember(homeCollections, selectedHomeId) {
        homeCollections.indexOfFirst { it.id == selectedHomeId }.coerceAtLeast(0)
    }
    fun selectHomeCard(card: HomeCollection) {
        if (selectedHomeId != card.id) homeSelections = homeSelections + (homeSection to card.id)
    }
    val featuredItem = homeCollections.getOrNull(homeIndex)?.cover
    val hasHomeCollections = homeCollections.isNotEmpty()
    var previouslyHadHomeCollections by remember { mutableStateOf(hasHomeCollections) }

    // ---- 顶栏焦点 ----
    val tabRequesters = remember { TOP_LEVEL_TABS.map { FocusRequester() } }
    val homeRequester = remember { FocusRequester() }
    val homeRequesters = remember { HomeSection.entries.associateWith { FocusRequester() } }
    val customizeRequester = remember { FocusRequester() }
    val screensaverRequester = remember { FocusRequester() }
    val settingsRequester = remember { FocusRequester() }
    val phonePhotosRequester = remember { FocusRequester() }
    val artAlbumRequester = remember { FocusRequester() }
    val activeModule = topLevelTab(selectedTab)
    val sections = when (activeModule) {
        LibraryTab.CHRONO -> GALLERY_TABS
        LibraryTab.ALBUMS -> ALBUM_TABS
        else -> emptyList()
    }
    val sectionRequesters = remember { (GALLERY_TABS + ALBUM_TABS).associateWith { FocusRequester() } }
    val topFocus = remember { PendingFocus() }   // 顶栏精确落点
    val sectionFocus = remember { PendingFocus() }
    val contentFocus = remember { PendingFocus() } // 主内容精确落点
    LaunchedEffect(selectedTab, openedYear) {
        if (selectedTab != LibraryTab.FIND) onPrioritizeYear(openedYear)
    }
    LaunchedEffect(openedYear, yearCollection, yearData == null, state.timelineLoading) {
        if (openedYear != null && yearData != null && yearCollection == null && !state.timelineLoading) {
            openedYear = null
            contentFocus.requestBlock(BLOCK_CONTENT)
        }
    }
    // 刷新后已不可读的相册不可保留详情，也不能在后续翻页时意外重新打开。
    LaunchedEffect(openedAlbumId, openedAlbum, state.albumsLoaded) {
        if (selectedTab == LibraryTab.ALBUMS && openedAlbumId != null && openedAlbum == null && state.albumsLoaded) {
            openedAlbumId = null
            if (state.albums.isEmpty()) sectionFocus.request(sectionRequesters[LibraryTab.ALBUMS])
            else contentFocus.requestBlock(BLOCK_CONTENT)
        }
    }
    LaunchedEffect(hasHomeCollections) {
        if (previouslyHadHomeCollections != hasHomeCollections && selectedTab == LibraryTab.ALL &&
            homeHasFocus && !showCollectionWaterfall && !editingHome
        ) {
            contentFocus.requestBlock(BLOCK_CONTENT)
        }
        previouslyHadHomeCollections = hasHomeCollections
    }
    fun topRequester(tab: LibraryTab): FocusRequester = tabRequesters[TOP_LEVEL_TABS.indexOf(topLevelTab(tab))]
    fun focusMenu() {
        val requester = sectionRequesters[selectedTab]
        if (requester != null) sectionFocus.request(requester) else topFocus.request(topRequester(selectedTab))
    }
    fun focusBelowMenu() {
        val requester = if (onHome && !showCollectionWaterfall) homeRequesters[homeSection] else sectionRequesters[selectedTab]
        if (requester != null) sectionFocus.request(requester) else contentFocus.requestBlock(BLOCK_CONTENT)
    }
    fun selectTab(tab: LibraryTab) {
        homeHasFocus = false
        selectedTab = tab
        showCollectionWaterfall = false
        homeSection = homeLayout.sections.first()
        openedYear = null
        smartPlayRequest = null
        if (tab in GALLERY_TABS) gallerySection = tab
        if (tab in ALBUM_TABS) albumSection = tab
        openedAlbumId = null
        openedMediaTypeId = null
        openedPersonId = null
        openedSmartAlbumId = null
        openedPlaceId = null
    }
    fun selectTopTab(tab: LibraryTab) {
        selectTab(when (tab) {
            LibraryTab.CHRONO -> gallerySection
            LibraryTab.ALBUMS -> albumSection
            else -> tab
        })
    }
    fun closeCollectionWaterfall() {
        showCollectionWaterfall = false
        contentFocus.requestBlock(BLOCK_CONTENT)
    }
    fun selectHomeSection(section: HomeSection) {
        homeHasFocus = false
        if (homeSection != section) {
            smartPlayRequest = null
            homeSection = section
            homeFocusZone = HomeFocusZone.STRIP
        }
    }
    fun openHomeCard(collection: HomeCollection) {
        smartPlayRequest = null
        when (homeSection) {
            HomeSection.SMART -> openedSmartAlbumId = collection.sourceId
            HomeSection.PEOPLE -> openedPersonId = collection.sourceId
            HomeSection.PLACES -> openedPlaceId = collection.sourceId
            HomeSection.YEARS -> openedYear = collection.sourceId.toInt()
            HomeSection.MEMORIES -> onOpenCollectionViewer(
                ViewerRequest(collection.items, 0, collection.title, startSlideshow = true),
            )
        }
    }
    LaunchedEffect(smartPlayRequest) {
        val collection = smartPlayRequest ?: return@LaunchedEffect
        val id = collection.sourceId
        val items = onLoadSmartAlbumMedia(id)
        if (smartPlayRequest != collection) return@LaunchedEffect
        smartPlayRequest = null
        if (items.isNullOrEmpty()) {
            openedSmartAlbumId = id
        } else {
            onOpenCollectionViewer(
                ViewerRequest(
                    items, 0, collection.title, startSlideshow = true,
                    slideshowKey = SettingsStore.albumSlideshowKey("smart-category:$id"),
                ),
            )
        }
    }

    // 全屏详情恢复自己的焦点。其他页面返回时优先恢复发起导航的快捷入口。
    LaunchedEffect(Unit) {
        val shortcut = returnFromShortcut
        returnFromShortcut = null
        val hasContent = when (selectedTab) {
            LibraryTab.ALL -> hasHomeCollections || homeSection != HomeSection.SMART || state.smartAlbumsError != null
            LibraryTab.FIND -> true
            LibraryTab.CHRONO -> allItems.isNotEmpty()
            LibraryTab.RECENT -> state.recent.isNotEmpty()
            LibraryTab.ALBUMS -> state.albums.any { !it.isSmart }
            LibraryTab.MEDIA_TYPES -> allItems.isNotEmpty() || !state.timelineLoading
            LibraryTab.FOLDER -> state.folders.isNotEmpty()
            LibraryTab.PEOPLE -> state.people.isNotEmpty()
            LibraryTab.PLACES -> placeCards.isNotEmpty()
            LibraryTab.SMART -> favorites.isNotEmpty()
        }
        when {
            shortcut == LibraryShortcut.SETTINGS -> topFocus.request(settingsRequester)
            shortcut == LibraryShortcut.DISPLAY_ALBUMS -> contentFocus.requestBlock(BLOCK_CONTENT)
            shortcut == LibraryShortcut.PHONE_PHOTOS -> topFocus.request(phonePhotosRequester)
            shortcut == LibraryShortcut.ART_ALBUM -> topFocus.request(artAlbumRequester)
            openedAlbumId != null || openedMediaTypeId != null || openedPersonId != null ||
                openedSmartAlbumId != null || openedPlaceId != null || openedYear != null -> Unit
            hasContent -> contentFocus.requestBlock(BLOCK_CONTENT)
            else -> topFocus.request(topRequester(activeModule))
        }
    }

    LaunchedEffect(screensaverVisible) {
        if (!screensaverVisible && restoreScreensaverFocus) {
            restoreScreensaverFocus = false
            topFocus.request(screensaverRequester)
        }
    }

    ConsumeBlockRequest(topFocus, BLOCK_TOP, blockFallback = { topRequester(activeModule) })
    ConsumeBlockRequest(sectionFocus, BLOCK_CONTENT, blockFallback = { sectionRequesters[selectedTab] })

    // BACK：人物详情 → 人物列表；相册详情 → 相册网格（列表页的 BACK 由 Lead 外壳处理）
    BackHandler(enabled = openedSmartAlbum != null) {
        openedSmartAlbumId = null
        contentFocus.requestBlock(BLOCK_CONTENT)
    }
    BackHandler(enabled = selectedTab == LibraryTab.ALL && showCollectionWaterfall && openedSmartAlbumId == null) {
        closeCollectionWaterfall()
    }
    BackHandler(enabled = onHome && homeSection != homeLayout.sections.first() && !showCollectionWaterfall &&
        openedSmartAlbumId == null && openedPersonId == null && openedPlaceId == null && openedYear == null) {
        selectHomeSection(homeLayout.sections.first())
        sectionFocus.request(homeRequesters[homeSection])
    }
    BackHandler(enabled = smartPlayRequest != null) {
        smartPlayRequest = null
    }

    BackHandler(enabled = openedPlace != null) {
        openedPlaceId = null
        contentFocus.requestBlock(BLOCK_CONTENT)
    }

    BackHandler(enabled = openedAlbum != null) {
        openedAlbumId = null
        // 遥控器 BACK 走这里（不是详情页里的返回按钮）。相册网格已随详情页销毁，
        // 必须显式把焦点交还内容区，否则会落到顶栏 Tab —— 用户得重新往下找相册。
        contentFocus.requestBlock(BLOCK_CONTENT)
    }

    // 文件夹树里「往上一层」的唯一 BACK 出口：集中在外壳处理，避免与 Tab 退出
    // 抢 BackHandler 的注册顺序（多个 enabled 回调谁先谁后取决于组合顺序，别赌）。
    fun upFolder(parentId: String?) {
        folderFocusIndex = folderNavId?.let { folderReturnIndices[it] } ?: 0
        folderNavId = parentId
        contentFocus.requestBlock(BLOCK_CONTENT)
    }

    BackHandler(enabled = openedAlbum == null && openedMediaType == null && openedPerson == null && openedSmartAlbum == null &&
        openedPlace == null && selectedTab != LibraryTab.ALL) {
        if (selectedTab == LibraryTab.FOLDER && folderNavId != null) {
            val parentId = state.folders.firstOrNull { it.id == folderNavId }
                ?.parentId?.takeIf { it.isNotBlank() }
            upFolder(parentId)
        } else {
            val destination = if (selectedTab == activeModule) LibraryTab.ALL else activeModule
            selectTab(destination)
            if (destination == LibraryTab.ALL) {
                contentFocus.requestBlock(BLOCK_CONTENT)
            } else {
                topFocus.request(topRequester(destination))
            }
        }
    }

    if (editingHome) {
        HomeLayoutEditor(
            layout = homeLayout,
            onSave = { next ->
                homeStore.save(next)
                homeLayout = next
                selectHomeSection(next.sections.first())
                editingHome = false
                sectionFocus.request(homeRequesters[homeSection])
            },
            onCancel = {
                editingHome = false
                sectionFocus.request(customizeRequester)
            },
        )
        return
    }

    // 进入相册/人物/智能分类详情时切换成沉浸式全屏：去掉顶栏与底部提示，
    // 用封面铺满整屏做背景（窗口本身已全屏，见 MainActivity），
    // 让大屏真正用来展示照片，而不是被控件挤成一小块网格。
    val detailOpen = openedAlbum != null || openedMediaType != null ||
        openedPerson != null || openedSmartAlbum != null || openedPlace != null || yearCollection != null
    val detailCover = when {
        openedAlbum != null -> openedAlbum?.coverUrl.orEmpty()
        openedMediaType != null -> openedMediaType.album.coverUrl
        openedSmartAlbum != null -> openedSmartAlbum?.coverUrl.orEmpty()
        openedPlace != null -> openedPlace.coverUrl
        yearCollection != null -> yearCollection.cover.thumbnailUrl
        openedPerson != null -> openedPerson?.coverUrl.orEmpty()
        else -> ""
    }
    val immersiveHome = selectedTab == LibraryTab.ALL && !showCollectionWaterfall && openedAlbum == null &&
        openedPerson == null && openedSmartAlbum == null && featuredItem != null
    if (detailOpen) DetailBackdrop(detailCover, modifier.fillMaxSize())
    else if (immersiveHome) CinemaBackdrop(featuredItem!!, modifier.fillMaxSize())
    else LibraryBackdrop(modifier.fillMaxSize())

    Column(Modifier.fillMaxSize()) {
        if (!detailOpen) {
            GalleryTopBar(
                tabs = TOP_LEVEL_TABS,
                selectedTab = activeModule,
                connectionName = state.connectionName,
                isOnline = state.isOnline,
                isConnecting = state.isConnecting,
                onTabClick = ::selectTopTab,
                onTabFocused = { tab ->
                    if (tab != topLevelTab(selectedTab)) selectTopTab(tab)
                },
                tabFocusRequesters = tabRequesters,
                homeRequester = homeRequester,
                artAlbumRequester = artAlbumRequester,
                screensaverRequester = screensaverRequester,
                settingsRequester = settingsRequester,
                onHome = { selectTab(LibraryTab.ALL) },
                onArtAlbum = {
                    returnFromShortcut = LibraryShortcut.ART_ALBUM
                    onNavigate(AppRoute.ArtAlbum)
                },
                onScreensaver = {
                    restoreScreensaverFocus = true
                    onNavigate(AppRoute.ScreensaverPreview)
                },
                onSettings = {
                    returnFromShortcut = LibraryShortcut.SETTINGS
                    onNavigate(AppRoute.Settings)
                },
                onPhonePhotos = {
                    returnFromShortcut = LibraryShortcut.PHONE_PHOTOS
                    onNavigate(AppRoute.PhonePhotos)
                },
                phonePhotosRequester = phonePhotosRequester,
                onTabDown = ::focusBelowMenu,
            )
            if (state.isConnecting) {
                Text(
                    "正在连接 NAS…",
                    modifier = Modifier.padding(
                        horizontal = TvDimen.ScreenPadding,
                        vertical = TvDimen.SpaceXs,
                    ),
                    color = TvColor.TextSecondary,
                    fontSize = TvType.Caption,
                )
            }
        }

        if (onHome && !detailOpen && !showCollectionWaterfall) {
            LibrarySectionBar(
                sections = homeSections,
                selectedTab = homeSection,
                label = { it.label },
                requesters = homeSections.map(homeRequesters::getValue),
                actionLabel = "自定义首页",
                actionRequester = customizeRequester,
                onUp = ::focusMenu,
                onSelect = ::selectHomeSection,
                onDown = { contentFocus.requestBlock(BLOCK_CONTENT) },
                onAction = {
                    homeHasFocus = false
                    smartPlayRequest = null
                    editingHome = true
                },
            )
        } else if (sections.isNotEmpty() && !detailOpen) {
            LibrarySectionBar(
                sections = sections,
                selectedTab = selectedTab,
                requesters = sections.map(sectionRequesters::getValue),
                label = ::sectionLabel,
                actionLabel = "$galleryColumns 列".takeIf { activeModule == LibraryTab.CHRONO },
                actionDescription = "图库列数，当前 $galleryColumns 列",
                onUp = { topFocus.request(topRequester(activeModule)) },
                onSelect = { tab -> if (tab != selectedTab) selectTab(tab) },
                onDown = { contentFocus.requestBlock(BLOCK_CONTENT) },
                onAction = {
                    val options = SettingsStore.galleryColumnOptions
                    val next = if (galleryColumns < options.last) galleryColumns + 1 else options.first
                    SettingsStore.updateGalleryColumns(next)
                },
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            // 人物、文件夹或智能分类已有数据时，仍允许浏览这些模块。
            val isEmptyLibrary = !state.timelineLoading && state.timelineError == null && state.albumsLoaded && state.albumsError == null &&
                state.smartAlbumsLoaded && state.smartAlbumsError == null && state.peopleLoaded && state.peopleError == null &&
                state.foldersLoaded && state.foldersError == null &&
                state.recent.isEmpty() && state.albums.isEmpty() &&
                state.people.isEmpty() && state.smartAlbums.isEmpty() && state.folders.isEmpty()
            when {
                isEmptyLibrary && (selectedTab == LibraryTab.ALBUMS || selectedTab == LibraryTab.FOLDER) ->
                    LibraryEmptyState(onOpenSettings = { onNavigate(AppRoute.Settings) })

                openedSmartAlbum != null -> SmartCategoryDetailPane(
                    album = openedSmartAlbum,
                    onBack = {
                        openedSmartAlbumId = null
                        contentFocus.requestBlock(BLOCK_CONTENT)
                    },
                    onOpenPhoto = onOpenPhoto,
                    onOpenVideo = onOpenVideo,
                    onLoadMedia = onLoadSmartAlbumMedia,
                    onOpenCollectionViewer = onOpenCollectionViewer,
                )

                yearCollection != null -> {
                    val coverage = searchCoverage(
                        openedYear, state.timelineYears, state.timelineLoadedYears, state.timelineFailedYears,
                        state.timelineLoading, state.timelineError,
                    )
                    RemoteMediaDetailPane(
                        requestId = yearCollection.sourceId,
                        stateKey = yearCollection.id,
                        title = yearCollection.title,
                        contextTitle = yearCollection.title,
                        loadingText = "正在读取这一年的照片与视频…",
                        emptyCount = "0 项",
                        failureTitle = "读取失败",
                        failureSubtitle = "",
                        emptyTitle = "这一年暂无照片或视频",
                        emptySubtitle = "",
                        emptyIcon = Icons.Outlined.Image,
                        localMedia = yearCollection.items,
                        localLoading = coverage.loading,
                        localError = coverage.error,
                        onRetryLocal = onRetryTimeline,
                        onBack = {
                            openedYear = null
                            contentFocus.requestBlock(BLOCK_CONTENT)
                        },
                        onOpenPhoto = onOpenPhoto,
                        onOpenVideo = onOpenVideo,
                        onOpenCollectionViewer = onOpenCollectionViewer,
                    )
                }

                openedMediaType != null -> RemoteMediaDetailPane(
                    requestId = openedMediaType.album.id,
                    stateKey = openedMediaType.album.id,
                    title = openedMediaType.album.name,
                    contextTitle = openedMediaType.album.name,
                    loadingText = "正在读取媒体…",
                    emptyCount = "0 项",
                    failureTitle = "读取失败",
                    failureSubtitle = "",
                    emptyTitle = "暂无此类型的媒体",
                    emptySubtitle = "",
                    emptyIcon = Icons.Outlined.Image,
                    localMedia = openedMediaType.items,
                    localLoading = typeLoading,
                    localError = state.timelineError,
                    onRetryLocal = onRetryTimeline,
                    onBack = {
                        openedMediaTypeId = null
                        contentFocus.requestBlock(BLOCK_CONTENT)
                    },
                    onOpenPhoto = onOpenPhoto,
                    onOpenVideo = onOpenVideo,
                    onOpenCollectionViewer = onOpenCollectionViewer,
                )

                openedAlbum != null -> AlbumDetailPane(
                    album = openedAlbum,
                    onBack = {
                        openedAlbumId = null
                        // 相册网格已随详情页销毁（remember 状态没了），不显式交还焦点就会
                        // 掉到顶栏 Tab 上 —— 用户得重新按下方向键找回相册。与人物详情同款处理。
                        contentFocus.requestBlock(BLOCK_CONTENT)
                    },
                    onOpenPhoto = onOpenPhoto,
                    onOpenVideo = onOpenVideo,
                    onLoadMedia = onLoadAlbumMedia,
                    onLoadPages = onLoadAlbumPages.takeIf { selectedTab == LibraryTab.ALBUMS },
                    pinned = openedAlbum.id in pinnedIds,
                    onTogglePin = if (selectedTab == LibraryTab.ALBUMS) ({
                        SettingsStore.togglePinnedAlbum(openedAlbum.id)
                    }) else null,
                    onOpenCollectionViewer = onOpenCollectionViewer,
                )

                openedPlace != null -> RemoteMediaDetailPane(
                    requestId = openedPlace.id,
                    stateKey = "place:${openedPlace.id}",
                    title = openedPlace.name,
                    contextTitle = "地点 · ${openedPlace.name}",
                    loadingText = "正在整理此地点的照片与视频…",
                    emptyCount = "暂无照片或视频",
                    failureTitle = "读取这个地点失败",
                    failureSubtitle = "请检查 NAS 连接，然后重试",
                    emptyTitle = "这个地点暂时没有媒体",
                    emptySubtitle = "图库更新后会同步到地点列表",
                    emptyIcon = Icons.Outlined.Place,
                    onBack = {
                        openedPlaceId = null
                        contentFocus.requestBlock(BLOCK_CONTENT)
                    },
                    onOpenPhoto = onOpenPhoto,
                    onOpenVideo = onOpenVideo,
                    onLoadMedia = onLoadPlaceMedia,
                    localMedia = localPlaces?.firstOrNull { it.album.id == openedPlace.id }?.media,
                    onOpenCollectionViewer = onOpenCollectionViewer,
                )

                openedPerson != null -> PersonDetailPane(
                    person = openedPerson,
                    onBack = {
                        openedPersonId = null
                        // 详情页里的卡片已随组合销毁，焦点不会自己回来；显式交还给人物列表
                        contentFocus.requestBlock(BLOCK_CONTENT)
                    },
                    onOpenPhoto = onOpenPhoto,
                    onOpenVideo = onOpenVideo,
                    onLoadPhotos = onLoadPersonPhotos,
                )

                // 从原片返回时，等后台生成分组再交还焦点，避免先跳到其他页签或导航按钮。
                (onHome && homeSection == HomeSection.MEMORIES && familyData == null) ||
                    (showingYears && yearData == null) || (openedMediaTypeId != null && typeData == null) ->
                    EmptyState("正在整理照片…", modifier = Modifier.fillMaxSize())

                else -> when (selectedTab) {
                    LibraryTab.ALL -> if (showCollectionWaterfall) {
                        HomeCollectionWaterfall(
                            collections = homeCollections,
                            selectedIndex = homeIndex,
                            onSelect = ::selectHomeCard,
                            onOpenCollection = ::openHomeCard,
                            contentFocus = contentFocus,
                            onUpToTopBar = ::focusMenu,
                            onClose = ::closeCollectionWaterfall,
                            loading = !state.smartAlbumsLoaded,
                            error = state.smartAlbumsError,
                            onRetry = onRetryLibrary,
                        )
                    } else {
                        val smart = homeSection == HomeSection.SMART
                        val timeline = homeSection == HomeSection.YEARS || homeSection == HomeSection.MEMORIES
                        val loading = when (homeSection) {
                            HomeSection.SMART -> !state.smartAlbumsLoaded
                            HomeSection.PEOPLE -> !state.peopleLoaded
                            HomeSection.PLACES -> readingPlaces
                            else -> state.timelineLoading
                        }
                        val error = when (homeSection) {
                            HomeSection.SMART -> state.smartAlbumsError
                            HomeSection.PEOPLE -> state.peopleError
                            HomeSection.PLACES -> if (mapIndex is MapPlaces.Unavailable && !readingPlaces)
                                "暂时无法读取飞牛地图" else state.timelineError
                            else -> state.timelineError
                        }
                        ImmersiveHome(
                            collections = homeCollections,
                            title = homeSection.label,
                            emptyMessage = when (homeSection) {
                                HomeSection.SMART -> "暂无智能分类"
                                HomeSection.PEOPLE -> "暂无已识别的人物"
                                HomeSection.PLACES -> "还没有带地点的照片或视频"
                                HomeSection.YEARS -> "暂无照片或视频"
                                HomeSection.MEMORIES -> "暂无往年这几天的照片"
                            },
                            loading = state.isConnecting || loading,
                            error = error,
                            onRetry = if (timeline) onRetryTimeline else onRetryLibrary,
                            selectedIndex = homeIndex,
                            onSelect = ::selectHomeCard,
                            lastZone = homeFocusZone,
                            onZoneChange = {
                                homeFocusZone = it
                                homeHasFocus = true
                            },
                            primaryPlays = smart || homeSection == HomeSection.MEMORIES,
                            onPrimaryAction = { if (smart) smartPlayRequest = it else openHomeCard(it) },
                            onOpenCollection = ::openHomeCard,
                            secondaryLabel = "查看".takeIf { smart && hasHomeCollections },
                            onSecondaryAction = { homeCollections.getOrNull(homeIndex)?.let(::openHomeCard) },
                            onDownFromStrip = if (!smart) null else ({
                                smartPlayRequest = null
                                homeHasFocus = false
                                showCollectionWaterfall = true
                                contentFocus.requestBlock(BLOCK_CONTENT)
                            }),
                            contentFocus = contentFocus,
                            onUpToTopBar = {
                                homeHasFocus = false
                                sectionFocus.request(homeRequesters[homeSection])
                            },
                        )
                    }

                    LibraryTab.CHRONO -> GalleryTimelineTab(
                        items = allItems,
                        columns = galleryColumns,
                        loading = state.timelineLoading,
                        error = state.timelineError,
                        onOpenPhoto = onOpenPhoto,
                        onOpenVideo = onOpenVideo,
                        contentFocus = contentFocus,
                        onUpToMenu = ::focusMenu,
                        onRetry = onRetryTimeline,
                    )

                    LibraryTab.ALBUMS -> {
                        val albums = remember(state.albums, pinnedIds) { orderedAlbums(state.albums, pinnedIds) }
                        val restoreIndex = albums.restoreCardIndex(albumsFocusId, albumsFocusIndex) { it.id }
                        AlbumGrid(
                            albums = albums,
                            pinned = remember(pinnedIds) { pinnedIds.toSet() },
                            title = "相册",
                            count = if (state.albumsLoaded && state.albumsError == null) "${albums.size} 本相册"
                                else "已加载 ${albums.size} 本",
                            emptyTitle = if (state.albumsLoaded) "还没有相册" else "正在读取相册…",
                            emptySubtitle = if (state.albumsLoaded) "请在飞牛相册中添加照片" else "",
                            icon = Icons.Outlined.Album,
                            coverFor = { albumCoverUrl(state, it) },
                            onOpenAlbum = { openedAlbumId = it.id },
                            contentFocus = contentFocus,
                            restoreIndex = restoreIndex,
                            onFocusAlbum = {
                                albumsFocusIndex = it
                                albumsFocusId = albums[it].id
                            },
                            onFirstRowUp = ::focusMenu,
                            error = state.albumsError,
                            onRetry = onRetryAlbums,
                        )
                    }

                    LibraryTab.MEDIA_TYPES -> AlbumGrid(
                        albums = if (typeLoading && allItems.isEmpty()) emptyList()
                            else mediaTypes.map { it.album },
                        title = "媒体类型",
                        count = if (typeLoading) "正在读取…" else "",
                        emptyTitle = "正在读取媒体…",
                        emptySubtitle = "",
                        icon = Icons.Outlined.Image,
                        onOpenAlbum = { openedMediaTypeId = it.id },
                        contentFocus = contentFocus,
                        compact = true,
                        restoreIndex = mediaTypesFocusIndex,
                        onFocusAlbum = { mediaTypesFocusIndex = it },
                        onFirstRowUp = ::focusMenu,
                        error = state.timelineError,
                        onRetry = onRetryTimeline,
                    )

                    LibraryTab.FOLDER -> FoldersTab(
                        folders = state.folders,
                        loaded = state.foldersLoaded,
                        error = state.foldersError,
                        currentFolderId = folderNavId,
                        onEnterFolder = { childId, fromIndex ->
                            folderReturnIndices = folderReturnIndices + (childId to fromIndex)
                            folderNavId = childId
                            folderFocusIndex = 0
                            contentFocus.requestBlock(BLOCK_CONTENT)
                        },
                        onUpFolder = { parentId -> upFolder(parentId) },
                        onResetFolder = {
                            folderNavId = null
                            folderFocusIndex = 0
                            contentFocus.requestBlock(BLOCK_CONTENT)
                        },
                        coverFor = { albumCoverUrl(state, it) },
                        onOpenAlbum = { openedAlbumId = it.id },
                        contentFocus = contentFocus,
                        restoreIndex = folderFocusIndex,
                        onFocusAlbum = { folderFocusIndex = it },
                        onFirstRowUp = ::focusMenu,
                        onRetry = onRetryLibrary,
                    )

                    LibraryTab.PEOPLE -> PeopleTab(
                        people = state.people,
                        peopleLoaded = state.peopleLoaded,
                        onOpenPerson = { openedPersonId = it.id },
                        contentFocus = contentFocus,
                        restoreIndex = peopleFocusIndex,
                        onFocusPerson = { peopleFocusIndex = it },
                        onUpToTopBar = ::focusMenu,
                        error = state.peopleError,
                        onRetry = onRetryLibrary,
                    )

                    LibraryTab.PLACES -> AlbumGrid(
                        albums = placeCards,
                        title = "地点",
                        count = when {
                            readingPlaces -> "正在读取地点…"
                            else -> "${placeCards.size} 个地点 · ${placeCards.sumOf { it.itemCount.toLong() }} 项"
                        },
                        emptyTitle = when {
                            readingPlaces -> "正在读取地点…"
                            mapIndex is MapPlaces.Unavailable -> "暂时无法读取飞牛地图"
                            state.timelineError != null -> "暂时无法读取图库地点"
                            else -> "还没有带地点的照片或视频"
                        },
                        emptySubtitle = "带拍摄地点的媒体会自动归到这里",
                        icon = Icons.Outlined.Place,
                        onOpenAlbum = { openedPlaceId = it.id },
                        contentFocus = contentFocus,
                        restoreIndex = placeFocusIndex,
                        onFocusAlbum = { placeFocusIndex = it },
                        onFirstRowUp = ::focusMenu,
                        error = if (!readingPlaces && (mapIndex is MapPlaces.Unavailable || state.timelineError != null)) {
                            "可重新读取飞牛地图和图库地点"
                        } else null,
                        onRetry = onRetryLibrary,
                    )

                    LibraryTab.RECENT -> RecentTab(
                        state = state,
                        columns = galleryColumns,
                        onOpenPhoto = onOpenPhoto,
                        onOpenVideo = onOpenVideo,
                        contentFocus = contentFocus,
                        onFirstRowUp = ::focusMenu,
                        onRetry = onRetryTimeline,
                    )

                    LibraryTab.FIND -> FindMediaTab(
                        timeline = state.recent,
                        availableYears = state.timelineYears,
                        loadedYears = state.timelineLoadedYears,
                        failedYears = state.timelineFailedYears,
                        onPrioritizeYear = onPrioritizeYear,
                        loading = state.timelineLoading,
                        error = state.timelineError,
                        contentFocus = contentFocus,
                        onUpToMenu = ::focusMenu,
                        onRetry = onRetryTimeline,
                        onOpenPhoto = onOpenPhoto,
                        onOpenVideo = onOpenVideo,
                        columns = galleryColumns,
                    )

                    LibraryTab.SMART -> FavoritesTab(
                        favorites = favorites,
                        columns = galleryColumns,
                        onOpenPhoto = onOpenPhoto,
                        onOpenVideo = onOpenVideo,
                        contentFocus = contentFocus,
                        onFirstRowUp = ::focusMenu,
                    )
                }
            }
        }
        if (!detailOpen && selectedTab != LibraryTab.ALL) {
            GalleryNavigationHint(
                label = sectionLabel(selectedTab),
                hint = "方向键 移动    ·    确认 打开    ·    返回 上一级",
            )
        }
    }
}

/**
 * 详情页满屏背景：封面铺满整屏 + 上下渐变压暗，保证标题/卡片文字可读。
 * 窗口本身已是全屏（MainActivity 隐藏系统栏），这里只负责视觉上的「大屏沉浸感」：
 * 进入相册/人物/智能分类后不再是一块小网格贴在纯黑底上。
 */
@Composable
private fun DetailBackdrop(coverUrl: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().background(TvColor.Bg)) {
        if (coverUrl.isNotBlank()) {
            MediaImage(
                url = coverUrl,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                targetWidth = TvImage.DetailBackdropPx,
            )
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to TvColor.Bg.copy(alpha = 0.82f),
                    0.28f to TvColor.Bg.copy(alpha = 0.34f),
                    0.72f to TvColor.Bg.copy(alpha = 0.58f),
                    1f to TvColor.Bg.copy(alpha = 0.94f),
                ),
            ),
        )
    }
}

// ============================== Tab 3：相册网格 ==============================

@Composable
private fun AlbumGrid(
    albums: List<Album>,
    title: String,
    count: String,
    emptyTitle: String,
    emptySubtitle: String,
    icon: ImageVector,
    coverFor: (Album) -> String = { it.coverUrl },
    onOpenAlbum: (Album) -> Unit,
    contentFocus: PendingFocus,
    compact: Boolean = false,
    pinned: Set<String> = emptySet(),
    /** 从相册详情 BACK 回来时要落回的相册索引（外层 rememberSaveable 记住的落点） */
    restoreIndex: Int = 0,
    /** 聚焦变化上报给外层保存，详情页返回后才有「回到原来那个相册」可言 */
    onFocusAlbum: (Int) -> Unit = {},
    onFirstRowUp: () -> Unit,
    error: String?,
    onRetry: () -> Unit,
) {
    val columns = ALBUM_GRID_COLUMNS
    // 恢复位置可能已滚出可视区，而 LazyGrid 只组合可见项：让网格直接初始化在恢复位置
    // 所在行，目标卡片才在组合树里，requestFocus 才有意义（与 PeopleTab 同款处理）。
    val focusedIndex = restoreIndex.coerceIn(0, albums.lastIndex.coerceAtLeast(0))
    val gridState = rememberLazyGridState(
        initialFirstVisibleItemIndex = (focusedIndex / columns) * columns,
    )
    val retryRequester = remember { FocusRequester() }
    val onUp: () -> Unit = { if (error != null) retryRequester.requestFocus() else onFirstRowUp() }

    val gridBottomInset = if (compact) 0 else with(LocalDensity.current) { 56.dp.roundToPx() }
    val attached = rememberGridRequesters(
        contentFocus, gridState, albums.getOrNull(focusedIndex)?.id, focusedIndex, columns, gridBottomInset,
        fallback = retryRequester.takeIf { error != null },
    )

    Column(Modifier.fillMaxSize()) {
        if (!compact) {
            SectionHeader(
                title = title,
                trailing = count,
                modifier = Modifier.padding(horizontal = TvDimen.ScreenPadding, vertical = TvDimen.SpaceM),
            )
        } else if (count.isNotBlank() && albums.isNotEmpty()) {
            Text(
                count,
                color = TvColor.TextSecondary,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = TvDimen.ScreenPadding, vertical = TvDimen.SpaceXs),
            )
        }
        if (error != null) LibraryRetryNotice(
            message = error,
            focusRequester = retryRequester,
            onRetry = {
                if (albums.isEmpty()) onFirstRowUp() else contentFocus.requestBlock(BLOCK_CONTENT)
                onRetry()
            },
            onUp = onFirstRowUp,
            onDown = if (albums.isNotEmpty()) ({ contentFocus.requestBlock(BLOCK_CONTENT) }) else null,
        )
        if (albums.isEmpty()) {
            EmptyState(
                title = if (error == null) emptyTitle else "暂时无法读取$title",
                subtitle = if (error == null) emptySubtitle else "",
                modifier = Modifier.fillMaxSize(),
                icon = icon,
            )
        } else {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(columns),
                contentPadding = if (compact) PaddingValues(
                    horizontal = TvDimen.ScreenPadding,
                    vertical = TvDimen.SpaceS,
                ) else GridContentPadding,
                horizontalArrangement = Arrangement.spacedBy(TvDimen.SpaceM),
                verticalArrangement = Arrangement.spacedBy(TvDimen.SpaceM),
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(albums, key = { _, it -> it.id }) { index, album ->
                    AlbumCard(
                        album = album,
                        pinned = album.id in pinned,
                        coverUrl = coverFor(album),
                        width = ALBUM_CELL_W,
                        height = ALBUM_CELL_H,
                        focusRequester = rememberCardRequester(album.id, attached),
                        onClick = {
                            onFocusAlbum(index)
                            onOpenAlbum(album)
                        },
                        onFocusChanged = { focused ->
                            if (focused) {
                                onFocusAlbum(index)
                            }
                        },
                        onUp = if (index < columns) onUp else null,
                        onDown = null,
                        secondaryText = album.subtitle.takeIf {
                            album.type == AlbumType.SMART_PLACE && it.isNotBlank()
                        }?.let { "${album.itemCount} 项 · $it" },
                    )
                }
            }
        }
    }
}

// ============================== Tab：文件夹（按层级逐级浏览） ==============================

/** 文件夹网格里的一格：两张导航卡 + 当前层的直接子目录。 */
private sealed interface FolderEntry {
    val key: String

    /** 返回上一级 */
    data object Up : FolderEntry {
        override val key: String = "folder-nav-up"
    }

    /** 查看当前目录自己的照片（有子目录的文件夹也能看到本层照片） */
    data class ViewMedia(val album: Album) : FolderEntry {
        override val key: String = "folder-nav-media:${album.id}"
    }

    /** 一个子目录 */
    data class Child(val album: Album) : FolderEntry {
        override val key: String = album.id
    }
}

/**
 * 文件夹 Tab 按磁盘目录**逐层**浏览：只列当前层的直接子目录，不再把扫描根目录、
 * 子目录、孙目录平铺在同一个网格里（用户反馈「全部列在一起」）。
 *
 * - 根层显示扫描根目录；点有子目录的卡片下钻一层，点叶子目录直接看它的照片；
 * - 进入目录后网格前两格固定是「返回上一级」与「查看本目录照片」，
 *   保证下钻后仍能看到该目录自己的媒体；遥控器 BACK 也返回上一层；
 * - 面包屑显示完整路径，返回时焦点落回进入该目录的那张卡。
 */
@Composable
private fun FoldersTab(
    folders: List<Album>,
    loaded: Boolean,
    error: String?,
    currentFolderId: String?,
    onEnterFolder: (folderId: String, fromIndex: Int) -> Unit,
    onUpFolder: (parentId: String?) -> Unit,
    onResetFolder: () -> Unit,
    onOpenAlbum: (Album) -> Unit,
    contentFocus: PendingFocus,
    restoreIndex: Int = 0,
    onFocusAlbum: (Int) -> Unit = {},
    onFirstRowUp: () -> Unit,
    onRetry: () -> Unit,
    /** 目录封面：优先 cover 接口给的 poster，拿不到时用时间线同路径照片兜底 */
    coverFor: (Album) -> String = { it.coverUrl },
) {
    val hierarchy = remember(folders) { FolderHierarchy(folders) }
    val current = hierarchy.folder(currentFolderId)
    // 刷新 / 换账号后当前目录可能已不在新数据里：退回根层，别卡在空白页。
    LaunchedEffect(currentFolderId, folders, loaded, error) {
        if (loaded && error == null && currentFolderId != null && current == null) onResetFolder()
    }

    val crumbs = hierarchy.breadcrumb(currentFolderId)
    val children = hierarchy.childrenOf(currentFolderId)
    val entries: List<FolderEntry> = remember(currentFolderId, folders) {
        buildList<FolderEntry> {
            if (currentFolderId != null) {
                add(FolderEntry.Up)
                current?.let { add(FolderEntry.ViewMedia(it)) }
            }
            children.forEach { add(FolderEntry.Child(it)) }
        }
    }
    val parentName = hierarchy.folder(hierarchy.parentOf(currentFolderId))?.name

    // 换层时整棵子树重建：gridState / focusedIndex / FocusRequester 都从新一层重新初始化。
    key(currentFolderId) {
        val columns = ALBUM_GRID_COLUMNS
        val safeRestore = restoreIndex.coerceIn(0, entries.lastIndex.coerceAtLeast(0))
        val gridState = rememberLazyGridState(
            initialFirstVisibleItemIndex = (safeRestore / columns) * columns,
        )
        val requesters = remember { mutableListOf<FocusRequester>() }
        val retryRequester = remember { FocusRequester() }
        var focusedIndex by remember { mutableIntStateOf(safeRestore) }
        val toHeader: () -> Unit = { if (error != null) retryRequester.requestFocus() else onFirstRowUp() }

        ConsumeBlockRequest(contentFocus, BLOCK_CONTENT, blockFallback = {
            if (entries.isEmpty()) retryRequester.takeIf { error != null }
            else requesterAt(requesters, focusedIndex.coerceIn(0, entries.lastIndex))
        })
        // 遥控器 BACK 统一由 LibraryScreen 处理（文件夹树里往上一层 / 根层退出 Tab）。
        val gridBottomInset = with(LocalDensity.current) { 56.dp.roundToPx() }
        LaunchedEffect(focusedIndex) { scrollGridTo(gridState, focusedIndex, columns, gridBottomInset) }

        Column(Modifier.fillMaxSize()) {
            Column(Modifier.padding(horizontal = TvDimen.ScreenPadding, vertical = TvDimen.SpaceM)) {
                SectionHeader(
                    title = current?.name ?: "文件夹",
                    trailing = when {
                        error != null -> "读取失败"
                        !loaded -> "正在读取…"
                        currentFolderId == null -> "${children.size} 个扫描目录"
                        else -> "${children.size} 个子目录"
                    },
                )
                if (crumbs.isNotEmpty()) {
                    Text(
                        text = "文件夹 › " + crumbs.joinToString(" › ") { it.name },
                        color = TvColor.TextTertiary,
                        fontSize = TvType.Caption,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (error != null) LibraryRetryNotice(
                message = error,
                focusRequester = retryRequester,
                onRetry = { onFirstRowUp(); onRetry() },
                onUp = onFirstRowUp,
                onDown = if (entries.isNotEmpty()) ({ contentFocus.requestBlock(BLOCK_CONTENT) }) else null,
            )
            if (entries.isEmpty()) {
                EmptyState(
                    title = if (error != null) "文件夹暂时无法读取" else if (loaded) "没有可浏览的文件夹" else "正在读取文件夹…",
                    subtitle = if (error == null) "在飞牛「相册」设置里添加要扫描的照片目录后会显示在这里" else "",
                    modifier = Modifier.fillMaxSize(),
                    icon = Icons.Outlined.Folder,
                )
            } else {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(columns),
                    contentPadding = GridContentPadding,
                    horizontalArrangement = Arrangement.spacedBy(TvDimen.SpaceM),
                    verticalArrangement = Arrangement.spacedBy(TvDimen.SpaceM),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(entries, key = { _, it -> it.key }) { index, entry ->
                        val onFocusChanged = { focused: Boolean ->
                            if (focused) {
                                focusedIndex = index
                                onFocusAlbum(index)
                            }
                        }
                        val onUp = if (index < columns) toHeader else null
                        when (entry) {
                            is FolderEntry.Up -> FolderNavCard(
                                title = "返回上一级",
                                caption = parentName?.let { "返回「$it」" } ?: "返回扫描目录",
                                icon = Icons.AutoMirrored.Filled.ArrowBack,
                                width = ALBUM_CELL_W,
                                height = ALBUM_CELL_H,
                                focusRequester = requesterAt(requesters, index),
                                onClick = { onUpFolder(hierarchy.parentOf(currentFolderId)) },
                                onFocusChanged = onFocusChanged,
                                onUp = onUp,
                            )

                            is FolderEntry.ViewMedia -> FolderNavCard(
                                title = "查看本目录照片",
                                caption = "「${entry.album.name}」中的照片与视频",
                                icon = Icons.Outlined.Image,
                                width = ALBUM_CELL_W,
                                height = ALBUM_CELL_H,
                                focusRequester = requesterAt(requesters, index),
                                onClick = { onOpenAlbum(entry.album) },
                                onFocusChanged = onFocusChanged,
                                onUp = onUp,
                            )

                            is FolderEntry.Child -> {
                                val childCount = hierarchy.childrenOf(entry.album.id).size
                                AlbumCard(
                                    album = entry.album,
                                    coverUrl = coverFor(entry.album),
                                    width = ALBUM_CELL_W,
                                    height = ALBUM_CELL_H,
                                    focusRequester = requesterAt(requesters, index),
                                    onClick = {
                                        if (childCount > 0) onEnterFolder(entry.album.id, index)
                                        else onOpenAlbum(entry.album)
                                    },
                                    onFocusChanged = onFocusChanged,
                                    onUp = onUp,
                                    onDown = null,
                                    secondaryText = when {
                                        childCount > 0 -> "$childCount 个子文件夹"
                                        entry.album.itemCount > 0 -> "${entry.album.itemCount} 项"
                                        else -> "文件夹"
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ============================== 图库 · 最近拍摄 ==============================

@Composable
private fun RecentTab(
    state: LibraryState,
    columns: Int,
    onOpenPhoto: (List<MediaItem>, Int, String) -> Unit,
    onOpenVideo: (List<MediaItem>, Int, String) -> Unit,
    contentFocus: PendingFocus,
    onFirstRowUp: () -> Unit,
    onRetry: () -> Unit,
) {
    val recent = remember(state.recent) {
        state.recent.sortedWith(compareByDescending<MediaItem> { it.dateTaken }.thenByDescending { it.captureTime })
            .take(120)
    }
    var focusedMediaId by rememberSaveable { mutableStateOf<String?>(null) }
    val focusedIndex = remember(recent, focusedMediaId) {
        recent.indexOfFirst { it.id == focusedMediaId }.coerceAtLeast(0)
    }
    val gridState = rememberLazyGridState(
        initialFirstVisibleItemIndex = (focusedIndex / columns) * columns,
    )
    val retryRequester = remember { FocusRequester() }
    val error = state.timelineError?.takeUnless { state.timelineLoading }
    val onUp: () -> Unit = { if (error != null) retryRequester.requestFocus() else onFirstRowUp() }

    if (recent.isEmpty()) ConsumeBlockRequest(contentFocus, BLOCK_CONTENT) {
        retryRequester.takeIf { error != null }
    }

    Column(Modifier.fillMaxSize()) {
        SectionHeader(
            title = LibraryTab.RECENT.label,
            trailing = "最近 ${recent.size} 项",
            modifier = Modifier.padding(horizontal = TvDimen.ScreenPadding, vertical = TvDimen.SpaceM),
        )
        if (error != null) LibraryRetryNotice(
            message = error,
            focusRequester = retryRequester,
            onRetry = { onFirstRowUp(); onRetry() },
            onUp = onFirstRowUp,
            onDown = if (recent.isNotEmpty()) ({ contentFocus.requestBlock(BLOCK_CONTENT) }) else null,
        )
        if (recent.isEmpty()) {
            EmptyState(
                title = when {
                    state.timelineLoading -> "正在读取图库…"
                    state.timelineError != null -> "暂时无法读取图库"
                    else -> "图库还没有照片和视频"
                },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            MediaGrid(
                items = recent,
                columns = columns,
                gridState = gridState,
                focusRequest = contentFocus,
                focusedIndex = focusedIndex,
                onFocused = { focusedMediaId = recent[it].id },
                onFirstRowUp = onUp,
                onClick = { index, item ->
                    focusedMediaId = item.id
                    openMedia(item, recent, LibraryTab.RECENT.label, onOpenPhoto, onOpenVideo, index)
                },
            )
        }
    }
}

// ============================== 收藏 ==============================

@Composable
private fun FavoritesTab(
    favorites: List<MediaItem>,
    columns: Int,
    onOpenPhoto: (List<MediaItem>, Int, String) -> Unit,
    onOpenVideo: (List<MediaItem>, Int, String) -> Unit,
    contentFocus: PendingFocus,
    onFirstRowUp: () -> Unit,
) {
    var index by rememberSaveable { mutableIntStateOf(0) }
    var focusedId by rememberSaveable { mutableStateOf<String?>(null) }
    val safeIndex = remember(favorites, focusedId, index) { favorites.restoreCardIndex(focusedId, index) { it.id } }
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = (safeIndex / columns) * columns)
    if (favorites.isEmpty()) ConsumeBlockRequest(contentFocus, BLOCK_CONTENT) { null }
    Column(Modifier.fillMaxSize()) {
        SectionHeader("收藏", countText(favorites), Modifier.padding(horizontal = TvDimen.ScreenPadding, vertical = TvDimen.SpaceM))
        if (favorites.isEmpty()) EmptyState("还没有收藏", "看图时选择收藏，方便下次找到", Modifier.fillMaxSize(), Icons.Outlined.Star)
        else MediaGrid(favorites, columns, gridState, contentFocus, safeIndex,
            onFocused = {
                index = it
                focusedId = favorites[it].id
            },
            onFirstRowUp = onFirstRowUp,
            onClick = { i, item ->
                index = i
                focusedId = item.id
                openMedia(item, favorites, "收藏", onOpenPhoto, onOpenVideo, i)
            })
    }
}

@Composable
private fun SmartRowHeader(title: String, icon: ImageVector, count: Int) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = TvDimen.ScreenPadding, end = TvDimen.ScreenPadding, top = TvDimen.SpaceL, bottom = TvDimen.SpaceXs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = TvColor.AccentAlt, modifier = Modifier.width(24.dp).height(24.dp))
        Spacer(Modifier.width(TvDimen.SpaceXs))
        Text(title, color = TvColor.TextPrimary, fontSize = TvType.Section, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.width(TvDimen.SpaceS))
        Text("$count 组", color = TvColor.TextTertiary, fontSize = TvType.Caption)
    }
}

@Composable
private fun SmartAlbumRow(
    state: LibraryState,
    albums: List<Album>,
    requesters: MutableList<FocusRequester>,
    onOpenAlbum: (Album) -> Unit,
) {
    val rowState = rememberLazyListState()
    var focusedIndex by remember { mutableIntStateOf(-1) }
    LaunchedEffect(focusedIndex) { scrollRowTo(rowState, focusedIndex) }
    LazyRow(
        state = rowState,
        contentPadding = RowPadding,
        horizontalArrangement = Arrangement.spacedBy(TvDimen.SpaceM),
    ) {
        itemsIndexed(albums, key = { _, it -> it.id }) { index, album ->
            AlbumCard(
                album = album,
                coverUrl = albumCoverUrl(state, album),
                width = ALBUM_CELL_W,
                height = ALBUM_CELL_H,
                focusRequester = requesterAt(requesters, index),
                onClick = { onOpenAlbum(album) },
                onFocusChanged = { focused -> if (focused) focusedIndex = index },
            )
        }
    }
}

// ============================== 相册详情（文件夹浏览） ==============================

@Composable
private fun AlbumDetailPane(
    album: Album,
    onBack: () -> Unit,
    onOpenPhoto: (List<MediaItem>, Int, String) -> Unit,
    onOpenVideo: (List<MediaItem>, Int, String) -> Unit,
    onLoadMedia: suspend (String) -> List<MediaItem>?,
    onLoadPages: (suspend (String, Boolean, (List<MediaItem>) -> Unit) -> List<MediaItem>?)?,
    pinned: Boolean,
    onTogglePin: (() -> Unit)?,
    onOpenCollectionViewer: ((ViewerRequest) -> Unit)? = null,
) {
    // 相册详情改为按需加载：启动时不再预取每个相册的全部媒体。
    // 大相册会分页拉全，几万条 MediaItem 常驻 Java 堆会挤压视频解码缓冲区。
    RemoteMediaDetailPane(
        requestId = album.id,
        stateKey = "album:${album.id}",
        title = album.name,
        contextTitle = album.name,
        onOpenCollectionViewer = onOpenCollectionViewer,
        loadingText = "正在加载「${album.name}」中的照片与视频…",
        emptyCount = if (onTogglePin == null) "空文件夹" else "空相册",
        failureTitle = "读取这个相册失败了",
        failureSubtitle = "请检查 NAS 连接或相册权限",
        emptyTitle = "这个相册还是空的",
        emptySubtitle = "NAS 上的「${album.name}」暂无照片或视频",
        emptyIcon = Icons.Outlined.Image,
        onBack = onBack,
        onOpenPhoto = onOpenPhoto,
        onOpenVideo = onOpenVideo,
        onLoadMedia = onLoadMedia,
        onLoadPages = onLoadPages,
        pinned = pinned,
        onTogglePin = onTogglePin,
    )
}

// ============================== 智能分类详情（飞牛 AI 场景事物） ==============================

@Composable
private fun SmartCategoryDetailPane(
    album: Album,
    onBack: () -> Unit,
    onOpenPhoto: (List<MediaItem>, Int, String) -> Unit,
    onOpenVideo: (List<MediaItem>, Int, String) -> Unit,
    onLoadMedia: suspend (String) -> List<MediaItem>?,
    onOpenCollectionViewer: ((ViewerRequest) -> Unit)? = null,
) {
    RemoteMediaDetailPane(
        requestId = album.id,
        stateKey = "smart-category:${album.id}",
        title = album.name,
        contextTitle = "智能分类 · ${album.name}",
        onOpenCollectionViewer = onOpenCollectionViewer,
        loadingText = "正在加载「${album.name}」中的照片与视频…",
        emptyCount = "暂无照片或视频",
        failureTitle = "读取这个智能分类失败了",
        failureSubtitle = "请检查 NAS 连接和飞牛相册的 AI 识别状态",
        emptyTitle = "这个分类下还没有照片或视频",
        emptySubtitle = "飞牛 AI 尚未在「${album.name}」中识别出媒体，或相关媒体已被移出相册",
        emptyIcon = Icons.Outlined.Image,
        onBack = onBack,
        onOpenPhoto = onOpenPhoto,
        onOpenVideo = onOpenVideo,
        onLoadMedia = onLoadMedia,
    )
}

/**
 * 按需加载媒体的通用详情页（相册 / 智能分类共用）。
 * 已有照片与加载状态分开，后续页失败时仍可浏览已读取的部分。
 */
@Composable
private fun RemoteMediaDetailPane(
    requestId: String,
    stateKey: String,
    title: String,
    contextTitle: String,
    loadingText: String,
    emptyCount: String,
    failureTitle: String,
    failureSubtitle: String,
    emptyTitle: String,
    emptySubtitle: String,
    emptyIcon: ImageVector,
    onBack: () -> Unit,
    onOpenPhoto: (List<MediaItem>, Int, String) -> Unit,
    onOpenVideo: (List<MediaItem>, Int, String) -> Unit,
    onLoadMedia: (suspend (String) -> List<MediaItem>?)? = null,
    onLoadPages: (suspend (String, Boolean, (List<MediaItem>) -> Unit) -> List<MediaItem>?)? = null,
    pinned: Boolean = false,
    onTogglePin: (() -> Unit)? = null,
    localMedia: List<MediaItem>? = null,
    localLoading: Boolean = false,
    localError: String? = null,
    onRetryLocal: (() -> Unit)? = null,
    onOpenCollectionViewer: ((ViewerRequest) -> Unit)? = null,
) {
    var remoteMedia by remember(stateKey) { mutableStateOf(DetailMedia(loading = true)) }
    var resume by rememberSaveable(stateKey) { mutableStateOf(false) }
    var retryVersion by remember(stateKey) { mutableIntStateOf(0) }
    val mediaState = localMedia?.let { DetailMedia(it, localLoading, localError) } ?: remoteMedia
    val readyItems = mediaState.items
    val columns = SettingsStore.galleryColumns
    var lastIndex by rememberSaveable(stateKey) { mutableIntStateOf(0) }
    var focusedId by rememberSaveable(stateKey) { mutableStateOf<String?>(null) }
    val focusedIndex = remember(readyItems, focusedId, lastIndex) {
        readyItems.restoreCardIndex(focusedId, lastIndex) { it.id }
    }
    val gridState = rememberLazyGridState(
        initialFirstVisibleItemIndex = (focusedIndex / columns) * columns,
    )
    val backRequester = remember { FocusRequester() }
    val retryRequester = remember { FocusRequester() }
    val playRequester = remember { FocusRequester() }
    val slideshowSettingsRequester = remember { FocusRequester() }
    var slideshowSettingsOpen by remember(stateKey) { mutableStateOf(false) }
    var playbackReturn by rememberSaveable(stateKey) { mutableStateOf<PlaybackReturn?>(null) }
    val innerFocus = remember { PendingFocus() }
    val mediaFocus = remember { PendingFocus() }
    val complete = !mediaState.loading && mediaState.error == null
    val photos = remember(readyItems, complete) {
        if (complete) readyItems.filter { it.type == MediaType.PHOTO } else emptyList()
    }
    val nas = SettingsStore.nas
    val slideshowKey = remember(nas, stateKey) { SettingsStore.albumSlideshowKey(stateKey) }
    val playAction = onOpenCollectionViewer?.takeIf { photos.isNotEmpty() }?.let { open ->
        { returnTo: PlaybackReturn ->
            playbackReturn = returnTo
            open(ViewerRequest(photos, 0, contextTitle, startSlideshow = true, slideshowKey = slideshowKey))
        }
    }

    LaunchedEffect(stateKey, retryVersion, localMedia != null) {
        if (localMedia != null) return@LaunchedEffect
        remoteMedia = remoteMedia.copy(loading = true, error = null)
        val loaded = if (onLoadPages != null) {
            val continuing = resume
            resume = true
            onLoadPages(requestId, continuing) { partial ->
                if (isActive) remoteMedia = DetailMedia(partial, loading = true)
            }
        } else onLoadMedia?.invoke(requestId)
        if (!isActive) return@LaunchedEffect
        remoteMedia = when {
            loaded != null -> DetailMedia(loaded)
            remoteMedia.items.isEmpty() -> DetailMedia(error = failureSubtitle)
            else -> remoteMedia.copy(loading = false, error = "相册未读完，可继续浏览已加载的内容")
        }
    }
    BackHandler { onBack() }

    val hasItems = readyItems.isNotEmpty()
    val waitForRestore = mediaState.loading && (playbackReturn != null ||
        focusedId != null && readyItems.getOrNull(focusedIndex)?.id != focusedId)
    // 只有首次可用或目标页到达才恢复焦点。追加下一页不能把焦点从页头抢回网格。
    LaunchedEffect(stateKey, hasItems, waitForRestore, !hasItems && mediaState.error != null) {
        when {
            waitForRestore -> innerFocus.request(backRequester)
            playAction != null && playbackReturn == PlaybackReturn.PLAY -> innerFocus.request(playRequester)
            playAction != null && playbackReturn == PlaybackReturn.SETTINGS -> innerFocus.request(slideshowSettingsRequester)
            hasItems -> mediaFocus.requestBlock(BLOCK_CONTENT)
            mediaState.error != null -> innerFocus.request(retryRequester)
            else -> innerFocus.request(backRequester)
        }
        if (!waitForRestore && hasItems) playbackReturn = null
    }
    ConsumeBlockRequest(innerFocus, BLOCK_CONTENT) { backRequester }
    val count = remember(readyItems, complete) {
        if (complete) countText(readyItems) else "已加载 ${readyItems.size} 项"
    }

    Column(Modifier.fillMaxSize()) {
        AlbumDetailHeader(
            albumName = title,
            count = when {
                hasItems -> count
                mediaState.error != null -> "读取失败"
                mediaState.loading -> "正在加载…"
                else -> emptyCount
            },
            pinned = pinned,
            onTogglePin = onTogglePin.takeIf { hasItems || complete },
            playRequester = playRequester.takeIf { playAction != null },
            playAction = playAction?.let { { it(PlaybackReturn.PLAY) } },
            slideshowSettingsRequester = slideshowSettingsRequester.takeIf { playAction != null },
            slideshowSettingsAction = if (playAction != null) ({ slideshowSettingsOpen = true }) else null,
            backFocusRequester = backRequester,
            onBack = onBack,
            onBackFocusChanged = { },
            onDown = {
                if (mediaState.error != null) innerFocus.request(retryRequester)
                else if (hasItems) mediaFocus.requestBlock(BLOCK_CONTENT)
            },
        )
        if (mediaState.error != null) {
            LibraryRetryNotice(
                message = mediaState.error,
                focusRequester = retryRequester,
                onRetry = {
                    if (hasItems) mediaFocus.requestBlock(BLOCK_CONTENT) else innerFocus.request(backRequester)
                    if (onRetryLocal != null) onRetryLocal() else retryVersion += 1
                },
                onUp = { innerFocus.request(backRequester) },
                onDown = if (hasItems) ({ mediaFocus.requestBlock(BLOCK_CONTENT) }) else null,
            )
        }
        when {
            !hasItems && mediaState.error != null ->
                EmptyState(title = failureTitle, icon = emptyIcon, modifier = Modifier.fillMaxSize())
            !hasItems && mediaState.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = TvColor.Accent)
                    Spacer(Modifier.height(TvDimen.SpaceM))
                    Text(loadingText, color = TvColor.TextTertiary, fontSize = TvType.Caption)
                }
            }

            !hasItems -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState(title = emptyTitle, subtitle = emptySubtitle, icon = emptyIcon)
            }

            else -> MediaGrid(
                items = readyItems,
                columns = columns,
                groupByYear = remember(readyItems) { readyItems.any { it.dateTaken.year != readyItems.first().dateTaken.year } },
                gridState = gridState,
                focusRequest = mediaFocus,
                focusedIndex = focusedIndex,
                onFocused = {
                    lastIndex = it
                    focusedId = readyItems[it].id
                },
                onFirstRowUp = {
                    innerFocus.request(when {
                        mediaState.error != null -> retryRequester
                        playAction != null -> playRequester
                        else -> backRequester
                    })
                },
                onClick = { index, item ->
                    lastIndex = index
                    focusedId = item.id
                    openMedia(item, readyItems, contextTitle, { items, index, context ->
                        if (onOpenCollectionViewer == null) onOpenPhoto(items, index, context)
                        else onOpenCollectionViewer(ViewerRequest(items, index, context, slideshowKey = slideshowKey))
                    }, onOpenVideo, index)
                },
            )
        }
    }
    if (slideshowSettingsOpen && playAction != null) {
        SlideshowSettingsOverlay(
            collectionTitle = title,
            slideshowKey = slideshowKey,
            onClose = {
                slideshowSettingsOpen = false
                innerFocus.request(slideshowSettingsRequester)
            },
            onPlay = {
                slideshowSettingsOpen = false
                playAction(PlaybackReturn.SETTINGS)
            },
        )
    }
}

private enum class PlaybackReturn { PLAY, SETTINGS }

private sealed interface MapPlaces {
    val albums: List<Album> get() = emptyList()
    data object NotRequested : MapPlaces
    data object Loading : MapPlaces
    data class Unavailable(override val albums: List<Album>) : MapPlaces
    data class Ready(override val albums: List<Album>) : MapPlaces
}

private data class DetailMedia(
    val items: List<MediaItem> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

// ============================== 人物详情（一个人下的全部照片） ==============================

@Composable
private fun PersonDetailPane(
    person: Person,
    onBack: () -> Unit,
    onOpenPhoto: (List<MediaItem>, Int, String) -> Unit,
    onOpenVideo: (List<MediaItem>, Int, String) -> Unit,
    onLoadPhotos: suspend (String) -> List<MediaItem>?,
) {
    RemoteMediaDetailPane(
        requestId = person.id,
        stateKey = "person:${person.id}",
        title = person.displayName,
        contextTitle = "人物 · ${person.displayName}",
        loadingText = "正在加载${person.displayName}的照片…",
        emptyCount = "还没有照片",
        failureTitle = "读取这个人物失败了",
        failureSubtitle = "请检查 NAS 连接和飞牛相册的人脸识别状态",
        emptyTitle = "这个人物下还没有照片",
        emptySubtitle = "可能刚完成识别，或该人物的照片已被移出 NAS 相册",
        emptyIcon = Icons.Outlined.Person,
        onBack = onBack,
        onOpenPhoto = onOpenPhoto,
        onOpenVideo = onOpenVideo,
        onLoadMedia = onLoadPhotos,
    )
}

// ============================== 通用媒体网格 ==============================

/**
 * 媒体网格（最近拍摄、收藏、相册详情共用）。
 * 上下都交给 Compose 默认顺序（同列垂直移动），只在"第一行按 Up"时可选择回到页头。
 */
@Composable
internal fun MediaGrid(
    items: List<MediaItem>,
    columns: Int,
    gridState: LazyGridState,
    focusRequest: PendingFocus,
    focusedIndex: Int,
    onFocused: (Int) -> Unit,
    onFirstRowUp: (() -> Unit)? = null,
    /** 多张照片跨年份时，在网格中插入「YYYY 年」分隔行，方便按年份浏览。 */
    groupByYear: Boolean = false,
    onClick: (index: Int, item: MediaItem) -> Unit,
) {
    val gridBottomInset = with(LocalDensity.current) { 56.dp.roundToPx() }

    // 把「年份表头 + 媒体格」摊平成一维条目，同时记录每张照片在网格中的位置，
    // 这样焦点滚动仍然按照片下标工作，而不受表头数量影响。
    data class Entry(val year: Int?, val itemIndex: Int)
    val entries = remember(items, groupByYear) {
        if (groupByYear) {
            val byYear = items.indices.groupBy { items[it].dateTaken.year }
            byYear.keys.sortedDescending().flatMap { y ->
                listOf(Entry(y, -1)) + byYear.getValue(y).map { Entry(null, it) }
            }
        } else emptyList()
    }
    val gridIndexOfItem = remember(entries) {
        IntArray(if (groupByYear) items.size else 0).also { arr ->
            entries.forEachIndexed { gi, e -> if (e.itemIndex >= 0) arr[e.itemIndex] = gi }
        }
    }
    val firstMediaRowEnd = columns + if (groupByYear) 1 else 0
    // 只为实际挂载的卡片保留请求器。从第 20,000 项返回时不用创建两万个焦点节点。
    val gridIndex = if (groupByYear) gridIndexOfItem.getOrElse(focusedIndex) { 0 } else focusedIndex
    val attached = rememberGridRequesters(
        focusRequest, gridState, items.getOrNull(focusedIndex)?.id, gridIndex, columns, gridBottomInset,
    )

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val contentWidth = maxWidth - TvDimen.ScreenPadding * 2 - TvDimen.SpaceS * (columns - 1)
        val cardWidth = (contentWidth / columns).value.toInt().coerceAtLeast(1)
        val cardHeight = (cardWidth * MEDIA_CELL_HEIGHT_RATIO).roundToInt().coerceAtLeast(1)
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(columns),
            contentPadding = GridContentPadding,
            horizontalArrangement = Arrangement.spacedBy(TvDimen.SpaceS),
            verticalArrangement = Arrangement.spacedBy(TvDimen.SpaceS),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(
                count = if (groupByYear) entries.size else items.size,
                key = { gridIndex ->
                    val entry = entries.getOrNull(gridIndex)
                    if (entry?.year != null) "year-${entry.year}" else items[entry?.itemIndex ?: gridIndex].id
                },
                span = if (groupByYear) ({ gridIndex -> GridItemSpan(if (entries[gridIndex].year != null) maxLineSpan else 1) }) else null,
            ) { gridIndex ->
                val entry = entries.getOrNull(gridIndex)
                if (entry?.year != null) {
                    Text(
                        text = "${entry.year} 年",
                        color = TvColor.TextSecondary,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(top = TvDimen.SpaceM, bottom = TvDimen.SpaceXs),
                    )
                } else {
                    val index = entry?.itemIndex ?: gridIndex
                    val item = items[index]
                    MediaCard(
                        item = item,
                        width = cardWidth,
                        height = cardHeight,
                        focusRequester = rememberCardRequester(item.id, attached),
                        onClick = { onClick(index, item) },
                        onFocusChanged = { focused -> if (focused) onFocused(index) },
                        onUp = if (gridIndex < firstMediaRowEnd) onFirstRowUp else null,
                    )
                }
            }
        }
    }
}

// ============================== 小工具（放文件底部） ==============================

private const val ALBUM_GRID_COLUMNS = 3
private const val FAMILY_REVIEW_DATE_CHECK_MS = 60_000L
private const val MEDIA_CELL_HEIGHT_RATIO = 124f / 192f
private const val ALBUM_CELL_W = 256
private const val ALBUM_CELL_H = 152

private fun initialTabOf(index: Int): LibraryTab = LibraryTab.entries.getOrElse(index) { LibraryTab.ALL }

// ============================== Preview ==============================

@Preview(widthDp = 1920, heightDp = 1080)
@Composable
private fun LibraryHomePreview() {
    NasPhotoTvTheme {
        LibraryScreen(
            state = LibraryPreviewData.fullState,
            onOpenPhoto = { _, _, _ -> },
            onOpenVideo = { _, _, _ -> },
            onNavigate = {},
        )
    }
}

@Preview(widthDp = 1920, heightDp = 1080)
@Composable
private fun LibraryFindPreview() {
    NasPhotoTvTheme {
        LibraryScreen(
            state = LibraryPreviewData.fullState.copy(selectedTabIndex = LibraryTab.FIND.ordinal),
            onOpenPhoto = { _, _, _ -> },
            onOpenVideo = { _, _, _ -> },
            onNavigate = {},
        )
    }
}

@Preview(widthDp = 1920, heightDp = 1080)
@Composable
private fun LibraryChronoPreview() {
    NasPhotoTvTheme {
        LibraryScreen(
            state = LibraryPreviewData.fullState.copy(selectedTabIndex = LibraryTab.CHRONO.ordinal),
            onOpenPhoto = { _, _, _ -> },
            onOpenVideo = { _, _, _ -> },
            onNavigate = {},
        )
    }
}

@Preview(widthDp = 1920, heightDp = 1080)
@Composable
private fun LibraryAlbumsPreview() {
    NasPhotoTvTheme {
        LibraryScreen(
            state = LibraryPreviewData.fullState.copy(selectedTabIndex = LibraryTab.ALBUMS.ordinal),
            onOpenPhoto = { _, _, _ -> },
            onOpenVideo = { _, _, _ -> },
            onNavigate = {},
        )
    }
}

@Preview(widthDp = 1920, heightDp = 1080)
@Composable
private fun LibraryPeoplePreview() {
    NasPhotoTvTheme {
        LibraryScreen(
            state = LibraryPreviewData.fullState.copy(selectedTabIndex = LibraryTab.PEOPLE.ordinal),
            onOpenPhoto = { _, _, _ -> },
            onOpenVideo = { _, _, _ -> },
            onNavigate = {},
            onLoadPersonPhotos = { id -> LibraryPreviewData.personPhotos[id].orEmpty() },
        )
    }
}

@Preview(widthDp = 1920, heightDp = 1080)
@Composable
private fun LibraryFavoritesPreview() {
    NasPhotoTvTheme {
        LibraryScreen(
            state = LibraryPreviewData.fullState.copy(selectedTabIndex = LibraryTab.SMART.ordinal),
            onOpenPhoto = { _, _, _ -> },
            onOpenVideo = { _, _, _ -> },
            onNavigate = {},
        )
    }
}

@Preview(widthDp = 1920, heightDp = 1080)
@Composable
private fun LibraryPeopleEmptyPreview() {
    NasPhotoTvTheme {
        // 人脸结果为空：验证「还没有人物」引导页，不是白屏
        LibraryScreen(
            state = LibraryPreviewData.fullState.copy(selectedTabIndex = LibraryTab.PEOPLE.ordinal, people = emptyList()),
            onOpenPhoto = { _, _, _ -> },
            onOpenVideo = { _, _, _ -> },
            onNavigate = {},
        )
    }
}

/**
 * 人物详情·读取失败。
 *
 * 直接预览 [PersonDetailPane] 而不是走 LibraryScreen：失败态依赖注入的 loader 返回 null，
 * 从列表页点进去的路径没法在 Preview 里表达（Preview 不执行点击），
 * 而这条分支恰恰是最容易被漏掉、也最容易被误写成「没有照片」的一条。
 */
@Preview(widthDp = 1920, heightDp = 1080)
@Composable
private fun PersonDetailFailedPreview() {
    NasPhotoTvTheme {
        Box(Modifier.fillMaxSize().background(TvColor.Bg)) {
            PersonDetailPane(
                person = LibraryPreviewData.people.first(),
                onBack = {},
                onOpenPhoto = { _, _, _ -> },
                onOpenVideo = { _, _, _ -> },
                onLoadPhotos = { null },
            )
        }
    }
}

/** 人物详情·读取成功但这个人确实没有照片（与失败态区分开，文案不能一样） */
@Preview(widthDp = 1920, heightDp = 1080)
@Composable
private fun PersonDetailEmptyPreview() {
    NasPhotoTvTheme {
        Box(Modifier.fillMaxSize().background(TvColor.Bg)) {
            PersonDetailPane(
                person = LibraryPreviewData.people.first(),
                onBack = {},
                onOpenPhoto = { _, _, _ -> },
                onOpenVideo = { _, _, _ -> },
                onLoadPhotos = { emptyList() },
            )
        }
    }
}

@Preview(widthDp = 1920, heightDp = 1080)
@Composable
private fun LibraryEmptyPreview() {
    NasPhotoTvTheme {
        LibraryScreen(
            state = LibraryPreviewData.emptyState,
            onOpenPhoto = { _, _, _ -> },
            onOpenVideo = { _, _, _ -> },
            onNavigate = {},
        )
    }
}

private val TOP_LEVEL_TABS = listOf(
    LibraryTab.ALL, LibraryTab.CHRONO, LibraryTab.ALBUMS, LibraryTab.PLACES, LibraryTab.SMART,
)
private val GALLERY_TABS = listOf(LibraryTab.CHRONO, LibraryTab.RECENT, LibraryTab.FIND)
private val ALBUM_TABS = listOf(LibraryTab.ALBUMS, LibraryTab.FOLDER, LibraryTab.PEOPLE, LibraryTab.MEDIA_TYPES)
private enum class LibraryShortcut { SETTINGS, DISPLAY_ALBUMS, PHONE_PHOTOS, ART_ALBUM }

private fun topLevelTab(tab: LibraryTab): LibraryTab = when (tab) {
    LibraryTab.FOLDER, LibraryTab.PEOPLE, LibraryTab.MEDIA_TYPES -> LibraryTab.ALBUMS
    LibraryTab.RECENT, LibraryTab.FIND -> LibraryTab.CHRONO
    else -> tab
}

private fun sectionLabel(tab: LibraryTab): String = when (tab) {
    LibraryTab.CHRONO -> "时间线"
    LibraryTab.ALBUMS -> "全部相册"
    else -> tab.label
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun <T> LibrarySectionBar(
    sections: List<T>,
    selectedTab: T,
    label: (T) -> String,
    requesters: List<FocusRequester>,
    actionLabel: String?,
    actionDescription: String? = null,
    actionRequester: FocusRequester = remember { FocusRequester() },
    onUp: () -> Unit,
    onSelect: (T) -> Unit,
    onDown: () -> Unit,
    onAction: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = TvDimen.ScreenPadding, vertical = TvDimen.SpaceXs),
        horizontalArrangement = Arrangement.spacedBy(TvDimen.SpaceS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        sections.forEachIndexed { index, tab ->
            key(tab) {
                val active = tab == selectedTab
                TvFocusBox(
                    focusRequester = requesters[index],
                    onUp = onUp,
                    onFocusChanged = { if (it) onSelect(tab) },
                    onConfirm = {
                        onSelect(tab)
                        onDown()
                    },
                    onDown = onDown,
                    cornerRadiusDp = TvDimen.RadiusS.value.toInt(),
                    focusedScale = 1.025f,
                    modifier = Modifier.heightIn(min = TvDimen.CinemaHeaderHeight)
                        .focusProperties {
                            left = requesters.getOrNull(index - 1) ?: FocusRequester.Cancel
                            right = requesters.getOrNull(index + 1)
                                ?: if (actionLabel != null) actionRequester else FocusRequester.Cancel
                        }
                        .semantics {
                            role = Role.Tab
                            selected = active
                        }
                        .background(
                            if (active) TvColor.Accent.copy(alpha = 0.12f) else TvColor.Surface,
                            RoundedCornerShape(TvDimen.RadiusS),
                        )
                        .padding(horizontal = TvDimen.SpaceM, vertical = TvDimen.SpaceXs),
                ) { focused ->
                    Text(
                        label(tab),
                        color = when {
                            active -> TvColor.Accent
                            focused -> TvColor.TextPrimary
                            else -> TvColor.TextSecondary
                        },
                        modifier = Modifier.align(Alignment.Center),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (active) FontWeight.SemiBold else null,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (actionLabel != null) {
            Spacer(Modifier.weight(1f))
            DetailAction(
                label = actionLabel,
                focusRequester = actionRequester,
                modifier = Modifier
                    .focusProperties {
                        left = requesters.last()
                        right = FocusRequester.Cancel
                    }
                    .verticalNav(onUp = onUp, onDown = onDown)
                    .semantics { if (actionDescription != null) contentDescription = actionDescription },
                onClick = onAction,
            )
        }
    }
}
