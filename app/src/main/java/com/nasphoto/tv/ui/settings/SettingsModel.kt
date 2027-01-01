/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nasphoto.tv.data.MediaCache
import com.nasphoto.tv.data.SettingsStore
import com.nasphoto.tv.data.SlideshowProfile
import com.nasphoto.tv.data.mediaIdentityKey
import com.nasphoto.tv.data.model.NasConnection
import com.nasphoto.tv.data.model.NasAccount
import com.nasphoto.tv.data.model.PortraitFit
import com.nasphoto.tv.data.model.ScreensaverSettings
import com.nasphoto.tv.data.model.VideoOutput
import com.nasphoto.tv.data.model.VideoRotation
import com.nasphoto.tv.data.fn.FnOsApi
import com.nasphoto.tv.data.fn.FnOsProbeResult
import com.nasphoto.tv.data.fn.FnOsStats
import com.nasphoto.tv.data.fn.FnOsTwoFactorChallenge
import com.nasphoto.tv.data.fn.NasAddressParser
import com.nasphoto.tv.data.fn.toFnOsAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * ================= 设置页的地址与写操作 =================
 *
 * 1. [SettingsGroup] / [SettingsKey]：左栏的“地址”，右栏靠 [SettingsKey] 决定画哪块面板；
 * 2. [SettingsActions]：所有写操作集中于此，只走 `SettingsStore.updateXxx {}`；
 * 3. [SettingsFeedback]：测试连接 / 恢复默认二次确认 等纯 UI 瞬时状态，不进 Store。
 */

enum class SettingsGroup(val title: String) {
    APPEARANCE("外观"),
    SCREENSAVER("屏保"),
    SLIDESHOW("放映"),
    PLAYBACK("视频"),
    NAS("NAS"),
    ACCOUNTS("账号"),
    ABOUT("关于"),
}

