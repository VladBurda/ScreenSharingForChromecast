import GoogleCast
import SwiftUI

struct ContentView: View {
    @Bindable var session: ShareSession
    @Bindable var finder: TvFinder
    @Environment(\.scenePhase) private var phase

    private var isIdle: Bool { if case .idle = session.state { true } else { false } }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    if finder.boxes.isEmpty {
                        HStack(spacing: 12) {
                            ProgressView()
                            Text("searching")
                        }
                    }
                    ForEach(finder.boxes, id: \.uniqueID) { box in
                        Button { finder.chosenId = box.uniqueID } label: {
                            HStack {
                                Label(box.friendlyName ?? box.uniqueID, systemImage: "tv")
                                Spacer()
                                if box.uniqueID == finder.chosenId {
                                    Image(systemName: "checkmark").foregroundStyle(.tint)
                                }
                            }
                        }
                        .tint(.primary)
                        .accessibilityAddTraits(box.uniqueID == finder.chosenId ? .isSelected : [])
                    }
                } header: {
                    Text("choose_tv")
                } footer: {
                    if finder.boxes.isEmpty { Text("searching_help") }
                }
                Section { Toggle("share_sound", isOn: $session.withSound) }
            }
            .disabled(!isIdle)
            .navigationTitle(Text(verbatim: "Chromecast Screen Share"))
            .navigationBarTitleDisplayMode(.inline)
            .safeAreaInset(edge: .bottom) { controls }
        }
        .tint(.red)
        .onChange(of: phase, initial: true) {
            if phase == .active { finder.start() }
        }
    }

    private var controls: some View {
        VStack(spacing: 16) {
            status
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            Button {
                if isIdle { session.start() } else { session.stop() }
            } label: {
                Label(isIdle ? "share" : "stop", systemImage: isIdle ? "play.rectangle" : "stop.fill")
                    .font(.headline)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 8)
            }
            .buttonStyle(.borderedProminent)
            .disabled(isIdle && finder.chosen == nil)
        }
        .padding()
    }

    @ViewBuilder private var status: some View {
        switch session.state {
        case .idle(let message):
            if let message { Text(verbatim: message) } else { Text("ready") }
        case .starting: Text("connecting")
        case .live(let box, let sound): Text(sound ? "sharing \(box)" : "sharing_silent \(box)")
        }
    }
}
