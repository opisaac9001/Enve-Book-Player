#if os(iOS)
import SwiftUI
import UniformTypeIdentifiers

struct StorytellerUploadLink: View {
    let model: AdminStorytellerModel

    var body: some View {
        AdminLinkRow(
            systemImage: "arrow.up.doc", title: "Upload books",
            caption: "Ebooks, audio tracks and narrated EPUBs"
        ) {
            StorytellerUploadScreen(model: model)
        }
    }
}

private struct StorytellerUploadScreen: View {
    let model: AdminStorytellerModel
    @Environment(\.hearth) private var hearth
    @State private var replace = false
    @State private var search = ""
    @State private var limit = 24
    @State private var books: [StorytellerManagementBook] = []
    @State private var target: StorytellerManagementBook?
    @State private var format = StorytellerUploadFormat.ebook
    @State private var selected: [StorytellerUploadAsset] = []
    @State private var choosing = false
    @State private var confirming = false
    @State private var loading = false
    @State private var transfer: Task<Void, Never>?
    @State private var progress: Double = 0
    @State private var notice: String?

    private var canCreate: Bool { model.currentUser?.permissions.bookCreate == true }
    private var canReplace: Bool { model.currentUser?.permissions.bookUpdate == true && model.currentUser?.permissions.bookList == true }
    private var provider: StorytellerProvider? {
        model.profileSession.appState.getProvider(model.connection.id) as? StorytellerProvider
    }
    private var fileTypes: [UTType] {
        format == .audiobook ? [.audio, .mpeg4Movie, UTType(filenameExtension: "m4b") ?? .audio]
            : [UTType(filenameExtension: "epub") ?? .data]
    }
    private var destination: String {
        guard replace, let target else { return "New book" }
        return "\(target.title) · \(target.author ?? "Unknown author") · \(target.id.prefix(8))"
    }
    private var offlineNotice: String {
        "Existing offline copies stay unchanged. After indexing, refresh the library and download the new version on each device."
    }

    private var summary: String {
        let files = selected.prefix(3).map(\.filename).joined(separator: ", ")
        let extra = selected.count > 3 ? " and \(selected.count - 3) more" : ""
        let message = replace
            ? "This replaces the entire \(format.label.lowercased()) for this book. Existing files may be lost and alignment may need to be rebuilt. \(offlineNotice)"
            : "Storyteller will import these files together as one book."
        return "\(model.connection.name)\n\(destination)\n\(files)\(extra)\n\n\(message)"
    }

    var body: some View {
        AdminSubScreen(overline: "Storyteller", title: "Upload books") {
            if canCreate || canReplace {
                Group {
                    destinationCard
                    filesCard
                }
                .disabled(transfer != nil)
                actionCard
            } else {
                AdminEmptyText("This account needs permission to create books or list and update existing books.")
            }
            if let notice {
                SourcesCard { Text(notice).font(.hearthBody).foregroundStyle(hearth.text) }
            }
        }
        .tint(hearth.ember)
        .hearthSearch(text: $search, prompt: "Search Storyteller books", enabled: replace && target == nil && !loading && transfer == nil)
        .onChange(of: search) { limit = 24 }
        .task { if !canCreate { replace = true } }
        .task(id: replace) {
            target = nil
            selected = []
            notice = nil
            guard replace, canReplace, let provider else { return }
            loading = true
            defer { loading = false }
            do {
                let fetched = try await provider.fetchStorytellerManagementBooks()
                if !Task.isCancelled { books = fetched }
            } catch {
                if !Task.isCancelled { notice = "Could not load books for this source." }
            }
        }
        .fileImporter(isPresented: $choosing, allowedContentTypes: fileTypes, allowsMultipleSelection: format == .audiobook) { result in
            do {
                let urls = try result.get()
                guard !urls.isEmpty else { return }
                if replace || format == .readaloud { selected = [] }
                selected.removeAll { $0.format == format || $0.format == .readaloud }
                selected += urls.map { StorytellerUploadAsset(file: $0, format: format) }
                notice = nil
            } catch {
                notice = "The files could not be opened."
            }
        }
        .alert(replace ? "Replace this format?" : "Upload a new book?", isPresented: $confirming) {
            Button(replace ? "Replace format" : "Upload book", role: replace ? .destructive : nil) { upload() }
            Button("Cancel", role: .cancel) {}
        } message: { Text(summary) }
        .onDisappear { transfer?.cancel() }
    }

