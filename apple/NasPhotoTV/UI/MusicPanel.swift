import SwiftUI

/// 幻灯片和屏保共用选曲。未选择内置曲目且没有上传音乐时保持安静。
struct MusicEffect: View {
    let active: Bool

    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var settings = AppSettings.shared
    @ObservedObject private var store = MusicStore.shared
    @StateObject private var player = MusicPlayer()

    var body: some View {
        Color.clear
            .frame(width: 0, height: 0)
            .onAppear { update() }
            .onChange(of: active) { update() }
            .onChange(of: scenePhase) { update() }
            .onChange(of: settings.screensaver.musicEnabled) { update() }
            .onChange(of: settings.screensaver.musicVolume) { update() }
            .onChange(of: settings.screensaver.musicTrack) { update() }
            .onChange(of: store.revision) {
                if settings.screensaver.musicTrack == .latest { update() }
            }
            .onDisappear { player.stop() }
    }

    private func update() {
        let options = settings.screensaver
        guard active, scenePhase == .active, options.musicEnabled,
              let url = options.musicTrack.url(latest: store.latestURL) else {
            player.stop()
            return
        }
        player.play(url: url, volume: options.musicVolume)
    }
}

/// 内置配乐无需联网。只有主动打开「手机上传」后，才在局域网监听上传请求。
struct MusicPanel: View {
    private enum Control: Hashable {
        case track(SlideshowTrack), toggle, listen, upload, refresh, done
    }

    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var server = LocalUploadServer()
    @StateObject private var player = MusicPlayer()
    @ObservedObject private var store = MusicStore.shared
    @ObservedObject private var settings = AppSettings.shared
    @FocusState private var focus: Control?
    @State private var uploading = false
    @State private var listening = false
    @State private var failed = false

    private var selected: SlideshowTrack { settings.screensaver.musicTrack }
    private var source: URL? { selected.url(latest: store.latestURL) }

    private var status: String {
        if failed { return "无法播放这首音乐，请重新选择" }
        if source == nil {
            return selected == .latest ? "还没有上传音乐，可直接选择内置配乐" : "内置配乐暂时不可用"
        }
        let name = selected == .latest ? store.latestName ?? selected.title : selected.title
        if listening { return "正在试听 · \(name)" }
        return settings.screensaver.musicEnabled ? "已选择 · \(name)" : "音乐已关闭 · \(name)"
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Tv.Dimen.spaceL) {
                Text("幻灯片与屏保配乐")
                    .font(.system(size: Tv.Font.section, weight: .bold))
                Text(status)
                    .foregroundStyle(failed ? Tv.Color.danger : Tv.Color.textSecondary)
                    .lineLimit(1)

                HStack(spacing: Tv.Dimen.spaceM) {
                    ForEach(SlideshowTrack.allCases, id: \.self) { track in
                        control(.track(track), track.title, selected: selected == track) {
                            settings.screensaver.musicTrack = track
                            settings.screensaver.musicEnabled = true
                            failed = false
                            if listening { listen() }
                        }
                    }
                }
                HStack(spacing: Tv.Dimen.spaceM) {
                    control(.listen, listening ? "停止试听" : "试听") {
                        if listening { stopPreview() } else { listen() }
                    }
                    .disabled(source == nil)
                    .opacity(source == nil ? 0.55 : 1)
                    control(.toggle, settings.screensaver.musicEnabled ? "关闭音乐" : "开启音乐") {
                        stopPreview()
                        settings.screensaver.musicEnabled.toggle()
                    }
                    control(.upload, uploading ? "停止上传" : "手机上传") {
                        if uploading {
                            stopUploading()
                        } else {
                            uploading = true
                            _ = server.start()
                        }
                    }
                    if uploading {
                        control(.refresh, "刷新列表") { store.refresh() }
                    }
                    control(.done, "完成") { dismiss() }
                }
                if uploading { uploadInstructions }
            }
            .foregroundStyle(Tv.Color.textPrimary)
            .font(.system(size: Tv.Font.body))
            .padding(Tv.Dimen.screenPadding)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .background(Tv.Color.bg.ignoresSafeArea())
        .onAppear {
            store.refresh()
            focus = .track(selected)
        }
        .onChange(of: store.revision) {
            if selected == .latest, listening { listen() }
        }
        .onChange(of: scenePhase) { if scenePhase != .active { stop() } }
        .onDisappear { stop() }
        .onExitCommand { dismiss() }
    }

    private var uploadInstructions: some View {
        VStack(alignment: .leading, spacing: Tv.Dimen.spaceS) {
            if server.urls.isEmpty {
                Text("未取得上传地址，请检查网络后重新开启手机上传")
                    .foregroundStyle(Tv.Color.danger)
            } else {
                Text("用同一局域网内的手机打开以下地址。上传后选择「最新上传」即可使用。")
                ForEach(server.urls, id: \.self) { url in
                    Text(verbatim: url)
                        .font(.system(size: Tv.Font.caption, weight: .medium))
                        .foregroundStyle(Tv.Color.accent)
                }
            }
            if let name = store.latestName {
                Text("最近上传 · \(name)").lineLimit(1)
            }
        }
    }

    private func control(_ id: Control, _ title: String, selected: Bool = false,
                         action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.system(size: Tv.Font.cardTitle, weight: .medium))
                .padding(.horizontal, Tv.Dimen.spaceM)
                .padding(.vertical, Tv.Dimen.spaceS)
                .foregroundStyle(selected ? Tv.Color.bg : Tv.Color.textPrimary)
                .background(selected ? Tv.Color.accent : Tv.Color.surfaceHigh,
                            in: RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
        }
        .buttonStyle(TvRemoteButtonStyle())
        .focused($focus, equals: id)
        .tvFocus(focus == id)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private func listen() {
        stopPreview()
        guard scenePhase == .active, let source else { return }
        listening = player.play(url: source, volume: settings.screensaver.musicVolume)
        failed = !listening
    }

    private func stopPreview() {
        player.stop()
        listening = false
        failed = false
    }

    private func stopUploading() {
        server.stop()
        uploading = false
    }

    private func stop() {
        stopPreview()
        stopUploading()
    }
}
