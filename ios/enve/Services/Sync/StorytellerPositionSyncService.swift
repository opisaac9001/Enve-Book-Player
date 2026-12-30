import Foundation
import Logging

struct StorytellerPositionKey: Hashable, Codable, Sendable {
    let providerId: UUID
    let bookId: String
    let format: String?

    init(book: Book) {
        providerId = book.providerId
        format = book.isStorytellerReadAloud ? "readaloud" : (book.mediaType == .audiobook ? "audiobook" : "ebook")
        bookId =
            book.id.hasPrefix("storyalign_")
            ? String(book.id.dropFirst("storyalign_".count))
            : book.id
    }

    init(providerId: UUID, bookId: String) {
        self.providerId = providerId
        self.bookId = bookId
        format = nil
    }

    var storageKey: String {
        "\(providerId.uuidString)|\(bookId)" + (format.map { "|\($0)" } ?? "")
    }
}

struct StorytellerSyncedPosition: Codable, Equatable, Sendable {
    let key: StorytellerPositionKey
    let locatorJSON: String
    let timestampMilliseconds: Int

    init?(key: StorytellerPositionKey, locatorJSON: String, timestampMilliseconds: Int) {
        guard timestampMilliseconds > 0,
            let data = locatorJSON.data(using: .utf8),
            let locator = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
            locator["locations"] as? [String: Any] != nil
        else {
            return nil
        }
        self.key = key
        self.locatorJSON = locatorJSON
        self.timestampMilliseconds = timestampMilliseconds
    }

    init?(book: Book, locatorJSON: String, observedAt: Date) {
        self.init(
            key: StorytellerPositionKey(book: book),
            locatorJSON: locatorJSON,
            timestampMilliseconds: Int(observedAt.timeIntervalSince1970 * 1_000)
        )
    }

    var observedAt: Date {
        Date(timeIntervalSince1970: Double(timestampMilliseconds) / 1_000)
    }

    var modified: String {
        let seconds = Date(timeIntervalSince1970: Double(timestampMilliseconds / 1_000))
        return seconds.ISO8601Format().dropLast() + String(format: ".%03dZ", timestampMilliseconds % 1_000)
    }

    var progression: Double {
        guard let data = locatorJSON.data(using: .utf8),
            let locator = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
            let locations = locator["locations"] as? [String: Any]
        else {
            return 0
        }
        let value =
            (locations["totalProgression"] as? NSNumber)?.doubleValue
            ?? (locations["progression"] as? NSNumber)?.doubleValue
            ?? 0
        return min(max(value, 0), 1)
    }

    func canResumeReading(over book: Book) -> Bool {
        guard key == StorytellerPositionKey(book: book),
            !StorytellerPositionSyncService.isAudioLocator(locatorJSON) else { return false }
        return timestampMilliseconds > Int(book.lastUpdate.timeIntervalSince1970 * 1_000)
    }

    var storytellerPosition: StorytellerPosition {
        StorytellerPosition(locatorJSONString: locatorJSON, timestamp: timestampMilliseconds)
    }
}

enum StorytellerPositionSendResult: Sendable {
    case accepted
    case conflict(StorytellerSyncedPosition)
}

enum StorytellerPositionSource: Equatable, Sendable {
    case confirmed
    case pending
}

struct StorytellerAuthoritativePosition: Sendable {
    let position: StorytellerSyncedPosition
    let source: StorytellerPositionSource
}

struct StorytellerSnapshotReconciliation: Sendable {
    let authoritative: StorytellerAuthoritativePosition?
    let pushedPendingPosition: Bool
}

func resolveStorytellerPosition(
    localHasPosition: Bool,
    localDate: Date,
    serverHasPosition: Bool,
    serverDate: Date
) -> SyncDirection {
    if !localHasPosition && !serverHasPosition { return .none }
    if !localHasPosition { return .pull }
    if !serverHasPosition { return .push }
    if serverDate > localDate { return .pull }
    if localDate > serverDate { return .push }
    return .none
}

@MainActor
final class StorytellerPositionLedger {
    private struct Slot: Codable {
        var pending: StorytellerSyncedPosition? = nil
        var confirmed: StorytellerSyncedPosition? = nil
    }

    private static let storageKey = "storyteller_position_sync_ledger_v1"

