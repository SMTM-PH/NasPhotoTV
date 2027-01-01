import Foundation
import Combine
import AVFoundation
#if os(tvOS)
import SwiftUI
import UIKit

/// 方向键由单个遥控器焦点处理，隐藏进度条后仍可暂停和调节。
struct VideoPlayerView: View {
    let items: [MediaItem]
    let contextTitle: String
    let onClose: () -> Void

    @StateObject private var model = VideoPlayerModel()
    @ObservedObject private var settings = AppSettings.shared
    @AppStorage("showProgressOnStart") private var showProgressOnStart = true
    @Environment(\.nasTransport) private var transport
    @Environment(\.scenePhase) private var scenePhase
    @FocusState private var errorFocus: ErrorAction?

    private enum ErrorAction: Hashable { case retry, next, close }

    @State private var index: Int
    @State private var controlsVisible = false
    @State private var rotation: VideoRotation = .upright
    @State private var controlsNonce = 0
    @State private var panel: Panel?

    init(items: [MediaItem], initialIndex: Int, contextTitle: String = "", onClose: @escaping () -> Void) {
        self.items = items
        self.contextTitle = contextTitle
        self.onClose = onClose
        _index = State(initialValue: min(max(0, initialIndex), max(0, items.count - 1)))
    }

    private var current: MediaItem? { items.indices.contains(index) ? items[index] : nil }

    private var isPortrait: Bool {
        // AVPlayer 已应用轨道的 preferredTransform，优先用其呈现尺寸。
        let presented = model.outputSize
        let size = presented.width > 0 && presented.height > 0
            ? presented
            : current?.pixelSize.map { CGSize(width: $0.0, height: $0.1) } ?? .zero
        return rotation.swapsAxes ? size.width > size.height : size.height > size.width
    }

    private var videoSurface: some View {
        GeometryReader { geometry in
            let width = geometry.size.width
            let height = geometry.size.height
            PlayerLayerView(player: model.player, gravity: videoGravity)
                .id(ObjectIdentifier(model.player))
                .frame(width: rotation.swapsAxes ? height : width,
                       height: rotation.swapsAxes ? width : height)
                .rotationEffect(.degrees(Double(rotation.rawValue)))
                .position(x: width / 2, y: height / 2)
        }
        .ignoresSafeArea()
        .clipped()
    }

    private var videoGravity: AVLayerVideoGravity {
        isPortrait && settings.playback.videoFit == .fill ? .resizeAspectFill : .resizeAspect
    }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if isPortrait, settings.playback.videoFit == .automatic,
               let cover = current?.thumbnailUrl, !cover.isEmpty {
                GeometryReader { geometry in
                    RemoteImage(url: cover, contentMode: .fill)
                        .frame(width: geometry.size.width, height: geometry.size.height)
                        .clipped()
                        .overlay(.black.opacity(0.72))
                }
                .ignoresSafeArea()
            }
            videoSurface

            if model.buffering { ProgressView().tint(Tv.Color.accent).scaleEffect(2) }

