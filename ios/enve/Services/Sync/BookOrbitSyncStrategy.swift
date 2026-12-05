import Foundation
import Logging

@MainActor
final class BookOrbitSyncStrategy: ProviderSyncStrategy {
    let id = "bookorbit"
    let displayName = "BookOrbit"

    private let minimumServerSyncInterval: TimeInterval = 60
    private var lastSyncTime: Date?
    private var lastFullArtifactPass: [UUID: Date] = [:]
    private let fullArtifactPassInterval: TimeInterval = 24 * 60 * 60
    private let playbackState: any PlaybackStateProvider
    private let providerConnections: any ProviderConnectionAccessing
    private let books: any BookQuerying
    private let bookWriter: any BookWriting
    private let libraryCache: LibraryBookCache
    private let pendingSync: PendingSyncQueueStore
    private let mirrorCheckpoints: ServerMirrorCheckpointStore
    private let lastOpened: LastOpenedBookStore
    private let readerArtifacts: BookOrbitReaderArtifactSync
    private let historySync: ProviderHistorySessionSync
    private let isEbookReaderOpen: @MainActor () -> Bool
    // Resolved on demand so registration does not construct the session's progress owner.
    private let progressStore: @MainActor () -> UserProgressStore

    init(
        providerConnections: any ProviderConnectionAccessing,
        books: any BookQuerying,
        bookWriter: any BookWriting,
        libraryCache: LibraryBookCache,
        playbackState: any PlaybackStateProvider,
        pendingSync: PendingSyncQueueStore,
        mirrorCheckpoints: ServerMirrorCheckpointStore,
        lastOpened: LastOpenedBookStore,
        historySync: ProviderHistorySessionSync,
        readerArtifacts: BookOrbitReaderArtifactSync,
        isEbookReaderOpen: @escaping @MainActor () -> Bool,
        progress: @escaping @MainActor () -> UserProgressStore
    ) {
        self.providerConnections = providerConnections
        self.books = books
        self.bookWriter = bookWriter
        self.libraryCache = libraryCache
        self.playbackState = playbackState
        self.pendingSync = pendingSync
        self.mirrorCheckpoints = mirrorCheckpoints
        self.lastOpened = lastOpened
        self.historySync = historySync
        self.readerArtifacts = readerArtifacts
        self.isEbookReaderOpen = isEbookReaderOpen
        self.progressStore = progress
    }

