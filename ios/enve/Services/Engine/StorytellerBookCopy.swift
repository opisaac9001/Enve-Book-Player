#if os(iOS)
import Foundation

@MainActor
struct StorytellerBookCopy {
    let session: ProfileSession
    let source: Book

    enum Destination: Hashable {
        case local
        case server(UUID)
    }

    var destinations: [(id: Destination, name: String)] {
        guard !session.isRetired, source.mediaType == .ebook || source.mediaType == .audiobook,
              !source.isReadAloudBook else { return [] }
        var items: [(Destination, String)] = []
        if source.source == .storyteller { items.append((.local, "Local Files")) }
        for server in session.providerConnections.connections
            where server.type == .storyteller && server.isConnected && !server.isArchived && server.id != source.providerId {
            let parts = URLComponents(string: server.url)
            let host = parts?.host ?? ""
            let port = parts?.port.map { ":\($0)" } ?? ""
            let display = host.isEmpty ? server.name : "\(server.name) · \(host)\(port)"
            items.append((.server(server.id), display))
        }
        return items
    }

    private static var active = Set<String>()

    func copy(to destination: Destination, includePlaces: Bool) async throws -> String {
        guard destinations.contains(where: { $0.id == destination }) else { throw CancellationError() }
        var key = "storyteller.copy.\(source.uniqueId).\(destination)"
        let operation = key
        guard Self.active.insert(operation).inserted else {
            throw ProviderError.serverError("This copy is already in progress.")
        }
        defer { Self.active.remove(operation) }

        let target: Book
        var server: StorytellerProvider?
        switch destination {
        case .local:
            let files = try assets().map(\.file)
            let library = LocalLibraryService.fileSharingLibraryId
            if files.count == 1, let file = files.first {
                let digest = try await EpubPublicationFingerprint.sha256(fileURL: file)
                if session.localLibrary.loadBooks(libraryId: library).contains(where: { $0.fileHash == digest }) {
                    throw ProviderError.serverError("This file is already in Local Files.")
                }
            }
            guard !session.isRetired else { throw CancellationError() }
            let imported = try await session.engine.sources.importFiles(urls: files, mode: .groupByFolder)
            guard imported.count == 1, let path = imported.first?.filePath,
                  let local = Self.scannedCopy(path: path, files: session.localLibrary.loadBooks(libraryId: library)) else {
                throw ProviderError.serverError("Couldn’t import this format into Local Files.")
            }
            target = local
        case .server(let id):
            guard let provider = session.appState.getProvider(id) as? StorytellerProvider else {
                throw ProviderError.serverError("Reconnect this Storyteller server to copy the book.")
            }
            server = provider
            let user = try await provider.fetchCurrentUser()
            guard !user.id.isEmpty, !session.isRetired else { throw CancellationError() }
            key += "." + user.id
            let bookID: String
            if let pending = session.defaults.string(forKey: key) {
                bookID = pending
            } else {
                guard user.permissions.bookCreate else {
                    throw ProviderError.serverError("This Storyteller account can’t upload books.")
                }
                guard !session.isRetired else { throw CancellationError() }
                bookID = try await provider.uploadAssets(assets(), expectedAccount: user.id)
                session.defaults.set(bookID, forKey: key)
            }
            target = try await indexedBook(bookID, serverID: id, provider: provider)
            guard try await provider.fetchCurrentUser().id == user.id else { throw CancellationError() }
        }

        guard !session.isRetired, target.stableId != source.stableId, target.mediaType == source.mediaType else {
            throw ProviderError.serverError("Couldn’t verify the destination format. No reading data was transferred.")
        }
        let existing = await session.bookStore.book(uniqueId: target.uniqueId)
        guard !session.isRetired else { throw CancellationError() }
        if existing == nil { await session.bookStore.upsertBooks([target]) }
        guard includePlaces else {
            session.defaults.removeObject(forKey: key)
            return "Copied the book without reading data."
        }
        let latest = await session.bookStore.book(uniqueId: source.uniqueId)
        let origin = latest.flatMap { $0.lastUpdate > source.lastUpdate ? $0 : nil } ?? source
        guard !session.isRetired else { throw CancellationError() }
        let pristine = !Self.hasProgress(target) && existing.map { !Self.hasProgress($0) } != false
        var saved = pristine
        if pristine, Self.hasProgress(origin) {
            if let server, session.serverSyncEnabled, session.progress.syncProgressToServer {
                do {
                    if try await server.fetchPipelinePosition(for: target) != nil {
                        saved = false
                    } else if !session.isRetired {
                        let outcome: StorytellerPositionSendResult
                        if target.mediaType == .ebook {
                            outcome = try await server.updateEbookProgress(for: target, progress: origin.canonicalEbookProgress,
                                epubLocator: origin.epubLocator, observedAt: origin.lastUpdate)
                        } else {
                            outcome = try await server.updateAudiobookProgress(for: target, currentTime: origin.currentTime, observedAt: origin.lastUpdate)
                        }
                        if case .conflict = outcome { saved = false }
                    }
                } catch {
                    saved = false
                }
            }
            guard !session.isRetired else { throw CancellationError() }
            if saved { saved = await savePosition(from: origin, to: existing ?? target) }
        }
        try await copyMarks(to: target)
        session.defaults.removeObject(forKey: key)
        return saved ? "Copied the book and its Enve reading data." : "Copied the book and marks. The destination position was left unchanged."
    }