    private var destinationCard: some View {
        SourcesCard {
            Overline(model.connection.name)
            if canCreate && canReplace {
                Picker("Destination", selection: $replace) {
                    Text("New book").tag(false)
                    Text("Replace format").tag(true)
                }
                .pickerStyle(.segmented)
            }
            if replace {
                if let target {
                    AdminInfoRow(label: "Replace on", value: destination)
                    Button("Choose another book") { self.target = nil }
                        .accessibilityHint("Change selection from \(target.title)")
                } else if loading {
                    ProgressView()
                } else {
                    let matches = search.isEmpty ? books : books.filter { $0.searchText.localizedStandardContains(search) }
                    if matches.isEmpty { AdminEmptyText("No matching books.") }
                    ForEach(matches.prefix(limit)) { book in
                        Button {
                            target = book
                        } label: {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(book.title).font(.hearthBody).foregroundStyle(hearth.text)
                                Text("\(book.author ?? "Unknown author") · \(book.id.prefix(8))")
                                    .font(.hearthCaption).foregroundStyle(hearth.textSecondary)
                            }
                            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        }
                    }
                    if matches.count > limit {
                        QuietButton(title: "Show more", systemImage: "chevron.down") { limit += 24 }
                    }
                }
            } else {
                AdminEmptyText("Choose an ebook, audio tracks, or both for one book. Upload a narrated EPUB on its own.")
            }
        }
    }

    private var filesCard: some View {
        SourcesCard {
            Overline("Files")
            Picker("Format", selection: $format) {
                ForEach(StorytellerUploadFormat.allCases, id: \.self) { Text($0.label).tag($0) }
            }
            .pickerStyle(.menu)
            .onChange(of: format) { _, _ in if replace { selected = [] } }
            Button { choosing = true } label: {
                Label(format == .audiobook ? "Choose audio tracks" : "Choose EPUB", systemImage: "folder")
            }
            if !selected.isEmpty {
                ForEach(Array(selected.prefix(4).enumerated()), id: \.offset) { _, item in
                    AdminInfoRow(label: item.format.label, value: item.filename)
                }
                if selected.count > 4 { AdminEmptyText("Plus \(selected.count - 4) more files") }
                Button("Clear files") { selected = [] }
            }
        }
    }

    private var actionCard: some View {
        SourcesCard {
            if transfer != nil {
                ProgressView(value: progress) { Text("Uploading · \(progress, format: .percent)") }
                Button("Cancel upload", role: .cancel) { transfer?.cancel() }
            } else {
                Button(replace ? "Review replacement" : "Review upload") { confirming = true }
                    .disabled(selected.isEmpty || (replace && (target == nil || !canReplace)) || (!replace && !canCreate))
            }
        }
    }

    private func invalidateDerivedAssets(bookID: String, format: StorytellerUploadFormat) async {
        let session = model.profileSession
        let key = "\(model.connection.id)_\(bookID)"
        guard !session.isRetired, let book = await session.bookStore.book(uniqueId: key), !session.isRetired,
              book.providerId == model.connection.id, book.source == .storyteller else { return }
        if format == .ebook && (book.mediaType == .audiobook || book.isStorytellerReadAloud) { return }
        if format == .audiobook && book.mediaType != .audiobook { return }
        session.readerArtifacts.clearCachedChapters(bookId: book.stableId)
        if await session.bookStore.cachedChapters(forBookStableId: book.stableId) != nil {
            await session.bookStore.cacheChapters([], forBookStableId: book.stableId)
        }
        guard !session.isRetired else { return }
        session.appState.libraryCache.applyStored(uniqueId: key) {
            $0.chapters = nil
            if format != .ebook { $0.duration = nil }
        }
    }

    private func upload() {
        guard transfer == nil, let provider, provider.connection.url == model.connection.url else {
            notice = "Reopen the Storyteller source and try again."
            return
        }
        guard let account = model.currentUser?.id, !selected.isEmpty, replace ? canReplace && target != nil : canCreate else { return }
        let bookID = replace ? target?.id : nil
        let files = selected
        notice = nil
        progress = 0
        transfer = Task {
            let scoped = files.map(\.file).filter { $0.startAccessingSecurityScopedResource() }
            defer {
                for url in scoped { url.stopAccessingSecurityScopedResource() }
                transfer = nil
            }
            do {
                try await provider.uploadAssets(files, replacing: bookID, expectedAccount: account) { value in
                    Task { @MainActor in progress = max(progress, value) }
                }
                selected = []
                if let bookID {
                    await invalidateDerivedAssets(bookID: bookID, format: files[0].format)
                    notice = "Storyteller received the replacement. \(offlineNotice)"
                } else {
                    notice = "Storyteller received the files. Allow time for indexing before refreshing the library."
                }
                await model.refreshAll()
            } catch {
                if Task.isCancelled || error is CancellationError {
                    notice = "Upload cancelled. Check Storyteller before retrying because the server may already have received files."
                } else {
                    notice = (error as? StorytellerUploadError)?.errorDescription ?? "Could not finish the upload. Check the files and server before retrying."
                }
            }
        }
    }
}
#endif
