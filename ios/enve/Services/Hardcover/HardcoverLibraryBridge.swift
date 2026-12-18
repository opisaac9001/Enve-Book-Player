#if os(iOS)
import Foundation

nonisolated struct HardcoverLibrarySnapshot: Equatable, Sendable {
    var status: Int?
    var rating: Double?
    var progress: Double?
    var hardcoverBookId: Int?
    var hardcoverSlug: String?
    var updatedAt: String?
    var protectedStatus: Bool
    var canStatus: Bool
    var canRate: Bool
    var canProgress: Bool
    var writableStatuses: Set<Int>? = nil
}

nonisolated enum HardcoverLibraryBridgeError: Error, Equatable {
    case unavailable
    case unsupported
    case stale
    case invalidValue
}

@MainActor
final class HardcoverLibraryBridge {
    static let shared = HardcoverLibraryBridge()

    nonisolated struct Capabilities: Equatable, Sendable {
        var statuses: Set<Int> = []
        var rating = false
        var progress = false
    }

    nonisolated static let wantToRead = 1
    nonisolated static let reading = 2
    nonisolated static let finished = 3
    nonisolated static let paused = 4
    nonisolated static let didNotFinish = 5
    nonisolated static let ignored = 6

    private let session: @MainActor () -> ProfileSession?

    init(session: @escaping @MainActor () -> ProfileSession? = {
        let active = ProfileSwitchCoordinator.shared.activeSession
        return active.isOwner ? active : nil
    }) {
        self.session = session
    }

    func books(includeCatalogLinks: Bool = false) async -> [Book] {
        guard let active = session() else { return [] }
        let persisted = await active.bookStore.allBooks()
        guard session() === active, !Task.isCancelled else { return [] }
        var library = Dictionary(persisted.map { ($0.stableId, $0) }, uniquingKeysWith: { $0.lastUpdate > $1.lastUpdate ? $0 : $1 })
        for book in active.appState.libraryCache.books {
            if let stored = library[book.stableId], stored.lastUpdate > book.lastUpdate { continue }
            library[book.stableId] = book
        }
        var result = library.values.filter { !$0.isPodcastEpisode }
        if includeCatalogLinks {
            let groups = Dictionary(grouping: result.indices.filter { result[$0].source == .booklore }, by: { result[$0].providerId })
            for indices in groups.values {
                guard session() === active, !Task.isCancelled else { return [] }
                guard let first = indices.first,
                      let provider = active.providerConnections.provider(for: result[first]) as? BookloreProvider,
                      !provider.useLegacyRestAPI, !provider.useKomgaFallback,
                      let links = try? await provider.hardcoverCatalogLinks() else { continue }
                for index in indices {
                    guard let id = provider.resolveGrimmoryBookId(for: result[index]), let link = links[id] else { continue }
                    result[index].hardcoverBookId = link.0
                    result[index].hardcoverSlug = link.1
                }
            }
        }
        return result.sorted { $0.title == $1.title ? $0.stableId < $1.stableId : $0.title < $1.title }
    }

    func snapshot(_ book: Book) -> HardcoverLibrarySnapshot {
        guard let session = session() else { return Self.snapshot(book, capabilities: Capabilities(), progressUpdatedAt: nil) }
        return snapshot(book, in: session)
    }

    func supportedStatuses(for book: Book) -> Set<Int> {
        guard let session = session() else { return [] }
        let current = snapshot(book, in: session)
        guard current.canStatus else { return [] }
        return capabilities(for: book, in: session).statuses.filter {
            Self.isForward(from: current.status, to: $0, progress: current.progress)
        }
    }

