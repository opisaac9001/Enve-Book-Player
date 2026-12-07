import Foundation

/// A book a series batch still has to visit. Only identity is kept; the book is looked up again before it downloads,
/// so no provider credential, signed URL, or cached metadata outlives the run that listed it.
nonisolated struct SeriesDownloadEntry: Codable, Equatable {
    let uniqueId: String
    let downloadKey: String
    let bookId: String
    let providerId: UUID
    let libraryId: String
    let source: Book.BookSource
    let sourceFingerprint: String?
    let usesFingerprints: Bool
    /// A library row existed when queued, so a later miss means the book was removed rather than never stored.
    let isStored: Bool
    /// Hand-offs to the download service whose outcome the batch has not recorded yet.
    var admissions = 0

    init(book: Book, isStored: Bool, sourceFingerprint: String? = nil) {
        usesFingerprints = Self.requiresFingerprints(book)
        uniqueId = usesFingerprints ? ServerMirrorFingerprint.cursor(book.uniqueId) : book.uniqueId
        downloadKey = Self.queueKey(for: book)
        bookId = usesFingerprints ? "" : book.id
        providerId = book.providerId
        libraryId = book.libraryId.contains("://") ? "" : book.libraryId
        source = book.source
        self.isStored = isStored
        self.sourceFingerprint = sourceFingerprint
    }

    func identifies(_ book: Book) -> Bool {
        let bookKey = usesFingerprints ? ServerMirrorFingerprint.cursor(book.uniqueId) : book.uniqueId
        return bookKey == uniqueId && book.source == source && book.providerId == providerId
            && Self.queueKey(for: book) == downloadKey
    }

    static func queueKey(for book: Book) -> String {
        requiresFingerprints(book) ? "digest:\(ServerMirrorFingerprint.cursor(book.downloadKey))" : book.downloadKey
    }

    @MainActor
    static func fingerprint(for connection: ServerConnection) -> String {
        let account = ServerMirrorFingerprint.accountKey(for: connection)
        return ServerMirrorFingerprint.cursor("\(connection.url)\u{0}\(account)")
    }

    private static func requiresFingerprints(_ book: Book) -> Bool {
        book.source == .opds || [book.id, book.uniqueId, book.downloadKey, book.libraryId].contains { $0.contains("://") }
    }
}

nonisolated struct SeriesDownloadRecord: Codable, Equatable {
    let id: String
    /// Books not yet finished with, in reading order.
    var entries: [SeriesDownloadEntry]
    var consecutiveFailures = 0
}

/// The profile's unfinished Download Series batches, so each continues after relaunch in its original order.
final class SeriesDownloadQueueStore {
    private let fileURL: URL
    private var records: [SeriesDownloadRecord] = []
    private var loadError: Error?

    init(storage: ProfileStorageLocations) {
        fileURL = storage.applicationSupportDirectory.appendingPathComponent("Enve/Downloads/SeriesDownloadQueue.json")
        do {
            guard FileManager.default.fileExists(atPath: fileURL.path) else { return }
            let data = try Data(contentsOf: fileURL)
            do {
                records = try JSONDecoder().decode([SeriesDownloadRecord].self, from: data)
            } catch {
                let preserved = fileURL.deletingLastPathComponent()
                    .appendingPathComponent("SeriesDownloadQueue.corrupt-\(UUID().uuidString).json")
                try FileManager.default.moveItem(at: fileURL, to: preserved)
            }
        } catch {
            loadError = error
        }
    }

    var hasPendingBatches: Bool { !records.isEmpty }

    func pendingBatches() throws -> [SeriesDownloadRecord] {
        if let loadError { throw loadError }
        return records
    }

    func save(_ record: SeriesDownloadRecord) throws {
        var next = records
        if let index = next.firstIndex(where: { $0.id == record.id }) {
            next[index] = record
        } else {
            next.append(record)
        }
        try persist(next)
    }

    func remove(id: String) throws {
        guard records.contains(where: { $0.id == id }) else { return }
        try persist(records.filter { $0.id != id })
    }

    private func persist(_ next: [SeriesDownloadRecord]) throws {
        if let loadError { throw loadError }
        if next.isEmpty {
            if FileManager.default.fileExists(atPath: fileURL.path) {
                try FileManager.default.removeItem(at: fileURL)
            }
        } else {
            let directory = fileURL.deletingLastPathComponent()
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            try AtomicDownloadDirectory.makeBackgroundReadable(directory)
            try JSONEncoder().encode(next).write(to: fileURL, options: .atomic)
            try AtomicDownloadDirectory.makeBackgroundReadable(fileURL)
        }
        records = next
    }
}