            if let error = model.error {
                errorView(error)
            } else {
                Button(action: confirm) {
                    ZStack {
                        Color.clear.contentShape(Rectangle())
                        if let panel { adjustments(panel) }
                        else if controlsVisible { controls }
                    }
                }
                .buttonStyle(TvRemoteButtonStyle())
                .focusEffectDisabled()
                .accessibilityLabel(remoteLabel)
                .onMoveCommand(perform: move)
                .onPlayPauseCommand {
                    model.togglePlayPause()
                    if panel != nil { closePanel(apply: false) }
                    else { showControls() }
                }
            }
        }
        .preferredColorScheme(.dark)
        .onAppear {
            model.setForeground(scenePhase == .active)
            model.onEnded = handleEnded
            loadCurrent()
        }
        .onChange(of: scenePhase) { _, phase in
            model.setForeground(phase == .active)
        }
        .onChange(of: model.error) { _, error in
            if error != nil { panel = nil }
        }
        .onChange(of: model.buffering) { _, buffering in
            if !buffering, controlsVisible { controlsNonce += 1 }
        }
        .onExitCommand {
            if panel != nil { closePanel(apply: false) }
            else { onClose() }
        }
        .task(id: controlsNonce) {
            guard controlsVisible, panel == nil, !model.buffering, model.wantsPlay else { return }
            do { try await Task.sleep(for: .milliseconds(3200)) } catch { return }
            if panel == nil, model.wantsPlay { controlsVisible = false }
        }
        .onDisappear { model.stop() }
    }

    // MARK: - 控制条

    private var controls: some View {
        VStack {
            HStack(alignment: .firstTextBaseline) {
                VStack(alignment: .leading, spacing: Tv.Dimen.spaceXs) {
                    Text(current?.title ?? "")
                        .font(.system(size: Tv.Font.section, weight: .semibold))
                        .foregroundColor(Tv.Color.textPrimary)
                        .lineLimit(1)
                    if !contextTitle.isEmpty {
                        Text(contextTitle)
                            .font(.system(size: Tv.Font.body))
                            .foregroundColor(Tv.Color.textSecondary)
                            .lineLimit(1)
                    }
                }
                Spacer()
                Text("\(index + 1) / \(items.count)")
                    .font(.system(size: Tv.Font.body))
                    .foregroundColor(Tv.Color.textSecondary)
            }
            .padding(.horizontal, Tv.Dimen.screenPadding)
            .padding(.top, Tv.Dimen.spaceL)
            .background(
                LinearGradient(colors: [.black.opacity(0.75), .clear], startPoint: .top, endPoint: .bottom)
                    .ignoresSafeArea()
            )
            Spacer()
            VStack(spacing: Tv.Dimen.spaceM) {
                progressTrack
                HStack(spacing: Tv.Dimen.spaceM) {
                    Image(systemName: model.wantsPlay ? "pause.fill" : "play.fill")
                    Text("\(formatTime(model.positionMs)) / \(formatTime(model.durationMs))").monospacedDigit()
                    Text(speedLabel(model.speed))
                    if let size = VideoResolution(model.outputSize) { Text(size.label) }
                    Spacer()
                    Text("确认 播放或暂停    ←→ 10 秒    ↓ 播放调节    ↑ 显示或隐藏")
                }
                .font(.system(size: Tv.Font.cardTitle))
                .foregroundStyle(Tv.Color.textPrimary)
            }
            .padding(.horizontal, Tv.Dimen.screenPadding)
            .padding(.bottom, Tv.Dimen.spaceL)
            .background(
                LinearGradient(colors: [.clear, .black.opacity(0.85)], startPoint: .top, endPoint: .bottom)
                    .ignoresSafeArea()
            )
        }
    }

    private var progressTrack: some View {
        let fraction: CGFloat = model.durationMs > 0
            ? CGFloat(model.positionMs) / CGFloat(model.durationMs)
            : 0
        return GeometryReader { geo in
            ZStack(alignment: .leading) {
                Capsule().fill(Tv.Color.divider)
                Capsule().fill(Tv.Color.accent)
                    .frame(width: geo.size.width * min(max(fraction, 0), 1))
            }
        }
        .frame(height: Tv.Dimen.spaceXs)
    }

    private func errorView(_ message: String) -> some View {
        VStack(spacing: Tv.Dimen.spaceL) {
            Text("这个视频无法播放")
                .font(.system(size: Tv.Font.section, weight: .semibold))
                .foregroundColor(Tv.Color.textPrimary)
            Text(message)
                .font(.system(size: Tv.Font.body))
                .foregroundColor(Tv.Color.textSecondary)
                .multilineTextAlignment(.center)
            HStack(spacing: Tv.Dimen.spaceM) {
                errorButton("重试", action: .retry, perform: { loadCurrent(resume: model.wantsPlay) })
                if index < items.count - 1 {
                    errorButton("下一条", action: .next) { switchVideo(index + 1, resume: true) }
                }
                errorButton("返回", action: .close, perform: onClose)
            }
        }
        .padding(.horizontal, Tv.Dimen.screenPadding)
        .defaultFocus($errorFocus, .retry)
    }

    private func errorButton(_ title: String, action: ErrorAction, perform: @escaping () -> Void) -> some View {
        Button(action: perform) {
            Text(title)
                .font(.system(size: Tv.Font.body, weight: .semibold))
                .padding(Tv.Dimen.spaceM)
                .background(Tv.Color.surface, in: RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
        }
        .buttonStyle(TvRemoteButtonStyle())
        .focused($errorFocus, equals: action)
        .tvFocus(errorFocus == action)
    }

    // MARK: - 调节面板

    private struct Panel {
        enum Row: String, CaseIterable {
            case position = "播放进度"
            case speed = "播放倍速"
            case quality = "清晰度"
            case fit = "竖屏画面"
            case rotation = "画面旋转"
            case video = "切换视频"
        }
        var row: Row = .position
        var draft: VideoDraft
        var fit: VideoFit
        var rotation: VideoRotation
        var index: Int
    }

    private var rows: [Panel.Row] {
        Panel.Row.allCases.filter { $0 != .video || items.count > 1 }
    }

    private var remoteLabel: String {
        if let panel { return "\(panel.row.rawValue)，\(value(for: panel.row, panel))，左右调整，确认应用" }
        return model.wantsPlay ? "暂停，向下调节播放" : "播放，向下调节播放"
    }

    private func adjustments(_ panel: Panel) -> some View {
        VStack(spacing: Tv.Dimen.spaceM) {
            ForEach(rows, id: \.self) { row in
                let active = panel.row == row
                HStack(spacing: Tv.Dimen.spaceM) {
                    Text(row.rawValue)
                    Spacer()
                    let value = value(for: row, panel)
                    Text(active ? "‹   \(value)   ›" : value)
                        .foregroundStyle(active ? Tv.Color.accent : Tv.Color.textSecondary)
                        .lineLimit(1)
                        .monospacedDigit()
                }
                .font(.system(size: Tv.Font.cardTitle, weight: active ? .semibold : .regular))
                .foregroundStyle(Tv.Color.textPrimary)
                .padding(.vertical, Tv.Dimen.spaceM)
                .padding(.horizontal, Tv.Dimen.spaceL)
                .background(active ? Tv.Color.surfaceHigh : Tv.Color.surface,
                            in: RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
                .tvFocus(active)
            }
            if panel.index != index {
                Text("换片后从头播放，清晰度和旋转恢复默认")
                    .foregroundStyle(Tv.Color.accent)
            } else if panel.row == .quality, model.adaptive, model.resolutions.count > 1 {
                Text("自适应视频按所选上限自动调整实际清晰度")
                    .foregroundStyle(Tv.Color.accent)
            }
            Text("↑↓ 选择     ←→ 调节     确认 应用     返回 取消")
                .foregroundStyle(Tv.Color.textSecondary)
        }
        .font(.system(size: Tv.Font.body))
        .padding(Tv.Dimen.spaceXl)
        .frame(maxWidth: Tv.Dimen.screenPadding * 14)
        .background(Tv.Color.cinemaPanel, in: RoundedRectangle(cornerRadius: Tv.Dimen.radiusL))
    }

    private func value(for row: Panel.Row, _ panel: Panel) -> String {
        switch row {
        case .position:
            guard model.canSeek else { return model.buffering ? "正在读取" : "无法跳转" }
            let ms = panel.draft.targetMs ?? panel.draft.positionMs
            let percent = Int(min(100, Double(ms) / Double(model.durationMs) * 100))
            return "\(percent)% · \(formatTime(ms)) / \(formatTime(model.durationMs))"
        case .speed: return speedLabel(panel.draft.speed)
        case .quality:
            if model.buffering || model.inspectingQuality { return "正在读取" }
            if model.resolutions.count > 1 {
                guard let choice = panel.draft.quality else { return "自动" }
                return model.adaptive ? "最高 \(choice.label)" : choice.label
            }
            let size = model.resolutions.first ?? VideoResolution(model.outputSize)
            return size.map { "仅原片 · \($0.label)" } ?? "仅原片"
        case .fit: return panel.fit.title
        case .rotation: return panel.rotation.title
        case .video:
            return "\(panel.index + 1) / \(items.count) · \(items[panel.index].title)"
        }
    }

    private func speedLabel(_ rate: Float) -> String { "\(Double(rate).formatted())×" }

    private func move(_ direction: MoveCommandDirection) {
        guard var edit = panel else {
            switch direction {
            case .left, .right:
                model.seek(direction == .left ? -10 : 10)
                showControls()
            case .up:
                if controlsVisible { controlsVisible = false } else { showControls() }
            case .down:
                panel = Panel(draft: model.beginEditing(), fit: settings.playback.videoFit,
                              rotation: rotation, index: index)
            @unknown default: break
            }
            return
        }
        switch direction {
        case .up, .down:
            let fields = rows
            let next = (fields.firstIndex(of: edit.row) ?? 0) + (direction == .down ? 1 : -1)
            if fields.indices.contains(next) { edit.row = fields[next] }
        case .left, .right:
            let step = direction == .right ? 1 : -1
            switch edit.row {
            case .position:
                if model.canSeek { edit.draft.movePosition(step, durationMs: model.durationMs) }
            case .speed: edit.draft.moveSpeed(step, choices: model.speeds)
            case .quality: edit.draft.moveQuality(step, choices: model.resolutions)
            case .fit:
                let fits = VideoFit.allCases
                let current = fits.firstIndex(of: edit.fit) ?? 0
                edit.fit = fits[(current + step + fits.count) % fits.count]
            case .rotation:
                edit.rotation = VideoRotation(rawValue: (edit.rotation.rawValue + step * 90 + 360) % 360) ?? .upright.next
            case .video:
                if items.indices.contains(edit.index + step) { edit.index += step }
            }
        @unknown default: return
        }
        panel = edit
    }

    private func confirm() {
        if panel != nil { closePanel(apply: true) }
        else { model.togglePlayPause(); showControls() }
    }

    private func closePanel(apply: Bool) {
        guard let edit = panel else { return }
        panel = nil
        if apply {
            settings.playback.videoFit = edit.fit
            if edit.index != index {
                switchVideo(edit.index, resume: model.wantsPlay, speed: edit.draft.speed)
                return
            }
            rotation = edit.rotation
        }
        model.finishEditing(apply ? edit.draft : nil)
        showControls()
    }

    private func switchVideo(_ next: Int, resume: Bool, speed: Float? = nil) {
        guard items.indices.contains(next) else { return }
        index = next
        loadCurrent(resume: resume, speed: speed)
    }

    private func loadCurrent(resume: Bool = true, speed: Float? = nil) {
        rotation = settings.playback.rotation
        panel = nil
        controlsVisible = showProgressOnStart || !resume
        controlsNonce += 1
        guard let item = current, !item.url.isEmpty, let url = URL(string: item.url), let transport else {
            model.load(nil, resume: resume)
            return
        }
        var options: [String: Any] = [:]
        if let token = transport.token { options["AVURLAssetHTTPHeaderFieldsKey"] = ["AccessToken": token] }
        let cookies = transport.cookies(for: url)
        if !cookies.isEmpty { options["AVURLAssetHTTPCookiesKey"] = cookies }
        model.load(AVURLAsset(url: url, options: options), resume: resume, speed: speed)
    }

    private func handleEnded() {
        if settings.playback.loopMode {
            model.togglePlayPause()
        } else if settings.playback.autoPlayNext && index < items.count - 1 {
            switchVideo(index + 1, resume: true)
        } else {
            controlsVisible = true
        }
    }

    private func showControls() {
        controlsVisible = true
        controlsNonce += 1
    }

    private func formatTime(_ ms: Int64) -> String {
        let total = Int(max(0, ms) / 1000)
        let h = total / 3600, m = (total % 3600) / 60, s = total % 60
        return h > 0 ? String(format: "%d:%02d:%02d", h, m, s) : String(format: "%d:%02d", m, s)
    }
}
// MARK: - AVPlayerLayer 承载视图

struct PlayerLayerView: UIViewRepresentable {
    let player: AVPlayer
    var gravity: AVLayerVideoGravity = .resizeAspect

    func makeUIView(context: Context) -> PlayerContainerView {
        PlayerContainerView(player: player)
    }

    func updateUIView(_ uiView: PlayerContainerView, context: Context) {
        uiView.playerLayer.videoGravity = gravity
    }
}

final class PlayerContainerView: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }

    var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }

    init(player: AVPlayer) {
        super.init(frame: .zero)
        backgroundColor = .clear
        playerLayer.player = player
        playerLayer.videoGravity = .resizeAspect
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) 未实现") }
}
#endif

