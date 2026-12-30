import GoogleCast
import Observation

/// Finds TV boxes in the network and remembers the chosen one.
@MainActor @Observable
final class TvFinder: NSObject {
    static let shared = TvFinder()

    private(set) var boxes: [GCKDevice] = []

    /// The ID of the chosen box. It may be switched off at the moment.
    var chosenId: String? = UserDefaults.standard.string(forKey: "box") {
        didSet { UserDefaults.standard.set(chosenId, forKey: "box") }
    }

    var chosen: GCKDevice? { boxes.first { $0.uniqueID == chosenId } }

    @ObservationIgnored private var started = false

    /// The first call makes iOS ask for access to the local network.
    func start() {
        let manager = GCKCastContext.sharedInstance().discoveryManager
        if !started {
            started = true
            manager.add(self)
        }
        manager.startDiscovery()
        refresh()
    }

    private func refresh() {
        let manager = GCKCastContext.sharedInstance().discoveryManager
        boxes = (0..<manager.deviceCount).map { manager.device(at: $0) }
            .filter { $0.hasCapabilities(.videoOut) }
        if chosenId == nil { chosenId = boxes.first?.uniqueID }
    }
}

extension TvFinder: @preconcurrency GCKDiscoveryManagerListener {
    func didUpdateDeviceList() { refresh() }
}
