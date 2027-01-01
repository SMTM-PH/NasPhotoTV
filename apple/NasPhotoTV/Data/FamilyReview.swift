import Foundation

struct FamilyReview: Identifiable {
    let id: String
    // 焦点 ID 跨刷新保持不变，播放请求只能引用本次核验后生成的卡片。
    let playbackID = UUID()
    let title: String
    let items: [MediaItem]

    static func build(from authorizedPhotos: [MediaItem], now: Date = .now, calendar: Calendar = .current) -> [Self] {
        let target = calendar.dateComponents([.year, .month, .day], from: now)
        guard let targetYear = target.year else { return [] }
        var seen = Set<String>()
        var sameDay: [MediaItem] = []
        var sameMonth: [MediaItem] = []

        for item in authorizedPhotos {
            guard item.type == .photo, let date = item.dateTaken, !item.url.isEmpty else { continue }
            let components = calendar.dateComponents([.year, .month, .day], from: date)
            guard let year = components.year, year < targetYear, components.month == target.month,
                  seen.insert(item.id).inserted else { continue }
            if components.day == target.day {
                sameDay.append(item)
            } else {
                sameMonth.append(item)
            }
        }

        func newestFirst(_ left: MediaItem, _ right: MediaItem) -> Bool {
            let leftDate = left.dateTaken ?? .distantPast
            let rightDate = right.dateTaken ?? .distantPast
            return leftDate == rightDate ? left.id < right.id : leftDate > rightDate
        }

        return [
            Self(id: "family-today", title: "往年今日", items: sameDay.sorted(by: newestFirst)),
            Self(id: "family-month", title: "往年这个月", items: sameMonth.sorted(by: newestFirst)),
        ].filter { !$0.items.isEmpty }
    }
}