    static func scannedCopy(path: String, files: [LocalBookFile]) -> Book? {
        // The staging UUID is discarded when the library assigns its file identity.
        let destination = URL(fileURLWithPath: path).standardizedFileURL
        return files.first { URL(fileURLWithPath: $0.filePath).standardizedFileURL == destination }?
            .toBook(libraryId: LocalLibraryService.fileSharingLibraryId)
    }

    private func indexedBook(_ id: String, serverID: UUID, provider: StorytellerProvider) async throws -> Book {
        for attempt in 0..<8 {
            if attempt > 0 { try await Task.sleep(for: .seconds(2)) }
            guard !session.isRetired, destinations.contains(where: { $0.id == .server(serverID) }) else {
                throw CancellationError()
            }
            if let book = try? await provider.fetchFullBookDetails(bookId: id, libraryId: "storyteller-library"),
               book.providerId == serverID, book.id.lowercased() == id.lowercased(),
               book.mediaType == source.mediaType, !source.hasEPUB3MediaOverlay || book.isStorytellerReadAloud {
                return book
            }
        }
        throw ProviderError.serverError("Uploaded. Storyteller hasn’t confirmed this edition yet. Try Copy again to check without uploading twice.")
    }

    private func assets() throws -> [StorytellerUploadAsset] {
        if source.mediaType == .ebook,
           let file = session.downloads.existingReaderAsset(for: source) ?? session.ebooks.offlineEbookURL(for: source),
           file.isFileURL, file.pathExtension.lowercased() == "epub" {
            return [StorytellerUploadAsset(file: file, format: source.hasEPUB3MediaOverlay ? .readaloud : .ebook)]
        }
        if source.mediaType == .audiobook {
            let files: [URL]
            if source.source == .local {
                let paths = source.audioTracks?.compactMap(\.filePath) ?? []
                let urls = paths.isEmpty ? [source.filePath].compactMap { $0 } : paths
                let root = session.storage.documentsDirectory.resolvingSymlinksInPath().path + "/"
                files = urls.map { URL(fileURLWithPath: $0).resolvingSymlinksInPath() }
                guard files.allSatisfy({ $0.path.hasPrefix(root) }),
                      files.count >= (source.audioTracks?.count ?? 0) else {
                    throw ProviderError.serverError("Import the audio into Local Files first.")
                }
            } else if session.localStorage.isAudiobookDownloaded(source) {
                files = session.localStorage.localAudiobookFilesIfExists(for: source) ?? []
            } else {
                files = []
            }
            let tracks = files.map { StorytellerUploadAsset(file: $0, format: .audiobook) }
            if !tracks.isEmpty, tracks.allSatisfy({ $0.mime != nil }) { return tracks }
        }
        throw ProviderError.serverError("Download this EPUB or audiobook first. Only complete, compatible files can be copied.")
    }

