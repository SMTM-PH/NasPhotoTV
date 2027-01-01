# NAS Photo TV for Apple TV

> Android TV 版的 **原生 tvOS 重写**（Swift + SwiftUI）。与 Android 端共用同一套飞牛 fnOS 私有协议，
> 在 Apple TV 上直连 NAS 看照片，并把电视变成电子相框（屏保）。

- 当前工程版本为 `1.2.18`（build 24）。本版新增首页排序、照片画质、随机转场、内置配乐与视频调节。构建时请保留仓库中的 `app/src/main/res/raw/slide_*.m4a`，Xcode 会直接打包这两首曲目。
- 同步内容：按目录补齐媒体地址与封面，幻灯片保留上一张直到下一张就绪，屏保叠化，视频按实际呈现尺寸判断方向并支持四档手动旋转。tvOS 已有分层目录和可滚动网格。
- 工程：`apple/NasPhotoTV.xcodeproj`（SwiftUI，tvOS 17.0+，Bundle ID `com.nasphoto.tv.apple`）
- 此前版本实测：在 Apple TV 4K（tvOS 27.2）模拟器连接真实 NAS，全库 5,294 项与统计一致，覆盖 11 个年份。目录接口实测 156 个目录、最深 8 层，其中一个深层目录含 19 项媒体。真机签名和播放仍待验证。

> **真实 NAS 实测（2026-11-17）**：登录 200ms、`user_photo/stat` 照片 4550 / 视频 744、图库首屏/相册 34/人物 36（老婆 516 张、我 421 张）/文件夹 2（Photos 2943 项）/智能分类 80（「天空云彩」821 张）/人物详情/缩略图下载（251KB JPEG）全部通过。截图见 [simulator-live-connected.png](simulator-live-connected.png)。

---

## 1. 功能对照 Android 端

| 能力 | 状态 | 说明 |
|---|---|---|
| 加密登录（WSS + RSA + AES） | ✅ | 与 Android 端同一套握手，见下文协议要点 |
| 两步验证（2FA 动态码） | ✅ | 同一 WebSocket 会话转正，不重新握手 |
| 自签证书 TOFU | ✅ | 首次信任叶子证书 SHA-256，指纹按 host 存 UserDefaults |
| 局域网自动发现 NAS | ✅ | /24 逐 IP 探测 TCP 5667（350ms 超时）+ TLS 证书主题含 `fnOS` 判定 |
| 图库（全库按年份） | ✅ | 先显示时间线年份与总数，优先请求选中年份，后台继续加载其他年份。按年分页校验，必要时按天补齐 |
| 相册（自己的 + 分享给我的） | ✅ | 两个列表独立翻页与重试，按相册 ID 合并。大相册可分批继续加载 |
| 文件夹 | ✅ | 根目录、子目录与媒体分别请求，按进入的层级加载，并批量获取该层封面 |
| 人物 | ✅ | `ai-person/list` + 按天时间线逐日翻页拉全（对齐 Android 1.2.3 修复）+ 屏保人物照片池 |
| 智能分类（场景事物） | ✅ | `ai-smart-rec/categories` + `magic-search/do` 语义搜索，旧版响应走 `gallery/getOne` 补全 |
| 地点 | ✅ | 读取飞牛地图聚合，复用 Android 的离线市界和城市索引。打开地点后按范围分页读取媒体 |
| 艺术画册 | ✅ | 每年一本。按月份翻页，再选日期打开当天原片 |
| 家庭回顾与智能分类 | ✅ | 「家庭回顾」从已授权的客厅展示相册生成「往年今日」和「往年这个月」，确认后开始放映。同页保留飞牛智能分类和瀑布浏览 |
| 手机扫码传图 | ✅ | 同局域网扫码后上传原始文件到飞牛相册默认文件夹。电视分别显示已接收、保存中、已入库、待核对或失败，入库成功后显示预览 |
| 外观和设置预览 | ✅ | 浅色、深色和跟随系统。设置按功能分组，右侧预览放映转场和屏保 |
| 收藏 | ✅ | NAS `isCollect` ∪ 本地 `FavoritesStore`（按 NAS 地址和账号分区），看图页可切换 |
| 首页与优先级 | ✅ | 「设置 → 外观 → 自定义首页」中按确认显示或隐藏，左右移动顺序，保存后优先打开第一栏。按 NAS 和账号保存，设置入口常驻 |
| 视频播放 | ✅ | AVPlayer 支持 ±10 秒、自动连播、循环、竖屏适配和四档旋转。↑ 显隐控制条，↓ 调进度、倍速和片源支持的清晰度，确认应用、返回取消。HLS 选择分辨率上限，实际画质由系统决定 |
| 实况照片按需播放 | ✅ | 静音、播一次、角标 `LIVE · 实况`、提示 `实况播放中 · 播完自动回到静态` |
| 全屏看图增强 | ✅ | ↓ 调出工具条切换原图或缩略图。支持放大、全景平移、胶片条和信息浮层，幻灯片预加载下一张并跳过视频 |
| 屏保 | ✅ | 5 种时钟样式（←→ 切换）、日期、夜间调暗、Ken Burns、已授权的客厅展示相册、预加载与叠化 |
| 幻灯片与屏保配乐 | ✅ | 「设置 → 音乐 → 选择配乐与试听」中选择「晨光」「微风」或「最新上传」。进入手机上传后启动本地服务，离开上传页时关闭 |
| 访问码（访问控制网关） | ✅ | `/access_code_verify` + `x-access-code`，HTTP 401 自动重试 |
| 设置页 | ✅ | 「放映与视频」可选照片画质、转场、停留时间（3、5、10、15、30、60 秒）和开播显示进度。随机转场每轮打乱五种动效，避免连续重复 |
| 年 → 月 → 日三级下钻 | ✅ | 进入具体日期查看当天媒体 |
| 展示相册 / 极光背景 / 农历 | ✅ | 设置可选屏保相册、预览和显示农历。无照片时显示极光背景 |
| HTTP(S) 反代地址 | ✅ | 地址栏支持完整 URL 和子路径。URL 显式端口优先 |
| 多账号切换 / 在线安装更新 | ⬜ | tvOS 保留单账号，版本更新通过 Apple 分发 |

