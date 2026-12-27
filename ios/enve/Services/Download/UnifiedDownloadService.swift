import AVFoundation
import Combine
import Foundation
import Logging
import Network

#if canImport(UIKit)
import UIKit
#endif

struct BookDownloadTask: Identifiable, Codable {
    let id: String
    let bookId: String
    let title: String
    let source: Book.BookSource
    var status: DownloadStatus
    var progress: Double
    var bytesDownloaded: Int64
    var totalBytes: Int64
    var errorMessage: String?
    var createdAt: Date
    var updatedAt: Date

    enum DownloadStatus: String, Codable {
        case queued
        case downloading
        case paused
        case completed
        case failed
        case cancelled
    }

    var isActive: Bool {
        status == .queued || status == .downloading
    }

    var progressText: String {
        if totalBytes > 0 {
            let formatter = ByteCountFormatter()
            formatter.countStyle = .file
            let downloaded = formatter.string(fromByteCount: bytesDownloaded)
            let total = formatter.string(fromByteCount: totalBytes)
            return "\(Int(progress * 100))% (\(downloaded) / \(total))"
        }
        return "\(Int(progress * 100))%"
    }

    static func create(bookId: String, title: String, source: Book.BookSource) -> BookDownloadTask {
        BookDownloadTask(
            id: UUID().uuidString,
            bookId: bookId,
            title: title,
            source: source,
            status: .queued,
            progress: 0,
            bytesDownloaded: 0,
            totalBytes: 0,
            errorMessage: nil,
            createdAt: Date(),
            updatedAt: Date()
        )
    }
}

@MainActor
protocol DownloadLibraryCaching: AnyObject {
    func bookInMemory(uniqueId: String) -> Book?

    @discardableResult
    func mutateBook(uniqueId: String, _ transform: (inout Book) -> Void) -> Book?

    /// Mirrors fields already written to the store; nothing is persisted from the cache.
    func applyStored(uniqueId: String, _ transform: (inout Book) -> Void)
}

extension AppState: DownloadLibraryCaching {
    func applyStored(uniqueId: String, _ transform: (inout Book) -> Void) {
        libraryCache.applyStored(uniqueId: uniqueId, transform)
    }
}

@MainActor
final class UnifiedDownloadService: NSObject, ObservableObject {
    static var shared: UnifiedDownloadService { ProfileSession.owner.downloads }
    static let backgroundSessionIdentifier = "com.narrator.downloads"

    static func backgroundSessionIdentifier(for profileID: String) -> String {
        profileID == FamilyProfile.ownerID
            ? backgroundSessionIdentifier
            : "\(backgroundSessionIdentifier).profile.\(profileID)"
    }

    static func profileID(forBackgroundSessionIdentifier identifier: String) -> String? {
        if identifier == backgroundSessionIdentifier { return FamilyProfile.ownerID }
        let prefix = "\(backgroundSessionIdentifier).profile."
        guard identifier.hasPrefix(prefix) else { return nil }
        let profileID = String(identifier.dropFirst(prefix.count))
        return FamilyProfile.validID(profileID) ? profileID : nil
    }

    func handleBackgroundSession(identifier: String) {
        guard !isRetired else { return }
        if identifier == Self.backgroundSessionIdentifier(for: storageLocations.profileID) {
            _ = urlSession
        } else {
            downloadManager.handleBackgroundSession(identifier: identifier)
        }
    }

    func recordCompletedImport(_ book: Book) {
        guard !isRetired else { return }
        tasks.removeAll { $0.bookId == book.downloadKey }
        var task = BookDownloadTask.create(bookId: book.downloadKey, title: book.title, source: book.source)
        task.status = .completed
        task.progress = 1
        tasks.append(task)
        saveQueue()
    }

    @Published private(set) var tasks: [BookDownloadTask] = [] {
        didSet {

            activeTaskBookIdsMirrorLock.lock()
            let activeTasks = tasks.filter { $0.isActive }
            downloadManager.activity.unifiedBookIDs = Set(activeTasks.map { $0.bookId })
            activeTaskBookIdsMirror = Set(activeTasks.map { $0.bookId })
            activeTaskIdsMirror = Dictionary(uniqueKeysWithValues: activeTasks.map { ($0.id, $0.bookId) })
            activeAttemptMirror = activeAttemptMirror.filter { activeTaskBookIdsMirror.contains($0.key) }
            activeTaskBookIdsMirrorLock.unlock()
        }
    }
    @Published private(set) var isNetworkAvailable: Bool = true
    @Published private(set) var isOnCellular: Bool = false
    @Published var lastError: String?

    private let activeTaskBookIdsMirrorLock = NSLock()
    nonisolated(unsafe) private var activeTaskBookIdsMirror: Set<String> = []
    nonisolated(unsafe) private var activeTaskIdsMirror: [String: String] = [:]
    /// The URLSession attempt that currently owns each active book key, guarded by the same lock.
    nonisolated(unsafe) private var activeAttemptMirror: [String: String] = [:]
    nonisolated(unsafe) private var restoredTransfersReconciled = false

    private struct CallbackOwner: Sendable {
        let taskId: String
        let bookId: String
        let attempt: String
    }

    /// A resumed transfer keeps its queue id, so each URLSession attempt carries its own token in the task
    /// description. Descriptions written by older builds are identified by their session and task identifier.
    nonisolated private static func callbackOwner(of task: URLSessionTask, in session: URLSession) -> CallbackOwner? {
        guard let parts = task.taskDescription?.split(separator: "|", omittingEmptySubsequences: false),
            parts.count == 2 || parts.count == 3
        else { return nil }
        let attempt = parts.count == 3 ? String(parts[2]) : "\(session.configuration.identifier ?? "foreground")#\(task.taskIdentifier)"
        return CallbackOwner(taskId: String(parts[0]), bookId: String(parts[1]), attempt: attempt)
    }

    /// Only the current attempt of an active queue entry may report progress, publish files or end the entry.
    /// Until restored transfers are re-attached after launch, an active entry without a recorded attempt is accepted.
    nonisolated private func ownsCallback(_ owner: CallbackOwner) -> Bool {
        activeTaskBookIdsMirrorLock.lock()
        defer { activeTaskBookIdsMirrorLock.unlock() }
        guard activeTaskIdsMirror[owner.taskId] == owner.bookId else { return false }
        if let attempt = activeAttemptMirror[owner.bookId] { return attempt == owner.attempt }
        return !restoredTransfersReconciled
    }

    private func registerAttempt(_ attempt: String, for bookId: String) {
        activeTaskBookIdsMirrorLock.lock()
        activeAttemptMirror[bookId] = attempt
        activeTaskBookIdsMirrorLock.unlock()
    }

    private func markRestoredTransfersReconciled() {
        activeTaskBookIdsMirrorLock.lock()
        restoredTransfersReconciled = true
        activeTaskBookIdsMirrorLock.unlock()
    }

    nonisolated func hasActiveTaskForBookId(_ bookId: String) -> Bool {
        activeTaskBookIdsMirrorLock.lock()
        defer { activeTaskBookIdsMirrorLock.unlock() }
        return activeTaskBookIdsMirror.contains(bookId)
    }

    nonisolated private func isActiveDownloadTask(taskId: String, bookId: String) -> Bool {
        activeTaskBookIdsMirrorLock.lock()
        defer { activeTaskBookIdsMirrorLock.unlock() }
        return activeTaskIdsMirror[taskId] == bookId
    }

    nonisolated private func diagnosticID(_ value: String) -> String {
        DiagnosticLogSanitizer.identifier(for: value)
    }

    var allowCellularDownloads: Bool {
        defaults.bool(forKey: "allowCellularBookDownloads")
    }

    var activeTasks: [BookDownloadTask] { tasks.filter { $0.isActive } }
    var completedTasks: [BookDownloadTask] { tasks.filter { $0.status == .completed } }
    var failedTasks: [BookDownloadTask] { tasks.filter { $0.status == .failed } }
    var activeCount: Int { activeTasks.count }

    var overallProgress: Double {
        let active = activeTasks
        guard !active.isEmpty else { return 0 }
        let total = active.reduce(0.0) { $0 + $1.progress }
        return total / Double(active.count)
    }

    var canDownload: Bool {
        guard isNetworkAvailable else { return false }
        if isOnCellular && !allowCellularDownloads { return false }
        return true
    }

    var downloadBlockedReason: String? {
        if !isNetworkAvailable { return "No network connection" }
        if isOnCellular && !allowCellularDownloads { return "Cellular downloads disabled in Settings" }
        return nil
    }

    var networkMonitorCurrentPath: NWPath {
        networkMonitor.currentPath
    }

    var isCellularWithDownloadsDisabled: Bool {
        let path = networkMonitor.currentPath
        return path.isExpensive && !allowCellularDownloads
    }

    private var backgroundURLSession: URLSession?
    private var urlSession: URLSession? {
        if let backgroundURLSession { return backgroundURLSession }
        guard !isRetired else { return nil }
        let config = NetworkPolicyService.shared.makeBackgroundSessionConfiguration(
            identifier: Self.backgroundSessionIdentifier(for: storageLocations.profileID), allowCellular: true,
            isolatesCredentials: storageLocations.profileID != FamilyProfile.ownerID
        )
        config.isDiscretionary = false
        config.sessionSendsLaunchEvents = true
        config.allowsCellularAccess = true
        let session = URLSession(configuration: config, delegate: self, delegateQueue: nil)
        backgroundURLSession = session
        return session
    }

    func start() {
        guard !isRetired, !hasStarted else { return }
        hasStarted = true
        setupNetworkMonitor()
        removeAbandonedStagingDirectories()
        let restoredActiveIds = Set(tasks.filter(\.isActive).map(\.id))
        if !restoredActiveIds.isEmpty { _ = urlSession }
        maintenanceTask = Task { [weak self] in
            guard let self, !self.isRetired, !Task.isCancelled else { return }
            await self.failInterruptedDownloads(restoredActiveIds)
            guard !self.isRetired, !Task.isCancelled else { return }
            await self.cleanupFailedDownloads()
            guard !self.isRetired, !Task.isCancelled else { return }
            await self.checkStorageLimit()
        }
    }
    private var foregroundURLSession: URLSession!
    private var activeURLTasks: [String: URLSessionDownloadTask] = [:]
    private var readerAssetOperations: [String: (id: UUID, task: Task<URL, Error>)] = [:]
    private var storytellerReadaloudCacheTasks: [String: (id: UUID, task: Task<URL, Error>)] = [:]
    private var expectedBytesByTaskId: [String: Int64] = [:]
    private var resumeData: [String: Data] = [:]
    private var stalledResumeTasks: [String: Task<Data?, Never>] = [:]
    private var pendingPauses: [String: Task<Data?, Never>] = [:]
    private var lastProgressEmissionByTaskId: [String: (time: Date, progress: Double)] = [:]
    private let networkMonitor = NWPathMonitor()
    private let monitorQueue = DispatchQueue(label: "com.narrator.download.network")
    let storageManager: LocalStorageManager
    private let storageLocations: ProfileStorageLocations
    private let defaults: UserDefaults
    private let ebookImporter: LocalEbookImporter
    private let localLibrary: LocalLibraryStorageStore
    private let preferences: LibraryDisplayPreferencesStore
    private let readerArtifacts: ReaderArtifactsStore
    private let downloadManager: BookDownloadManager
    nonisolated private let stallMonitor: DownloadStallMonitor
    private let clientCertificate: @Sendable (String) async -> URLCredential?
    let imageCache: DiskImageCache
    let localMetadata = LocalLibraryService()
    private let audiobookshelfService: AudiobookshelfService
    private let smbLibrary: SMBLibraryService?
    private let legacyABSBackend: BackendConfig?
    private let downloadPlans = DownloadPlanRegistry.shared
    private let destinations: DownloadDestinationFileSystem
    private(set) var isRetired = false
    private var hasStarted = false
    private var maintenanceTask: Task<Void, Never>?
    private var runningDownloads: [String: Task<Void, Never>] = [:]
    private var runningDownloadIDs: [String: UUID] = [:]
    private var invalidationContinuations: [ObjectIdentifier: CheckedContinuation<Void, Never>] = [:]
    let providerConnections: any ProviderConnectionAccessing
    private let presentation: AppPresentationState
    private let bookQuerying: any BookQuerying
    private let bookWriting: any BookWriting
    private let libraryCache: any DownloadLibraryCaching
    private let queueStore: UnifiedDownloadQueueStore
    private let minProgressUpdateInterval: TimeInterval = 0.25
    private let minProgressDelta: Double = 0.005

    static let downloadCompletedNotification = Notification.Name("UnifiedDownloadCompleted")
    static let downloadFailedNotification = Notification.Name("UnifiedDownloadFailed")