    private let defaults: UserDefaults
    private var slots: [String: Slot]

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        slots =
            defaults.data(forKey: Self.storageKey)
            .flatMap { try? JSONDecoder().decode([String: Slot].self, from: $0) }
            ?? [:]
    }

    private func slot(for key: StorytellerPositionKey) -> Slot? {
        if let slot = slots[key.storageKey] { return slot }
        guard let format = key.format else { return nil }
        let legacy = StorytellerPositionKey(providerId: key.providerId, bookId: key.bookId)
        guard let old = slots[legacy.storageKey]?.pending,
            StorytellerPositionSyncService.isAudioLocator(old.locatorJSON) == (format == "audiobook"),
            let pending = StorytellerSyncedPosition(
                key: key, locatorJSON: old.locatorJSON, timestampMilliseconds: old.timestampMilliseconds
            )
        else { return nil }
        slots.removeValue(forKey: legacy.storageKey)
        slots[key.storageKey] = Slot(pending: pending)
        persist()
        return slots[key.storageKey]
    }

    @discardableResult
    func stage(_ position: StorytellerSyncedPosition) -> Bool {
        var slot = slot(for: position.key) ?? Slot()
        if let pending = slot.pending,
            pending.timestampMilliseconds >= position.timestampMilliseconds
        {
            return false
        }
        if let confirmed = slot.confirmed,
            confirmed.timestampMilliseconds >= position.timestampMilliseconds
        {
            return false
        }
        slot.pending = position
        slots[position.key.storageKey] = slot
        persist()
        return true
    }

    func mergeServer(_ position: StorytellerSyncedPosition) {
        var slot = slot(for: position.key) ?? Slot()
        if position.timestampMilliseconds >= (slot.confirmed?.timestampMilliseconds ?? 0) {
            slot.confirmed = position
        }
        var clearedPending = false
        if let pending = slot.pending,
            position.timestampMilliseconds >= pending.timestampMilliseconds
        {
            slot.pending = nil
            clearedPending = true
        }
        slots[position.key.storageKey] = slot
        if clearedPending {
            persist()
        }
    }

    func reconcileSnapshot(
        _ position: StorytellerSyncedPosition?,
        for key: StorytellerPositionKey
    ) -> StorytellerAuthoritativePosition? {
        guard let slot = slot(for: key) else {
            return position.map {
                StorytellerAuthoritativePosition(position: $0, source: .confirmed)
            }
        }

        if let pending = slot.pending,
            pending.timestampMilliseconds > (position?.timestampMilliseconds ?? 0)
        {
            return StorytellerAuthoritativePosition(position: pending, source: .pending)
        }

        let clearedPending = slot.pending != nil
        slots.removeValue(forKey: key.storageKey)
        if clearedPending {
            persist()
        }
        return position.map {
            StorytellerAuthoritativePosition(position: $0, source: .confirmed)
        }
    }

    func markAccepted(_ position: StorytellerSyncedPosition) {
        var slot = slot(for: position.key) ?? Slot()
        if position.timestampMilliseconds >= (slot.confirmed?.timestampMilliseconds ?? 0) {
            slot.confirmed = position
        }
        let clearedPending = slot.pending?.timestampMilliseconds == position.timestampMilliseconds
        if clearedPending {
            slot.pending = nil
        }
        slots[position.key.storageKey] = slot
        if clearedPending {
            persist()
        }
    }

    func pending(for key: StorytellerPositionKey) -> StorytellerSyncedPosition? {
        slot(for: key)?.pending
    }

    func discard(key: StorytellerPositionKey) {
        guard slots.removeValue(forKey: key.storageKey) != nil else { return }
        persist()
    }

    func authoritative(for key: StorytellerPositionKey) -> StorytellerAuthoritativePosition? {
        guard let slot = slot(for: key) else { return nil }
        if let pending = slot.pending,
            pending.timestampMilliseconds > (slot.confirmed?.timestampMilliseconds ?? 0)
        {
            return StorytellerAuthoritativePosition(position: pending, source: .pending)
        }
        return slot.confirmed.map {
            StorytellerAuthoritativePosition(position: $0, source: .confirmed)
        }
    }

    private func persist() {
        let queued = slots.compactMapValues { slot -> Slot? in
            guard let pending = slot.pending else { return nil }
            return Slot(pending: pending, confirmed: nil)
        }
        guard let data = try? JSONEncoder().encode(queued) else { return }
        defaults.set(data, forKey: Self.storageKey)
    }
}

@MainActor
final class StorytellerPositionSyncService {
    static let shared = StorytellerPositionSyncService(providerResolver: AppState.shared.providerConnections)

    #if os(iOS)
    let live = StorytellerLivePosition()

    func checkLivePosition(for book: Book) async {
        let transport = transportBook(for: book)
        let key = StorytellerPositionKey(book: transport)
        guard serverSyncEnabled(), live.isWatching(key), !live.hasOffer(key),
            let provider = providerResolver.provider(for: transport) as? StorytellerProvider,
            isValid(book: transport, provider: provider),
            let remote = try? await provider.fetchPipelinePosition(for: transport),
            !Task.isCancelled, serverSyncEnabled()
        else { return }
        offerIfNewer(remote, for: transport)
    }

