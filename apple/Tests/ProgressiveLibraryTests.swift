// macOS 独立 Swift 检查，使用合成响应，无网络和账号依赖。运行方式见 apple/README.md。
import Foundation

@main
struct ProgressiveLibraryTests {
    static func mustFail(_ body: () throws -> Void) {
        do { try body(); fatalError("不完整的分页被误判为成功") }
        catch { precondition(error is PagingError) }
    }

    static func page(_ ids: [Int], total: Int? = nil) throws -> AlbumPage<Album> {
        var data: [String: Any] = ["list": ids.map { ["albumId": $0] }]
        if let total { data["total"] = String(total) }
        return try AlbumPage(Json(data)) { row in
            Album(id: row.string("albumId"), name: "", coverUrl: "", itemCount: 0, subtitle: "")
        }
    }

    static func albumLists() throws {
        var own = AlbumCursor<Album>()
        var shared = AlbumCursor<Album>()
        for first in stride(from: 1, through: 301, by: 50) {
            let ids = Array(first...min(first + 49, 301))
            try own.append(page(ids, total: 301))
            if first == 1 { try shared.append(page(ids.map { $0 + 300 })) }
        }
        precondition(own.isComplete && own.items.last?.id == "301")
        precondition(!shared.isComplete && shared.offset == 50 && shared.items.count == 50)
        // 共享第二页中断，恢复时从共享游标继续，个人列表不再请求。
        while shared.offset < 301 {
            let first = shared.offset + 301
            try shared.append(page(Array(first...min(first + 49, 601)), total: 0))
        }
        precondition(!shared.isComplete)
        try shared.append(page([]))
        let all = AlbumSource.merge(own.items, shared.items)
        precondition(shared.isComplete && shared.items.count == 301 && all.count == 601)
        precondition(all.last?.id == "601" && Set(all.map(\.id)).count == all.count)
        precondition(!AlbumSource.merge(own.items, []).contains { $0.id == "601" })

        var overlap = AlbumCursor<Album>()
        try overlap.append(page([1, 2], total: 5))
        try overlap.append(page([2, 3]))
        precondition(overlap.offset == 4 && overlap.items.count == 3)
        mustFail { try overlap.append(page([2, 3])) }
        mustFail { try overlap.append(page([])) }
        mustFail { try overlap.append(page([4], total: 6)) }
        precondition(!overlap.isComplete && overlap.offset == 4 && overlap.items.count == 3)
        try overlap.append(page([4, 5]))
        precondition(overlap.isComplete && overlap.offset == 6 && overlap.items.count == 5)
        mustFail { _ = try AlbumPage<Album>(Json(["total": 1])) { _ in nil } }
        mustFail { _ = try AlbumPage<Album>(Json(["list": [["invalid": 1]]])) { _ in nil } }
        print("A-01/A-02 个人与共享分页、短页、缺总数、重叠、撤权合并与失败游标通过")
    }

    static func revokedAlbums() throws {
        var own = AlbumCursor<Album>()
        var shared = AlbumCursor<Album>()
        try own.append(page([1, 2], total: 2))
        try shared.append(page([2, 3], total: 4))
        for status in [401, 403, 404, 410] {
            precondition(AlbumSource.accessDenied(status: status, message: nil))
        }
        precondition(AlbumSource.accessDenied(status: nil, message: "该相册已取消共享"))
        precondition(AlbumSource.accessDenied(status: nil, message: "业务请求失败（code 403）"))
        precondition(!AlbumSource.accessDenied(status: 503, message: nil))
        precondition(!AlbumSource.accessDenied(status: nil, message: "连接超时"))
        // 目录拒绝时丢弃该来源的断点，重试可读到新列表，同 ID 的个人相册仍正常。
        let removed = shared.revoke()
        precondition(removed == ["2", "3"] && shared.offset == 0 && shared.items.isEmpty)
        precondition(removed.subtracting(own.items.map(\.id)) == ["3"])
        try shared.append(page([2, 4], total: 2))
        // 详情或展示相册拒绝后，较晚返回的目录仍可能携带旧封面。
        let denied: Set<String> = ["4"]
        let visible = AlbumSource.merge(own.items, shared.items, excluding: denied)
        precondition(visible.map(\.id) == ["1", "2"])
        precondition(AlbumSource.merge(own.items, shared.items).map(\.id) == ["1", "2", "4"])
        var detail = AlbumCursor<MediaItem>()
        try detail.append(AlbumPage(Json(["list": [["id": 5]]])) { photo($0.string("id")) })
        _ = detail.revoke()
        precondition(detail.offset == 0 && !detail.isComplete && detail.items.isEmpty)
        print("A-02 权限拒绝、丢弃断点、失效封面与重新核验通过")
    }

