import Foundation
import Logging

struct LibrarySourceSnapshot: Sendable {
    let connections: [LibrarySourceConnectionSummary]
    let libraries: [LibrarySourceLibrarySummary]
}

struct LibrarySourceConnectionSummary: Identifiable, Sendable {
    let id: UUID
    let name: String
    let type: ProviderType
    var username: String?
}

struct LibrarySourceLibrarySummary: Identifiable, Sendable {
    let id: String
    let providerId: UUID
    let name: String
    var isComic = false

    var uniqueId: String { "\(providerId)_\(id)" }
}

struct SettingsSourcesSnapshot {
    let activeConnections: [ServerConnection]
    let archivedConnections: [ServerConnection]
    let reauthConnectionIds: Set<UUID>
    let importProgress: LibraryImportProgress?
}

struct SourcesDragDropBook: Identifiable, Sendable {
    let id: String
    let title: String
    let author: String?
    let format: String
    let fileSize: Int64
}

enum SourcesConnectionCompletion {
    case chooseWebDAVRoot(server: WebDAVServerConfig, connection: ServerConnection)
    case chooseCloudFolder(connection: ServerConnection)
    case completed
}

enum SourcesFilesImportMode: Sendable {
    case groupByFolder
    case splitSelectedBooks

    var remoteMode: RemoteImportService.FilesAudioSelectionMode {
        switch self {
        case .groupByFolder: .groupByFolder
        case .splitSelectedBooks: .splitSelectedBooks
        }
    }
}

enum SourcesConnectionError: LocalizedError {
    case invalidWebDAVURL

    var errorDescription: String? {
        switch self {
        case .invalidWebDAVURL:
            "That WebDAV address doesn't look right."
        }
    }
}

@MainActor
@Observable
final class SourcesEngine {
    private let appState: AppState
    private let catalog: LibraryCatalogCoordinator
    private var hasRefreshedLibrarySourceNames = false
    private var librarySourceRevision = 0

    private unowned let profileSession: ProfileSession?

    init(profileSession: ProfileSession? = nil, appState: AppState = .shared, catalog: LibraryCatalogCoordinator = .shared) {
        self.profileSession = profileSession
        self.appState = appState
        self.catalog = catalog
    }

    #if !os(tvOS)
    @ObservationIgnored private var webFollowsStorage: WebStoryFollowService?

    var webFollows: WebStoryFollowService {
        if let webFollowsStorage { return webFollowsStorage }
        let session = profileSession ?? .owner
        let service = WebStoryFollowService(
            storage: session.storage,
            isReaderOpen: { [weak session] in
                guard let session, !session.isRetired else { return true }
                return session.sync.isEbookReaderOpen
            },
            importBook: { [weak session] url in
                guard let session, !session.isRetired else { throw CancellationError() }
                let books = try await session.engine.sources.importFiles(urls: [url], mode: .groupByFolder)
                return books.first { $0.mediaType == .ebook }
            },
            refreshLibrary: { [weak session] in
                guard let session, !session.isRetired else { throw CancellationError() }
                _ = try await session.engine.sources.scanDragDropLibrary()
                guard !session.isRetired else { throw CancellationError() }
                return Set(session.engine.sources.dragDropBooks().map(\.id))
            },
            readerMarks: { [weak session] bookID in
                guard let session, !session.isRetired, let store = session.bookStore as? SwiftDataBookStore else {
                    throw WebStoryRevisionError.libraryRejectedRevision
                }
                return try WebStoryReaderMarks(store: store, bookID: bookID, artifacts: session.readerArtifacts, progress: session.progress, defaults: session.defaults)
            }
        )
        webFollowsStorage = service
        return service
    }
    #endif

