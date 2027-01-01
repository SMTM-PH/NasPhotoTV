import SwiftUI

private enum LoadState: Equatable {
    case loading
    case ready
    case failed(String)
}

private func albumAccessDenied(_ error: Error) -> Bool {
    let failure = error as? FnOsError
    return AlbumSource.accessDenied(
        status: (error as? FnOsHttpError)?.status, message: failure?.message, businessCode: failure?.businessCode
    )
}

private func retryButton(_ label: String = "重试", focus: FocusState<String?>.Binding, key: String, action: @escaping () -> Void) -> some View {
    Button(action: action) {
        Text(label)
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

    typealias Tab = HomeTab

    @State private var homeLayout: HomeLayout
    @State private var editingHome = false

    init(repository: FnOsRepository, onDisconnect: @escaping () -> Void) {
        self.repository = repository
        self.onDisconnect = onDisconnect
        let layout = HomeLayout.load(owner: repository.access.ownerKey)
        _homeLayout = State(initialValue: layout)
        _tab = State(initialValue: layout.first)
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

    @State private var tab: Tab
    @State private var items: [MediaItem] = []
    @State private var timeline: GalleryTimeline?
    @State private var priorityYear: Int?
    @State private var personal = AlbumList()
    @State private var shared = AlbumList()
    @State private var deniedAlbumIDs: Set<String> = []
    @State private var albumFocus: String?
    @State private var folders: [NasFolder] = []
    @State private var people: [Person] = []
    @State private var smartAlbums: [Album] = []
    @State private var places: [Album] = []
    @State private var showArtBook = false
    @State private var showPhonePhotos = false
    @State private var openAlbumPicker = false
    @State private var openMusicPanel = false
    @State private var displayAlbumIDs: Set<String> = []
    @State private var approvedPhotos: ApprovedPhotos?
    @State private var displayLoadState: LoadState = .loading
    @State private var displayLoadRequest: DisplaySource?
    @State private var displayRevision = 0
    @State private var libraryRevision = 0
    @State private var libraryReload = 0
    @State private var tabReload = 0
    @State private var libraryState: LoadState = .loading
    @State private var tabStates: [Tab: LoadState] = [:]
    @State private var viewer: ViewerSession?
    @State private var openCollection: Collection?
    @State private var screensaverActive = false
    @State private var viewerReturnFocus: String?
    @State private var viewerReturnIndex = 0
    @State private var galleryReturnFocus: String?
    @State private var collectionReturnFocus: String?
    @State private var screensaverReturnFocus: String?
    @FocusState private var focusedId: String?
    @State private var lastInteraction = Date()

    var body: some View {
        let source = displaySource
        let background = timeline?.background(excluding: priorityYear)
        let preferred = timeline?.priority(priorityYear)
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
        .fullScreenCover(isPresented: $editingHome, onDismiss: {
            focusedId = tab == .settings ? "setting-自定义首页" : "tab-\(tab.rawValue)"
            touch()
        }) {
            HomeLayoutEditor(draft: homeLayout) { next in
                next.save(owner: repository.access.ownerKey)
                homeLayout = next
                tab = next.first
                editingHome = false
            } cancel: { editingHome = false }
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
                collectionDetail(collection)
                    .navigationDestination(for: Collection.self) { child in
                        collectionDetail(child)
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
        .onChange(of: focusedId) { _, key in
            if let key, key.hasPrefix("collection-album-") { albumFocus = key }
            touch()
        }
        .onChange(of: tab) { touch() }
        .onChange(of: openMusicPanel) { touch() }
        .task(id: libraryReload) { await loadLibrary() }
        .task(id: background) { if let background { await loadYear(background) } }
        .task(id: preferred) { if let preferred { await loadYear(preferred) } }
        .task(id: personal.revision) { await loadAlbums(.personal, state: $personal) }
        .task(id: shared.revision) { await loadAlbums(.shared, state: $shared) }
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
        case .ready:
            if let timeline, !timeline.isComplete {
                let label = timeline.failures.isEmpty ? "已加载" : "未读完"
                return "\(repository.access.host) · \(label) \(items.count) / \(timeline.count) 项"
            }
            return "\(repository.access.host) · \(items.count) 项"
        case .failed: return "\(repository.access.host) · 图库读取失败"
        }
    }

    private var navRow: some View {
        HStack(spacing: Tv.Dimen.spaceS) {
            ForEach(homeLayout.tabs + [.settings]) { candidate in
                let isActive = tab == candidate
                Button { tab = candidate } label: {
                    Text(candidate.label)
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
                .disabled(timeline == nil || items.isEmpty)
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
            if let timeline {
                VStack(alignment: .leading, spacing: Tv.Dimen.spaceM) {
                    if case let .failed(message) = libraryState {
                        HStack(spacing: Tv.Dimen.spaceM) {
                            Text("图库刷新失败，正在显示上次加载的媒体 · \(message)").lineLimit(2)
                            retryButton(focus: $focusedId, key: "retry-gallery") { libraryReload += 1 }
                        }
                        .foregroundStyle(Tv.Color.textSecondary)
                    }
                    GalleryTab(
                        timeline: timeline, library: items, revision: libraryRevision,
                        focusedId: $focusedId, onOpen: openMedia, returnFocus: galleryReturnFocus,
                        prioritize: { priorityYear = $0 }, retry: { self.timeline?.retry($0) }
                    )
                }
            } else {
                loadedContent(libraryState, title: "图库", retry: { libraryReload += 1 }) { EmptyView() }
            }
        case .albums:
            albumContent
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
            loadedContent(timeline != nil ? .ready : libraryState, title: "图库", retry: { libraryReload += 1 }) {
                let available = favoriteItems
                if available.isEmpty, let timeline, !timeline.isComplete {
                    centered(Text("图库尚未读完，请在图库查看进度或重试"))
                } else {
                    FavoritesTab(items: available, focusedId: $focusedId, onOpen: openMedia)
                }
            }
        case .settings:
            SettingsTab(
                settings: settings, albums: albums, albumState: albumState,
                displayAlbumIDs: displaySelection, openAlbumPicker: $openAlbumPicker, openMusicPanel: $openMusicPanel,
                previewPhotos: displayPhotos, screensaverStatus: displayStatus, focusedId: $focusedId,
                onPreview: { if !displayLoading { showScreensaver() } },
                onCustomizeHome: { editingHome = true },
                onReloadAlbums: retryAlbums, onDisconnect: onDisconnect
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
        guard repository.isActive else { return }
        if collection.kind == .album, !albumCollections.contains(collection) { return }
        collectionReturnFocus = focusedId ?? "collection-\(collection.id)"
        openCollection = collection
    }

    private func openMedia(_ media: [MediaItem], _ index: Int) {
        guard media.indices.contains(index) else { return }
        galleryReturnFocus = nil
        viewerReturnFocus = "media-\(media[index].id)"
        viewerReturnIndex = index
        viewer = ViewerSession(items: media, index: index)
    }

    private func restoreViewerFocus() {
        touch()
        if let viewerReturnFocus, viewerReturnFocus.hasPrefix("family-"),
           !familyMemories.contains(where: { $0.id == viewerReturnFocus }) {
            focusedId = "family-albums"
        } else if tab == .favorites, let viewerReturnFocus {
            let remaining = favoriteItems
            let previousStillExists = remaining.contains { "media-\($0.id)" == viewerReturnFocus }
            let nearest = remaining.isEmpty ? nil : remaining[min(viewerReturnIndex, remaining.count - 1)]
            focusedId = previousStillExists ? viewerReturnFocus : nearest.map { "media-\($0.id)" } ?? "tab-收藏"
        } else {
            if tab == .gallery { galleryReturnFocus = viewerReturnFocus }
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
                    guard !editingHome, !screensaverActive, !showArtBook, !showPhonePhotos, !openAlbumPicker, !openMusicPanel,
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
        refreshAlbums()
    }

    private func loadLibrary() async {
        let revision = libraryReload
        guard timeline?.revision != revision else { return }
        libraryState = .loading
        do {
            let years = try await repository.galleryYears()
            guard repository.isActive, !Task.isCancelled, libraryReload == revision else { return }
            timeline = GalleryTimeline(revision: revision, years: years)
            items = []
            libraryRevision += 1
            libraryState = .ready
        } catch {
            guard repository.isActive, !Task.isCancelled else { return }
            let pending = await repository.hasPendingTwoFactor()
            guard repository.isActive, !Task.isCancelled, libraryReload == revision else { return }
            libraryState = .failed(pending ? "两步验证会话已过期，请断开后重新连接" : describe(error))
        }
    }

    private func loadYear(_ request: GalleryTimeline.Request) async {
        func publish(_ rows: [MediaItem], finished: Bool) throws {
            guard !Task.isCancelled, repository.isActive, timeline?.generation == request.generation else {
                throw CancellationError()
            }
            try timeline?.receive(rows, for: request, finished: finished)
            items = timeline?.items ?? []
            libraryRevision += 1
        }
        do {
            let result = try await repository.galleryYear(request.year) { try publish($0, finished: false) }
            try publish(result, finished: true)
        } catch {
            guard repository.isActive, !Task.isCancelled else { return }
            timeline?.fail(request, message: describe(error))
        }
    }

    private struct AlbumList {
        var cursor = AlbumCursor<Album>()
        var revision = 0
        var error: String?
        var paused = false
        var needsAction: Bool { error != nil || paused }

        mutating func resume() {
            error = nil
            paused = false
            revision += 1
        }
    }

    private var albums: [Album] {
        AlbumSource.merge(personal.cursor.items, shared.cursor.items, excluding: deniedAlbumIDs)
    }

    private func collectionDetail(_ collection: Collection) -> some View {
        CollectionDetailView(repository: repository, collection: collection, onAlbumDenied: denyAlbum) {
            openCollection?.id == collection.id && !deniedAlbumIDs.contains(collection.rawId)
        }
    }

    private func denyAlbum(_ id: String) {
        deniedAlbumIDs.insert(id)
        removeUnavailableAlbums([id])
    }

    private func removeUnavailableAlbums(_ ids: Set<String>) {
        guard !ids.isEmpty else { return }
        repository.removeCachedAlbums(ids)
        if let albumFocus, ids.contains(where: { albumFocus == "collection-album-\($0)" }) {
            self.albumFocus = nil
        }
        if let current = openCollection, current.kind == .album, ids.contains(current.rawId) {
            collectionReturnFocus = "refresh-albums"
            openCollection = nil
        }
        guard !displayAlbumIDs.isDisjoint(with: ids) else { return }
        // 使已批准的照片和仍在途的展示请求同时过期。其余获准的相册由新任务读取。
        approvedPhotos = nil
        displayRevision += 1
        screensaverActive = false
        if viewer?.slideshowTitle != nil { viewer = nil }
    }

    private var albumState: LoadState {
        if personal.needsAction { return .failed("我的相册未读完 · " + (personal.error ?? "继续加载")) }
        if shared.needsAction { return .failed("共享相册未读完 · " + (shared.error ?? "继续加载")) }
        return personal.cursor.isComplete && shared.cursor.isComplete ? .ready : .loading
    }

    private var albumContent: some View {
        VStack(alignment: .leading, spacing: Tv.Dimen.spaceM) {
            HStack(spacing: Tv.Dimen.spaceM) {
                HStack(spacing: Tv.Dimen.spaceM) {
                    Text("共 \(albums.count) 本").font(.system(size: Tv.Font.body))
                    albumStatus(.personal, state: $personal)
                    albumStatus(.shared, state: $shared)
                    Spacer()
                }
                .focusSection()
                retryButton("刷新", focus: $focusedId, key: "refresh-albums", action: refreshAlbums)
            }
            .foregroundStyle(Tv.Color.textSecondary)
            CollectionsTab(collections: albumCollections, focusedId: $focusedId,
                           emptyText: albumState == .ready ? "还没有相册" : "", onOpen: showCollection)
        }
    }

    @ViewBuilder
    private func albumStatus(_ source: AlbumSource, state: Binding<AlbumList>) -> some View {
        let current = state.wrappedValue
        if !current.cursor.isComplete {
            let label = current.needsAction ? "未读完" : "正在读取"
            Text("\(source.rawValue)\(label) · \(current.cursor.items.count) 本")
                .font(.system(size: Tv.Font.caption))
            if current.needsAction {
                retryButton(current.paused ? "继续加载" : "重试", focus: $focusedId, key: "retry-\(source.rawValue)") {
                    state.wrappedValue.resume()
                    focusedId = albumFocus ?? albumCollections.first.map { "collection-\($0.id)" } ?? "tab-\(tab.rawValue)"
                }
            }
        }
    }

    private func retryAlbums() {
        if personal.needsAction { personal.resume() }
        if shared.needsAction { shared.resume() }
    }

    private func refreshAlbums() {
        repository.clearAlbumCache()
        deniedAlbumIDs.removeAll()
        approvedPhotos = nil
        displayRevision += 1
        screensaverActive = false
        if viewer?.slideshowTitle != nil { viewer = nil }
        albumFocus = nil
        personal = AlbumList(revision: personal.revision + 1)
        shared = AlbumList(revision: shared.revision + 1)
    }

    private func loadAlbums(_ source: AlbumSource, state: Binding<AlbumList>) async {
        let revision = state.wrappedValue.revision
        guard !state.wrappedValue.needsAction else { return }
        var batch = AlbumBatch(start: state.wrappedValue.cursor.offset)
        do {
            while !state.wrappedValue.cursor.isComplete {
                let offset = state.wrappedValue.cursor.offset
                guard batch.canRequest(offset: offset) else { state.wrappedValue.paused = true; return }
                let page = try await repository.albumPage(source, offset: offset)
                guard repository.isActive, !Task.isCancelled, state.wrappedValue.revision == revision else { return }
                try state.wrappedValue.cursor.append(page)
            }
        } catch {
            guard repository.isActive, !Task.isCancelled, state.wrappedValue.revision == revision else { return }
            if albumAccessDenied(error) {
                let removed = state.wrappedValue.cursor.revoke()
                // 另一个来源仍可核实的相册保留，重试本来源时从第一页重新检查权限。
                removeUnavailableAlbums(removed.subtracting(albums.map(\.id)))
            }
            state.wrappedValue.error = describe(error)
        }
    }

    private struct TabRequest: Equatable {
        let tab: Tab
        let revision: Int
    }

    private func loadTab(_ requestedTab: Tab) async {
        func current() -> Bool { repository.isActive && !Task.isCancelled && tab == requestedTab }
        guard current(),
              [.folders, .people, .smart, .places].contains(requestedTab), tabStates[requestedTab] != .ready else { return }
        tabStates[requestedTab] = .loading
        do {
            switch requestedTab {
            case .folders:
                let loaded = try await repository.getFolders()
                guard current() else { return }
                folders = loaded
            case .people:
                let loaded = try await repository.getPeople()
                guard current() else { return }
                people = loaded
            case .smart:
                let loaded = try await repository.getSmartAlbums()
                guard current() else { return }
                smartAlbums = loaded
            case .places:
                let loaded = try await repository.getPlaces()
                guard current() else { return }
                places = loaded
            default: return
            }
            tabStates[requestedTab] = .ready
        } catch {
            guard current() else { return }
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
        // 共享列表加载失败时，已在个人列表核实的展示相册仍可使用。
        let available = displayAlbumIDs.subtracting(deniedAlbumIDs)
        let verified = available.isSubset(of: Set(personal.cursor.items.map(\.id)))
        return DisplaySource(albumIDs: available, albumState: verified ? .ready : albumState, revision: displayRevision)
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
        if !displayAlbumIDs.isDisjoint(with: deniedAlbumIDs) { return "部分展示相册已无法访问，请刷新相册" }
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
        var seen = Set<String>()
        var photos: [MediaItem] = []
        for album in albums where source.albumIDs.contains(album.id) {
            do {
                let media = try await repository.displayAlbumMedia(album)
                try Task.checkCancellation()
                guard repository.isActive, displaySource == source else { return }
                photos += media.filter { $0.type == .photo && seen.insert($0.id).inserted }
            } catch {
                guard repository.isActive, !Task.isCancelled, displaySource == source else { return }
                if albumAccessDenied(error) { denyAlbum(album.id) }
                else { displayLoadState = .failed(describe(error)) }
                return
            }
        }
        approvedPhotos = ApprovedPhotos(source: source, items: photos, memories: FamilyReview.build(from: photos))
        displayLoadState = .ready
    }

    private var familyMemories: [FamilyReview] {
        guard repository.isActive, let approvedPhotos, approvedPhotos.source == displaySource else { return [] }
        return approvedPhotos.memories
    }

    private var familySection: some View {
        FamilyReviewSection(
            memories: familyMemories,
            status: displayStatus, focus: $focusedId,
            chooseAlbums: {
                tab = .settings
                openAlbumPicker = true
                touch()
            },
            onRetry: {
                if case .failed = displaySource.albumState { retryAlbums() }
                else { displayRevision += 1 }
            },
            onPlay: { playbackID in
                guard let memory = familyMemories.first(where: { $0.playbackID == playbackID }) else { return }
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
    let timeline: GalleryTimeline
    let library: [MediaItem]
    let revision: Int
    var focusedId: FocusState<String?>.Binding
    var onOpen: ([MediaItem], Int) -> Void
    let returnFocus: String?
    var prioritize: (Int?) -> Void
    var retry: (Int?) -> Void

    @State private var year: Int?
    @State private var month: Int?
    @State private var day: Int?
    @State private var searching = false
    @State private var filter = GalleryFilter()
    @State private var results: [MediaItem] = []
    @State private var processed: SearchRequest?

    private struct SearchRequest: Equatable {
        let filter: GalleryFilter
        let generation: UUID
        let revision: Int
    }

    private var scope: Int? { searching ? filter.year : year }
    private var complete: Bool {
        if let scope { return timeline.complete.contains(scope) }
        return timeline.isComplete
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Tv.Dimen.spaceM) {
            if searching {
                searchControls
                coverage
                searchResults
            } else {
                HStack(spacing: Tv.Dimen.spaceM) {
                    if year != nil {
                        Button(action: goBack) { controlLabel(pathTitle, icon: "chevron.left") }
                            .buttonStyle(TvRemoteButtonStyle())
                            .focused(focusedId, equals: "gallery-back")
                            .tvFocus(focusedId.wrappedValue == "gallery-back")
                    }
                    Button {
                        searching = true
                        focusedId.wrappedValue = "gallery-query"
                    } label: {
                        controlLabel("查找", icon: "magnifyingglass")
                    }
                    .buttonStyle(TvRemoteButtonStyle())
                    .focused(focusedId, equals: "gallery-search")
                    .tvFocus(focusedId.wrappedValue == "gallery-search")
                }
                coverage
                ScrollView { calendarGrid.padding(.bottom, Tv.Dimen.spaceXl) }
            }
        }
        .onChange(of: scope, initial: true) { _, selected in prioritize(selected) }
        .onChange(of: timeline.revision) { _, _ in
            if let year, !timeline.years.contains(where: { $0.year == year }) {
                self.year = nil
                month = nil
                day = nil
            }
            if let selected = filter.year, !timeline.years.contains(where: { $0.year == selected }) {
                filter.year = nil
            }
        }
        .onExitCommand(perform: year != nil || searching ? exitLevel : nil)
    }

    @ViewBuilder
    private var coverage: some View {
        if !complete {
            let loaded = scope.map { timeline.media[$0]?.count ?? 0 } ?? library.count
            let total = timeline.years.first { $0.year == scope }?.count ?? timeline.count
            let name = scope.map { "\(String($0)) 年" } ?? "全部年份"
            HStack(spacing: Tv.Dimen.spaceM) {
                Text("\(name) · 已加载 \(loaded) / \(total) 项")
                if let failure = timeline.failure(in: scope) {
                    Text("未读完 · \(failure)").lineLimit(1)
                    retryButton(focus: focusedId, key: "retry-year") {
                        // 按钮随重试消失时，焦点留在当前筛选区。
                        focusedId.wrappedValue = searching ? "gallery-year" : "gallery-search"
                        retry(scope)
                    }
                } else {
                    Text("正在加载…")
                }
            }
            .font(.system(size: Tv.Font.caption))
            .foregroundStyle(Tv.Color.textSecondary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .focusSection()
        }
    }

    private var searchResults: some View {
        let changes = filter.year.map { timeline.updates[$0] ?? 0 } ?? revision
        let request = SearchRequest(filter: filter, generation: timeline.generation, revision: changes)
        let visible = processed?.filter == filter && processed?.generation == timeline.generation ? results : []
        return ScrollViewReader { proxy in
            ScrollView {
                Text(processed != request ? "正在查找…" :
                    (complete && visible.isEmpty ? "没有符合条件的媒体" : "已找到 \(visible.count) 项"))
                    .font(.system(size: Tv.Font.caption))
                    .foregroundStyle(Tv.Color.textSecondary)
                MediaGrid(items: visible, focusedId: focusedId, onOpen: onOpen)
                    .padding(.bottom, Tv.Dimen.spaceXl)
            }
            // 只剩一张照片时，它可能不在年份菜单的正下方。整行都可引导焦点进入结果。
            .focusSection()
            .task(id: request) {
                let candidates = request.filter.year.map { timeline.media[$0] ?? [] } ?? library
                let worker = Task.detached(priority: .userInitiated) {
                    request.filter.apply(to: candidates)
                }
                let matches = await withTaskCancellationHandler {
                    await worker.value
                } onCancel: { worker.cancel() }
                guard !Task.isCancelled, filter == request.filter else { return }
                let focus = focusedId.wrappedValue
                results = matches
                processed = request
                if let focus, focus.hasPrefix("media-"), matches.contains(where: { "media-\($0.id)" == focus }) {
                    proxy.scrollTo(focus)
                }
            }
            .onChange(of: returnFocus) { _, key in
                guard let key else { return }
                proxy.scrollTo(key, anchor: .center)
                focusedId.wrappedValue = key
            }
        }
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
                    ForEach(timeline.years) { group in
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
    private var calendarGrid: some View {
        if let year {
            let months = buckets(timeline.media[year] ?? [], component: .month)
            if let month, let monthItems = months[month] {
                let days = buckets(monthItems, component: .day)
                if let day, let photos = days[day] {
                    MediaGrid(items: photos, focusedId: focusedId, onOpen: onOpen)
                } else {
                    dates(days.keys.sorted(by: >), unit: "日", count: { days[$0]?.count ?? 0 }) { day = $0 }
                }
            } else {
                dates(months.keys.sorted(by: >), unit: "月", count: { months[$0]?.count ?? 0 }) { month = $0 }
            }
        } else if timeline.years.isEmpty {
            Text("图库为空")
        } else {
            dates(timeline.years.map(\.year), unit: "年", count: { key in
                timeline.years.first(where: { $0.year == key })?.count ?? 0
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
                .id("media-\(item.id)")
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
    let onAlbumDenied: (String) -> Void
    let isCurrentAlbum: () -> Bool

    @Environment(\.dismiss) private var dismiss
    @State private var viewer: HomeView.ViewerSession?
    @State private var viewerReturnFocus: String?
    @State private var children: [NasFolder] = []
    @State private var collectionMedia: [MediaItem] = []
    @State private var mediaGroups: [YearGroup] = []
    @State private var album = AlbumCursor<MediaItem>()
    @State private var albumPaused = false
    @State private var albumFocus: String?
    private var media: [MediaItem] { collection.kind == .album ? album.items : collectionMedia }
    @State private var state: LoadState = .loading
    @State private var revision = 0
    @FocusState private var focusedId: String?

    var body: some View {
        VStack(alignment: .leading, spacing: Tv.Dimen.spaceM) {
            header
            if collection.kind == .album {
                if !album.isComplete { albumProgress }
                if album.isComplete || !media.isEmpty { loadedMedia } else { Spacer() }
            } else {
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
        .onChange(of: media.count) { _, _ in mediaGroups = makeYearGroups(media) }
        .onChange(of: focusedId) { _, key in
            if let key, key.hasPrefix("media-") { albumFocus = key }
        }
        .task(id: revision) { await load() }
    }

    private var albumProgress: some View {
        HStack(spacing: Tv.Dimen.spaceM) {
            Text("已加载 \(album.items.count) 项")
            if albumPaused {
                retryButton("继续加载", focus: $focusedId, key: "album-more", action: resumeAlbum)
            } else if case let .failed(message) = state {
                Text("相册未读完 · \(message)").lineLimit(1)
                retryButton(focus: $focusedId, key: "album-retry", action: resumeAlbum)
            } else {
                Text("正在加载…")
            }
        }
        .font(.system(size: Tv.Font.caption))
        .foregroundStyle(Tv.Color.textSecondary)
        .frame(maxWidth: .infinity, alignment: .leading)
        .focusSection()
    }

    private func resumeAlbum() {
        state = .loading
        albumPaused = false
        revision += 1
        if let albumFocus { focusedId = albumFocus }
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
                    ForEach(mediaGroups) { group in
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
        guard state != .ready, !albumPaused else { return }
        if case .failed = state, collection.kind == .album { return }
        state = .loading
        do {
            let loaded: (children: [NasFolder], media: [MediaItem])
            switch collection.kind {
            case .album:
                var batch = AlbumBatch(start: album.offset)
                while !album.isComplete {
                    guard batch.canRequest(offset: album.offset) else { albumPaused = true; return }
                    let page = try await repository.albumMediaPage(albumId: collection.rawId, offset: album.offset)
                    guard repository.isActive, !Task.isCancelled, isCurrentAlbum() else { return }
                    try album.append(page, minimum: collection.itemCount)
                }
                repository.cacheCompleteAlbum(album, albumId: collection.rawId)
                state = .ready
                return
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
            collectionMedia = loaded.media
            state = .ready
        } catch {
            guard repository.isActive, !Task.isCancelled else { return }
            if collection.kind == .album, albumAccessDenied(error) {
                guard isCurrentAlbum() else { return }
                _ = album.revoke()
                mediaGroups = []
                viewer = nil
                onAlbumDenied(collection.rawId)
                return
            }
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
    @Binding var openMusicPanel: Bool
    let previewPhotos: [MediaItem]
    let screensaverStatus: String
    var focusedId: FocusState<String?>.Binding
    var onPreview: () -> Void
    var onCustomizeHome: () -> Void
    @AppStorage("showProgressOnStart") private var showProgressOnStart = true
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
        .sheet(isPresented: $openMusicPanel, onDismiss: {
            focusedId.wrappedValue = "setting-选择配乐与试听"
        }) { MusicPanel() }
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
                        HStack(spacing: Tv.Dimen.spaceM) {
                            Text(message).lineLimit(1)
                            retryButton(focus: $pickerFocus, key: "retry-albums", action: onReloadAlbums)
                        }
                    case .ready:
                        if albums.isEmpty { Text("暂无相册") }
                    }
                    LazyVStack(alignment: .leading, spacing: Tv.Dimen.spaceM) {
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
                row("自定义首页", value: "显示与排序", action: onCustomizeHome)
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
                row("照片画质", value: settings.playback.photoQuality.title) {
                    settings.playback.photoQuality = settings.playback.photoQuality.next
                }
                row("照片转场", value: settings.playback.photoMotion.title) {
                    settings.playback.photoMotion = settings.playback.photoMotion.next
                }
                row("放映停留", value: "\(settings.playback.photoIntervalSec) 秒") {
                    let durations = [3, 5, 10, 15, 30, 60]
                    settings.playback.photoIntervalSec =
                        durations.first { $0 > settings.playback.photoIntervalSec } ?? durations[0]
                }
                row("开播显示进度", value: showProgressOnStart ? "开" : "关") { showProgressOnStart.toggle() }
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
                row("选择配乐与试听", value: settings.screensaver.musicTrack.title) { openMusicPanel = true }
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
            SettingsSummary(title: "背景音乐", text: "可以试听内置的《晨光》《微风》，或使用最新上传的音乐。选择手机上传后，可通过同一局域网添加自己的音乐。")
        case .connection:
            SettingsSummary(title: "飞牛 NAS", text: "当前账号只读取有权限的相册。可以返回连接页更换账号。")
        case .about:
            SettingsSummary(title: "NAS Photo TV", text: "在 Apple TV 上看飞牛相册。")
        }
    }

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