    private init(
        providerConnections: any ProviderConnectionAccessing,
        presentation: AppPresentationState,
        bookQuerying: any BookQuerying,
        bookWriting: any BookWriting,
        libraryCache: any DownloadLibraryCaching,
        storageLocations: ProfileStorageLocations,
        defaults: UserDefaults,
        storageManager: LocalStorageManager,
        ebookImporter: LocalEbookImporter,
        localLibrary: LocalLibraryStorageStore,
        preferences: LibraryDisplayPreferencesStore,
        readerArtifacts: ReaderArtifactsStore,
        downloadManager: BookDownloadManager,
        queueStore: UnifiedDownloadQueueStore,
        clientCertificate: @escaping @Sendable (String) async -> URLCredential?
    ) {
        self.providerConnections = providerConnections
        self.presentation = presentation
        self.bookQuerying = bookQuerying
        self.bookWriting = bookWriting
        self.libraryCache = libraryCache
        self.storageLocations = storageLocations
        self.defaults = defaults
        self.storageManager = storageManager
        self.ebookImporter = ebookImporter
        self.localLibrary = localLibrary
        self.preferences = preferences
        self.readerArtifacts = readerArtifacts
        self.downloadManager = downloadManager
        stallMonitor = downloadManager.stallMonitor
        self.queueStore = queueStore
        self.clientCertificate = clientCertificate
        smbLibrary = storageLocations.profileID == FamilyProfile.ownerID ? .shared : nil
        if storageLocations.profileID == FamilyProfile.ownerID,
            let credentials = try? SecureTokenStorage.shared.loadCredentials(forService: "audiobookshelf")
        {
            legacyABSBackend = BackendConfig(
                id: "audiobookshelf_legacy", name: "Audiobookshelf", type: .audiobookshelf,
                url: credentials.serverUrl, token: credentials.token, enabled: true,
                username: credentials.username, password: nil, userId: nil, selectedLibraryIds: nil
            )
        } else {
            legacyABSBackend = nil
        }
        imageCache = storageLocations.profileID == FamilyProfile.ownerID ? .shared : DiskImageCache(
            cacheDirectory: storageLocations.cachesDirectory.appendingPathComponent("BookCovers", isDirectory: true)
        )
        audiobookshelfService = AudiobookshelfService(session: URLSession(configuration:
            NetworkPolicyService.shared.makeSessionConfiguration(
                allowCellular: true, isolatesCredentials: storageLocations.profileID != FamilyProfile.ownerID
            )
        ))
        destinations = DownloadDestinationFileSystem(audiobooksRoot: storageManager.audiobooksDirectory)
        super.init()

        loadQueue()

        let foregroundConfig = NetworkPolicyService.shared.makeSessionConfiguration(
            allowCellular: true, isolatesCredentials: storageLocations.profileID != FamilyProfile.ownerID
        )
        foregroundConfig.allowsCellularAccess = true
        foregroundConfig.waitsForConnectivity = true
        foregroundConfig.timeoutIntervalForRequest = 600
        foregroundConfig.timeoutIntervalForResource = 7200
        foregroundURLSession = URLSession(configuration: foregroundConfig, delegate: self, delegateQueue: nil)
        downloadManager.onBackgroundEventsFinished = { @MainActor [weak self] in
            await self?.finishBackgroundAudioResults()
        }

        AppLogger.network.info("UnifiedDownloadService initialized")
    }

    convenience init(
        storage: ProfileStorageLocations,
        defaults: UserDefaults,
        storageManager: LocalStorageManager,
        ebookImporter: LocalEbookImporter,
        localLibrary: LocalLibraryStorageStore,
        preferences: LibraryDisplayPreferencesStore,
        readerArtifacts: ReaderArtifactsStore,
        downloadManager: BookDownloadManager,
        providerConnections: any ProviderConnectionAccessing,
        presentation: AppPresentationState,
        bookQuerying: any BookQuerying,
        bookWriting: any BookWriting,
        libraryCache: any DownloadLibraryCaching,
        clientCertificate: @escaping @Sendable (String) async -> URLCredential?
    ) throws {
        self.init(
            providerConnections: providerConnections, presentation: presentation,
            bookQuerying: bookQuerying, bookWriting: bookWriting, libraryCache: libraryCache,
            storageLocations: storage, defaults: defaults, storageManager: storageManager,
            ebookImporter: ebookImporter, localLibrary: localLibrary, preferences: preferences,
            readerArtifacts: readerArtifacts, downloadManager: downloadManager,
            queueStore: try UnifiedDownloadQueueStore(storage: storage), clientCertificate: clientCertificate
        )
    }

    func retire() async {
        guard !isRetired else { return }
        isRetired = true
        networkMonitor.cancel()
        maintenanceTask?.cancel()
        let downloads = Array(runningDownloads.values)
        downloads.forEach { $0.cancel() }
        let readerJobs = readerAssetOperations.values.map(\.task) + storytellerReadaloudCacheTasks.values.map(\.task)
        readerJobs.forEach { $0.cancel() }
        for index in tasks.indices where tasks[index].isActive {
            tasks[index].status = .paused
        }
        saveQueue()
        for session in [backgroundURLSession, foregroundURLSession].compactMap({ $0 }) {
            await withCheckedContinuation { continuation in
                invalidationContinuations[ObjectIdentifier(session)] = continuation
                session.invalidateAndCancel()
            }
        }
        await downloadManager.retire()
        for job in downloads { await job.value }
        for job in readerJobs { _ = try? await job.value }
        await maintenanceTask?.value
        activeURLTasks.removeAll()
        stalledResumeTasks.removeAll()
        runningDownloads.removeAll()
        runningDownloadIDs.removeAll()
        readerAssetOperations.removeAll()
        storytellerReadaloudCacheTasks.removeAll()
        saveQueue()
    }

    private func setupNetworkMonitor() {
        let stallMonitor = stallMonitor
        networkMonitor.pathUpdateHandler = { [weak self] path in
            let isAvailable = path.status == .satisfied
            let isExpensive = path.isExpensive
            stallMonitor.setOnline(isAvailable)
            Task { @MainActor [weak self] in
                guard let self, !self.isRetired else { return }
                self.isNetworkAvailable = isAvailable
                self.isOnCellular = isExpensive
                AppLogger.network.info("Network: available=\(isAvailable), cellular=\(isExpensive)")
            }
        }
        networkMonitor.start(queue: monitorQueue)

        AppLogger.network.info("Network monitor started, waiting for first update...")
    }