    static func largeAlbum() throws {
        var cursor = AlbumCursor<MediaItem>()
        var batch = AlbumBatch(start: 0)
        while batch.canRequest(offset: cursor.offset) {
            let ids = (cursor.offset + 1)...(cursor.offset + 500)
            let page = try AlbumPage(Json(["list": ids.map { ["id": $0] }, "total": 20_001])) {
                photo($0.string("id"))
            }
            try cursor.append(page)
        }
        precondition(!cursor.isComplete && cursor.offset == 20_000)
        var next = AlbumBatch(start: cursor.offset)
        precondition(next.canRequest(offset: cursor.offset))
        mustFail { try cursor.append(AlbumPage(Json(["list": []])) { _ in nil }) }
        try cursor.append(AlbumPage(Json(["list": [["id": 20_001]]])) { photo($0.string("id")) })
        precondition(cursor.isComplete && cursor.items.last?.id == "20001")
        precondition(Set(cursor.items.map(\.id)).count == 20_001)
        var stale = AlbumCursor<Album>()
        try stale.append(page([1]), minimum: 2)
        do {
            try stale.append(page([]), minimum: 2)
            fatalError("提前空页被误判为读取完成")
        } catch let error as PagingError {
            precondition(error.message == "只读到 1 项，少于预期的 2 项")
        }
        precondition(!stale.isComplete && stale.offset == 1)
        print("A-03 单册 20,001 项、批次续读、提前空页与数量校验通过")
    }

    static func photo(_ id: String, year: Int = 2015, type: MediaType = .photo) -> MediaItem {
        let date = Calendar.current.date(from: DateComponents(year: year, month: 1, day: 1))
        return MediaItem(id: id, title: "旅行" + id, type: type, url: "photo", thumbnailUrl: "", isLive: false,
                         liveUrl: "", dateTaken: date, durationMs: 0, sizeBytes: 1, resolution: "", albumId: "",
                         starred: false, ext: type == .photo ? "jpg" : "mp4")
    }

    static func years() throws {
        let rows = [2015, 2026, 2015, 2023].map {
            Json(["year": $0, "month": 1, "day": 1, "itemCount": $0 == 2015 ? 2 : 1])
        }
        let years = try GalleryYear.parse(rows)
        precondition(years.map(\.year) == [2026, 2023, 2015])
        var gallery = GalleryTimeline(revision: 1, years: years)
        let delayed = gallery.background(excluding: nil)!
        let target = gallery.priority(2015)!
        precondition(delayed.year.year == 2026 && gallery.background(excluding: 2015) == delayed)
        precondition(gallery.priority(2023)?.year.year == 2023)
        let old = photo("1"), video = photo("2", type: .video)
        try gallery.receive([old], for: target, finished: false)
        gallery.fail(target, message: "中断")
        precondition(gallery.failure(in: 2015) != nil && gallery.items == [old] && gallery.priority(2015) == nil)
        gallery.retry(2015)
        precondition(gallery.priority(2015) == target && gallery.failure(in: 2015) == nil)
        mustFail { try gallery.receive([old], for: target, finished: true) }
        try gallery.receive([old, video], for: target, finished: true)
        precondition(gallery.complete.contains(2015) && !gallery.isComplete)
        let query = GalleryFilter(query: "旅行", year: 2015, kind: .photo)
        precondition(query.apply(to: gallery.items) == [old])
        precondition(GalleryFilter(query: ".mp4", year: 2015, kind: .video).apply(to: gallery.items) == [video])
        mustFail { try gallery.receive([old], for: delayed, finished: true) }
        try gallery.receive([photo("4", year: 2026)], for: delayed, finished: true)
        let last = gallery.background(excluding: nil)!
        try gallery.receive([photo("3", year: 2023)], for: last, finished: true)
        precondition(gallery.isComplete && gallery.count == 4 && gallery.items.map(\.id) == ["4", "3", "1", "2"])
        precondition(query.apply(to: gallery.items) == [old])
        var changed = GalleryTimeline(revision: 1, years: years)
        try changed.receive([old, video], for: target, finished: true)
        changed.fail(target, message: "过期响应")
        precondition(changed.items.isEmpty && changed.failure(in: nil) == nil)
        print("Y-01/Y-02/Y-03 指定年份、断网续查、范围筛选、合并顺序与过期响应通过")
    }

    static func main() throws {
        try albumLists()
        try revokedAlbums()
        try largeAlbum()
        try years()
    }
}
