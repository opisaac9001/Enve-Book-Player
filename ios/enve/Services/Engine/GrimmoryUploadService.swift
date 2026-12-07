#if os(iOS)
import Foundation

enum GrimmoryUploadState: Equatable {
    case unavailable, available, uploading, awaitingIndex
}

@MainActor
@Observable
final class GrimmoryUploadService {
    private weak var session: ProfileSession?
    private var uploading: Set<String> = []
    private(set) var revision = 0
    @ObservationIgnored private var reconciliation: Task<Void, Never>?
    private var cachedReceipts: [String: Receipt]?
    private let receiptKey = "grimmory.uploads.awaitingIndex"

    init(session: ProfileSession?) {
        self.session = session
    }

    var servers: [LibrarySourceConnectionSummary] {
        guard let session, !session.isRetired else { return [] }
        return session.appState.providerConnections.connections.compactMap {
            guard $0.type == .booklore, $0.isConnected, !$0.isArchived else { return nil }
            return .init(id: $0.id, name: $0.name, type: $0.type)
        }
    }

    func state(for book: Book) async -> GrimmoryUploadState {
        guard let session, !servers.isEmpty, await epubFile(for: book, importer: session.ebooks) != nil else { return .unavailable }
        return await catalogState(for: book, session: session)
    }

    private func catalogState(for book: Book, session: ProfileSession) async -> GrimmoryUploadState {
        let key = workKey(for: book, session: session)
        let originalKey = session.workOverrides.effectiveWorkKey(stableId: book.stableId, computed: WorkIdentity.workKey(for: book))
        let keys = key == originalKey || originalKey.isEmpty ? [key] : [key, originalKey]
        if let receipt = receipts(session)[book.uniqueId], servers.contains(where: { $0.id == receipt.serverID }) {
            if receipt.remoteID == nil { resumeLinking() }
            return receipt.remoteID == nil ? .awaitingIndex : .unavailable
        }
        for candidate in keys {
            let view = await session.engine.library.workView(workKey: candidate)
            let activeServers = Set(servers.map(\.id))
            guard !activeServers.isEmpty else { return .unavailable }
            if view?.editions.contains(where: { edition in
                edition.sources.contains {
                    $0.source == .booklore && activeServers.contains($0.providerId)
                        && EbookFormat.from(fileExtension: $0.ebookFormat ?? "") == .epub
                }
            }) == true {
                if receipts(session)[key]?.libraryID == nil { removeReceipt(key, session: session) }
                return .unavailable
            }
        }
        if uploading.contains(key) { return .uploading }
        if hasPendingReceipt(key, session: session) {
            return .awaitingIndex
        }
        return .available
    }

    func libraries(serverID: UUID) async throws -> [GrimmoryUploadLibrary] {
        try await provider(serverID).uploadLibraries()
    }

    func upload(_ book: Book, serverID: UUID, libraryID: Int, pathID: Int, watch: Bool? = nil) async throws {
        guard let session, let file = await epubFile(for: book, importer: session.ebooks),
              await catalogState(for: book, session: session) == .available else {
            throw ProviderError.serverError("This EPUB is no longer available to upload.")
        }
        let key = workKey(for: book, session: session)
        let destination = try provider(serverID)
        guard !hasPendingReceipt(key, session: session), uploading.insert(key).inserted else {
            throw ProviderError.serverError("This EPUB has already been submitted.")
        }
        revision += 1
        defer {
            uploading.remove(key)
            revision += 1
        }

        let title = book.title.trimmingCharacters(in: .whitespacesAndNewlines)
        let filename = (title.isEmpty ? file.deletingPathExtension().lastPathComponent : title) + ".epub"
        let digest = try await EpubPublicationFingerprint.sha256(fileURL: file)
        let bytes = try file.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
        let started = Date()
        try await destination.uploadEPUB(file, filename: filename, libraryID: libraryID, pathID: pathID)
        recordAccepted(book, serverID: serverID, libraryID: libraryID, pathID: pathID, bytes: bytes, digest: digest, at: started)
        guard !session.isRetired else { return }
        Task {
            if watch == false { try? await destination.requestUploadLibraryScan(libraryID) }
            guard !session.isRetired else { return }
            await session.catalog.refreshLibrary(providerId: serverID, libraryId: String(libraryID))
            revision += 1
        }
    }