    func sync(force: Bool, launchOptimized: Bool) async -> ProviderSyncResult {
        let now = Date()
        if !force, let last = lastSyncTime, now.timeIntervalSince(last) < minimumServerSyncInterval {
            return .zero
        }
        lastSyncTime = now

        let connections = providerConnections.activeConnections(of: .bookOrbit)
        guard !connections.isEmpty else { return .zero }

        var pulled = 0
        var failedBackends: [String] = []
        var pushed = 0

        for connection in connections {
            guard let provider = providerConnections.provider(for: connection.id) as? BookOrbitProvider else {
                continue
            }
            do {
                if launchOptimized {
                    pulled += try await pullLegacyContinueSnapshot(
                        providerId: connection.id,
                        through: provider
                    )
                    pushed += await historySync.retryPending(providerId: connection.id)
                    let pendingBooks = await userDataBooks(records: [], providerId: connection.id)
                    for book in pendingBooks {
                        let result = await readerArtifacts.sync(book: book, provider: provider)
                        pulled += result.pulled
                        pushed += result.pushed
                    }
                    continue
                }

                let records: [BookOrbitProvider.ActivityRecord]
                do {
                    records = try await provider.fetchActivitySnapshot()
                } catch BookOrbitProvider.ActivitySnapshotError.unsupported {
                    pulled += try await pullLegacyContinueSnapshot(
                        providerId: connection.id,
                        through: provider
                    )
                    pushed += await historySync.retryPending(providerId: connection.id)
                    let books = await userDataBooks(records: [], providerId: connection.id, includeAll: true)
                    for book in books {
                        let result = await readerArtifacts.sync(book: book, provider: provider)
                        pulled += result.pulled
                        pushed += result.pushed
                    }
                    continue
                }

                let result = await apply(
                    records,
                    providerId: connection.id,
                    reconcileMissing: true
                )
                guard result.didApplySnapshot else { continue }
                pulled += result.appliedCount

                let scope = ServerMirrorScope(
                    connectionId: connection.id,
                    accountKey: ServerMirrorFingerprint.accountKey(for: provider.connection),
                    libraryId: nil,
                    domain: .activity
                )
                let fingerprintItems = records.map { record in
                    let rating = record.rating.map { String($0) } ?? ""
                    return "\(record.bookId)|\(record.status.rawValue)|\(record.progress)|\(record.epubLocator ?? record.epubCFI ?? "")|\(rating)|\(record.updatedAt.timeIntervalSince1970)"
                }
                let fingerprint = ServerMirrorFingerprint.activity(fingerprintItems)
                mirrorCheckpoints.commitCompleteSnapshot(
                    scope: scope,
                    syncLevel: .fullSnapshot,
                    fingerprint: fingerprint,
                    itemCount: records.count
                )
                pushed += await historySync.retryPending(providerId: connection.id)
                // Only books with reading activity can have sessions; walking the whole library each sync is too slow.
                let activeBooks = await userDataBooks(records: records, providerId: connection.id)
                pulled += await historySync.pullBookOrbitSessions(provider: provider, books: activeBooks)
                let fullPassDue = lastFullArtifactPass[connection.id].map { now.timeIntervalSince($0) >= fullArtifactPassInterval } ?? true
                let books = fullPassDue
                    ? await userDataBooks(records: records, providerId: connection.id, includeAll: true)
                    : activeBooks
                if fullPassDue { lastFullArtifactPass[connection.id] = now }
                for book in books {
                    let result = await readerArtifacts.sync(book: book, provider: provider)
                    pulled += result.pulled
                    pushed += result.pushed
                }
            } catch {
                if error is CancellationError || (error as? URLError)?.code == .cancelled {
                    return ProviderSyncResult(pulled: pulled, pushed: pushed, failedBackends: failedBackends, wasCancelled: true)
                }
                if !failedBackends.contains(connection.name) { failedBackends.append(connection.name) }
                AppLogger.sync.error("[BookOrbit] activity sync failed: \(error.localizedDescription)")
            }
        }

        if pulled > 0 {
            NotificationCenter.default.post(name: .continueListeningNeedsRefresh, object: nil)
        }
        return ProviderSyncResult(pulled: pulled, pushed: pushed, failedBackends: failedBackends)
    }

    private func pullLegacyContinueSnapshot(
        providerId: UUID,
        through provider: BookOrbitProvider
    ) async throws -> Int {
        let progress = try await provider.fetchUserMediaProgress(libraryId: "")
        let uniqueIds = Set(progress.map(\.uniqueId))
        let booksById = await books.booksByAnyIds(uniqueIds)
        let pendingIds = pendingBookIds(providerId: providerId)
        var updates: [(progress: UserMediaProgress, book: Book)] = []

        for remote in progress {
            guard !pendingIds.uniqueIds.contains("\(providerId)_\(BookOrbitProvider.remoteBookID(remote.libraryItemId))"),
                let book = booksById[remote.uniqueId],
                !pendingIds.stableIds.contains(book.stableId),
                book.providerId == providerId,
                book.id == remote.libraryItemId,
                book.source == .bookOrbit,
                !isActivelyReading(book),
                !Self.serverProgressIsStale(book: book, serverProgress: remote, serverLocator: remote.epubLocator)
            else {
                continue
            }
            updates.append((remote, book))
        }

        await progressStore().applyAuthoritativeServerProgress(updates)
        return updates.count
    }