    var librarySourceSnapshot: LibrarySourceSnapshot {
        _ = librarySourceRevision
        let connections = appState.providerConnections.connections
            .filter { !$0.isArchived }
            .map { LibrarySourceConnectionSummary(id: $0.id, name: $0.name, type: $0.type, username: $0.username) }

        let activeIds = Set(connections.map(\.id))
        var librariesByKey: [String: LibrarySourceLibrarySummary] = [:]

        for library in catalog.libraries where activeIds.contains(library.providerId) {
            librariesByKey[library.uniqueId] = LibrarySourceLibrarySummary(
                id: library.id,
                providerId: library.providerId,
                name: library.name,
                isComic: ["comic", "manga"].contains(library.type.lowercased())
            )
        }

        for book in appState.allBooks where activeIds.contains(book.providerId) {
            let libraryId = book.libraryId.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !libraryId.isEmpty else { continue }
            let key = "\(book.providerId)_\(libraryId)"
            guard librariesByKey[key] == nil else { continue }

            let fallbackName = book.libraryName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            librariesByKey[key] = LibrarySourceLibrarySummary(
                id: libraryId,
                providerId: book.providerId,
                name: fallbackName.isEmpty ? libraryId : fallbackName
            )
        }

        let libraries = Array(librariesByKey.values)
            .sorted {
                if $0.providerId != $1.providerId {
                    return sourceTitle($0.providerId, connections: connections)
                        .localizedStandardCompare(sourceTitle($1.providerId, connections: connections)) == .orderedAscending
                }
                return $0.name.localizedStandardCompare($1.name) == .orderedAscending
            }

        return LibrarySourceSnapshot(connections: connections, libraries: libraries)
    }

    func refreshLibrarySourceNamesIfNeeded(force: Bool = false) async {
        guard force || !hasRefreshedLibrarySourceNames else { return }
        hasRefreshedLibrarySourceNames = true

        let activeConnections = appState.providerConnections.connections.filter { !$0.isArchived }
        var changed = false
        var failed = false
        for connection in activeConnections {
            guard let provider = appState.getProvider(connection.id) else { continue }
            guard let libraries = try? await provider.fetchLibraries() else {
                failed = true
                continue
            }
            changed = upsertSourceLibraries(libraries) || changed
            changed = pruneRemovedLibraries(for: connection.id, keeping: libraries) || changed
        }
        if failed { hasRefreshedLibrarySourceNames = false }

        if changed {
            librarySourceRevision &+= 1
            catalog.saveMetadataChanges()
        }
    }

    var settingsSnapshot: SettingsSourcesSnapshot {
        SettingsSourcesSnapshot(
            activeConnections: appState.providerConnections.connections.filter { !$0.isArchived },
            archivedConnections: appState.providerConnections.connections.filter(\.isArchived),
            reauthConnectionIds: Set(appState.providerConnections.connectionsNeedingReauth.map(\.id)),
            importProgress: appState.presentation.libraryImportProgress
        )
    }

    func hasActiveConnection(type: ProviderType) -> Bool {
        appState.providerConnections.connections.contains { $0.type == type && !$0.isArchived }
    }

    func activeConnections(type: ProviderType) -> [ServerConnection] {
        appState.providerConnections.connections.filter { $0.type == type && !$0.isArchived }
    }

    private func pruneRemovedLibraries(for providerId: UUID, keeping libraries: [Library]) -> Bool {
        guard !libraries.isEmpty else { return false }
        let current = Set(libraries.map(\.id))
        let before = catalog.libraries.count
        catalog.libraries.removeAll { $0.providerId == providerId && !current.contains($0.id) }
        return catalog.libraries.count != before
    }

    private func upsertSourceLibraries(_ libraries: [Library]) -> Bool {
        var changed = false
        for library in libraries {
            if let index = catalog.libraries.firstIndex(where: { $0.id == library.id && $0.providerId == library.providerId }) {
                if catalog.libraries[index] != library {
                    catalog.libraries[index] = library
                    changed = true
                }
            } else {
                catalog.libraries.append(library)
                changed = true
            }
        }
        return changed
    }