// MARK: - 播放调节

struct VideoResolution: Hashable, Comparable {
    let width: Int
    let height: Int
    var label: String { "\(width)×\(height)" }
    var size: CGSize { CGSize(width: width, height: height) }

    init?(_ size: CGSize) {
        guard let w = Int(exactly: size.width.rounded()), let h = Int(exactly: size.height.rounded()),
              w > 0, h > 0 else { return nil }
        width = w
        height = h
    }

    static func < (lhs: Self, rhs: Self) -> Bool {
        (Double(lhs.width) * Double(lhs.height), lhs.width, lhs.height) <
            (Double(rhs.width) * Double(rhs.height), rhs.width, rhs.height)
    }
}

/// 先在面板预览，确认时一次应用。未调整进度时不重新定位。
struct VideoDraft {
    let positionMs: Int64
    var speed: Float
    var quality: VideoResolution?
    var targetMs: Int64?

    mutating func movePosition(_ direction: Int, durationMs: Int64) {
        guard durationMs > 0 else { return }
        let step = Int64(ceil(Double(durationMs) / 20))
        let position = min(durationMs, max(0, targetMs ?? positionMs))
        targetMs = direction > 0 ? position + min(step, durationMs - position) : max(position - step, 0)
    }

    mutating func moveSpeed(_ direction: Int, choices: [Float]) {
        guard let index = choices.firstIndex(of: speed) else { return }
        speed = choices[min(max(0, index + direction), choices.count - 1)]
    }