    private func apply(
        _ records: [BookOrbitProvider.ActivityRecord],
        providerId: UUID,
        reconcileMissing: Bool
    ) async -> (didApplySnapshot: Bool, appliedCount: Int) {
        let uniqueIds = Set(records.map { "\(providerId)_\($0.bookId)" })
        let booksById = await books.booksByAnyIds(uniqueIds)
        let pendingIds = pendingBookIds(providerId: providerId)
        let pendingRatingIds = pendingEditBookIds(.rating, providerId: providerId)
        var updates:
            [(
                progress: UserMediaProgress,
                book: Book,
                hideFromContinue: Bool,
                epubLocator: String?,
                serverReadStatus: String?
            )] = []
        var ratingSnapshots: [Book] = []

        for record in records {
            let uniqueId = "\(providerId)_\(record.bookId)"
            guard !pendingIds.uniqueIds.contains("\(providerId)_\(BookOrbitProvider.remoteBookID(record.bookId))"),
                let book = booksById[uniqueId],
                !pendingIds.stableIds.contains(book.stableId),
                book.providerId == providerId,
                book.id == record.bookId,
                book.source == .bookOrbit
            else {
                continue
            }
            if isActivelyReading(book) { return (false, 0) }
            if !pendingRatingIds.contains(BookOrbitProvider.remoteBookID(record.bookId)), book.personalRating != record.rating,
                let updated = libraryCache.mutateBook(uniqueId: book.uniqueId, { $0.personalRating = record.rating })
            {
                ratingSnapshots.append(updated)
            }
            guard record.hasProgress else { continue }
            let update = activityUpdate(record: record, book: book)
            guard !Self.serverProgressIsStale(
                book: book,
                serverProgress: update.progress,
                serverLocator: update.epubLocator,
                isExplicitReset: record.status == .unread
            ) else {
                continue
            }
            updates.append(update)
        }

        if reconcileMissing {
            let localActivityBooks = await books.booksWithProgress(providerId: providerId)
            let serverBookIds = Set(records.map { BookOrbitProvider.remoteBookID($0.bookId) })
            let resetDate = Date()
            for book in localActivityBooks
            where
                book.source == .bookOrbit
                && !serverBookIds.contains(BookOrbitProvider.remoteBookID(book.id))
                && !pendingIds.uniqueIds.contains("\(providerId)_\(BookOrbitProvider.remoteBookID(book.id))")
                && !pendingIds.stableIds.contains(book.stableId)
            {
                if isActivelyReading(book) { return (false, 0) }
                updates.append(
                    (
                        UserMediaProgress(
                            id: "bookorbit-\(book.id)",
                            libraryItemId: book.id,
                            providerId: providerId,
                            episodeId: nil,
                            currentTime: 0,
                            progress: 0,
                            isFinished: false,
                            duration: book.duration ?? 0,
                            lastUpdate: resetDate,
                            ebookProgress: nil
                        ),
                        book,
                        false,
                        nil,
                        nil
                    )
                )
            }
        }

        if !ratingSnapshots.isEmpty {
            await bookWriter.upsertBooks(ratingSnapshots)
        }
        await progressStore().applyAuthoritativeServerActivity(updates)
        return (true, updates.count + ratingSnapshots.count)
    }

    private func userDataBooks(
        records: [BookOrbitProvider.ActivityRecord],
        providerId: UUID,
        includeAll: Bool = false
    ) async -> [Book] {
        if includeAll {
            return await books.books(
                source: Book.BookSource.bookOrbit.rawValue,
                providerId: providerId
            )
        }
        var ids = Set(records.map { "\(providerId)_\($0.bookId)" })
        ids.formUnion(readerArtifacts.pendingBookIds(providerId: providerId))
        guard !ids.isEmpty else { return [] }
        let lookup = await books.booksByAnyIds(ids)
        var seen = Set<String>()
        return lookup.values
            .filter {
                $0.providerId == providerId
                    && $0.source == .bookOrbit
                    && seen.insert($0.stableId).inserted
            }
    }