    #if !os(tvOS)
    func makeLoginDelegate(for type: ProviderType) -> any UnifiedLoginDelegate {
        switch type {
        case .emby: EmbyLoginDelegate(profileSession: profileSession ?? .owner)
        case .jellyfin: JellyfinLoginDelegate(profileSession: profileSession ?? .owner)
        case .audiobookshelf: AudiobookshelfLoginDelegate(profileSession: profileSession ?? .owner)
        case .storyteller: StorytellerLoginDelegate(profileSession: profileSession ?? .owner)
        case .booklore: GrimmoryLoginDelegate(appState: appState, profileSession: profileSession ?? .owner)
        case .enveLibrary: ValidatedConnectionLoginDelegate(appState: appState, providerType: .enveLibrary, defaultName: "Enve Library", profileSession: profileSession ?? .owner)
        case .bookOrbit: BookOrbitLoginDelegate(appState: appState, profileSession: profileSession ?? .owner)
        case .silo: SiloLoginDelegate(appState: appState, profileSession: profileSession ?? .owner)
        case .webdav: ValidatedConnectionLoginDelegate(appState: appState, providerType: .webdav, defaultName: "WebDAV", profileSession: profileSession ?? .owner)
        case .torbox: ValidatedConnectionLoginDelegate(appState: appState, providerType: .torbox, defaultName: "TorBox", profileSession: profileSession ?? .owner)
        case .komga: KomgaLoginDelegate(appState: appState, profileSession: profileSession ?? .owner)
        case .kavita: ValidatedConnectionLoginDelegate(appState: appState, providerType: .kavita, defaultName: "Kavita", profileSession: profileSession ?? .owner)
        case .opds: ValidatedConnectionLoginDelegate(appState: appState, providerType: .opds, defaultName: "OPDS", profileSession: profileSession ?? .owner)
        default: ValidatedConnectionLoginDelegate(appState: appState, providerType: type, defaultName: type.rawValue.capitalized, profileSession: profileSession ?? .owner)
        }
    }
    #endif

    func completeAuthenticatedConnection(_ connection: ServerConnection) throws -> SourcesConnectionCompletion {
        if let profileSession { try ProfileSwitchCoordinator.shared.authorizeChanges(in: profileSession) }
        let connection = SourcesFinalizer.resolvedConnection(connection, in: appState)
        SourcesFinalizer.persistPassword(for: connection, profileSession: profileSession)

        switch connection.type {
        case .webdav:
            guard let baseURL = URL(string: connection.url) else {
                throw SourcesConnectionError.invalidWebDAVURL
            }
            let server = WebDAVServerConfig(
                id: connection.id.uuidString,
                name: connection.name,
                baseURL: baseURL,
                username: connection.username,
                password: connection.password,
                authType: (connection.authMode == .token || connection.authMode == .sso)
                    ? .none
                    : ((connection.username != nil) ? .basic : .none),
                rootPath: "/",
                isEnabled: true,
                lastConnected: Date()
            )
            (profileSession?.remoteImport ?? RemoteImportService.shared).saveWebDAVServer(server)
            SourcesFinalizer.upsert(connection, into: appState, profileSession: profileSession)
            return .chooseWebDAVRoot(server: server, connection: connection)

        case .torbox:
            let webDAVBaseURL = URL(string: "https://webdav.torbox.app")!
            let password = connection.token ?? connection.password
            let server = WebDAVServerConfig(
                id: connection.id.uuidString,
                name: connection.name,
                baseURL: webDAVBaseURL,
                username: "torbox",
                password: password,
                authType: .basic,
                rootPath: "/",
                isEnabled: true,
                lastConnected: Date()
            )
            (profileSession?.remoteImport ?? RemoteImportService.shared).saveWebDAVServer(server)
            SourcesFinalizer.upsert(connection, into: appState, profileSession: profileSession)
            return .chooseWebDAVRoot(server: server, connection: connection)

        case .realdebrid:
            SourcesFinalizer.upsert(connection, into: appState, profileSession: profileSession)
            return .chooseCloudFolder(connection: connection)

        default:
            SourcesFinalizer.upsert(connection, into: appState, profileSession: profileSession)
            Task { await self.importAndSync(providerId: connection.id) }
            return .completed
        }
    }

