import GoogleCast
import Observation
import OSLog
import ScreenCaptureKit
import ScreenStream
import UIKit

/// One sharing session after the other: capture, serve, cast, and clean up afterwards.
@MainActor @Observable
final class ShareSession {
    enum State: Equatable {
        case idle(message: String?)
        case starting
        case live(box: String, sound: Bool)
    }

    static let shared = ShareSession()

    private static let bitrate = 8_000_000
    private static let log = Logger(subsystem: "io.github.vladburda.chromecastshare", category: "session")

    private(set) var state = State.idle(message: nil)

    var withSound = UserDefaults.standard.object(forKey: "sound") as? Bool ?? true {
        didSet { UserDefaults.standard.set(withSound, forKey: "sound") }
    }

    @ObservationIgnored private var cleanup: [() -> Void] = []
    @ObservationIgnored private var work: Task<Void, Never>?

    func start() {
        guard case .idle = state else { return }
        state = .starting
        work = Task {
            do {
                try await share()
            } catch is CancellationError {
                // stop() has already cleaned up.
            } catch {
                Self.log.error("Sharing failed: \(error)")
                end(error.localizedDescription)
            }
        }
    }

    func stop() { end(nil) }

    private func share() async throws {
        let finder = TvFinder.shared
        finder.start()
        // Started from a shortcut, the app has only just begun to look for the box.
        for _ in 0..<50 where finder.chosen == nil { try await Task.sleep(for: .milliseconds(100)) }
        guard let box = finder.chosen else { return end(String(localized: "error_no_tv")) }

        let picker = ScreenPicker()
        cleanup.append(picker.cancel)
        let filter = try await picker.pick()
        try Task.checkCancellation()
        guard let filter else { return end(nil) }

        let stream = LiveStream(withAudio: withSound, bitrate: Self.bitrate)
        let server = try StreamServer(file: stream.file)
        cleanup.append(server.stop)
        try await server.start()

        let feed = try ScreenFeed(stream: stream, bitrate: Self.bitrate) { [weak self] error in
            Self.log.error("Encoder failed: \(error)")
            Task { @MainActor in self?.end(error.localizedDescription) }
        }
        cleanup.append(feed.stop)
        let sound = withSound ? try SoundEncoder(stream: stream) : nil
        if let sound { cleanup.append(sound.stop) }
        let capture = try ScreenCapture(
            filter: filter, longestSide: Self.longestSide, feed: feed, sound: sound
        ) { [weak self] error in
            Self.log.info("Capture ended: \(error)")
            Task { @MainActor in self?.end(String(localized: "capture_ended")) }
        }
        cleanup.append(capture.stop)
        try await capture.start()
        try Task.checkCancellation()
        sound?.start()
        feed.start()
        for _ in 0..<150 where !stream.isReady { try await Task.sleep(for: .milliseconds(100)) }
        guard stream.isReady else { return end(String(localized: "error_capture")) }

        let player = TvPlayer { [weak self] failed in
            self?.end(String(localized: failed ? "error_refused" : "stopped_on_tv"))
        }
        cleanup.append(player.close)
        guard try await player.connect(to: box) else { return end(String(localized: "error_connect")) }
        guard let address = box.networkAddress.ipAddress.flatMap(localAddress(toward:)),
            let url = server.url(host: address, file: LiveStream.master)
        else { return end(String(localized: "error_connect")) }
        guard try await player.play(url) else { return end(String(localized: "error_refused")) }

        // Only has an effect while this app is on the screen.
        UIApplication.shared.isIdleTimerDisabled = true
        cleanup.append { UIApplication.shared.isIdleTimerDisabled = false }
        state = .live(box: box.friendlyName ?? "TV", sound: withSound)
    }

    private static var longestSide: Int {
        let screens = UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.screen }
        return screens.map { Int(max($0.nativeBounds.width, $0.nativeBounds.height)) }.max() ?? 1920
    }

    private func end(_ message: String?) {
        if case .idle = state { return }
        state = .idle(message: message)
        work?.cancel()
        let steps = cleanup.reversed()
        cleanup = []
        steps.forEach { $0() }
    }
}
