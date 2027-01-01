import Foundation

/// 飞牛传来的拍摄时间只取当地公历日期，与时间线按日统计的口径一致。
struct GalleryDate {
    private let calendar: Calendar
    private let formatter: DateFormatter

    init(timeZone: TimeZone = .current) {
        var local = Calendar(identifier: .gregorian)
        local.timeZone = timeZone
        calendar = local

        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = timeZone
        formatter.dateFormat = "yyyy-MM-dd"
        self.formatter = formatter
    }

    func parse(_ raw: String) -> Date? {
        let head = raw.trimmingCharacters(in: .whitespaces).prefix(10)
        guard head.count == 10 else { return nil }
        // 每页有数百条日期。常规格式直接拆分并验证，避免逐项调用 DateFormatter 解析。
        let parts = head.split(omittingEmptySubsequences: false) { $0 == "-" || $0 == ":" }
        if parts.count == 3, parts[0].count == 4, parts[1].count == 2, parts[2].count == 2,
           !head.contains("+"), let year = Int(parts[0]), let month = Int(parts[1]), let day = Int(parts[2]) {
            let fields = DateComponents(year: year, month: month, day: day)
            guard fields.isValidDate(in: calendar) else { return nil }
            return calendar.date(from: fields)
        }
        return formatter.date(from: head.replacingOccurrences(of: ":", with: "-"))
    }

    func key(_ date: Date?) -> String {
        guard let date else { return "" }
        return formatter.string(from: date).replacingOccurrences(of: "-", with: ":")
    }
}

struct GalleryYear: Identifiable, Equatable {
    let year: Int
    let days: [String: Int]
    let count: Int
    var id: Int { year }

    static func parse(_ rows: [Json]) throws -> [Self] {
        var days: [Int: [String: Int]] = [:]
        let calendar = Calendar(identifier: .gregorian)
        for day in rows {
            let year = day.int("year")
            let month = day.int("month")
            let date = day.int("day")
            let count = day.int("itemCount", -1)
            let components = DateComponents(year: year, month: month, day: date)
            guard (1...9999).contains(year), components.isValidDate(in: calendar), count >= 0 else {
                throw PagingError("图库时间线包含无效日期或数量")
            }
            if count > 0 {
                let key = String(format: "%04d:%02d:%02d", year, month, date)
                days[year, default: [:]][key] = max(days[year]?[key] ?? 0, count)
            }
        }
        return days.keys.sorted(by: >).map { year in
            let dates = days[year] ?? [:]
            return Self(year: year, days: dates, count: dates.values.reduce(0, +))
        }
    }
}

/// 普通后台请求与用户点选年份分别调度。同次加载的年份按拍摄时间归并，和响应先后无关。
struct GalleryTimeline {
    struct Request: Equatable {
        let generation: UUID
        let year: GalleryYear
    }

    // 不同连接的初始 revision 都是 0，必须额外区分时间线实例。
    let generation = UUID()
    let revision: Int
    let years: [GalleryYear]
    private(set) var media: [Int: [MediaItem]] = [:]
    private(set) var complete = Set<Int>()
    private(set) var failures: [Int: String] = [:]
    private(set) var updates: [Int: Int] = [:]
    private var owners: [String: Int] = [:]

    init(revision: Int, years: [GalleryYear]) {
        self.revision = revision
        self.years = years
    }

    var count: Int { years.reduce(0) { $0 + $1.count } }
    var items: [MediaItem] { years.flatMap { media[$0.year] ?? [] } }
    var isComplete: Bool { complete.count == years.count }

    private func pending(_ year: GalleryYear) -> Bool {
        !complete.contains(year.year) && failures[year.year] == nil
    }

    func background(excluding preferred: Int?) -> Request? {
        years.first { $0.year != preferred && pending($0) }.map { Request(generation: generation, year: $0) }
    }

    func priority(_ year: Int?) -> Request? {
        guard let year, let target = years.first(where: { $0.year == year }),
              pending(target) else { return nil }
        return Request(generation: generation, year: target)
    }

    func failure(in year: Int?) -> String? {
        if let year { return failures[year] }
        return years.compactMap { failures[$0.year] }.first
    }

    mutating func retry(_ year: Int?) {
        if let year { failures[year] = nil } else { failures.removeAll() }
    }

    mutating func fail(_ request: Request, message: String) {
        guard request.generation == generation, pending(request.year) else { return }
        failures[request.year.year] = message
    }

    mutating func receive(_ rows: [MediaItem], for request: Request, finished: Bool) throws {
        let year = request.year.year
        guard request.generation == generation, pending(request.year) else { return }
        if rows.count > request.year.count || (finished && rows.count != request.year.count) {
            throw PagingError("该年数量不符，请重试")
        }
        // 重试中已确认的照片仍可打开，直至拿到更完整的快照。
        if !finished && rows.count <= (media[year]?.count ?? 0) { return }
        var seen = Set<String>()
        for item in rows {
            guard seen.insert(item.id).inserted, owners[item.id] == nil || owners[item.id] == year else {
                throw PagingError("图库包含重复项目，请重试")
            }
        }
        for item in media[year] ?? [] { owners[item.id] = nil }
        for item in rows { owners[item.id] = year }
        media[year] = rows
        updates[year, default: 0] += 1
        if finished { complete.insert(year) }
    }
}