### 手机传图中断后继续

保持电视接收页打开。在手机原网页点「从这张重试」，已确认的照片会跳过。遇到「入库待核对」时，先查看飞牛相册。若照片已在相册中，点「已核对入库，继续下一张」。只有确认照片未入库后才选择重传。重新扫码、刷新网页或重新选图会开始新一批上传，请先核对上一批的结果。

### 查找、重试与展示范围

- 图库和查找可优先打开指定年份。文件名、日期和格式可叠加年份及照片／视频筛选。查询范围还没读完时，界面显示已加载数、总数或重试入口。只有对应年份或全部年份完成后才提示无匹配。打开媒体后返回，保留原查询与卡片位置。
- 相册页分别读取「我的相册」和「共享相册」，按原始条数翻页并按 ID 去重。共享读取失败时，个人相册仍可打开。点「重试」继续未读完的部分，点「刷新」从头核对两份列表并清除旧展示内容。
- NAS 明确拒绝访问某本相册时，应用会退出该册详情，移除封面及其展示照片，停止使用旧照片的屏保和回顾。重新取得权限后，在相册页选择「刷新」即可重新核对。
- 单册每批读取最多约 20,000 行或 500 次请求，达到上限可选「继续加载」。遇到整页重复、数量不符或中途断网时保留已读项目并提示未读完。屏保和家庭回顾另行读取已授权相册，单册自动读取最多 1,000 页，超限或未读完整时显示失败，避免展示未确认的内容。
- 相册、人物、地点、目录、智能分类和集合详情分别显示加载中、空态或读取失败。读取失败时可留在原页重试。连接页「进入相册」会验证凭据，需要动态码时停在连接页完成验证。
- 「设置 → 屏保 → 客厅展示相册」保存当前 NAS 和账号的展示选择。家庭回顾仅用其中往年的照片，优先匹配月日，再匹配同月。更改选择后会清除旧预览并重新读取，使用飞牛智能分类浏览时仍可单独打开其集合。
- 断开连接后，下次登录使用独立的令牌、会话 cookie 和缩略图缓存。旧版只按用户名保存的本地收藏原记录保留，当前收藏列表使用带 NAS 地址的新分区。

