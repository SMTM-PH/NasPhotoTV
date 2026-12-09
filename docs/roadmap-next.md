# NasPhotoTV 下一阶段路线图

以 Android TV 和 tvOS 的 1.2.15 代码为基线。下一阶段先解决家庭用户用遥控器连接、找图和播放时的卡点，再推出可一键播放的「家庭回顾」。Android TV 优先补齐检索入口，tvOS 同步改善已有检索与核心流程，发布节奏按各端真机验收结果安排。

## 里程碑

周次从开工起算，按六周规划。排期以 Android TV、Apple TV 真机和可控制网络状态的飞牛 NAS 可用为前提。

| 阶段 | 交付内容 | 完成条件 |
| --- | --- | --- |
| 第 1–2 周 · P0 核心流程 | 建立真机基线，修整首次连接、错误恢复、遥控器返回和双主题的焦点反馈 | 双端完成真实 NAS 冒烟。断网恢复后可原地重试，返回时找得到原来的卡片，账号切换或重登后仅显示当前账号内容 |
| 第 3–4 周 · P1 快速找图 | Android 新增图库搜索，tvOS 补齐结果状态。两端提供年份、照片／视频筛选 | 双端都能找到一张排在最近 300 项之外的已知旧照片，打开后返回时恢复查询、位置和焦点 |
| 第 5–6 周 · P2 家庭回顾 | 在回忆页加入按授权相册生成的往年回顾，复用现有照片放映 | 选过展示相册即可从回忆卡片一键放映。撤销授权或切换账号立即移除对应回顾与预览 |

## 用户体验

