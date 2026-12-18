import Foundation

struct LibraryProgressSuperseded: LocalizedError {
    struct Position: Sendable {
        let submitted: Book
        let fileID: String?
        let progress: Double
        let locator: String?
        let updatedAt: Date
        let isReset: Bool
        var positionSeconds: TimeInterval = 0
        var duration: TimeInterval = 0

        var domain: ProgressSyncDomain { submitted.mediaType == .ebook ? .ebook : .audiobook }
    }

    let position: Position?
    var errorDescription: String? { "The server already has a newer position." }
}

struct DownloadedProgressConflict: Error {
    let serverPosition: TimeInterval
}

@MainActor
final class ProviderSyncSink: SyncSink {
    static let identifier = "library.provider"

    let id = identifier
    let displayName = "Library Provider"

    private let providerResolver: any LibraryProviderResolving

    private let storytellerPositions: () -> StorytellerPositionSyncService

    private let pendingSync: PendingSyncQueueStore?

    init(providerResolver: any LibraryProviderResolving, storytellerPositions: @escaping () -> StorytellerPositionSyncService, pendingSync: PendingSyncQueueStore? = nil) {
        self.providerResolver = providerResolver
        self.storytellerPositions = storytellerPositions
        self.pendingSync = pendingSync
    }

    func isApplicable(to book: Book, domain: ProgressSyncDomain) -> Bool {
        guard let provider = providerResolver.provider(for: book) else { return false }
        let supportsDomain = domain.usesEbookProgress
            ? provider is any EbookProgressPulling || provider is any EbookProgressPushing
            : provider is any AudiobookProgressPulling || provider is any AudiobookProgressPushing
        return supportsDomain
            && (provider.syncCapability.contains(.pullProgress) || provider.syncCapability.contains(.pushProgress))
    }

    func pull(book: Book, domain: ProgressSyncDomain) async throws -> SyncSnapshot? {
        guard let provider = providerResolver.provider(for: book) else { return nil }
        guard provider.syncCapability.contains(.pullProgress) else { return nil }
        let sourceName = provider.connection.name.isEmpty ? provider.connection.type.rawValue : provider.connection.name

        if domain.usesEbookProgress {
            if book.isStorytellerReadAloud {
                guard let storyteller = provider as? StorytellerProvider,
                    let authoritative = await storytellerPositions().authoritativePosition(
                        for: book,
                        through: storyteller
                    )
                else { return nil }
                return SyncSnapshot(
                    progress: authoritative.position.progression,
                    positionSeconds: 0,
                    locator: authoritative.position.locatorJSON,
                    lastUpdate: authoritative.position.observedAt,
                    isFinished: authoritative.position.progression >= Book.finishedProgressThreshold,
                    source: sourceName
                )
            }
            guard let progressProvider = provider as? any EbookProgressPulling else { return nil }
            guard let result = try await progressProvider.fetchEbookProgressState(for: book),
                result.readState != .notReading
            else { return nil }
            return SyncSnapshot(
                progress: result.progress,
                positionSeconds: 0,
                locator: result.locator,
                lastUpdate: result.updatedAt ?? .distantPast,
                isFinished: result.readState.isFinished || result.progress >= Book.finishedProgressThreshold,
                source: sourceName,
                isExplicitReset: book.source == .enveLibrary && result.progress == 0 && result.locator == nil && result.updatedAt != nil
            )
        } else {
            guard let progressProvider = provider as? any AudiobookProgressPulling else { return nil }
            guard let result = try await progressProvider.fetchAudiobookProgressState(for: book),
                result.readState != .notReading
            else { return nil }
            let dur = book.duration ?? 0
            let prog = dur > 0 ? result.positionSeconds / dur : result.percentage
            return SyncSnapshot(
                progress: prog,
                positionSeconds: result.positionSeconds,
                locator: nil,
                lastUpdate: result.updatedAt ?? .distantPast,
                isFinished: result.readState.isFinished || result.percentage >= Book.finishedProgressThreshold || prog >= Book.finishedProgressThreshold,
                source: sourceName,
                isExplicitReset: result.isExplicitReset
            )
        }
    }

    func push(_ update: ProgressUpdate) async throws {
        guard let provider = providerResolver.provider(for: update.book) else { throw ProviderError.invalidResponse }
        guard provider.syncCapability.contains(.pushProgress) else { return }

        if update.domain == .ebook {
            var locator = update.locator
            if let data = locator?.data(using: .utf8),
                var object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                object.removeValue(forKey: "enveSharedPosition") != nil {
                locator = String(data: try JSONSerialization.data(withJSONObject: object, options: [.sortedKeys]), encoding: .utf8)
            }
            if update.book.isStorytellerReadAloud,
                let storyteller = provider as? StorytellerProvider
            {
                if update.isFinished {
                    try await storytellerPositions().finish(
                        book: update.book,
                        observedAt: update.book.lastUpdate,
                        through: storyteller
                    )
                } else if update.progress <= 0.001 {
                    try await storytellerPositions().reset(
                        book: update.book,
                        observedAt: update.book.lastUpdate,
                        through: storyteller
                    )
                } else {
                    guard let locator else { throw ProviderError.invalidResponse }
                    try await storytellerPositions().submit(
                        book: update.book,
                        locatorJSON: locator,
                        observedAt: update.book.lastUpdate,
                        through: storyteller
                    )
                }
                return
            }
            if let provider = provider as? any EngineAwareEbookProgressProvider {
                try await provider.updateEbookProgress(
                    for: update.book,
                    progress: update.progress,
                    epubLocator: locator,
                    sourceEngine: update.sourceEngine
                )
            } else {
                guard let progressProvider = provider as? any EbookProgressPushing else {
                    throw ProviderError.notImplemented
                }
                try await progressProvider.updateEbookProgress(
                    for: update.book,
                    progress: update.progress,
                    epubLocator: locator
                )
            }
        } else {
            guard let progressProvider = provider as? any AudiobookProgressPushing else {
                throw ProviderError.notImplemented
            }
            let stableId = update.book.stableId
            let pendingEntry = pendingSync?.entries[stableId]
            let baseline = pendingEntry?.downloadedBaseline
            let resolution = pendingSync?.downloadedProgressResolution(for: stableId)
            if let baseline, let pulling = provider as? any AudiobookProgressPulling,
                provider.syncCapability.contains(.pullProgress),
                let remote = try await PlaybackStartupDeadline.run(seconds: 5, operation: {
                    try await pulling.fetchAudiobookProgressState(for: update.book)
                })
            {
                let serverPosition = remote.positionSeconds > 0
                    ? remote.positionSeconds
                    : remote.percentage * (update.book.duration ?? 0)
                if baseline.conflicts(with: remote, position: serverPosition) {
                    throw DownloadedProgressConflict(serverPosition: serverPosition)
                }
            }
            if baseline != nil, pendingSync?.downloadedProgressResolution(for: stableId) != resolution {
                throw CancellationError()
            }
            try Task.checkCancellation()
            try await progressProvider.updatePlaybackProgress(
                book: update.book,
                sessionId: update.sessionId,
                currentTime: update.positionSeconds,
                isFinished: update.isFinished,
                timeListened: update.timeListened
            )
            if let pendingEntry, baseline != nil {
                pendingSync?.acknowledgeDownloadedProgress(pendingEntry)
            }
        }
    }
}
