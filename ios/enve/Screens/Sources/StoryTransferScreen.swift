#if os(iOS)
import SwiftUI
import UniformTypeIdentifiers

struct StoryTransferScreen: View {
    let session: ProfileSession

    @State private var folder: StorySyncFolder?

    var body: some View {
        Group {
            if let folder {
                StoryTransferForm(session: session, folder: folder)
            } else {
                HearthBackground()
            }
        }
        .onAppear {
            guard folder == nil else { return }
            folder = StorySyncFolder(session: session)
        }
    }
}

private struct StoryTransferForm: View {
    let session: ProfileSession
    @Bindable var folder: StorySyncFolder

    private enum Tool: String, Identifiable {
        case nearby, manage, index, notebook, sync
        var id: String { rawValue }
    }
    @State private var tool: Tool?

    private enum PickerKind { case restore, folder }

    private struct PendingRestore: Identifiable {
        let id = UUID()
        let data: Data
        let summary: String
    }

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var picker: PickerKind?
    @State private var isPickerPresented = false
    @State private var exportDocument: StoryArchiveDocument?
    @State private var pendingRestore: PendingRestore?
    @State private var pendingFolder: URL?
    @State private var isWorking = false
    @State private var message: String?
    @State private var errorMessage: String?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    header
                    SourcesCard {
                        Overline("Library tools")
                        EmberButton(title: "Share by QR code", systemImage: "qrcode", tint: nil) { tool = .nearby }
                            .accessibilityIdentifier("story-nearby-open")
                            .accessibilityHint("Send or receive stories with another device on the same Wi-Fi")
                        VStack(spacing: 0) {
                            toolRow("Manage stories", subtitle: "Merge, split, edit, export and free space", systemImage: "books.vertical", .manage)
                            Divider().overlay(hearth.hairline)
                            toolRow("Story index", subtitle: "Names, places and terms by chapter", systemImage: "list.bullet.indent", .index)
                            Divider().overlay(hearth.hairline)
                            toolRow("Notebook", subtitle: "Bookmarks, highlights and notes", systemImage: "book.closed", .notebook)
                            Divider().overlay(hearth.hairline)
                            toolRow("Sync review", subtitle: "Conflicts and items removed elsewhere", systemImage: "arrow.triangle.2.circlepath", .sync)
                        }
                    }
                    transferCard
                    syncCard
                    if let message {
                        Text(message)
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("story-transfer-message")
                    }
                    if let errorMessage {
                        SourcesErrorText(message: errorMessage)
                    }
                }
                .padding(24)
            }
            .scrollIndicators(.hidden)
            .accessibilityIdentifier("story-transfer-screen")
            .background(HearthBackground())
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Done") { dismiss() }
                        .foregroundStyle(hearth.ember)
                }
            }
        }
        .disabled(isWorking || folder.isSyncing)
        .onChange(of: message) { _, text in
            if let text { AccessibilityNotification.Announcement(text).post() }
        }
        .onChange(of: errorMessage) { _, text in
            if let text { AccessibilityNotification.Announcement(text).post() }
        }
        .sheet(item: $tool) { selected in
            switch selected {
            case .nearby: StoryNearbyScreen(session: session)
            case .manage: StoryManagementScreen(session: session)
            case .index: StoryIndexScreen(session: session)
            case .notebook: StoryNotebookScreen(session: session)
            case .sync: StorySyncReviewScreen(session: session)
            }
        }
        .fileImporter(
            isPresented: $isPickerPresented,
            allowedContentTypes: picker == .folder ? [.folder] : [.json]
        ) { result in
            handlePick(result)
        }
        .fileExporter(
            isPresented: Binding(get: { exportDocument != nil }, set: { if !$0 { exportDocument = nil } }),
            document: exportDocument,
            contentType: .json,
            defaultFilename: "Enve Stories"
        ) { result in
            switch result {
            case .success: message = "Library exported."
            case .failure(let error): errorMessage = error.localizedDescription
            }
        }
        .alert("Restore library?", isPresented: Binding(get: { pendingRestore != nil }, set: { if !$0 { pendingRestore = nil } }), presenting: pendingRestore) { restore in
            Button("Restore") { perform { message = try await StoryTransfer(session: session).restore(restore.data) } }
            Button("Cancel", role: .cancel) {}
        } message: { restore in
            Text("\(restore.summary)\n\nMatching stories, chapters, progress, bookmarks, highlights and notes in this library will be updated.")
        }
        .alert("Sync with this folder?", isPresented: Binding(get: { pendingFolder != nil }, set: { if !$0 { pendingFolder = nil } }), presenting: pendingFolder) { url in
            Button("Connect") { connect(url) }
            Button("Cancel", role: .cancel) {}
        } message: { url in
            Text("Enve will read story files in “\(url.lastPathComponent)” and upload your web stories, chapters and annotations there each time it syncs.")
        }
    }

    private var header: some View {
        VStack(alignment: .leading, spacing: 14) {
            Overline("Web stories")
            Text("Story library")
                .font(.hearthDisplay(26))
                .foregroundStyle(hearth.text)
                .accessibilityAddTraits(.isHeader)
            Text("Share selected stories over Wi-Fi with an encrypted QR transfer. Backups and shared folders use plain JSON and can include your reading positions and notes.")
                .font(.hearthBody)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private func toolRow(_ title: String, subtitle: String, systemImage: String, _ target: Tool) -> some View {
        Button { tool = target } label: {
            HStack(spacing: 14) {
                Image(systemName: systemImage)
                    .font(.hearthUI(17, weight: .medium))
                    .foregroundStyle(hearth.ember)
                    .frame(minWidth: 28)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.hearthUI(16, weight: .medium))
                        .foregroundStyle(hearth.text)
                    Text(subtitle)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 8)
                Image(systemName: "chevron.right")
                    .font(.hearthUI(13, weight: .semibold))
                    .foregroundStyle(hearth.textSecondary)
            }
            .padding(.vertical, 10)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(title)
        .accessibilityHint(subtitle)
    }

    private var transferCard: some View {
        SourcesCard {
            Overline("Backup")
            QuietButton(title: "Export library", systemImage: "square.and.arrow.up") {
                perform { exportDocument = StoryArchiveDocument(data: try await StoryTransfer(session: session).export()) }
            }
            .accessibilityHint("Saves your web stories to a JSON file you choose")
            .accessibilityIdentifier("story-transfer-export")
            QuietButton(title: "Restore library", systemImage: "square.and.arrow.down") {
                present(.restore)
            }
            .accessibilityHint("Opens an Enve or Still Reader library file and shows what it contains before restoring")
            .accessibilityIdentifier("story-transfer-restore")
        }
    }

    private var syncCard: some View {
        SourcesCard {
            Overline("Folder sync")
                .onReceive(NotificationCenter.default.publisher(for: UserDefaults.didChangeNotification)) { _ in
                    folder.refreshStatus()
                }
            if folder.isConnected {
                let name = folder.folderName ?? "Saved folder"
                Text("Syncing with “\(name)”")
                    .font(.hearthBody)
                    .foregroundStyle(hearth.text)
                if folder.summary.needsRetry && !folder.isSyncing {
                    Text("1 sync pending. Changes are saved on this device.")
                        .font(.hearthCaption)
                }
                if let status = folder.lastStatus {
                    Text(lastStatusText(status))
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("story-sync-status")
                }
                EmberButton(title: folder.isSyncing ? "Syncing…" : "Sync now", systemImage: "arrow.triangle.2.circlepath", tint: nil) {
                    Task { await folder.syncNow() }
                }
                .accessibilityIdentifier("story-sync-now")
                QuietButton(title: "Disconnect", systemImage: "xmark.circle") {
                    folder.disconnect()
                    message = "Folder sync is off. Files already in the folder were left in place."
                }
                .accessibilityIdentifier("story-sync-disconnect")
            } else {
                Text("Choose the same private folder on each device. Anyone with access can read the stories and notes. Enve syncs when you open the app and sends reading changes separately from the story text.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                QuietButton(title: "Choose sync folder", systemImage: "folder.badge.plus") {
                    present(.folder)
                }
                .accessibilityIdentifier("story-sync-connect")
            }
        }
    }

    private func lastStatusText(_ status: String) -> String {
        guard let date = folder.lastDate else { return status }
        return "\(status) \(date.formatted(.relative(presentation: .named)))"
    }

    private func present(_ kind: PickerKind) {
        picker = kind
        isPickerPresented = true
    }

    private func handlePick(_ result: Result<URL, Error>) {
        errorMessage = nil
        message = nil
        guard case .success(let url) = result else {
            if case .failure(let error) = result, (error as? CocoaError)?.code != .userCancelled {
                errorMessage = error.localizedDescription
            }
            return
        }
        switch picker {
        case .folder: pendingFolder = url
        case .restore: loadRestore(url)
        case nil: break
        }
    }

    private func loadRestore(_ url: URL) {
        perform {
            let data = try await Task.detached(priority: .userInitiated) {
                let scoped = url.startAccessingSecurityScopedResource()
                defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
                guard size <= 96 << 20 else { throw StorySyncFolder.FolderError.tooLarge(url.lastPathComponent) }
                return try Data(contentsOf: url)
            }.value
            pendingRestore = PendingRestore(data: data, summary: try StoryTransfer.preview(data))
        }
    }

    private func connect(_ url: URL) {
        do {
            try folder.connect(url)
            Task { await folder.syncNow() }
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    private func perform(_ work: @escaping @MainActor () async throws -> Void) {
        errorMessage = nil
        message = nil
        isWorking = true
        Task {
            defer { isWorking = false }
            do { try await work() } catch is CancellationError {} catch { errorMessage = error.localizedDescription }
        }
    }
}

nonisolated private struct StoryArchiveDocument: FileDocument {
    static let readableContentTypes: [UTType] = [.json]

    let data: Data

    init(data: Data) { self.data = data }

    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }
        self.data = data
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}

struct StorySyncForegroundHook: ViewModifier {
    let session: ProfileSession

    @Environment(\.scenePhase) private var scenePhase

    func body(content: Content) -> some View {
        content.onChange(of: session.sync.isEbookReaderOpen) { _, open in
            if !open { StorySyncFolder.enqueue(session) }
        }.task(id: scenePhase) {
            guard scenePhase == .active, !session.isRetired else { return }
            let folder = StorySyncFolder(session: session)
            if folder.isConnected {
                StorySyncFolder.enqueue(session)
                _ = await session.engine.sources.webFollows.checkDueFollows()?.value
            }
            var delay = 15
            while !Task.isCancelled && !session.isRetired {
                await folder.waitForWork()
                guard !Task.isCancelled, !session.isRetired else { return }
                if !session.sync.isEbookReaderOpen { await folder.syncNow() }
                guard folder.pending else {
                    delay = 15
                    continue
                }
                do { try await Task.sleep(for: .seconds(delay)) } catch { return }
                delay = min(300, delay * 2)
            }
        }
    }
}
#endif
