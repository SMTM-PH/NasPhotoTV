import Foundation

struct GalleryFilter: Equatable {
    enum Kind: String, CaseIterable {
        case all = "全部类型"
        case photo = "照片"
        case video = "视频"

        func includes(_ type: MediaType) -> Bool {
            switch self {
            case .all: return true
            case .photo: return type == .photo
            case .video: return type == .video
            }
        }
    }

    var query = ""
    var year: Int?
    var kind: Kind = .all

    func apply(to items: [MediaItem], calendar: Calendar = .current) -> [MediaItem] {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if term.isEmpty, year == nil, kind == .all { return Task.isCancelled ? [] : items }
        let extensionTerm = term.hasPrefix(".") ? String(term.dropFirst()) : term
        let normalizedDate = term
            .replacingOccurrences(of: "年", with: "-")
            .replacingOccurrences(of: "月", with: "-")
            .trimmingCharacters(in: CharacterSet(charactersIn: "日-"))
        let dateParts = normalizedDate.split(separator: "-")
        let searchesDate = normalizedDate.first?.isNumber == true
            && normalizedDate.allSatisfy { $0.isNumber || $0 == "-" }
        let dateTerm = (searchesDate && dateParts.first?.count == 4
            ? dateParts.enumerated().map { index, component in
                index > 0 && component.count == 1 ? "0" + component : String(component)
            }.joined(separator: "-") : normalizedDate)
        let dateFormatter = DateFormatter()
        dateFormatter.locale = Locale(identifier: "en_US_POSIX")
        dateFormatter.calendar = calendar
        dateFormatter.timeZone = calendar.timeZone
        dateFormatter.dateFormat = "yyyy-MM-dd"

        // 完整的年、月、日可直接比较区间。片段查询仍按原有日期子串规则匹配。
        let interval: DateInterval? = {
            guard searchesDate, dateParts.first?.count == 4, calendar.identifier == .gregorian else { return nil }
            let unit: Calendar.Component, suffix: String
            switch dateParts.count {
            case 1: (unit, suffix) = (.year, "-01-01")
            case 2: (unit, suffix) = (.month, "-01")
            case 3: (unit, suffix) = (.day, "")
            default: return nil
            }
            let firstDay = dateTerm + suffix
            guard let start = dateFormatter.date(from: firstDay),
                  dateFormatter.string(from: start) == firstDay else { return nil }
            return calendar.dateInterval(of: unit, for: start)
        }()

        return items.filter { item in
            guard !Task.isCancelled, kind.includes(item.type) else { return false }
            if let year, item.dateTaken.map({ calendar.component(.year, from: $0) }) != year { return false }
            if term.isEmpty { return true }
            if let interval, let date = item.dateTaken, date >= interval.start, date < interval.end { return true }
            return item.ext.caseInsensitiveCompare(extensionTerm) == .orderedSame
                || item.title.localizedStandardContains(term)
                || (interval == nil && searchesDate && item.dateTaken.map { dateFormatter.string(from: $0).contains(dateTerm) } == true)
        }
    }
}