    mutating func moveQuality(_ direction: Int, choices: [VideoResolution]) {
        guard choices.count > 1 else { return }
        let index = quality.flatMap { choices.firstIndex(of: $0) } ?? -1
        let next = min(choices.count - 1, max(-1, index + direction))
        quality = next == -1 ? nil : choices[next]
    }
}

// MARK: - AVPlayer 封装

@MainActor
final class VideoPlayerModel: ObservableObject {
    @Published private(set) var player = AVPlayer()
    @Published private(set) var wantsPlay = true
    @Published private(set) var positionMs: Int64 = 0
    @Published private(set) var durationMs: Int64 = 0
    @Published private(set) var buffering = false
    @Published private(set) var presentationSize: CGSize = .zero
    @Published private(set) var error: String?
    @Published private(set) var speed: Float = 1
    @Published private(set) var speeds: [Float] = [1]
    @Published private(set) var resolutions: [VideoResolution] = []
    @Published private(set) var quality: VideoResolution?
    @Published private(set) var adaptive = false
    @Published private(set) var inspectingQuality = false

    var onEnded: (() -> Void)?
    private var foreground = true
    private var editing = false
    private var reachedEnd = false
    private var timeObserver: Any?
    private var endObserver: NSObjectProtocol?
    private var failureObserver: NSObjectProtocol?
    private var statusObservation: NSKeyValueObservation?
    private var sizeObservation: NSKeyValueObservation?
    private var trackTask: Task<Void, Never>?