    private func removeAbandonedStagingDirectories() {
        guard runningDownloads.isEmpty, downloadManager.activeBookIds.isEmpty else { return }
        let root = storageManager.audiobooksDirectory
        let entries = (try? FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? []
        let retained = downloadManager.persistedStagingDirectoryNames
        for entry in entries where entry.lastPathComponent.hasPrefix(".enve-download-") && !retained.contains(entry.lastPathComponent) {
            try? FileManager.default.removeItem(at: entry)
        }
    }

    // Only background URLSession transfers outlive the process; every other restored active task lost its in-memory progress.
    /// Test seam for the background session's task list.
    var transferInventoryOverride: (@MainActor () async -> [URLSessionTask])?

    /// Re-attaches transfers the background session kept running across a relaunch to their queue entries, matching
    /// this profile's session and queue ids, so they count as live and their callbacks are accepted.
    func reconcileRestoredTransfers() async {
        guard !isRetired else { return }
        await downloadManager.restoreTransfers()
        guard !isRetired, !Task.isCancelled else { return }
        await finishBackgroundAudioResults()
        guard let session = backgroundURLSession ?? (tasks.contains(where: \.isActive) ? urlSession : nil) else {
            markRestoredTransfersReconciled()
            return
        }
        let inventory = if let transferInventoryOverride { await transferInventoryOverride() } else { await session.allTasks }
        guard !isRetired, !Task.isCancelled else { return }
        for urlTask in inventory {
            guard let downloadTask = urlTask as? URLSessionDownloadTask,
                downloadTask.state == .running || downloadTask.state == .suspended,
                let owner = Self.callbackOwner(of: downloadTask, in: session),
                activeURLTasks[owner.bookId] == nil,
                tasks.contains(where: { $0.id == owner.taskId && $0.bookId == owner.bookId && $0.isActive })
            else { continue }
            activeURLTasks[owner.bookId] = downloadTask
            registerAttempt(owner.attempt, for: owner.bookId)
            trackStalls(of: downloadTask, owner: owner)
        }
        markRestoredTransfersReconciled()
    }

    private func failInterruptedDownloads(_ restoredIds: Set<String>) async {
        await reconcileRestoredTransfers()
        guard !isRetired, !restoredIds.isEmpty else { return }
        for task in tasks where restoredIds.contains(task.id) && task.isActive && !hasLiveTransfer(forBookKey: task.bookId) {
            updateTask(task.id) {
                $0.status = .failed
                $0.progress = 0
                $0.bytesDownloaded = 0
                $0.errorMessage = "The download was interrupted."
            }
        }
    }

    private func loadQueue() {
        let restored = queueStore.load()
        guard !restored.isEmpty else { return }
        tasks = restored
        AppLogger.network.info("Loaded \(restored.count) download tasks from storage")
    }

    private func saveQueue() {
        queueStore.save(tasks)
    }

    private func updateTask(_ taskId: String, persist: Bool = true, update: (inout BookDownloadTask) -> Void) {
        guard !isRetired, let index = tasks.firstIndex(where: { $0.id == taskId }) else { return }

        var updatedTasks = tasks
        var task = updatedTasks[index]
        update(&task)
        task.updatedAt = Date()
        updatedTasks[index] = task
        tasks = updatedTasks

        if persist {
            saveQueue()
        }
    }

    private func shouldEmitProgressUpdate(taskId: String, progress: Double) -> Bool {
        let now = Date()
        if let last = lastProgressEmissionByTaskId[taskId] {
            let delta = abs(progress - last.progress)
            let elapsed = now.timeIntervalSince(last.time)
            if delta < minProgressDelta && elapsed < minProgressUpdateInterval {
                return false
            }
        }
        lastProgressEmissionByTaskId[taskId] = (now, progress)
        return true
    }

    func download(book: Book, overrideCellular: Bool = false) async {
        guard !isRetired else { return }
        lastError = nil

        let bookId = book.downloadKey

        let isSMBBook = book.source == .smb

        if !isSMBBook && book.mediaType != .ebook && storedCompleteAudio(for: book) {
            AppLogger.network.debug("Book already downloaded diagnosticID=\(diagnosticID(book.stableId))")
            return
        }

        tasks.removeAll { $0.bookId == bookId && ($0.status == .completed || $0.status == .failed || $0.status == .cancelled) }

        if tasks.contains(where: { $0.bookId == bookId && $0.isActive }), !hasLiveTransfer(forBookKey: bookId) {
            // A transfer restored after relaunch may not be attached yet; it is joined, not replaced.
            await reconcileRestoredTransfers()
            guard !isRetired, !Task.isCancelled else { return }
        }
        let hasActiveTaskEntry = tasks.contains(where: { $0.bookId == bookId && $0.isActive })
        if hasActiveTaskEntry, !hasLiveTransfer(forBookKey: bookId) {
            tasks.removeAll { $0.bookId == bookId && $0.isActive }
            AppLogger.network.debug("Removed stale active download task diagnosticID=\(diagnosticID(book.stableId))")
            // The stale entry counted as an active download, which hid finished files from the check above.
            if !isSMBBook && book.mediaType != .ebook && storedCompleteAudio(for: book) {
                saveQueue()
                return
            }
        }

        if tasks.contains(where: { $0.bookId == bookId && $0.isActive }) {
            AppLogger.network.debug("Book already in download queue diagnosticID=\(diagnosticID(book.stableId))")
            saveQueue()
            return
        }

        // A paused transfer of the same book resumes, keeping its bytes, instead of starting a duplicate at zero.
        if let paused = tasks.last(where: { $0.bookId == bookId && $0.status == .paused }) {
            saveQueue()
            await resume(taskId: paused.id, book: book)
            return
        }

        if isSMBBook {
            saveQueue()
        }

        let currentPath = networkMonitor.currentPath
        let networkAvailable = currentPath.status == .satisfied
        let onCellular = currentPath.isExpensive

        AppLogger.network.info("Network check at download: available=\(networkAvailable), cellular=\(onCellular)")

        if !networkAvailable {
            lastError = "No network connection"
            AppLogger.network.error("Cannot download: No network connection")
            return
        }

        if onCellular && !allowCellularDownloads && !overrideCellular {
            lastError = "Cellular downloads disabled in Settings"
            AppLogger.network.error("Cannot download: Cellular downloads disabled")
            return
        }

        isNetworkAvailable = networkAvailable
        isOnCellular = onCellular

        var task = BookDownloadTask.create(bookId: bookId, title: book.title, source: book.source)
        tasks.append(task)
        saveQueue()

        AppLogger.network.debug("Added to download queue diagnosticID=\(diagnosticID(book.stableId))")

        await startDownload(task: &task, book: book)
    }

    /// Whether this profile holds `book`'s complete audio and no download of it is still running.
    func hasCompleteAudio(for book: Book) -> Bool {
        !tasks.contains { $0.bookId == book.downloadKey && $0.isActive } && storedCompleteAudio(for: book)
    }

    /// A transfer is actually running or still being set up for the key, not merely listed as active. Restored
    /// background transfers count once `reconcileRestoredTransfers` re-attached them.
    func hasLiveTransfer(forBookKey bookId: String) -> Bool {
        activeURLTasks[bookId] != nil || downloadManager.activeBookIds.contains(bookId)
            || tasks.contains { $0.bookId == bookId && runningDownloads[$0.id] != nil }
    }

    /// Files under this book's own keys (canonical, provider-scoped, or a legacy key whose saved metadata names this
    /// book; never another connection's), with every track present for a multi-track book.
    private func storedCompleteAudio(for book: Book) -> Bool {
        (try? storageManager.completedAudiobookFiles(for: book)) != nil
    }

    func existingReaderAsset(for book: Book) -> URL? {
        if book.source == .storyteller, book.epub3Features?.hasMediaOverlay == true {
            return ebookImporter.resolveEbookForOverlay(book: book)
        }
        if book.epub3Features?.hasMediaOverlay == true,
            let readaloud = ebookImporter.resolveEbookForOverlay(book: book)
        {
            return readaloud
        }
        return ebookImporter.resolveExistingLocalEbookURL(for: book)
    }

    func prepareReaderAsset(
        for book: Book,
        onProgress: (@Sendable (Double) -> Void)? = nil
    ) async throws -> URL {
        guard !isRetired else { throw CancellationError() }
        if let sourceID = book.readAloudSourceStableId {
            guard let source = await bookQuerying.book(stableId: sourceID),
                source.mediaType == .ebook, source.readAloudSourceStableId == nil
            else { throw ProfileDownloadImportError.missingMedia }
            return try await prepareReaderAsset(for: source, onProgress: onProgress)
        }
        if book.source == .storyteller, book.epub3Features?.hasMediaOverlay == true {
            return try await ensureStorytellerReadaloudCached(for: book, onProgress: onProgress)
        }

        if let existing = existingReaderAsset(for: book) {
            return existing
        }

        guard book.mediaType == .ebook || book.hasAlternateFormat else {
            throw NSError(
                domain: "UnifiedDownloadService",
                code: -3,
                userInfo: [NSLocalizedDescriptionKey: "This book does not include a readable ebook format."]
            )
        }

        if let operation = readerAssetOperations[book.uniqueId] {
            return try await operation.task.value
        }

        guard let provider = providerConnections.capability(EbookDownloadProvider.self, for: book) else {
            throw DownloadError.missingCredentials("No active connection found for this server")
        }

        let operationId = UUID()
        let operation = Task<URL, Error> {

            let downloadedURL = try await provider.downloadEbook(for: book, onProgress: onProgress)
            try Task.checkCancellation()
            try Self.validateDownloadedEbook(downloadedURL)
            return downloadedURL
        }
        readerAssetOperations[book.uniqueId] = (operationId, operation)

        do {
            let assetURL = try await operation.value
            guard !isRetired else { throw CancellationError() }
            if readerAssetOperations[book.uniqueId]?.id == operationId {
                readerAssetOperations[book.uniqueId] = nil
            }
            return assetURL
        } catch {
            if readerAssetOperations[book.uniqueId]?.id == operationId {
                readerAssetOperations[book.uniqueId] = nil
            }
            throw error
        }
    }

    #if os(tvOS)
    func removeTVReadAlong(for book: Book) async throws {
        guard !isRetired, book.source == .storyteller, book.epub3Features?.hasMediaOverlay == true,
              !tasks.contains(where: { $0.bookId == book.downloadKey && $0.isActive }),
              storytellerReadaloudCacheTasks[book.uniqueId] == nil,
              let file = ebookImporter.cachedReadaloudEpub(forBookId: book.ebookStorageID)
        else { throw ProfileDownloadImportError.missingMedia }
        try FileManager.default.removeItem(at: file)
        await bookWriting.updateEbookFileURL(uniqueId: book.uniqueId, url: nil)
        libraryCache.applyStored(uniqueId: book.uniqueId) { $0.ebookFileURL = nil }
    }
    #endif

    func cancelReaderAssetPreparation(for book: Book) {
        readerAssetOperations[book.uniqueId]?.task.cancel()
        if !tasks.contains(where: { $0.bookId == book.downloadKey && $0.isActive }) {
            storytellerReadaloudCacheTasks[book.uniqueId]?.task.cancel()
        }
    }

    @discardableResult
    func ensureStorytellerReadaloudCached(
        for book: Book,
        provider suppliedProvider: StorytellerProvider? = nil,
        onProgress: (@Sendable (Double) -> Void)? = nil,
        prepareForOfflinePlayback: Bool = false
    ) async throws -> URL {
        guard !isRetired else { throw CancellationError() }
        guard book.source == .storyteller, book.epub3Features?.hasMediaOverlay == true else {
            throw NSError(
                domain: "UnifiedDownloadService",
                code: -1,
                userInfo: [
                    NSLocalizedDescriptionKey: "This Storyteller book is not a read-aloud EPUB."
                ]
            )
        }

        try await bookWriting.registerDownloadIfMissing(book)
        try Task.checkCancellation()
        guard !isRetired else { throw CancellationError() }

        let existingReadaloudURL = ebookImporter.resolveEbookForOverlay(book: book)
        #if os(tvOS)
            let hasExistingReadaloud = existingReadaloudURL.map { FileManager.default.fileExists(atPath: $0.path) } ?? false
        #else
            let hasExistingReadaloud: Bool
            if let existingReadaloudURL {
                hasExistingReadaloud = (try? await StorytellerReadaloudOfflinePrep.validate(epubURL: existingReadaloudURL)) != nil
            } else {
                hasExistingReadaloud = false
            }
        #endif
        if let existingURL = existingReadaloudURL, hasExistingReadaloud {
            try await persistStorytellerReadaloudBook(
                book,
                offlineURL: existingURL,
                prepareAudio: prepareForOfflinePlayback
            )
            return existingURL
        }

        let provider = suppliedProvider ?? (providerConnections.provider(for: book) as? StorytellerProvider)
        guard let provider else {
            throw DownloadError.missingCredentials("No active Storyteller connection found")
        }

        let cacheTask: Task<URL, Error>
        let cacheTaskId: UUID
        if let inFlight = storytellerReadaloudCacheTasks[book.uniqueId] {
            cacheTask = inFlight.task
            cacheTaskId = inFlight.id
        } else {
            cacheTaskId = UUID()
            cacheTask = Task {

                let cachedURL = try await provider.downloadReadaloud(for: book, onProgress: onProgress)
                try Task.checkCancellation()
                try Self.validateDownloadedEbook(cachedURL)
                return cachedURL
            }
            storytellerReadaloudCacheTasks[book.uniqueId] = (cacheTaskId, cacheTask)
        }
        let offlineURL: URL
        do {
            offlineURL = try await cacheTask.value
            guard !isRetired else { throw CancellationError() }
            if storytellerReadaloudCacheTasks[book.uniqueId]?.id == cacheTaskId {
                storytellerReadaloudCacheTasks[book.uniqueId] = nil
            }
        } catch {
            if storytellerReadaloudCacheTasks[book.uniqueId]?.id == cacheTaskId {
                storytellerReadaloudCacheTasks[book.uniqueId] = nil
            }
            throw error
        }
        try await persistStorytellerReadaloudBook(
            book,
            offlineURL: offlineURL,
            prepareAudio: prepareForOfflinePlayback
        )
        return offlineURL
    }

    func pause(taskId: String) {
        guard let task = tasks.first(where: { $0.id == taskId }),
            task.isActive
        else { return }

        let bookId = task.bookId
        updateTask(taskId) { $0.status = .paused }
        runningDownloads[taskId]?.cancel()
        downloadManager.cancelDownload(bookId: bookId)
        if let urlTask = activeURLTasks[bookId] {
            stallMonitor.stopTracking(urlTask)
            let produced = Task<Data?, Never> {
                await withCheckedContinuation { continuation in
                    urlTask.cancel { continuation.resume(returning: $0) }
                }
            }
            pendingPauses[bookId] = produced
            Task { @MainActor [weak self] in
                let data = await produced.value
                guard let self else { return }
                if self.pendingPauses[bookId] == produced { self.pendingPauses[bookId] = nil }
                // A transfer started since then owns the key; this callback must not touch it.
                guard self.activeURLTasks[bookId] === urlTask else { return }
                self.activeURLTasks.removeValue(forKey: bookId)
                if let data, self.tasks.contains(where: { $0.id == taskId && $0.status == .paused }) { self.resumeData[bookId] = data }
                AppLogger.network.debug("Paused download diagnosticID=\(self.diagnosticID(bookId))")
            }
        } else {
            updateTask(taskId) { $0.status = .paused }
        }
    }

    func resume(taskId: String, book: Book) async {
        guard !isRetired else { return }
        guard let task = tasks.first(where: { $0.id == taskId }),
            task.status == .paused
        else { return }

        if let reason = downloadBlockedReason {
            lastError = reason
            return
        }

        // A pause still producing its resume data finishes first, so a quick resume continues from those bytes.
        if let pending = pendingPauses.removeValue(forKey: task.bookId) {
            let data = await pending.value
            guard !isRetired, tasks.contains(where: { $0.id == taskId && $0.status == .paused }) else { return }
            if let data { resumeData[task.bookId] = data }
        }
        updateTask(taskId) { $0.status = .queued }

        var mutableTask = task
        await startDownload(task: &mutableTask, book: book)
    }

    func cancel(taskId: String) {
        guard let task = tasks.first(where: { $0.id == taskId }) else { return }
        updateTask(taskId) { $0.status = .cancelled }
        runningDownloads[taskId]?.cancel()

        if let urlTask = activeURLTasks[task.bookId] {
            stallMonitor.stopTracking(urlTask)
            urlTask.cancel()
            activeURLTasks.removeValue(forKey: task.bookId)
        }

        downloadManager.cancelDownload(bookId: task.bookId)

        resumeData.removeValue(forKey: task.bookId)
        stalledResumeTasks.removeValue(forKey: task.bookId)

        updateTask(taskId) { $0.status = .cancelled }

        AppLogger.network.debug("Cancelled download diagnosticID=\(diagnosticID(task.bookId))")
    }

    func remove(taskId: String) {
        cancel(taskId: taskId)
        tasks.removeAll { $0.id == taskId }
        saveQueue()
    }

    func clearCompleted() {
        tasks.removeAll { $0.status == .completed || $0.status == .cancelled }
        saveQueue()
    }

    func reassignInactiveDownloadTasks(fromBookId oldId: String, toBookId newId: String) {
        var updated = tasks
        var didChange = false
        for index in updated.indices where updated[index].bookId == oldId && !updated[index].isActive {
            let task = updated[index]
            updated[index] = BookDownloadTask(
                id: task.id,
                bookId: newId,
                title: task.title,
                source: task.source,
                status: task.status,
                progress: task.progress,
                bytesDownloaded: task.bytesDownloaded,
                totalBytes: task.totalBytes,
                errorMessage: task.errorMessage,
                createdAt: task.createdAt,
                updatedAt: task.updatedAt
            )
            didChange = true
        }
        guard didChange else { return }
        tasks = updated
        saveQueue()
    }

    func retry(taskId: String, book: Book) async {
        guard !isRetired else { return }
        guard let task = tasks.first(where: { $0.id == taskId }),
            task.status == .failed
        else { return }
        if let reason = downloadBlockedReason {
            lastError = reason
            return
        }

        if let pending = stalledResumeTasks[task.bookId] {
            let data = await pending.value
            guard !isRetired, stalledResumeTasks[task.bookId] == pending,
                tasks.contains(where: { $0.id == taskId && $0.status == .failed })
            else { return }
            stalledResumeTasks[task.bookId] = nil
            if let data { resumeData[task.bookId] = data }
        } else {
            resumeData.removeValue(forKey: task.bookId)
        }

        updateTask(taskId) {
            $0.status = .queued
            $0.progress = 0
            $0.bytesDownloaded = 0
            $0.errorMessage = nil
        }

        var mutableTask = task
        await startDownload(task: &mutableTask, book: book)
    }

    func deleteDownload(book: Book) async {
        guard !isRetired else { return }
        if book.mediaType == .ebook {
            do {
                if book.source == .local, book.backendId == "profile-imports" {
                    let root = ebookImporter.localEbooksRoot
                    let directory = root.appendingPathComponent(book.id, isDirectory: true)
                    try LocalStorageManager.validateImportPath(directory, within: root)
                    if FileManager.default.fileExists(atPath: directory.path) { try FileManager.default.removeItem(at: directory) }
                } else if book.source != .local {
                    try ebookImporter.deleteRemoteEbookArtifacts(for: book)
                    if book.ebookFileURL != nil {
                        try ebookImporter.deleteRecordedLegacyEbook(for: book, otherBooks: await bookQuerying.allBooks())
                    }
                    ebookImporter.removeReadaloudCache(forBookId: book.ebookStorageID, stableId: book.stableId)
                } else { return }
                await bookWriting.updateEbookFileURL(uniqueId: book.uniqueId, url: nil)
                libraryCache.applyStored(uniqueId: book.uniqueId) { $0.ebookFileURL = nil }
            } catch {
                lastError = error.localizedDescription
                return
            }
        }
        await deleteDownloads(bookIds: storageManager.ownedCandidateBookIds(for: book))
    }

    func deleteDownload(bookId: String) async {
        await deleteDownloads(bookIds: [bookId])
    }

    private func deleteDownloads(bookIds: [String]) async {
        let bookIds = Set(bookIds)
        let taskIds = tasks.filter { bookIds.contains($0.bookId) }.map(\.id)
        for taskId in taskIds {
            remove(taskId: taskId)
        }
        tasks.removeAll { bookIds.contains($0.bookId) }
        saveQueue()

        for session in [backgroundURLSession, foregroundURLSession].compactMap({ $0 }) {
            let sessionTasks = await session.allTasks
            for sessionTask in sessionTasks {
                guard let description = sessionTask.taskDescription else { continue }
                let parts = description.split(separator: "|", maxSplits: 1)
                guard parts.count == 2, bookIds.contains(String(parts[1])) else { continue }
                sessionTask.cancel()
            }
        }

        for bookId in bookIds {
            activeURLTasks.removeValue(forKey: bookId)?.cancel()
            downloadManager.cancelDownload(bookId: bookId)
            downloadManager.clearState(bookId: bookId)
        }

        await Task.detached(priority: .utility) { [storageManager] in
            for bookId in bookIds {
                _ = await storageManager.deleteAudiobook(bookId)
            }
        }.value

        openBookIds.subtract(bookIds)
        NotificationCenter.default.post(name: .localLibraryUpdated, object: nil)
        NotificationCenter.default.post(name: .bookStoreDidChange, object: nil)
    }

    func downloadFileCopy(bookId: String, title: String, sourceURL: URL, securityScopedRootURL: URL? = nil) async {
        guard !isRetired else { return }
        if storageManager.isAudiobookDownloaded(bookId) {
            return
        }

        tasks.removeAll { $0.bookId == bookId && ($0.status == .completed || $0.status == .failed || $0.status == .cancelled) }
        if tasks.contains(where: { $0.bookId == bookId && $0.isActive }) {
            return
        }

        let task = BookDownloadTask.create(bookId: bookId, title: title, source: .local)
        tasks.append(task)
        saveQueue()
        updateTask(task.id) { $0.status = .downloading }

        await downloadManager.startFileCopyDownload(
            bookId: bookId,
            sourceURL: sourceURL,
            securityScopedRootURL: securityScopedRootURL
        )
        await monitorExternalDownload(taskId: task.id, bookId: bookId)
    }

    func cleanupFailedDownloads() async {
        let prefs = preferences.loadPreferences()
        guard prefs.autoDeleteFailedDownloads else { return }

        let cutoff = Date().addingTimeInterval(-7 * 24 * 60 * 60)

        let oldFailedTasks = tasks.filter {
            $0.status == .failed && $0.updatedAt < cutoff
        }

        for task in oldFailedTasks {
            AppLogger.network.debug("Auto-cleaning failed download diagnosticID=\(diagnosticID(task.bookId))")
            remove(taskId: task.id)
        }
    }

    func checkStorageLimit() async {
        let prefs = preferences.loadPreferences()
        guard prefs.storageLimitEnabled else { return }

        let limitBytes = Int64(prefs.storageLimitGB) * 1024 * 1024 * 1024

        let currentUsage = storageManager.totalDownloadedMediaSize()

        if currentUsage > limitBytes {
            AppLogger.network.info(
                "Storage limit exceeded: \(ByteCountFormatter.string(fromByteCount: currentUsage, countStyle: .file)) > \(ByteCountFormatter.string(fromByteCount: limitBytes, countStyle: .file))"
            )

            let allBooks = storageManager.getOldestDownloadedBookIds()
            var bytesToFre = currentUsage - limitBytes

            for (bookId, _) in allBooks {
                if bytesToFre <= 0 || isRetired || Task.isCancelled { break }
                guard !openBookIds.contains(bookId), !downloadManager.activity.isActive(bookId) else { continue }

                let size = storageManager.sizeOfAudiobook(bookId)
                if storageManager.deleteAudiobook(bookId) {
                    bytesToFre -= size
                    AppLogger.network.info(
                        "Storage limit auto-clean diagnosticID=\(DiagnosticLogSanitizer.identifier(for: bookId)) bytes=\(size)"
                    )

                    await MainActor.run {
                        self.removeTaskForBook(bookId)
                    }
                }
            }

            if bytesToFre > 0 {
                let ebookBooks = await bookQuerying.allBooks().filter { book in
                    book.mediaType == .ebook && completedTasks.contains { $0.bookId == book.downloadKey }
                }.sorted { $0.lastUpdate < $1.lastUpdate }
                for book in ebookBooks {
                    if bytesToFre <= 0 || isRetired || Task.isCancelled { break }
                    guard !storageManager.hasActiveDownload(for: book), !openBookIds.contains(book.downloadKey) else { continue }
                    let before = storageManager.totalEbookSize()
                    await deleteDownload(book: book)
                    bytesToFre -= max(0, before - storageManager.totalEbookSize())
                }
            }
            NotificationCenter.default.post(name: .localLibraryUpdated, object: nil)
        }
    }

    private func removeTaskForBook(_ bookId: String) {
        if let task = tasks.first(where: { $0.bookId == bookId }) {
            remove(taskId: task.id)
        }
    }

    private var openBookIds: Set<String> = []

    private func startDownload(task: inout BookDownloadTask, book: Book) async {
        guard !isRetired else { return }
        let downloadTask = task
        let operationID = UUID()
        runningDownloadIDs[task.id] = operationID
        let operation = Task { await executeDownload(task: downloadTask, book: book, operationID: operationID) }
        runningDownloads[task.id] = operation
        await operation.value
        if runningDownloadIDs[task.id] == operationID {
            runningDownloads.removeValue(forKey: task.id)
            runningDownloadIDs.removeValue(forKey: task.id)
        }
    }

    private func executeDownload(task: BookDownloadTask, book: Book, operationID: UUID) async {
        guard runningDownloadIDs[task.id] == operationID, !Task.isCancelled,
            tasks.contains(where: { $0.id == task.id && $0.status == .queued }) else { return }
        updateTask(task.id) { $0.status = .downloading }

        do {
            let plan = try downloadPlans.plan(for: book)
            try await plan.execute(using: self, task: task, book: book)

            while runningDownloadIDs[task.id] == operationID,
                tasks.contains(where: { $0.id == task.id && $0.status == .downloading }) {
                try Task.checkCancellation()
                try await Task.sleep(for: .milliseconds(100))
            }
            try Task.checkCancellation()
            guard runningDownloadIDs[task.id] == operationID,
                tasks.contains(where: { $0.id == task.id && $0.status == .completed }) else { return }
            await cacheAssetsForOffline(book: book)

        } catch is CancellationError {
            guard !isRetired, runningDownloadIDs[task.id] == operationID,
                tasks.contains(where: { $0.id == task.id && $0.status == .downloading }) else { return }
            updateTask(task.id) {
                $0.status = .cancelled
                $0.errorMessage = nil
            }
            AppLogger.network.debug("Download cancelled diagnosticID=\(diagnosticID(book.stableId))")
        } catch {
            guard !isRetired, runningDownloadIDs[task.id] == operationID,
                tasks.contains(where: { $0.id == task.id && $0.status == .downloading }) else { return }
            if Task.isCancelled || Self.isCancellationError(error) {
                updateTask(task.id) {
                    $0.status = .cancelled
                    $0.errorMessage = nil
                }
                AppLogger.network.debug("Download cancelled diagnosticID=\(diagnosticID(book.stableId))")
                return
            }
            updateTask(task.id) {
                $0.status = .failed
                $0.errorMessage = error.localizedDescription
            }
            lastError = error.localizedDescription
            NotificationCenter.default.post(name: Self.downloadFailedNotification, object: task.bookId)
            AppLogger.network.error("Download failed: \(error.localizedDescription)")
            let errorMessage = error.localizedDescription
            let bookTitle = book.title
            await MainActor.run {
                presentation.presentError(
                    title: "Download Failed",
                    message: "\(bookTitle): \(errorMessage)"
                )
            }
        }
    }

    private static func isCancellationError(_ error: Error) -> Bool {
        if error is CancellationError {
            return true
        }
        let nsError = error as NSError
        return (nsError.domain == NSURLErrorDomain && nsError.code == NSURLErrorCancelled)
            || (error as? URLError)?.code == .cancelled
    }

    func downloadFromLocalOrPodcast(task: BookDownloadTask, book: Book) async throws {
        if book.isPodcastEpisode, let remoteURL = resolveRemotePodcastURL(for: book) {
            try await downloadFromRemotePodcastURL(task: task, book: book, remoteURL: remoteURL)
        } else {
            try await downloadFromLocal(task: task, book: book)
        }
    }

    private static func validateDownloadedEbook(_ url: URL) throws {
        guard EbookFormat.from(fileExtension: url.pathExtension) != nil else {
            try? FileManager.default.removeItem(at: url)
            throw NSError(
                domain: "UnifiedDownloadService",
                code: -4,
                userInfo: [
                    NSLocalizedDescriptionKey: "The server did not return a supported ebook file."
                ]
            )
        }
        if EbookFormat.from(fileExtension: url.pathExtension) == .epub,
            !isStructurallyValidZip(url)
        {
            try? FileManager.default.removeItem(at: url)
            throw NSError(
                domain: "UnifiedDownloadService",
                code: -5,
                userInfo: [
                    NSLocalizedDescriptionKey:
                        "The downloaded EPUB is incomplete or damaged. Check the server and try again."
                ]
            )
        }
    }

    private static func isStructurallyValidZip(_ url: URL) -> Bool {
        guard let handle = try? FileHandle(forReadingFrom: url) else { return false }
        defer { try? handle.close() }
        guard let length = try? handle.seekToEnd(), length >= 22 else { return false }
        try? handle.seek(toOffset: 0)
        guard let header = try? handle.read(upToCount: 2), header == Data([0x50, 0x4B]) else {
            return false
        }
        let tailLength = min(length, 65_557)
        try? handle.seek(toOffset: length - tailLength)
        guard let tail = try? handle.read(upToCount: Int(tailLength)), tail.count == Int(tailLength) else {
            return false
        }
        var index = tail.count - 4
        while index >= 0 {
            if tail[index] == 0x50, tail[index + 1] == 0x4B, tail[index + 2] == 0x05, tail[index + 3] == 0x06 {
                return true
            }
            index -= 1
        }
        return false
    }

    func downloadFromAudiobookshelf(task: BookDownloadTask, book: Book) async throws {
        guard let backend = await resolveAudiobookshelfBackend(for: book),
            let token = backend.token, !token.isEmpty
        else { throw DownloadError.missingCredentials("Audiobookshelf is not configured.") }

        var inos = book.audioFileInos ?? []
        if inos.isEmpty, book.isPodcastEpisode, let ino = book.audioFileIno { inos = [ino] }
        if inos.isEmpty {
            let item = try await audiobookshelfService.getLibraryItem(id: book.partKey ?? book.id, backend: backend, expanded: true)
            guard let files = item.media?.audioFiles, !files.isEmpty else { throw DownloadError.fileNotFound }
            inos = files.compactMap(\.ino)
            guard inos.count == files.count else { throw DownloadError.fileNotFound }
        }
        let base = backend.url.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let itemID = book.partKey ?? book.id
        let requests: [(request: URLRequest, mimeType: String?)] = try inos.map { ino in
            guard let url = URL(string: "\(base)/api/items/\(itemID)/file/\(ino)/download?token=\(token)") else {
                throw DownloadError.invalidURL
            }
            var request = URLRequest(url: url)
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            return (request, nil)
        }
        try await startManagedAudioDownload(task: task, requests: requests)
    }

    private func resolveAudiobookshelfBackend(for book: Book) async -> BackendConfig? {
        let enabled = providerConnections.allBackends()
            .filter { $0.type == .audiobookshelf && $0.enabled }

        AppLogger.network.info("[ABS Backend] Looking for backend, found \(enabled.count) enabled ABS backends")
        AppLogger.network.info(
            "[ABS Backend] bookDiagnosticID=\(diagnosticID(book.stableId)) hasBackendId=\(book.backendId != nil) hasLibraryId=\(!book.libraryId.isEmpty)"
        )

        if let backendId = book.backendId, !backendId.isEmpty {
            AppLogger.network.debug("[ABS Backend] Book has backend identifier")
            if let match = enabled.first(where: { $0.id.lowercased() == backendId.lowercased() }) {
                AppLogger.network.info("[ABS Backend] Matched by backendId")
                return match
            }

            if let match = providerConnections.backend(id: backendId) {
                AppLogger.network.info("[ABS Backend] Matched via AppState.findBackend")
                return match
            }
        }

        let libraryId = book.libraryId.isEmpty ? nil : book.libraryId
        if let libraryId = libraryId {
            AppLogger.network.debug("[ABS Backend] Trying selected library match")

            for backend in enabled {
                let selectedLibs = backend.selectedLibraryIds ?? []
                if selectedLibs.contains(libraryId) {
                    AppLogger.network.debug("[ABS Backend] Matched by selected libraries")
                    return backend
                }
            }

            if let libraryName = book.libraryName {
                let components = libraryName.split(separator: "_")
                if components.count >= 2, let potentialBackendId = components.first {
                    let backendIdStr = String(potentialBackendId)
                    if let match = enabled.first(where: { $0.id.lowercased() == backendIdStr.lowercased() }) {
                        AppLogger.network.info("[ABS Backend] Matched by libraryName pattern")
                        return match
                    }
                }
            }

            let components = libraryId.split(separator: "_")
            if components.count >= 2, let potentialBackendId = components.first {
                let backendIdStr = String(potentialBackendId)
                if let match = enabled.first(where: { $0.id.lowercased() == backendIdStr.lowercased() }) {
                    AppLogger.network.info("[ABS Backend] Matched by libraryId pattern")
                    return match
                }
            }
        }

        if enabled.count == 1 {
            AppLogger.network.debug("[ABS Backend] Using only available backend")
            return enabled.first
        }

        if enabled.count > 1 {
            let itemId = book.partKey ?? book.id
            AppLogger.network.debug("[ABS Backend] Probing backends for bookDiagnosticID=\(diagnosticID(book.stableId))")

            for backend in enabled {
                do {
                    let _ = try await audiobookshelfService.getLibraryItem(id: itemId, backend: backend)
                    AppLogger.network.debug("[ABS Backend] Found item")
                    return backend
                } catch {
                    AppLogger.network.debug("[ABS Backend] Item probe failed: \(error.localizedDescription)")
                    continue
                }
            }

            AppLogger.network.warning("[ABS Backend] Query failed for all backends; using first available")
            return enabled.first
        }

        if let legacyABSBackend { return legacyABSBackend }

        if let first = enabled.first {
            AppLogger.network.debug("[ABS Backend] Using first available backend")
            return first
        }

        AppLogger.network.info("[ABS Backend] No backend found")
        return nil
    }

    func downloadFromRealDebrid(task: BookDownloadTask, book: Book) async throws {
        let tracks = book.audioTracks ?? []
        guard let first = tracks.first, let contentUrl = first.contentUrl, let url = URL(string: contentUrl) else {
            throw DownloadError.invalidURL
        }
        let relatedArchiveBooks = await realDebridArchiveBooks(for: book, archiveURL: contentUrl)

        let uniqueURLs = Set(tracks.compactMap(\.contentUrl))
        let isArchiveBundle = uniqueURLs.count == 1 && tracks.count > 1

        if isArchiveBundle || tracks.count <= 1 {
            try await rawHTTP11Download(
                taskId: task.id,
                bookId: task.bookId,
                url: url,
                headers: [:],
                realDebridArchiveBooks: relatedArchiveBooks
            )
        } else {
            try await downloadMultipleRemoteFiles(task: task, tracks: tracks, headers: [:])
        }
    }

    func rawHTTP11Download(
        taskId: String,
        bookId: String,
        url: URL,
        headers: [String: String],
        realDebridArchiveBooks: [Book]? = nil
    ) async throws {
        let destinationDir = try destinations.prepareBookDirectory(for: bookId)

        let ext = url.pathExtension.isEmpty ? "m4b" : url.pathExtension.lowercased()
        let finalURL = DownloadDestinationFileSystem.chapterFile(in: destinationDir, index: 0, fileExtension: ext)
        let tempURL = finalURL.appendingPathExtension("tmp")

        try? FileManager.default.removeItem(at: tempURL)
        try? FileManager.default.removeItem(at: finalURL)

        AppLogger.network.debug("Started raw HTTP download diagnosticID=\(diagnosticID(bookId))")

        let downloader = HTTP11FileDownloader(url: url, headers: headers, tempFileURL: tempURL)
        defer { downloader.cancel() }
        downloader.start()

        while !Task.isCancelled && !isRetired {
            try await Task.sleep(nanoseconds: 500_000_000)

            if let dlError = downloader.error {
                downloader.cancel()
                try? FileManager.default.removeItem(at: tempURL)
                throw dlError
            }

            let written = downloader.bytesWritten
            let expected = downloader.expectedLength

            let progress = expected > 0 ? Double(written) / Double(expected) : 0
            let total = expected > 0 ? expected : written

            await MainActor.run { [weak self] in
                self?.updateTask(taskId, persist: false) {
                    $0.progress = progress
                    $0.bytesDownloaded = written
                    $0.totalBytes = total
                }
            }

            if downloader.isComplete {
                break
            }
        }

        try Task.checkCancellation()
        guard !isRetired else { throw CancellationError() }
        if let dlError = downloader.error {
            try? FileManager.default.removeItem(at: tempURL)
            throw dlError
        }

        downloader.closeFile()

        let bytesWritten = downloader.bytesWritten
        guard bytesWritten > 0 else {
            try? FileManager.default.removeItem(at: tempURL)
            throw DownloadError.missingCredentials("Downloaded 0 bytes")
        }

        try DownloadDestinationFileSystem.replaceItem(at: finalURL, with: tempURL)

        AppLogger.network.debug("HTTP download completed diagnosticID=\(diagnosticID(bookId)) bytes=\(bytesWritten)")

        if ext == "zip" || DownloadArchiveFileSystem.isZipFile(at: finalURL) {
            try await DownloadArchiveFileSystem.extractZip(at: finalURL, to: destinationDir)
        } else if ext == "rar" || DownloadArchiveFileSystem.isRarFile(at: finalURL) {
            AppLogger.network.debug("RAR archive detected diagnosticID=\(diagnosticID(bookId)); extracting")
            if let realDebridArchiveBooks, !realDebridArchiveBooks.isEmpty {
                // Keep the archive outside book directories while distribution clears each destination.
                let staged = try DownloadArchiveFileSystem.stageForDistribution(at: finalURL)
                defer { staged.discard() }
                await distributeRealDebridArchive(from: staged.url, books: realDebridArchiveBooks)
            } else {
                let extracted = try DownloadArchiveFileSystem.extractRar(at: finalURL, to: destinationDir)
                AppLogger.network.debug("Extracted RAR audio files count=\(extracted.count)")
            }
        }

        await MainActor.run { [weak self] in
            self?.updateTask(taskId) {
                $0.status = .completed
                $0.progress = 1.0
            }
            self?.activeURLTasks.removeValue(forKey: bookId)
            self?.expectedBytesByTaskId.removeValue(forKey: taskId)
            self?.downloadManager.markAsCompleted(bookId: bookId)
            NotificationCenter.default.post(name: UnifiedDownloadService.downloadCompletedNotification, object: bookId)
        }
    }

    private func distributeRealDebridArchive(from rarURL: URL, books: [Book]) async {
        let uniqueBooks = Dictionary(grouping: books, by: \.downloadKey).compactMap { $0.value.first }

        for bundleBook in uniqueBooks {
            let destinationDir = destinations.bookDirectory(for: bundleBook.downloadKey)
            let selection = realDebridArchiveSelection(for: bundleBook)

            do {
                try destinations.removeBookDirectory(for: bundleBook.downloadKey)

                let extracted = try RARExtractor.extractAudioFiles(
                    from: rarURL,
                    to: destinationDir,
                    selection: selection,
                    removeArchiveAfterExtraction: false
                )

                guard !extracted.isEmpty else { continue }

                AppLogger.network.debug("Routed \(extracted.count) extracted files diagnosticID=\(diagnosticID(bundleBook.stableId))")
                downloadManager.markAsCompleted(bookId: bundleBook.downloadKey)
                NotificationCenter.default.post(name: Self.downloadCompletedNotification, object: bundleBook.downloadKey)
                await refreshOfflineMetadataFromDownloadedFiles(book: bundleBook, bookId: bundleBook.downloadKey)
            } catch {
                AppLogger.network.error("Failed to route Real-Debrid archive diagnosticID=\(diagnosticID(bundleBook.stableId)): \(error.localizedDescription)")
            }
        }
    }

    private func realDebridArchiveBooks(for book: Book, archiveURL: String) async -> [Book] {
        guard book.source == .realdebrid else { return [book] }

        let providerBooks = await bookQuerying.books(source: Book.BookSource.realdebrid.rawValue, providerId: book.providerId)
        let matched = providerBooks.filter { candidate in
            guard candidate.source == .realdebrid else { return false }
            guard candidate.providerId == book.providerId else { return false }
            guard candidate.libraryId == book.libraryId else { return false }
            return (candidate.audioTracks ?? []).contains { $0.contentUrl == archiveURL }
        }

        if matched.isEmpty {
            return [book]
        }

        if matched.contains(where: { $0.downloadKey == book.downloadKey }) {
            return matched
        }

        return matched + [book]
    }

    private func realDebridArchiveSelection(for book: Book) -> RARExtractor.ExtractionSelection? {
        guard book.source == .realdebrid else { return nil }

        let normalizedTrackPaths = Set(
            (book.audioTracks ?? []).compactMap { track in
                normalizeArchivePath(track.filePath)
            }
        )

        let trackFolderNames = Set(
            (book.audioTracks ?? []).compactMap { track in
                archiveFolderName(from: track.filePath)
            }
        )

        let fallbackFolderNames = Set(
            [
                archiveFolderName(from: book.filePath),
                normalizeArchiveComponent(book.filePath),
                normalizeArchiveComponent(book.title),
            ].compactMap { $0 }
        )

        let fileBaseNames = Set(
            (book.audioTracks ?? []).compactMap { track in
                guard let filePath = track.filePath else { return nil }
                let normalized = normalizeArchivePath(Optional(filePath)) ?? ""
                guard !normalized.isEmpty else { return nil }
                let lastPathComponent = (normalized as NSString).lastPathComponent
                return (lastPathComponent as NSString).deletingPathExtension.lowercased()
            } + [normalizeArchiveComponent(book.title)].compactMap { $0 }
        )

        let selection = RARExtractor.ExtractionSelection(
            filePaths: normalizedTrackPaths,
            folderNames: trackFolderNames.union(fallbackFolderNames),
            fileBaseNames: fileBaseNames
        )

        return selection.isEmpty ? nil : selection
    }

    private func normalizeArchivePath(_ value: String?) -> String? {
        guard let value else { return nil }
        let normalized =
            value
            .replacingOccurrences(of: "\\", with: "/")
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            .lowercased()
        return normalized.isEmpty ? nil : normalized
    }

    private func archiveFolderName(from value: String?) -> String? {
        guard let normalized = normalizeArchivePath(value) else { return nil }
        let directory = (normalized as NSString).deletingLastPathComponent
        guard !directory.isEmpty, directory != "." else {
            if normalized.contains("/") {
                return (normalized as NSString).lastPathComponent.lowercased()
            }
            return nil
        }
        return (directory as NSString).lastPathComponent.lowercased()
    }

    private func normalizeArchiveComponent(_ value: String?) -> String? {
        guard let value else { return nil }
        let normalized = value.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return normalized.isEmpty ? nil : normalized
    }

    func downloadMultipleRemoteFiles(task: BookDownloadTask, tracks: [AudioTrack], headers: [String: String]) async throws {
        let requests: [(request: URLRequest, mimeType: String?)] = try tracks.map { track in
            guard let contentURL = track.contentUrl, let url = URL(string: contentURL) else { throw DownloadError.invalidURL }
            var request = URLRequest(url: url)
            headers.forEach { request.setValue($0.value, forHTTPHeaderField: $0.key) }
            request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
            request.setValue("Enve/1.0", forHTTPHeaderField: "User-Agent")
            return (request, nil)
        }
        try await startManagedAudioDownload(task: task, requests: requests)
    }

    func downloadFromSMB(task: BookDownloadTask, book: Book) async throws {
        guard let smbLibrary else {
            throw DownloadError.missingCredentials("This SMB source is not configured for this profile")
        }
        guard let sourceId = book.backendId else {
            throw DownloadError.missingCredentials("SMB source not found")
        }

        let sources = await smbLibrary.getSources()
        guard let source = sources.first(where: { $0.id == sourceId }) else {
            throw DownloadError.missingCredentials("SMB source not configured")
        }

        guard let password = await smbLibrary.getPassword(for: sourceId) else {
            throw DownloadError.missingCredentials("SMB password not found")
        }

        let smbBooks = await smbLibrary.getBooks(for: sourceId)
        guard let smbBook = smbBooks.first(where: { $0.id == book.id }) else {
            throw DownloadError.fileNotFound
        }

        let taskId = task.id
        let bookId = task.bookId

        await MainActor.run {
            downloadManager.clearCompletedState(bookId: bookId)
        }

        AppLogger.network.debug("[SMB Download] Starting diagnosticID=\(diagnosticID(book.stableId))")

        let monitorTask = Task {
            while !Task.isCancelled && !isRetired {
                try? await Task.sleep(nanoseconds: 1_000_000_000)

                let isCompleted = await MainActor.run {
                    downloadManager.completedBookIds.contains(bookId)
                }
                if isCompleted {
                    self.updateTask(taskId) {
                        $0.status = .completed
                        $0.progress = 1.0
                    }
                    AppLogger.network.debug("[SMB Download] Completed diagnosticID=\(diagnosticID(bookId))")
                    NotificationCenter.default.post(name: Self.downloadCompletedNotification, object: bookId)
                    return
                }

                let isActive = await MainActor.run {
                    downloadManager.activeBookIds.contains(bookId)
                }
                if !isActive {
                    if let error = await MainActor.run(body: { downloadManager.lastErrorByBookId[bookId] }) {
                        AppLogger.network.error("[SMB Download] Failed diagnosticID=\(diagnosticID(bookId)): \(error)")
                        self.updateTask(taskId) {
                            $0.status = .failed
                            $0.errorMessage = error
                        }
                        return
                    }

                    let finalCheck = await MainActor.run {
                        downloadManager.completedBookIds.contains(bookId)
                    }
                    if finalCheck {
                        self.updateTask(taskId) {
                            $0.status = .completed
                            $0.progress = 1.0
                        }
                        AppLogger.network.debug("[SMB Download] Completed on final check diagnosticID=\(diagnosticID(bookId))")
                        NotificationCenter.default.post(name: Self.downloadCompletedNotification, object: bookId)
                        return
                    }

                    AppLogger.network.error("[SMB Download] Stopped unexpectedly diagnosticID=\(diagnosticID(bookId))")
                    return
                }

                let progress = await MainActor.run {
                    downloadManager.progressByBookId[bookId] ?? 0
                }
                if self.shouldEmitProgressUpdate(taskId: taskId, progress: progress) {
                    self.updateTask(taskId, persist: false) { $0.progress = progress }
                }
            }
        }

        await downloadManager.startSMBDownload(
            bookId: bookId,
            smbBook: smbBook,
            source: source,
            password: password
        )

        await monitorTask.value
    }

    func downloadEbookViaProvider(task: BookDownloadTask, book: Book) async throws {
        guard let provider = providerConnections.capability(EbookDownloadProvider.self, for: book) else {
            throw DownloadError.missingCredentials("No active connection found for this server")
        }
        // Completion only updates a stored row, so a book first seen here is stored before the transfer.
        try await bookWriting.registerDownloadIfMissing(book)
        try Task.checkCancellation()
        guard !isRetired else { throw CancellationError() }

        let taskId = task.id
        let downloadedURL = try await provider.downloadEbook(
            for: book,
            onProgress: { [weak self] progress in
                DispatchQueue.main.async { [weak self] in
                    self?.updateTask(taskId, persist: false) {
                        $0.progress = progress
                    }
                }
            }
        )
        try Task.checkCancellation()
        try Self.validateDownloadedEbook(downloadedURL)

        let offlineURL = try ebookImporter.persistRemoteEbookForOffline(
            from: downloadedURL,
            preferredFilename: downloadedURL.lastPathComponent,
            bookIdentifier: book.ebookStorageID
        )
        try Task.checkCancellation()

        #if os(iOS)
        let features = EbookFormat.from(fileExtension: offlineURL.pathExtension) == .epub
            ? await EPUB3SMILParser.detectFeatures(epubFileURL: offlineURL) : nil
        #else
        let features: EPUB3Features? = nil
        #endif
        try Task.checkCancellation()
        guard !isRetired else { throw CancellationError() }
        // The downloaded file is kept when the book was removed meanwhile or the write fails.
        guard try await bookWriting.updateDownloadedEbook(uniqueId: book.uniqueId, fileURL: offlineURL, epub3Features: features) else {
            throw DownloadError.bookRemoved
        }
        guard !isRetired else { throw CancellationError() }
        libraryCache.applyStored(uniqueId: book.uniqueId) {
            $0.ebookFileURL = offlineURL
            if let features { $0.epub3Features = features }
        }
        try Task.checkCancellation()

        updateTask(task.id) {
            $0.status = .completed
            $0.progress = 1.0
        }
        NotificationCenter.default.post(name: Self.downloadCompletedNotification, object: task.bookId)
        AppLogger.network.debug("Ebook downloaded diagnosticID=\(diagnosticID(book.stableId))")
    }

    func downloadAudiobookFromStoryteller(task: BookDownloadTask, book: Book) async throws {
        guard let provider = providerConnections.provider(for: book) as? StorytellerProvider else {
            throw DownloadError.missingCredentials("No active Storyteller connection found")
        }

        if book.epub3Features?.hasMediaOverlay == true {
            try await downloadStorytellerReadaloud(task: task, book: book, provider: provider)
            return
        }

        let request = try provider.audiobookDownloadRequest(for: book)

        AppLogger.network.debug("[Storyteller Download] Starting audiobook diagnosticID=\(diagnosticID(book.stableId))")
        await startURLSessionDownload(taskId: task.id, bookId: task.bookId, request: request)
    }

    private func downloadStorytellerReadaloud(task: BookDownloadTask, book: Book, provider: StorytellerProvider) async throws {
        let taskId = task.id
        AppLogger.network.debug("[Storyteller Download] Starting read-aloud diagnosticID=\(diagnosticID(book.stableId))")

        let offlineURL = try await ensureStorytellerReadaloudCached(
            for: book,
            provider: provider,
            onProgress: { [weak self] progress in
                DispatchQueue.main.async { [weak self] in
                    self?.updateTask(taskId, persist: false) { $0.progress = progress }
                }
            },
            prepareForOfflinePlayback: true
        )

        updateTask(task.id) {
            $0.status = .completed
            $0.progress = 1.0
        }
        downloadManager.markAsCompleted(bookId: task.bookId)
        NotificationCenter.default.post(name: Self.downloadCompletedNotification, object: task.bookId)
        #if !os(tvOS)
        AppLogger.network.debug("Read-aloud EPUB downloaded diagnosticID=\(diagnosticID(book.stableId)) extension=\(offlineURL.pathExtension)")
        #else
        AppLogger.network.debug("Read-aloud EPUB downloaded diagnosticID=\(diagnosticID(book.stableId))")
        #endif
    }

    /// Stores only the file; prepared chapters are not a stored column and reach the cache and player only.
    private func persistStorytellerReadaloudBook(
        _ book: Book,
        offlineURL: URL,
        prepareAudio: Bool
    ) async throws {
        guard try await bookWriting.updateDownloadedEbook(uniqueId: book.uniqueId, fileURL: offlineURL, epub3Features: nil) else {
            throw DownloadError.bookRemoved
        }
        guard !isRetired else { throw CancellationError() }
        libraryCache.applyStored(uniqueId: book.uniqueId) { $0.ebookFileURL = offlineURL }
        try Task.checkCancellation()

        #if !os(tvOS)
        var preparing = libraryCache.bookInMemory(uniqueId: book.uniqueId) ?? book
        preparing.ebookFileURL = offlineURL
        guard prepareAudio, storytellerReadaloudNeedsPrep(book: preparing) else { return }
        let prep = await StorytellerReadaloudOfflinePrep.prepare(epubURL: offlineURL, book: preparing)
        try Task.checkCancellation()
        guard !isRetired else { throw CancellationError() }
        if !prep.chapters.isEmpty {
            libraryCache.applyStored(uniqueId: book.uniqueId) { $0.chapters = prep.chapters }
            // The shared composition is the owner's player; another profile's player is left until it reloads the book.
            if storageLocations.profileID == FamilyProfile.ownerID {
                ActivePlayback.composition.bookMetadataUpdater.updateChapters(prep.chapters, for: book)
            }
        }
        AppLogger.network.info(
            "Prepared read-aloud EPUB diagnosticID=\(diagnosticID(book.stableId)) audioFiles=\(prep.extractedAudioCount) chapters=\(prep.chapters.count)"
        )
        #endif
    }

    #if !os(tvOS)
    private func storytellerReadaloudNeedsPrep(book: Book) -> Bool {
        let hasChapters =
            book.chapters?.isEmpty == false
            || readerArtifacts.loadCachedChapters(bookId: book.stableId)?.isEmpty == false
            || readerArtifacts.loadCachedChapters(bookId: book.id)?.isEmpty == false

        let audioDir = storageManager.bookAudioDirectory(for: book.downloadKey)
        let extractedAudioExists =
            ((try? FileManager.default.contentsOfDirectory(
                at: audioDir,
                includingPropertiesForKeys: nil,
                options: [.skipsHiddenFiles]
            )) ?? []).contains {
                AudiobookFormat.from(fileExtension: $0.pathExtension.lowercased()) != nil
            }

        return !hasChapters || !extractedAudioExists
    }
    #endif

    private func requireActiveDownload(_ taskID: String) throws {
        try Task.checkCancellation()
        guard !isRetired, tasks.contains(where: { $0.id == taskID && $0.status == .downloading }) else {
            throw CancellationError()
        }
    }

    func downloadAudiobookViaProvider(task: BookDownloadTask, book: Book) async throws {
        try requireActiveDownload(task.id)
        guard let provider = providerConnections.capability(PlaybackSessionProvider.self, for: book) else {
            throw DownloadError.missingCredentials("No active connection found")
        }

        let requests = book.source == .plex
            ? try await PlexDownloadPlanProvider.requests(for: book, provider: provider)
            : try await Self.sessionTrackRequests(for: book, provider: provider)
        guard !requests.isEmpty else { throw DownloadError.invalidURL }
        try requireActiveDownload(task.id)

        try await startManagedAudioDownload(task: task, requests: requests)
    }

    private func startManagedAudioDownload(
        task: BookDownloadTask,
        requests: [(request: URLRequest, mimeType: String?)]
    ) async throws {
        try requireActiveDownload(task.id)
        guard !requests.isEmpty else { throw DownloadError.fileNotFound }
        if requests.count == 1 {
            await downloadManager.startDownload(bookId: task.bookId, request: requests[0].request)
        } else {
            await downloadManager.startMultiTrackHTTPDownload(bookId: task.bookId, requests: requests)
        }
        while true {
            try Task.checkCancellation()
            guard !isRetired, let current = tasks.first(where: { $0.id == task.id }),
                current.status == .downloading || current.status == .completed
            else { throw CancellationError() }
            if downloadManager.completedBookIds.contains(task.bookId) {
                if current.status != .completed {
                    updateTask(task.id) { $0.status = .completed; $0.progress = 1 }
                    NotificationCenter.default.post(name: Self.downloadCompletedNotification, object: task.bookId)
                }
                return
            }
            if let message = downloadManager.lastErrorByBookId[task.bookId] {
                throw NSError(domain: "UnifiedDownloadService", code: -1, userInfo: [NSLocalizedDescriptionKey: message])
            }
            if shouldEmitProgressUpdate(taskId: task.id, progress: downloadManager.progressByBookId[task.bookId] ?? 0) {
                updateTask(task.id, persist: false) { $0.progress = downloadManager.progressByBookId[task.bookId] ?? 0 }
            }
            try await Task.sleep(for: .milliseconds(250))
        }
    }

    func acknowledgeOfflineAudioMetadata(bookId: String) {
        downloadManager.acknowledgeTransferResult(bookId: bookId)
    }

    private func finishBackgroundAudioResults() async {
        guard !isRetired else { return }
        for transfer in downloadManager.pendingTransferResults {
            let bookID = transfer.bookID
            guard downloadManager.ownsTransferResult(transfer) else { continue }
            guard let task = tasks.last(where: { $0.bookId == bookID }),
                task.status != .cancelled
            else {
                acknowledgeOfflineAudioMetadata(bookId: bookID)
                continue
            }
            if transfer.outcome == .completed {
                var hasMetadata = false
                let book = await bookQuerying.book(stableId: bookID)
                guard !isRetired else { return }
                guard downloadManager.ownsTransferResult(transfer),
                    let current = tasks.first(where: { $0.id == task.id }),
                    current.status == task.status
                else { continue }
                if let book {
                    do {
                        try persistOfflineMetadata(for: book)
                        hasMetadata = true
                    } catch {
                        AppLogger.network.error("Could not persist background download metadata")
                    }
                }
                if current.status != .completed {
                    updateTask(task.id) { $0.status = .completed; $0.progress = 1; $0.errorMessage = nil }
                    NotificationCenter.default.post(name: Self.downloadCompletedNotification, object: bookID)
                }
                if hasMetadata { acknowledgeOfflineAudioMetadata(bookId: bookID) }
            } else if let message = downloadManager.lastErrorByBookId[bookID], runningDownloads[task.id] == nil {
                updateTask(task.id) { $0.status = .failed; $0.errorMessage = message }
                acknowledgeOfflineAudioMetadata(bookId: bookID)
                NotificationCenter.default.post(name: Self.downloadFailedNotification, object: bookID)
            }
        }
    }

    func downloadAudiobookViaGrimmory(task: BookDownloadTask, book: Book) async throws {
        guard let provider = providerConnections.provider(for: book) as? BookloreProvider else {
            throw DownloadError.missingCredentials("No active Grimmory connection found")
        }

        _ = await provider.refreshStreamingTokenIfNeeded()

        let downloadKey = book.downloadKey

        func buildTrackRequests() async throws -> [(request: URLRequest, mimeType: String?)] {
            let headers = provider.getStreamingHeaders()
            if let trackInfos = await provider.fetchAudiobookDownloadTracks(for: book), trackInfos.count > 1 {
                AppLogger.network.info("[Booklore] /info returned \(trackInfos.count) tracks for download")
                return trackInfos.compactMap { info in
                    var req = URLRequest(url: info.url)
                    for (k, v) in headers { req.setValue(v, forHTTPHeaderField: k) }
                    return (request: req, mimeType: info.mimeType)
                }
            }
            if let session = try? await provider.startPlaybackSession(for: book),
                session.audioTracks.count > 1
            {
                AppLogger.network.info("[Booklore] session fallback returned \(session.audioTracks.count) tracks for download")
                return try Self.trackRequests(for: session.audioTracks, headers: headers)
            }
            guard let url = provider.getAudioURL(for: book) else {
                throw DownloadError.invalidURL
            }
            var req = URLRequest(url: url)
            for (k, v) in headers { req.setValue(v, forHTTPHeaderField: k) }
            return [(request: req, mimeType: nil)]
        }

        func scheduleDownload(_ trackRequests: [(request: URLRequest, mimeType: String?)]) async {
            if trackRequests.count > 1 {
                await downloadManager.startMultiTrackHTTPDownload(bookId: downloadKey, requests: trackRequests)
            } else {
                await downloadManager.startDownload(bookId: downloadKey, request: trackRequests[0].request)
            }
        }

        let initialRequests = try await buildTrackRequests()
        guard !initialRequests.isEmpty else { throw DownloadError.invalidURL }
        await scheduleDownload(initialRequests)

        var didRetryOn401 = false

        while true {
            try Task.checkCancellation()
            try await Task.sleep(nanoseconds: 500_000_000)
            try Task.checkCancellation()

            let isComplete = await MainActor.run { downloadManager.completedBookIds.contains(downloadKey) }
            if isComplete {
                updateTask(task.id) {
                    $0.status = .completed
                    $0.progress = 1.0
                }
                NotificationCenter.default.post(name: Self.downloadCompletedNotification, object: task.bookId)
                AppLogger.network.debug("Grimmory audiobook downloaded diagnosticID=\(diagnosticID(book.stableId))")
                return
            }

            let hasError = await MainActor.run { downloadManager.lastErrorByBookId[downloadKey] }
            if let errorMsg = hasError {
                let isAuthFailure = errorMsg.contains("401") || errorMsg.lowercased().contains("unauthorized")
                if isAuthFailure && !didRetryOn401 {
                    didRetryOn401 = true
                    AppLogger.network.info("[Booklore] download hit 401; refreshing JWT and retrying once")
                    let refreshed = await provider.refreshStreamingTokenIfNeeded(force: true)
                    if !refreshed {
                        throw NSError(
                            domain: "UnifiedDownloadService",
                            code: 401,
                            userInfo: [NSLocalizedDescriptionKey: "Grimmory download failed: 401 Unauthorized (token refresh failed)"]
                        )
                    }

                    downloadManager.cancelDownload(bookId: downloadKey)
                    try await Task.sleep(nanoseconds: 100_000_000)
                    let retryRequests = try await buildTrackRequests()
                    guard !retryRequests.isEmpty else { throw DownloadError.invalidURL }
                    await scheduleDownload(retryRequests)
                    continue
                }
                throw NSError(
                    domain: "UnifiedDownloadService",
                    code: -1,
                    userInfo: [NSLocalizedDescriptionKey: "Grimmory download failed: \(errorMsg)"]
                )
            }

            let cancelledExternally = await MainActor.run {
                tasks.first(where: { $0.id == task.id })?.status == .cancelled
            }
            if cancelledExternally {
                AppLogger.network.debug("Grimmory download cancelled diagnosticID=\(diagnosticID(book.stableId))")
                throw CancellationError()
            }

            let progress = await MainActor.run { downloadManager.progressByBookId[downloadKey] ?? 0 }
            updateTask(task.id, persist: false) {
                $0.progress = progress
            }
        }
    }

    private func downloadFromLocal(task: BookDownloadTask, book: Book) async throws {
        guard let libraryId = book.backendId else {
            throw DownloadError.missingCredentials("Local library not configured")
        }

        let rootURL: URL?
        if libraryId == LocalLibraryService.fileSharingLibraryId {
            rootURL = storageLocations.documentsDirectory
        } else {
            guard let bookmarkData = localLibrary.loadBookmark(for: libraryId) else {
                throw DownloadError.missingCredentials("Local library not configured")
            }

            var isStale = false
            rootURL = try URL(resolvingBookmarkData: bookmarkData, options: .withoutUI, relativeTo: nil, bookmarkDataIsStale: &isStale)
        }

        let localBook = localLibrary.loadBooks(libraryId: libraryId).first(where: { $0.id == book.id })
        let sourceURL: URL

        if let relative = localBook?.relativePath, !relative.isEmpty,
            let rootURL
        {
            sourceURL = rootURL.appendingPathComponent(relative)
        } else if let filePath = localBook?.filePath {
            sourceURL = URL(fileURLWithPath: filePath)
        } else if let filePath = book.filePath {
            sourceURL = URL(fileURLWithPath: filePath)
        } else {
            throw DownloadError.fileNotFound
        }

        let taskId = task.id
        let bookId = task.bookId
        await downloadManager.startFileCopyDownload(
            bookId: task.bookId,
            sourceURL: sourceURL,
            securityScopedRootURL: rootURL
        )
        await monitorExternalDownload(taskId: taskId, bookId: bookId)
    }

    private func resolveRemotePodcastURL(for book: Book) -> URL? {
        if let partKey = book.partKey,
            let url = URL(string: partKey),
            let scheme = url.scheme?.lowercased(),
            scheme == "http" || scheme == "https"
        {
            return url
        }

        if let filePath = book.filePath,
            let url = URL(string: filePath),
            let scheme = url.scheme?.lowercased(),
            scheme == "http" || scheme == "https"
        {
            return url
        }

        return nil
    }

    private func downloadFromRemotePodcastURL(task: BookDownloadTask, book: Book, remoteURL: URL) async throws {
        var request = URLRequest(url: remoteURL)
        request.setValue("audio/*,application/octet-stream;q=0.9,*/*;q=0.8", forHTTPHeaderField: "Accept")
        request.timeoutInterval = 60
        await startURLSessionDownload(taskId: task.id, bookId: task.bookId, request: request)
    }

    func startURLSessionDownload(
        taskId: String,
        bookId: String,
        request: URLRequest,
        preferForegroundSession: Bool = false,
        expectedBytes: Int64? = nil
    ) async {
        guard !isRetired, !Task.isCancelled else { return }
        let downloadTask: URLSessionDownloadTask
        guard let selectedSession = preferForegroundSession ? foregroundURLSession : urlSession else {
            AppLogger.network.info("No URL session available for download")
            return
        }
        if let data = resumeData[bookId] {
            downloadTask = selectedSession.downloadTask(withResumeData: data)
            resumeData.removeValue(forKey: bookId)
            stalledResumeTasks.removeValue(forKey: bookId)
        } else {
            downloadTask = selectedSession.downloadTask(with: request)
        }

        if let expectedBytes, expectedBytes > 0 {
            expectedBytesByTaskId[taskId] = expectedBytes
        }

        let attempt = UUID().uuidString
        activeURLTasks[bookId] = downloadTask
        registerAttempt(attempt, for: bookId)
        downloadTask.taskDescription = "\(taskId)|\(bookId)|\(attempt)"
        trackStalls(of: downloadTask, owner: CallbackOwner(taskId: taskId, bookId: bookId, attempt: attempt))

        downloadTask.resume()

        AppLogger.network.debug("Started URLSession download diagnosticID=\(diagnosticID(bookId))")
    }

    private func trackStalls(of downloadTask: URLSessionDownloadTask, owner: CallbackOwner) {
        stallMonitor.track(downloadTask) { [weak self] stall in
            guard let self else { return }
            Task { @MainActor in self.failStalledDownload(downloadTask, owner: owner, stall: stall) }
        }
    }

    /// Ends a stalled attempt as a failure that Retry can continue from its received bytes when the server allows it.
    private func failStalledDownload(_ downloadTask: URLSessionDownloadTask, owner: CallbackOwner, stall: DownloadStall) {
        guard !isRetired, ownsCallback(owner), activeURLTasks[owner.bookId] === downloadTask else { return }
        let taskId = owner.taskId
        let bookId = owner.bookId
        AppLogger.network.warning("Download stalled reason=\(stall) diagnosticID=\(diagnosticID(bookId))")
        activeURLTasks.removeValue(forKey: bookId)
        expectedBytesByTaskId.removeValue(forKey: taskId)
        updateTask(taskId) {
            $0.status = .failed
            $0.errorMessage = BookHTTPTransferStore.Failure.stalled.message
        }
        stalledResumeTasks[bookId] = Task {
            await withCheckedContinuation { continuation in
                downloadTask.cancel { continuation.resume(returning: $0) }
            }
        }
        NotificationCenter.default.post(name: Self.downloadFailedNotification, object: bookId)
    }

    private func monitorExternalDownload(taskId: String, bookId: String) async {
        let manager = downloadManager

        AppLogger.network.debug("Monitoring SMB download diagnosticID=\(diagnosticID(bookId))")

        while !Task.isCancelled && !isRetired {
            try? await Task.sleep(nanoseconds: 1_000_000_000)

            let isCompleted = await MainActor.run { manager.completedBookIds.contains(bookId) }
            if isCompleted {
                AppLogger.network.debug("Download completed diagnosticID=\(diagnosticID(bookId))")
                updateTask(taskId) {
                    $0.status = .completed
                    $0.progress = 1.0
                }
                NotificationCenter.default.post(name: Self.downloadCompletedNotification, object: bookId)
                return
            }

            let isActive = await MainActor.run { manager.activeBookIds.contains(bookId) }
            if !isActive {
                if let error = await MainActor.run(body: { manager.lastErrorByBookId[bookId] }) {
                    AppLogger.network.error("Download failed diagnosticID=\(diagnosticID(bookId)): \(error)")
                    updateTask(taskId) {
                        $0.status = .failed
                        $0.errorMessage = error
                    }
                    NotificationCenter.default.post(name: Self.downloadFailedNotification, object: bookId)
                    return
                }

                let isNowCompleted = await MainActor.run { manager.completedBookIds.contains(bookId) }
                if isNowCompleted {
                    AppLogger.network.debug("Download completed on late check diagnosticID=\(diagnosticID(bookId))")
                    updateTask(taskId) {
                        $0.status = .completed
                        $0.progress = 1.0
                    }
                    NotificationCenter.default.post(name: Self.downloadCompletedNotification, object: bookId)
                    return
                }

                AppLogger.network.error("Download stopped unexpectedly diagnosticID=\(diagnosticID(bookId))")
                updateTask(taskId) {
                    $0.status = .failed
                    $0.errorMessage = "Download stopped unexpectedly"
                }
                return
            }

            let progress = await MainActor.run { manager.progressByBookId[bookId] ?? 0 }
            if shouldEmitProgressUpdate(taskId: taskId, progress: progress) {
                updateTask(taskId, persist: false) { $0.progress = progress }
            }
        }
    }

    static func sessionTrackRequests(
        for book: Book,
        provider: any PlaybackSessionProvider
    ) async throws -> [(request: URLRequest, mimeType: String?)] {
        if let silo = provider as? SiloProvider { return try await silo.audiobookDownloadRequests(for: book) }
        let session = try await provider.startPlaybackSession(for: book)
        // Starting the session can refresh the token, so headers are read afterwards.
        let headers = provider.getStreamingHeaders()
        if !session.audioTracks.isEmpty { return try trackRequests(for: session.audioTracks, headers: headers) }
        guard let url = provider.getAudioURL(for: book) else { return [] }
        var request = URLRequest(url: url)
        for (key, value) in headers { request.setValue(value, forHTTPHeaderField: key) }
        return [(request, nil)]
    }

    // A track without a usable URL fails the whole download so a book is never completed with missing files.
    static func trackRequests(
        for tracks: [AudioTrackInfo],
        headers: [String: String]
    ) throws -> [(request: URLRequest, mimeType: String?)] {
        try tracks.map { track in
            guard let url = URL(string: track.contentUrl), url.scheme != nil else { throw DownloadError.invalidURL }
            var request = URLRequest(url: url)
            for (key, value) in headers { request.setValue(value, forHTTPHeaderField: key) }
            return (request, track.mimeType)
        }
    }

    enum DownloadError: LocalizedError {
        case missingCredentials(String)
        case invalidURL
        case fileNotFound
        case networkUnavailable
        case cancelled
        case bookRemoved

        var errorDescription: String? {
            switch self {
            case .missingCredentials(let msg): return msg
            case .invalidURL: return "Invalid download URL"
            case .fileNotFound: return "Audio file not found"
            case .networkUnavailable: return "Network not available"
            case .cancelled: return "Download cancelled"
            case .bookRemoved: return "This book was removed from the library before its download finished"
            }
        }
    }
}

extension UnifiedDownloadService: URLSessionDownloadDelegate {
    nonisolated func urlSession(_ session: URLSession, didBecomeInvalidWithError error: Error?) {
        Task { @MainActor in
            invalidationContinuations.removeValue(forKey: ObjectIdentifier(session))?.resume()
        }
    }