/** 左栏每一行的唯一标识 */
enum class SettingsKey(
    val group: SettingsGroup,
    val title: String,
    val hint: String,
) {
    APPEARANCE_MODE(
        SettingsGroup.APPEARANCE,
        "外观模式",
        "← → 切换：跟随系统 / 浅色·画廊白 / 深色·影院黑；看图、播放与屏保始终为深色",
    ),

    NAS_DEVICE(SettingsGroup.NAS, "名称", "显示在顶栏与本机的 NAS 名称"),
    NAS_HOST(SettingsGroup.NAS, "地址", "IP / 域名，或完整地址 http(s)://域名:端口/子路径"),
    NAS_PORT(SettingsGroup.NAS, "端口", "直连 5667；反代填网关端口（如 443 / 80）"),
    NAS_ACCOUNT(SettingsGroup.NAS, "账号", "当前账号的飞牛用户名"),
    NAS_PASSWORD(SettingsGroup.NAS, "密码", "账号密码，仅保存在这台电视上"),
    NAS_ACCESS_CODE(SettingsGroup.NAS, "访问码", "飞牛「访问码」网关，未启用可留空"),
    NAS_TEST(SettingsGroup.NAS, "测试连接", "真实登录 + 签名请求，验证地址与凭据"),
    NAS_REFRESH(SettingsGroup.NAS, "刷新媒体库", "重新从 NAS 拉取时间线与相册"),

    ACC_CURRENT(SettingsGroup.ACCOUNTS, "当前账号", "这台 NAS 上保存了多个账号时，← → 直接切换"),
    ACC_LABEL(SettingsGroup.ACCOUNTS, "备注名", "只显示在本机，方便区分家人的账号"),
    ACC_ADD(SettingsGroup.ACCOUNTS, "添加账号", "同一台 NAS 再加一个飞牛账号，填完账号密码即可"),
    ACC_REMOVE(SettingsGroup.ACCOUNTS, "删除当前账号", "至少保留一个账号；删除后回到第一个账号"),

    SS_DISPLAY_ALBUMS(SettingsGroup.SCREENSAVER, "客厅展示相册", "确认后逐相册选择照片屏保可展示的照片"),
    SS_ENABLED(SettingsGroup.SCREENSAVER, "屏保", "关闭后空闲也不再进入待机显示"),
    SS_IDLE(SettingsGroup.SCREENSAVER, "静止后进入", "多久没有操作就进入屏保"),
    SS_MODE(SettingsGroup.SCREENSAVER, "屏保画面", "按 ← → 切换时钟待机、纯照片和照片墙"),
    SS_SOURCE(SettingsGroup.SCREENSAVER, "轮播内容", "仅在客厅展示相册内筛选人物 / 最近 / 随机 / 相册"),
    SS_ALBUM(SettingsGroup.SCREENSAVER, "轮播相册", "只可选择已授权的客厅展示相册"),
    SS_INTERVAL(SettingsGroup.SCREENSAVER, "照片停留", "屏保轮播多久更新一次"),
    SS_CLOCK(SettingsGroup.SCREENSAVER, "时钟样式", "五种表盘，切换实时预览（纯照片模式下不显示）"),
    SS_BACKGROUND(SettingsGroup.SCREENSAVER, "背景", "时钟待机的背景：照片轮播 / 极光动态 / 纯黑极简"),
    SS_DATE(SettingsGroup.SCREENSAVER, "显示日期", "显示星期与日期"),
    SS_NIGHT_DIM(SettingsGroup.SCREENSAVER, "夜间自动调暗", "降低亮度，保护面板"),
    SS_KEN_BURNS(SettingsGroup.SCREENSAVER, "照片推拉", "让照片缓慢推近"),
    SS_SLIDESHOW_INTERVAL(SettingsGroup.SLIDESHOW, "幻灯片停留", "相册放映中每张照片播放多久"),
    SS_SLIDESHOW_TRANSITION(SettingsGroup.SLIDESHOW, "换片动效", "选择「随机变化」后，五种动效每轮各用一次"),
    SS_MUSIC(SettingsGroup.SLIDESHOW, "背景音乐", "为幻灯片和屏保选择内置配乐或手机上传的音乐"),
    PHOTO_QUALITY(SettingsGroup.SLIDESHOW, "照片画质", "全屏看图和放映共用。缩略图加载更快，看图时按 ↓ 也能切换"),
    SS_PREVIEW(SettingsGroup.SCREENSAVER, "预览屏保", "仅全屏预览，不开启自动屏保"),

    PB_AUTOPLAY(SettingsGroup.PLAYBACK, "自动连播下一集", "播完自动播放列表里的下一个"),
    PB_LOOP(SettingsGroup.PLAYBACK, "循环播放", "单个视频播完从头再放"),
    PB_PORTRAIT_FIT(SettingsGroup.PLAYBACK, "竖屏画面", "手机/无人机竖拍视频在电视上的适配方式，播放中可按彩键黄键切换"),
    PB_ROTATION(SettingsGroup.PLAYBACK, "画面旋转", "个别视频方向不对时旋转画面；播放中按 MENU 可临时旋转当前这一条"),
    PB_VIDEO_OUTPUT(
        SettingsGroup.PLAYBACK,
        "默认画面输出",
        "画面持续偏移时可试用兼容模式。播放中按 ↓ 仅调整当前视频，换片后恢复这里的设置。",
    ),
    PB_SHOW_PROGRESS(SettingsGroup.PLAYBACK, "开播显示进度", "关闭后，开播和换片时隐藏标题与进度条。按 ↑ 显示，按 ↓ 调节"),

    ABOUT_VERSION(SettingsGroup.ABOUT, "版本", "当前版本"),
    ABOUT_ENGINE(SettingsGroup.ABOUT, "引擎", "渲染与状态框架"),
    ABOUT_DEVICE(SettingsGroup.ABOUT, "设备", "当前电视型号"),
    ABOUT_DESIGN(SettingsGroup.ABOUT, "设计说明", "这套 10-foot UI 的设计原则"),
    ABOUT_RESET(SettingsGroup.ABOUT, "恢复默认设置", "需要按两次确认"),

    ABOUT_UPDATE(SettingsGroup.ABOUT, "在线更新", "按确认执行下一步：检查 → 下载 → 安装，每步都要手动确认"),
    ABOUT_UPDATE_AUTO(SettingsGroup.ABOUT, "启动时自动检查", "每天最多检查一次，只提示新版本，不自动下载"),
    ABOUT_UPDATE_SOURCE(SettingsGroup.ABOUT, "更新源地址", "留空用 GitHub；国内不通可填镜像/反代的 latest API 地址"),
    ABOUT_UPDATE_MIRROR(SettingsGroup.ABOUT, "下载镜像前缀", "可选；拼接在 APK 下载地址前，例如 https://镜像/"),
}

/** 左栏按组取行 */
val SettingsRowsByGroup: Map<SettingsGroup, List<SettingsKey>> =
    SettingsKey.entries.groupBy { it.group }

