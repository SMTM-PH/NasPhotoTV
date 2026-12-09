/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.nasphoto.tv.data.AppContextHolder
import com.nasphoto.tv.data.MediaCache
import com.nasphoto.tv.data.displayPhotos
import com.nasphoto.tv.data.mediaIdentityKey
import com.nasphoto.tv.data.model.NasAccount
import com.nasphoto.tv.data.FavoritesStore
import com.nasphoto.tv.data.SettingsStore
import com.nasphoto.tv.data.model.Album
import com.nasphoto.tv.data.model.AlbumType
import com.nasphoto.tv.data.model.MediaItem
import com.nasphoto.tv.data.model.MediaType
import com.nasphoto.tv.data.model.Person
import com.nasphoto.tv.ui.AppRoute
import com.nasphoto.tv.ui.LibraryState
import com.nasphoto.tv.ui.ViewerRequest
import com.nasphoto.tv.ui.book.ArtAlbumScreen
import com.nasphoto.tv.ui.library.LibraryScreen
import com.nasphoto.tv.ui.library.LibraryTab
import com.nasphoto.tv.ui.screensaver.ScreensaverScreen
import com.nasphoto.tv.ui.settings.SettingsKey
import com.nasphoto.tv.ui.settings.SettingsScreen
import com.nasphoto.tv.ui.settings.currentDisplayAlbums
import com.nasphoto.tv.ui.theme.NasPhotoTvTheme
import com.nasphoto.tv.ui.theme.TvColor
import com.nasphoto.tv.ui.transfer.PhonePhotoScreen
import com.nasphoto.tv.ui.video.VideoPlayerScreen
import com.nasphoto.tv.ui.viewer.PhotoViewerScreen
import java.time.LocalDate
import java.time.LocalTime

/**
 * Debug-only offline review of the real Compose screens with clearly named sample data.
 * Settings use a separate preview preference namespace.
 * Launch with optional `--ei tab 2` or `--es screen settings|accounts|viewer|screensaver|art-album`.
 */