    private static func hasProgress(_ book: Book) -> Bool {
        book.isFinished || book.currentTime > 0 || book.canonicalEbookProgress > 0 || book.epubLocator != nil
    }

    private func savePosition(from book: Book, to target: Book) async -> Bool {
        let fraction = target.mediaType == .ebook ? book.canonicalEbookProgress : nil
        let update = AuthoritativeProgressUpdate(
            bookUniqueId: target.uniqueId, stableId: target.stableId,
            currentTime: book.currentTime, duration: target.duration ?? book.duration ?? 0,
            ebookProgress: fraction, epubLocator: book.epubLocator, isFinished: book.isFinished,
            lastUpdate: book.lastUpdate, hideFromContinue: book.isFinished, knownThrough: target.lastUpdate
        )
        await session.bookStore.applyAuthoritativeProgress([update])
        guard !session.isRetired, let stored = await session.bookStore.book(uniqueId: target.uniqueId),
              stored.epubLocator == book.epubLocator, stored.isFinished == book.isFinished,
              stored.currentTime == book.currentTime, stored.ebookProgress == fraction else { return false }
        session.appState.applyStored(uniqueId: target.uniqueId) {
            $0.epubLocator = stored.epubLocator
            $0.ebookProgress = stored.ebookProgress
            $0.currentTime = stored.currentTime
            $0.isFinished = stored.isFinished
            $0.lastUpdate = stored.lastUpdate
            $0.hideFromContinue = stored.hideFromContinue
        }
        return true
    }

    private func copyMarks(to target: Book) async throws {
        let from = source.stableId
        let to = target.stableId
        let store = session.bookStore
        let artifacts = session.readerArtifacts
        let savedBookmarks = await store.bookmarks(forBookStableId: from)
        let savedNotes = await store.annotations(forBookStableId: from)
        guard !session.isRetired else { throw CancellationError() }
        var bookmarks = artifacts.loadBookmarks(bookId: to)
        var notes = artifacts.loadAnnotations(bookId: to)
        var ids = Set<String>()
        for item in artifacts.loadBookmarks(bookId: from) + savedBookmarks where ids.insert(item.id).inserted {
            if let copy = Self.clone(item, to: to) { bookmarks.append(copy) }
        }
        ids.removeAll()
        for item in artifacts.loadAnnotations(bookId: from) + savedNotes where ids.insert(item.id).inserted {
            if let copy = Self.clone(item, to: to) { notes.append(copy) }
        }
        artifacts.saveBookmarks(bookId: to, bookmarks: bookmarks)
        artifacts.saveAnnotations(bookId: to, annotations: notes)
        let recent = ReaderRecentPlaces(bookID: to, defaults: session.defaults)
        if recent.places.isEmpty {
            recent.replace(ReaderRecentPlaces(bookID: from, defaults: session.defaults).places)
        }
        for item in bookmarks { await store.upsertBookmark(item, bookStableId: to) }
        for item in notes { await store.upsertAnnotation(item, bookStableId: to) }
    }

    static func clone(_ item: Bookmark, to id: String) -> Bookmark? {
        guard !item.isRemotePlaceholder else { return nil }
        return Bookmark(bookId: id, position: item.position, title: item.title, note: item.note,
            timestamp: item.timestamp, locator: item.locator, mediaType: item.mediaType, chapterTitle: item.chapterTitle)
    }

    static func clone(_ item: ReaderAnnotation, to id: String) -> ReaderAnnotation? {
        guard !item.isRemotePlaceholder else { return nil }
        return ReaderAnnotation(bookId: id, locator: item.locator, position: item.position, text: item.text,
            note: item.note, colorHex: item.colorHex, style: item.style, chapterTitle: item.chapterTitle,
            createdAt: item.createdAt, updatedAt: item.updatedAt)
    }
}
#endif