    private func offerIfNewer(_ position: StorytellerSyncedPosition, for book: Book) {
        let key = StorytellerPositionKey(book: book)
        guard position.key == key,
            position.timestampMilliseconds > (ledger.authoritative(for: key)?.position.timestampMilliseconds ?? 0)
        else { return }
        live.receive(position, local: libraryCache.bookInMemory(uniqueId: book.uniqueId) ?? book)
    }
    #endif

    private let ledger: StorytellerPositionLedger
    private let providerResolver: any LibraryProviderResolving
    private let libraryCache: LibraryBookCache
    private let serverSyncEnabled: @MainActor () -> Bool

    init(
        ledger: StorytellerPositionLedger = StorytellerPositionLedger(),
        providerResolver: any LibraryProviderResolving,
        libraryCache: LibraryBookCache = AppState.shared.libraryCache,
        serverSyncEnabled: @escaping @MainActor () -> Bool = { true }
    ) {
        self.serverSyncEnabled = serverSyncEnabled
        self.libraryCache = libraryCache
        self.ledger = ledger
        self.providerResolver = providerResolver
    }

    func reconcileSnapshot(
        for book: Book,
        through provider: StorytellerProvider
    ) async throws -> StorytellerSnapshotReconciliation {
        guard serverSyncEnabled() else {
            return StorytellerSnapshotReconciliation(authoritative: nil, pushedPendingPosition: false)
        }
        guard isValid(book: book, provider: provider) else {
            throw ProviderError.invalidResponse
        }
        let transportBook = transportBook(for: book)
        let key = StorytellerPositionKey(book: transportBook)

        let serverPosition: StorytellerSyncedPosition?
        if book.hasAlternateFormat && (book.epubLocator != nil || ledger.pending(for: key) != nil),
            try await provider.supportsFormatProgress() {
            serverPosition = try await provider.fetchPipelinePosition(for: transportBook)
        } else if let locator = book.epubLocator {
            serverPosition = StorytellerSyncedPosition(
                book: transportBook,
                locatorJSON: locator,
                observedAt: book.lastUpdate
            )
        } else {
            serverPosition = nil
        }
        let snapshotPosition = ledger.reconcileSnapshot(serverPosition, for: key)

        guard let pending = ledger.pending(for: key) else {
            return StorytellerSnapshotReconciliation(
                authoritative: snapshotPosition,
                pushedPendingPosition: false
            )
        }

        #if os(iOS)
        if book.isStorytellerReadAloud && Self.isAudioLocator(pending.locatorJSON) {
            return StorytellerSnapshotReconciliation(authoritative: snapshotPosition, pushedPendingPosition: false)
        }
        #endif
        _ = try await transmit(
            pending,
            displayBook: book,
            transportBook: transportBook,
            through: provider
        )
        return StorytellerSnapshotReconciliation(
            authoritative: ledger.authoritative(for: key),
            pushedPendingPosition: true
        )
    }

    func authoritativePosition(
        for book: Book,
        through provider: StorytellerProvider
    ) async -> StorytellerAuthoritativePosition? {
        guard serverSyncEnabled() else { return nil }
        guard isValid(book: book, provider: provider) else { return nil }
        let transportBook = transportBook(for: book)
        let key = StorytellerPositionKey(book: transportBook)

        #if os(iOS)
        if live.hasOffer(key) { return nil }
        let wasWatching = live.isWatching(key)
        #endif
        let server = try? await provider.fetchPipelinePosition(for: transportBook)
        guard serverSyncEnabled() else { return nil }
        #if os(iOS)
        if wasWatching && live.isWatching(key) {
            if let server { offerIfNewer(server, for: transportBook) }
            return nil
        }
        if live.hasOffer(key) { return nil }
        #endif
        if let server {
            ledger.mergeServer(server)
        }

        if book.isStorytellerReadAloud,
            let current = ledger.authoritative(for: key),
            Self.isAudioLocator(current.position.locatorJSON)
        {
            #if os(iOS)
            return current
            #else
            ledger.discard(key: key)
            if let server {
                ledger.mergeServer(server)
            }
            #endif
        }

        if let pending = ledger.pending(for: key) {
            do {
                _ = try await transmit(
                    pending,
                    displayBook: book,
                    transportBook: transportBook,
                    through: provider
                )
            } catch {
                AppLogger.sync.debug(
                    "Storyteller position remains queued bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: book.stableId)): \(error.localizedDescription)"
                )
            }
        }

        return serverSyncEnabled() ? ledger.authoritative(for: key) : nil
    }

    @discardableResult
    func submit(
        book: Book,
        locatorJSON: String,
        observedAt: Date,
        through provider: StorytellerProvider? = nil
    ) async throws -> StorytellerPositionSendResult {
        guard serverSyncEnabled() else { return .accepted }
        let provider = provider ?? (providerResolver.provider(for: book) as? StorytellerProvider)
        guard let provider,
            isValid(book: book, provider: provider),
            let position = StorytellerSyncedPosition(
                book: transportBook(for: book),
                locatorJSON: locatorJSON,
                observedAt: observedAt
            )
        else {
            throw ProviderError.invalidResponse
        }
        #if os(iOS)
        if live.hasOffer(position.key) { return .accepted }
        #endif
        guard ledger.stage(position) else { return .accepted }
        return try await transmit(
            position,
            displayBook: book,
            transportBook: transportBook(for: book),
            through: provider
        )
    }