internal const val PHOTO_WALL_SETTING_HINT = "切换屏保画面后可调整此项"

internal fun SettingsKey.isAvailableInMode(mode: ScreensaverSettings.Mode): Boolean {
    if (mode != ScreensaverSettings.Mode.PHOTO_WALL) return true
    return when (this) {
        SettingsKey.SS_CLOCK,
        SettingsKey.SS_BACKGROUND,
        SettingsKey.SS_DATE,
        SettingsKey.SS_NIGHT_DIM,
        SettingsKey.SS_KEN_BURNS,
        -> false
        else -> true
    }
}

/**
 * 所有写操作的唯一入口。
 * SettingsStore 的 setter 是 private → 一律 `updateXxx { it.copy(...) }`。
 */
class SettingsActions(
    private val store: SettingsStore,
    private val feedback: SettingsFeedback,
    private val onPreviewScreensaver: () -> Unit,
) {

    // ---------------- 外观 ----------------
    /** ← → / ENTER 切换外观模式，改动会立刻经 SettingsStore 触发根主题重组。 */
    fun cycleAppearance(reverse: Boolean = false) = store.cycleAppearance(reverse)

    // ---------------- NAS ----------------
    fun setName(value: String) = store.updateNas { it.copy(name = value.ifBlank { "Home-NAS" }) }

    /**
     * 地址栏接受纯主机或完整 URL。完整 URL 里的协议、端口、子路径会一并写入配置；
     * 只填主机时按 https + 现有端口、根路径处理。
     */
    fun setHost(value: String) {
        val parsed = NasAddressParser.parse(
            raw = value,
            defaultScheme = "https",
            defaultPort = store.nas.port,
            defaultBasePath = "",
        )
        if (!parsed.valid) {
            feedback.toast = parsed.error ?: "地址格式不正确"
            return
        }
        store.updateNas {
            it.copy(
                host = parsed.host,
                scheme = parsed.scheme,
                basePath = parsed.basePath,
                port = parsed.port ?: it.port,
            )
        }
        feedback.invalidateNasTest()
    }

    /**
     * 账号/密码/访问码都是「当前账号」的字段，走 updateActiveAccount。
     * 没有任何账号时这里会自动建一个空账号 —— 用户第一次填就能落地，不用先点「添加账号」。
     */
    fun setAccount(value: String) {
        store.updateActiveAccount { it.copy(username = value.trim()) }
        feedback.invalidateNasTest()
    }

    fun setPort(value: String) {
        val port = value.toIntOrNull()?.coerceIn(1, 65535) ?: return
        store.updateNas { it.copy(port = port) }
        feedback.invalidateNasTest()
    }

    fun setPassword(value: String) {
        store.updateActiveAccount { it.copy(password = value) }
        feedback.invalidateNasTest()
    }

    fun setAccessCode(value: String) {
        store.updateActiveAccount { it.copy(accessCode = value) }
        feedback.invalidateNasTest()
    }

    /** 账号备注名（列表里显示的名字，不影响登录） */
    fun setAccountLabel(value: String) {
        store.updateActiveAccount { it.copy(label = value.trim()) }
    }

    // ---------------- 多账号 ----------------

    /**
     * 切换当前账号。
     * 外壳（NasPhotoTvApp）会监听 activeAccountId 变化 → 重建仓库 + 清空 MediaCache，
     * 所以这里只负责改状态和给一句提示。
     */
    fun switchAccount(accountId: String) {
        val target = store.nas.account(accountId) ?: return
        if (store.nas.activeAccountId == accountId) {
            feedback.toast = "已经在使用「${target.displayName}」"
            return
        }
        if (store.switchAccount(accountId)) {
            feedback.invalidateNasTest()
            feedback.toast = "已切换到「${target.displayName}」"
        }
    }

    /** 新增账号并切过去；新账号是空的，用户接着填账号密码 */
    fun addAccount() {
        store.addAccount()
        feedback.invalidateNasTest()
        feedback.toast = "已添加账号，请填写账号与密码"
    }

    /** 删除账号（最后一个不能删，UI 会禁用并给出说明） */
    fun removeAccount(accountId: String) {
        val target = store.nas.account(accountId) ?: return
        if (store.nas.accounts.size <= 1) {
            feedback.toast = "至少要保留一个账号"
            return
        }
        if (store.removeAccount(accountId)) {
            feedback.invalidateNasTest()
            feedback.toast = "已删除账号「${target.displayName}」"
        }
    }

    /**
     * 删除当前账号（设置页「删除当前账号」那行动作）。
     * 两步确认：凭据删了不可恢复，遥控器上又很容易手滑连按两下。
     */
    fun requestRemoveActiveAccount() {
        val current = store.nas.activeAccount
        if (current == null) {
            feedback.toast = "还没有保存账号"
            return
        }
        if (!feedback.removeAccountArmed) {
            feedback.armRemoveAccount()
            return
        }
        feedback.disarmRemoveAccount()
        removeAccount(current.id)
    }

    /**
     * 「当前账号」行上按 ← → ：在已保存的账号之间循环。
     * 只有一个账号时给一句提示而不是静默无反应 —— 遥控器上「按了没动静」最难判断。
     */
    fun cycleAccount(reverse: Boolean = false) {
        val accounts = store.nas.accounts
        if (accounts.isEmpty()) {
            feedback.toast = "还没有保存账号，先添加一个"
            return
        }
        if (accounts.size == 1) {
            feedback.toast = "只有「${accounts.first().displayName}」一个账号，可按「添加账号」新增"
            return
        }
        val currentIndex = accounts.indexOfFirst { it.id == store.nas.activeAccountId }.takeIf { it >= 0 } ?: 0
        val nextIndex = (currentIndex + (if (reverse) -1 else 1) + accounts.size) % accounts.size
        switchAccount(accounts[nextIndex].id)
    }

    // ---------------- 屏保 ----------------
    fun toggleScreensaver() = store.updateScreensaver { it.copy(enabled = !it.enabled) }
    fun cycleIdleTimeout() = store.cycleIdleTimeout()
    fun cycleMode(reverse: Boolean = false) = store.cycleScreensaverMode(reverse)
    private fun displayAlbums() = currentDisplayAlbums(store).filter { it.id in store.displayAlbumIds }
    fun cycleSource() = store.cycleScreensaverSource(displayAlbums())
    fun cycleAlbum() = store.cycleScreensaverAlbum(displayAlbums())
    fun setMode(mode: ScreensaverSettings.Mode) = store.updateScreensaver { it.copy(mode = mode) }
    fun setSource(source: ScreensaverSettings.PhotoSource) =
        store.setScreensaverSource(source, displayAlbums())
    fun cyclePhotoInterval() = store.cyclePhotoInterval()
    fun cycleClockStyle() = store.cycleClockStyle()
    fun cycleBackground() = store.cycleScreensaverBackground()
    fun toggleDate() = store.updateScreensaver { it.copy(showDate = !it.showDate) }
    fun toggleNightDim() = store.updateScreensaver { it.copy(nightDim = !it.nightDim) }
    fun toggleKenBurns() = store.updateScreensaver { it.copy(kenBurns = !it.kenBurns) }

    fun togglePhotoQuality() = store.updatePhotoQuality(store.photoQuality.other())

    fun cycleSlideshowInterval(reverse: Boolean) {
        store.updateScreensaver { settings ->
            settings.copy(
                slideshowIntervalSec = SlideshowProfile.from(settings).stepInterval(reverse).intervalSec,
            )
        }
    }

    fun cycleSlideshowTransition(reverse: Boolean) {
        store.updateScreensaver { settings ->
            settings.copy(
                slideshowTransition = SlideshowProfile.from(settings).stepTransition(reverse).transition,
            )
        }
    }

    fun previewScreensaver() {
        onPreviewScreensaver()
    }

    // ---------------- 播放 ----------------
    fun toggleAutoPlayNext() = store.updatePlayback { it.copy(autoPlayNext = !it.autoPlayNext) }
    fun toggleLoop() = store.updatePlayback { it.copy(loopMode = !it.loopMode) }
    fun toggleStartProgress() = store.updatePlayback { it.copy(showProgressOnStart = !it.showProgressOnStart) }
    fun toggleVideoOutput() = store.updatePlayback {
        val output = when (it.videoOutput) {
            VideoOutput.STANDARD -> VideoOutput.COMPATIBLE
            VideoOutput.COMPATIBLE -> VideoOutput.STANDARD
        }
        it.copy(videoOutput = output)
    }

    /** 竖屏画面：自动填充 → 铺满屏幕 → 完整画面 循环 */
    fun cyclePortraitFit(reverse: Boolean = false) {
        val order = PortraitFit.entries
        store.updatePlayback {
            val i = order.indexOf(it.portraitFit).coerceAtLeast(0)
            val next = order[((i + if (reverse) -1 else 1) + order.size) % order.size]
            it.copy(portraitFit = next)
        }
    }

    /** 画面旋转：不旋转 → 90° → 180° → 270° 循环（← 反向） */
    fun cycleVideoRotation(reverse: Boolean = false) {
        store.updatePlayback {
            val order = VideoRotation.entries
            val i = it.rotation.ordinal
            it.copy(rotation = order[((i + if (reverse) -1 else 1) + order.size) % order.size])
        }
    }

    // ---------------- 关于 ----------------
    fun toggleDesign() {
        feedback.showDesignDetail = !feedback.showDesignDetail
    }

    /**
     * 恢复默认：ENTER 第 1 次 → 变成「再按一次确认」；3 秒内再按 → 真重置。
     * 期间焦点离开该行、或按了别的键，确认自动取消。
     */
    fun requestReset() {
        if (feedback.resetArmed) {
            feedback.invalidateNasTest()
            store.reset()
            feedback.disarmReset()
            feedback.toast = "已恢复默认设置"
        } else {
            feedback.armReset()
        }
    }

    // ---------------- 在线更新（1.2.7） ----------------
    fun toggleAutoCheck() = store.updateSettings { it.copy(autoCheck = !it.autoCheck) }

    fun setUpdateApiUrl(value: String) = store.updateSettings { it.copy(apiUrl = value.trim()) }

    fun setUpdateMirror(value: String) = store.updateSettings { it.copy(mirror = value.trim()) }

}