    func updateWebDAVRoots(server: WebDAVServerConfig, connectionId: UUID, selectedPaths: [String]) async {
        var updated = server
        let normalized = normalizedWebDAVPaths(selectedPaths)
        let roots = normalized.isEmpty ? ["/"] : normalized
        updated.rootPath = roots.first ?? "/"
        updated.indexedPaths = roots
        (profileSession?.remoteImport ?? RemoteImportService.shared).saveWebDAVServer(updated)
        if let idx = appState.providerConnections.connections.firstIndex(where: { $0.id == connectionId }) {
            appState.providerConnections.connections[idx].rootPath = updated.rootPath
        }
        await importAndSync(providerId: connectionId)
    }

    private func normalizedWebDAVPaths(_ paths: [String]) -> [String] {
        var seen = Set<String>()
        var result: [String] = []
        for path in paths {
            let trimmed = path.trimmingCharacters(in: .whitespacesAndNewlines)
            var normalized = trimmed.isEmpty ? "/" : trimmed
            if !normalized.hasPrefix("/") { normalized = "/" + normalized }
            if normalized.count > 1 && normalized.hasSuffix("/") { normalized.removeLast() }
            guard !seen.contains(normalized) else { continue }
            seen.insert(normalized)
            result.append(normalized)
        }
        return result
    }

    func updateCloudFolderRoot(connectionId: UUID, selectedPath: String?) async {
        if let selectedPath, let idx = appState.providerConnections.connections.firstIndex(where: { $0.id == connectionId }) {
            appState.providerConnections.connections[idx].rootPath = selectedPath
        }
        await importAndSync(providerId: connectionId)
    }

    func importAndSync(providerId: UUID) async {
        await SourcesFinalizer.importAndSync(catalog: catalog, providerId: providerId)
    }

    func importFiles(urls: [URL], mode: SourcesFilesImportMode) async throws -> [Book] {
        let imported = try await (profileSession?.remoteImport ?? RemoteImportService.shared).importFromFilesApp(
            urls: urls,
            audioSelectionMode: mode.remoteMode
        )

        let library = LocalLibrary(
            id: LocalLibraryService.fileSharingLibraryId,
            name: "Drag & Drop Books",
            folderPath: (profileSession?.storage.documentsDirectory ?? LocalLibraryService.fileSharingRootURL).path,
            createdAt: Date(),
            isEnabled: true,
            type: .fileSharing
        )
        (profileSession?.localLibrary ?? LocalLibraryStorageStore.shared).saveLibrary(library)

        let scanResult = try await (profileSession?.localLibraryService ?? LocalLibraryService.shared).scanLibrary(library)
        (profileSession?.localLibrary ?? LocalLibraryStorageStore.shared).saveScanResult(scanResult)

        for bookFile in imported {
            if let coverPath = bookFile.metadata?.coverImagePath,
                FileManager.default.fileExists(atPath: coverPath),
                let data = try? Data(contentsOf: URL(fileURLWithPath: coverPath))
            {
                let book = bookFile.toBook(libraryId: LocalLibraryService.fileSharingLibraryId)
                await (profileSession?.appCache ?? AppCache.shared).setCoverData(data, for: book)
            }
        }

        catalog.forceNextLocalRefresh = true
        NotificationCenter.default.post(name: .localLibraryUpdated, object: LocalLibraryService.fileSharingLibraryId)
        AppLogger.library.info("Imported \(imported.count) books from Files picker")

        return imported.map { $0.toBook(libraryId: LocalLibraryService.fileSharingLibraryId) }
    }