class DesignPreviewActivity : ComponentActivity() {
    private var previousContext: Context? = null
    private val previousNas = SettingsStore.nas
    private val previousScreensaver = SettingsStore.screensaver
    private val previousPlayback = SettingsStore.playback

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        previousContext = AppContextHolder.context
        // Favorites/pinning from this preview must never write to the user's normal storage.
        AppContextHolder.context = PreviewStorageContext(applicationContext)
        FavoritesStore.load("design-preview")
        val promotion = intent.getBooleanExtra("promotion", false)
        val galleryLayout = promotion || intent.getBooleanExtra("gallery-layout", false)
        val savedColumns = if (galleryLayout) {
            SettingsStore.restore()
            SettingsStore.galleryColumns
        } else null
        SettingsStore.reset()
        savedColumns?.let(SettingsStore::updateGalleryColumns)
        SettingsStore.updateNas { it.copy(name = "示例 NAS", host = "",
            accounts = listOf(NasAccount(id = "design-preview", username = "preview", label = "设计预览"),
                NasAccount(id = "design-other", username = "other")), activeAccountId = "design-preview") }
        SettingsStore.updateScreensaver { it.copy(enabled = false, kenBurns = false) }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val previewDate = if (promotion || intent.getBooleanExtra("family-review", false)) LocalDate.now()
            else LocalDate.of(2026, 11, 4)
        val baseSample = previewLibrary(intent.getIntExtra("tab", 0), previewDate, galleryLayout, promotion)
        val emptyAlbum = Album("design-empty", "空的展示相册", "", 0)
        val sample = baseSample.copy(ownerAccountId = "design-preview",
            albums = baseSample.albums + emptyAlbum,
            mediaByAlbum = baseSample.mediaByAlbum + (emptyAlbum.id to emptyList()))
        MediaCache.update(sample.recent, sample.albums, sample.recent,
            photoCount = sample.recent.size, videoCount = 0, people = sample.people,
            ownerAccountId = "design-preview", ownerIdentityKey = SettingsStore.nas.mediaIdentityKey())
        val previewNas = SettingsStore.nas
        check(currentDisplayAlbums(SettingsStore).size == sample.albums.size)
        SettingsStore.updateNas { it.copy(host = "identity-check.invalid") }
        check(currentDisplayAlbums(SettingsStore).isEmpty())
        SettingsStore.updateNas { previewNas }
        check(currentDisplayAlbums(SettingsStore).size == sample.albums.size)
        check(displayPhotos(sample.albums, sample.mediaByAlbum, emptySet()).isEmpty())
        check(displayPhotos(sample.albums, sample.mediaByAlbum, setOf("missing-album")).isEmpty())
        check(displayPhotos(sample.albums, sample.mediaByAlbum, setOf(emptyAlbum.id)).isEmpty())
        val approved = setOf("design-album-0", "design-album-1")
        check(displayPhotos(sample.albums, sample.mediaByAlbum, approved).all { it.albumId in approved })
        SettingsStore.setDisplayAlbumEnabled("design-album-0", true)
        SettingsStore.switchAccount("design-other")
        check(SettingsStore.displayAlbumIds.isEmpty())
        SettingsStore.switchAccount("design-preview")
        SettingsStore.clearDisplayAlbums()
        when {
            intent.getBooleanExtra("empty-display", false) -> {}
            intent.getBooleanExtra("empty-album", false) -> SettingsStore.setDisplayAlbumEnabled(emptyAlbum.id, true)
            else -> approved.forEach { SettingsStore.setDisplayAlbumEnabled(it, true) }
        }
        android.util.Log.i("DisplayScopeQA", "PASS empty, stale, empty-album, approved-only, account-switch, identity-change")
        val initialScreen = intent.getStringExtra("screen").orEmpty()
        setContent {
            NasPhotoTvTheme {
                val libraryStateHolder = rememberSaveableStateHolder()
                var route by remember {
                    mutableStateOf<AppRoute>(when (initialScreen) {
                        "settings" -> AppRoute.Settings
                        "accounts" -> AppRoute.Accounts
                        "screensaver" -> AppRoute.ScreensaverPreview
                        "art-album" -> AppRoute.ArtAlbum
                        else -> AppRoute.Library
                    })
                }
                var viewer by remember {
                    mutableStateOf<ViewerRequest?>(
                        if (initialScreen == "viewer") ViewerRequest(sample.recent, 0, "示例照片") else null,
                    )
                }
                // 离线方向测试：`--ez video-preview true`。用 res/raw 里一段
                // 上红下蓝的短片验证 TextureView + 手动旋转是否真的把画面转过来。
                val videoError = intent.getBooleanExtra("video-error", false)
                var videoPreview by remember {
                    mutableStateOf(videoError || intent.getBooleanExtra("video-preview", false))
                }
                BackHandler(enabled = viewer == null && !videoPreview && route != AppRoute.Library) {
                    route = AppRoute.Library
                }
                Box(Modifier.fillMaxSize().background(TvColor.Bg)) {
                    val activeViewer = viewer
                    if (videoPreview) {
                        val video = MediaItem(
                            id = "direction-test",
                            title = "方向测试片（上红下蓝）",
                            type = MediaType.VIDEO,
                            url = "android.resource://com.nasphoto.tv/raw/test_video",
                            thumbnailUrl = "",
                            resolution = "640x360",
                            durationMs = 3000L,
                        )
                        val playlist = if (videoError) {
                            listOf(video.copy(
                                id = "missing-test-video",
                                title = "无法读取的测试片",
                                url = "android.resource://com.nasphoto.tv/raw/missing_test_video",
                            ), video)
                        } else {
                            listOf(video)
                        }
                        VideoPlayerScreen(
                            items = playlist,
                            initialIndex = 0,
                            contextTitle = "离线方向测试",
                            settings = SettingsStore.playback,
                            onClose = { videoPreview = false },
                        )
                    } else if (activeViewer != null) {
                        PhotoViewerScreen(
                            items = activeViewer.items,
                            initialIndex = activeViewer.initialIndex,
                            contextTitle = activeViewer.contextTitle,
                            startSlideshow = activeViewer.startSlideshow,
                            slideshowProfile = SettingsStore.albumSlideshow(activeViewer.slideshowKey),
                            onClose = { viewer = null },
                        )
                    } else when (route) {
                        AppRoute.Library -> libraryStateHolder.SaveableStateProvider("library") {
                            LibraryScreen(
                                state = sample,
                                onOpenPhoto = { items, index, title ->
                                    viewer = ViewerRequest(items, index, title)
                                },
                                onOpenCollectionViewer = { viewer = it },
                                onOpenVideo = { _, _, _ -> },
                                onNavigate = { route = it },
                                onLoadPersonPhotos = { sample.recent },
                                onLoadAlbumMedia = { id ->
                                    sample.mediaByAlbum[id] ?: sample.recent.take(3)
                                },
                            )
                        }
                        AppRoute.Setup, AppRoute.Settings, AppRoute.Accounts -> SettingsScreen(
                            store = SettingsStore,
                            onClose = { route = AppRoute.Library },
                            onPreviewScreensaver = { route = AppRoute.ScreensaverPreview },
                            onOpenLibrary = { route = AppRoute.Library },
                            screensaverPhotos = displayPhotos(sample.albums, sample.mediaByAlbum, SettingsStore.displayAlbumIds),
                            initialFocus = SettingsKey.ACC_CURRENT.takeIf { route == AppRoute.Accounts },
                        )
                        AppRoute.ScreensaverPreview -> ScreensaverScreen(
                            settings = SettingsStore.screensaver,
                            photos = displayPhotos(sample.albums, sample.mediaByAlbum, SettingsStore.displayAlbumIds),
                            onExit = { route = AppRoute.Library },
                        )
                        AppRoute.ArtAlbum -> ArtAlbumScreen(
                            photos = sample.recent,
                            onClose = { route = AppRoute.Library },
                        )
                        AppRoute.PhonePhotos -> PhonePhotoScreen(
                            onClose = { route = AppRoute.Library },
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        SettingsStore.updateNas { previousNas }
        SettingsStore.updateScreensaver { previousScreensaver }
        SettingsStore.updatePlayback { previousPlayback }
        AppContextHolder.context = previousContext
        FavoritesStore.load(previousNas.activeAccountId)
        super.onDestroy()
    }
}

/** Separate preferences namespace even if normal MainActivity was used on the same emulator. */
private class PreviewStorageContext(base: Context) : ContextWrapper(base) {
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        baseContext.getSharedPreferences("design_preview_$name", mode)
}

private fun previewLibrary(tab: Int, date: LocalDate, galleryLayout: Boolean, promotion: Boolean): LibraryState {
    val scenes = listOf(
        "wall_ocean" to "蓝色海岸",
        "wall_forest" to "山野漫游",
        "wall_sunset" to "落日之后",
        "wall_aurora" to "湖山来信",
        "wall_mono" to "星夜山川",
        "wall_candy" to "湖畔时光",
    )
    fun resource(name: String) = "android.resource://com.nasphoto.tv/raw/design_$name"
    val items = scenes.mapIndexed { index, (file, title) ->
        MediaItem(
            id = "design-sample-$index",
            title = title,
            type = MediaType.PHOTO,
            url = resource(file),
            dateTaken = when {
                (!galleryLayout || promotion) && index == 4 -> date.minusYears(1).minusDays(if (promotion) 1 else 0)
                (!galleryLayout || promotion) && index == 5 -> date.minusYears(2)
                galleryLayout -> date
                else -> date.minusDays(index.toLong() * 18)
            },
            captureTime = if (galleryLayout) LocalTime.of((7 + index * 5) % 24, 0) else null,
            sizeBytes = 4_200_000L + index * 100_000,
            resolution = "3840x2160",
            albumId = "design-album-${index % 4}",
            starred = index % 3 == 0,
            extension = "JPG",
        )
    }
    // 覆盖较早日期以验证连续滚动和查找结果。
    val oldItems = listOf(2000, 2005, 2010, 2017).mapIndexed { index, year ->
        MediaItem(
            id = "design-old-$year",
            title = "旧照片 $year",
            type = MediaType.PHOTO,
            url = resource(scenes[index].first),
            dateTaken = LocalDate.of(year, 6, 15),
            resolution = "3840x2160",
            albumId = "design-album-0",
            extension = "JPG",
        )
    }
    val formatExamples = if (promotion) listOf(
        items[0].copy(id = "promotion-raw", extension = "DNG", title = "海岸原片"),
        items[1].copy(id = "promotion-live", isLive = true, title = "森林实况"),
        items[2].copy(id = "promotion-screenshot", title = "Screenshot_20261209"),
        items[3].copy(id = "promotion-panorama", resolution = "4800x2400", title = "湖山全景"),
        items[5].copy(
            id = "promotion-video", type = MediaType.VIDEO, title = "湖畔视频",
            url = "android.resource://com.nasphoto.tv/raw/test_video", durationMs = 3000,
        ),
    ) else emptyList()
    val allItems = items + oldItems + formatExamples
    val albumNames = listOf("山海之间", "山野漫游", "日落收藏", "一起的时光")
    val albums = albumNames.mapIndexed { index, title ->
        Album(
            id = "design-album-$index",
            name = title,
            coverUrl = items[index].url,
            itemCount = items.count { it.albumId == "design-album-$index" },
            subtitle = "示例相册 · 2026",
        )
    }
    // 根 / 子 / 孙三层：离线验证「文件夹」Tab 逐层下钻，而不是平铺全部目录。
    val folders = listOf(
        Album("folder:1", "Photos", items[0].url, 4408,
            subtitle = "/vol1/1000/Photos"),
        Album("folder:2", "Video", items[4].url, 455,
            subtitle = "/vol1/1000/Video"),
        Album("folder:1-1", "PhotoLibrary", items[1].url, 1200,
            subtitle = "/vol1/1000/Photos/PhotoLibrary", parentId = "folder:1", depth = 1),
        Album("folder:1-2", "MobileBackup", items[2].url, 900,
            subtitle = "/vol1/1000/Photos/MobileBackup", parentId = "folder:1", depth = 1),
        Album("folder:1-3", "DJI_001", items[3].url, 320,
            subtitle = "/vol1/1000/Photos/DJI_001", parentId = "folder:1", depth = 1),
        Album("folder:1-3-1", "夏天", items[5].url, 42,
            subtitle = "/vol1/1000/Photos/DJI_001/夏天", parentId = "folder:1-3", depth = 2),
    )
    val smartAlbums = if (galleryLayout) {
        val labels = listOf("天空", "海滩", "日落", "湖泊", "山川", "树林", "田野", "星空")
        labels.mapIndexed { index, title ->
            Album(
                id = "design-category-$index",
                name = title,
                coverUrl = items[index % items.size].url,
                itemCount = 6,
                type = AlbumType.SMART_CATEGORY,
                isSmart = true,
            )
        }
    } else {
        emptyList()
    }
    return LibraryState(
        recent = allItems,
        albums = albums,
        mediaByAlbum = albums.associate { album -> album.id to allItems.filter { it.albumId == album.id } },
        selectedTabIndex = tab.coerceIn(0, LibraryTab.entries.lastIndex),
        connectionName = "本地示例图库",
        isOnline = true,
        accountName = "设计预览",
        folders = folders,
        smartAlbums = smartAlbums,
        people = listOf(
            Person("design-person-1", "示例人物 A", itemCount = 6),
            Person("design-person-2", "示例人物 B", itemCount = 6),
            Person("design-person-3", "示例人物 C", itemCount = 6),
        ),
    )
}
