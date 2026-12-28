import Combine
import Foundation
import Logging

struct SyncSnapshot: Sendable {
    let progress: Double
    let positionSeconds: TimeInterval
    let locator: String?
    let lastUpdate: Date
    let isFinished: Bool
    let source: String
    var isExplicitReset = false
}

func freshestEbookProgressBook(captured: Book, cached: Book?) -> Book {
    guard let cached else { return captured }
    if cached.lastUpdate > captured.lastUpdate { return cached }
    if cached.lastUpdate < captured.lastUpdate { return captured }
    if cached.epubLocator != nil || cached.ebookProgress != nil { return cached }
    return captured
}

@MainActor
final class PerBookSerialQueue {
    private var active: [String: Task<Void, Never>] = [:]
    private var isRetired = false
    private var tokens: [String: UUID] = [:]

    func retire() async {
        isRetired = true
        let tasks = Array(active.values)
        tasks.forEach { $0.cancel() }
        for task in tasks { await task.value }
    }

    func enqueue(bookId: String, cancelWithCaller: Bool = false, operation: @escaping () async -> Void) async {
        guard !isRetired else { return }
        let prior = active[bookId]
        let token = UUID()
        let task = Task { @MainActor in
            _ = await prior?.result
            // retire() cancels only the newest task per book, so earlier waiters also check isRetired.
            guard !Task.isCancelled, !self.isRetired else { return }
            await operation()
        }
        active[bookId] = task
        tokens[bookId] = token
        await withTaskCancellationHandler {
            await task.value
        } onCancel: {
            if cancelWithCaller { task.cancel() }
        }
        if tokens[bookId] == token {
            active[bookId] = nil
            tokens[bookId] = nil
        }
    }
}

@MainActor
@Observable
final class SyncCoordinator {
    static var shared: SyncCoordinator { ProfileSession.owner.sync }

    private unowned let profileSession: ProfileSession
    private var operations: [UUID: Task<Void, Never>] = [:]
    private var isRetired = false
    private var defaults: UserDefaults { profileSession.defaults }
    private var allowsOwnerIntegrations: Bool { profileSession.isOwner }
    private var allowsServerSync: Bool { !isRetired && profileSession.serverSyncEnabled }
    private let serialQueue: PerBookSerialQueue
    private let providerResolver: any LibraryProviderResolving
    private let pendingSyncFlusher: PendingSyncQueueFlusher
    private let recentlyPlayedSync: any RecentlyPlayedSyncing

    private(set) var isSyncing = false
    private(set) var lastSyncDate: Date?
    private(set) var lastSyncDeviceName: String?
    private(set) var syncEnabled = true
    private(set) var isCloudKitAvailable = false
    private(set) var isEbookReaderOpen = false
    var pendingSyncCount: Int { profileSession.pendingSync.count }

    @ObservationIgnored private var eventContinuations: [String: [UUID: AsyncStream<SyncEvent>.Continuation]] = [:]
    @ObservationIgnored private var pushDebounceTasks: [String: Task<Void, Never>] = [:]
    @ObservationIgnored private var cancellables = Set<AnyCancellable>()
    @ObservationIgnored private var lifecycleController: SyncLifecycleController?
    @ObservationIgnored private var activeRecentlyPlayedSyncTask: Task<ServerStatusSyncResult, Never>?
    @ObservationIgnored private var activeRecentlyPlayedSyncToken = 0
    private let pushDebounceInterval: TimeInterval = 2.0

    @ObservationIgnored private var lastHardcoverProgress: [String: Double] = [:]
    private let hardcoverThreshold: Double = AppConstants.Sync.hardcoverSyncThreshold

    init(
        providerResolver: any LibraryProviderResolving,
        pendingSyncFlusher: PendingSyncQueueFlusher,
        recentlyPlayedSync: any RecentlyPlayedSyncing,
        profileSession: ProfileSession,
        serialQueue: PerBookSerialQueue = PerBookSerialQueue()
    ) {
        self.profileSession = profileSession
        self.providerResolver = providerResolver
        self.pendingSyncFlusher = pendingSyncFlusher
        self.recentlyPlayedSync = recentlyPlayedSync
        self.serialQueue = serialQueue
        pendingSyncFlusher.onValidationFailure = { [weak self] bookId, message in
            self?.emit(.pushFailed(bookId: bookId, error: message, retryable: false))
        }
        pendingSyncFlusher.onSupersededPosition = { [weak self] position in
            _ = await self?.applyLibraryPosition(position)
        }
        pendingSyncFlusher.onDownloadedConflict = { [weak self] stableId, serverPosition in
            guard let self, !self.isRetired else { return }
            self.profileSession.playback.manager.presentDownloadedProgressConflict(
                stableId: stableId, serverPosition: serverPosition
            )
        }
        loadSettings()
    }

    func startAppIntegration() {
        guard !isRetired else { return }
        setupLifecycle()
        setupReaderObservers()
        if allowsOwnerIntegrations {
            profileSession.autoSaver.onTick = { [weak self] in
                _ = await self?.persistCurrentPlayback(reason: .timerInterval)
            }
        }
        retainOperation { [self] in
            if allowsOwnerIntegrations, !isRetired { _ = profileSession.cloudProgress }
        }
    }

    private func retainOperation(_ operation: @escaping @MainActor () async -> Void) {
        guard !isRetired else { return }
        let id = UUID()
        operations[id] = Task {
            await operation()
            self.operations[id] = nil
        }
    }

    func retire() async {
        isRetired = true
        await lifecycleController?.retire()
        lifecycleController = nil
        cancellables.removeAll()
        if allowsOwnerIntegrations { profileSession.autoSaver.stop(); profileSession.autoSaver.onTick = nil }
        let tasks = Array(pushDebounceTasks.values) + Array(operations.values)
        tasks.forEach { $0.cancel() }
        activeRecentlyPlayedSyncTask?.cancel()
        for task in tasks { await task.value }
        _ = await activeRecentlyPlayedSyncTask?.value
        await serialQueue.retire()
        pushDebounceTasks.removeAll()
        eventContinuations.values.flatMap { $0.values }.forEach { $0.finish() }
        eventContinuations.removeAll()
    }

