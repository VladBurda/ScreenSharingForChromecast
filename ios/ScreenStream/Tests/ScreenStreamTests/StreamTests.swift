import AVFoundation
import CoreVideo
import XCTest

@testable import ScreenStream

/// Generated pictures and sound go through the real encoders and the real HTTP server, and
/// ffmpeg stands in for the TV box.
final class StreamTests: XCTestCase {
    private var folder: URL!

    override func setUpWithError() throws {
        folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    }

    override func tearDown() { try? FileManager.default.removeItem(at: folder) }

    @discardableResult
    private func run(_ command: String...) throws -> String {
        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/usr/bin/env")
        process.arguments = command
        let pipe = Pipe()
        process.standardOutput = pipe
        process.standardError = pipe
        process.standardInput = FileHandle.nullDevice
        try process.run()
        let output = String(decoding: pipe.fileHandleForReading.readDataToEndOfFile(), as: UTF8.self)
        process.waitUntilExit()
        XCTAssertEqual(process.terminationStatus, 0, output)
        return output
    }

    /// A picture whose top half is red and whose bottom half is blue, on green.
    private func picture(width: Int, height: Int, content: CGRect) throws -> CVPixelBuffer {
        var buffer: CVPixelBuffer?
        let options = [kCVPixelBufferIOSurfacePropertiesKey: [CFString: Any]()] as CFDictionary
        CVPixelBufferCreate(nil, width, height, kCVPixelFormatType_32BGRA, options, &buffer)
        let made = try XCTUnwrap(buffer)
        CVPixelBufferLockBaseAddress(made, [])
        defer { CVPixelBufferUnlockBaseAddress(made, []) }
        let base = try XCTUnwrap(CVPixelBufferGetBaseAddress(made))
        for y in 0..<height {
            let row = (base + y * CVPixelBufferGetBytesPerRow(made)).assumingMemoryBound(to: UInt32.self)
            for x in 0..<width {
                let inside = content.contains(CGPoint(x: x, y: y))
                row[x] = !inside ? 0xff00_ff00 : CGFloat(y) < content.midY ? 0xffff_0000 : 0xff00_00ff
            }
        }
        return made
    }