    nonisolated func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        guard let identifier = session.configuration.identifier else { return }
        Task { @MainActor in
            #if os(iOS)
            CarPlayAppDelegate.consumeBackgroundCompletionHandler(forIdentifier: identifier)?()
            #endif
        }
    }

    nonisolated func urlSession(
        _ session: URLSession,
        didReceive challenge: URLAuthenticationChallenge,
        completionHandler: @escaping @Sendable (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
    ) {
        let method = challenge.protectionSpace.authenticationMethod

        if method == NSURLAuthenticationMethodClientCertificate {
            let challengeHost = challenge.protectionSpace.host
            Task {
                let credential = await clientCertificate(challengeHost)
                completionHandler(credential == nil ? .performDefaultHandling : .useCredential, credential)
            }
            return
        }

        if method == NSURLAuthenticationMethodServerTrust,
            let serverTrust = challenge.protectionSpace.serverTrust
        {
            if NetworkHostUtils.isLocalNetworkHost(challenge.protectionSpace.host) {
                completionHandler(.useCredential, URLCredential(trust: serverTrust))
            } else {
                completionHandler(.performDefaultHandling, nil)
            }
        } else {
            completionHandler(.performDefaultHandling, nil)
        }
    }

    /// The task's own destination is the only origin its credentials belong to. See `HTTPRedirectPolicy`.
    nonisolated func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) {
        guard let url = request.url, HTTPRedirectPolicy.isFollowable(url, from: response.url) else {
            AppLogger.network.warning("Refused an unsafe download redirect")
            completionHandler(nil)
            return
        }

        let origin = HTTPRedirectPolicy.origin(ofOriginalRequestIn: task)
        guard origin?.matches(url) == true else {
            completionHandler(HTTPRedirectPolicy.sanitized(request, keepingCredentialsFor: origin))
            return
        }

        var redirected = request
        if let originalAuth = task.originalRequest?.value(forHTTPHeaderField: "Authorization"),
            redirected.value(forHTTPHeaderField: "Authorization") == nil
        {
            redirected.setValue(originalAuth, forHTTPHeaderField: "Authorization")
        }
        completionHandler(redirected)
    }

