import Foundation

enum AlbumSource: String, CaseIterable {
    case personal = "我的相册"
    case shared = "共享相册"

    static func merge(_ personal: [Album], _ shared: [Album], excluding denied: Set<String> = []) -> [Album] {
        // 目录请求可能比详情的拒绝响应更晚到达。下次主动刷新前不恢复这些相册。
        var ids = denied
        return (personal + shared).filter { ids.insert($0.id).inserted }
    }

    static func accessDenied(status: Int?, message: String?, businessCode: Int? = nil) -> Bool {
        let denied = [401, 403, 404, 410]
        if let status { return denied.contains(status) }
        // HTTP 成功也可能携带业务错误。保留错误码判定，兼容旧版仅通过文案表达的拒绝。
        if let businessCode, denied.contains(businessCode) || businessCode == 5001 { return true }
        guard let message = message?.lowercased() else { return false }
        return [
            "无权", "没有权限", "权限不足", "无访问权限", "拒绝访问", "取消分享", "取消共享",
            "已撤销", "不存在", "已失效", "已删除", "permission denied", "forbidden", "not found",
            "code 401", "code 403", "code 404", "code 410",
        ].contains { message.contains($0) }
    }
}

struct AlbumPage<Item> {
    let rows: [Item]
    let total: Int?

    init(_ response: Json, parse: (Json) -> Item?) throws {
        let reported = response.int("total", -1)
        // 部分版本未返回 total，或在有内容时返回 0。此时读到空页才能确认结束。
        total = reported > 0 ? reported : nil
        if response.raw["list"] == nil, reported == 0 {
            rows = []
            return
        }
        guard let list = response.raw["list"] as? [[String: Any]] else {
            throw PagingError("响应缺少有效列表")
        }
        rows = try list.map {
            guard let item = parse(Json($0)) else { throw PagingError("列表中有无法识别的项目") }
            return item
        }
    }
}

struct PagingError: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

/// 每个列表和每本相册使用独立游标。整页验证通过才推进，重试保留最后确认的位置。
struct AlbumCursor<Item: Identifiable> {
    private(set) var offset = 0
    private(set) var items: [Item] = []
    private(set) var isComplete = false
    private(set) var total: Int?
    private var ids = Set<Item.ID>()

    /// 仅在明确拒绝访问时丢弃已读页及断点，返回需要撤下的 ID。
    mutating func revoke() -> Set<Item.ID> {
        let removed = ids
        self = Self()
        return removed
    }

    mutating func append(_ page: AlbumPage<Item>, minimum: Int = 0) throws {
        guard !isComplete else { return }
        if let total, let reported = page.total, total != reported {
            throw PagingError("相册数量已变化，请刷新")
        }
        let expected = page.total ?? total
        var seen = Set<Item.ID>()
        let additions = page.rows.filter { !ids.contains($0.id) && seen.insert($0.id).inserted }
        if !page.rows.isEmpty && additions.isEmpty {
            throw PagingError("收到重复页，已暂停读取")
        }
        let count = items.count + additions.count
        if let expected, count > expected { throw PagingError("返回数量超过相册总数，请刷新") }
        let finished = page.rows.isEmpty || count == expected
        let required = max(minimum, expected ?? 0)
        if finished && count < required {
            throw PagingError("只读到 \(count) 项，少于预期的 \(required) 项")
        }
        total = expected
        ids.formUnion(seen)
        items.append(contentsOf: additions)
        offset += page.rows.count
        isComplete = finished
    }
}

/// 按原始行数和请求次数双重限流。到达批次边界只暂停，不能标记为完整。
struct AlbumBatch {
    let start: Int
    var requests = 0

    mutating func canRequest(offset: Int) -> Bool {
        guard offset - start < 20_000, requests < 500 else { return false }
        requests += 1
        return true
    }
}