    func dragDropBooks() -> [SourcesDragDropBook] {
        (profileSession?.localLibrary ?? LocalLibraryStorageStore.shared).loadBooks(libraryId: LocalLibraryService.fileSharingLibraryId)
            .map {
                SourcesDragDropBook(
                    id: $0.id,
                    title: $0.displayTitle,
                    author: $0.displayAuthor,
                    format: $0.format,
                    fileSize: $0.fileSize
                )
            }
            .sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }
    }

    func scanDragDropLibrary() async throws -> Int {
        let library = fileSharingLibrary()
        (profileSession?.localLibrary ?? LocalLibraryStorageStore.shared).saveLibrary(library)
        let result = try await (profileSession?.localLibraryService ?? LocalLibraryService.shared).scanLibrary(library)
        (profileSession?.localLibrary ?? LocalLibraryStorageStore.shared).saveScanResult(result)
        catalog.forceNextLocalRefresh = true
        NotificationCenter.default.post(name: .localLibraryUpdated, object: library.id)
        return result.totalBooks
    }

    func bookCountsByConnection(_ connections: [ServerConnection]) async -> [UUID: Int] {
        var counts: [UUID: Int] = [:]
        for connection in connections {
            if let provider = appState.getProvider(connection.id) as? any RemoteCatalogBrowsingProvider {
                counts[connection.id] = try? await provider.fetchRemoteCatalogBookCount()
            } else {
                counts[connection.id] = await appState.bookStore.bookCount(providerId: connection.id, mediaType: nil)
            }
        }
        return counts
    }

    func refreshActiveConnectionLibraries() async {
        for connection in appState.providerConnections.connections where !connection.isArchived {
            await catalog.refreshConnectionLibraries(providerId: connection.id)
        }
        NotificationCenter.default.post(name: .bookStoreDidChange, object: nil)
    }

    var recentCatalogRefreshFailed: Bool {
        !catalog.recentCatalogFailures.isEmpty
    }

    func refreshHearthCatalog() async {
        await catalog.refreshRecentCatalog(force: true)
    }

    func refreshVisibleLibraryScope(_ sourceFilter: LibrarySourceFilter) async {
        switch sourceFilter {
        case .all:
            await catalog.refreshLibrary(forceFullReconciliation: true)
        case .device:
            await catalog.refreshLocalLibrariesFromUI()
        case let .connection(providerId):
            await catalog.refreshConnectionLibraries(
                providerId: providerId,
                forceFullReconciliation: true
            )
        case let .library(providerId, libraryId):
            await catalog.refreshLibrary(
                providerId: providerId,
                libraryId: libraryId,
                forceFullReconciliation: true
            )
        }

        while catalog.isRefreshing, !Task.isCancelled {
            try? await Task.sleep(for: .milliseconds(100))
        }

        NotificationCenter.default.post(name: .collectionsDidChange, object: nil)
    }

    func refreshServerCollections() async {
        await catalog.refreshServerCollections()
    }

    private func sourceTitle(_ id: UUID, connections: [LibrarySourceConnectionSummary]) -> String {
        connections.first { $0.id == id }?.name ?? "Source"
    }

    private func fileSharingLibrary() -> LocalLibrary {
        (profileSession?.localLibrary ?? LocalLibraryStorageStore.shared).loadLibraries()
            .first { $0.id == LocalLibraryService.fileSharingLibraryId }
            ?? LocalLibrary(
                id: LocalLibraryService.fileSharingLibraryId,
                name: "Drag & Drop Books",
                folderPath: (profileSession?.storage.documentsDirectory ?? LocalLibraryService.fileSharingRootURL).path,
                createdAt: Date(),
                isEnabled: true,
                type: .fileSharing
            )
    }
}