    func apply(book: Book, expected: HardcoverLibrarySnapshot, field: String, value: Double) async throws {
        guard let session = session() else { throw HardcoverLibraryBridgeError.unavailable }
        guard value.isFinite else { throw HardcoverLibraryBridgeError.invalidValue }
        guard let current = await latest(book, in: session), current.providerId == book.providerId else {
            throw HardcoverLibraryBridgeError.stale
        }
        var observed = snapshot(current, in: session)
        guard self.session() === session else { throw HardcoverLibraryBridgeError.stale }
        // Overview responses don't always carry the catalog identifiers.
        observed.hardcoverBookId = expected.hardcoverBookId
        observed.hardcoverSlug = expected.hardcoverSlug
        guard observed == expected else { throw HardcoverLibraryBridgeError.stale }

        switch field {
        case "status":
            try await applyStatus(value, to: current, observed: observed, in: session)
        case "rating":
            try await applyRating(value, to: current, observed: observed, in: session)
        case "progress":
            try await applyProgress(value, to: current, observed: observed, in: session)
        default:
            throw HardcoverLibraryBridgeError.unsupported
        }
    }

    nonisolated static func snapshot(_ book: Book, capabilities: Capabilities, progressUpdatedAt: Date?) -> HardcoverLibrarySnapshot {
        let (status, isProtected) = status(of: book)
        let progress = progressFraction(of: book)
        return HardcoverLibrarySnapshot(
            status: status,
            rating: rating(of: book),
            progress: progress,
            hardcoverBookId: book.hardcoverBookId.flatMap { $0 > 0 ? $0 : nil },
            hardcoverSlug: book.hardcoverSlug,
            updatedAt: progress == nil ? nil : progressUpdatedAt.map { $0.ISO8601Format() },
            protectedStatus: isProtected,
            canStatus: !isProtected && capabilities.statuses.contains { isForward(from: status, to: $0, progress: progress) },
            canRate: capabilities.rating,
            canProgress: capabilities.progress && !isProtected && status != finished,
            writableStatuses: capabilities.statuses.filter { Self.isForward(from: status, to: $0, progress: progress) }
        )
    }

    nonisolated static func status(of book: Book) -> (status: Int?, protected: Bool) {
        var mapped: Int?
        if let raw = book.serverReadStatus?.trimmingCharacters(in: .whitespacesAndNewlines), !raw.isEmpty {
            switch raw.uppercased().replacingOccurrences(of: "-", with: "_").replacingOccurrences(of: " ", with: "_") {
            case "WANT_TO_READ": mapped = wantToRead
            case "READING", "IN_PROGRESS": mapped = reading
            case "READ", "FINISHED", "COMPLETED": mapped = finished
            case "PAUSED", "ON_HOLD": mapped = paused
            case "ABANDONED", "DNF", "DID_NOT_FINISH": mapped = didNotFinish
            case "WONT_READ", "IGNORED": mapped = ignored
            case "UNSET": break
            default: return (nil, true)
            }
        }
        if book.isFinished { return (finished, false) }
        return (mapped ?? (progressFraction(of: book) == nil ? nil : reading), false)
    }

    nonisolated static func rating(of book: Book) -> Double? {
        guard let rating = book.personalRating, rating.isFinite, rating > 0, rating <= 5 else { return nil }
        return rating
    }

    nonisolated static func progressFraction(of book: Book) -> Double? {
        if book.isFinished { return 1 }
        let value = book.canonicalProgress
        guard value.isFinite, value > 0 else { return nil }
        return min(value, 1)
    }

    nonisolated static func isForward(from current: Int?, to target: Int, progress: Double?) -> Bool {
        guard target != current, (wantToRead...ignored).contains(target), current != finished else { return false }
        switch target {
        case wantToRead, ignored: return (current == nil || current == wantToRead) && progress == nil
        default: return true
        }
    }

    private func snapshot(_ book: Book, in session: ProfileSession) -> HardcoverLibrarySnapshot {
        Self.snapshot(book, capabilities: capabilities(for: book, in: session), progressUpdatedAt: progressTimestamp(for: book, in: session))
    }

    private func capabilities(for book: Book, in session: ProfileSession) -> Capabilities {
        guard !book.isPodcastEpisode else { return Capabilities() }
        let provider = session.providerConnections.provider(for: book)
        guard book.source == .local ? provider == nil : provider != nil else { return Capabilities() }
        let serverWritable = book.source == .local || (session.serverSyncEnabled && session.progress.syncProgressToServer)

        var capabilities = Capabilities()
        if let ratings = provider as? any PersonalRatingProvider, ratings.supportsPersonalRating,
            session.bookEdits.pendingEdit(for: book, kind: .rating) == nil
        {
            capabilities.rating = true
        }
        if serverWritable, session.bookEdits.pendingEdit(for: book, kind: .readStatus) == nil {
            capabilities.statuses = statuses(for: book, provider: provider)
        }
        capabilities.progress = serverWritable && canWriteProgress(book, provider: provider, in: session)
        return capabilities
    }

