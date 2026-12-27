import SwiftUI

struct SettingsView_tvOS: View {
    @Binding var showingCompanion: Bool
    @Environment(PlayerViewModel.self) private var player
    @Environment(\.hearth) private var hearth
    @Environment(AppState.self) private var appState
    @AppStorage("enveTV.epubReader.fontSize") private var fontSize = 32.0
    @State private var cloudEnabled = ServerConnectionCloudKitSync.shared.isEnabled

    var body: some View {
        let count = appState.providerConnections.connections.count
        TVSettingsPage(title: "Settings", icon: "gearshape", detail: "Enve Book Player") {
            List {
                link("Library", "books.vertical", count == 1 ? "1 server" : "\(count) servers") {
                    TVLibrarySettings()
                }
                link("Playback", "play.circle", String(format: "%g×", player.preferences.playbackSpeed)) {
                    TVPlaybackSettings()
                }
                link("Reading", "textformat.size", "\(Int(fontSize)) pt") {
                    TVReadingSettings()
                }
                link("Sync", "icloud", cloudEnabled ? "iCloud on" : "iCloud off") {
                    TVSyncSettings(enabled: $cloudEnabled, showingCompanion: $showingCompanion)
                }
                link("About", "info.circle", Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "") {
                    TVAboutSettings()
                }
            }
        }
    }

    private func link<Destination: View>(_ name: String, _ icon: String, _ value: String,
                                         @ViewBuilder destination: () -> Destination) -> some View {
        NavigationLink(destination: destination()) {
            HStack {
                Image(systemName: icon).frame(width: 56).foregroundStyle(hearth.ember).accessibilityHidden(true)
                Text(name)
                Spacer()
                Text(value).foregroundStyle(.secondary)
            }
        }
    }
}

private struct TVSettingsPage<Content: View>: View {
    @Environment(\.hearth) private var hearth
    let title: String
    let icon: String
    let detail: String
    @ViewBuilder let content: () -> Content

    var body: some View {
        HStack(spacing: 84) {
            VStack(spacing: 22) {
                Image(systemName: icon)
                    .font(.system(size: 90, weight: .light))
                    .foregroundStyle(hearth.ember)
                    .accessibilityHidden(true)
                Text(title)
                    .font(.hearthDisplay(58))
                    .foregroundStyle(hearth.text)
                    .accessibilityAddTraits(.isHeader)
                Text(detail)
                    .font(.callout)
                    .foregroundStyle(hearth.textSecondary)
            }
            .multilineTextAlignment(.center)
            .frame(width: 530)
            content()
                .frame(maxWidth: .infinity, maxHeight: 470)
        }
        .padding(.horizontal, 88)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .hearthCanvas()
        .toolbar(.hidden, for: .navigationBar)
    }
}

private struct TVLibrarySettings: View {
    @Environment(AppState.self) private var appState
    @Environment(LibraryCatalogCoordinator.self) private var catalog
    @State private var adding = false

    var body: some View {
        let servers = appState.providerConnections.connections
        TVSettingsPage(title: "Library", icon: "books.vertical", detail: "Manage the servers that supply your books.") {
            List {
                Button { adding = true } label: {
                    Label("Add Server", systemImage: "plus.circle")
                }
                if !servers.isEmpty {
                    Button {
                        Task { await catalog.refreshLibrary() }
                    } label: {
                        Label(catalog.isRefreshing ? "Refreshing…" : "Refresh Library", systemImage: "arrow.clockwise")
                    }
                    .disabled(catalog.isRefreshing)
                    Section("Servers") {
                        ForEach(servers, id: \.id) { server in
                            NavigationLink {
                                TVServerSettings(id: server.id)
                            } label: {
                                Label(server.name, systemImage: "externaldrive.connected.to.line.below").lineLimit(1)
                            }
                        }
                    }
                }
            }
        }
        .fullScreenCover(isPresented: $adding) { AddServerView_tvOS() }
    }
}

private struct TVServerSettings: View {
    @Environment(AppState.self) private var appState
    @Environment(\.dismiss) private var dismiss
    let id: UUID
    @State private var editing = false
    @State private var removing = false

    var body: some View {
        if let server = appState.providerConnections.connections.first(where: { $0.id == id }) {
            let backend = AddServerView_tvOS.Backend(editing: server.type)
            TVSettingsPage(title: server.name, icon: "externaldrive", detail: backend?.displayName ?? server.type.rawValue.capitalized) {
                List {
                    Section(server.url) {
                        if backend != nil {
                            Button("Edit Server") { editing = true }
                        } else {
                            Text("Use Enve on your iPhone to edit this server.")
                        }
                        Button("Remove Server", role: .destructive) { removing = true }
                    }
                }
            }
            .fullScreenCover(isPresented: $editing) { AddServerView_tvOS(editing: server) }
            .alert("Remove server?", isPresented: $removing) {
                Button("Remove", role: .destructive) {
                    dismiss()
                    appState.providerConnections.connections.removeAll { $0.id == id }
                    Task { await ServerConnectionCloudKitSync.shared.deleteConnection(id: id) }
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Remove \(server.name) from your library and synced devices?")
            }
        } else {
            ProgressView().onAppear { dismiss() }
        }
    }
}

private struct TVPlaybackSettings: View {
    @Environment(PlayerViewModel.self) private var player
    @AppStorage("enveTV.chapterTimeline") private var chapterMode = false

    var body: some View {
        TVSettingsPage(title: "Playback", icon: "play.circle", detail: "Choose how audiobooks play on this Apple TV.") {
            List {
                TVSettingMenu(label: "Speed", values: PlaybackSpeedSheet_tvOS.speeds,
                              selection: Binding(get: { player.preferences.playbackSpeed }, set: player.setPlaybackSpeed)) {
                    String(format: "%g×", $0)
                }
                skip("Skip Back", \.skipBackwardAmount)
                skip("Skip Forward", \.skipForwardAmount)
                TVSettingMenu(label: "Timeline", values: [false, true], selection: $chapterMode) {
                    $0 ? "Chapter" : "Full Book"
                }
            }
        }
    }

