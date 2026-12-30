#if targetEnvironment(simulator)

import Foundation
import ScreenStream

// Lets the rest of the app run in the simulator, where nothing can be captured.

@MainActor
final class ScreenPicker {
    func pick() async throws -> Void? { throw CocoaError(.featureUnsupported) }

    func cancel() {}
}

final class ScreenCapture {
    init(
        filter: Void, longestSide: Int, feed: ScreenFeed, sound: SoundEncoder?,
        onStopped: @escaping @Sendable (Error) -> Void
    ) throws {}

    func start() async throws {}

    func stop() {}
}

#endif