    private func statuses(for book: Book, provider: LibraryProvider?) -> Set<Int> {
        if let grimmory = provider as? BookloreProvider {
            // Grimmory status is per book, so a shared ebook/audiobook record would move both formats.
            guard !grimmory.useLegacyRestAPI, !grimmory.useKomgaFallback,
                !book.hasAlternateFormat, book.linkedAudiobookStableId == nil
            else { return [] }
            return [Self.reading, Self.finished, Self.didNotFinish]
        }
        if provider is LibraryServiceProvider, book.source.usesLibraryAPI {
            return [Self.wantToRead, Self.reading, Self.finished, Self.paused, Self.didNotFinish]
        }
        if provider is any ReadStatusEditingProvider { return [] }
        if let provider, !provider.syncCapability.contains(.pushProgress) { return [] }
        return [Self.finished]
    }

    private func canWriteProgress(_ book: Book, provider: LibraryProvider?, in session: ProfileSession) -> Bool {
        guard !book.isFinished, !book.isComic, !book.isReadAloudBook, !book.hasEPUB3MediaOverlay,
            !book.hasAlternateFormat, book.linkedAudiobookStableId == nil,
            session.pendingSync.entries[book.stableId] == nil, !isActive(book, in: session)
        else { return false }
        let domain: ProgressSyncDomain
        switch book.mediaType {
        case .ebook:
            // A fraction cannot be turned into a reader location, so only books without one are moved.
            guard book.epubLocator == nil else { return false }
            domain = .ebook
        case .audiobook:
            guard (book.duration ?? 0) > 0 else { return false }
            domain = .audiobook
        case .podcast:
            return false
        }
        guard let provider else { return book.source == .local }
        return provider.syncCapability.contains(.pushProgress)
            && session.registry.sinks(applicableTo: book, domain: domain).contains { $0.id == ProviderSyncSink.identifier }
    }

    private func isActive(_ book: Book, in session: ProfileSession) -> Bool {
        [session.playback.composition.controller.snapshot.currentBook, session.appState.currentBook]
            .compactMap { $0 }
            .contains { $0.uniqueId == book.uniqueId || $0.stableId == book.stableId }
    }

    private func progressTimestamp(for book: Book, in session: ProfileSession) -> Date? {
        let tracked = session.progress.progress(forUniqueId: book.uniqueId)?.lastUpdate
        let played = session.bookProgress.loadProgress(for: book).flatMap {
            $0.lastUpdated > 0 ? Date(timeIntervalSince1970: $0.lastUpdated) : nil
        }
        return [tracked, played].compactMap { $0 }.max()
    }

    func currentBook(_ book: Book) async -> Book? {
        guard let active = session(), let current = await latest(book, in: active),
              session() === active, current.providerId == book.providerId, current.stableId == book.stableId else { return nil }
        return current
    }

    private func latest(_ book: Book, in session: ProfileSession) async -> Book? {
        let stored = await session.bookStore.book(uniqueId: book.uniqueId)
        if let cached = session.appState.bookInMemory(uniqueId: book.uniqueId),
            stored.map({ cached.lastUpdate >= $0.lastUpdate }) ?? true
        {
            return cached
        }
        return stored
    }

    private func applyRating(_ value: Double, to book: Book, observed: HardcoverLibrarySnapshot, in session: ProfileSession) async throws {
        // Provider ratings are whole stars; a half star is rejected rather than rounded.
        guard observed.canRate, (1...5).contains(value), value == value.rounded(), value != observed.rating else {
            throw HardcoverLibraryBridgeError.invalidValue
        }
        _ = try await session.engine.library.setPersonalRating(Int(value), for: book)
    }

