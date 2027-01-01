import SwiftUI
import AVFoundation

/// 全屏看图（对标 Android `PhotoViewerScreen.kt` / `ViewerState.kt`）：
///  - 普通照片 2× 放大 + 方向键平移，全景按 0.33 步长左右巡览；
///  - 实况照片按需播放一次（静音、播完回静态）；
///  - 视频封面「确认 / 播放键」进入 AVPlayer；
///  - 5 秒幻灯片（跳过视频）、收藏、信息面板、工具条、胶片条。
struct PhotoViewer: View {

    let items: [MediaItem]
    let initialIndex: Int
    var contextTitle: String = ""
    var startSlideshow = false
    var onClose: () -> Void

    private enum Chip: Int, Hashable {
        case star, play, info, zoom, quality, close
    }

    private struct QualityRequest: Equatable {
        let index: Int
        let quality: PhotoQuality
    }

    struct VideoSession: Identifiable {
        let id = UUID()
        let items: [MediaItem]
        let index: Int
        let title: String
    }

    @ObservedObject private var favorites = FavoritesStore.shared
    @ObservedObject private var settings = AppSettings.shared
    @StateObject private var liveModel = LiveVideoModel()

    @State private var index = 0
    @State private var initialized = false
    @State private var infoExpanded = false
    @State private var chromeVisible = true
    @State private var hudVisible = true
    @State private var zoomed = false
    @State private var panX: CGFloat = 0
    @State private var panY: CGFloat = 0
    @State private var panoramaOffset: CGFloat = 0
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.nasTransport) private var transport
    @State private var slideshowPlaying = false
    @State private var pausedLiveSlide = false
    @State private var failedPhoto: QualityRequest?
    @State private var transitions = SlideshowTransitions()
    @State private var currentMotion: SlideshowMotion = .cut
    @State private var preparedSlide: (index: Int, image: UIImage)?
    @State private var pendingQuality: QualityRequest?
    @State private var qualityMessage: String?
    @State private var videoRequest: VideoSession?
    @State private var chromeNonce = 0
    @State private var hudNonce = 0
    @FocusState private var focusedChip: Chip?

    private var current: MediaItem? { items.indices.contains(index) ? items[index] : nil }
    private var running: Bool { slideshowPlaying && scenePhase == .active && videoRequest == nil }

    // 首次看图和手动翻页走相同路径。已经预加载的放映画面无需再请求一次。
    private var photoRequest: QualityRequest? {
        guard initialized, scenePhase == .active, videoRequest == nil,
              let item = current, !item.isVideo, preparedSlide?.index != index else { return nil }
        return QualityRequest(index: index, quality: settings.playback.photoQuality)
    }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if initialized { stage }
            MusicEffect(active: running)

            if hudVisible || infoExpanded {
                hud
                    .transition(.opacity)
            }
            if slideshowPlaying {
                slideshowIndicator
            }
            if chromeVisible {
                chrome
                    .transition(.opacity)
            }
            if let qualityMessage {
                Text(qualityMessage)
                    .font(.system(size: Tv.Font.body))
                    .foregroundStyle(.white)
                    .padding(Tv.Dimen.spaceM)
                    .background(.black.opacity(0.85), in: Capsule())
            }
        }
        .onAppear {
            guard !initialized else { return }
            index = min(max(0, initialIndex), max(0, items.count - 1))
            initialized = true
            slideshowPlaying = startSlideshow && !items.isEmpty
            showChrome()
        }
        .onChange(of: index) {
            pausedLiveSlide = false
            failedPhoto = nil
            pendingQuality = nil
            qualityMessage = nil
            resetTransforms()
            if !slideshowPlaying {
                preparedSlide = nil
                showChrome()
            }
        }
        .onChange(of: focusedChip) {
            if focusedChip != nil && chromeVisible && !slideshowPlaying { showChrome() }
        }
        .onChange(of: scenePhase) {
            if scenePhase != .active {
                pendingQuality = nil
                liveModel.stop()
            }
        }
        .onMoveCommand { direction in
            if slideshowPlaying {
                pausedLiveSlide = current?.isLive == true
                slideshowPlaying = false
            }
            switch direction {
            case .left: moveHorizontal(-1)
            case .right: moveHorizontal(1)
            case .up:
                if zoomed, !(current?.isPanorama ?? false) {
                    panY = max(-0.5, panY - 0.5)
                } else {
                    infoExpanded.toggle()
                    showChrome()
                }
            case .down:
                if zoomed, !(current?.isPanorama ?? false) {
                    panY = min(0.5, panY + 0.5)
                } else {
                    chromeVisible = true
                    focusedChip = .star
                }
            @unknown default: break
            }
            showChrome()
        }
        .onPlayPauseCommand(perform: playOrPause)
        .onExitCommand { onClose() }
        .onChange(of: chromeNonce) { _, token in
            Task { @MainActor in
                try? await Task.sleep(nanoseconds: 3_000_000_000)
                if chromeNonce == token, !infoExpanded { chromeVisible = false }
            }
        }
        .onChange(of: hudNonce) { _, token in
            Task { @MainActor in
                try? await Task.sleep(nanoseconds: 1_500_000_000)
                if hudNonce == token, !infoExpanded { hudVisible = false }
            }
        }
        .task(id: photoRequest) { [request = photoRequest] in
            guard let request, request == photoRequest, let item = current else { return }
            failedPhoto = nil
            let loaded = await loadPhoto(item, quality: request.quality)
            guard !Task.isCancelled, photoRequest == request else { return }
            guard let loaded else { failedPhoto = request; return }
            preparedSlide = (request.index, loaded.image)
            if loaded.usedPreview { qualityMessage = "原图暂时不可用，当前显示缩略图" }
        }
        .task(id: pendingQuality) {
            guard let pendingQuality else { return }
            await applyQuality(pendingQuality)
        }
        .task(id: qualityMessage) {
            guard qualityMessage != nil else { return }
            do { try await Task.sleep(for: .seconds(3)) } catch { return }
            qualityMessage = nil
        }
        .task(id: running) {
            guard running else { return }
            await playSlideshow()
        }
        .fullScreenCover(item: $videoRequest) { session in
            VideoPlayerView(items: session.items, initialIndex: session.index, contextTitle: session.title) {
                videoRequest = nil
            }
        }
        .onDisappear { liveModel.stop() }
    }

    // MARK: - 舞台

    private var stage: some View {
        GeometryReader { geo in
            ZStack {
                if let item = current {
                    if item.isVideo {
                        RemoteImage(url: item.thumbnailUrl, contentMode: .fit)
                            .ignoresSafeArea()
                        videoOverlay(item)
                    } else {
                        photoStage(item, geo: geo)
                            .id(slideshowPlaying ? "slide-" + item.id : "photo")
                            .transition(slideshowTransition)
                    }
                } else {
                    Text("没有可显示的照片")
                        .font(.system(size: Tv.Font.body))
                        .foregroundColor(Tv.Color.textSecondary)
                }
            }
            .frame(width: geo.size.width, height: geo.size.height)
            .clipped()
        }
        .ignoresSafeArea()
    }

    private var slideshowTransition: AnyTransition {
        guard slideshowPlaying, !reduceMotion else { return .identity }
        return currentMotion.transition
    }

    private func photoStage(_ item: MediaItem, geo: GeometryProxy) -> some View {
        let panoramic = item.isPanorama
        return ZStack {
            if panoramic && !zoomed {
                panoramaImage(item, geo: geo)
            } else {
                photoImage(contentMode: .fit)
                    .ignoresSafeArea()
                    .scaleEffect(zoomed ? 2 : 1)
                    .offset(x: panX * geo.size.width, y: panY * geo.size.height)
            }
            if item.isLive && !item.liveUrl.isEmpty {
                PlayerLayerView(player: liveModel.player)
                    .opacity(liveModel.playing ? 1 : 0)
                    .allowsHitTesting(false)
            }
            if zoomed && !panoramic {
                VStack {
                    HStack {
                        Spacer()
                        VStack(alignment: .trailing, spacing: 2) {
                            Text("2× 放大")
                                .font(.system(size: Tv.Font.caption, weight: .semibold))
                            Text("方向键平移 · 确认退出放大")
                                .font(.system(size: Tv.Font.tiny))
                        }
                        .foregroundColor(.white.opacity(0.9))
                        .padding(Tv.Dimen.spaceM)
                        .background(Capsule().fill(.black.opacity(0.55)))
                    }
                    Spacer()
                }
            }
        }
    }

    private func panoramaImage(_ item: MediaItem, geo: GeometryProxy) -> some View {
        let aspect = item.pixelSize.map { CGFloat($0.0) / CGFloat($0.1) } ?? 2
        let imageWidth = geo.size.height * aspect
        let travel = max(0, imageWidth - geo.size.width)
        return photoImage(contentMode: .fill)
            .frame(width: imageWidth, height: geo.size.height)
            .offset(x: -travel * panoramaOffset)
    }

    @ViewBuilder
    private func photoImage(contentMode: ContentMode) -> some View {
        if let preparedSlide, preparedSlide.index == index {
            Image(uiImage: preparedSlide.image)
                .resizable()
                .aspectRatio(contentMode: contentMode)
        } else if failedPhoto?.index == index {
            Text("照片暂时无法读取，可按 ↓ 切换画质或左右翻页")
                .font(.system(size: Tv.Font.body))
                .foregroundStyle(Tv.Color.textSecondary)
        } else {
            ProgressView().tint(Tv.Color.accent)
        }
    }

    private func videoOverlay(_ item: MediaItem) -> some View {
        Button {
            openVideo()
        } label: {
            VStack(spacing: Tv.Dimen.spaceM) {
                Image(systemName: "play.fill")
                    .font(.system(size: 56))
                Text("按「确认」键播放视频")
                    .font(.system(size: Tv.Font.body, weight: .medium))
                if item.durationMs > 0 {
                    Text(Self.formatDuration(item.durationMs))
                        .font(.system(size: Tv.Font.caption))
                }
            }
            .foregroundColor(.white)
            .frame(width: 112 * 2.2, height: 112 * 2.2)
            .background(Circle().fill(.black.opacity(0.55)))
        }
        .buttonStyle(.plain)
        .focused($focusedChip, equals: .play)
    }

    // MARK: - 信息 HUD

    private var hud: some View {
        VStack {
            HStack {
                if let item = current {
                    VStack(alignment: .leading, spacing: Tv.Dimen.spaceXs) {
                        Text(item.title.isEmpty ? "未命名的照片" : item.title)
                            .font(.system(size: Tv.Font.cardTitle, weight: .medium))
                            .foregroundColor(Tv.Color.textPrimary)
                            .lineLimit(1)
                        HStack {
                            Text(Self.dateText(item.dateTaken))
                                .font(.system(size: Tv.Font.caption))
                                .foregroundColor(Tv.Color.textSecondary)
                            Spacer()
                            Text("\(index + 1) / \(items.count)")
                                .font(.system(size: Tv.Font.caption))
                                .foregroundColor(Tv.Color.textSecondary)
                        }
                        if infoExpanded {
                            Divider().background(Tv.Color.divider)
                            if !contextTitle.isEmpty { meta("相册", contextTitle) }
                            meta("尺寸", item.resolution.isEmpty ? "—" : item.resolution)
                            meta("文件", Self.fileLine(item))
                            badges(item)
                        }
                    }
                    .padding(.horizontal, Tv.Dimen.spaceM)
                    .padding(.vertical, Tv.Dimen.spaceS)
                    .frame(maxWidth: 420, alignment: .leading)
                    .background(
                        RoundedRectangle(cornerRadius: Tv.Dimen.radiusM)
                            .fill(.black.opacity(0.58))
                            .background(
                                LinearGradient(colors: [.black.opacity(0.58), .clear], startPoint: .top, endPoint: .bottom),
                            ),
                    )
                }
                Spacer()
            }
            .padding(.leading, Tv.Dimen.screenPadding)
            .padding(.top, Tv.Dimen.spaceL)
            Spacer()
        }
    }

    private func meta(_ label: String, _ value: String) -> some View {
        HStack(alignment: .top) {
            Text("\(label)：")
                .font(.system(size: Tv.Font.tiny))
                .foregroundColor(Tv.Color.textTertiary)
            Text(value)
                .font(.system(size: Tv.Font.tiny))
                .foregroundColor(Tv.Color.textSecondary)
                .lineLimit(1)
            Spacer()
        }
    }

    private func badges(_ item: MediaItem) -> some View {
        HStack(spacing: Tv.Dimen.spaceM) {
            if item.isLive { badge("LIVE · 实况", Tv.Color.accent) }
            if item.isPanorama { badge("全景 · 左右键平移", Tv.Color.accentAlt) }
            if Self.rawExtensions.contains(item.ext.uppercased()) { badge("RAW · 高清预览", Tv.Color.danger) }
        }
        .padding(.top, 2)
    }

    private func badge(_ text: String, _ color: Color) -> some View {
        HStack(spacing: 6) {
            Circle().fill(color).frame(width: 6, height: 6)
            Text(text)
                .font(.system(size: Tv.Font.tiny))
                .foregroundColor(.white.opacity(0.88))
        }
    }

    private var slideshowIndicator: some View {
        VStack {
            HStack {
                Spacer()
                HStack(spacing: Tv.Dimen.spaceS) {
                    Image(systemName: "pause.fill")
                    Text("幻灯片播放中 · 按方向键暂停")
                        .font(.system(size: Tv.Font.caption))
                }
                .foregroundColor(Tv.Color.textSecondary)
                .padding(Tv.Dimen.spaceM)
                .background(Capsule().fill(.black.opacity(0.55)))
            }
            .padding(.trailing, Tv.Dimen.screenPadding)
            .padding(.top, Tv.Dimen.spaceL)
            Spacer()
            if let item = current, item.isLive, liveModel.playing {
                Text("实况播放中 · 播完自动回到静态")
                    .font(.system(size: Tv.Font.caption))
                    .foregroundColor(Tv.Color.accent)
                    .padding(Tv.Dimen.spaceM)
            }
        }
    }

    // MARK: - 底部浮层（工具条 + 胶片条）

    private var chrome: some View {
        VStack {
            Spacer()
            VStack(spacing: Tv.Dimen.spaceXs) {
                HStack(spacing: Tv.Dimen.spaceS) {
                    chip(.star, system: starred ? "star.fill" : "star", title: starred ? "已收藏" : "收藏") {
                        if let item = current { favorites.toggle(item.id) }
                    }
                    chip(.play, system: itemIcon, title: itemPlayTitle, action: playOrPause)
                    chip(.info, system: "info.circle", title: "信息") {
                        infoExpanded.toggle(); showChrome()
                    }
                    chip(.zoom, system: "arrow.up.left.and.arrow.down.right", title: zoomed ? "适应屏幕" : "放大") {
                        zoomed.toggle(); resetPan(); showChrome()
                    }
                    if current?.type == .photo {
                        chip(.quality, system: "photo", title: qualityTitle) { changeQuality() }
                    }
                    chip(.close, system: "xmark", title: "关闭") { onClose() }
                }
                .padding(.horizontal, Tv.Dimen.screenPadding)

                filmStrip
                    .frame(height: 80)
            }
            .padding(.top, Tv.Dimen.spaceL)
            .padding(.bottom, Tv.Dimen.spaceM)
            .background(
                LinearGradient(
                    colors: [.clear, .black.opacity(0.55), .black.opacity(0.88), Tv.Color.bg],
                    startPoint: .top, endPoint: .bottom,
                )
                .ignoresSafeArea(),
            )
        }
    }

    private func chip(_ tag: Chip, system: String, title: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 8) {
                Image(systemName: system)
                    .font(.system(size: 22))
                Text(title)
                    .font(.system(size: Tv.Font.caption, weight: .medium))
                    .lineLimit(1)
            }
            .padding(.horizontal, Tv.Dimen.spaceM)
            .frame(height: 44)
            .background(Capsule().fill(focusedChip == tag ? Tv.Color.accentDim : Tv.Color.surface))
            .foregroundColor(focusedChip == tag ? Tv.Color.accent : Tv.Color.textPrimary)
        }
        .buttonStyle(.plain)
        .focused($focusedChip, equals: tag)
        .scaleEffect(focusedChip == tag ? Tv.Dimen.focusScale : 1)
        .overlay(Capsule().strokeBorder(focusedChip == tag ? .white : .clear, lineWidth: 3))
        .shadow(color: focusedChip == tag ? Tv.Color.focusGlow : .clear, radius: Tv.Dimen.spaceM)
    }

    private var filmStrip: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            // 大相册只创建可见缩略图，避免打开原图时同时解码整本相册。
            LazyHStack(spacing: Tv.Dimen.spaceS) {
                ForEach(items.indices, id: \.self) { i in
                    let item = items[i]
                    Button {
                        slideshowPlaying = false
                        index = i
                        infoExpanded = false
                    } label: {
                        ZStack(alignment: .bottomLeading) {
                            RemoteImage(url: item.thumbnailUrl)
                                .frame(width: 112, height: 64)
                                .clipShape(RoundedRectangle(cornerRadius: 8))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 8)
                                        .strokeBorder(i == index ? Tv.Color.accent : .clear, lineWidth: 3),
                                )
                            if item.isVideo {
                                Image(systemName: "play.fill")
                                    .font(.system(size: 26))
                                    .foregroundColor(.white)
                            }
                            if i == index {
                                Text("\(i + 1)")
                                    .font(.system(size: Tv.Font.tiny))
                                    .foregroundColor(.white)
                                    .padding(2)
                            }
                            if favorites.isFavorite(item.id) {
                                Image(systemName: "star.fill")
                                    .font(.system(size: 14))
                                    .foregroundColor(Tv.Color.danger)
                                    .padding(2)
                                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                            }
                        }
                        .opacity(i == index ? 1 : 0.62)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, Tv.Dimen.screenPadding)
        }
    }

    private var starred: Bool {
        guard let item = current else { return false }
        return item.starred || favorites.isFavorite(item.id)
    }

    private var itemIcon: String { slideshowPlaying ? "pause.fill" : "play.fill" }

    private var itemPlayTitle: String {
        if slideshowPlaying { return "暂停" }
        if pausedLiveSlide { return "继续放映" }
        guard let item = current else { return "播放照片" }
        if item.isVideo { return "播放视频" }
        return item.isLive && !item.liveUrl.isEmpty ? "播放实况" : "播放照片"
    }

    // MARK: - 动作

    /// 方向键之外的播放键和工具栏共用同一动作。放映切到实况照片时仍能暂停、继续。
    private func playOrPause() {
        guard let item = current else { return }
        if slideshowPlaying || pausedLiveSlide {
            pausedLiveSlide = slideshowPlaying && item.isLive
            toggleSlideshow()
        } else if item.isVideo {
            openVideo()
        } else if item.isLive && !item.liveUrl.isEmpty {
            liveModel.playOnce(item.liveUrl, transport: transport)
            showChrome()
        } else {
            toggleSlideshow()
        }
    }

    /// 缩略图模式不请求原图。只有打开照片、翻页或放映时允许临时降级，不改偏好。
    private func loadPhoto(_ item: MediaItem, quality: PhotoQuality) async -> (image: UIImage, usedPreview: Bool)? {
        if let image = await MediaImageLoader.image(at: quality.url(for: item), transport: transport) {
            return (image, false)
        }
        guard !Task.isCancelled, quality == .original, item.thumbnailUrl != item.url,
              let preview = await MediaImageLoader.image(at: item.thumbnailUrl, transport: transport) else { return nil }
        return (preview, true)
    }

    private var qualityTitle: String {
        if let pendingQuality { return "读取\(pendingQuality.quality.title)中" }
        return "画质 · \(settings.playback.photoQuality.title)"
    }

    private func changeQuality() {
        guard let item = current, item.type == .photo else { return }
        slideshowPlaying = false
        qualityMessage = nil
        showChrome()
        if pendingQuality != nil {
            pendingQuality = nil
            return
        }
        let next = settings.playback.photoQuality.next
        if item.url == item.thumbnailUrl {
            settings.playback.photoQuality = next
            qualityMessage = "这张照片只有一种画质，后续优先使用\(next.title)"
            return
        }
        pendingQuality = QualityRequest(index: index, quality: next)
    }

    /// 新图解码成功后再替换画面和偏好。翻页或取消后不能把旧请求的结果贴到下一张。
    private func applyQuality(_ request: QualityRequest) async {
        guard let item = current, request.index == index else { return }
        let image = await MediaImageLoader.image(at: request.quality.url(for: item), transport: transport)
        guard !Task.isCancelled, index == request.index, pendingQuality == request else { return }
        pendingQuality = nil
        if let image {
            preparedSlide = (index, image)
            settings.playback.photoQuality = request.quality
        } else {
            qualityMessage = "暂时无法读取\(request.quality.title)，已保留当前画质"
        }
        showChrome()
    }

    private func moveHorizontal(_ delta: Int) {
        guard let item = current else { return }
        if zoomed && !item.isPanorama {
            panX = min(0.5, max(-0.5, panX + CGFloat(delta) * 0.5))
            return
        }
        if item.isPanorama && !zoomed {
            let next = min(1, max(0, panoramaOffset + CGFloat(delta) * 0.33))
            if next != panoramaOffset {
                panoramaOffset = next
                return
            }
        }
        let next = index + delta
        if next < 0 { index = max(0, items.count - 1) }
        else if next >= items.count { index = 0 }
        else { index = next }
    }

    private func resetTransforms() {
        zoomed = false
        panX = 0
        panY = 0
        panoramaOffset = 0
        infoExpanded = false
        liveModel.stop()
    }

    private func resetPan() {
        panX = 0
        panY = 0
    }

    private func showChrome() {
        chromeVisible = true
        hudVisible = true
        chromeNonce += 1
        hudNonce += 1
    }

    private func toggleSlideshow() {
        guard items.contains(where: { !$0.isVideo }) else { return }
        pendingQuality = nil
        qualityMessage = nil
        slideshowPlaying.toggle()
        chromeVisible = true
        showChrome()
    }

    private func playSlideshow() async {
        let photos = items.indices.filter { !items[$0].isVideo }
        guard !photos.isEmpty else { return }
        var candidate = photos.firstIndex { $0 > index } ?? photos.startIndex
        while !Task.isCancelled, running {
            let target = photos[candidate]
            if photos.count == 1, target == index { return }
            let item = items[target]
            async let interval: Void = Task.sleep(for: .seconds(settings.playback.photoIntervalSec))
            let decoded = await loadPhoto(item, quality: settings.playback.photoQuality)
            guard (try? await interval) != nil, !Task.isCancelled, running else { return }
            if let decoded, target != index {
                let next = reduceMotion ? SlideshowMotion.cut : transitions.next(for: settings.playback.photoMotion)
                withAnimation(next.animation) {
                    currentMotion = next
                    preparedSlide = (target, decoded.image)
                    index = target
                }
            }
            candidate = photos.indices.contains(candidate + 1) ? candidate + 1 : photos.startIndex
        }
    }

    private func openVideo() {
        guard let current else { return }
        slideshowPlaying = false
        pendingQuality = nil
        let videos = items.filter(\.isVideo)
        guard let start = videos.firstIndex(where: { $0.id == current.id }) else { return }
        videoRequest = VideoSession(items: videos, index: start, title: contextTitle)
    }

    // MARK: - 格式化

    private static let rawExtensions: Set<String> = [
        "CR2", "CR3", "NEF", "ARW", "DNG", "RAF", "ORF", "RW2", "PEF", "SRW", "3FR", "ERF", "KDC", "MOS", "MRW", "X3F",
    ]

    private static func fileLine(_ item: MediaItem) -> String {
        let size = item.sizeBytes > 0
            ? ByteCountFormatter.string(fromByteCount: item.sizeBytes, countStyle: .file)
            : "—"
        let duration = item.isVideo && item.durationMs > 0 ? formatDuration(item.durationMs) : ""
        return [size, item.ext.uppercased(), duration].filter { !$0.isEmpty }.joined(separator: " · ")
    }

    private static func formatDuration(_ ms: Int64) -> String {
        let total = Int(max(0, ms) / 1000)
        return String(format: "%d:%02d", total / 60, total % 60)
    }

    private static func dateText(_ date: Date?) -> String {
        guard let date else { return "" }
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "zh_CN")
        formatter.dateFormat = "yyyy年M月d日"
        return formatter.string(from: date)
    }
}