    nonisolated func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {
        stallMonitor.stopTracking(downloadTask)
        guard let owner = Self.callbackOwner(of: downloadTask, in: session) else { return }
        let taskId = owner.taskId
        let bookId = owner.bookId

        // Checked before anything touches the book's files: a superseded attempt never deletes or replaces them.
        guard ownsCallback(owner) else {
            AppLogger.network.debug("Ignoring removed download completion diagnosticID=\(diagnosticID(bookId))")
            return
        }

        if let httpResponse = downloadTask.response as? HTTPURLResponse,
            !(200...299).contains(httpResponse.statusCode)
        {

            let errorMsg = "Server returned error \(httpResponse.statusCode)"

            AppLogger.network.error("Download failed with status \(httpResponse.statusCode)")

            do {
                if try destinations.removeBookDirectory(for: bookId) {
                    AppLogger.network.info("Cleaned up partial download directory")
                }
            } catch {
                AppLogger.network.error(
                    "Failed to clean up partial download directory diagnosticID=\(diagnosticID(bookId)): \(error)"
                )
            }

            let finalErrorMsg = errorMsg
            Task { @MainActor [weak self] in
                guard let self, self.ownsCallback(owner) else { return }
                self.updateTask(taskId) {
                    $0.status = .failed
                    $0.errorMessage = finalErrorMsg
                }
                self.activeURLTasks.removeValue(forKey: bookId)
                self.expectedBytesByTaskId.removeValue(forKey: taskId)
                NotificationCenter.default.post(name: UnifiedDownloadService.downloadFailedNotification, object: bookId)
            }
            return
        }

        if let httpResponse = downloadTask.response as? HTTPURLResponse,
            let ct = httpResponse.value(forHTTPHeaderField: "Content-Type")?.lowercased()
        {
            if ct.contains("text/html") || ct.contains("text/plain") {
                let errorMsg = "Server returned text instead of audio. Re-authentication may be needed."
                AppLogger.network.error("Non-audio content: \(errorMsg)")
                try? FileManager.default.removeItem(at: location)
                Task { @MainActor [weak self] in
                    guard let self, self.ownsCallback(owner) else { return }
                    self.updateTask(taskId) {
                        $0.status = .failed
                        $0.errorMessage = errorMsg
                    }
                    self.activeURLTasks.removeValue(forKey: bookId)
                    self.expectedBytesByTaskId.removeValue(forKey: taskId)
                    NotificationCenter.default.post(name: UnifiedDownloadService.downloadFailedNotification, object: bookId)
                }
                return
            }
        }

        if Self.detectExtensionFromMagicBytes(at: location) == nil {
            if let data = try? Data(contentsOf: location, options: .mappedIfSafe),
                data.count < 50_000,
                let text = String(data: data.prefix(512), encoding: .utf8),
                text.lowercased().contains("<!doctype") || text.lowercased().contains("<html")
            {
                let errorMsg = "Downloaded file is an HTML page, not audio. This usually means the server requires re-authentication."
                AppLogger.network.warning("HTML content detected diagnosticID=\(diagnosticID(bookId))")
                try? FileManager.default.removeItem(at: location)
                Task { @MainActor [weak self] in
                    guard let self, self.ownsCallback(owner) else { return }
                    self.updateTask(taskId) {
                        $0.status = .failed
                        $0.errorMessage = errorMsg
                    }
                    self.activeURLTasks.removeValue(forKey: bookId)
                    self.expectedBytesByTaskId.removeValue(forKey: taskId)
                    NotificationCenter.default.post(name: UnifiedDownloadService.downloadFailedNotification, object: bookId)
                }
                return
            }
        }

        let destinationDir = destinations.bookDirectory(for: bookId)
        let destinationExt = Self.detectAudioExtension(
            urlPathExtension: downloadTask.originalRequest?.url?.pathExtension.lowercased(),
            response: downloadTask.response,
            fileURL: location
        )
        let destinationURL = DownloadDestinationFileSystem.chapterFile(
            in: destinationDir,
            index: 0,
            fileExtension: destinationExt
        )

        guard ownsCallback(owner) else {
            AppLogger.network.debug("Ignoring removed download completion diagnosticID=\(diagnosticID(bookId))")
            return
        }

        do {
            try BookDownloadManager.validateDownloadedFileLength(at: location, response: downloadTask.response)
            try destinations.prepareBookDirectory(for: bookId)

            if destinationExt == "zip" || DownloadArchiveFileSystem.isZipFile(at: location) {
                AppLogger.network.debug("ZIP archive detected diagnosticID=\(diagnosticID(bookId)); extracting")
                let extractedAudioURLs = try DownloadArchiveFileSystem.extractSessionZip(at: location, to: destinationDir)
                AppLogger.network.debug("Extracted ZIP audio files diagnosticID=\(diagnosticID(bookId)) count=\(extractedAudioURLs.count)")
            } else {
                try DownloadDestinationFileSystem.replaceItem(at: destinationURL, with: location)
            }

            // Removed or cancelled while publishing: its files go too. A newer attempt of the same entry keeps them.
            guard ownsCallback(owner) else {
                guard !isActiveDownloadTask(taskId: taskId, bookId: bookId) else { return }
                do {
                    if try destinations.removeBookDirectory(for: bookId) {
                        AppLogger.network.debug("Removed files after download deletion diagnosticID=\(diagnosticID(bookId))")
                    }
                } catch {
                    AppLogger.network.error(
                        "Failed to remove files after download deletion diagnosticID=\(diagnosticID(bookId)): \(error)"
                    )
                }
                return
            }

            Task { @MainActor [weak self] in
                guard let self, self.ownsCallback(owner) else { return }
                self.updateTask(taskId) {
                    $0.status = .completed
                    $0.progress = 1.0
                }
                self.activeURLTasks.removeValue(forKey: bookId)
                self.expectedBytesByTaskId.removeValue(forKey: taskId)
                self.resumeData.removeValue(forKey: bookId)
                self.downloadManager.markAsCompleted(bookId: bookId)
                NotificationCenter.default.post(name: UnifiedDownloadService.downloadCompletedNotification, object: bookId)
                AppLogger.network.debug("Download completed diagnosticID=\(diagnosticID(bookId))")
            }
        } catch {
            let errorMessage = error.localizedDescription
            AppLogger.network.error("Failed to persist or extract download diagnosticID=\(diagnosticID(bookId)): \(error)")

            do {
                if try destinations.removeBookDirectory(for: bookId) {
                    AppLogger.network.error("Cleaned up partial download directory after move error")
                }
            } catch {
                AppLogger.network.error(
                    "Failed to clean up partial download directory after move error diagnosticID=\(diagnosticID(bookId)): \(error)"
                )
            }

            Task { @MainActor [weak self] in
                guard let self, self.ownsCallback(owner) else { return }
                self.updateTask(taskId) {
                    $0.status = .failed
                    $0.errorMessage = errorMessage
                }
                self.activeURLTasks.removeValue(forKey: bookId)
                self.expectedBytesByTaskId.removeValue(forKey: taskId)
                NotificationCenter.default.post(name: UnifiedDownloadService.downloadFailedNotification, object: bookId)
            }
        }
    }