    @discardableResult
    func submitAudioPosition(
        book: Book,
        currentTime: TimeInterval,
        observedAt: Date,
        through provider: StorytellerProvider? = nil
    ) async throws -> StorytellerPositionSendResult {
        guard serverSyncEnabled() else { return .accepted }
        let provider = provider ?? (providerResolver.provider(for: book) as? StorytellerProvider)
        guard let provider, isValid(book: book, provider: provider) else {
            throw ProviderError.invalidResponse
        }

        guard !book.isStorytellerReadAloud else { return .accepted }

        let locator = try await provider.pipelineAudioLocatorJSONString(
            for: transportBook(for: book),
            currentTime: currentTime
        )
        return try await submit(
            book: book,
            locatorJSON: locator,
            observedAt: observedAt,
            through: provider
        )
    }

    nonisolated static func isAudioLocator(_ locatorJSON: String) -> Bool {
        guard let data = locatorJSON.data(using: .utf8),
            let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        else {
            return false
        }
        let type = (json["type"] as? String)?.lowercased() ?? ""
        let href = (json["href"] as? String)?.lowercased() ?? ""
        return type.contains("audio") || href.hasPrefix("audiobook://")
    }

    func reset(
        book: Book,
        observedAt: Date,
        through provider: StorytellerProvider? = nil
    ) async throws {
        guard let locator = StorytellerProvider.readAloudBoundaryLocatorJSONString(progression: 0) else {
            throw ProviderError.invalidResponse
        }
        _ = try await submit(
            book: book,
            locatorJSON: locator,
            observedAt: observedAt,
            through: provider
        )
    }

    func finish(
        book: Book,
        observedAt: Date,
        through provider: StorytellerProvider? = nil
    ) async throws {
        guard let locator = StorytellerProvider.readAloudBoundaryLocatorJSONString(progression: 1) else {
            throw ProviderError.invalidResponse
        }
        _ = try await submit(
            book: book,
            locatorJSON: locator,
            observedAt: observedAt,
            through: provider
        )
    }

    private func transmit(
        _ position: StorytellerSyncedPosition,
        displayBook: Book,
        transportBook: Book,
        through provider: StorytellerProvider
    ) async throws -> StorytellerPositionSendResult {
        guard serverSyncEnabled() else { return .accepted }
        #if os(iOS)
        if live.hasOffer(position.key) { return .accepted }
        #endif
        let result = try await provider.sendPipelinePosition(position, for: transportBook)
        switch result {
        case .accepted:
            ledger.markAccepted(position)
        case .conflict(let server):
            guard serverSyncEnabled() else { return .accepted }
            ledger.mergeServer(server)
            #if os(iOS)
            if live.isWatching(server.key) {
                let current = libraryCache.bookInMemory(uniqueId: transportBook.uniqueId) ?? transportBook
                live.receive(server, local: current)
                return result
            }
            #endif
            await notifyServerPosition(server, for: displayBook, through: provider)
        }
        return result
    }

    private func notifyServerPosition(
        _ position: StorytellerSyncedPosition,
        for book: Book,
        through provider: StorytellerProvider
    ) async {
        guard serverSyncEnabled() else { return }
        let isAudiobook = book.mediaType == .audiobook && !book.isStorytellerReadAloud
        var userInfo: [String: Any] = [
            "bookId": book.id,
            "providerId": book.providerId,
            "progress": position.progression,
            "locatorJSON": position.locatorJSON,
            "timestamp": position.timestampMilliseconds,
            "progressDomain": isAudiobook ? "audiobook" : "ebook",
        ]
        if isAudiobook,
            let progress = try? await provider.pipelineAudiobookProgress(
                from: position,
                for: transportBook(for: book)
            )
        {
            userInfo["positionSeconds"] = progress.positionSeconds
        }
        guard serverSyncEnabled() else { return }
        NotificationCenter.default.post(
            name: .serverProgressUpdated,
            object: nil,
            userInfo: userInfo
        )
    }

    private func isValid(book: Book, provider: StorytellerProvider) -> Bool {
        book.source == .storyteller && provider.connection.id == book.providerId
    }

    private func transportBook(for book: Book) -> Book {
        guard let sourceStableId = book.readAloudSourceStableId,
            let source = libraryCache.bookInMemory(stableId: sourceStableId),
            source.readAloudSourceStableId == nil
        else {
            return book
        }
        return source
    }
}
