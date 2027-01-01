// swiftc apple/NasPhotoTV/Data/{Models,Slideshow}.swift apple/Tests/PhotoPresentationTests.swift -o "$check_dir/slides"
// "$check_dir/slides" app/src/main/res/raw
import Foundation
import AVFAudio

@main
enum PhotoPresentationTests {
    static func main() throws {
        var live = MediaItem(
            id: "1", title: "测试", type: .photo, url: "/original", thumbnailUrl: "/preview",
            isLive: true, liveUrl: "/motion", dateTaken: nil, durationMs: 0, sizeBytes: 0,
            resolution: "", albumId: "", starred: false, ext: "jpg"
        )
        precondition(PhotoQuality.original.url(for: live) == "/original")
        precondition(PhotoQuality.thumbnail.url(for: live) == "/preview")
        precondition(live.liveUrl == "/motion" && PhotoQuality.original.next.next == .original)
        live.thumbnailUrl = ""
        precondition(PhotoQuality.thumbnail.url(for: live).isEmpty)
        live.type = .video
        precondition(PhotoQuality.thumbnail.url(for: live) == "/original")

        let candidates: Set<SlideshowMotion> = [.dissolve, .slide, .pushIn, .reveal, .pullBack]
        var sequence = SlideshowTransitions()
        var motion = SlideshowMotion.dissolve
        var seen = Set<SlideshowMotion>()
        for _ in SlideshowMotion.allCases {
            seen.insert(motion)
            if motion != .random { precondition(sequence.next(for: motion) == motion) }
            let encoded = try JSONEncoder().encode(motion)
            let restored = try JSONDecoder().decode(SlideshowMotion.self, from: encoded)
            precondition(restored == motion)
            motion = motion.next
        }
        precondition(seen == Set(SlideshowMotion.allCases) && motion == .dissolve)
        var last: SlideshowMotion?
        for _ in 0..<100 {
            let round = (0..<5).map { _ in sequence.next(for: .random) }
            precondition(Set(round) == candidates && last != round.first)
            last = round.last
        }

        let upload = URL(fileURLWithPath: "/local/upload.mp3")
        precondition(SlideshowTrack.latest.url(latest: nil) == nil)
        precondition(SlideshowTrack.latest.url(latest: upload) == upload)
        if let path = CommandLine.arguments.dropFirst().first {
            let resources = try requireBundle(at: path)
            for track in [SlideshowTrack.dawn, .breeze] {
                guard let file = track.url(latest: upload, bundle: resources) else {
                    fatalError("内置配乐未随包分发")
                }
                precondition(file != upload)
                let player = try AVAudioPlayer(contentsOf: file)
                precondition(player.duration > 0 && player.numberOfChannels > 0)
            }
        }
        print("tvOS 照片画质、100 轮随机转场与配乐检查通过")
    }

    private static func requireBundle(at path: String) throws -> Bundle {
        let resources = URL(fileURLWithPath: path, isDirectory: true)
        guard let bundle = Bundle(url: resources) else { throw CocoaError(.fileReadCorruptFile) }
        return bundle
    }
}