    private func applyStatus(_ value: Double, to book: Book, observed: HardcoverLibrarySnapshot, in session: ProfileSession) async throws {
        let status = Int(value)
        guard Double(status) == value, observed.canStatus,
            Self.isForward(from: observed.status, to: status, progress: observed.progress)
        else { throw HardcoverLibraryBridgeError.invalidValue }
        let provider = session.providerConnections.provider(for: book)
        guard statuses(for: book, provider: provider).contains(status) else { throw HardcoverLibraryBridgeError.unsupported }
        let library = session.engine.library

        if provider is LibraryServiceProvider {
            let raw: LibraryServiceProvider.BookOrbitReadStatus = switch status {
            case Self.wantToRead: .wantToRead
            case Self.reading: .reading
            case Self.finished: .read
            case Self.paused: .onHold
            default: .abandoned
            }
            try await submitStatus(raw.rawValue, for: book, finished: status == Self.finished,
                hidesContinue: status != Self.reading, in: session)
        } else if status == Self.finished {
            // toggleFinished reopens a finished book; the server status alone can lag the local finish.
            guard !book.isFinished else { throw HardcoverLibraryBridgeError.stale }
            _ = library.toggleFinished(book)
        } else if provider is BookloreProvider {
            let raw: BookloreProvider.GrimmoryReadStatus = status == Self.reading ? .reading : .abandoned
            try await submitStatus(raw.rawValue, for: book, finished: false, hidesContinue: raw == .abandoned, in: session)
        } else {
            throw HardcoverLibraryBridgeError.unsupported
        }
    }

    private func submitStatus(_ raw: String, for book: Book, finished: Bool, hidesContinue: Bool, in session: ProfileSession) async throws {
        let edits = session.bookEdits
        let now = Date()
        guard edits.submit(.readStatus(raw), for: book, observedAt: now) != nil else {
            throw HardcoverLibraryBridgeError.unavailable
        }
        let change: (inout Book) -> Void = { updated in
            updated.serverReadStatus = raw.uppercased()
            updated.hideFromContinue = hidesContinue
            guard finished else { return }
            updated.isFinished = true
            updated.lastUpdate = now
            if updated.mediaType == .ebook {
                updated.ebookProgress = max(updated.ebookProgress ?? 0, 1)
            } else if let duration = updated.duration, duration > 0 {
                updated.currentTime = duration
            }
        }
        if finished { session.bookProgress.remove(stableId: book.stableId) }
        let library = session.engine.library
        if library.updateBook(uniqueId: book.uniqueId, change) == nil {
            var updated = book
            change(&updated)
            await session.bookStore.upsertBooks([updated])
        }
        library.notifyLibraryChanged()
        NotificationCenter.default.post(name: .continueListeningNeedsRefresh, object: nil)
        await edits.flush()
    }

    private func applyProgress(_ value: Double, to book: Book, observed: HardcoverLibrarySnapshot, in session: ProfileSession) async throws {
        guard observed.canProgress, value > (observed.progress ?? 0), value < Book.finishedProgressThreshold else {
            throw HardcoverLibraryBridgeError.invalidValue
        }
        let now = Date()
        let isEbook = book.mediaType == .ebook
        let duration = book.duration ?? 0
        let position = isEbook ? book.currentTime : value * duration
        session.progress.update(UserMediaProgress(
            id: UUID().uuidString,
            libraryItemId: book.id,
            providerId: book.providerId,
            episodeId: nil,
            currentTime: position,
            progress: value,
            isFinished: false,
            duration: duration,
            lastUpdate: now,
            ebookProgress: isEbook ? value : nil
        ))
        if !isEbook {
            session.bookProgress.saveProgress(for: book, progress: position, duration: duration, at: now)
        }
        guard book.source != .local else { return }
        var pushed = session.appState.bookInMemory(uniqueId: book.uniqueId) ?? book
        pushed.currentTime = position
        pushed.lastUpdate = now
        if isEbook { pushed.ebookProgress = value }
        await session.sync.pushProgress(book: pushed, forceImmediate: true, domain: isEbook ? .ebook : .audiobook)
    }
}
#endif