    private func tone(seconds: Double, rate: Double = 48_000) throws -> AVAudioPCMBuffer {
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: rate, channels: 2))
        let count = AVAudioFrameCount(seconds * rate)
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: count))
        buffer.frameLength = count
        for i in 0..<Int(count) {
            let value = Float(sin(Double(i) * 2 * .pi * 1000 / rate) * 0.5)
            buffer.floatChannelData![0][i] = value
            buffer.floatChannelData![1][i] = value
        }
        return buffer
    }

    /// Average colour of a region in the first frame.
    private func colour(_ file: URL, _ x: Int, _ y: Int) throws -> [Int] {
        let raw = folder.appendingPathComponent("pixel.raw")
        try run(
            "ffmpeg", "-y", "-v", "error", "-i", file.path, "-frames:v", "1",
            "-vf", "crop=16:16:\(x):\(y),scale=1:1", "-f", "rawvideo", "-pix_fmt", "rgb24", raw.path)
        return try Data(contentsOf: raw).prefix(3).map(Int.init)
    }

    /// Everything as in the app, in real time, with a still screen and sound that pauses.
    func testAPlayerGetsPictureAndSound() async throws {
        let stream = LiveStream(withAudio: true, bitrate: 8_000_000)
        let sound = try SoundEncoder(stream: stream)
        let feed = try ScreenFeed(stream: stream, bitrate: 8_000_000) { XCTFail("\($0)") }
        let server = try StreamServer(file: stream.file)
        try await server.start()
        let url = try XCTUnwrap(server.url(host: "127.0.0.1", file: LiveStream.master))
        XCTAssertNil(stream.file(LiveStream.master))

        // An upright phone in a square buffer, as the app asks for it.
        let phone = CGRect(x: 516, y: 0, width: 888, height: 1920)
        let screen = try picture(width: 1920, height: 1920, content: phone)
        feed.queue.sync { feed.show(screen, crop: phone) }
        sound.start()
        feed.start()
        try await Task.sleep(for: .seconds(4))
        let begin = HostClock.nowUs
        for i in 1...100 { // one second, in small pieces and in real time
            let piece = try tone(seconds: 0.01)
            let endUs = begin + Int64(i) * 10_000
            try await Task.sleep(for: .microseconds(max(0, endUs - HostClock.nowUs)))
            sound.queue.sync { sound.append(piece, endUs: endUs) }
        }
        try await Task.sleep(for: .seconds(4))
        XCTAssertTrue(stream.isReady)

        let (master, response) = try await URLSession.shared.data(from: url)
        let http = try XCTUnwrap(response as? HTTPURLResponse)
        XCTAssertEqual(http.value(forHTTPHeaderField: "Access-Control-Allow-Origin"), "*")
        XCTAssertEqual(http.value(forHTTPHeaderField: "Content-Type"), "application/x-mpegURL")
        let text = String(decoding: master, as: UTF8.self)
        XCTAssertNotNil(
            text.range(of: #"RESOLUTION=1920x1080,CODECS="avc1\.64\w{4},mp4a\.40\.2""#, options: .regularExpression),
            text)

        let copy = folder.appendingPathComponent("copy.mp4")
        try run(
            "ffmpeg", "-v", "error", "-xerror", "-live_start_index", "0", "-t", "7",
            "-i", url.absoluteString, "-c", "copy", copy.path)
        let errors = try run("ffmpeg", "-v", "error", "-xerror", "-i", copy.path, "-f", "null", "-")
        XCTAssertEqual(errors.trimmingCharacters(in: .whitespacesAndNewlines), "")

        // Black bars at the sides, red above blue, and none of the green outside the crop.
        let bar = try colour(copy, 300, 540)
        XCTAssertTrue(bar.allSatisfy { $0 < 30 }, "\(bar)")
        let top = try colour(copy, 952, 200)
        XCTAssertTrue(top[0] > 200 && top[1] < 60 && top[2] < 60, "\(top)")
        let bottom = try colour(copy, 952, 880)
        XCTAssertTrue(bottom[2] > 200 && bottom[0] < 60 && bottom[1] < 60, "\(bottom)")
        let edge = try colour(copy, 718, 540)
        XCTAssertTrue(edge[1] < 60, "\(edge)")

        let frames = try run(
            "ffprobe", "-v", "error", "-select_streams", "v", "-count_packets",
            "-show_entries", "stream=nb_read_packets,has_b_frames", "-of", "csv=p=0", copy.path)
        let counts = frames.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: ",").compactMap { Int($0) }
        XCTAssertEqual(counts.first, 0, "B-frames")
        XCTAssertGreaterThan(counts.last ?? 0, 180, frames)

        // The tone lasts one second, about four seconds after the picture begins.
        let silence = try run("ffmpeg", "-i", copy.path, "-map", "0:a", "-af", "silencedetect=n=-40dB:d=0.3", "-f", "null", "-")
        let times = silence.matches(of: #/silence_(?:start|end): ([-\d.]+)/#).compactMap { Double($0.1) }
        guard times.count >= 3 else { return XCTFail(silence) }
        XCTAssertEqual(times[1], 4, accuracy: 0.25, silence)
        XCTAssertEqual(times[2] - times[1], 1, accuracy: 0.1, silence)

        // Whoever does not know the address gets nothing.
        let base = url.deletingLastPathComponent()
        let guess = url.absoluteString.replacingOccurrences(of: url.pathComponents[1], with: String(repeating: "0", count: 32))
        for wrong in [base.appendingPathComponent("seg999999.m4s"), try XCTUnwrap(URL(string: guess))] {
            let (_, answer) = try await URLSession.shared.data(from: wrong)
            XCTAssertEqual((answer as? HTTPURLResponse)?.statusCode, 404)
        }

        feed.stop()
        sound.stop()
        server.stop()
        try await Task.sleep(for: .milliseconds(300))
        do {
            _ = try await URLSession.shared.data(from: url)
            XCTFail("the server still answers")
        } catch {}
    }

    /// A device that ignores the requested format, and sound that comes in small pieces.
    func testSoundIsPlacedWhereItWasHeard() throws {
        let stream = LiveStream(withAudio: true, bitrate: 1)
        let sound = try SoundEncoder(stream: stream, startUs: 0)
        stream.setVideoFormat(VideoFormat(width: 2, height: 2, sps: Data([0x67, 66, 0, 30]), pps: Data([0x68, 1])))
        sound.fill(untilUs: 1_000_000)
        for i in 0..<100 { // one second at 44.1 kHz, from 1.0 to 2.0
            sound.append(try tone(seconds: 0.01, rate: 44_100), endUs: 1_000_000 + Int64(i + 1) * 10_000)
        }
        sound.fill(untilUs: 4_000_000)
        for i in 0..<7 { stream.addVideo(timeUs: Int64(i) * 500_000, data: Data([0, 0, 0, 1, 0x65]), key: true) }

        let joined = folder.appendingPathComponent("joined.mp4")
        var data = try XCTUnwrap(stream.file(LiveStream.initSegment))
        for i in 0..<stream.segmentsMade { data += try XCTUnwrap(stream.file(String(format: "seg%06d.m4s", i))) }
        try data.write(to: joined)
        let packets = try run(
            "ffprobe", "-v", "error", "-select_streams", "a", "-show_entries", "packet=pts", "-of", "csv=p=0", joined.path)
        let times = packets.split(separator: "\n").compactMap { Int($0.trimmingCharacters(in: [" ", ","])) }
        XCTAssertGreaterThan(times.count, 130)
        XCTAssertEqual(Set(zip(times.dropFirst(), times).map(-)), [1024])

        let silence = try run("ffmpeg", "-i", joined.path, "-map", "0:a", "-af", "silencedetect=n=-40dB:d=0.3", "-f", "null", "-")
        let edges = silence.matches(of: #/silence_(?:start|end): ([-\d.]+)/#).compactMap { Double($0.1) }
        guard edges.count >= 3 else { return XCTFail(silence) }
        XCTAssertEqual(edges[1], 1, accuracy: 0.05, silence)
        XCTAssertEqual(edges[2], 2, accuracy: 0.05, silence)
    }

    func testOldSegmentsLeaveThePlaylistFirstAndMemoryLater() throws {
        let stream = LiveStream(withAudio: false, bitrate: 1)
        stream.setVideoFormat(VideoFormat(width: 2, height: 2, sps: Data([0x67, 66, 0, 30]), pps: Data([0x68, 1])))
        for i in 0...100 { stream.addVideo(timeUs: Int64(i) * 500_000, data: Data([0, 0, 0, 1, 0x65]), key: true) }
        let playlist = String(decoding: try XCTUnwrap(stream.file(LiveStream.playlist)), as: UTF8.self)
        XCTAssertTrue(playlist.contains("#EXT-X-MEDIA-SEQUENCE:60\n"), playlist)
        XCTAssertTrue(playlist.contains("#EXT-X-TARGETDURATION:1\n"), playlist)
        XCTAssertEqual(playlist.components(separatedBy: "#EXTINF:0.500000,\n").count, 41)
        XCTAssertNil(stream.file("seg000053.m4s"))
        XCTAssertNotNil(stream.file("seg000054.m4s"))
    }

    func testOnlyASensibleCropIsUsed() {
        let square = CGSize(width: 1920, height: 1920)
        let upright = CGRect(x: 516, y: 0, width: 888, height: 1920)
        let points = CGRect(x: 172, y: 0, width: 296, height: 640)
        XCTAssertEqual(visiblePart(contentRect: upright, scale: 3, buffer: square), upright)
        XCTAssertEqual(visiblePart(contentRect: points, scale: 3, buffer: square), upright)
        XCTAssertNil(visiblePart(contentRect: CGRect(x: 0, y: 0, width: 402, height: 874), scale: 1, buffer: square))
        XCTAssertNil(visiblePart(contentRect: .zero, scale: 3, buffer: square))
    }

    func testAddresses() async throws {
        XCTAssertEqual(localAddress(toward: "127.0.0.1"), "127.0.0.1")
        XCTAssertNil(localAddress(toward: "not an address"))
        let server = try StreamServer { _ in nil }
        try await server.start()
        defer { server.stop() }
        XCTAssertTrue(try XCTUnwrap(server.url(host: "fe80::1%en0", file: "a")).absoluteString.hasPrefix("http://[fe80::1]:"))
    }
}