    private func skip(_ label: String, _ key: WritableKeyPath<UserPreferences, Double>) -> some View {
        let selection = Binding(
            get: { player.preferences[keyPath: key] },
            set: {
                player.preferences[keyPath: key] = $0
                ProfileSession.owner.preferences.savePreferences(player.preferences)
            }
        )
        return TVSettingMenu(label: label, values: [5, 10, 15, 20, 30, 45, 60], selection: selection) {
            "\(Int($0)) seconds"
        }
    }
}

private struct TVReadingSettings: View {
    @AppStorage("enveTV.epubReader.fontSize") private var fontSize = 32.0
    @AppStorage("enveTV.epubReader.page") private var page = TVReadingPage.book
    @AppStorage("enveTV.epubReader.narrow") private var narrow = false

    var body: some View {
        TVSettingsPage(title: "Reading", icon: "textformat.size", detail: "These settings apply to EPUBs. You can also change text size while reading.") {
            List {
                TVSettingMenu(label: "Text Size", values: Array(stride(from: 24.0, through: 56, by: 4)), selection: $fontSize) {
                    "\(Int($0)) pt"
                }
                TVSettingMenu(label: "Page Color", values: TVReadingPage.allCases, selection: $page) {
                    $0 == .book ? "Default" : $0.rawValue
                }
                TVSettingMenu(label: "Column Width", values: [false, true], selection: $narrow) {
                    $0 ? "Narrow" : "Wide"
                }
            }
        }
    }
}

private struct TVSettingMenu<Value: Hashable>: View {
    let label: String
    let values: [Value]
    @Binding var selection: Value
    let display: (Value) -> String

    var body: some View {
        Menu {
            ForEach(values, id: \.self) { value in
                Button { selection = value } label: {
                    if selection == value { Label(display(value), systemImage: "checkmark") }
                    else { Text(display(value)) }
                }
            }
        } label: {
            HStack {
                Text(label)
                Spacer()
                Text(display(selection))
                Image(systemName: "chevron.up.chevron.down").font(.caption)
            }
        }
        .tint(.white)
    }
}

private struct TVSyncSettings: View {
    private let cloud = ServerConnectionCloudKitSync.shared
    @Binding var enabled: Bool
    @Binding var showingCompanion: Bool
    @State private var syncing = false

    private var cloudStatus: String {
        switch cloud.status {
        case .idle: "Server settings"
        case .syncing: "Syncing servers…"
        case .lastSyncedAt(let date): "Servers synced \(date.formatted(date: .abbreviated, time: .shortened))"
        case .error: "Couldn’t sync servers. Check iCloud and try again."
        }
    }

    private var progressStatus: String {
        let sync = SyncCoordinator.shared
        if sync.isSyncing { return "Syncing progress…" }
        if let date = sync.lastSyncDate {
            return "Last sync \(date.formatted(date: .abbreviated, time: .shortened))"
        }
        return "Reading and listening"
    }

    var body: some View {
        @Bindable var progress = UserProgressStore.shared
        let canSync = ProfileSession.owner.serverSyncEnabled
        TVSettingsPage(title: "Sync", icon: "icloud", detail: "To share servers, open Settings › Sync in Enve on your iPhone and turn on Sync to Apple TV.") {
            List {
                Section(enabled ? cloudStatus : "Server settings") {
                    Toggle("Sync Servers via iCloud", isOn: $enabled)
                        .onChange(of: enabled) { _, value in cloud.isEnabled = value }
                }
                Section(progress.syncProgressToServer ? progressStatus : "Reading and listening") {
                    Toggle("Sync Progress with Servers", isOn: $progress.syncProgressToServer)
                        .disabled(!canSync)
                }
                if enabled || (canSync && progress.syncProgressToServer) {
                    Button(syncing ? "Syncing…" : "Sync Now") {
                        syncing = true
                        Task {
                            if enabled { await cloud.syncNow() }
                            if canSync && progress.syncProgressToServer { await SyncCoordinator.shared.manualSync() }
                            syncing = false
                        }
                    }
                    .disabled(syncing || cloud.status == .syncing || SyncCoordinator.shared.isSyncing)
                }
                NavigationLink {
                    ReadTogetherView_tvOS(showingCompanion: $showingCompanion)
                } label: {
                    Label("Read Together with iPhone", systemImage: "iphone")
                }
            }
        }
    }
}

private struct TVAboutSettings: View {
    @Environment(AppState.self) private var appState
    @Environment(LibraryCatalogCoordinator.self) private var catalog
    @State private var count: Int?

    var body: some View {
        let info = Bundle.main.infoDictionary
        let version = info?["CFBundleShortVersionString"] as? String ?? ""
        let build = info?["CFBundleVersion"] as? String ?? ""
        TVSettingsPage(title: "Enve Book Player", icon: "books.vertical.fill", detail: "Version \(version) (\(build))") {
            VStack(spacing: 30) {
                LabeledContent("tvOS", value: UIDevice.current.systemVersion)
                LabeledContent("Servers", value: appState.providerConnections.connections.count.formatted())
                LabeledContent("Books", value: count?.formatted() ?? "…")
                LabeledContent("Library", value: catalog.isRefreshing ? "Refreshing…" : "Idle")
            }
            .padding(48)
            .background(.thinMaterial, in: RoundedRectangle(cornerRadius: 32))
            .task(id: catalog.isRefreshing) { count = await appState.bookStore.bookCount() }
        }
    }
}