## 2. 目录结构

```
apple/
├── NasPhotoTV.xcodeproj/          # 手写工程文件（PBXFileSystemSynchronizedRootGroup，目录即源码）
└── NasPhotoTV/
    ├── App/
    │   ├── NasPhotoTVApp.swift    # @main 入口
    │   └── RootView.swift         # 连接页 ⇄ 首页 状态机
    ├── Core/                      # fnOS 协议层（从 Kotlin 逐文件移植）
    │   ├── FnOsCrypto.swift       # MD5/SHA-256、AES-256-CBC(PKCS7)、RSA(PKCS#1 v1.5) + SPKI 剥壳
    │   ├── FnOsSigner.swift       # authx 签名（RAW/ENCODED 双模式，Java URLEncoder 语义）
    │   ├── FnOsApi.swift          # actor：WS 握手/加密信封/2FA/errno 分类/重登/重试
    │   ├── FnOsTofu.swift         # TOFU 信任及每次连接的 URLSession、AccessToken、图片缓存
    │   ├── FnOsReqId.swift        # 28 位十六进制请求 ID（4+16+2）
    │   ├── FnOsDeviceId.swift     # 设备 did（24 位 hex，UserDefaults 持久化）
    │   └── Json.swift             # 防御式 JSON 取值（对应 org.json 习惯）
    ├── Data/
    │   ├── Models.swift           # MediaItem / Album / Person / NasFolder / 会话与挑战模型
    │   ├── FnOsRepository.swift   # 图库/相册/人物/文件夹/智能分类/收藏（分页拉全 + 去重）
    │   ├── AlbumPaging.swift      # 相册分页、计数与游标
    │   ├── GalleryTimeline.swift  # 年份清单、请求调度与部分结果
    │   ├── GalleryFilter.swift    # 当前时间线上的查找和筛选
    │   ├── FamilyReview.swift     # 以授权照片生成往年回顾
    │   ├── AppSettings.swift      # 连接配置 + 屏保/播放偏好（UserDefaults / JSON）
    │   ├── FavoritesStore.swift   # 本地收藏（按账号分区）
    │   ├── LanNasDiscovery.swift  # /24 TCP 5667 探测 + TLS 证书识别飞牛 NAS
    │   └── MusicStore.swift       # 曲目目录 + 8899~8908 HTTP 上传服务 + AVAudioPlayer 循环播放
    ├── Media/
    │   └── RemoteImage.swift      # 带鉴权的远程图片（AccessToken 注入 + NSCache 256MB）
    └── UI/
        ├── Theme.swift            # 设计 token（对齐 Android Tokens.kt：深空黑 + 冰蓝）
        ├── ConnectView.swift      # 连接页（局域网发现 / 测试连接 / 两步验证动态码）
        ├── HomeView.swift         # 首页 7 个 Tab + 集合详情 + 搜索 + 设置 + 静置进屏保
        ├── PhotoViewer.swift      # 全屏看图（放大/全景/实况/幻灯片/收藏/胶片条）
        ├── VideoPlayerView.swift  # AVPlayer 视频播放
        ├── ScreensaverView.swift  # 屏保（5 种时钟样式）
        └── MusicPanel.swift       # 背景音乐上传面板 + 播放效果桥
```

## 3. 构建与运行

```bash
# 命令行编译（tvOS 27.2 模拟器 SDK；已安装 tvOS 模拟器运行时）
xcodebuild -project apple/NasPhotoTV.xcodeproj -target NasPhotoTV \
  -configuration Debug -sdk appletvsimulator \
  SYMROOT=apple/.build/SYM OBJROOT=apple/.build/OBJ \
  ARCHS=arm64 ONLY_ACTIVE_ARCH=YES CODE_SIGNING_ALLOWED=NO build
# 产物：apple/.build/SYM/Debug-appletvsimulator/NasPhotoTV.app

# 装进 Apple TV 4K 模拟器（网络盘直接装会报 "Failed to create promise"，先拷到本地盘）
rm -rf /tmp/NasPhotoTV.app && cp -R apple/.build/SYM/Debug-appletvsimulator/NasPhotoTV.app /tmp/
xcrun simctl boot "Apple TV 4K (4th generation)"
xcrun simctl install booted /tmp/NasPhotoTV.app
xcrun simctl launch booted com.nasphoto.tv.apple
```