    // 仅管理可播放的主视频轨，保留音轨、字幕和辅助轨道原始选择。
    private struct Track {
        let value: AVPlayerItemTrack
        let size: VideoResolution
        let initial: Bool
    }
    private var tracks: [Track] = []

    var canSeek: Bool {
        durationMs > 0 && player.currentItem?.seekableTimeRanges.isEmpty == false
    }

    var outputSize: CGSize {
        if !adaptive, let active = tracks.first(where: { $0.value.isEnabled }) { return active.size.size }
        return presentationSize
    }

    func load(_ asset: AVURLAsset?, resume: Bool = true, speed: Float? = nil) {
        cleanup()
        error = nil
        positionMs = 0
        durationMs = 0
        presentationSize = .zero
        quality = nil
        adaptive = false
        resolutions = []
        speeds = [1]
        editing = false
        reachedEnd = false
        wantsPlay = resume
        if let speed { self.speed = speed }
        guard let asset else { error = "视频地址无效"; buffering = false; return }
        buffering = true
        let item = AVPlayerItem(asset: asset)
        player = AVPlayer(playerItem: item)
        player.actionAtItemEnd = .pause

        sizeObservation = item.observe(\.presentationSize) { [weak self] observed, _ in
            DispatchQueue.main.async {
                guard let self, self.player.currentItem === observed else { return }
                self.presentationSize = observed.presentationSize
            }
        }
        statusObservation = item.observe(\.status, options: [.initial, .new]) { [weak self] observed, _ in
            DispatchQueue.main.async {
                guard let self, self.player.currentItem === observed else { return }
                switch observed.status {
                case .readyToPlay: self.ready(observed, asset: asset)
                case .failed: self.fail(observed.error)
                default: break
                }
            }
        }
        timeObserver = player.addPeriodicTimeObserver(
            forInterval: CMTime(value: 400, timescale: 1000), queue: .main
        ) { [weak self, weak item] time in
            MainActor.assumeIsolated {
                guard let self, let item, self.player.currentItem === item else { return }
                self.positionMs = Self.milliseconds(time)
                self.durationMs = Self.milliseconds(item.duration)
            }
        }
        endObserver = NotificationCenter.default.addObserver(
            forName: AVPlayerItem.didPlayToEndTimeNotification, object: item, queue: .main
        ) { [weak self, weak item] _ in
            MainActor.assumeIsolated {
                guard let self, let item, self.player.currentItem === item else { return }
                self.reachedEnd = true
                let advance = self.foreground && self.wantsPlay && !self.editing && self.error == nil
                self.wantsPlay = false
                if advance { self.onEnded?() }
            }
        }
        failureObserver = NotificationCenter.default.addObserver(
            forName: AVPlayerItem.failedToPlayToEndTimeNotification, object: item, queue: .main
        ) { [weak self, weak item] note in
            MainActor.assumeIsolated {
                guard let self, let item, self.player.currentItem === item else { return }
                self.fail(note.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? Error ?? item.error)
            }
        }
    }

