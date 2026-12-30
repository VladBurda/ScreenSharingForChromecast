import AppIntents
import GoogleCast
import SwiftUI

@main
struct ChromecastShareApp: App {
    init() {
        let receiver = GCKDiscoveryCriteria(applicationID: kGCKDefaultMediaReceiverApplicationID)
        let options = GCKCastOptions(discoveryCriteria: receiver)
        // The capture keeps the app running while other apps are on the screen.
        options.suspendSessionsWhenBackgrounded = false
        options.stopReceiverApplicationWhenEndingSession = true
        options.disableDiscoveryAutostart = true
        options.disableAnalyticsLogging = true
        GCKCastContext.setSharedInstanceWith(options)
    }

    var body: some Scene {
        WindowGroup { ContentView(session: .shared, finder: .shared) }
    }
}

/// One tap from the Action button, Siri, the Shortcuts app or a home screen icon.
struct ShareScreenIntent: AppIntent {
    static let title: LocalizedStringResource = "Show the screen on the TV"
    static let supportedModes: IntentModes = .foreground

    @MainActor
    func perform() async throws -> some IntentResult {
        ShareSession.shared.start()
        return .result()
    }
}

struct Shortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: ShareScreenIntent(), phrases: ["Start \(.applicationName)"],
            shortTitle: "Show the screen on the TV", systemImageName: "tv")
    }
}
