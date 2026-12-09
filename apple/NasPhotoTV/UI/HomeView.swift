import SwiftUI

private enum LoadState: Equatable {
    case loading
    case ready
    case failed(String)
}

private func retryButton(focus: FocusState<String?>.Binding, key: String, action: @escaping () -> Void) -> some View {
    Button(action: action) {
        Text("重试")
            .font(.system(size: Tv.Font.body, weight: .semibold))
            .padding(.horizontal, Tv.Dimen.spaceM)
            .padding(.vertical, Tv.Dimen.spaceS)
            .background(Tv.Color.surface, in: RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
    }
    .buttonStyle(TvRemoteButtonStyle())
    .focused(focus, equals: key)
    .tvFocus(focus.wrappedValue == key)
}

private func loadFailure(
    title: String, message: String, focus: FocusState<String?>.Binding, retry: @escaping () -> Void
) -> some View {
    VStack(spacing: Tv.Dimen.spaceM) {
        Text(title)
            .font(.system(size: Tv.Font.section, weight: .semibold))
            .foregroundStyle(Tv.Color.textPrimary)
        Text(message)
            .font(.system(size: Tv.Font.body))
            .foregroundStyle(Tv.Color.textSecondary)
            .multilineTextAlignment(.center)
        retryButton(focus: focus, key: "retry", action: retry)
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity)
}

/// 首页：对标 Android 媒体库的信息架构 —— 图库（按年份）/ 相册 / 文件夹 /
/// 人物 / 智能分类 / 收藏 / 设置，静置自动进入屏保。
struct HomeView: View {

    let repository: FnOsRepository
    var onDisconnect: () -> Void

    enum Tab: String, CaseIterable, Identifiable {
        case smart = "回忆"
        case gallery = "图库"
        case albums = "相册"
        case folders = "文件夹"
        case people = "人物"
        case places = "地点"
        case favorites = "收藏"
        case settings = "设置"
        var id: String { rawValue }
    }

    /// 打开看图的会话（items + 起点）
    struct ViewerSession: Identifiable {
        let id = UUID()
        let items: [MediaItem]
        var index: Int
        var slideshowTitle: String?
    }

    /// 统一的集合卡片（相册 / 文件夹 / 人物 / 智能分类）
    struct Collection: Identifiable, Hashable {
        enum Kind: String { case album, folder, person, smart, place }
        let kind: Kind
        let rawId: String
        let name: String
        let coverUrl: String
        let itemCount: Int
        let subtitle: String
        let isPerson: Bool
        var id: String { "\(kind.rawValue)-\(rawId)" }
    }

    @ObservedObject private var settings = AppSettings.shared
    @ObservedObject private var favorites = FavoritesStore.shared

    @State private var tab: Tab = .smart
    @State private var items: [MediaItem] = []
    @State private var yearGroups: [YearGroup] = []
    @State private var albums: [Album] = []
    @State private var folders: [NasFolder] = []
    @State private var people: [Person] = []
    @State private var smartAlbums: [Album] = []
    @State private var places: [Album] = []
    @State private var showArtBook = false
    @State private var showPhonePhotos = false
    @State private var openAlbumPicker = false
    @State private var displayAlbumIDs: Set<String> = []
    @State private var approvedPhotos: ApprovedPhotos?
    @State private var displayLoadState: LoadState = .loading
    @State private var displayLoadRequest: DisplaySource?
    @State private var displayRevision = 0
    @State private var hasLoadedLibrary = false
    @State private var libraryRevision = 0
    @State private var libraryReload = 0
    @State private var albumReload = 0
    @State private var tabReload = 0
    @State private var libraryState: LoadState = .loading
    @State private var albumState: LoadState = .loading
    @State private var tabStates: [Tab: LoadState] = [:]
    @State private var viewer: ViewerSession?
    @State private var openCollection: Collection?
    @State private var screensaverActive = false
    @State private var viewerReturnFocus: String?
    @State private var viewerReturnIndex = 0
    @State private var collectionReturnFocus: String?
    @State private var screensaverReturnFocus: String?
    @FocusState private var focusedId: String?
    @State private var lastInteraction = Date()

    var body: some View {
        let source = displaySource
        let tabRequest = TabRequest(tab: tab, revision: tabReload)
        ZStack(alignment: .topLeading) {
            Tv.Color.bg.ignoresSafeArea()
            VStack(alignment: .leading, spacing: Tv.Dimen.spaceM) {
                header
                navRow
                content
            }
            .padding(Tv.Dimen.screenPadding)
            idleTick
        }
        .fullScreenCover(item: $viewer, onDismiss: restoreViewerFocus) { session in
            PhotoViewer(
                items: session.items, initialIndex: session.index,
                contextTitle: session.slideshowTitle ?? "", startSlideshow: session.slideshowTitle != nil
            ) {
                viewer = nil
            }
            .preferredColorScheme(.dark)
        }
        .fullScreenCover(item: $openCollection, onDismiss: {
            focusedId = collectionReturnFocus ?? "tab-\(tab.rawValue)"
            touch()
        }) { collection in
            NavigationStack {
                CollectionDetailView(repository: repository, collection: collection)
                    .navigationDestination(for: Collection.self) { child in
                        CollectionDetailView(repository: repository, collection: child)
                    }
            }
        }
        .fullScreenCover(isPresented: $showArtBook, onDismiss: { touch(); focusedId = "art-book" }) {
            ArtBookView(items: items) { showArtBook = false }
        }
        .fullScreenCover(isPresented: $showPhonePhotos, onDismiss: { touch(); focusedId = "phone-photo" }) {
            PhonePhotoPanel(repository: repository) { reloadLibraryAndAlbums() }
        }
        .fullScreenCover(isPresented: $screensaverActive, onDismiss: {
            focusedId = screensaverReturnFocus ?? "tab-\(tab.rawValue)"
            touch()
        }) {
            ScreensaverView(photos: displayPhotos, settings: settings) {
                screensaverActive = false
            }
            .preferredColorScheme(.dark)
        }
        .onAppear {
            displayAlbumIDs = settings.displayAlbumIDs(for: repository.access)
        }
        .task(id: source) { await loadDisplayPhotos(source) }
        .onChange(of: focusedId) { touch() }
        .onChange(of: tab) { touch() }
        .task(id: libraryReload) { await loadLibrary() }
        .task(id: albumReload) { await loadAlbums() }
        .task(id: tabRequest) { await loadTab(tabRequest.tab) }
    }

    // MARK: - 头部与导航

    private var header: some View {
        HStack(alignment: .firstTextBaseline) {
            Text("NAS Photo TV")
                .font(.system(size: Tv.Font.section, weight: .bold))
                .foregroundColor(Tv.Color.textPrimary)
            Spacer()
            Text(statusText)
                .font(.system(size: Tv.Font.caption))
                .foregroundColor(Tv.Color.textTertiary)
        }
    }

    private var statusText: String {
        switch libraryState {
        case .loading: return "\(repository.access.host) · 正在加载图库…"
        case .ready: return "\(repository.access.host) · \(items.count) 项"
        case .failed: return "\(repository.access.host) · 图库读取失败"
        }
    }

    private var navRow: some View {
        HStack(spacing: Tv.Dimen.spaceS) {
            ForEach(Tab.allCases) { candidate in
                let isActive = tab == candidate
                Button { tab = candidate } label: {
                    Text(candidate.rawValue)
                        .font(.system(size: Tv.Font.body, weight: .semibold))
                        .padding(.horizontal, Tv.Dimen.spaceM)
                        .padding(.vertical, 10)
                        .background(Capsule().fill(isActive ? Tv.Color.accent : Tv.Color.surface))
                        .foregroundColor(isActive ? Tv.Color.bg : Tv.Color.textSecondary)
                }
                .buttonStyle(TvRemoteButtonStyle())
                .focused($focusedId, equals: "tab-\(candidate.rawValue)")
                .tvFocus(focusedId == "tab-\(candidate.rawValue)")
            }
            Spacer(minLength: 0)
            navShortcut("艺术画册", icon: "book", id: "art-book") { showArtBook = true }
                .disabled(!hasLoadedLibrary)
            navShortcut("传图", icon: "qrcode", id: "phone-photo") { showPhonePhotos = true }
        }
    }


    private func navShortcut(_ title: String, icon: String, id: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Label(title, systemImage: icon)
                .font(.system(size: Tv.Font.body, weight: .semibold))
                .padding(Tv.Dimen.spaceS)
                .background(Tv.Color.surface, in: Capsule())
        }
        .buttonStyle(TvRemoteButtonStyle())
        .focused($focusedId, equals: id)
        .tvFocus(focusedId == id)
    }

    @ViewBuilder
    private var content: some View {
        switch tab {
        case .gallery:
            if hasLoadedLibrary {
                VStack(alignment: .leading, spacing: Tv.Dimen.spaceM) {
                    if case let .failed(message) = libraryState {
                        HStack(spacing: Tv.Dimen.spaceM) {
                            Text("图库刷新失败，正在显示上次加载的媒体 · \(message)").lineLimit(2)
                            retryButton(focus: $focusedId, key: "retry-gallery") { libraryReload += 1 }
                        }
                        .foregroundStyle(Tv.Color.textSecondary)
                    }
                    GalleryTab(
                        groups: yearGroups, library: items, revision: libraryRevision,
                        focusedId: $focusedId, onOpen: openMedia
                    )
                }
            } else {
                loadedContent(libraryState, title: "图库", retry: { libraryReload += 1 }) { EmptyView() }
            }
        case .albums:
            loadedContent(albumState, title: "相册", retry: { albumReload += 1 }) {
                CollectionsTab(collections: albumCollections, focusedId: $focusedId, emptyText: "还没有相册", onOpen: showCollection)
            }
        case .folders:
            collectionContent(folderCollections, emptyText: "还没有文件夹")
        case .people:
            collectionContent(personCollections, emptyText: "还没有人物分组")
        case .smart:
            VStack(alignment: .leading, spacing: Tv.Dimen.spaceL) {
                familySection
                loadedContent(tabStates[.smart] ?? .loading, title: "飞牛智能分类", retry: { tabReload += 1 }) {
                    if smartCollections.isEmpty {
                        centered(Text("请先在飞牛相册开启 AI 识别"))
                    } else {
                        MemoriesView(collections: smartCollections, focus: $focusedId, onOpen: showCollection)
                    }
                }
            }
        case .places:
            collectionContent(places.map {
                Collection(kind: .place, rawId: $0.id, name: $0.name, coverUrl: $0.coverUrl,
                           itemCount: $0.itemCount, subtitle: $0.subtitle, isPerson: false)
            }, emptyText: "飞牛相册还没有带位置的照片")
        case .favorites:
            loadedContent(hasLoadedLibrary ? .ready : libraryState, title: "图库", retry: { libraryReload += 1 }) {
                FavoritesTab(items: favoriteItems, focusedId: $focusedId, onOpen: openMedia)
            }
        case .settings:
            SettingsTab(
                settings: settings, albums: albums, albumState: albumState,
                displayAlbumIDs: displaySelection, openAlbumPicker: $openAlbumPicker,
                previewPhotos: displayPhotos, screensaverStatus: displayStatus, focusedId: $focusedId,
                onPreview: { if !displayLoading { showScreensaver() } },
                onReloadAlbums: { albumReload += 1 }, onDisconnect: onDisconnect
            )
        }
    }

    private var favoriteItems: [MediaItem] { repository.getFavorites(favorites, timeline: items) }

    @ViewBuilder
    private func loadedContent<Content: View>(
        _ state: LoadState, title: String, retry: @escaping () -> Void, @ViewBuilder content: () -> Content
    ) -> some View {
        switch state {
        case .loading:
            centered(Text("正在加载\(title)…"))
        case let .failed(message):
            loadFailure(title: "\(title)加载失败", message: message, focus: $focusedId, retry: retry)
        case .ready:
            content()
        }
    }

    private func collectionContent(_ collections: [Collection], emptyText: String) -> some View {
        loadedContent(tabStates[tab] ?? .loading, title: tab.rawValue, retry: { tabReload += 1 }) {
            CollectionsTab(collections: collections, focusedId: $focusedId, emptyText: emptyText, onOpen: showCollection)
        }
    }

    private func centered<Content: View>(_ content: Content) -> some View {
        content.font(.system(size: Tv.Font.body))
            .foregroundStyle(Tv.Color.textSecondary)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private func showCollection(_ collection: Collection) {
        collectionReturnFocus = focusedId ?? "collection-\(collection.id)"
        openCollection = collection
    }

    private func openMedia(_ media: [MediaItem], _ index: Int) {
        guard media.indices.contains(index) else { return }
        viewerReturnFocus = "media-\(media[index].id)"
        viewerReturnIndex = index
        viewer = ViewerSession(items: media, index: index)
    }

    private func restoreViewerFocus() {
        touch()
        if let viewerReturnFocus, viewerReturnFocus.hasPrefix("family-"),
           approvedPhotos?.memories.contains(where: { $0.id == viewerReturnFocus }) != true {
            focusedId = "family-albums"
        } else if tab == .favorites, let viewerReturnFocus {
            let remaining = favoriteItems
            let previousStillExists = remaining.contains { "media-\($0.id)" == viewerReturnFocus }
            let nearest = remaining.isEmpty ? nil : remaining[min(viewerReturnIndex, remaining.count - 1)]
            focusedId = previousStillExists ? viewerReturnFocus : nearest.map { "media-\($0.id)" } ?? "tab-收藏"
        } else {
            focusedId = viewerReturnFocus ?? "tab-\(tab.rawValue)"
        }
    }

    // MARK: - 集合映射

    private var albumCollections: [Collection] {
        albums.map {
            Collection(kind: .album, rawId: $0.id, name: $0.name, coverUrl: $0.coverUrl,
                       itemCount: $0.itemCount, subtitle: $0.subtitle, isPerson: false)
        }
    }

    private var folderCollections: [Collection] {
        folders.map(Self.folderCollection)
    }

    static func folderCollection(_ folder: NasFolder) -> Collection {
        Collection(kind: .folder, rawId: folder.id, name: folder.name, coverUrl: folder.coverUrl,
                   itemCount: folder.photoCount + folder.videoCount,
                   subtitle: folder.path, isPerson: false)
    }

    private var personCollections: [Collection] {
        people.map {
            Collection(kind: .person, rawId: $0.id, name: $0.displayName, coverUrl: $0.coverUrl,
                       itemCount: $0.itemCount, subtitle: "", isPerson: true)
        }
    }

    private var smartCollections: [Collection] {
        smartAlbums.map {
            Collection(kind: .smart, rawId: $0.id, name: $0.name, coverUrl: $0.coverUrl,
                       itemCount: $0.itemCount, subtitle: $0.subtitle, isPerson: false)
        }
    }

    // MARK: - 屏保待机

    private var idleTick: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            Color.clear
                .frame(width: 0, height: 0)
                .onChange(of: context.date) { _, date in
                    guard !screensaverActive, !showArtBook, !showPhonePhotos, !openAlbumPicker,
                          viewer == nil, openCollection == nil else { return }
                    guard settings.screensaver.enabled, !displayLoading else { return }
                    let timeout = max(15, settings.screensaver.idleTimeoutSec)
                    if date.timeIntervalSince(lastInteraction) >= Double(timeout) { showScreensaver() }
                }
                .onChange(of: Calendar.current.startOfDay(for: context.date)) { _, _ in
                    if let approvedPhotos, approvedPhotos.source == displaySource {
                        self.approvedPhotos?.memories = FamilyReview.build(from: approvedPhotos.items, now: context.date)
                    }
                }
        }
    }

    private func showScreensaver() {
        screensaverReturnFocus = focusedId
        screensaverActive = true
    }

    private func touch() { lastInteraction = Date() }

    // MARK: - 数据

    private func reloadLibraryAndAlbums() {
        libraryReload += 1
        albumReload += 1
    }

    private func loadLibrary() async {
        libraryState = .loading
        do {
            let loaded = try await repository.getRecent()
            try Task.checkCancellation()
            guard repository.isActive else { return }
            items = loaded
            yearGroups = makeYearGroups(loaded)
            hasLoadedLibrary = true
            libraryRevision += 1
            libraryState = .ready
        } catch {
            guard repository.isActive, !Task.isCancelled else { return }
            let pending = await repository.hasPendingTwoFactor()
            guard repository.isActive, !Task.isCancelled else { return }
            libraryState = .failed(pending ? "两步验证会话已过期，请断开后重新连接" : describe(error))
        }
    }

    private func loadAlbums() async {
        albumState = .loading
        do {
            let loaded = try await repository.getAlbums()
            try Task.checkCancellation()
            guard repository.isActive else { return }
            albums = loaded
            albumState = .ready
        } catch {
            guard repository.isActive, !Task.isCancelled else { return }
            albumState = .failed(describe(error))
        }
    }

    private struct TabRequest: Equatable {
        let tab: Tab
        let revision: Int
    }

    private func loadTab(_ requestedTab: Tab) async {
        guard !Task.isCancelled, tab == requestedTab,
              [.folders, .people, .smart, .places].contains(requestedTab), tabStates[requestedTab] != .ready else { return }
        tabStates[requestedTab] = .loading
        do {
            switch requestedTab {
            case .folders:
                let loaded = try await repository.getFolders()
                try Task.checkCancellation()
                folders = loaded
            case .people:
                let loaded = try await repository.getPeople()
                try Task.checkCancellation()
                people = loaded
            case .smart:
                let loaded = try await repository.getSmartAlbums()
                try Task.checkCancellation()
                smartAlbums = loaded
            case .places:
                let loaded = try await repository.getPlaces()
                try Task.checkCancellation()
                places = loaded
            default: return
            }
            guard repository.isActive, tab == requestedTab else { return }
            tabStates[requestedTab] = .ready
        } catch {
            guard repository.isActive, !Task.isCancelled, tab == requestedTab else { return }
            tabStates[requestedTab] = .failed(describe(error))
        }
    }

    private func describe(_ error: Error) -> String {
        FnOsApi.describe(error, access: repository.access)
    }

    // MARK: - 客厅展示相册

    private struct DisplaySource: Equatable {
        let albumIDs: Set<String>
        let albumState: LoadState
        let revision: Int
    }

    private struct ApprovedPhotos {
        let source: DisplaySource
        let items: [MediaItem]
        var memories: [FamilyReview]
    }

    private var displaySource: DisplaySource {
        DisplaySource(albumIDs: displayAlbumIDs, albumState: albumState, revision: displayRevision)
    }

    private var displaySelection: Binding<Set<String>> {
        Binding(get: { displayAlbumIDs }, set: { ids in
            guard ids != displayAlbumIDs else { return }
            approvedPhotos = nil
            if viewer?.slideshowTitle != nil { viewer = nil }
            screensaverActive = false
            displayAlbumIDs = ids
            displayRevision += 1
            settings.saveDisplayAlbumIDs(ids, for: repository.access)
        })
    }

    private var displayPhotos: [MediaItem] {
        guard repository.isActive, let approvedPhotos, approvedPhotos.source == displaySource else { return [] }
        return approvedPhotos.items
    }

    private var displayLoading: Bool {
        !displayAlbumIDs.isEmpty && (displayLoadRequest != displaySource || displayLoadState == .loading)
    }

    private var displayStatus: String {
        if displayAlbumIDs.isEmpty { return "请先选择客厅展示相册" }
        if displayLoading { return "正在读取展示相册…" }
        if case let .failed(message) = displayLoadState { return message }
        return displayPhotos.isEmpty ? "所选相册没有可展示的照片" : ""
    }

    private func loadDisplayPhotos(_ source: DisplaySource) async {
        guard repository.isActive, !Task.isCancelled, displaySource == source else { return }
        displayLoadRequest = source
        approvedPhotos = nil
        guard !source.albumIDs.isEmpty else { displayLoadState = .ready; return }
        displayLoadState = source.albumState
        guard source.albumState == .ready else { return }
        displayLoadState = .loading
        do {
            let available = albums.filter { source.albumIDs.contains($0.id) }
            var seen = Set<String>()
            var photos: [MediaItem] = []
            for album in available {
                let media = try await repository.getAlbumMedia(albumId: album.id, requireFresh: true)
                try Task.checkCancellation()
                guard repository.isActive, displaySource == source else { return }
                photos += media.filter { $0.type == .photo && seen.insert($0.id).inserted }
            }
            approvedPhotos = ApprovedPhotos(source: source, items: photos, memories: FamilyReview.build(from: photos))
            displayLoadState = .ready
        } catch {
            guard repository.isActive, !Task.isCancelled, displaySource == source else { return }
            displayLoadState = .failed(describe(error))
        }
    }

    private var familySection: some View {
        FamilyReviewSection(
            memories: approvedPhotos?.source == displaySource ? approvedPhotos?.memories ?? [] : [],
            status: displayStatus, focus: $focusedId,
            chooseAlbums: {
                tab = .settings
                openAlbumPicker = true
                touch()
            },
            onRetry: {
                if case .failed = albumState { albumReload += 1 }
                else { displayRevision += 1 }
            },
            onPlay: { memory in
                // 旧任务和旧卡片均需通过当前授权快照核对，才可打开全屏放映。
                guard repository.isActive, approvedPhotos?.source == displaySource else { return }
                viewerReturnFocus = memory.id
                viewer = ViewerSession(items: memory.items, index: 0, slideshowTitle: memory.title)
            },
            canRetry: !displayLoading && displayLoadRequest == displaySource && {
                if case .failed = displayLoadState { return true }
                return false
            }()
        )
    }
}