    private func ready(_ item: AVPlayerItem, asset: AVURLAsset) {
        guard buffering else { return }
        presentationSize = item.presentationSize
        durationMs = Self.milliseconds(item.duration)
        speeds = item.canPlaySlowForward ? [0.5, 0.75, 1, 1.25, 1.5, 2] : [1, 1.25, 1.5, 2]
        if !speeds.contains(speed) { speed = 1 }
        buffering = false
        syncPlayback()
        inspectingQuality = true
        trackTask = Task { [weak self] in
            defer {
                if self?.player.currentItem === item { self?.inspectingQuality = false }
            }
            // 自适应流只允许设置分辨率上限，码率与最终选择由 AVPlayer 决定。
            let variants = (try? await asset.load(.variants)) ?? []
            let sizes = Set(variants.compactMap { variant in
                variant.videoAttributes.flatMap { VideoResolution($0.presentationSize) }
            })
            guard !Task.isCancelled, self?.player.currentItem === item else { return }
            if !variants.isEmpty {
                self?.adaptive = true
                self?.resolutions = sizes.sorted()
                return
            }
            var options: [Track] = []
            for track in item.tracks {
                guard !Task.isCancelled else { return }
                guard let source = track.assetTrack, source.mediaType == .video,
                      let (playable, size, transform, roles) = try? await source.load(
                        .isPlayable, .naturalSize, .preferredTransform, .mediaCharacteristics
                      ), playable, !roles.contains(.isAuxiliaryContent),
                      let resolution = VideoResolution(CGRect(origin: .zero, size: size).applying(transform).size)
                else { continue }
                options.append(Track(value: track, size: resolution, initial: track.isEnabled))
            }
            guard !Task.isCancelled, self?.player.currentItem === item,
                  options.contains(where: { $0.initial }) else { return }
            self?.tracks = options
            self?.resolutions = Set(options.map(\.size)).sorted()
        }
    }

