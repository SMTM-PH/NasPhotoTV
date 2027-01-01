import Foundation
import ImageIO
import UniformTypeIdentifiers

struct PhonePhoto {
    let name: String
    let mime: String
    let data: Data
    let thumbnail: CGImage

    init(data: Data) throws {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let type = CGImageSourceGetType(source),
              let ext = UTType(type as String)?.preferredFilenameExtension?.lowercased(),
              ["jpg", "jpeg", "png", "webp", "heic", "heif"].contains(ext),
              let mime = UTType(type as String)?.preferredMIMEType,
              let thumbnail = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                  kCGImageSourceCreateThumbnailFromImageAlways: true,
                  kCGImageSourceCreateThumbnailWithTransform: true,
                  kCGImageSourceThumbnailMaxPixelSize: 900,
              ] as CFDictionary) else {
            throw FnOsError("请选择有效的 JPG、PNG、WebP 或 HEIC 照片")
        }
        self.data = data
        self.mime = mime
        name = "NASPhotoTV_\(UUID().uuidString.lowercased()).\(ext)"
        self.thumbnail = thumbnail
    }
}

struct FnOsPhotoImportUncertain: LocalizedError {
    var errorDescription: String? { "原图已上传，飞牛入库结果待确认，请先检查相册再重试" }
}

enum PhotoImportReceipt {
    /// 单张入库必须取得明确业务码和该张照片的结果。残缺的回执不能当作失败后直接重发。
    static func validate(_ result: Json, originalName: String) throws {
        let code: Int?
        switch result.raw["code"] ?? result.raw["errno"] {
        case let number as NSNumber where CFGetTypeID(number) != CFBooleanGetTypeID():
            code = Int(exactly: number)
        case let text as String:
            code = Int(text)
        default:
            code = nil
        }
        guard let code else { throw FnOsPhotoImportUncertain() }
        guard code == 0 else { throw FnOsError("飞牛未能将照片加入相册（代码 \(code)）") }
        let entries = result.raw["data"] is [Any] ? result.array("data") : result.dict("data").array("list")
        guard entries.count == 1, let entry = entries.first, !entry.isEmpty else {
            throw FnOsPhotoImportUncertain()
        }
        if let name = entry.raw["original_name"], name as? String != originalName {
            throw FnOsPhotoImportUncertain()
        }
        switch entry.raw["error"] {
        case nil:
            guard entry.raw["original_name"] != nil else { throw FnOsPhotoImportUncertain() }
            return
        case is NSNull:
            return
        case let number as NSNumber:
            if number.doubleValue == 0 { return }
        case let message as String:
            let text = message.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if text.isEmpty { return }
            if text == "0" || text == "false" { throw FnOsPhotoImportUncertain() }
        default:
            throw FnOsPhotoImportUncertain()
        }
        throw FnOsError("飞牛拒绝将上传的照片加入相册")
    }
}
