// The simulator has no ScreenCaptureKit, see SimulatorCapture.swift.
#if !targetEnvironment(simulator)

import ScreenCaptureKit
import ScreenStream

/// Lets the user confirm the capture in the system's own dialog. No app can skip it.
@MainActor
final class ScreenPicker: NSObject {
    private var waiting: CheckedContinuation<SCContentFilter?, Error>?

    /// Returns nil when the user cancels.
    func pick() async throws -> SCContentFilter? {
        let picker = SCContentSharingPicker.shared
        var options = SCContentSharingPickerConfiguration()
        options.showsMicrophoneControl = false
        picker.defaultConfiguration = options
        picker.add(self)
        picker.isActive = true
        defer { picker.remove(self) }
        return try await withCheckedThrowingContinuation {
            waiting = $0
            picker.present(using: .display)
        }
    }

    func cancel() { finish(.success(nil)) }

    private func finish(_ result: Result<SCContentFilter?, Error>) {
        waiting?.resume(with: result)
        waiting = nil
    }
}

extension ScreenPicker: SCContentSharingPickerObserver {
    nonisolated func contentSharingPicker(
        _ picker: SCContentSharingPicker, didUpdateWith filter: SCContentFilter, for stream: SCStream?
    ) {
        nonisolated(unsafe) let filter = filter
        Task { @MainActor in finish(.success(filter)) }
    }

    nonisolated func contentSharingPicker(_ picker: SCContentSharingPicker, didCancelFor stream: SCStream?) {
        Task { @MainActor in finish(.success(nil)) }
    }

    nonisolated func contentSharingPickerStartDidFailWithError(_ error: Error) {
        Task { @MainActor in finish(.failure(error)) }
    }
}

/// Captures the screen and the sound of the whole phone.
final class ScreenCapture: NSObject, SCStreamDelegate, SCStreamOutput {
    private let feed: ScreenFeed
    private let sound: SoundEncoder?
    private let onStopped: @Sendable (Error) -> Void
    private var stream: SCStream?

    /// `longestSide` of the screen, in pixels. `onStopped` is called when iOS or the user ends
    /// the capture outside this app.
    init(
        filter: SCContentFilter, longestSide: Int, feed: ScreenFeed, sound: SoundEncoder?,
        onStopped: @escaping @Sendable (Error) -> Void
    ) throws {
        self.feed = feed
        self.sound = sound
        self.onStopped = onStopped
        super.init()

        let options = SCStreamConfiguration()
        // A square fits an upright and a sideways phone at full TV resolution, so that turning
        // the phone needs no new capture. The empty part is cut off again. iOS makes the
        // picture smaller if necessary, but not larger.
        let side = min(1920, longestSide)
        options.width = side
        options.height = side
        if sound != nil {
            options.capturesAudio = true
            options.sampleRate = 48_000
            options.channelCount = 2
        }
        let stream = SCStream(filter: filter, configuration: options, delegate: self)
        try stream.addStreamOutput(self, type: .screen, sampleHandlerQueue: feed.queue)
        if let sound { try stream.addStreamOutput(self, type: .audio, sampleHandlerQueue: sound.queue) }
        self.stream = stream
    }

    func start() async throws { try await stream?.startCapture() }

    func stop() {
        // Fails when iOS has already ended the capture, which is fine.
        stream?.stopCapture { _ in }
        stream = nil
    }

    func stream(_ stream: SCStream, didOutputSampleBuffer sample: CMSampleBuffer, of type: SCStreamOutputType) {
        switch type {
        case .screen: show(sample)
        case .audio: sound?.append(sample)
        default: break
        }
    }

    func stream(_ stream: SCStream, didStopWithError error: Error) { onStopped(error) }

    private func show(_ sample: CMSampleBuffer) {
        guard sample.isValid, let picture = sample.imageBuffer else { return }
        let info = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false)
            as? [[SCStreamFrameInfo: Any]]
        var crop: CGRect?
        if let rect = info?.first?[.contentRect] as? NSDictionary,
            let content = CGRect(dictionaryRepresentation: rect)
        {
            let size = CGSize(width: CVPixelBufferGetWidth(picture), height: CVPixelBufferGetHeight(picture))
            let scale = info?.first?[.scaleFactor] as? CGFloat ?? 1
            crop = visiblePart(contentRect: content, scale: scale, buffer: size)
        }
        feed.show(picture, crop: crop)
    }
}

#endif
