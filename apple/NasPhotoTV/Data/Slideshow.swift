import Foundation

enum PhotoQuality: String, Codable {
    case original, thumbnail

    var title: String { self == .original ? "原图" : "缩略图" }
    var next: Self { self == .original ? .thumbnail : .original }

    func url(for item: MediaItem) -> String {
        self == .thumbnail && item.type == .photo ? item.thumbnailUrl : item.url
    }
}

enum SlideshowTrack: String, CaseIterable, Codable {
    case dawn, breeze, latest

    var title: String {
        switch self {
        case .dawn: return "晨光 · 钢琴"
        case .breeze: return "微风 · 吉他"
        case .latest: return "最新上传"
        }
    }

    func url(latest: @autoclosure () -> URL?, bundle: Bundle = .main) -> URL? {
        switch self {
        case .dawn: return bundle.url(forResource: "slide_dawn", withExtension: "m4a")
        case .breeze: return bundle.url(forResource: "slide_breeze", withExtension: "m4a")
        case .latest: return latest()
        }
    }
}

enum SlideshowMotion: String, CaseIterable, Codable {
    case dissolve, slide, cut, random, pushIn, reveal, pullBack
    var title: String {
        switch self {
        case .dissolve: return "叠化"
        case .slide: return "横向推移"
        case .cut: return "直接切换"
        case .random: return "随机变化"
        case .pushIn: return "叠化推近"
        case .reveal: return "向上揭幕"
        case .pullBack: return "镜头拉远"
        }
    }

    var next: Self {
        let index = Self.allCases.firstIndex(of: self) ?? 0
        return Self.allCases[(index + 1) % Self.allCases.count]
    }
}

/// 只在下一张照片就绪后取一个动效，暂停和恢复时沿用本轮剩余顺序。
struct SlideshowTransitions {
    private var remaining: [SlideshowMotion] = []
    private var previous: SlideshowMotion?

    mutating func next(for selection: SlideshowMotion) -> SlideshowMotion {
        guard selection == .random else { return selection }
        if remaining.isEmpty {
            remaining = SlideshowMotion.allCases.filter { $0 != .cut && $0 != .random }.shuffled()
            if remaining.first == previous, remaining.count > 1 {
                remaining.swapAt(0, Int.random(in: 1..<remaining.count))
            }
        }
        let motion = remaining.removeFirst()
        previous = motion
        return motion
    }
}