    nonisolated func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didWriteData bytesWritten: Int64,
        totalBytesWritten: Int64,
        totalBytesExpectedToWrite: Int64
    ) {
        stallMonitor.recordProgress(of: downloadTask, bytesWritten: bytesWritten, totalBytesWritten: totalBytesWritten)
        guard let owner = Self.callbackOwner(of: downloadTask, in: session) else { return }
        let taskId = owner.taskId

        Task { @MainActor [weak self] in
            guard let self, self.ownsCallback(owner) else { return }
            let taskExpected =
                totalBytesExpectedToWrite > 0
                ? totalBytesExpectedToWrite
                : (self.expectedBytesByTaskId[taskId] ?? -1)

            let progress =
                taskExpected > 0
                ? Double(totalBytesWritten) / Double(taskExpected)
                : 0

            guard self.shouldEmitProgressUpdate(taskId: taskId, progress: progress) else { return }
            self.updateTask(taskId, persist: false) {
                $0.progress = progress
                $0.bytesDownloaded = totalBytesWritten
                $0.totalBytes = taskExpected > 0 ? taskExpected : totalBytesExpectedToWrite
            }
        }
    }

    nonisolated func urlSession(
        _ session: URLSession, downloadTask: URLSessionDownloadTask, didResumeAtOffset fileOffset: Int64, expectedTotalBytes: Int64
    ) {
        stallMonitor.recordResume(of: downloadTask, offset: fileOffset)
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        stallMonitor.stopTracking(task)
        guard let downloadTask = task as? URLSessionDownloadTask, let error = error,
            let owner = Self.callbackOwner(of: downloadTask, in: session)
        else { return }
        let taskId = owner.taskId
        let bookId = owner.bookId

        let nsError = error as NSError
        if nsError.code == NSURLErrorCancelled {
            if let resumeData = nsError.userInfo[NSURLSessionDownloadTaskResumeData] as? Data {
                Task { @MainActor [weak self] in
                    guard let self, self.ownsCallback(owner) else { return }
                    self.resumeData[bookId] = resumeData
                    self.expectedBytesByTaskId.removeValue(forKey: taskId)
                }
            }
            return
        }

        let errorMessage = error.localizedDescription
        Task { @MainActor [weak self] in
            guard let self, self.ownsCallback(owner) else { return }
            self.updateTask(taskId) {
                $0.status = .failed
                $0.errorMessage = errorMessage
            }
            self.activeURLTasks.removeValue(forKey: bookId)
            self.expectedBytesByTaskId.removeValue(forKey: taskId)
            self.resumeData.removeValue(forKey: bookId)
            NotificationCenter.default.post(name: UnifiedDownloadService.downloadFailedNotification, object: bookId)
        }
    }
}