    private func activityUpdate(
        record: BookOrbitProvider.ActivityRecord,
        book: Book
    ) -> (
        progress: UserMediaProgress,
        book: Book,
        hideFromContinue: Bool,
        epubLocator: String?,
        serverReadStatus: String?
    ) {
        let isFinished = record.status == .read || record.status == .skimmed
        let hideFromContinue: Bool
        let fraction: Double
        switch record.status {
        case .reading, .rereading:
            hideFromContinue = false
            fraction = record.progress
        case .onHold, .abandoned:
            hideFromContinue = true
            fraction = record.progress
        case .read, .skimmed:
            hideFromContinue = true
            fraction = 1
        case .unread, .wantToRead:
            hideFromContinue = record.status == .wantToRead
            fraction = 0
        }

        let duration = book.duration ?? 0
        let currentTime =
            book.mediaType == .audiobook && duration > 0
            ? duration * fraction
            : 0
        let epubLocator =
            book.mediaType == .ebook
            ? (record.status != .unread ? record.epubLocator : nil) ?? Self.ebookLocator(
                serverCFI: record.epubCFI,
                fraction: fraction,
                book: book,
                clearsMissingLocator: record.status == .unread
            )
            : nil
        return (
            UserMediaProgress(
                id: "bookorbit-\(book.id)",
                libraryItemId: book.id,
                providerId: book.providerId,
                episodeId: nil,
                currentTime: currentTime,
                progress: fraction,
                isFinished: isFinished,
                duration: duration,
                lastUpdate: record.updatedAt,
                ebookProgress: book.mediaType == .ebook ? fraction : nil
            ),
            book,
            hideFromContinue,
            epubLocator,
            record.status.rawValue.uppercased()
        )
    }

    static func ebookLocator(
        serverCFI: String?,
        fraction: Double,
        book: Book,
        clearsMissingLocator: Bool = false
    ) -> String? {
        if clearsMissingLocator { return nil }
        if let cfi = EpubLocationBridge.canonicalFullEPUBCFI(serverCFI) {
            return EpubLocationBridge.readiumLocator(
                href: nil,
                epubCFI: cfi,
                fraction: fraction,
                sourceEngine: .foliate
            )
        }
        if let localLocator = book.epubLocator { return localLocator }
        return EpubLocationBridge.readiumLocator(href: nil, fraction: fraction, sourceEngine: .foliate)
    }

    static func serverProgressIsStale(
        book: Book,
        serverProgress: UserMediaProgress,
        serverLocator: String?,
        isExplicitReset: Bool = false
    ) -> Bool {
        if isExplicitReset { return serverProgress.lastUpdate < book.lastUpdate }
        if book.mediaType == .ebook,
            EpubLocationBridge.canonicalFullEPUBCFI(EpubLocationBridge.epubCFI(from: book.epubLocator)) != nil,
            EpubLocationBridge.canonicalFullEPUBCFI(EpubLocationBridge.epubCFI(from: serverLocator)) == nil,
            ((EpubCFI.jsonObject(serverLocator ?? "")?["locations"] as? [String: Any])?["enveSpineIndex"] as? Int) == nil
        {
            return true
        }
        guard serverProgress.lastUpdate < book.lastUpdate else { return false }
        let usesSeconds = book.mediaType == .audiobook && serverProgress.duration > 0
        return ProgressConflictResolver.resolve(
            localPosition: usesSeconds ? book.currentTime : (book.ebookProgress ?? 0),
            localDate: book.lastUpdate,
            serverPosition: usesSeconds ? serverProgress.currentTime : serverProgress.progress,
            serverDate: serverProgress.lastUpdate,
            localLocator: book.epubLocator,
            serverLocator: serverLocator
        ) == .push
    }

    private func pendingBookIds(providerId: UUID) -> (uniqueIds: Set<String>, stableIds: Set<String>) {
        let stableIds = Set(
            pendingSync.entries.values
                .filter { $0.source == .bookOrbit }
                .map(\.stableId)
        )
        let editedStatusIds = pendingEditBookIds(.readStatus, providerId: providerId)
        return (Set(editedStatusIds.map { "\(providerId)_\($0)" }), stableIds)
    }

    /// Queued rating and status edits overlay the server snapshot until the server acknowledges them.
    private func pendingEditBookIds(_ kind: PendingBookEditKind, providerId: UUID) -> Set<String> {
        (providerConnections.provider(for: providerId) as? BookOrbitProvider)?.pendingEditBookIds(kind) ?? []
    }

    private func isActivelyReading(_ book: Book) -> Bool {
        if playbackState.currentBook?.stableId == book.stableId {
            return true
        }
        return isEbookReaderOpen()
            && lastOpened.stableId == book.stableId
    }
}
