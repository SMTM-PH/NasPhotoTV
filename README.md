# NAS Photo TV

> **在电视上看 NAS 里的照片与视频，并把电视变成一台会呼吸的电子相框。**

Android TV 客户端（Kotlin + Jetpack Compose，单 Activity、纯 Compose）。数据来自真实飞牛 fnOS 相册：
局域网自动发现、WSS 加密登录、签名 HTTP、AccessToken 串流原片；屏保对标 iPhone StandBy ——
大号时钟、照片氛围、防烧屏。另有原生 tvOS 版本，见 [apple/README.md](apple/README.md)。

- 当前版本为 [1.2.18](https://github.com/SMTM-PH/NasPhotoTV/releases/tag/v1.2.18)，Android 主版和兼容版均为 versionCode 24，tvOS 为 build 24。查看[本版更新说明](docs/releases/v1.2.18.md)。
- 技术栈：Kotlin 2.0.21 / AGP 8.7.3 / Compose BOM 2024.12.01 / Media3 1.5.1 / Coil 2.7.0 / OkHttp 4.12.0
- 当前源码提供两个 Android 安装包，主版支持 Android 6.0 起，轻量兼容版最低为 Android 4.0。两者都使用 targetSdk 34、compileSdk 35。
- 仓库：[github.com/SMTM-PH/NasPhotoTV](https://github.com/SMTM-PH/NasPhotoTV)

## 开源协议

本项目采用 [Apache License 2.0](LICENSE)，版权与第三方素材说明见 [NOTICE](NOTICE)。
示例照片、依赖库与工具各自遵循其原有许可。

---

## 快速开始

### 选择 Android 版本

| 电视系统 | 安装包 | 功能与限制 |
| --- | --- | --- |
| Android 6.0 及以上 | [下载主版 APK](https://github.com/SMTM-PH/NasPhotoTV/releases/download/v1.2.18/NasPhotoTV-1.2.18-release.apk) | 保留 Compose 界面、智能分类、屏保、手机传图、相册置顶等完整功能 |
| Android 4.x、5.x | [下载兼容版 APK](https://github.com/SMTM-PH/NasPhotoTV/releases/download/v1.2.18/NasPhotoTV-1.2.18-Android4-legacy.apk) | 原生控件，支持手动登录、按年找图、人物、地点、个人与共享相册、当前页放映和系统视频播放。无自动发现、屏保、手机传图和在线更新 |

主版可覆盖安装此前的正式版。兼容版可与主版并存，账号配置不共享。Android 4.x 已检查 API 14 接口和 APK 签名，仍需在目标电视验证运行情况。详见[兼容性验收记录](docs/acceptance.md#android-旧系统兼容验证)和[安装包校验值](https://github.com/SMTM-PH/NasPhotoTV/releases/download/v1.2.18/SHA256SUMS)。

### Apple TV

tvOS 17 及以上可使用[模拟器包](https://github.com/SMTM-PH/NasPhotoTV/releases/download/v1.2.18/NasPhotoTV-1.2.18-tvOS-simulator.zip)或[未签名的真机归档](https://github.com/SMTM-PH/NasPhotoTV/releases/download/v1.2.18/NasPhotoTV-1.2.18-tvOS-unsigned-xcarchive.zip)。真机安装需要开发者签名与描述文件，详见 [tvOS 安装说明](apple/README.md#release-与真机分发)。

### 主版

```bash
# 1. 构建（Windows 用 gradlew.bat）
./gradlew :app:assembleDebug

# 2. 安装到已连接的电视 / 模拟器
adb install -r app/build/outputs/apk/debug/app-debug.apk

# 3. 启动
adb shell am start -n com.nasphoto.tv/.MainActivity
```

也可以从 [GitHub Releases](https://github.com/SMTM-PH/NasPhotoTV/releases) 下载正式签名 APK。

首次启动会进入连接页：自动扫描局域网里的飞牛 NAS，也可手动填写地址、端口、账号、密码和访问码。
连接成功后先显示首页，再在后台补齐完整时间线、相册、人物与文件夹数据。

### Android 4 兼容版

```bash
./gradlew :legacy:assembleDebug
adb install -r legacy/build/outputs/apk/debug/legacy-debug.apk
adb shell am start -n com.nasphoto.tv.legacy/.LegacyActivity
```

输入 NAS 地址、账号、密码及可选访问码。裸主机名或 IP 默认连接 HTTPS 5667，反向代理请填写完整地址。兼容版只记住地址和账号，重启后要重新输入密码。HTTPS 需要系统支持 TLS 1.2 或更高版本，旧固件可能无法握手。客户端不会自动切换为 HTTP。

遥控器上移至菜单即可切换图库、年份、相册和页码。每页请求最多 24 项，打开照片后左右切换，确认开始或暂停本页放映。视频使用电视系统解码器，确认暂停或继续，左右跳转 10 秒。返回键回到原卡。详见[兼容版图库截图](docs/screenshots/qa-20261219/legacy-grid.png)。

### 外网访问 / 反向代理

设置页「地址」既接受 `IP` / 域名，也接受完整 URL：

```
192.168.31.8                          # 局域网直连，HTTPS 5667
https://nas.example.com               # DDNS 域名直连
http://relay.example.com:8080/nas     # HTTP 中转 + 子路径 /nas
https://relay.example.com/nas/        # HTTPS 443 中转 + 子路径 /nas
```

协议、主机、端口、子路径分别保存，API / 图片 / WebSocket 请求都会挂到子路径下
（如 `/nas/p/api/v1/...`、`/nas/websocket?type=main`）；`http` 下 WebSocket 自动降级为 `ws`。

> 反向代理需要剥掉子路径前缀再转发给飞牛 Web 服务（如 Nginx
> `location /nas/ { proxy_pass https://NAS_IP:5667/; }`）。`authx` 签名基于飞牛内部
> `/p/api/...` 原路径，前缀不参与签名。局域网自动发现选中的设备会重置为直连 / 根路径。

---

## 功能概览

### 媒体库 · 浏览

顶栏包含首页状态（连接名 + 在线/离线/连接中）、多个 Tab、艺术画册入口，以及屏保、手机传图、设置按钮。
主 Tab 由 `LibraryTab` 定义：

| Tab | 内容 |
|---|---|
| 首页 | 默认展示飞牛智能分类。当前账号的图库中有往年今日前后 7 天的照片时，显示「哪年今日」。主版可自定义栏目和顺序 |
| 图库 | 时间线按拍摄日期分组，向下连续浏览较早的照片和视频。也可进入最近拍摄或找照片。网格可设为每行 2–6 张，设置会保存在本机 |
| 相册 | 浏览相册、文件夹和人物，或打开「媒体类型」查看照片、视频、实况、截图、RAW 和全景。相册可单独设置放映参数 |
| 收藏 | 飞牛收藏 ∪ NAS `isCollect` ∪ 本机星标 |
| 地点 | 读取飞牛地图聚合数据按区域浏览，附离线城市名索引 |

「找照片」支持按年份、媒体类型筛选，也可搜索文件名、日期和扩展名。

### Android 主版的相册与查找

- **先看某一年**。进入「图库 → 找照片」，选择年份后优先读取该年，其他年份在后台补齐。正在加载和读取失败都有提示，可以直接重试。
- **大相册分批读取**。个人和共享相册独立加载。共享读取中断时仍能浏览个人相册。打开大相册后可以先看已加载的部分，页面会标明是否读完。
- **置顶相册（Android TV）**。进入「相册 → 全部相册」，打开一本相册，在顶部选择「置顶」。下次进入列表时它会排在前面，进入详情可取消。置顶顺序按 NAS 和账号保存在这台电视上，不会改变客厅展示授权。

上述功能的测试进度见[双端验收记录](docs/acceptance.md#开发版验证记录)。

[查看开发预览与新版界面配图](docs/promotion/2026-12-09/推广文案.md)。

### 自定义首页与播放（Android 主版）

- 在首页栏目行最右侧打开「自定义首页」。上下选栏目，确认显示或隐藏，按 ← 提高优先级，按 → 降低优先级。排序会跳过隐藏栏目。选「保存并返回」生效。至少保留一栏，第一栏优先打开。各 NAS 账号分别记住布局，可恢复默认。
- 可排列「智能分类」「哪年今日」「人物」「时间」「地点」。「时间」按拍摄年份分组，「人物」和「地点」沿用当前账号已有的分类。首页选择不会授予屏保照片权限。
- 在「设置 → 放映 → 照片画质」选择原图或缩略图。全屏看图时也能按 ↓，选择「画质」并确认。两处共用同一偏好，适用于翻页和放映。切换失败时保留当前画面。NAS 只提供同一张预览时会提示只有一种画质。
- 在「设置 → 放映 → 换片动效」或单个相册的「放映设置」中选择「随机变化」。叠化、叠化并缓慢推近、横向推移、向上揭幕和镜头拉远每轮各用一次，下一轮首个动效也会避开上一轮最后一个。也可固定动效或选「直接切换」。
- 在「背景音乐」中选「晨光」或「微风」后可试听。全局设置也用于屏保，单个相册可独立选曲或静音。默认沿用「最新上传」，没有上传文件时保持安静。选择「手机上传」后才显示局域网地址，上传完成后可刷新列表。
- 播放视频时按 ↓ 打开调节面板，上下选择进度、倍速、清晰度或画面输出，左右调整，确认应用所有改动，返回取消。支持跳转的视频每次约跳 5%，倍速可选 0.5、0.75、1、1.25、1.5、2 倍。清晰度取自片源中设备支持的视频轨道，只有一种分辨率时显示「仅原片」。
- 关闭「设置 → 视频 → 开播显示进度」，开播和换片时就不会弹出标题和进度条。按 ↑ 可随时显示或隐藏，按 ↓ 仍能打开调节面板。
- 若视频持续往一侧移动，按 ↓ 打开面板，移到「画面输出」，按 → 选「兼容」并确认。切换时会重新缓冲，可跳转的片源会从原进度继续。按 ← 可切回「标准」。这里只影响当前视频，下一条会使用这台电视的默认设置。
- 若希望每次都使用兼容输出，进入「设置 → 视频 → 默认画面输出」选择「兼容」。初始值为「标准」。遇到解码器或视频帧输出故障时，也可从错误页直接尝试另一种输出。
- 选中播放面板的「画面输出」行时，电视会遮住视频和标题，上方显示型号、Android 和应用版本、视频规格、解码器与当前输出，可拍下此页反馈。下方选项需按确认才生效。切换画面输出不会解决网络中断、文件不存在或无权访问的问题。
- 按电视主页键离开时，视频和幻灯片会暂停。如果系统保留了原页面，回来后正在播放的视频会继续，手动暂停的视频仍然暂停，调节面板里未确认的修改也会保留。幻灯片回来后从当前照片重新计满一个间隔再换片。

### Android 4 兼容版与 tvOS

| 操作 | Android 4 兼容版 | tvOS 17 及以上 |
| --- | --- | --- |
| 排列首页 | 顶部菜单「自定义首页」。人物和地点默认隐藏，按确认即可显示。地点按 NAS 返回的地图点列出 | 「设置 → 外观 → 自定义首页」。时间沿用按年份浏览的图库，设置始终可用 |
| 照片画质 | 顶部「看图与播放」预选原图或缩略图。看图时按 ↑ 切换，按 ↓ 打开设置 | 「设置 → 放映与视频 → 照片画质」，看图时也可按 ↓ 在工具条上选「画质」 |
| 幻灯片 | 在「看图与播放」选停留时间、换片动效和背景音乐，保存后按确认开始或暂停本页放映 | 在「设置 → 放映与视频」调照片转场和放映停留，在「设置 → 音乐 → 选择配乐与试听」选曲，与屏保共用配乐 |
| 隐藏开播进度条 | 关闭「看图与播放 → 开播显示进度」 | 关闭「设置 → 放映与视频 → 开播显示进度」 |

首页编辑时，上下选栏目，确认显示或隐藏，按 ← 提高、→ 降低优先级，选「保存并返回」。每个账号至少保留一栏，排第一的优先打开。两端的「随机变化」会轮换五种动效，换轮时避开刚播放的动效。可试听内置的「晨光」和「微风」。

播放视频时，↑ 显示或隐藏控制条，↓ 打开调节面板，上下选择、左右调整，确认应用、返回取消。进度跳转取决于片源。兼容版在 Android 6 及以上支持倍速，清晰度切换仅支持部分多分辨率 AVC MP4。tvOS 支持可切换的视频轨道，HLS 可指定分辨率上限，实际播放由系统自适应选择。单一画质的视频保留原片，应用不会转码。详见[双端验证记录](docs/acceptance.md#兼容版与-tvos-播放和首页)。

### 看图 · 放映

- 全屏看图：图片优先铺满舞台，标题 / 来源 / 拍摄日期 / 序号是 3 秒自动隐藏的浮层；LIVE 徽标常驻。
- 工具：上一张 / 下一张（循环）、信息、收藏、幻灯片、2× 放大与方向键平移、关闭；底部胶片条。
- 放映：每个相册可单独保存停留时间（3–30 秒）、换片效果、背景音乐与相框，设置页可预览动效。
- 除内置配乐外，还可从手机经局域网上传音频，保存在应用私有目录并循环播放。
- 视频项在看图列表里显示封面和播放标记，确认后交给播放器。

### 视频播放

- Media3 ExoPlayer + 带 AccessToken 的 OkHttp 数据源，直接串流 NAS 原片。
- 控制层 3 秒自动隐藏；播放 / 暂停、进度、±10 秒快进快退、媒体键上一集 / 下一集、自动连播与循环。
- 竖屏画面适配（自动填充 / 完整画面 / 铺满屏幕）与画面旋转（0° / 90° / 180° / 270°），播放中也可临时切换。
- 解码能力探测与播放缓冲计划；解码失败显示具体原因，并可跳到下一条。

### 屏保待机

- 三种画面：时钟待机 / 纯照片 / 照片墙；客厅展示相册需逐相册授权。
- 五种时钟：巨幕时钟、翻页数字、纤细极简、极简小钟、日期日历；中文日期与近似农历小字。
- 三种时钟背景：照片轮播 / 极光动态 / 纯黑极简；照片来源可选人物、最近、随机或指定相册。
- 防烧屏：像素位移、夜间呼吸调暗、Ken Burns 缓慢推拉、压暗遮罩；任意键退出且首次按键只退出。
- 进入方式：顶栏屏保按钮、设置页预览、空闲超时自动进入；看图 / 播放中不自动进入。

### 手机传图

在电视顶栏选择「传图」，用同一局域网的手机扫码。每张照片最大 20 MB。未配置 NAS 时，照片保存在电视本机。已配置 NAS 时，电视会把新收到的原图自动保存到当前账号的飞牛相册默认文件夹。照片不经过第三方服务器。

**上传中断后重试**　手机断网后，保持电视接收页打开，回到原网页重试未确认的照片。已经收到回执的照片会跳过。电视提示「保存待重试」时，可在电视上重试。提示「待核对入库」时，选择「核对入库」只会查询 NAS。刷新网页、重新选图或重新扫码前，请先核对电视和相册里已有的照片，避免重复上传。

进入展示、打开清空确认或离开接收页后，旧链接失效。清空只删除当前接收列表中确认过的本机副本，保留 NAS 上的原图。尚未入库的本机照片清空后可能无法恢复。

### 设置

两栏布局，左栏 7 组共 42 项，右栏随聚焦项切换预览或详情：

| 分组 | 内容 |
|---|---|
| 外观 | 外观模式：跟随系统 / 浅色 / 深色，含两套配色的实时迷你预览 |
| NAS | 名称、地址、端口、账号、密码、访问码、测试连接、刷新媒体库 |
| 账号 | 当前账号左右键秒切、备注名、添加账号、删除账号 |
| 屏保 | 展示相册、开关、进入时间、画面 / 来源 / 相册、停留、时钟、背景、日期、夜间调暗、推拉、预览 |
| 放映 | 幻灯片停留、换片动效、背景音乐 |
| 视频 | 自动连播、循环、竖屏画面、画面旋转 |
| 关于 | 版本、引擎、设备、设计说明、恢复默认、在线更新及更新源配置 |

任何一项改完立即写入 SharedPreferences；「测试连接」是真实 WSS 登录 + 签名请求，失败会显示原因。
「在线更新」按确认逐步执行 检查 → 下载 → 安装，支持自定义更新源和镜像前缀。

### 外观模式

提供「影院黑」和「画廊白」两套外观，默认深色；看图、视频播放、屏保和艺术画册始终固定暗场，
照片才是主角。设计规则与 token 见 [docs/appearance/README.md](docs/appearance/README.md)，
可交互视觉稿见 [docs/appearance/preview.html](docs/appearance/preview.html)。

---

## 截图

| 回忆首页 | 相册页面 |
|---|---|
| ![回忆首页](docs/promotion/design-preview-20261105/images/01-home.png) | ![相册页面](docs/promotion/design-preview-20261105/images/05-albums.png) |

| 看图 · 按需浮层 | 视频播放 |
|---|---|
| ![看图](docs/promotion/design-preview-20261105/images/03-viewer.png) | ![视频播放](docs/screenshots/04-video-player.png) |

| 相册集合详情 | 客厅展示相册授权 |
|---|---|
| ![相册集合](docs/promotion/design-preview-20261105/images/02-collection.png) | ![展示相册授权](docs/promotion/design-preview-20261105/images/04-display-albums.png) |

| 屏保 · 巨幕时钟 | 文件夹浏览 |
|---|---|
| ![屏保巨幕时钟](docs/screenshots/06-screensaver-date.png) | ![文件夹浏览](docs/screenshots/08-folder-root-1.2.10.png) |

> 其中 5 张为应用实际渲染的离线设计预览（相册、日期与分组为示例数据），另外 3 张来自连接真实 NAS 的
> Android TV 模拟器实测。图片拍摄时间早于当前版本，最新布局以代码与上文描述为准。
> 更多截图（视频旋转、Android 7 兼容、格式兼容等）在 [docs/screenshots/](docs/screenshots/)，
> 设计预览原图在 [docs/promotion/design-preview-20261105/images/](docs/promotion/design-preview-20261105/images/)。

---

## 构建与安装

### 环境

| 项 | 要求 |
|---|---|
| JDK | 17（工程 `sourceCompatibility` / `jvmTarget` = 17） |
| Gradle | 仓库自带 Wrapper 8.10.2 |
| Android SDK | compileSdk 35，build-tools 35.0.0；路径写在 `local.properties` 的 `sdk.dir` |
| 设备 | 主版 Android 6.0（API 23）起，兼容版 Android 4.0（API 14）起。Leanback 与触摸屏均为可选 |

```bash
./gradlew :app:assembleDebug          # Debug APK
./gradlew :app:compileDebugKotlin     # 只验证编译
./gradlew :app:assembleRelease        # Release（无正式 keystore 时回退 debug 签名）
./gradlew :legacy:assembleRelease     # 兼容版正式签名构建，需本机签名配置
```

产物：`app/build/outputs/apk/debug/app-debug.apk`、`app/build/outputs/apk/release/app-release.apk`。
内存受限的机器可加 `--no-daemon --no-parallel -Dorg.gradle.jvmargs="-Xmx1536m -XX:MaxMetaspaceSize=512m"`。
同一时间只跑一个 Gradle，避免构建目录冲突。

### 安装与调试

```bash
adb connect 192.168.1.50:5555         # 电视需开启 ADB 调试
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.nasphoto.tv/.MainActivity
adb logcat -s AndroidRuntime:E        # 看崩溃日志
```

也可以用 U 盘 + 电视文件管理器安装，需允许安装未知来源应用。

### 模拟器 / 无头运行

工程自带多个 `@Preview(widthDp = 1920, heightDp = 1080)`，在 Android Studio 里可直接查看。
推荐 Android TV 镜像（如 `system-images;android-36;android-tv;x86_64`），`tv_1080p` 设备模板；
验证低版本兼容可用 `system-images;android-24;android-tv;x86`。

无显示器的服务器上跑 TV 镜像时，下面几个参数缺一可能导致周期性 SIGSEGV：

```bash
emulator -avd tv36 -no-window -no-audio -no-snapshot \
  -gpu swangle_indirect \
  -feature -ModemSimulator \
  -timezone Asia/Shanghai \
  -cores 2 -memory 1536
# Docker 容器还需 --shm-size=2g
```

---

## 遥控器操作

| 键 | 通用行为 |
|---|---|
| `DPAD_UP/DOWN/LEFT/RIGHT` | 移动焦点；行内左右、跨行上下由页面显式接管 |
| `DPAD_CENTER` / `ENTER` | 确认 |
| `BACK` | 返回上一级；看图 / 播放 / 设置页内为关闭 |
| 长按 / 双击 / 手势 | 不支持 |

- **媒体库**：左右移动到顶栏标签即切页。图库和相册可向下进入二级导航，再向下到内容。网格内左右移动、上下跨行，`BACK` 返回上一级。
- **看图**：`LEFT/RIGHT` 切上一张 / 下一张；`UP` 展开详细信息；`DOWN` 进入工具行；
  `ENTER` 切换控制栏；媒体键 `PLAY/PAUSE` 控制幻灯片；`BACK` 关闭。
- **播放器** 按 `UP` 显示或隐藏控制层，按 `DOWN` 打开调节面板。常规播放时 `LEFT/RIGHT` 快退或快进 10 秒，`ENTER` 播放或暂停，媒体键切上一集或下一集，`MENU` 临时旋转画面，`BACK` 关闭。
- **屏保**：任意键退出，第一次按键只退出，不触发下层页面动作。
- **设置**：`UP/DOWN` 移动行；`LEFT/RIGHT` 调值（账号行可直接切换）；`ENTER` 执行动作或打开输入层；`BACK` 关闭。

---

## 目录结构

```
<仓库根目录>
├─ README.md / LICENSE / NOTICE / CONTRACT.md / DESIGN.md
├─ docs/
│  ├─ acceptance.md                  验收清单
│  ├─ appearance/                    浅色 / 深色外观设计与 token、视觉稿
│  ├─ screenshots/                   实测截图
│  └─ releases/                      各版本发布说明
├─ apple/NasPhotoTV/                 tvOS 客户端（SwiftUI）
├─ media_samples/                    示例图片素材
├─ tools/gen_assets.py               素材生成脚本（需 Pillow）
└─ app/src/main/
   ├─ AndroidManifest.xml            单 Activity、双启动入口、leanback 可选
   ├─ java/com/nasphoto/tv/
   │  ├─ MainActivity.kt             沉浸式全屏 + 全局按键时间戳
   │  ├─ ui/
   │  │  ├─ NasPhotoTvApp.kt         路由 / 外壳 / 空闲屏保 / 页面切换
   │  │  ├─ TvContract.kt            AppRoute、LibraryState、请求模型
   │  │  ├─ theme/                   TvColor / TvDimen / TvType、Appearance、M3 主题、焦点环
   │  │  ├─ common/                  媒体加载、焦点卡、空闲守卫、幻灯片音乐
   │  │  ├─ connection/              首次连接页与手动配置表单
   │  │  ├─ library/                 首页 / 时间线 / 相册 / 文件夹 / 人物 / 地点 / 收藏
   │  │  ├─ viewer/                  看图、信息浮层、工具条、换片效果
   │  │  ├─ video/                   播放器、解码能力探测、缓冲计划
   │  │  ├─ screensaver/             屏保入口、时钟、背景、照片墙、状态工具
   │  │  ├─ settings/                设置页、7 组设置行与各右栏面板
   │  │  ├─ transfer/                手机传图页
   │  │  └─ book/                    艺术画册
   │  └─ data/
   │     ├─ fn/                      飞牛登录 / 签名 / 传输 / TOFU / 局域网发现
   │     ├─ model/                   数据模型
   │     └─ ...                      仓库、缓存、收藏、设置、放映、地图、上传、更新等
   └─ res/                           主题、字符串、图标、横幅、放映预览图
```

---

## NAS 接入

| 能力 | 位置 | 说明 |
|---|---|---|
| 局域网自动发现 | `data/fn/LanNasDiscovery.kt` | 扫描本机 /24 网段的 5667 端口，按 TLS 证书识别飞牛设备 |
| WSS 加密登录 | `data/fn/FnOsApi.kt` | RSA 公钥 + AES-CBC 加密凭据，换取 AccessToken |
| 签名 HTTP | `data/fn/FnOsSigner.kt` 等 | 业务请求带 `authx` 签名与递增 reqid |
| TOFU 证书信任 | `data/fn/FnOsTofu.kt` | 首次证书指纹落盘，变化时提示 |
| Token 注入 | `data/fn/FnOsTransport.kt` | OkHttp 拦截器统一注入；Coil 图片与 ExoPlayer 共用客户端 |
| 相册与时间线 | `data/FnOsMediaRepository.kt`、`FnOsAlbums.kt`、`FnOsGallery.kt` | 个人与共享相册分页、按年加载、原片串流 |
| 文件夹 / 人物 / 地点 | `FnOsFolders.kt` `FnOsSmartAlbums.kt` `FnOsMapPlaces.kt` | 分层目录、人脸聚类、地图聚合与按区域分页 |
| 多账号 | `data/SettingsStore.kt` | 同一台 NAS 多账号切换；切号重建仓库、清缓存、重载收藏 |
| 在线更新 | `data/AppUpdate.kt` | GitHub latest API（可换镜像），手动确认下载与安装 |

---

## 已知限制

- **视频解码依赖设备能力**：4K / 10bit / 高帧率原片可能超出电视解码能力；已提供错误提示与「下一曲」跳过，但没有自动转码或降级选流。
- **不解析字幕文件**：没有 `.srt` / `.ass` 字幕支持。
- **搜索范围**：检索当前账号已加载的时间线。图库仍在补齐时，搜索页会提示当前范围。
- **屏保是 App 内页面**：未实现系统级 `DreamService`，不能由系统待机直接唤起。
- **仅支持同一台 NAS 的多账号**：跨多台 NAS 的家庭共享需要设备授权与权限模型，尚未实现。
- **收藏只存本机**：按账号分区保存在 SharedPreferences，不写回 NAS、不跨设备同步。
- **农历为近似值**：年干支准确，农历日期使用内置锚点推算，远日期可能有偏差。
- **部分格式依赖系统 / NAS 兼容**：HEIC、等特殊格式在低版本 Android 上依赖系统解码器或 NAS 生成的预览。
- **4K 面板未完整实测**：布局按 1920×1080 设计，高密度屏幕经归一化适配，性能与画质未做全机型验收。

---

## 相关文档

| 文档 | 内容 |
|---|---|
| [CONTRACT.md](CONTRACT.md) | 团队协作契约：公共文件、遥控器交互、编译约定 |
| [DESIGN.md](DESIGN.md) | 设计规范：token、布局、焦点、屏保、动效、可访问性 |
| [docs/acceptance.md](docs/acceptance.md) | 按页面列出的验收清单 |
| [docs/roadmap-next.md](docs/roadmap-next.md) | 双端开发计划与发布条件 |
| [docs/appearance/](docs/appearance/) | 浅色 / 深色外观规范、token 导出与交互视觉稿 |
| [apple/README.md](apple/README.md) | tvOS 版本构建、签名与分发说明 |
| [docs/releases/](docs/releases/) | 历史发布说明 |
| [tools/gen_assets.py](tools/gen_assets.py) | 示例素材生成脚本 |
