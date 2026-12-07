import Foundation
import Observation

enum LibraryHealthLevel: Equatable, Sendable {
    case ready
    case notice
    case attention
}

enum LibrarySourceHealth: Equatable, Sendable {
    case ready
    case disconnected
    case needsSignIn
}

nonisolated enum LibrarySourceCatalogState: Equatable, Sendable {
    case notChecked
    case checked(Date)
    case failed(String)
    case needsSignIn

    var needsAttention: Bool {
        switch self {
        case .failed, .needsSignIn: true
        case .notChecked, .checked: false
        }
    }
}

nonisolated enum LibrarySourceProgressState: Equatable, Sendable {
    case notChecked
    case notSynced
    case syncOff
    case checked(Date)
    case waiting(Int)
    case failed(String, count: Int)
    case conflict(Int)
    case needsSignIn

    var needsAttention: Bool {
        switch self {
        case .failed, .conflict, .needsSignIn: true
        case .notChecked, .notSynced, .syncOff, .checked, .waiting: false
        }
    }
}

struct LibraryHealthSourceStatus: Identifiable, Sendable {
    let id: UUID
    let name: String
    let type: ProviderType
    let health: LibrarySourceHealth
    let catalog: LibrarySourceCatalogState
    let progress: LibrarySourceProgressState
    let bookCount: Int
}

struct LibraryHealthSnapshot: Sendable {
    let level: LibraryHealthLevel
    let sources: [LibraryHealthSourceStatus]
    let totalBooks: Int
    let pendingSyncCount: Int
    let lastSyncDate: Date?
    let syncEnabled: Bool
    let activeDownloadCount: Int
    let failedDownloadCount: Int
    let orphanDownloadCount: Int
    let downloadedBytes: Int64
    let availableBytes: Int64
    let recentSystemIncidentCount: Int
    let lastSystemIncidentAt: Date?
    let lastMetricReportAt: Date?
    let checkedAt: Date
}

enum LibraryHealthPolicy {
    nonisolated static func level(
        sourceHealth: [LibrarySourceHealth],
        pendingSyncCount: Int,
        failedDownloadCount: Int,
        orphanDownloadCount: Int,
        availableBytes: Int64,
        recentSystemIncidentCount: Int,
        failedSourceCheckCount: Int = 0
    ) -> LibraryHealthLevel {
        if sourceHealth.contains(.needsSignIn)
            || sourceHealth.contains(.disconnected)
            || failedSourceCheckCount > 0
            || failedDownloadCount > 0
            || orphanDownloadCount > 0
            || recentSystemIncidentCount > 0
        {
            return .attention
        }
        if sourceHealth.isEmpty || pendingSyncCount > 0 || availableBytes < 1_000_000_000 {
            return .notice
        }
        return .ready
    }

    /// A stored connection flag or a global sync date never counts as a successful check.
    nonisolated static func catalogState(
        needsSignIn: Bool,
        failureMessage: String?,
        lastSuccess: Date?
    ) -> LibrarySourceCatalogState {
        if needsSignIn { return .needsSignIn }
        if let failureMessage { return .failed(failureMessage) }
        if let lastSuccess { return .checked(lastSuccess) }
        return .notChecked
    }

    nonisolated static func progressState(
        syncsProgress: Bool,
        syncEnabled: Bool,
        needsSignIn: Bool,
        waitingCount: Int,
        failedCount: Int,
        failureMessage: String?,
        conflictCount: Int,
        lastSuccess: Date?
    ) -> LibrarySourceProgressState {
        guard syncsProgress else { return .notSynced }
        if needsSignIn { return .needsSignIn }
        if conflictCount > 0 { return .conflict(conflictCount) }
        if failedCount > 0 {
            return .failed(failureMessage ?? "Progress couldn't be sent.", count: failedCount)
        }
        guard syncEnabled else { return .syncOff }
        if waitingCount > 0 { return .waiting(waitingCount) }
        if let lastSuccess { return .checked(lastSuccess) }
        return .notChecked
    }
}

@MainActor
@Observable
final class LibraryHealthModel {
    private(set) var snapshot: LibraryHealthSnapshot?
    private(set) var isLoading = false
    private(set) var isRunningCheck = false
    private(set) var retryingCatalogIds: Set<UUID> = []
    private(set) var retryingProgressIds: Set<UUID> = []