### 本地分页与年份检查

在仓库根目录执行以下命令。使用合成响应检查分页、数量、跨页重复、批次续读、年份优先级、筛选、过期结果隔离及家庭回顾授权变化，全程无需 NAS。

```bash
check_dir="$(mktemp -d)"
swiftc apple/NasPhotoTV/Core/Json.swift \
  apple/NasPhotoTV/Data/{Models,GalleryFilter,GalleryTimeline,AlbumPaging,FamilyReview}.swift \
  apple/Tests/ProgressiveLibraryTests.swift -o "$check_dir/check" && "$check_dir/check"
```

### 本地首页和播放检查

在 macOS 的仓库根目录执行。照片测试也可以把资源目录换成已构建的模拟器 `.app` 目录，验证两首内置配乐均可读取。视频测试默认检查调节逻辑。给 `"$check_dir/player"` 传入一份时长 30 秒、默认轨 1280×720、第二轨 640×360 的双轨 AVC MP4 路径，可进一步验证 AVPlayer 的播放、暂停、切轨和恢复。

```bash
check_dir="$(mktemp -d)"
swiftc apple/NasPhotoTV/Data/HomeLayout.swift apple/Tests/HomeLayoutTests.swift \
  -o "$check_dir/home" && "$check_dir/home"
swiftc apple/NasPhotoTV/Data/{Models,Slideshow}.swift apple/Tests/PhotoPresentationTests.swift \
  -o "$check_dir/slides" && "$check_dir/slides" app/src/main/res/raw
swiftc apple/NasPhotoTV/UI/VideoPlayerView.swift apple/Tests/VideoPlaybackTests.swift \
  -o "$check_dir/player" && "$check_dir/player"
```

### 本地传图检查

在 macOS 的仓库根目录执行。脚本通过回环地址和 JavaScriptCore 验证手机上传页、回执判定、同一批照片断网重试和旧链接失效。使用合成输入，无需 NAS。

```bash
check_dir="$(mktemp -d)"
swiftc apple/NasPhotoTV/Core/{Json,FnOsCrypto}.swift \
  apple/NasPhotoTV/Data/{FnOsPhotoTransfer,MusicStore}.swift \
  apple/Tests/PhonePhotoTransferTests.swift -o "$check_dir/transfer" && "$check_dir/transfer"
```

真机与真实 NAS 验收按[双端验收清单](../docs/acceptance.md)单独记录。

### Release 与真机分发