// MARK: - 图库（按年份分组 + 搜索）

private struct YearGroup: Identifiable {
    let year: Int
    let items: [MediaItem]
    var id: Int { year }
}

private func makeYearGroups(_ items: [MediaItem]) -> [YearGroup] {
    var order: [Int] = []
    var buckets: [Int: [MediaItem]] = [:]
    let calendar = Calendar.current
    for item in items {
        let year = item.dateTaken.map { calendar.component(.year, from: $0) } ?? 0
        if buckets[year] == nil { order.append(year) }
        buckets[year, default: []].append(item)
    }
    return order.sorted(by: >).map { YearGroup(year: $0, items: buckets[$0] ?? []) }
}

private struct GalleryTab: View {
    let groups: [YearGroup]
    let library: [MediaItem]
    let revision: Int
    var focusedId: FocusState<String?>.Binding
    var onOpen: ([MediaItem], Int) -> Void

    @State private var year: Int?
    @State private var month: Int?
    @State private var day: Int?
    @State private var searching = false
    @State private var filter = GalleryFilter()
    @State private var results: [MediaItem] = []

    var body: some View {
        VStack(alignment: .leading, spacing: Tv.Dimen.spaceM) {
            if searching {
                searchControls
                ScrollView {
                    Text(results.isEmpty ? "没有符合条件的媒体" : "找到 \(results.count) 项")
                        .font(.system(size: Tv.Font.caption))
                        .foregroundStyle(Tv.Color.textSecondary)
                    MediaGrid(items: results, focusedId: focusedId, onOpen: onOpen)
                        .padding(.bottom, Tv.Dimen.spaceXl)
                }
                .onChange(of: filter, initial: true) { _, value in results = value.apply(to: library) }
                .onChange(of: revision) { _, _ in results = filter.apply(to: library) }
            } else {
                HStack(spacing: Tv.Dimen.spaceM) {
                    if year != nil {
                        Button(action: goBack) { controlLabel(pathTitle, icon: "chevron.left") }
                            .buttonStyle(TvRemoteButtonStyle())
                            .focused(focusedId, equals: "gallery-back")
                            .tvFocus(focusedId.wrappedValue == "gallery-back")
                    }
                    Button {
                        results = filter.apply(to: library)
                        searching = true
                        focusedId.wrappedValue = "gallery-query"
                    } label: {
                        controlLabel("查找", icon: "magnifyingglass")
                    }
                    .buttonStyle(TvRemoteButtonStyle())
                    .focused(focusedId, equals: "gallery-search")
                    .tvFocus(focusedId.wrappedValue == "gallery-search")
                }
                ScrollView { timeline.padding(.bottom, Tv.Dimen.spaceXl) }
            }
        }
        .onExitCommand(perform: year != nil || searching ? exitLevel : nil)
    }