/** 换号后根视图可能尚未清空缓存，设置页的相册、统计和视频预览必须先核对归属。 */
internal fun SettingsStore.currentMediaCache(): MediaCache? {
    val id = nas.activeAccountId
    if (id.isBlank() || nas.account(id) == null) return null
    return MediaCache.takeIf { it.ownerAccountId == id && it.ownerIdentityKey == nas.mediaIdentityKey() }
}

/** 一次探测只使用同一条登录会话，动态码和后续统计都不能转交给下一次探测。 */
internal class NasTestSession(
    nas: NasConnection,
    val testConnection: suspend () -> FnOsProbeResult,
    val verifyTwoFactor: suspend (String) -> Unit,
    val stat: suspend () -> FnOsStats,
    val hasPendingTwoFactor: () -> Boolean,
    private val onClose: () -> Unit,
) : AutoCloseable {
    constructor(nas: NasConnection, api: FnOsApi = FnOsApi(nas.toFnOsAccess())) : this(
        nas, api::testConnection, api::verifyTwoFactor, api::stat, api::hasPendingTwoFactor, api::close,
    )

    val identityKey = nas.mediaIdentityKey()
    val startedNs = System.nanoTime()

    override fun close() = onClose()
}

/**
 * 设置页的瞬时状态（纯 UI，不进 SettingsStore）：
 *  - 测试连接：真实登录探测
 *  - 恢复默认：二次确认武装态（3 秒自动解除）
 */