    private let session: ProfileSession
    private let diagnostics: RuntimeDiagnosticsStore
    @ObservationIgnored private var pendingProgressBySource: [UUID: [PendingServerSync]] = [:]

    private var appState: AppState { session.appState }
    private var engine: EnveEngine { session.engine }

    init(profileSession: ProfileSession = .owner, diagnostics: RuntimeDiagnosticsStore = .shared) {
        session = profileSession
        self.diagnostics = diagnostics
    }

    func load() async {
        guard !isLoading else { return }
        isLoading = true
        defer { isLoading = false }
        snapshot = await collectSnapshot()
    }

    func runCheck() async {
        guard !isRunningCheck else { return }
        isRunningCheck = true
        defer { isRunningCheck = false }

        await engine.library.refreshLibrary()
        await engine.sync.manualSync()
        snapshot = await collectSnapshot()
    }

    func retryCatalog(sourceId: UUID) async {
        guard retryingCatalogIds.insert(sourceId).inserted else { return }
        defer { retryingCatalogIds.remove(sourceId) }
        let catalog = session.catalog
        if catalog.recentCatalogFailures.contains(sourceId) {
            await engine.sources.refreshHearthCatalog()
        }
        if catalog.refreshFailure(for: .connection(sourceId)) != nil {
            await engine.sources.refreshVisibleLibraryScope(.connection(sourceId))
        }
        snapshot = await collectSnapshot()
    }

    func retryProgress(sourceId: UUID) async {
        guard session.serverSyncEnabled, retryingProgressIds.insert(sourceId).inserted else { return }
        defer { retryingProgressIds.remove(sourceId) }
        for entry in pendingProgressBySource[sourceId] ?? [] {
            session.pendingSync.retryNow(entry)
        }
        await session.sync.flushPendingSyncs()
        snapshot = await collectSnapshot()
    }

