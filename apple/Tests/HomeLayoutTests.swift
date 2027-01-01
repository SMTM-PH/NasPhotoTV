import Foundation

@main enum HomeLayoutTests {
    static func main() {
        let suite = "NasPhotoTV.layout-test." + UUID().uuidString
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        var layout = HomeLayout()
        precondition(layout.first == .smart && !layout.tabs.contains(.settings))
        for item in [HomeTab.folders, .albums, .smart] { layout.toggle(item) }
        layout.move(.people, by: -1)
        precondition(layout.tabs == [.people, .gallery, .places, .favorites])
        layout.move(.people, by: -1)
        layout.move(.albums, by: 1)
        layout.save(owner: "a", defaults: defaults)
        precondition(HomeLayout.load(owner: "a", defaults: defaults) == layout)
        precondition(HomeLayout.load(owner: "b", defaults: defaults) == HomeLayout())
        for item in layout.tabs.dropFirst() { layout.toggle(item) }
        precondition(!layout.toggle(.people) && !layout.toggle(.settings))
        precondition(layout.tabs == [.people])
        precondition(HomeLayout(stored: ["设置", "?", "-回忆"]) == HomeLayout())
        precondition(HomeLayout(stored: ["地点","地点","设置"]).tabs == [.places])
        print("tvOS home layout checks passed")
    }
}
