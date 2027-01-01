import Foundation

enum HomeTab: String, CaseIterable, Identifiable {
    case smart = "回忆", gallery = "图库", albums = "相册", folders = "文件夹"
    case people = "人物", places = "地点", favorites = "收藏", settings = "设置"
    var id: String { rawValue }
    var label: String { self == .gallery ? "时间" : rawValue }
}

/// 只记住顶栏的顺序和开关，不保存任何人物、地点或相册数据。设置入口不可隐藏。
struct HomeLayout: Equatable {
    private(set) var order: [HomeTab] = []
    private(set) var visible = Set<HomeTab>()
    var tabs: [HomeTab] { order.filter { visible.contains($0) } }
    var first: HomeTab { tabs.first ?? .smart }

    init(stored: [String]? = nil) {
        let available = HomeTab.allCases.filter { $0 != .settings }
        for key in stored ?? [] {
            let hidden = key.hasPrefix("-")
            let name = hidden ? String(key.dropFirst()) : key
            guard let tab = HomeTab(rawValue: name), tab != .settings, !order.contains(tab) else { continue }
            order.append(tab)
            if !hidden { visible.insert(tab) }
        }
        if visible.isEmpty {
            order = available
            visible = Set(available)
        } else {
            order += available.filter { !order.contains($0) }
        }
    }

    var encoded: [String] { order.map { (visible.contains($0) ? "" : "-") + $0.rawValue } }

    @discardableResult mutating func toggle(_ tab: HomeTab) -> Bool {
        guard order.contains(tab) else { return false }
        if visible.contains(tab) {
            guard visible.count > 1 else { return false }
            visible.remove(tab)
        } else {
            visible.insert(tab)
        }
        return true
    }

    mutating func move(_ tab: HomeTab, by offset: Int) {
        let shown = tabs
        guard let index = shown.firstIndex(of: tab), offset == -1 || offset == 1,
              shown.indices.contains(index + offset),
              let a = order.firstIndex(of: tab), let b = order.firstIndex(of: shown[index + offset]) else { return }
        order.swapAt(a, b)
    }

    static func load(owner: String, defaults: UserDefaults = .standard) -> Self {
        Self(stored: defaults.stringArray(forKey: "home.layout." + owner))
    }

    func save(owner: String, defaults: UserDefaults = .standard) {
        defaults.set(encoded, forKey: "home.layout." + owner)
    }
}