class SettingsFeedback internal constructor(private val openSession: (NasConnection) -> NasTestSession) {
    constructor() : this({ NasTestSession(it) })

    var nasTesting by mutableStateOf(false)
        private set
    /** null = 还没测过 */
    var nasTestOk by mutableStateOf<Boolean?>(null)
        private set
    var nasTestLatency by mutableStateOf<Int?>(null)
        private set

    /** 成功时的实据（照片 / 视频数量） */
    var nasTestDetail by mutableStateOf<String?>(null)
        private set

    /** 失败原因（给右栏展示，左栏胶囊只写「连接失败」） */
    var nasTestError by mutableStateOf<String?>(null)
        private set

    /** 背景音乐面板是否打开，手机上传由用户在面板中单独开启。 */
    var musicPanel by mutableStateOf(false)
    /** 上传/开关后强制刷新面板（文件名列表、状态） */
    var musicVersion by mutableIntStateOf(0)

    /** 非 null = 账号开启了两步验证，等待用户输入 6 位动态码 */
    var twoFactor by mutableStateOf<FnOsTwoFactorChallenge?>(null)
        private set
    var twoFactorBusy by mutableStateOf(false)
        private set
    var twoFactorError by mutableStateOf<String?>(null)
        private set

    private var activeTest: NasTestSession? = null

    var resetArmed by mutableStateOf(false)
        private set

    /**
     * 「删除当前账号」的二次确认。
     * 不能和 resetArmed 复用：两个动作都在左栏，复用会让"按了重置却在删账号"这种
     * 错位状态出现，这是数据丢失级别的坑。
     */
    var removeAccountArmed by mutableStateOf(false)
        private set
    /** 底部提示（2 秒后由页面自动清空） */
    var toast by mutableStateOf<String?>(null)