    func recordAccepted(_ book: Book, serverID: UUID, libraryID: Int, pathID: Int, bytes: Int, digest: String, at date: Date) {
        guard let session else { return }
        var stored = receipts(session)
        stored[book.uniqueId] = Receipt(serverID: serverID, date: date, libraryID: libraryID, pathID: pathID,
                                        title: book.title, bytes: bytes, digest: digest, workKey: workKey(for: book, session: session))
        save(stored, session: session)
        resumeLinking()
    }

    private func provider(_ id: UUID) throws -> BookloreProvider {
        guard servers.contains(where: { $0.id == id }),
              let provider = session?.appState.getProvider(id) as? BookloreProvider else {
            throw ProviderError.serverError("The Grimmory connection is unavailable.")
        }
        return provider
    }

    private func workKey(for book: Book, session: ProfileSession) -> String {
        var ebook = book
        ebook.mediaType = .ebook
        let key = session.workOverrides.effectiveWorkKey(stableId: book.stableId, computed: WorkIdentity.workKey(for: ebook))
        return key.isEmpty ? book.uniqueId : key
    }

    @concurrent
    private func epubFile(for book: Book, importer: LocalEbookImporter) async -> URL? {
        guard book.source != .booklore, book.mediaType != .podcast,
              let file = importer.offlineEbookURL(for: book), EbookFormat.from(fileExtension: file.pathExtension) == .epub,
              let values = try? file.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey]),
              values.isRegularFile == true, (values.fileSize ?? 0) > 0 else { return nil }
        return file
    }

    func retire() async {
        reconciliation?.cancel()
        await reconciliation?.value
    }

    func resumeLinking() {
        guard reconciliation == nil, let session, !session.isRetired,
              receipts(session).values.contains(where: { receipt in
                  receipt.digest != nil && receipt.remoteID == nil && servers.contains { $0.id == receipt.serverID }
              })
        else { return }
        reconciliation = Task { [weak self] in
            guard let self else { return }
            defer { reconciliation = nil }
            var rejectedBySource: [String: Set<String>] = [:]
            for delay in [0, 2, 5, 12, 30] {
                if delay > 0 { try? await Task.sleep(for: .seconds(delay)) }
                guard !Task.isCancelled, !session.isRetired else { return }
                let pending = receipts(session).filter { $0.value.digest != nil && $0.value.remoteID == nil }
                guard !pending.isEmpty else { return }
                for (sourceID, receipt) in pending {
                    guard !Task.isCancelled, !session.isRetired else { return }
                    var rejected = rejectedBySource[sourceID, default: []]
                    await bind(sourceID: sourceID, receipt: receipt, session: session, rejected: &rejected)
                    rejectedBySource[sourceID] = rejected
                }
            }
        }
    }

    private func bind(sourceID: String, receipt: Receipt, session: ProfileSession, rejected: inout Set<String>) async {
        guard let libraryID = receipt.libraryID, let pathID = receipt.pathID, let bytes = receipt.bytes,
              let digest = receipt.digest, let title = receipt.title, let destination = try? provider(receipt.serverID),
              let target = try? await destination.indexedUpload(libraryID: libraryID, pathID: pathID, title: title,
                                                               bytes: bytes, digest: digest, since: receipt.date, rejected: &rejected),
              !Task.isCancelled, !session.isRetired else { return }
        if await session.bookStore.book(uniqueId: target.uniqueId) == nil { await session.bookStore.upsertBooks([target]) }
        var stored = receipts(session)
        guard var current = stored[sourceID], current.digest == digest, current.serverID == receipt.serverID,
              current.remoteID == nil, !session.isRetired else { return }
        current.remoteID = target.uniqueId
        stored[sourceID] = current
        save(stored, session: session)
        revision += 1

        guard session.serverSyncEnabled, session.progress.syncProgressToServer,
              let source = await session.bookStore.book(uniqueId: sourceID),
              source.canonicalEbookProgress > 0 else { return }
        do {
            if let state = try await destination.fetchEbookProgressState(for: target), state.progress > 0,
               source.lastUpdate <= (state.updatedAt ?? .distantPast) { return }
        } catch { return }
        await session.sync.pushProgress(book: source, forceImmediate: true, domain: .ebook)
    }

    func linkedBook(for source: Book) async -> Book? {
        guard source.source != .booklore, let session, !session.isRetired,
              let receipt = receipts(session)[source.uniqueId], let remoteID = receipt.remoteID,
              session.appState.providerConnections.connections.contains(where: { $0.id == receipt.serverID && !$0.isArchived && $0.type == .booklore })
        else { return nil }
        if let target = await session.bookStore.book(uniqueId: remoteID), target.providerId == receipt.serverID, target.source == .booklore {
            return target
        }
        // Rebuilds can remove cached rows; verify the publication again instead of guessing a replacement ID.
        var stored = receipts(session)
        if stored[source.uniqueId]?.remoteID == remoteID {
            stored[source.uniqueId]?.remoteID = nil
            save(stored, session: session)
            resumeLinking()
        }
        return nil
    }

    func connectedCopies(of book: Book) -> Set<String> {
        guard let session, !session.isRetired else { return [] }
        let stored = receipts(session)
        if book.source == .booklore {
            return Set(stored.compactMap { $0.value.remoteID == book.uniqueId && $0.value.serverID == book.providerId ? $0.key : nil })
        }
        if let remoteID = stored[book.uniqueId]?.remoteID { return [remoteID] }
        return []
    }

    func mirrorPosition(of book: Book) async {
        guard let session, !session.isRetired else { return }
        for id in connectedCopies(of: book) {
            guard let copy = await session.bookStore.book(uniqueId: id), !session.isRetired,
                  copy.lastUpdate <= book.lastUpdate || copy.canonicalEbookProgress == 0 else { continue }
            let progress = book.canonicalEbookProgress
            await session.bookStore.updateEbookProgress(uniqueId: id, ebookProgress: progress, epubLocator: book.epubLocator,
                                                       isFinished: book.isFinished, lastUpdate: book.lastUpdate)
            session.appState.applyStored(uniqueId: id) {
                $0.epubLocator = book.epubLocator
                $0.ebookProgress = progress
                $0.lastUpdate = book.lastUpdate
                $0.isFinished = book.isFinished
            }
        }
    }

    private struct Receipt: Codable {
        let serverID: UUID
        let date: Date
        var libraryID: Int?
        var pathID: Int?
        var title: String?
        var bytes: Int?
        var digest: String?
        var workKey: String?
        var remoteID: String?
    }

    private func receipts(_ session: ProfileSession) -> [String: Receipt] {
        if let cachedReceipts { return cachedReceipts }
        let stored = session.defaults.data(forKey: receiptKey).flatMap { try? JSONDecoder().decode([String: Receipt].self, from: $0) } ?? [:]
        let active = stored.filter { $0.value.digest != nil || Date().timeIntervalSince($0.value.date) < 24 * 60 * 60 }
        cachedReceipts = active
        return active
    }

    private func hasPendingReceipt(_ key: String, session: ProfileSession) -> Bool {
        let ids = Set(servers.map(\.id))
        return receipts(session).contains { entry in
            (entry.key == key || entry.value.workKey == key) && ids.contains(entry.value.serverID)
                && (entry.value.digest != nil || Date().timeIntervalSince(entry.value.date) < 24 * 60 * 60)
        }
    }

    private func removeReceipt(_ key: String, session: ProfileSession) {
        var stored = receipts(session)
        if stored.removeValue(forKey: key) != nil { save(stored, session: session) }
    }

    private func save(_ receipts: [String: Receipt], session: ProfileSession) {
        cachedReceipts = receipts
        session.defaults.set(try? JSONEncoder().encode(receipts), forKey: receiptKey)
    }
}
#endif