[1.2.18 统一发布页](https://github.com/SMTM-PH/NasPhotoTV/releases/tag/v1.2.18) 提供两个 tvOS 附件。

- [模拟器包](https://github.com/SMTM-PH/NasPhotoTV/releases/download/v1.2.18/NasPhotoTV-1.2.18-tvOS-simulator.zip)解压后，启动 Xcode 的 Apple TV 模拟器，执行 `xcrun simctl install <模拟器 UDID> NasPhotoTV.app`。
- [未签名真机归档](https://github.com/SMTM-PH/NasPhotoTV/releases/download/v1.2.18/NasPhotoTV-1.2.18-tvOS-unsigned-xcarchive.zip)供开发者在 Xcode 中签名和导出。Apple TV 无法直接安装该 ZIP。

真机分发需在 Xcode **Settings → Accounts** 登录 Apple Developer 团队，再在 **Signing & Capabilities** 指定团队。
在 Xcode 选择 **Any tvOS Device** 后执行 **Product → Archive**。通过 Organizer 的 **Distribute App** 上传 App Store Connect / TestFlight，或用 **Release Testing** 导出供已注册 Apple TV 使用的 IPA。
正式签名需要匹配 `com.nasphoto.tv.apple` 的 tvOS 描述文件。使用自有标识符时，请从源码重新构建。
[Apple 真机分发文档](https://developer.apple.com/documentation/xcode/distributing-your-app-to-registered-devices/)

## 4. fnOS 协议要点（与 Android 端严格对齐）

1. **加密登录**：`wss://host:port/websocket?type=main` → `util.crypto.getRSAPub` 拿公钥 →
   随机 32 字符 ASCII 作 AES-256 key（随机 16 字节 IV，CBC/PKCS7）→ 业务 JSON 用 AES 加密，
   AES key 用 RSA(PKCS#1 v1.5) 加密 → 发 `{"req":"encrypted","iv":...,"rsa":...,"aes":...}` 信封。
2. **两步验证**：密码正确但开了 2FA 时返回空 token + `isBindTwofaSecret`，同一 WebSocket 上发
   `user.2fa.loginVerify`（`stay:2`、`isTrustedDevice:true`、固定 `did`）换正式 token。
3. **HTTP 鉴权**：`/p/api/v1/*` 请求带 `AccessToken` + `authx`
   （`nonce=<6位>&timestamp=<毫秒>&sign=md5(SALT + path + nonce + timestamp + md5(payload) + SECRET)`）；
   业务码 5000 自动在 RAW/ENCODED 签名模式间切换重试，401/5001 自动重登一次。
4. **自签证书**：TOFU —— 首连信任并按 host 记录叶子证书指纹，指纹变化时先清旧指纹并拒绝连接
   （下次连接重新确认），防静默降级。
5. **图片鉴权**：缩略图/原图 URL 只需 `AccessToken` 头（+Cookie），无需 authx 签名，与 Android 端 Coil 行为一致。

### 真实 NAS 实测中定位并修复的协议细节

| 现象 | 根因 | 修复 |
|---|---|---|
| 刚发消息就报「连接已断开」 | `task.resume()` 后 TLS+WS 升级是异步的，`wsOpen` 还没置位 | `wsRequest` 先等 `didOpen`（12s 超时）再发 |
| 发了握手但 NAS 永不回 | 飞牛只处理 **text frame**（opcode 0x1），`.data()` 发的 binary frame 被静默忽略 | 改用 `task.send(.string(...))` |
| 登录响应 succ 却判失败 | 服务端推的 `{"sysNotify":"tokenExpired"}` 被当成响应消费；响应未按 reqid 匹配 | 丢弃 sysNotify，`wsRequest` 按 `reqid` 精确匹配 |
| 每次 API 都重新登录（8 次握手） | `ensureSession` 没缓存返回的 session | 缓存 session，重登前关闭旧 WS |
| 智能分类详情返回空 | magic-search 的 id 被当字符串写入，`int64` 读不到 | `Json.int/int64` 兼容数字字符串 |

## 5. 与 Android 版的已知差异

- **屏保天气为空**：Android 端仓库里也没有 `MockWeatherProvider` 实现（只有文档与注释），两端都不显示天气。
- **多账号切换和设备端安装更新**：待对齐。tvOS 公共分发走 TestFlight / App Store。
- **遥控器按键映射差异**：tvOS 的 SwiftUI 只暴露方向键 / 播放暂停 / 返回三个命令，
  「确认」通过聚焦按钮触发；因此看图页把放大、收藏、信息、播放放到可聚焦工具条，
  视频/实况同时支持「播放暂停键」快捷触发。
- 设计画布按 1920×1080 逻辑尺寸（tvOS 1x），颜色/字号/焦点缩放与 Android `Tokens.kt` 一致。

## 6. 待验证

- Apple TV 真机上的 4K / HEVC 视频、实况照片、自签证书和局域网发现。
- 反代地址解析已通过 HTTP、显式端口和路径前缀测试。实际部署的认证、TLS 和视频播放需要用对应反代环境验证。
- 使用真机遥控器覆盖两步验证、快速回到原焦点、查找 300 项范围之外的旧照片、播放断网后重试，以及切换深浅外观。
- 扫码上传时模拟 NAS 中途断网，核对电视与手机的入库状态。用两个账号断开重登并切换展示相册，核对相册授权、家庭回顾、屏保预览和收藏隔离。