    var showDesignDetail by mutableStateOf(false)

    /** 先解除当前会话绑定，再关连接。旧请求即使立刻返回也不能覆盖新状态。 */
    fun invalidateNasTest() {
        val old = activeTest
        activeTest = null
        nasTesting = false
        nasTestOk = null
        nasTestLatency = null
        nasTestDetail = null
        nasTestError = null
        twoFactor = null
        twoFactorBusy = false
        twoFactorError = null
        old?.close()
    }

    // A → B → A 时身份摘要会再次相同，因此每个挂起点还要检查探测实例。
    private suspend fun isCurrent(store: SettingsStore, test: NasTestSession): Boolean {
        currentCoroutineContext().ensureActive()
        if (activeTest !== test) return false
        if (test.identityKey == store.nas.mediaIdentityKey()) return true
        invalidateNasTest()
        return false
    }

    private fun finishRequest(test: NasTestSession, keepChallenge: Boolean) {
        if (activeTest !== test) return
        nasTesting = false
        twoFactorBusy = false
        if (!keepChallenge) {
            activeTest = null
            twoFactor = null
            twoFactorError = null
            test.close()
        }
    }

    /** 「测试连接」包含登录和签名 stat。重复按确认不排队。 */
    suspend fun runNasTest(store: SettingsStore) {
        if (activeTest != null) return
        invalidateNasTest()
        val test = openSession(store.nas)
        activeTest = test
        nasTesting = true
        var keepChallenge = false
        try {
            val result = test.testConnection()
            if (!isCurrent(store, test)) return
            if (result.twoFactor != null) {
                twoFactor = result.twoFactor
                keepChallenge = true
                return
            }
            nasTestOk = result.ok
            if (result.ok) {
                nasTestLatency = result.latencyMs
                nasTestDetail = buildString {
                    append("登录成功")
                    result.stats?.let { append(" · ${it.photoCount} 张照片 / ${it.videoCount} 个视频") }
                }
                store.reportNasResult(result.latencyMs)
            } else {
                nasTestError = result.error ?: "连接失败"
                store.reportNasResult(null)
            }
        } finally {
            finishRequest(test, keepChallenge)
        }
    }

    /** 提交动态码。验证码错误时保留原会话供重试，取消或换号后不再请求统计。 */
    suspend fun submitTwoFactor(store: SettingsStore, code: String) {
        val test = activeTest ?: return
        if (twoFactor == null || twoFactorBusy || !isCurrent(store, test)) return
        twoFactorBusy = true
        twoFactorError = null
        var keepChallenge = false
        try {
            test.verifyTwoFactor(code)
            if (!isCurrent(store, test)) return
            val stats = test.stat()
            if (!isCurrent(store, test)) return
            val latency = ((System.nanoTime() - test.startedNs) / 1_000_000L)
                .coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
            nasTestOk = true
            nasTestLatency = latency
            nasTestDetail = "两步验证通过 · 登录成功 · ${stats.photoCount} 张照片 / ${stats.videoCount} 个视频"
            store.reportNasResult(latency)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            if (!isCurrent(store, test)) return
            if (test.hasPendingTwoFactor()) {
                keepChallenge = true
                twoFactorError = e.message ?: "验证失败"
            } else {
                nasTestOk = false
                nasTestError = e.message ?: "两步验证失败，请重新测试连接"
                store.reportNasResult(null)
            }
        } finally {
            finishRequest(test, keepChallenge)
        }
    }

    fun release() = invalidateNasTest()

    fun cancelTwoFactor() {
        invalidateNasTest()
        toast = "已取消两步验证"
    }

    fun armReset() {
        resetArmed = true
    }

    fun disarmReset() {
        resetArmed = false
    }

    fun armRemoveAccount() {
        removeAccountArmed = true
    }

    fun disarmRemoveAccount() {
        removeAccountArmed = false
    }
}

/** 「测试连接」的结果文案（左栏胶囊） */
fun nasResultText(feedback: SettingsFeedback): String? = when {
    feedback.nasTesting -> "正在测试连接…"
    feedback.twoFactor != null -> "需要两步验证"
    feedback.nasTestOk == true -> "连接正常 · ${feedback.nasTestLatency ?: 0}ms"
    feedback.nasTestOk == false -> "连接失败"
    else -> null
}