    private var searchControls: some View {
        HStack(spacing: Tv.Dimen.spaceM) {
            TextField("文件名、日期或格式", text: $filter.query)
                .font(.system(size: Tv.Font.body))
                .frame(width: 420)
                .padding(.horizontal, Tv.Dimen.spaceM)
                .padding(.vertical, Tv.Dimen.spaceS)
                .background(Tv.Color.surface, in: RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
                .focused(focusedId, equals: "gallery-query")
                .tvFocus(focusedId.wrappedValue == "gallery-query")
            Menu {
                Picker("拍摄年份", selection: $filter.year) {
                    Text("全部年份").tag(nil as Int?)
                    ForEach(groups.filter { $0.year > 0 }) { group in
                        Text("\(String(group.year)) 年").tag(Optional(group.year))
                    }
                }
            } label: {
                controlLabel(filter.year.map { "\(String($0)) 年" } ?? "全部年份", icon: "calendar")
            }
            .focused(focusedId, equals: "gallery-year")
            .tvFocus(focusedId.wrappedValue == "gallery-year")
            Menu {
                Picker("媒体类型", selection: $filter.kind) {
                    ForEach(GalleryFilter.Kind.allCases, id: \.self) { kind in
                        Text(kind.rawValue).tag(kind)
                    }
                }
            } label: {
                controlLabel(filter.kind.rawValue, icon: "photo.on.rectangle")
            }
            .focused(focusedId, equals: "gallery-kind")
            .tvFocus(focusedId.wrappedValue == "gallery-kind")
            Button(action: exitLevel) { controlLabel("返回图库", icon: "chevron.left") }
                .buttonStyle(TvRemoteButtonStyle())
                .focused(focusedId, equals: "gallery-search-exit")
                .tvFocus(focusedId.wrappedValue == "gallery-search-exit")
        }
    }

    private func controlLabel(_ title: String, icon: String) -> some View {
        Label(title, systemImage: icon)
            .font(.system(size: Tv.Font.body, weight: .semibold))
            .padding(Tv.Dimen.spaceS)
            .background(Tv.Color.surface, in: RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
    }

    @ViewBuilder
    private var timeline: some View {
        if let year, let group = groups.first(where: { $0.year == year }) {
            if year == 0 {
                MediaGrid(items: group.items, focusedId: focusedId, onOpen: onOpen)
            } else {
                let months = buckets(group.items, component: .month)
                if let month, let monthItems = months[month] {
                    let days = buckets(monthItems, component: .day)
                    if let day, let photos = days[day] {
                        MediaGrid(items: photos, focusedId: focusedId, onOpen: onOpen)
                    } else {
                        dates(days.keys.sorted(by: >), unit: "日", count: { days[$0]?.count ?? 0 }) {
                            day = $0
                        }
                    }
                } else {
                    dates(months.keys.sorted(by: >), unit: "月", count: { months[$0]?.count ?? 0 }) {
                        month = $0
                    }
                }
            }
        } else if groups.isEmpty {
            Text("图库为空")
        } else {
            dates(groups.map(\.year), unit: "年", count: { key in
                groups.first(where: { $0.year == key })?.items.count ?? 0
            }) { year = $0 }
        }
    }

    private var pathTitle: String {
        let segments = [
            year.map { $0 == 0 ? "未知日期" : "\(String($0)) 年" },
            month.map { "\($0) 月" },
            day.map { "\($0) 日" },
        ]
        return "‹ 图库 / " + segments.compactMap { $0 }.joined(separator: " / ")
    }

    private func exitLevel() {
        if searching {
            searching = false
            focusedId.wrappedValue = "gallery-search"
        } else {
            goBack()
        }
    }

    private func goBack() {
        if let day {
            self.day = nil
            focusedId.wrappedValue = "date-日-\(day)"
        } else if let month {
            self.month = nil
            focusedId.wrappedValue = "date-月-\(month)"
        } else if let year {
            self.year = nil
            focusedId.wrappedValue = "date-年-\(year)"
        }
    }

    private func buckets(_ items: [MediaItem], component: Calendar.Component) -> [Int: [MediaItem]] {
        Dictionary(grouping: items) { item in
            item.dateTaken.map { Calendar.current.component(component, from: $0) } ?? 0
        }
    }

    private func dates(
        _ values: [Int], unit: String, count: @escaping (Int) -> Int, select: @escaping (Int) -> Void
    ) -> some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 250), spacing: Tv.Dimen.spaceM)],
                  spacing: Tv.Dimen.spaceM) {
            ForEach(values, id: \.self) { value in
                let focusKey = "date-\(unit)-\(value)"
                Button {
                    select(value)
                } label: {
                    VStack(alignment: .leading) {
                        Text(value == 0 ? "未知日期" : "\(String(value)) \(unit)")
                            .font(.system(size: Tv.Font.section, weight: .bold))
                        Text("\(count(value)) 项")
                            .font(.system(size: Tv.Font.caption))
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(Tv.Dimen.spaceS)
                    .background(Tv.Color.surface, in: RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
                }
                .buttonStyle(TvRemoteButtonStyle())
                .focused(focusedId, equals: focusKey)
                .tvFocus(focusedId.wrappedValue == focusKey)
            }
        }
        .padding(.vertical, Tv.Dimen.spaceM)
    }
}

