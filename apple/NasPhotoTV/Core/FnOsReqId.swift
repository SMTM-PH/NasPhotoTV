import Foundation

/// WebSocket 登录请求 id：28 位十六进制 = 8 位前置 + 16 位 backId + 4 位后缀。
///
/// 握手第一步必须用全零 backId；登录成功后换成服务端返回的 backId。
/// 每个 API 会话独立持有生成器，重新握手时复位。
struct FnOsReqId {
    private var backId = "0000000000000000"

    mutating func reset() {
        backId = "0000000000000000"
    }

    mutating func setBackId(_ value: String) {
        guard value.count == 16 else { return }
        backId = value
    }

    func next() -> String {
        return FnOsCrypto.randomHex(4) + backId + FnOsCrypto.randomHex(2)
    }
}