1. **首次连接和重连。** 走查自动发现、手动地址、访问码、特殊字符密码和两步验证。让需要用户操作的提示落在当前步骤，返回输入法后恢复原输入位置。已有系统输入法入口、自绘键盘和动态码流程优先做电视兼容回归。 [Android 输入层](../app/src/main/java/com/nasphoto/tv/ui/settings/TextEntryOverlay.kt) · [特殊字符反馈](https://github.com/SMTM-PH/NasPhotoTV/issues/3) · [两步验证实测反馈](https://github.com/SMTM-PH/NasPhotoTV/issues/5#issuecomment-6770685872)
2. **失败后留在原页。** 优先覆盖图库、相册详情、人物、地点和播放器。区分正在加载、确实为空和读取失败。为可恢复错误提供原地「重试」，播放器同时提供方向键可达的「下一条」和「返回」。同一账号保留已加载内容和焦点。焦点项已移除时，落到同组最近的可选项。当前 Android 部分页面要求去设置刷新，tvOS 相册加载失败可能显示为空。 [Android 媒体库加载](../app/src/main/java/com/nasphoto/tv/ui/NasPhotoTvApp.kt) · [tvOS 媒体库](../apple/NasPhotoTV/UI/HomeView.swift)
3. **说清展示范围。** Android 的授权说明仍写着「首页回忆和屏保」，但当前首页由飞牛智能分类提供内容。P0 先让设置文字准确说明哪些画面使用展示相册，P2 上线时再明确家庭回顾的授权范围。 [当前首页数据](../app/src/main/java/com/nasphoto/tv/ui/library/HomeCollections.kt#L41) · [展示相册说明](../app/src/main/java/com/nasphoto/tv/ui/settings/SettingsDisplayAlbumsPanel.kt#L105)

## 外观 UI

| 页面 | 改动 | 验收 |
| --- | --- | --- |
| 回忆与图库 | 用区块标题区分「家庭回顾」与飞牛智能分类。图库页头放置「查找」入口，筛选后的媒体沿用现有网格 | 进页面能找到首个操作，网格首尾、长中文名称和竖图封面均完整显示 |
| 相册与播放 | 突出相册页头的放映入口。照片与视频共用一致的工具标签和返回行为，播放报错时焦点进入可操作按钮 | 从卡片进入和退出看图、播放后回到原位置，亮图和暗图上的按钮均可辨认 |
| 设置与状态 | 在当前操作旁显示连接、授权、上传状态及对应动作。用文字、轮廓和图标一起表示状态，支持系统输入法返回和读屏焦点核对 | 使用方向、确认、返回键走完主流程，错误提示与空态可区分，重要状态无需依赖颜色辨认 |

复用「影院黑」「画廊白」和跟随系统的现有 token。浏览界面按外观切换，看图、播放器、艺术画册和屏保使用固定暗场。以 1920×1080 为基准，用双主题核对焦点放大、描边和光晕是否裁切，并补查 4K 输出和约三米观看距离下的字号与对比度。 [双主题设计规范](appearance/README.md) · [现有设计验收的覆盖范围](design-refinement-20261105/qa/verification.md#未验收范围)

## 功能完善

- **大图库。** 用万张级真实图库记录首张可浏览时间、完整年份可用时间、峰值内存和连续翻片情况。Android 已先取 48 项再补齐时间线，根据测量决定是否拆为按年渐进加载。 [Android 分阶段加载](../app/src/main/java/com/nasphoto/tv/ui/NasPhotoTvApp.kt#L224)
- **视频与实况。** 覆盖竖屏、4K/HEVC、实况和格式失败，记录真机解码能力及对应提示。 [tvOS 待验证范围](../apple/README.md#6-待验证)
- **手机传图。** 明确已接收、已入库和入库待核对等状态的下一步。模拟网络中断，确认再次提交前能核对入库结果。 [Android 传图](../app/src/main/java/com/nasphoto/tv/ui/transfer/PhonePhotoScreen.kt) · [tvOS 传图](../apple/NasPhotoTV/UI/PhonePhotoPanel.swift)

## 新功能

**快速找图。** 默认提供年份与媒体类型筛选，可用遥控器直接操作。关键词支持文件名、日期和格式，沿用已有媒体网格与看图入口。两端现有检索只过滤已加载缓存，缓存为空时查询最近 300 项。首版检索覆盖当前账号已完成加载的时间线，部分加载时标明覆盖范围，区分加载中、查询失败和无匹配。快速修改查询时，仅更新当前查询对应的结果。用不同年份、中文文件名和照片／视频混合样本验证。 [Android 检索实现](../app/src/main/java/com/nasphoto/tv/data/FnOsMediaRepository.kt#L164) · [tvOS 检索实现](../apple/NasPhotoTV/Data/FnOsRepository.swift#L803) · [用户找图需求](https://github.com/SMTM-PH/NasPhotoTV/issues/2)

**家庭回顾。** 用户在「客厅展示相册」明确选择来源，回忆页据此生成「往年今日」与「往年这个月」卡片，优先展示当天回顾，相同照片去重。确认即可放映，返回后焦点回到该卡片。沿用各端已保存的放映设置。无授权、授权相册为空或失效时显示选择提示，屏保继续按自身的授权范围与入口规则工作。当前首页展示飞牛智能分类，Android 已有可复用的按日期分组逻辑。 [Android 回忆首页数据](../app/src/main/java/com/nasphoto/tv/ui/library/HomeCollections.kt#L41) · [往年回顾分组](../app/src/main/java/com/nasphoto/tv/ui/library/LibraryData.kt#L177) · [tvOS 展示相册设置](../apple/NasPhotoTV/UI/HomeView.swift#L861)

2026-12-09 更新。Android 的回顾入口改为「哪年今日」，查询当前账号的完整图库，按年份汇集周年前后各 7 天的照片；无匹配时隐藏入口。tvOS 继续使用上文的展示相册范围。

## 发布验收

- **设备与网络。** Android TV 至少覆盖一台低配置真机，并覆盖 API 24 和当前测试系统版本。tvOS 至少覆盖一台 Apple TV 真机和 Siri Remote。使用真实 NAS 走查局域网、自签证书、带子路径的反代、断网与恢复。为两端分别记录设备、系统、网络条件和结果。 [Android 兼容范围](../README.md) · [tvOS 真机分发](../apple/README.md#release-与真机分发)
- **交互与隐私。** 覆盖连接 → 找图 → 播放 → 原位返回 → 进入与退出屏保。Android 首次按键只退出屏保。tvOS 按屏保画面的实际按键映射验收退出。Android 切账号、tvOS 断开后用另一账号登录，核对缩略图、收藏、查询状态、传图预览和展示授权。
- **体验指标。** 开工时在同一设备、账号和网络记录 1.2.15 基线。建议用 10 个预设找图任务验收，目标至少 9 个在 30 秒内用遥控器找到并打开。首屏可操作时间和峰值内存与基线对比，重点记录万张图库及连续翻看 100 张照片的结果。
- **交付节奏。** 先更新验收清单里的原型期用例。Android 按仓库约定串行运行 `./gradlew :app:compileDebugKotlin`，tvOS 编译成功后验证真机与签名。P0 可独立发布。P1、P2 分别在核心路径通过后进入内测。 [现有验收清单](acceptance.md) · [构建约定](../AGENTS.md#5-构建与验证)

后续候选按需求和验证成本排序。tvOS 每相册放映设置、视频断点续播可以独立评估。飞牛扫码登录与转码先核对可用接口、设备覆盖和权限要求。个性化整理沿用本机与飞牛 NAS 能力。 [扫码登录讨论](https://github.com/SMTM-PH/NasPhotoTV/issues/5#issuecomment-6769949737) · [本地处理方向](https://github.com/SMTM-PH/NasPhotoTV/issues/2#issuecomment-6935607713)