    private func selectQuality(_ selection: VideoResolution?) {
        guard resolutions.count > 1, quality != selection,
              selection.map(resolutions.contains) ?? true, let item = player.currentItem else { return }
        if adaptive {
            item.preferredMaximumResolution = selection?.size ?? .zero
        } else {
            // 确保轨道集合仍属于当前条目，先开启目标轨道，再关闭不需要的轨道。
            guard tracks.allSatisfy({ item.tracks.contains($0.value) }) else { return }
            let chosen = tracks.first { $0.size == selection }?.value
            func use(_ t: Track) -> Bool { chosen.map { t.value === $0 } ?? t.initial }
            guard tracks.contains(where: use) else { return }
            for t in tracks where use(t) { t.value.isEnabled = true }
            for t in tracks where !use(t) { t.value.isEnabled = false }
        }
        quality = selection
    }

    func beginEditing() -> VideoDraft {
        editing = true
        syncPlayback()
        return VideoDraft(positionMs: Self.milliseconds(player.currentTime()), speed: speed, quality: quality)
    }

    func finishEditing(_ draft: VideoDraft?) {
        editing = false
        if let draft {
            if speeds.contains(draft.speed) { speed = draft.speed }
            selectQuality(draft.quality)
            if let target = draft.targetMs { seek(to: target) }
        }
        syncPlayback()
    }

    func setForeground(_ active: Bool) {
        foreground = active
        syncPlayback()
    }

    func togglePlayPause() {
        wantsPlay.toggle()
        if reachedEnd && wantsPlay { seek(to: 0) }
        syncPlayback()
    }

    private func syncPlayback() {
        guard foreground, !editing, wantsPlay, error == nil, player.currentItem?.status == .readyToPlay
        else { player.pause(); return }
        player.defaultRate = speed
        player.play()
    }

    func seek(_ deltaSeconds: Int64) {
        seek(to: Self.milliseconds(player.currentTime()) + deltaSeconds * 1000)
    }

    private func seek(to target: Int64) {
        guard canSeek else { return }
        let value = min(durationMs, max(0, target))
        reachedEnd = value == durationMs
        positionMs = value
        player.seek(to: CMTime(value: value, timescale: 1000))
    }

    private static func milliseconds(_ time: CMTime) -> Int64 {
        max(0, Int64(exactly: (time.seconds * 1000).rounded(.towardZero)) ?? 0)
    }

    func stop() {
        onEnded = nil
        cleanup()
    }

    private func cleanup() {
        trackTask?.cancel()
        trackTask = nil
        inspectingQuality = false
        tracks.removeAll()
        if let timeObserver { player.removeTimeObserver(timeObserver); self.timeObserver = nil }
        if let endObserver { NotificationCenter.default.removeObserver(endObserver); self.endObserver = nil }
        if let failureObserver { NotificationCenter.default.removeObserver(failureObserver); self.failureObserver = nil }
        statusObservation?.invalidate()
        statusObservation = nil
        sizeObservation?.invalidate()
        sizeObservation = nil
        player.pause()
        player.replaceCurrentItem(with: nil)
    }

    private func fail(_ cause: Error?) {
        buffering = false
        editing = false
        player.pause()
        error = Self.describe(cause)
    }

    private static func describe(_ error: Error?) -> String {
        let text = (error as NSError?)?.localizedDescription ?? ""
        let lower = text.lowercased()
        if lower.contains("decod") || lower.contains("codec") {
            return "设备解码能力不足（可能是 4K / 10bit / 高帧率素材）"
        }
        if lower.contains("format") || lower.contains("unsupported") {
            return "这台电视不支持该视频格式"
        }
        if lower.contains("network") || lower.contains("timed out") || lower.contains("connect") {
            return "网络连接失败，检查电视与 NAS 是否在同一局域网"
        }
        if lower.contains("404") || lower.contains("not found") {
            return "NAS 上没有找到这个视频文件"
        }
        return "读取视频数据失败，请检查连接或文件格式"
    }
}