    private func collectSnapshot() async -> LibraryHealthSnapshot {
        let signpost = PerfSignpost.begin("library-health-check")
        defer { PerfSignpost.end(signpost) }

        let connections = appState.providerConnections.connections.filter { !$0.isArchived }
        let connectionIds = Set(connections.map(\.id))
        let reauthenticationIds = Set(appState.providerConnections.connectionsNeedingReauth.map(\.id))

        let pending = Array(session.pendingSync.entries.values)
        let pendingBooks = await appState.bookStore.booksByStableIds(Set(pending.map(\.stableId)))
        var pendingBySource: [UUID: [PendingServerSync]] = [:]
        for entry in pending {
            let candidates = [pendingBooks[entry.stableId]?.providerId, entry.backendId.flatMap { UUID(uuidString: $0) }]
            guard let id = candidates.compactMap({ $0 }).first(where: connectionIds.contains) else { continue }
            pendingBySource[id, default: []].append(entry)
        }
        pendingProgressBySource = pendingBySource

        let catalog = session.catalog
        let checkpoints = Array(session.mirrorCheckpoints.checkpoints.values)
        func lastSuccess(_ connectionId: UUID, accountKey: String?, in domains: Set<ServerMirrorDomain>) -> Date? {
            guard let accountKey else { return nil }
            return checkpoints.lazy
                .filter {
                    $0.scope.connectionId == connectionId && $0.scope.accountKey == accountKey && domains.contains($0.scope.domain)
                }
                .map(\.completedAt)
                .max()
        }

        var sources: [LibraryHealthSourceStatus] = []
        sources.reserveCapacity(connections.count)

        for connection in connections {
            let needsSignIn = reauthenticationIds.contains(connection.id)
            let accountKey = ServerMirrorFingerprint.accountKey(for: connection)
            let activityKey = connection.type == .silo
                ? (appState.getProvider(connection.id) as? SiloProvider)?.cachedActivityAccountKey
                : accountKey
            let health: LibrarySourceHealth
            if needsSignIn {
                health = .needsSignIn
            } else if connection.isConnected {
                health = .ready
            } else {
                health = .disconnected
            }

            let catalogFailure =
                catalog.refreshFailure(for: .connection(connection.id))?.message
                ?? (catalog.recentCatalogFailures.contains(connection.id) ? "Couldn't check for new books." : nil)
            let statuses = (pendingProgressBySource[connection.id] ?? []).map { $0.deliveryStatus() }
            var waitingCount = 0
            var failedCount = 0
            var conflictCount = 0
            var authenticationCount = 0
            var failureMessage: String?
            for status in statuses {
                switch status {
                case .waiting:
                    waitingCount += 1
                case .retrying(let failure, _):
                    failedCount += 1
                    failureMessage = failureMessage ?? failure.message
                case .validation(let message):
                    failedCount += 1
                    failureMessage = failureMessage ?? message
                case .conflict:
                    conflictCount += 1
                case .authentication:
                    authenticationCount += 1
                }
            }

            sources.append(
                LibraryHealthSourceStatus(
                    id: connection.id,
                    name: connection.name,
                    type: connection.type,
                    health: health,
                    catalog: LibraryHealthPolicy.catalogState(
                        needsSignIn: needsSignIn,
                        failureMessage: catalogFailure,
                        lastSuccess: lastSuccess(connection.id, accountKey: accountKey, in: [.catalog, .catalogAdditions])
                    ),
                    progress: LibraryHealthPolicy.progressState(
                        // An unloaded provider's capability is unknown, so it is never reported as "doesn't sync".
                        syncsProgress: appState.getProvider(connection.id).map { $0.syncCapability != .none } ?? true,
                        syncEnabled: session.serverSyncEnabled,
                        needsSignIn: needsSignIn || authenticationCount > 0,
                        waitingCount: waitingCount,
                        failedCount: failedCount,
                        failureMessage: failureMessage,
                        conflictCount: conflictCount,
                        lastSuccess: lastSuccess(connection.id, accountKey: activityKey, in: [.activity])
                    ),
                    bookCount: await appState.bookStore.bookCount(providerId: connection.id, mediaType: nil)
                )
            )
        }
        sources.sort { $0.name.localizedStandardCompare($1.name) == .orderedAscending }

        async let totalBooksRequest = appState.bookStore.bookCount()
        async let storageItemsRequest = engine.downloads.downloadedStorageItems()
        async let availableBytesRequest = Self.availableDiskBytes()
        let storageItems = await storageItemsRequest
        let availableBytes = await availableBytesRequest
        let recentCutoff = Date.now.addingTimeInterval(-7 * 24 * 60 * 60)
        let diagnosticSnapshot = diagnostics.snapshot
        let recentSystemIncidentCount = diagnosticSnapshot.recentIncidentCount(since: recentCutoff)

        let level = LibraryHealthPolicy.level(
            sourceHealth: sources.map(\.health),
            pendingSyncCount: engine.sync.pendingSyncCount,
            failedDownloadCount: engine.downloads.failedTasks.count,
            orphanDownloadCount: storageItems.count { $0.book == nil },
            availableBytes: availableBytes,
            recentSystemIncidentCount: recentSystemIncidentCount,
            failedSourceCheckCount: sources.count { $0.catalog.needsAttention || $0.progress.needsAttention }
        )

        return LibraryHealthSnapshot(
            level: level,
            sources: sources,
            totalBooks: await totalBooksRequest,
            pendingSyncCount: engine.sync.pendingSyncCount,
            lastSyncDate: engine.sync.lastSyncDate,
            syncEnabled: engine.sync.syncEnabled,
            activeDownloadCount: engine.downloads.activeTasks.count,
            failedDownloadCount: engine.downloads.failedTasks.count,
            orphanDownloadCount: storageItems.count { $0.book == nil },
            downloadedBytes: storageItems.reduce(0) { $0 + $1.sizeBytes },
            availableBytes: availableBytes,
            recentSystemIncidentCount: recentSystemIncidentCount,
            lastSystemIncidentAt: diagnosticSnapshot.lastIncidentAt,
            lastMetricReportAt: diagnosticSnapshot.lastMetricReportAt,
            checkedAt: .now
        )
    }

    private nonisolated static func availableDiskBytes() async -> Int64 {
        await Task.detached(priority: .utility) {
            guard let attributes = try? FileManager.default.attributesOfFileSystem(forPath: NSHomeDirectory()),
                let free = attributes[.systemFreeSize] as? NSNumber
            else { return Int64(0) }
            return free.int64Value
        }.value
    }
}