    private func loadSettings() {
        if defaults.object(forKey: "crossDeviceSyncEnabled") == nil {
            syncEnabled = true
            defaults.set(true, forKey: "crossDeviceSyncEnabled")
        } else {
            syncEnabled = defaults.bool(forKey: "crossDeviceSyncEnabled")
        }
    }

    private func setupLifecycle() {
        #if os(iOS)
        lifecycleController = SyncLifecycleController(
            events: .application,
            save: { [weak self] reason in
                _ = await self?.persistCurrentPlayback(reason: reason)
            },
            enterForeground: { [weak self] in
                await self?.handleForeground()
            }
        )
        lifecycleController?.start()
        #endif
    }

    private func setupReaderObservers() {
        NotificationCenter.default.publisher(for: Notification.Name("ebookReaderPresented"))
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in
                guard let self else { return }
                isEbookReaderOpen = true
                activeRecentlyPlayedSyncTask?.cancel()
            }
            .store(in: &cancellables)

        NotificationCenter.default.publisher(for: Notification.Name("ebookReaderDismissed"))
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in
                guard let self else { return }
                isEbookReaderOpen = false
                self.retainOperation {
                    _ = await self.runRecentlyPlayedSync(trigger: .appLaunch)
                }
            }
            .store(in: &cancellables)
    }

    func setSyncEnabled(_ enabled: Bool) {
        guard !isRetired else { return }
        syncEnabled = enabled
        defaults.set(enabled, forKey: "crossDeviceSyncEnabled")
        if allowsOwnerIntegrations { enabled ? profileSession.autoSaver.start() : profileSession.autoSaver.stop() }
    }

    func protectDownloadedProgress(for book: Book, position: TimeInterval, updatedAt: Date, duration: TimeInterval) {
        let pendingSync = profileSession.pendingSync
        guard allowsServerSync, book.mediaType == .audiobook,
            pendingSync.entries[book.stableId]?.downloadedBaseline == nil,
            let provider = providerResolver.provider(for: book),
            provider is any AudiobookProgressPulling, provider is any AudiobookProgressPushing,
            provider.syncCapability.contains(.readWrite)
        else { return }

        var baselineBook = book
        baselineBook.lastUpdate = updatedAt
        enqueuePendingSync(
            book: baselineBook, position: position, duration: duration, serverItemId: book.partKey ?? book.id,
            isFinished: book.isFinished,
            downloadedBaseline: pendingSync.confirmedAudio[book.stableId] ?? DownloadedProgressBaseline(
                position: position, updatedAt: updatedAt, isFinished: book.isFinished
            )
        )
    }

    func enqueuePendingSync(
        book: Book,
        position: TimeInterval,
        duration: TimeInterval,
        serverItemId: String,
        domain: ProgressSyncDomain = .audiobook,
        progress: Double? = nil,
        locator: String? = nil,
        isFinished: Bool? = nil,
        downloadedBaseline: DownloadedProgressBaseline? = nil
    ) {
        guard allowsServerSync else { return }
        profileSession.pendingSync.enqueue(
            PendingServerSync(
                stableId: book.stableId,
                sourceRaw: book.source.rawValue,
                backendId: book.backendId,
                serverItemId: serverItemId,
                position: position,
                duration: duration,
                updatedAt: book.lastUpdate.timeIntervalSince1970,
                domainRaw: domain.usesEbookProgress ? "ebook" : "audiobook",
                ebookFileID: book.source == .enveLibrary && domain == .ebook ? book.audioFileIno : nil,
                progress: progress,
                locator: locator,
                isFinished: isFinished,
                downloadedBaseline: downloadedBaseline ?? (domain == .audiobook && book.source == .audiobookshelf && !book.isPodcastEpisode
                    ? profileSession.pendingSync.confirmedAudio[book.stableId] ?? DownloadedProgressBaseline(
                        position: book.currentTime, updatedAt: book.lastUpdate, isFinished: book.isFinished
                    ) : nil)
            )
        )
        AppLogger.sync.debug(
            "Enqueued pending sync for bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: book.stableId))"
        )
    }

    func flushPendingSyncs() async {
        guard allowsServerSync else { return }
        #if os(iOS)
        profileSession.engine.grimmoryUploads.resumeLinking()
        #endif
        await pendingSyncFlusher.flush()
        await profileSession.bookEdits.flush()
        await profileSession.grimmoryReadingSessions.flush()
    }

    func markSynced(deviceName: String) {
        guard !isRetired else { return }
        lastSyncDate = Date()
        lastSyncDeviceName = deviceName
    }

    func beginSync() {
        guard !isRetired else { return }
        isSyncing = true
    }

    func endSync(at date: Date? = Date()) {
        isSyncing = false
        if let date { lastSyncDate = date }
    }

    func updateCloudAvailability(_ available: Bool) {
        guard !isRetired else { return }
        isCloudKitAvailable = available
        guard allowsOwnerIntegrations else { return }
        if available, syncEnabled {
            profileSession.autoSaver.start()
        } else {
            profileSession.autoSaver.stop()
        }
    }

    func updateLastSync(date: Date, deviceName: String? = nil) {
        guard !isRetired else { return }
        lastSyncDate = date
        if let deviceName { lastSyncDeviceName = deviceName }
    }

    private func handleForeground() async {
        await flushPendingSyncs()
        guard allowsOwnerIntegrations, !isRetired else { return }
        let service = profileSession.cloudProgress
        let books = profileSession.appState.allBooks
        async let cloudSync: Void = service.syncOnAppLaunch(books: books)
        async let providerSync: Void = service.refreshCurrentBookFromServer()
        _ = await (cloudSync, providerSync)
    }

    @discardableResult
    func runRecentlyPlayedSync(trigger: ServerStatusSyncTrigger) async -> ServerStatusSyncResult {
        guard allowsServerSync else { return .cancelled }
        if isEbookReaderOpen, trigger != .homePullToRefresh {
            return .cancelled
        }

        guard !isSyncing else {
            AppLogger.sync.warning("Server status sync already in progress - skipping \(trigger.rawValue)")
            return .idle
        }

        activeRecentlyPlayedSyncTask?.cancel()
        activeRecentlyPlayedSyncToken &+= 1
        let token = activeRecentlyPlayedSyncToken
        beginSync()

        let pendingPushes = Array(pushDebounceTasks.values)
        let task = Task<ServerStatusSyncResult, Never> { @MainActor [weak self, pendingSyncFlusher, recentlyPlayedSync] in
            if trigger == .appLaunch {
                let result = await recentlyPlayedSync.sync(trigger: trigger)
                if !Task.isCancelled, self?.isRetired == false { await pendingSyncFlusher.flush() }
                return result
            }
            for push in pendingPushes { await push.value }
            guard self?.isRetired == false else { return .cancelled }
            await pendingSyncFlusher.flush()
            guard self?.isRetired == false else { return .cancelled }
            return await recentlyPlayedSync.sync(trigger: trigger)
        }
        activeRecentlyPlayedSyncTask = task
        let result = await task.value

        if activeRecentlyPlayedSyncToken == token {
            activeRecentlyPlayedSyncTask = nil
            endSync()
        }
        return result
    }

    func syncOnAppLaunch(books: [Book]) async {
        guard allowsOwnerIntegrations, !isRetired else { return }
        await profileSession.cloudProgress.syncOnAppLaunch(books: books)
    }

    func syncNewBooksFromCloud(_ books: [Book]) async {
        guard allowsOwnerIntegrations, !isRetired else { return }
        await profileSession.cloudProgress.syncNewBooksFromCloud(books)
    }

    func getCloudProgress(for book: Book) async -> (position: TimeInterval, deviceName: String?)? {
        guard allowsOwnerIntegrations, !isRetired else { return nil }
        return await profileSession.cloudProgress.getCloudProgress(for: book)
    }

    func manualSync() async {
        guard allowsServerSync else { return }
        if allowsOwnerIntegrations { await profileSession.cloudProgress.refreshFromCloud() }
        _ = await runRecentlyPlayedSync(trigger: .homePullToRefresh)
        if allowsOwnerIntegrations, !isRetired { _ = await KOReaderSyncService.shared.pullAllAndMerge() }
        await flushPendingSyncs()
    }

    func resolveEbookConflict(bookStableId: String, useServer: Bool) {
        guard !isRetired, let conflict = profileSession.ebookConflicts.remove(stableId: bookStableId) else { return }

        if let book = profileSession.appState.bookInMemory(stableId: bookStableId) {
            profileSession.rewindTracker.recordUserResolution(
                scope: RemoteProgressScope(book: book, domain: .ebook, source: conflict.remoteSource),
                acceptedRemote: useServer
            )
        }

        if useServer {
            let updated = profileSession.appState.mutateBook(stableId: bookStableId) { book in
                book.ebookProgress = conflict.serverProgress
                if let locator = conflict.serverLocator, !locator.isEmpty {
                    book.epubLocator = locator
                }
                book.lastUpdate = conflict.serverDate
            }
            if updated != nil {
                profileSession.ebookLinks.saveLinks()
                profileSession.appState.allBooksChanged.send(())
            }
            return
        }

        guard var book = profileSession.appState.bookInMemory(stableId: bookStableId) else { return }
        book.lastUpdate = Date()
        let resolvedBook = book
        retainOperation { [self] in
            await pushProgress(book: resolvedBook, forceImmediate: true, domain: .ebook)
        }
    }

    func pullOnOpen(
        book: Book,
        domain: ProgressSyncDomain,
        excludingProvider: Bool = false
    ) async {
        let generation = profileSession.pendingBookEdits.resetGeneration
        func hasPendingReset() -> Bool {
            guard let provider = profileSession.appState.getProvider(book.providerId) else { return false }
            return profileSession.pendingBookEdits.hasGrimmoryReset(for: book, connection: provider.connection, since: generation)
        }
        guard allowsServerSync, !hasPendingReset() else { return }
        let bookId = book.stableId

        emit(.pullStarted(bookId: bookId))

        func canContinuePull() -> Bool {
            guard allowsServerSync, !hasPendingReset() else {
                emit(.pullCompleted(bookId: bookId, applied: false))
                return false
            }
            return true
        }

        if book.isStorytellerReadAloud && domain.usesEbookProgress {
            do {
                guard !excludingProvider,
                    let sink = profileSession.registry.sinks(applicableTo: book, domain: domain)
                        .first(where: { $0.id == ProviderSyncSink.identifier }),
                    let snapshot = try await sink.pull(book: book, domain: domain)
                else {
                    emit(.pullCompleted(bookId: bookId, applied: false))
                    return
                }
                guard canContinuePull() else { return }
                let applied = await applySnapshot(snapshot, to: book, usesEbookProgress: true)
                emit(.pullCompleted(bookId: bookId, applied: applied))
            } catch {
                emit(.pullFailed(bookId: bookId, error: error.localizedDescription))
            }
            return
        }

        let sinks = profileSession.registry.sinks(applicableTo: book, domain: domain).filter {
            !excludingProvider || $0.id != ProviderSyncSink.identifier
        }
        var snapshots: [SyncSnapshot] = []
        #if os(iOS)
        if !excludingProvider, domain.usesEbookProgress, profileSession.progress.syncProgressToServer,
           let target = await profileSession.engine.grimmoryUploads.linkedBook(for: book) {
            guard profileSession.pendingSync.entries[target.stableId]?.domainRaw != "ebook" else {
                emit(.pullCompleted(bookId: bookId, applied: false))
                return
            }
            if let sink = profileSession.registry.sinks(applicableTo: target, domain: domain)
                .first(where: { $0.id == ProviderSyncSink.identifier }),
               let snapshot = try? await sink.pull(book: target, domain: domain) {
                snapshots.append(snapshot)
            }
        }
        #endif
        for sink in sinks {
            guard canContinuePull() else { return }
            do {
                if let snap = try await sink.pull(book: book, domain: domain) {
                    snapshots.append(snap)
                }
            } catch {
                emit(.pullFailed(bookId: bookId, error: error.localizedDescription))
                return
            }
        }

        guard canContinuePull() else { return }
        guard let snapshot = pickFreshest(snapshots) else {
            emit(.pullCompleted(bookId: bookId, applied: false))
            return
        }

        let localProgress: Double
        let localDate: Date
        let usesEbookProgress = domain.usesEbookProgress
        let currentBook = usesEbookProgress ? profileSession.appState.bookInMemory(stableId: book.stableId) ?? book : book
        if snapshot.isExplicitReset {
            let applied = await applyLibraryReset(for: book, domain: domain, at: snapshot.lastUpdate)
            emit(.pullCompleted(bookId: bookId, applied: applied))
            return
        }
        if usesEbookProgress {
            localProgress = currentBook.canonicalEbookProgress
            localDate = currentBook.lastUpdate
        } else {
            let savedPos = profileSession.bookProgress.loadProgress(for: book)?.progress ?? 0
            let dur = book.duration ?? 1
            localProgress = dur > 0 ? savedPos / dur : 0
            localDate = book.lastUpdate
        }

        let direction = resolveProgressConflictWithBackwardCheck(
            localPosition: localProgress,
            localDate: localDate,
            serverPosition: snapshot.progress,
            serverDate: snapshot.lastUpdate,
            localLocator: usesEbookProgress ? currentBook.epubLocator : nil,
            serverLocator: usesEbookProgress ? snapshot.locator : nil
        )
        AppLogger.sync.info(
            "[SyncCoordinator] pullOnOpen local=\(Int(localProgress * 100))%@\(localDate.ISO8601Format()) \(snapshot.source)=\(Int(snapshot.progress * 100))%@\(snapshot.lastUpdate.ISO8601Format()) direction=\(direction) bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: book.stableId))"
        )

        switch direction {
        case .pull:
            AppLogger.sync.info(
                "[SyncCoordinator] Pulling \(snapshot.source) progress (\(Int(snapshot.progress * 100))%) for bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: book.stableId))"
            )
            let applied = await applySnapshot(snapshot, to: book, usesEbookProgress: usesEbookProgress)
            emit(.pullCompleted(bookId: bookId, applied: applied))
        case .push:
            if usesEbookProgress {
                emit(.pullCompleted(bookId: bookId, applied: false))
                return
            }
            AppLogger.sync.info(
                "[SyncCoordinator] Local newer, pushing (\(Int(localProgress * 100))%) for bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: book.stableId))"
            )
            emit(.pullCompleted(bookId: bookId, applied: false))
            await pushProgress(book: book, forceImmediate: true, domain: domain)
        case .conflict:
            let verdict = profileSession.rewindTracker.assess(
                scope: RemoteProgressScope(book: book, domain: domain, source: snapshot.source),
                observation: RemoteProgressObservation(
                    progress: snapshot.progress,
                    positionSeconds: snapshot.positionSeconds > 0 ? snapshot.positionSeconds : nil,
                    locator: snapshot.locator,
                    observedAt: snapshot.lastUpdate
                ),
                localProgress: localProgress
            )

            switch verdict {
            case .confirmed:
                profileSession.ebookConflicts.remove(stableId: bookId)
                AppLogger.sync.info(
                    "[SyncCoordinator] Confirmed intentional \(snapshot.source) rewind for bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: book.stableId))"
                )
                let applied = await applySnapshot(snapshot, to: book, usesEbookProgress: usesEbookProgress)
                emit(.pullCompleted(bookId: bookId, applied: applied))
            case .echo, .dismissed:
                emit(.pullCompleted(bookId: bookId, applied: false))
            case .notRewind, .unconfirmed:
                AppLogger.sync.info(
                    "[SyncCoordinator] Conflict detected for bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: book.stableId))"
                )
                profileSession.ebookConflicts.add(
                    EbookSyncConflict(
                        bookStableId: bookId,
                        bookTitle: book.title,
                        localProgress: localProgress,
                        serverProgress: snapshot.progress,
                        serverLocator: snapshot.locator,
                        serverDate: snapshot.lastUpdate,
                        remoteSource: snapshot.source
                    )
                )
                emit(
                    .conflictDetected(
                        bookId: bookId,
                        localProgress: localProgress,
                        remoteProgress: snapshot.progress,
                        remoteSource: snapshot.source
                    )
                )
                emit(.pullCompleted(bookId: bookId, applied: false))
            }
        case .none:
            emit(.pullCompleted(bookId: bookId, applied: false))
        }
    }

    func pushProgress(
        book: Book,
        forceImmediate: Bool = false,
        sourceEngine: ReaderEngineKind? = nil,
        domain: ProgressSyncDomain
    ) async {
        guard allowsServerSync else { return }
        let bookId = book.stableId

        if forceImmediate {
            pushDebounceTasks.removeValue(forKey: bookId)?.cancel()
            await performPush(book: book, sourceEngine: sourceEngine, domain: domain)
            return
        }

        pushDebounceTasks[bookId]?.cancel()
        let capturedBook = book
        let delay = pushDebounceInterval
        pushDebounceTasks[bookId] = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(delay))
            guard !Task.isCancelled else { return }
            await self?.performPush(
                book: capturedBook,
                sourceEngine: sourceEngine,
                domain: domain
            )
        }
    }

    func pushCloudProgress(_ update: ProgressUpdate) async {
        guard allowsOwnerIntegrations, !isRetired else { return }
        guard syncEnabled else { return }
        if update.domain == .ebook,
            profileSession.ebookConflicts.contains(stableId: update.book.stableId)
        {
            return
        }

        await serialQueue.enqueue(bookId: update.book.stableId) {
            do {
                guard !self.isRetired else { return }
                try await self.profileSession.cloudKit.push(update)
            } catch {
                AppLogger.sync.error(
                    "iCloud push failed for bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: update.book.stableId)): \(error.localizedDescription)"
                )
            }
        }
    }

    func pushAudiobookProgress(
        book: Book,
        position: TimeInterval,
        sessionId: String?,
        isFinished: Bool,
        timeListened: TimeInterval,
        forceImmediate: Bool = false
    ) async {
        guard allowsServerSync else { return }
        var book = book
        if book.source == .enveLibrary, let saved = profileSession.bookProgress.loadProgress(for: book),
            abs(saved.progress - position) < 1
        {
            book.lastUpdate = Date(timeIntervalSince1970: saved.lastUpdated)
        }
        let duration = book.duration ?? 0
        let update = ProgressUpdate(
            book: book,
            domain: .audiobook,
            positionSeconds: position,
            progress: duration > 0 ? position / duration : 0,
            locator: nil,
            sourceEngine: nil,
            sessionId: sessionId,
            isFinished: isFinished,
            timeListened: timeListened,
            playbackRate: profileSession.playback.composition.controller.snapshot.playbackSpeed
        )

        if forceImmediate {
            pushDebounceTasks.removeValue(forKey: book.stableId)?.cancel()
            await performPush(update: update)
            return
        }

        pushDebounceTasks[book.stableId]?.cancel()
        let delay = pushDebounceInterval
        pushDebounceTasks[book.stableId] = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(delay))
            guard !Task.isCancelled else { return }
            await self?.performPush(update: update)
        }
    }

    func pushFinished(
        book: Book,
        domain: ProgressSyncDomain
    ) async {
        await performPush(book: book, isFinished: true, domain: domain)
    }

    @discardableResult
    func persistCurrentPlayback(reason: ProgressSaveReason) async -> Bool {
        guard allowsOwnerIntegrations, !isRetired else { return false }
        return await profileSession.currentPlaybackPersister.saveCurrent(reason: reason)
    }

    func persistCurrentPlayback(book: Book, position: TimeInterval) async {
        guard allowsOwnerIntegrations, !isRetired else { return }
        await profileSession.currentPlaybackPersister.save(
            for: book,
            position: position,
            playbackRate: profileSession.playback.composition.controller.snapshot.playbackSpeed
        )
    }

    @discardableResult
    func persistCurrentPlayback(
        book: Book,
        position: TimeInterval,
        playbackRate: Double,
        isFinished: Bool
    ) async -> Bool {
        guard allowsOwnerIntegrations, syncEnabled, !isRetired else { return false }
        guard let sink = profileSession.registry
            .sinks(applicableTo: book, domain: .audiobook)
            .first(where: { $0.id == profileSession.cloudKit.id })
        else {
            return false
        }

        let duration = book.duration ?? 0
        let update = ProgressUpdate(
            book: book,
            domain: .audiobook,
            positionSeconds: position,
            progress: duration > 0 ? position / duration : 0,
            locator: nil,
            sourceEngine: nil,
            sessionId: nil,
            isFinished: isFinished,
            timeListened: 0,
            playbackRate: playbackRate
        )

        var succeeded = false
        await serialQueue.enqueue(bookId: book.stableId) {
            guard !self.isRetired, self.profileSession.pendingSync.entries[book.stableId]?.downloadedBaseline == nil
            else { return }
            do {
                try await sink.push(update)
                succeeded = true
            } catch {
                AppLogger.sync.error(
                    "[SyncCoordinator] Current playback save failed for bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: book.stableId)): \(error.localizedDescription)"
                )
            }
        }
        return succeeded
    }

    @discardableResult
    func pushHardcoverIfNeeded(book: Book, progress: Double, sessionService: PlayerSessionService) async -> Bool {
        guard allowsOwnerIntegrations, !isRetired else { return false }
        let bookId = book.stableId
        let last = lastHardcoverProgress[bookId] ?? -1
        let isFinishing = progress >= Book.finishedProgressThreshold
        guard abs(progress - last) >= hardcoverThreshold || isFinishing else { return true }
        let succeeded = isFinishing
            ? await HardcoverSyncService.shared.syncBookFinished(book: book)
            : await sessionService.syncHardcoverProgress(book: book, progress: progress)
        if succeeded { lastHardcoverProgress[bookId] = progress }
        return succeeded
    }

    func subscribe(book: Book) -> AsyncStream<SyncEvent> {
        let bookId = book.stableId
        let token = UUID()
        let (stream, continuation) = AsyncStream<SyncEvent>.makeStream()
        guard !isRetired else {
            continuation.finish()
            return stream
        }
        eventContinuations[bookId, default: [:]][token] = continuation
        if let message = pendingSyncFlusher.validationFailure(for: bookId) {
            continuation.yield(.pushFailed(bookId: bookId, error: message, retryable: false))
        }
        continuation.onTermination = { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.eventContinuations[bookId]?.removeValue(forKey: token)
                if self?.eventContinuations[bookId]?.isEmpty == true {
                    self?.eventContinuations.removeValue(forKey: bookId)
                }
            }
        }
        return stream
    }

    private func emit(_ event: SyncEvent, recordsHistory: Bool = true) {
        guard !isRetired else { return }
        let bookId: String
        switch event {
        case .pullStarted(let id), .pullCompleted(let id, _), .pullFailed(let id, _),
            .pushStarted(let id), .pushCompleted(let id), .pushFailed(let id, _, _),
            .conflictDetected(let id, _, _, _):
            bookId = id
        }
        eventContinuations[bookId]?.values.forEach { $0.yield(event) }
        guard recordsHistory, let content = PlaybackHistoryStore.content(for: event) else { return }
        if let book = profileSession.appState.bookInMemory(stableId: bookId) {
            profileSession.playbackHistory.record(content.kind, book: book, detail: content.detail)
        } else {
            let store = profileSession.appState.bookStore
            Task { [weak self, weak session = profileSession] in
                guard let book = await store.book(stableId: bookId),
                    let self, let session, !self.isRetired, !session.isRetired
                else { return }
                session.playbackHistory.record(content.kind, book: book, detail: content.detail)
            }
        }
    }

    private func pickFreshest(_ snapshots: [SyncSnapshot]) -> SyncSnapshot? {
        guard let first = snapshots.first else { return nil }
        if snapshots.count == 1 { return first }
        let dates = snapshots.map { $0.lastUpdate }
        let span = (dates.max() ?? Date()).timeIntervalSince(dates.min() ?? Date())
        if span < 2, !snapshots.contains(where: { $0.isExplicitReset }) {
            return snapshots.max { $0.progress < $1.progress }
        }
        return snapshots.max { $0.lastUpdate < $1.lastUpdate }
    }

    @discardableResult
    func applySnapshot(
        _ snapshot: SyncSnapshot,
        to book: Book,
        usesEbookProgress: Bool
    ) async -> Bool {
        guard !isRetired, profileSession.appState.bookInMemory(stableId: book.stableId) != nil else { return false }
        let edits = profileSession.pendingBookEdits
        let generation = edits.resetGeneration
        func resetInvalidatedSnapshot() -> Bool {
            guard book.source == .booklore, let provider = profileSession.appState.getProvider(book.providerId) else { return false }
            return edits.hasGrimmoryReset(for: book, connection: provider.connection, since: generation)
        }
        guard !resetInvalidatedSnapshot() else { return false }
        if usesEbookProgress {
            #if os(iOS)
            let clearsMissingLocator = book.source == .booklore || !profileSession.engine.grimmoryUploads.connectedCopies(of: book).isEmpty
            #else
            let clearsMissingLocator = book.source == .booklore
            #endif
            var resolvedLocator: String? = nil
            if let loc = snapshot.locator, !loc.isEmpty {
                if loc.hasPrefix("/body/DocFragment") {
                    let fileURL = profileSession.ebookChapters.resolvedFileURL(for: book)
                    if let url = fileURL,
                        let locatorJSON = await KOReaderXPointerConverter.locatorJSON(
                            xpointer: loc,
                            percentage: snapshot.progress,
                            epubFileURL: url
                        )
                    {
                        resolvedLocator = locatorJSON
                    }
                } else {
                    resolvedLocator = loc
                }
            }
            guard !isRetired, !resetInvalidatedSnapshot() else { return false }
            let narratedAudioTime = EpubLocationBridge.narratedAudioTime(from: resolvedLocator)
            let updatedBook = profileSession.appState.mutateBook(stableId: book.stableId) { updated in
                updated.ebookProgress = snapshot.progress
                if let narratedAudioTime {
                    updated.currentTime = narratedAudioTime
                }
                updated.isFinished = snapshot.isFinished || snapshot.progress >= Book.finishedProgressThreshold
                updated.serverReadStatus = updated.isFinished ? "READ" : nil
                if let loc = resolvedLocator {
                    updated.epubLocator = loc
                } else if snapshot.progress <= 0.001 || clearsMissingLocator {
                    updated.epubLocator = nil
                }
                updated.lastUpdate = snapshot.lastUpdate
            }
            profileSession.ebookLinks.saveLinks()
            if let updatedBook {
                if let narratedAudioTime {
                    profileSession.narratedPositions.recordNarration(
                        audioTime: narratedAudioTime,
                        for: updatedBook
                    )
                }
                await profileSession.appState.bookStore.applyAuthoritativeProgress([
                    AuthoritativeProgressUpdate(
                        bookUniqueId: updatedBook.uniqueId,
                        stableId: updatedBook.stableId,
                        currentTime: updatedBook.currentTime,
                        duration: updatedBook.duration ?? 0,
                        ebookProgress: snapshot.progress,
                        epubLocator: updatedBook.epubLocator,
                        isFinished: updatedBook.isFinished,
                        lastUpdate: snapshot.lastUpdate,
                        hideFromContinue: updatedBook.hideFromContinue,
                        serverReadStatus: updatedBook.serverReadStatus
                    )
                ])
                #if os(iOS)
                await profileSession.engine.grimmoryUploads.mirrorPosition(of: updatedBook)
                #endif
                await profileSession.linkedProgress.recordEbookProgress(
                    book: updatedBook,
                    progression: snapshot.progress,
                    observedAt: snapshot.lastUpdate,
                    authoritative: true
                )
            }
        } else {
            let duration = book.duration ?? 0
            let position =
                snapshot.positionSeconds > 0
                ? snapshot.positionSeconds
                : snapshot.progress * duration
            if duration > 0 || position > 0 {
                profileSession.bookProgress.saveProgress(
                    for: book,
                    progress: position,
                    duration: duration,
                    at: snapshot.lastUpdate
                )
            }
            let updatedBook = profileSession.appState.mutateBook(stableId: book.stableId) {
                $0.currentTime = position
                $0.isFinished = snapshot.isFinished
                $0.serverReadStatus = snapshot.isFinished ? "READ" : nil
                $0.lastUpdate = snapshot.lastUpdate
            }
            if let updatedBook {
                await profileSession.appState.bookStore.applyAuthoritativeProgress([
                    AuthoritativeProgressUpdate(
                        bookUniqueId: updatedBook.uniqueId,
                        stableId: updatedBook.stableId,
                        currentTime: position,
                        duration: duration,
                        ebookProgress: updatedBook.ebookProgress,
                        epubLocator: updatedBook.epubLocator,
                        isFinished: snapshot.isFinished,
                        lastUpdate: snapshot.lastUpdate,
                        hideFromContinue: updatedBook.hideFromContinue,
                        serverReadStatus: updatedBook.serverReadStatus
                    )
                ])
                await profileSession.linkedProgress.recordAudiobookProgress(
                    book: updatedBook,
                    currentTime: position,
                    isFinished: snapshot.isFinished,
                    observedAt: snapshot.lastUpdate,
                    authoritative: true
                )
            }
        }
        return true
    }

    private func performPush(
        book: Book,
        isFinished: Bool = false,
        sourceEngine: ReaderEngineKind? = nil,
        domain: ProgressSyncDomain
    ) async {
        guard allowsServerSync else { return }
        let pushBook: Book
        if domain.usesEbookProgress {
            let cached =
                profileSession.appState.bookInMemory(uniqueId: book.uniqueId)
                ?? profileSession.appState.bookInMemory(stableId: book.stableId)
            pushBook = freshestEbookProgressBook(captured: book, cached: cached)
        } else {
            pushBook = book
        }
        #if os(iOS)
        if domain.usesEbookProgress, profileSession.progress.syncProgressToServer,
           !profileSession.ebookConflicts.contains(stableId: pushBook.stableId) {
            let uploads = profileSession.engine.grimmoryUploads
            await uploads.mirrorPosition(of: pushBook)
            if var target = await uploads.linkedBook(for: pushBook) {
                target.ebookProgress = pushBook.canonicalEbookProgress
                target.epubLocator = pushBook.epubLocator
                target.lastUpdate = pushBook.lastUpdate
                target.isFinished = isFinished || pushBook.isFinished
                await performPush(update: buildProgressUpdate(book: target, isFinished: target.isFinished,
                                                              sourceEngine: sourceEngine, domain: .ebook), providerOnly: true)
            }
        }
        #endif
        await performPush(
            update: buildProgressUpdate(
                book: pushBook,
                isFinished: isFinished,
                sourceEngine: sourceEngine,
                domain: domain
            )
        )
    }

    private func performPush(update: ProgressUpdate, providerOnly: Bool = false) async {
        guard allowsServerSync else { return }
        let book = update.book
        let bookId = book.stableId
        // Until the user picks a side, pushing would overwrite the position they may still choose.
        if update.domain.usesEbookProgress, profileSession.ebookConflicts.contains(stableId: bookId) { return }

        let edits = profileSession.bookEdits
        let reset = book.source == .booklore ? edits.pendingEdit(for: book, kind: .readStatus) : nil
        if let reset, reset.value == .grimmoryReset {
            guard book.lastUpdate.timeIntervalSince1970 > reset.editedAt,
                update.progress > 0 || update.positionSeconds > 0 || update.isFinished
            else { return }
        }

        let sinks = profileSession.registry.sinks(applicableTo: book, domain: update.domain)
            .filter { !providerOnly || $0.id == ProviderSyncSink.identifier }
        let providerSink = sinks.first { $0.id == ProviderSyncSink.identifier }
        let hasProviderSync = providerSink != nil
        let pendingSync = profileSession.pendingSync
        let resolution = pendingSync.downloadedProgressResolution(for: bookId)

        if hasProviderSync {
            emit(.pushStarted(bookId: bookId))
        }

        await serialQueue.enqueue(bookId: bookId) { [weak self] in
            guard let self, self.allowsServerSync,
                pendingSync.downloadedProgressResolution(for: bookId) == resolution
            else { return }
            if book.source == .booklore,
                edits.pendingEdit(for: book, kind: .readStatus)?.revision != reset?.revision,
                edits.status(for: book, kind: .readStatus) == .localReset
            {
                self.emit(.pushCompleted(bookId: bookId), recordsHistory: false)
                return
            }
            var providerSucceeded = false
            let pendingAtSend = pendingSync.entries[bookId]
            var providerError: Error?
            var anySinkSucceeded = false

            for sink in sinks {
                guard self.allowsServerSync,
                    pendingSync.downloadedProgressResolution(for: bookId) == resolution
                else { return }
                if update.domain == .audiobook, sink.id != ProviderSyncSink.identifier,
                    pendingSync.entries[bookId]?.downloadedBaseline != nil
                {
                    continue
                }
                do {
                    try await sink.push(update)
                    anySinkSucceeded = true
                    if sink.id == ProviderSyncSink.identifier {
                        providerSucceeded = true
                    }
                } catch {
                    if sink.id == ProviderSyncSink.identifier {
                        providerError = error
                        if error is LibraryProgressSuperseded { break }
                    } else {
                        AppLogger.sync.error(
                            "[SyncCoordinator] Sink '\(sink.id)' push failed for bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: book.stableId)): \(error.localizedDescription)"
                        )
                    }
                }
            }

            guard self.allowsServerSync else { return }
            if anySinkSucceeded, !(providerError is LibraryProgressSuperseded) {
                profileSession.rewindTracker.recordOutboundWrite(
                    key: RemoteProgressWriteKey(book: book, domain: update.domain),
                    progress: update.progress,
                    positionSeconds: update.positionSeconds > 0 ? update.positionSeconds : nil,
                    locator: update.locator
                )
            }

            guard pendingSync.downloadedProgressResolution(for: bookId) == resolution else { return }
            if let superseded = providerError as? LibraryProgressSuperseded {
                if let position = superseded.position, position.domain == update.domain,
                    position.submitted.stableId == bookId, pendingSync.entries[bookId] == pendingAtSend
                {
                    await self.applyLibraryPosition(position)
                }
                if let pending = pendingSync.entries[bookId], pending.domain == update.domain,
                    pending.updatedAt <= book.lastUpdate.timeIntervalSince1970,
                    pending == pendingAtSend
                {
                    pendingSync.remove(stableId: bookId)
                }
                emit(.pushFailed(bookId: bookId, error: superseded.localizedDescription, retryable: false))
            } else if let conflict = providerError as? DownloadedProgressConflict {
                enqueuePendingSync(
                    book: book, position: update.positionSeconds, duration: book.duration ?? 0,
                    serverItemId: book.partKey ?? book.id, isFinished: update.isFinished
                )
                profileSession.playback.manager.presentDownloadedProgressConflict(
                    stableId: bookId, serverPosition: conflict.serverPosition
                )
            } else if let providerError {
                let nsErr = providerError as NSError
                let retryable = nsErr.domain == NSURLErrorDomain
                AppLogger.sync.error(
                    "[SyncCoordinator] Push failed for bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: book.stableId)): \(providerError.localizedDescription)"
                )
                self.emit(.pushFailed(bookId: bookId, error: providerError.localizedDescription, retryable: retryable))
                self.enqueuePendingSync(
                    book: book,
                    position: update.positionSeconds,
                    duration: book.duration ?? 0,
                    serverItemId: book.partKey ?? book.id,
                    domain: update.domain,
                    progress: update.progress,
                    locator: update.locator,
                    isFinished: update.isFinished
                )
                if let validation = providerError as? ProgressValidationError {
                    profileSession.pendingSync.suspend(
                        stableId: bookId,
                        validationFailureMessage: validation.localizedDescription
                    )
                }
            } else if hasProviderSync && providerSucceeded {
                if let reset, reset.value == .grimmoryReset {
                    edits.store.acknowledge(reset)
                }
                if let pending = pendingSync.entries[bookId],
                    pending.downloadedBaseline == nil, pending.domain == update.domain,
                    pending.updatedAt <= book.lastUpdate.timeIntervalSince1970
                {
                    pendingSync.remove(stableId: bookId)
                }
                AppLogger.sync.debug(
                    "[SyncCoordinator] Pushed progress for bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: book.stableId))"
                )
                self.emit(.pushCompleted(bookId: bookId))
            } else if !hasProviderSync && update.isFinished {
                // Without a provider sink no server confirmed this write, so it isn't a sync to report.
                self.emit(.pushCompleted(bookId: bookId), recordsHistory: false)
            }
        }
    }

    func applyLibraryReset(for book: Book, domain: ProgressSyncDomain, at timestamp: Date) async -> Bool {
        guard book.source == .enveLibrary, book.mediaType == (domain.usesEbookProgress ? .ebook : .audiobook),
            timestamp >= book.lastUpdate, profileSession.pendingSync.entries[book.stableId] == nil
        else { return false }
        return await applyLibraryPosition(
            .init(submitted: book, fileID: book.audioFileIno, progress: 0, locator: nil, updatedAt: timestamp,
                isReset: true, duration: domain.usesEbookProgress ? 0 : book.duration ?? 0),
            knownThrough: timestamp
        )
    }

    @discardableResult
    private func applyLibraryPosition(_ position: LibraryProgressSuperseded.Position, knownThrough: Date? = nil) async -> Bool {
        let submitted = position.submitted
        let cutoff = knownThrough ?? submitted.lastUpdate
        let stableID = submitted.stableId
        let pending = profileSession.pendingSync.entries[stableID]
        if let pending, pending.domain != position.domain || pending.updatedAt > cutoff.timeIntervalSince1970 { return false }

        func unchanged(_ book: Book) -> Bool {
            book.stableId == stableID && book.providerId == submitted.providerId && book.source == submitted.source
                && book.audioFileIno == position.fileID && book.matchesLibraryFiles(of: submitted)
                && book.lastUpdate.timeIntervalSince1970 <= cutoff.timeIntervalSince1970
        }

        guard allowsServerSync, let stored = await profileSession.bookStore.book(stableId: stableID),
            allowsServerSync, profileSession.pendingSync.entries[stableID] == pending, unchanged(stored)
        else { return false }
        let current = profileSession.appState.bookInMemory(stableId: stableID) ?? stored
        guard unchanged(current) else { return false }
        if let local = profileSession.progress.progress(forUniqueId: current.uniqueId),
            local.lastUpdate > cutoff
        { return false }

        if position.domain == .audiobook, let cached = profileSession.bookProgress.loadProgress(for: current),
            cached.lastUpdated > cutoff.timeIntervalSince1970
        { return false }

        let reset = position.isReset
        let finished = position.progress >= Book.finishedProgressThreshold
        let progress = UserMediaProgress(
            id: "\(current.source.rawValue)-\(current.id)", libraryItemId: current.id,
            providerId: current.providerId, episodeId: nil, currentTime: position.positionSeconds,
            progress: position.progress, isFinished: finished, duration: position.duration,
            lastUpdate: position.updatedAt,
            ebookProgress: position.domain == .ebook ? position.progress : nil, epubLocator: position.locator
        )
        let status = reset ? "UNREAD" : (finished ? "READ" : "READING")
        await profileSession.progress.applyAuthoritativeServerActivity(
            [(progress, current, !reset && current.hideFromContinue, position.locator, status)],
            knownThrough: cutoff
        )
        return true
    }

    private func buildProgressUpdate(
        book: Book,
        isFinished: Bool,
        sourceEngine: ReaderEngineKind?,
        domain: ProgressSyncDomain
    ) -> ProgressUpdate {
        if domain.usesEbookProgress {
            return ProgressUpdate(
                book: book,
                domain: .ebook,
                positionSeconds: 0,
                progress: book.ebookProgress ?? book.canonicalEbookProgress,
                locator: book.epubLocator,
                sourceEngine: sourceEngine
                    ?? EpubLocationBridge.sourceEngine(from: book.epubLocator),
                sessionId: nil,
                isFinished: isFinished,
                timeListened: 0,
                playbackRate: profileSession.playback.composition.controller.snapshot.playbackSpeed
            )
        }
        let position = profileSession.bookProgress.loadProgress(for: book)?.progress ?? 0
        let duration = book.duration ?? 0
        let progress = duration > 0 ? position / duration : 0
        let finished = isFinished || (duration > 0 && position >= duration * Book.finishedProgressThreshold)
        return ProgressUpdate(
            book: book,
            domain: .audiobook,
            positionSeconds: position,
            progress: progress,
            locator: nil,
            sourceEngine: nil,
            sessionId: nil,
            isFinished: finished,
            timeListened: 0,
            playbackRate: profileSession.playback.composition.controller.snapshot.playbackSpeed
        )
    }
}

extension SyncCoordinator {
    nonisolated func pullOnOpenDetached(
        book: Book,
        domain: ProgressSyncDomain
    ) {
        Task { @MainActor in
            self.retainOperation { [self] in await pullOnOpen(book: book, domain: domain) }
        }
    }
}
