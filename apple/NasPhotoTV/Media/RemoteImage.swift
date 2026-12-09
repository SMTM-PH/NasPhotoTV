import SwiftUI
import UIKit

final class NasImageCache: NSCache<NSString, UIImage> {
    override init() {
        super.init()
        totalCostLimit = 256 * 1024 * 1024
    }
}

extension EnvironmentValues {
    @Entry var nasTransport: FnOsTransport?
}

/// 带鉴权的远程图片加载（对应 Android 端 Coil + FnOsTransport 注入链路）：
///  - 请求自动带 `AccessToken`（重登后新 token 对排队中的请求同样生效）；
///  - 自签证书的 TOFU 信任由 `FnOsTransport.session` 的 delegate 统一处理；
///  - 当前连接的内存缓存按 URL 维度保存原图和缩略图。
struct RemoteImage: View {

    let url: String
    var contentMode: ContentMode = .fill

    @StateObject private var loader = MediaImageLoader()
    @Environment(\.nasTransport) private var transport

    var body: some View {
        ZStack {
            // 加载中 / 失败 / 空地址：稳定的深色渐变占位，避免 10-foot UI 出现白块
            LinearGradient(
                colors: [Color(hex: 0x12283A), Color(hex: 0x0B1D2C)],
                startPoint: .topLeading, endPoint: .bottomTrailing,
            )
            if let image = loader.image {
                Image(uiImage: image)
                    .resizable()
                    .aspectRatio(contentMode: contentMode)
                    .transition(.opacity)
            }
        }
        .task(id: url) {
            await loader.load(url, transport: transport)
        }
    }
}

/// 单个 URL 的异步图片加载器。
final class MediaImageLoader: ObservableObject {

    @Published var image: UIImage?

    @MainActor
    func load(_ urlString: String, transport: FnOsTransport?) async {
        let decoded = await Self.image(at: urlString, transport: transport)
        if !Task.isCancelled { image = decoded }
    }

    static func image(at urlString: String, transport: FnOsTransport?) async -> UIImage? {
        guard let transport, let token = transport.token, !Task.isCancelled,
              !urlString.isEmpty, let url = URL(string: urlString) else { return nil }
        let cache = transport.imageCache
        if let cached = cache.object(forKey: urlString as NSString) { return cached }
        var request = URLRequest(url: url)
        request.timeoutInterval = 30
        request.setValue(token, forHTTPHeaderField: "AccessToken")
        guard let (data, response) = try? await transport.session.data(for: request),
              !Task.isCancelled,
              let http = response as? HTTPURLResponse,
              (200..<300).contains(http.statusCode),
              let source = UIImage(data: data) else { return nil }
        let decoded = source.preparingForDisplay() ?? source
        guard !Task.isCancelled, transport.token != nil else { return nil }
        let cost = decoded.size.width * decoded.size.height * decoded.scale * decoded.scale * 4
        cache.setObject(decoded, forKey: urlString as NSString, cost: Int(cost))
        return decoded
    }
}