enum SourcesFinalizer {
    static func resolvedConnection(_ connection: ServerConnection, in appState: AppState) -> ServerConnection {
        guard let duplicateIndex = duplicateIndex(for: connection, in: appState.providerConnections.connections) else {
            return connection
        }
        let existing = appState.providerConnections.connections[duplicateIndex]
        var resolved = connection
        resolved.id = existing.id
        if existing.username == connection.username, existing.serverAddresses?.contains(connection.url) == true {
            resolved.serverAddresses = existing.serverAddresses
        }
        return resolved
    }

    static func persistPassword(for connection: ServerConnection, profileSession: ProfileSession? = nil) {
        connection.persistSecretsToSharedKeychain(using: profileSession?.keychain ?? .shared)

        guard let password = connection.password, !password.isEmpty else { return }
        let key: String
        switch connection.type {
        case .storyteller: key = "storyteller_password_\(connection.id.uuidString)"
        case .audiobookshelf: key = "abs_password_\(connection.id.uuidString)"
        default: key = "\(connection.type.rawValue)_password_\(connection.id.uuidString)"
        }
        (profileSession?.legacyKeychain ?? KeychainHelper.shared).set(password, key: key)
    }

    @discardableResult
    static func upsert(_ connection: ServerConnection, into appState: AppState, profileSession: ProfileSession? = nil) -> ServerConnection {
        let resolved = resolvedConnection(connection, in: appState)
        if let index = appState.providerConnections.connections.firstIndex(where: { $0.id == connection.id }) {
            appState.providerConnections.connections[index] = resolved
        } else if let duplicateIndex = duplicateIndex(for: connection, in: appState.providerConnections.connections) {
            appState.providerConnections.connections[duplicateIndex] = resolved
        } else {
            appState.providerConnections.connections.append(resolved)
        }
        (profileSession?.authenticationFailures ?? AuthenticationFailureStore.shared).clear(connectionId: resolved.id)
        appState.providerConnections.clearReauthentication(connectionId: resolved.id)
        return resolved
    }

    static func importAndSync(profileSession: ProfileSession? = nil, catalog: LibraryCatalogCoordinator = .shared, providerId: UUID) async {
        await catalog.refreshConnectionLibraries(providerId: providerId)
        _ = await (profileSession?.sync ?? SyncCoordinator.shared).runRecentlyPlayedSync(trigger: .appLaunch)
    }

    private static func duplicateIndex(for connection: ServerConnection, in connections: [ServerConnection]) -> Int? {
        // Silo profiles and offline progress belong to the login's connection identity.
        guard connection.type != .silo, connection.type != .enveLibrary else { return nil }
        if connection.type == .oneDrive, let driveId = connection.userId, !driveId.isEmpty {
            return connections.firstIndex {
                $0.id != connection.id
                    && !$0.isArchived
                    && $0.type == .oneDrive
                    && $0.userId == driveId
            }
        }
        guard let target = normalizedEndpoint(connection.url) else { return nil }
        return connections.firstIndex {
            $0.id != connection.id
                && !$0.isArchived
                && $0.type == connection.type
                && (normalizedEndpoint($0.url) == target ||
                    ($0.username == connection.username && $0.serverAddresses?.contains(connection.url) == true))
        }
    }

    private static func normalizedEndpoint(_ raw: String) -> String? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        let withScheme = trimmed.contains("://") ? trimmed : "https://\(trimmed)"
        guard let components = URLComponents(string: withScheme),
            let scheme = components.scheme?.lowercased(),
            let host = components.host?.lowercased()
        else {
            return nil
        }
        let portValue = components.port
        let usesDefaultPort = (scheme == "http" && portValue == 80) || (scheme == "https" && portValue == 443)
        let port = usesDefaultPort ? "" : portValue.map { ":\($0)" } ?? ""
        var path = components.percentEncodedPath
        while path.hasPrefix("/") {
            path.removeFirst()
        }
        while path.hasSuffix("/") {
            path.removeLast()
        }
        return "\(scheme)://\(host)\(port)\(path.isEmpty ? "" : "/\(path)")"
    }
}
