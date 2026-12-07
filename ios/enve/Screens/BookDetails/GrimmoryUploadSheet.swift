#if os(iOS)
import SwiftUI

struct GrimmoryUploadSheet: View {
    let book: Book

    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss

    @State private var serverID: UUID?
    @State private var libraries: [GrimmoryUploadLibrary] = []
    @State private var libraryID: Int?
    @State private var pathID: Int?
    @State private var loadedServerID: UUID?
    @State private var loadAttempt = 0
    @State private var loading = false
    @State private var error: String?
    @State private var uploading = false
    @State private var uploaded = false

    private var servers: [LibrarySourceConnectionSummary] { engine.grimmoryUploads.servers }
    private var paths: [GrimmoryUploadPath] {
        libraries.first { $0.id == libraryID }?.paths ?? []
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Text(book.title)
                        .font(.hearthDisplay(22))
                        .foregroundStyle(hearth.text)
                }
                if uploaded {
                    Section {
                        Label("Uploaded to Grimmory", systemImage: "checkmark.circle")
                            .foregroundStyle(hearth.statusOK)
                        if engine.grimmoryUploads.connectedCopies(of: book).isEmpty {
                            Text("Waiting for Grimmory to index this EPUB.")
                        } else {
                            Text("This copy is linked to your Grimmory library.")
                        }
                    }
                } else {
                    Section("Destination") {
                        if servers.isEmpty {
                            Text("No Grimmory connection is available in this profile.")
                        } else {
                            choice("Server", items: servers, name: \.name, selection: $serverID)
                        }
                        if loading {
                            ProgressView("Loading libraries…")
                        } else if let serverID, loadedServerID == serverID {
                            if libraries.isEmpty {
                                Text("This server has no available EPUB libraries with an upload folder.")
                            } else {
                                choice("Library", items: libraries, name: \.name, selection: $libraryID)
                                if libraryID != nil {
                                    choice("Folder", items: paths, name: \.path, selection: $pathID)
                                }
                            }
                        }
                    }
                    .disabled(uploading)

                    if let error {
                        Section {
                            Text(error).foregroundStyle(hearth.statusError)
                            if loadedServerID == nil, serverID != nil {
                                Button("Retry loading libraries") {
                                    loadAttempt += 1
                                }
                                .disabled(loading)
                            }
                        }
                    }

                    Section {
                        if uploading {
                            ProgressView("Uploading EPUB…")
                        } else {
                            Button("Upload EPUB") { startUpload() }
                                .disabled(!canUpload)
                                .accessibilityIdentifier("detail.grimmoryConfirmUpload")
                        }
                    }
                }
            }
            .scrollContentBackground(.hidden)
            .background(HearthBackground())
            .tint(hearth.ember)
            .navigationTitle("Upload to Grimmory")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(uploaded ? "Done" : "Cancel") { dismiss() }
                        .disabled(uploading)
                }
            }
        }
        .interactiveDismissDisabled(uploading)
        .onChange(of: servers.map(\.id), initial: true) { _, ids in
            guard !uploaded, !uploading else { return }
            if let serverID, ids.contains(serverID) { return }
            serverID = ids.count == 1 ? ids.first : nil
        }
        .task(id: DestinationRequest(serverID: serverID, attempt: loadAttempt)) {
            libraries = []
            libraryID = nil
            pathID = nil
            loadedServerID = nil
            error = nil
            loading = false
            if let serverID { await loadLibraries(serverID) }
        }
        .onChange(of: libraryID) { _, _ in
            pathID = paths.count == 1 ? paths.first?.id : nil
            error = nil
        }
    }

    @ViewBuilder
    private func choice<Item: Identifiable>(
        _ title: LocalizedStringKey,
        items: [Item],
        name: KeyPath<Item, String>,
        selection: Binding<Item.ID?>
    ) -> some View {
        if items.count == 1, let item = items.first {
            LabeledContent(title) { Text(item[keyPath: name]) }
        } else {
            Picker(title, selection: selection) {
                Text("Choose…").tag(Optional<Item.ID>.none)
                ForEach(items) { item in
                    Text(item[keyPath: name]).tag(Optional(item.id))
                }
            }
        }
    }

    private struct DestinationRequest: Equatable {
        let serverID: UUID?
        let attempt: Int
    }

    private var canUpload: Bool {
        guard let serverID, let pathID else { return false }
        return loadedServerID == serverID && paths.contains { $0.id == pathID }
    }

    private func loadLibraries(_ id: UUID) async {
        loading = true
        error = nil
        do {
            let result = try await engine.grimmoryUploads.libraries(serverID: id)
            guard !Task.isCancelled, serverID == id else { return }
            libraries = result
            loadedServerID = id
            libraryID = libraries.count == 1 ? libraries.first?.id : nil
            pathID = paths.count == 1 ? paths.first?.id : nil
        } catch {
            guard !Task.isCancelled, serverID == id else { return }
            self.error = error.localizedDescription
        }
        loading = false
    }

    private func startUpload() {
        guard !uploading, canUpload, let serverID, let libraryID, let pathID else { return }
        uploading = true
        error = nil
        Task {
            defer { uploading = false }
            do {
                try await engine.grimmoryUploads.upload(book, serverID: serverID, libraryID: libraryID, pathID: pathID,
                                                      watch: libraries.first { $0.id == libraryID }?.watch)
                uploaded = true
            } catch {
                self.error = error.localizedDescription
            }
        }
    }
}
#endif
