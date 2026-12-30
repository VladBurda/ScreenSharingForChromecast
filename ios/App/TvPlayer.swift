import GoogleCast

/// Plays the stream on the TV box and notices when somebody ends it there.
@MainActor
final class TvPlayer: NSObject {
    private enum Outcome { case waiting, done, failed }

    private let sessions = GCKCastContext.sharedInstance().sessionManager
    private let onEnded: (_ failed: Bool) -> Void
    private var connection = Outcome.waiting
    private var loading = Outcome.waiting
    private var client: GCKRemoteMediaClient?
    private var loaded = false

    init(onEnded: @escaping (_ failed: Bool) -> Void) {
        self.onEnded = onEnded
        super.init()
        sessions.add(self)
    }

    func connect(to box: GCKDevice) async throws -> Bool {
        guard sessions.startSession(with: box) else { return false }
        guard try await settled(within: 30, { self.connection }) == .done else { return false }
        client = sessions.currentCastSession?.remoteMediaClient
        client?.add(self)
        return client != nil
    }

    /// Returns false when the box refuses the stream.
    ///
    /// The stream is live, but a Mi Box 4 plays it better when it is announced as buffered and
    /// without a title. See docs/architecture.md for the tests.
    func play(_ url: URL) async throws -> Bool {
        let media = GCKMediaInformationBuilder(contentURL: url)
        media.contentType = "application/x-mpegURL"
        media.streamType = .buffered
        media.hlsSegmentFormat = .FMP4
        media.hlsVideoSegmentFormat = .FMP4
        let request = GCKMediaLoadRequestDataBuilder()
        request.mediaInformation = media.build()
        request.autoplay = true
        // A box that is just waking up can refuse at first and accept a moment later.
        for attempt in 0..<3 {
            if attempt > 0 { try await Task.sleep(for: .seconds(2)) }
            loading = .waiting
            let running = client?.loadMedia(with: request.build())
            running?.delegate = self
            if try await settled(within: 20, { self.loading }) == .done {
                loaded = true
                return true
            }
        }
        return false
    }

    /// Closes the player on the TV, unless somebody has already left it with the remote.
    func close() {
        client?.remove(self)
        sessions.remove(self)
        sessions.endSessionAndStopCasting(true)
    }

    private func settled(within seconds: Int, _ outcome: () -> Outcome) async throws -> Outcome {
        for _ in 0..<(seconds * 10) {
            if outcome() != .waiting { break }
            try await Task.sleep(for: .milliseconds(100))
        }
        return outcome()
    }
}

// The Cast SDK calls all of these on the main thread.
extension TvPlayer: @preconcurrency GCKSessionManagerListener {
    func sessionManager(_ manager: GCKSessionManager, didStart session: GCKCastSession) {
        connection = .done
    }

    func sessionManager(_ manager: GCKSessionManager, didFailToStart session: GCKCastSession, withError error: Error) {
        connection = .failed
    }

    func sessionManager(_ manager: GCKSessionManager, didEnd session: GCKCastSession, withError error: Error?) {
        if connection == .done { onEnded(false) }
    }
}

extension TvPlayer: @preconcurrency GCKRemoteMediaClientListener {
    func remoteMediaClient(_ client: GCKRemoteMediaClient, didUpdate status: GCKMediaStatus?) {
        guard loaded, let status, status.playerState == .idle, status.idleReason != .none else { return }
        onEnded(status.idleReason == .error)
    }
}

extension TvPlayer: @preconcurrency GCKRequestDelegate {
    func requestDidComplete(_ request: GCKRequest) { loading = .done }

    func request(_ request: GCKRequest, didFailWithError error: GCKError) { loading = .failed }

    func request(_ request: GCKRequest, didAbortWith reason: GCKRequestAbortReason) { loading = .failed }
}
