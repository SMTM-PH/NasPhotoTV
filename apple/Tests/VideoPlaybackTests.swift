// 从 apple/ 运行 swiftc NasPhotoTV/UI/VideoPlayerView.swift Tests/VideoPlaybackTests.swift -o /tmp/video-tests
// 可选传入 30 秒、默认 1280×720、第二轨 640×360 的双轨 AVC MP4，验证真实切轨和暂停。
import Foundation
import AVFoundation

@main
@MainActor
struct VideoPlaybackTests {
    static func main() async throws {
        checkDraft()
        print("进度边界、倍速档位、单轨保护和清晰度选择通过")
        guard let path = CommandLine.arguments.dropFirst().first else { return }
        try await checkPlayback(URL(fileURLWithPath: path))
        print("真实双轨 MP4 的暂停、取消、确认、退后台和换片通过")
    }

    static func checkDraft() {
        let low = VideoResolution(CGSize(width: 640, height: 360))!
        let high = VideoResolution(CGSize(width: 1280, height: 720))!
        precondition(VideoResolution(.zero) == nil)
        precondition([high, low].sorted() == [low, high])
        var change = VideoDraft(positionMs: 0, speed: 1, quality: nil)
        change.movePosition(1, durationMs: 0)
        precondition(change.targetMs == nil)
        change.movePosition(1, durationMs: 30_000)
        precondition(change.targetMs == 1500)
        for _ in 0..<22 { change.movePosition(1, durationMs: 30_001) }
        precondition(change.targetMs == 30_001)
        for _ in 0..<22 { change.movePosition(-1, durationMs: 30_001) }
        precondition(change.targetMs == 0)
        change.moveSpeed(-1, choices: [1, 1.25, 2])
        precondition(change.speed == 1)
        change.moveSpeed(1, choices: [1, 1.25, 2])
        precondition(change.speed == 1.25)
        change.moveQuality(1, choices: [high])
        precondition(change.quality == nil)
        for expected in [low, high, high] {
            change.moveQuality(1, choices: [low, high])
            precondition(change.quality == expected)
        }
        for _ in 0..<3 { change.moveQuality(-1, choices: [low, high]) }
        precondition(change.quality == nil)
    }

    static func wait(until condition: () -> Bool) async throws {
        for _ in 0..<100 {
            if condition() { return }
            try await Task.sleep(for: .milliseconds(60))
        }
        preconditionFailure("等待 AVPlayer 超时")
    }

    static func checkPlayback(_ url: URL) async throws {
        let model = VideoPlayerModel()
        defer { model.stop() }
        model.setForeground(false)
        model.load(AVURLAsset(url: url))
        try await wait { model.resolutions.count == 2 && model.canSeek }
        precondition(model.resolutions.map(\.label) == ["640×360", "1280×720"])
        precondition(model.player.rate == 0 && model.wantsPlay)
        model.setForeground(true)
        try await wait { model.player.rate == 1 }
        model.togglePlayPause()
        let old = model.player
        let original = model.beginEditing()
        var change = original
        change.moveSpeed(1, choices: model.speeds)
        change.moveQuality(1, choices: model.resolutions)
        change.movePosition(1, durationMs: model.durationMs)
        model.finishEditing(nil)
        precondition(model.speed == 1 && model.quality == nil && model.player.rate == 0)
        _ = model.beginEditing()
        model.finishEditing(change)
        try await wait { abs(model.positionMs - change.targetMs!) < 100 }
        precondition(model.outputSize.width == 640 && model.player.rate == 0 && !model.wantsPlay)
        model.setForeground(false)
        model.setForeground(true)
        precondition(model.player.rate == 0 && !model.wantsPlay)
        model.togglePlayPause()
        try await wait { model.player.rate == 1.25 }
        var restore = model.beginEditing()
        model.setForeground(false)
        model.setForeground(true)
        precondition(model.player.rate == 0 && model.wantsPlay)
        restore.moveQuality(-1, choices: model.resolutions)
        model.finishEditing(restore)
        precondition(model.quality == nil && model.outputSize.width == 1280)
        try await wait { model.player.rate == 1.25 }
        model.load(AVURLAsset(url: url), resume: false)
        try await wait { model.resolutions.count == 2 }
        precondition(model.player !== old && old.currentItem == nil)
        precondition(model.player.rate == 0 && model.speed == 1.25 && model.quality == nil)
    }
}
