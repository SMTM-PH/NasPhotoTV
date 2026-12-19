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

        return items.filter { item in
            guard !Task.isCancelled, kind.includes(item.type) else { return false }
            if let year, item.dateTaken.map({ calendar.component(.year, from: $0) }) != year { return false }
            return term.isEmpty
                || item.title.localizedStandardContains(term)
                || item.ext.caseInsensitiveCompare(extensionTerm) == .orderedSame
                || (searchesDate && item.dateTaken.map { dateFormatter.string(from: $0).contains(dateTerm) } == true)
        }
    }
}