// MARK: - 实况照片动态片段（静音、播一次）

final class LiveVideoModel: ObservableObject {

    @Published var playing = false
    let player = AVPlayer()

    private var endObserver: NSObjectProtocol?
    private var preparedUrl = ""
    private var currentItem: AVPlayerItem?

    func playOnce(_ urlString: String, transport: FnOsTransport?) {
        guard let transport, let token = transport.token,
              let url = URL(string: urlString), !urlString.isEmpty else { return }
        if preparedUrl != urlString || currentItem == nil {
            tearDownItem()
            preparedUrl = urlString
            var options: [String: Any] = ["AVURLAssetHTTPHeaderFieldsKey": ["AccessToken": token]]
            let cookies = transport.cookies(for: url)
            if !cookies.isEmpty {
                options["AVURLAssetHTTPCookiesKey"] = cookies
            }
            let asset = AVURLAsset(url: url, options: options)
            let item = AVPlayerItem(asset: asset)
            currentItem = item
            player.replaceCurrentItem(with: item)
            endObserver = NotificationCenter.default.addObserver(
                forName: .AVPlayerItemDidPlayToEndTime,
                object: item,
                queue: .main,
            ) { [weak self] _ in
                self?.playing = false
            }
        }
        player.isMuted = true
        player.seek(to: .zero)
        player.play()
        playing = true
    }

    func stop() {
        player.pause()
        playing = false
        tearDownItem()
        preparedUrl = ""
    }

    private func tearDownItem() {
        if let endObserver {
            NotificationCenter.default.removeObserver(endObserver)
            self.endObserver = nil
        }
        currentItem = nil
        player.replaceCurrentItem(with: nil)
    }
}