private struct MediaGrid: View {
    let items: [MediaItem]
    var focusedId: FocusState<String?>.Binding
    var onOpen: ([MediaItem], Int) -> Void

    var body: some View {
        LazyVGrid(
            columns: [GridItem(.adaptive(minimum: 240, maximum: 320), spacing: Tv.Dimen.spaceM)],
            spacing: Tv.Dimen.spaceM,
        ) {
            ForEach(items) { item in
                MediaCard(item: item, focusedId: focusedId) {
                    onOpen(items, items.firstIndex(where: { $0.id == item.id }) ?? 0)
                }
            }
        }
    }
}

/// 媒体卡片：方图封面 + 标题行；聚焦放大 + 白描边 + 冰蓝辉光。
struct MediaCard: View {

    let item: MediaItem
    var focusedId: FocusState<String?>.Binding
    var onSelect: () -> Void

    private var focusKey: String { "media-\(item.id)" }

    var body: some View {
        Button(action: onSelect) {
            VStack(alignment: .leading, spacing: Tv.Dimen.spaceXs) {
                Color.clear
                    .aspectRatio(16.0 / 9.0, contentMode: .fit)
                    .overlay { RemoteImage(url: item.thumbnailUrl) }
                    .clipShape(RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
                HStack {
                    Text(item.title)
                        .font(.system(size: Tv.Font.cardTitle))
                        .foregroundColor(Tv.Color.textPrimary)
                        .lineLimit(1)
                    Spacer()
                    if item.isVideo {
                        Text("视频").font(.system(size: Tv.Font.tiny)).foregroundColor(Tv.Color.accentAlt)
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(6)
        }
        .buttonStyle(TvRemoteButtonStyle())
        .focused(focusedId, equals: focusKey)
        .tvFocus(focusedId.wrappedValue == focusKey)
    }
}

// MARK: - 集合网格（相册 / 文件夹 / 人物 / 智能分类）

struct CollectionsTab: View {

    let collections: [HomeView.Collection]
    var focusedId: FocusState<String?>.Binding
    let emptyText: String
    var onOpen: (HomeView.Collection) -> Void

    var body: some View {
        if collections.isEmpty {
            VStack { Spacer(); Text(emptyText).font(.system(size: Tv.Font.body)).foregroundColor(Tv.Color.textSecondary); Spacer() }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            ScrollView {
                LazyVGrid(
                    columns: [GridItem(.adaptive(minimum: 320, maximum: 420), spacing: Tv.Dimen.spaceM)],
                    spacing: Tv.Dimen.spaceM,
                ) {
                    ForEach(collections) { collection in
                        CollectionCard(collection: collection, focusedId: focusedId) { onOpen(collection) }
                    }
                }
                .padding(.bottom, Tv.Dimen.spaceXl)
            }
        }
    }
}

private struct CollectionCard: View {

    let collection: HomeView.Collection
    var focusedId: FocusState<String?>.Binding
    var onSelect: () -> Void

    private var focusKey: String { "collection-\(collection.id)" }

    var body: some View {
        Button(action: onSelect) {
            VStack(alignment: .leading, spacing: Tv.Dimen.spaceXs) {
                if collection.isPerson {
                    HStack {
                        Spacer()
                        ZStack {
                            Circle().fill(Tv.Color.surfaceHigh)
                            if collection.coverUrl.isEmpty {
                                Text(String(collection.name.prefix(1)))
                                    .font(.system(size: 64, weight: .semibold))
                                    .foregroundColor(Tv.Color.accent)
                            } else {
                                RemoteImage(url: collection.coverUrl)
                                    .clipShape(Circle())
                            }
                        }
                        .frame(width: 180, height: 180)
                        Spacer()
                    }
                } else {
                    ZStack {
                        if collection.kind == .folder && collection.coverUrl.isEmpty {
                            RoundedRectangle(cornerRadius: Tv.Dimen.radiusM).fill(Tv.Color.surfaceHigh)
                            Image(systemName: "folder").foregroundStyle(Tv.Color.textSecondary)
                        } else {
                            RemoteImage(url: collection.coverUrl)
                        }
                    }
                        .frame(height: 180)
                        .frame(maxWidth: .infinity)
                        .clipShape(RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
                }
                HStack {
                    Text(collection.name)
                        .font(.system(size: Tv.Font.cardTitle))
                        .foregroundColor(Tv.Color.textPrimary)
                        .lineLimit(1)
                    Spacer()
                    Text(collection.kind == .folder && collection.itemCount == 0 ? "文件夹" : "\(collection.itemCount) 项")
                        .font(.system(size: Tv.Font.tiny))
                        .foregroundColor(Tv.Color.textTertiary)
                }
                if !collection.subtitle.isEmpty {
                    Text(collection.subtitle)
                        .font(.system(size: Tv.Font.tiny))
                        .foregroundColor(Tv.Color.textTertiary)
                        .lineLimit(1)
                }
            }
            .padding(6)
        }
        .buttonStyle(TvRemoteButtonStyle())
        .focused(focusedId, equals: focusKey)
        .tvFocus(focusedId.wrappedValue == focusKey)
    }
}

/// 集合详情：保留当前位置，通过原页重试同一集合。
struct CollectionDetailView: View {
    let repository: FnOsRepository
    let collection: HomeView.Collection

    @Environment(\.dismiss) private var dismiss
    @State private var viewer: HomeView.ViewerSession?
    @State private var viewerReturnFocus: String?
    @State private var children: [NasFolder] = []
    @State private var media: [MediaItem] = []
    @State private var state: LoadState = .loading
    @State private var revision = 0
    @FocusState private var focusedId: String?

    var body: some View {
        VStack(alignment: .leading, spacing: Tv.Dimen.spaceM) {
            header
            switch state {
            case .loading:
                Text("正在加载媒体…")
                    .font(.system(size: Tv.Font.body))
                    .foregroundStyle(Tv.Color.textSecondary)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            case let .failed(message):
                loadFailure(title: "媒体加载失败", message: message, focus: $focusedId) { revision += 1 }
            case .ready:
                loadedMedia
            }
        }
        .padding(.horizontal, Tv.Dimen.screenPadding)
        .padding(.top, Tv.Dimen.spaceL)
        .background(Tv.Color.bg.ignoresSafeArea())
        .fullScreenCover(item: $viewer, onDismiss: {
            focusedId = viewerReturnFocus ?? "collection-back"
        }) { session in
            PhotoViewer(
                items: session.items, initialIndex: session.index,
                contextTitle: collection.name, startSlideshow: session.slideshowTitle != nil
            ) { viewer = nil }
                .preferredColorScheme(.dark)
        }
        .task(id: revision) { await load() }
    }

    private var header: some View {
        HStack(spacing: Tv.Dimen.spaceM) {
            Button { dismiss() } label: { headerLabel("返回", icon: "chevron.left") }
                .buttonStyle(TvRemoteButtonStyle())
                .focused($focusedId, equals: "collection-back")
                .tvFocus(focusedId == "collection-back")
            Text(collection.name)
                .font(.system(size: Tv.Font.section, weight: .bold))
                .foregroundStyle(Tv.Color.textPrimary)
                .lineLimit(1)
            if state == .ready {
                Text("\(media.count) 项")
                    .font(.system(size: Tv.Font.caption))
                    .foregroundStyle(Tv.Color.textSecondary)
            }
            Spacer()
            if media.contains(where: { $0.type == .photo }) {
                Button {
                    viewerReturnFocus = "collection-slideshow"
                    let photos = media.filter { $0.type == .photo }
                    viewer = HomeView.ViewerSession(items: photos, index: 0, slideshowTitle: collection.name)
                } label: { headerLabel("播放照片", icon: "play.fill") }
                    .buttonStyle(TvRemoteButtonStyle())
                    .focused($focusedId, equals: "collection-slideshow")
                    .tvFocus(focusedId == "collection-slideshow")
            }
        }
    }

    @ViewBuilder
    private var loadedMedia: some View {
        if media.isEmpty && children.isEmpty {
            Text("此集合没有媒体")
                .font(.system(size: Tv.Font.body))
                .foregroundStyle(Tv.Color.textSecondary)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: Tv.Dimen.spaceL) {
                    if !children.isEmpty {
                        Text("子文件夹").font(.system(size: Tv.Font.section, weight: .bold))
                        LazyVGrid(columns: [GridItem(.adaptive(minimum: 300), spacing: Tv.Dimen.spaceM)]) {
                            ForEach(children) { folder in folderLink(folder) }
                        }
                    }
                    ForEach(makeYearGroups(media)) { group in
                        VStack(alignment: .leading, spacing: Tv.Dimen.spaceM) {
                            Text(group.year == 0 ? "未知年份" : "\(String(group.year)) 年")
                                .font(.system(size: Tv.Font.section, weight: .bold))
                                .foregroundStyle(Tv.Color.textPrimary)
                            MediaGrid(items: group.items, focusedId: $focusedId) { items, index in
                                guard items.indices.contains(index) else { return }
                                viewerReturnFocus = "media-\(items[index].id)"
                                viewer = HomeView.ViewerSession(items: items, index: index)
                            }
                        }
                    }
                }
                .padding(.bottom, Tv.Dimen.spaceXl)
            }
        }
    }

    private func folderLink(_ folder: NasFolder) -> some View {
        let key = "folder-\(folder.id)"
        return NavigationLink(value: HomeView.folderCollection(folder)) {
            VStack(alignment: .leading, spacing: Tv.Dimen.spaceXs) {
                if !folder.coverUrl.isEmpty {
                    RemoteImage(url: folder.coverUrl)
                        .frame(height: 120)
                        .clipShape(RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
                }
                Label(folder.name, systemImage: "folder")
                    .font(.system(size: Tv.Font.cardTitle))
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(Tv.Dimen.spaceS)
            .background(Tv.Color.surface, in: RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
        }
        .buttonStyle(TvRemoteButtonStyle())
        .focused($focusedId, equals: key)
        .tvFocus(focusedId == key)
    }

    private func headerLabel(_ label: String, icon: String) -> some View {
        Label(label, systemImage: icon)
            .font(.system(size: Tv.Font.body, weight: .semibold))
            .foregroundStyle(Tv.Color.textPrimary)
            .padding(Tv.Dimen.spaceS)
            .background(Tv.Color.surface, in: RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
    }

    private func load() async {
        guard state != .ready else { return }
        state = .loading
        do {
            let loaded: (children: [NasFolder], media: [MediaItem])
            switch collection.kind {
            case .album: loaded = ([], try await repository.getAlbumMedia(albumId: collection.rawId))
            case .folder:
                async let subfolders = repository.getFolders(parentPath: collection.rawId)
                async let files = repository.getFolderMedia(folderId: collection.rawId)
                loaded = try await (subfolders, files)
            case .person: loaded = ([], try await repository.getPersonPhotos(personId: collection.rawId))
            case .smart: loaded = ([], try await repository.getSmartAlbumMedia(albumId: collection.rawId))
            case .place: loaded = ([], try await repository.getPlaceMedia(id: collection.rawId))
            }
            try Task.checkCancellation()
            guard repository.isActive else { return }
            children = loaded.children
            media = loaded.media
            state = .ready
        } catch {
            guard repository.isActive, !Task.isCancelled else { return }
            state = .failed(FnOsApi.describe(error, access: repository.access))
        }
    }
}

// MARK: - 收藏

private struct FavoritesTab: View {
    let items: [MediaItem]
    var focusedId: FocusState<String?>.Binding
    var onOpen: ([MediaItem], Int) -> Void

    var body: some View {
        if items.isEmpty {
            VStack { Spacer(); Text("还没有收藏 · 在看图页按「收藏」添加").font(.system(size: Tv.Font.body)).foregroundColor(Tv.Color.textSecondary); Spacer() }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            ScrollView { MediaGrid(items: items, focusedId: focusedId) { media, index in onOpen(media, index) }
                .padding(.bottom, Tv.Dimen.spaceXl) }
        }
    }
}

// MARK: - 设置

private struct SettingsTab: View {

    @ObservedObject var settings: AppSettings
    let albums: [Album]
    let albumState: LoadState
    @Binding var displayAlbumIDs: Set<String>
    @Binding var openAlbumPicker: Bool
    let previewPhotos: [MediaItem]
    let screensaverStatus: String
    var focusedId: FocusState<String?>.Binding
    var onPreview: () -> Void
    var onReloadAlbums: () -> Void
    var onDisconnect: () -> Void

    private enum Group: String, CaseIterable, Identifiable {
        case appearance = "外观", screensaver = "屏保", playback = "放映与视频"
        case music = "音乐", connection = "NAS", about = "关于"
        var id: String { rawValue }
    }

    @State private var active: Group = .appearance
    @FocusState private var pickerFocus: String?

    var body: some View {
        VStack(alignment: .leading, spacing: Tv.Dimen.spaceM) {
            HStack(spacing: Tv.Dimen.spaceM) {
                ForEach(Group.allCases) { group in
                    let key = "settings-group-" + group.id
                    Button {
                        active = group
                    } label: {
                        Text(group.rawValue)
                            .padding(.horizontal, Tv.Dimen.spaceM).padding(.vertical, Tv.Dimen.spaceS)
                            .foregroundStyle(group == active ? Tv.Color.bg : Tv.Color.textPrimary)
                            .background(group == active ? Tv.Color.accent : Tv.Color.surface, in: Capsule())
                    }
                    .buttonStyle(TvRemoteButtonStyle())
                    .focused(focusedId, equals: key)
                    .tvFocus(focusedId.wrappedValue == key)
                    .accessibilityAddTraits(group == active ? .isSelected : [])
                }
            }
            HStack(alignment: .top, spacing: Tv.Dimen.spaceL) {
                ScrollView {
                    controls
                        .padding(Tv.Dimen.spaceS)
                }
                .id(active.id)
                .frame(maxWidth: .infinity)
                preview
                    .frame(maxWidth: .infinity)
            }
        }
        .sheet(isPresented: $openMusicPanel) { MusicPanel() }
        .onAppear { if openAlbumPicker { active = .screensaver } }
        .sheet(isPresented: $openAlbumPicker, onDismiss: { focusedId.wrappedValue = "setting-客厅展示相册" }) {
            ScrollView {
                VStack(alignment: .leading, spacing: Tv.Dimen.spaceM) {
                    HStack(spacing: Tv.Dimen.spaceM) {
                        Text("客厅展示相册").font(.system(size: Tv.Font.section, weight: .bold))
                        Spacer()
                        if !displayAlbumIDs.isEmpty {
                            albumPickerButton("清除选择", key: "clear-display-albums") { displayAlbumIDs = [] }
                        }
                        albumPickerButton("完成", key: "done-display-albums") { openAlbumPicker = false }
                    }
                    Text("已选相册用于家庭回顾和屏保照片展示。")
                        .font(.system(size: Tv.Font.body))
                        .foregroundStyle(Tv.Color.textSecondary)
                    switch albumState {
                    case .loading:
                        Text("正在加载相册…")
                    case let .failed(message):
                        loadFailure(title: "相册加载失败", message: message, focus: $pickerFocus, retry: onReloadAlbums)
                    case .ready:
                        if albums.isEmpty { Text("暂无相册") }
                        ForEach(albums) { album in
                            let selected = displayAlbumIDs.contains(album.id)
                            let key = "display-album-\(album.id)"
                            Button {
                                var next = displayAlbumIDs
                                if selected { next.remove(album.id) }
                                else { next.insert(album.id) }
                                displayAlbumIDs = next
                            } label: {
                                Label(album.name, systemImage: selected ? "checkmark.circle.fill" : "circle")
                                    .font(.system(size: Tv.Font.body))
                                    .padding(Tv.Dimen.spaceS)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .background(Tv.Color.surface, in: RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
                            }
                            .buttonStyle(TvRemoteButtonStyle())
                            .focused($pickerFocus, equals: key)
                            .tvFocus(pickerFocus == key)
                            .accessibilityAddTraits(selected ? .isSelected : [])
                        }
                    }
                }
                .padding(Tv.Dimen.screenPadding)
            }
        }
    }

    @ViewBuilder private var controls: some View {
        switch active {
        case .appearance:
            section("外观模式") {
                ForEach(TvAppearance.allCases) { mode in
                    row(mode.title, value: settings.appearance == mode ? "当前使用" : "") {
                        settings.appearance = mode
                    }
                }
            }
        case .screensaver:
            section("屏保与待机") {
                row("自动进入屏保", value: settings.screensaver.enabled ? "开" : "关") { settings.screensaver.enabled.toggle() }
                row("静止多久进入", value: settings.formatIdleTimeout()) { settings.cycleIdleTimeout() }
                row("单张照片停留", value: "\(settings.screensaver.photoIntervalSec) 秒") { settings.cyclePhotoInterval() }
                row("客厅展示相册", value: displayAlbumIDs.isEmpty ? "未选择" : "已选 \(displayAlbumIDs.count) 个") {
                    openAlbumPicker = true
                }
                row("屏保画面", value: settings.screensaver.display.title) {
                    settings.screensaver.display = settings.screensaver.display.next
                }
                row("预览屏保", value: screensaverStatus, action: onPreview)
                row("显示农历", value: settings.screensaver.showLunarDate ? "开" : "关") {
                    settings.screensaver.showLunarDate.toggle()
                }
                row("显示日期", value: settings.screensaver.showDate ? "开" : "关") { settings.screensaver.showDate.toggle() }
                row("夜间调暗", value: settings.screensaver.nightDim ? "开" : "关") { settings.screensaver.nightDim.toggle() }
                row("Ken Burns 防烧屏", value: settings.screensaver.kenBurns ? "开" : "关") { settings.screensaver.kenBurns.toggle() }
                row("时钟样式", value: Self.clockLabel(settings.screensaver.clockStyle)) { settings.screensaver.clockStyle = Self.nextClock(settings.screensaver.clockStyle) }
            }

        case .playback:
            section("播放设置") {
                row("照片转场", value: settings.playback.photoMotion.title) {
                    settings.playback.photoMotion = settings.playback.photoMotion.next
                }
                row("放映停留", value: "\(settings.playback.photoIntervalSec) 秒") {
                    let durations = [3, 5, 10, 15, 30, 60]
                    settings.playback.photoIntervalSec =
                        durations.first { $0 > settings.playback.photoIntervalSec } ?? durations[0]
                }
                row("视频默认旋转", value: settings.playback.rotation.title) {
                    settings.playback.rotation = settings.playback.rotation.next
                }
                row("竖屏视频画面", value: settings.playback.videoFit.title) {
                    settings.playback.videoFit = settings.playback.videoFit.next
                }
                row("播完自动播下一个", value: settings.playback.autoPlayNext ? "开" : "关") { settings.playback.autoPlayNext.toggle() }
                row("单条循环", value: settings.playback.loopMode ? "开" : "关") { settings.playback.loopMode.toggle() }
            }

        case .music:
            section("背景音乐") {
                row("幻灯片 / 屏保时播放", value: settings.screensaver.musicEnabled ? "开" : "关") { settings.screensaver.musicEnabled.toggle() }
                row("音量", value: "\(Int(settings.screensaver.musicVolume * 100))%") {
                    settings.screensaver.musicVolume = settings.screensaver.musicVolume >= 0.9 ? 0.3 : settings.screensaver.musicVolume + 0.2
                }
                row("上传背景音乐", value: MusicStore.shared.latestName ?? "未上传") { openMusicPanel = true }
            }

        case .connection:
            section("NAS 连接") {
                row("地址", value: "\(settings.access.baseUrl)", action: {})
                row("账号", value: settings.username, action: {})
                row("开机自动重连", value: settings.autoReconnect ? "开" : "关") { settings.autoReconnect.toggle() }
                row("断开连接", value: "") { onDisconnect() }
            }

        case .about:
            section("关于") {
                row("版本", value: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "", action: {})
                row("数据来源", value: "飞牛 fnOS · 局域网直连原片", action: {})
            }
        }
    }

    @ViewBuilder private var preview: some View {
        switch active {
        case .appearance:
            SettingsAppearancePreview(current: settings.appearance)
        case .playback:
            SettingsMotionPreview(photos: previewPhotos, motion: settings.playback.photoMotion)
        case .screensaver:
            SettingsSaverPreview(photos: previewPhotos, settings: settings.screensaver)
        case .music:
            SettingsSummary(title: "背景音乐", text: "手机和电视连接同一局域网后，可以上传自己的音乐。")
        case .connection:
            SettingsSummary(title: "飞牛 NAS", text: "当前账号只读取有权限的相册。可以返回连接页更换账号。")
        case .about:
            SettingsSummary(title: "NAS Photo TV", text: "在 Apple TV 上看飞牛相册。")
        }
    }

    @State private var openMusicPanel = false

    private func albumPickerButton(_ title: String, key: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.system(size: Tv.Font.body, weight: .semibold))
                .padding(Tv.Dimen.spaceS)
                .background(Tv.Color.surface, in: RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
        }
        .buttonStyle(TvRemoteButtonStyle())
        .focused($pickerFocus, equals: key)
        .tvFocus(pickerFocus == key)
    }

    private func section(_ title: String, @ViewBuilder content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: Tv.Dimen.spaceM) {
            Text(title).font(.system(size: Tv.Font.section, weight: .bold)).foregroundColor(Tv.Color.textPrimary)
            content()
        }
    }

    private func row(_ title: String, value: String, action: @escaping () -> Void) -> some View {
        let key = "setting-\(title)"
        return Button(action: action) {
            HStack {
                Text(title).font(.system(size: Tv.Font.body)).foregroundColor(Tv.Color.textPrimary)
                Spacer()
                if !value.isEmpty {
                    Text(value).font(.system(size: Tv.Font.caption)).foregroundColor(Tv.Color.textSecondary)
                }
            }
            .padding(.horizontal, Tv.Dimen.spaceM)
            .padding(.vertical, 16)
            .background(RoundedRectangle(cornerRadius: Tv.Dimen.radiusM).fill(Tv.Color.surface))
        }
        .buttonStyle(TvRemoteButtonStyle())
        .focused(focusedId, equals: key)
        .tvFocus(focusedId.wrappedValue == key)
    }

    private static let clockStyles = ["cinema", "flip", "thin", "minimal", "dateFocus"]
    private static let clockLabels = ["影院", "翻页", "纤细", "极简", "日期"]

    private static func clockLabel(_ style: String) -> String {
        guard let idx = clockStyles.firstIndex(of: style) else { return clockLabels[0] }
        return clockLabels[idx]
    }

    private static func nextClock(_ style: String) -> String {
        guard let idx = clockStyles.firstIndex(of: style) else { return clockStyles[0] }
        return clockStyles[(idx + 1) % clockStyles.count]
    }
}
