import Combine
import Foundation
import Logging
#if canImport(UIKit)
import UIKit
#endif

enum DownloadedStorageKind: String, Sendable {
    case audiobook
    case ebook
}

struct DownloadedStorageItem: Identifiable, Sendable {
    let id: String
    let kind: DownloadedStorageKind
    let storageKey: String
    let book: Book?
    let title: String
    let subtitle: String?
    let sizeBytes: Int64
}

enum DownloadBulkAction: Sendable {
    case resume
    case retry
}

struct DownloadBulkOutcome: Equatable, Sendable {
    let action: DownloadBulkAction
    let started: Int
    let missingTaskIds: [String]
    let blockedReason: String?
}

enum SeriesDownloadState: Equatable, Sendable {
    case downloaded
    case active
    case failed
    case unsupported
    case available
}

struct SeriesDownloadStatus: Equatable, Sendable {
    /// Books the series can keep offline; unsupported works are counted apart.
    var total = 0
    var downloaded = 0
    var active = 0
    var failed = 0
    var unsupported = 0
    /// Completion across `total`, counting a finished book as one and a running transfer by its fraction.
    var progress = 0.0

    var remaining: Int { total - downloaded - active }
    var isComplete: Bool { total > 0 && downloaded == total }
}

struct SeriesDownloadListing: Sendable {
    /// The series in reading order.
    var books: [Book]
    /// Sources whose complete series could not be listed, so `books` may miss some of theirs.
    var unreachedSources: [String] = []
}

enum SeriesDownloadPolicy {
    /// Books a series download starts, in the listing's order. Finished, queued, and unsupported books are left alone.
    static func targets(in books: [Book], state: (Book) -> SeriesDownloadState) -> [Book] {
        var seen = Set<String>()
        return books.filter { book in
            guard seen.insert(book.downloadKey).inserted else { return false }
            switch state(book) {
            case .available, .failed: return true
            case .downloaded, .active, .unsupported: return false
            }
        }
    }

    static func status(
        of books: [Book], state: (Book) -> SeriesDownloadState, transferProgress: (Book) -> Double
    ) -> SeriesDownloadStatus {
        var status = SeriesDownloadStatus()
        var seen = Set<String>()
        var completion = 0.0
        for book in books where seen.insert(book.downloadKey).inserted {
            switch state(book) {
            case .unsupported:
                status.unsupported += 1
                continue
            case .downloaded:
                status.downloaded += 1
                completion += 1
            case .active:
                status.active += 1
                completion += min(max(transferProgress(book), 0), 1)
            case .failed:
                status.failed += 1
            case .available:
                break
            }
            status.total += 1
        }
        status.progress = status.total == 0 ? 0 : completion / Double(status.total)
        return status
    }

    /// Hand-offs allowed for one book whose outcome was never seen, as when the app ends mid-transfer.
    static let maxAdmissions = 2

    /// What a batch does with its next book. Outcomes seen while running are final, so only a hand-off cut short
    /// by relaunch is followed or retried, and that at most once, rather than retrying a broken book forever.
    static func step(
        admissions: Int, isDownloaded: Bool, isSupported: Bool, taskStatus: BookDownloadTask.DownloadStatus?
    ) -> SeriesDownloadStep {
        if isDownloaded || !isSupported { return .skip }
        switch taskStatus {
        case .queued, .downloading: return admissions > 0 ? .awaitTransfer : .skip
        case .cancelled where admissions > 0: return .skip
        default: return admissions >= maxAdmissions ? .fail : .download
        }
    }
}

enum SeriesDownloadStep: Equatable, Sendable {
    case skip
    case download
    case awaitTransfer
    case fail
}

@MainActor
@Observable
final class DownloadsEngine {
    private let service: UnifiedDownloadService
    private let appState: AppState
    private var cancellables: Set<AnyCancellable> = []
    private var revision = 0
    private var restartingTaskIds: Set<String> = []
    private var missingBookTaskIds: Set<String> = []
    private(set) var bulkActionInProgress: DownloadBulkAction?
    private(set) var lastBulkOutcome: DownloadBulkOutcome?

    private struct SeriesRun {
        let token: UUID
        let overrideCellular: Bool
        var isListing = true
        /// The listing this session made; a batch restored after relaunch has none.
        var listed: [Book]?
        /// Listed books by unique ID, so this session hands the service the records it listed.
        var books: [String: Book] = [:]
        var record: SeriesDownloadRecord?
        var task: Task<Void, Never>?
        var deferralNotice: String?
        var unavailable = 0
    }

    private enum SeriesRunEnd {
        case finished
        case deferred
        case abandoned
    }

    private enum SeriesBookResolution {
        case book(Book)
        case missing
        case unreachable
    }

    private var seriesRuns: [String: SeriesRun] = [:]
    private var seriesNotices: [String: String] = [:]

    private unowned let profileSession: ProfileSession?
    private var importer: LocalEbookImporter { profileSession?.ebooks ?? .shared }
    private var seriesQueue: SeriesDownloadQueueStore? { profileSession?.seriesDownloadQueue }

    init(profileSession: ProfileSession? = nil,
        service: UnifiedDownloadService = .shared,
        appState: AppState = .shared
    ) {
        self.profileSession = profileSession
        self.service = service
        self.appState = appState
        service.objectWillChange
            .sink { [weak self] _ in
                self?.revision &+= 1
            }
            .store(in: &cancellables)
        // Published values arrive before the property changes, so the check runs once the update has landed.
        networkChanges
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in self?.resumeDeferredSeriesRuns() }
            .store(in: &cancellables)
        #if canImport(UIKit)
        NotificationCenter.default.publisher(for: UIApplication.willEnterForegroundNotification)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in self?.resumeDeferredSeriesRuns() }
            .store(in: &cancellables)
        #endif
    }

    var tasks: [BookDownloadTask] {
        _ = revision
        return service.tasks
    }

    var activeTasks: [BookDownloadTask] {
        tasks.filter(\.isActive)
    }

    var pausedTasks: [BookDownloadTask] {
        tasks.filter { $0.status == .paused }
    }

    var failedTasks: [BookDownloadTask] {
        tasks.filter { $0.status == .failed }
    }

    var cancelledTasks: [BookDownloadTask] {
        tasks.filter { $0.status == .cancelled }
    }

    var completedTasks: [BookDownloadTask] {
        tasks.filter { $0.status == .completed }
    }

    var pausableTasks: [BookDownloadTask] {
        activeTasks
    }

    var resumableTasks: [BookDownloadTask] {
        pausedTasks.filter { !restartingTaskIds.contains($0.id) }
    }

    var retryableTasks: [BookDownloadTask] {
        failedTasks.filter { !restartingTaskIds.contains($0.id) }
    }

    var tasksMissingBooks: [BookDownloadTask] {
        tasks.filter { missingBookTaskIds.contains($0.id) }
    }

    func isBookMissing(for task: BookDownloadTask) -> Bool {
        missingBookTaskIds.contains(task.id)
    }

    var lastError: String? {
        _ = revision
        return service.lastError
    }

    var networkChanges: AnyPublisher<Void, Never> {
        service.$isNetworkAvailable.combineLatest(service.$isOnCellular)
            .removeDuplicates { $0 == $1 }
            .dropFirst()
            .map { _ in () }
            .eraseToAnyPublisher()
    }

    var isCellularWithDownloadsDisabled: Bool {
        _ = revision
        return service.isCellularWithDownloadsDisabled
    }

    var isNetworkAvailable: Bool {
        _ = revision
        return service.isNetworkAvailable
    }

    var completedDownloadBookIds: Set<String> {
        var ids = Set(service.completedTasks.map(\.bookId))
        if profileSession == nil { ids.formUnion(BookDownloadManager.shared.completedBookIds) }
        return ids
    }

    func mostRelevantTask(for book: Book) -> BookDownloadTask? {
        tasks
            .filter { $0.bookId == book.downloadKey }
            .sorted { lhs, rhs in
                let lhsRank = lhs.isActive ? 0 : 1
                let rhsRank = rhs.isActive ? 0 : 1
                if lhsRank != rhsRank { return lhsRank < rhsRank }
                return lhs.updatedAt > rhs.updatedAt
            }
            .first
    }

    func isDownloaded(_ book: Book) -> Bool {
        _ = revision
        if usesReaderDownload(book) {
            return importer.offlineEbookURL(for: book) != nil
        }
        return (profileSession?.localStorage ?? LocalStorageManager.shared).isAudiobookDownloaded(book)
    }

    func folderDownloadDates(_ books: [Book]) async -> [String: Date] {
        let storage = profileSession?.localStorage ?? LocalStorageManager.shared
        let files = books.compactMap { book -> (String, URL)? in
            guard book.source != .local, usesReaderDownload(book),
                let url = importer.offlineEbookURL(for: book) else { return nil }
            return (book.uniqueId, url)
        }
        let candidates = Set(storage.downloadedAudiobookIds())
        let audio = books.filter {
            $0.source != .local && !usesReaderDownload($0)
                && storage.isAudiobookDownloaded($0, downloadedIds: candidates)
                && storage.isAudiobookDownloaded($0)
        }
        return await Task.detached(priority: .userInitiated) {
            var dates: [String: Date] = [:]
            for (id, url) in files {
                dates[id] = try? url.resourceValues(forKeys: [.creationDateKey]).creationDate
            }
            guard !audio.isEmpty else { return dates }
            let entries = storage.getOldestDownloadedBookIds().map { ($0.bookId, $0.date) }
            let saved = Dictionary(entries, uniquingKeysWith: max)
            let ids = Set(saved.keys)
            for book in audio {
                dates[book.uniqueId] = storage.ownedCandidateBookIds(for: book, downloadedIds: ids)
                    .compactMap { saved[LocalStorageManager.sanitizedId(for: $0)] }.max()
            }
            return dates
        }.value
    }

    func isLibraryDownloaded(_ book: Book) -> Bool {
        isDownloaded(book)
    }

    func isAudiobookDownloaded(_ book: Book) -> Bool {
        _ = revision
        return (profileSession?.localStorage ?? LocalStorageManager.shared).isAudiobookDownloaded(book)
    }

    func isAudiobookDownloaded(downloadKey: String) -> Bool {
        _ = revision
        return (profileSession?.localStorage ?? LocalStorageManager.shared).isAudiobookDownloaded(downloadKey)
    }

    func hasPermanentEbookDownload(_ book: Book) -> Bool {
        book.mediaType == .ebook && isDownloaded(book)
    }

    func usesReaderDownload(_ book: Book) -> Bool {
        book.mediaType == .ebook || (book.source == .storyteller && book.epub3Features?.hasMediaOverlay == true)
    }

    func cancel(taskId: String) {
        service.cancel(taskId: taskId)
    }

    func pause(taskId: String) {
        service.pause(taskId: taskId)
    }

    /// False when the task's book (its `downloadKey` is the stable ID) is gone from the store and memory.
    func restart(_ task: BookDownloadTask) async -> Bool {
        guard let book = await libraryBook(for: task) else {
            missingBookTaskIds.insert(task.id)
            return false
        }
        guard !service.isRetired,
            service.tasks.contains(where: { $0.id == task.id && $0.status == task.status }),
            !restartingTaskIds.contains(task.id)
        else { return true }
        lastBulkOutcome = nil
        await launchRestart(task, book: book).value
        return true
    }

    @discardableResult
    func pauseAll() -> Int {
        let snapshot = pausableTasks
        lastBulkOutcome = nil
        for task in snapshot {
            service.pause(taskId: task.id)
        }
        return snapshot.count
    }

    @discardableResult
    func restartAll(_ action: DownloadBulkAction) async -> DownloadBulkOutcome? {
        guard bulkActionInProgress == nil, !service.isRetired else { return nil }
        let snapshot = action == .resume ? resumableTasks : retryableTasks
        guard !snapshot.isEmpty else { return nil }
        if let reason = service.downloadBlockedReason {
            let outcome = DownloadBulkOutcome(action: action, started: 0, missingTaskIds: [], blockedReason: reason)
            lastBulkOutcome = outcome
            return outcome
        }

        bulkActionInProgress = action
        defer { bulkActionInProgress = nil }
        var started = 0
        var missing: [String] = []
        for task in snapshot {
            let book = await libraryBook(for: task)
            guard !service.isRetired else { return nil }
            // Skip entries cancelled, removed, or restarted while the lookup was suspended.
            guard service.tasks.contains(where: { $0.id == task.id && $0.status == task.status }),
                !restartingTaskIds.contains(task.id)
            else { continue }
            guard let book else {
                missing.append(task.id)
                continue
            }
            launchRestart(task, book: book)
            started += 1
        }
        missingBookTaskIds.formUnion(missing)
        let outcome = DownloadBulkOutcome(action: action, started: started, missingTaskIds: missing, blockedReason: nil)
        lastBulkOutcome = outcome
        return outcome
    }

    @discardableResult
    func removeTasksWithMissingBooks() -> Int {
        let snapshot = tasksMissingBooks
        for task in snapshot {
            service.remove(taskId: task.id)
        }
        missingBookTaskIds.subtract(snapshot.map(\.id))
        lastBulkOutcome = nil
        return snapshot.count
    }

    private func libraryBook(for task: BookDownloadTask) async -> Book? {
        let stored = await appState.bookStore.book(stableId: task.bookId)
        return stored ?? appState.bookInMemory(stableId: task.bookId)
    }

    /// The service's resume and retry await the whole transfer, so each one runs in its own task.
    @discardableResult
    private func launchRestart(_ task: BookDownloadTask, book: Book) -> Task<Void, Never> {
        restartingTaskIds.insert(task.id)
        missingBookTaskIds.remove(task.id)
        return Task { [weak self, service] in
            if task.status == .paused {
                await service.resume(taskId: task.id, book: book)
            } else {
                await service.retry(taskId: task.id, book: book)
            }
            self?.restartingTaskIds.remove(task.id)
        }
    }

    func remove(taskId: String) {
        service.remove(taskId: taskId)
    }

    func clearCompleted() {
        service.clearCompleted()
    }

    func deleteDownload(bookId: String) async {
        await service.deleteDownload(bookId: bookId)
        revision &+= 1
    }

    func checkStorageLimit() async {
        await service.checkStorageLimit()
    }

    func downloadedStorageItems() async -> [DownloadedStorageItem] {
        let signpost = PerfSignpost.begin("downloaded-storage-items")
        defer { PerfSignpost.end(signpost) }

        let storage = (profileSession?.localStorage ?? LocalStorageManager.shared)
        let downloadedIds = storage.downloadedAudiobookIds()
        async let liveBooksRequest = appState.bookStore.downloadedAudiobooks(storageKeys: Set(downloadedIds))
        async let ebookCountRequest = appState.bookStore.bookCount(mediaType: AppMediaType.ebook.rawValue)
        let liveBooks = await liveBooksRequest
        let downloadedEbooks = await appState.bookStore.downloadedEbooks(limit: max(await ebookCountRequest, 1))
        let liveByKey = Dictionary(
            liveBooks.map { (LocalStorageManager.sanitizedId(for: $0.downloadKey), $0) },
            uniquingKeysWith: { _, new in new }
        )
        let recentByKey = Dictionary(
            (profileSession?.bookProgress ?? BookProgressStore.shared).loadRecentlyPlayed().map { (LocalStorageManager.sanitizedId(for: $0.downloadKey), $0) },
            uniquingKeysWith: { _, new in new }
        )

        let audiobooks: [DownloadedStorageItem] = downloadedIds.compactMap { id -> DownloadedStorageItem? in
            let size = storage.sizeOfAudiobook(id)
            guard size > 0 else { return nil }
            let book = liveByKey[id] ?? recentByKey[id]
            return DownloadedStorageItem(
                id: "\(DownloadedStorageKind.audiobook.rawValue):\(id)",
                kind: .audiobook,
                storageKey: id,
                book: book,
                title: book?.title ?? "Downloaded audiobook",
                subtitle: book?.author,
                sizeBytes: size
            )
        }

        var seenPaths = Set<String>()
        let ebookSeeds = downloadedEbooks.compactMap { book -> (Book, URL)? in
            guard book.mediaType == .ebook, book.source != .local else { return nil }
            guard let url = importer.offlineEbookURL(for: book) else { return nil }
            let path = url.standardizedFileURL.path
            guard seenPaths.insert(path).inserted else { return nil }
            return (book, url)
        }
        let ebooks = await Task.detached(priority: .utility) {
            ebookSeeds.compactMap { book, url -> DownloadedStorageItem? in
                let size = Self.sizeOfItem(at: url)
                guard size > 0 else { return nil }
                return DownloadedStorageItem(
                    id: "\(DownloadedStorageKind.ebook.rawValue):\(book.uniqueId)",
                    kind: .ebook,
                    storageKey: book.id,
                    book: book,
                    title: book.title,
                    subtitle: book.author,
                    sizeBytes: size
                )
            }
        }.value

        return (audiobooks + ebooks)
            .sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }
    }

    func downloadedStorageBytes() async -> Int64 {
        await downloadedStorageItems().reduce(0) { $0 + $1.sizeBytes }
    }

    func deleteStorageItem(_ item: DownloadedStorageItem) async {
        switch item.kind {
        case .audiobook:
            _ = (profileSession?.localStorage ?? LocalStorageManager.shared).deleteAudiobook(item.storageKey)
            revision &+= 1
        case .ebook:
            guard let book = item.book else { return }
            await removeLibraryDownload(for: book)
        }
    }

    func clearAllDownloads() async -> (removed: Int, remaining: Int) {
        let items = await downloadedStorageItems()
        for item in items {
            await deleteStorageItem(item)
        }
        service.clearCompleted()

        let remaining = await downloadedStorageItems().count
        return (removed: max(items.count - remaining, 0), remaining: remaining)
    }

    func download(_ book: Book, overrideCellular: Bool = false) async {
        await service.download(book: book, overrideCellular: overrideCellular)
    }

    func downloadFileCopy(bookId: String, title: String, sourceURL: URL) async {
        await service.downloadFileCopy(bookId: bookId, title: title, sourceURL: sourceURL)
    }

    func canDownload(_ book: Book) -> Bool {
        guard book.source != .local, (try? DownloadPlanRegistry.shared.plan(for: book)) != nil else { return false }
        return appState.getProvider(book.providerId)?.capabilities.contains(.downloads) ?? true
    }

    /// Unique IDs of the listed books whose files are kept on this device.
    func downloadedBookIDs(in books: [Book]) async -> Set<String> {
        let readerBooks = books.filter(usesReaderDownload)
        var ids = Set<String>()
        if !readerBooks.isEmpty {
            ids = Set(await importer.offlineAvailability().existingBooks(in: readerBooks).map(\.uniqueId))
        }
        let storage = profileSession?.localStorage ?? LocalStorageManager.shared
        let audioKeys = Set(storage.downloadedAudiobookIds())
        for book in books where !usesReaderDownload(book) {
            if storage.isAudiobookDownloaded(book, downloadedIds: audioKeys), storage.isAudiobookDownloaded(book) {
                ids.insert(book.uniqueId)
            }
        }
        return ids
    }

    func isSeriesDownloadRunning(_ id: String) -> Bool {
        seriesRuns[id] != nil
    }

    func isListingSeries(_ id: String) -> Bool {
        seriesRuns[id]?.isListing == true
    }

    /// The running series download's full listing, which can hold server books the library has not stored yet.
    func listedSeriesBooks(_ id: String) -> [Book]? {
        guard let run = seriesRuns[id], !run.isListing else { return nil }
        return run.listed
    }

    /// Why the run for this series is waiting, stopped early, or could not cover every source.
    func seriesDownloadNotice(_ id: String) -> String? {
        seriesRuns[id]?.deferralNotice ?? seriesNotices[id]
    }

    func seriesDownloadStatus(for books: [Book], downloadedIDs: Set<String>) -> SeriesDownloadStatus {
        let tasks = relevantTasksByBookKey()
        let waiting = waitingSeriesKeys
        return SeriesDownloadPolicy.status(
            of: books,
            state: { seriesState(of: $0, isDownloaded: downloadedIDs.contains($0.uniqueId), tasks: tasks, waiting: waiting) },
            transferProgress: { tasks[$0.downloadKey]?.progress ?? 0 }
        )
    }

    // The batch survives relaunch. Permission to use cellular data lasts only for this session.
    func downloadSeries(
        id: String,
        overrideCellular: Bool = false,
        listing: @escaping @MainActor () async -> SeriesDownloadListing
    ) {
        guard seriesRuns[id] == nil, !service.isRetired else { return }
        let token = UUID()
        seriesNotices[id] = nil
        seriesRuns[id] = SeriesRun(token: token, overrideCellular: overrideCellular)
        seriesRuns[id]?.task = Task { [weak self] in
            guard let self else { return }
            let end = await runSeries(id: id, token: token, listing: listing)
            conclude(id: id, token: token, end)
        }
    }

    /// Continues the batches this profile saved before it was last closed.
    func restoreSeriesDownloads() {
        guard let seriesQueue, !service.isRetired else { return }
        let records: [SeriesDownloadRecord]
        do {
            records = try seriesQueue.pendingBatches()
        } catch {
            AppLogger.network.error("Series download queue unreadable: \(error.localizedDescription)")
            return
        }
        for record in records where seriesRuns[record.id] == nil {
            let token = UUID()
            var run = SeriesRun(token: token, overrideCellular: false)
            run.isListing = false
            run.record = record
            seriesRuns[record.id] = run
            startDrain(id: record.id, token: token)
        }
    }

    /// Books still waiting are dropped; a transfer already handed to the service finishes or is cancelled on its own.
    func stopSeriesDownload(id: String) {
        seriesRuns[id]?.task?.cancel()
        seriesRuns[id] = nil
        do {
            try seriesQueue?.remove(id: id)
        } catch {
            AppLogger.network.error("Series download queue not cleared: \(error.localizedDescription)")
            seriesNotices[id] = Self.seriesQueueSaveFailure
        }
    }

    private func runSeries(
        id: String, token: UUID, listing: @MainActor () async -> SeriesDownloadListing
    ) async -> SeriesRunEnd {
        let listed = await listing()
        guard !service.isRetired, seriesRuns[id]?.token == token else { return .abandoned }
        if !listed.unreachedSources.isEmpty {
            seriesNotices[id] = "Couldn't list every book from \(listed.unreachedSources.formatted(.list(type: .and))). Try again to pick up the rest."
        }
        let targets = SeriesDownloadPolicy.targets(in: listed.books) { liveSeriesState(of: $0) }
        seriesRuns[id]?.listed = listed.books
        guard !targets.isEmpty else { return .finished }
        // Rows decide how a relaunch finds each book again: a stored book must still be in the library.
        let stored = await appState.bookStore.booksByUniqueIds(Set(targets.map(\.uniqueId)))
        guard !service.isRetired, seriesRuns[id]?.token == token else { return .abandoned }
        let record = SeriesDownloadRecord(
            id: id,
            entries: targets.map {
                SeriesDownloadEntry(
                    book: $0,
                    isStored: stored[$0.uniqueId] != nil,
                    sourceFingerprint: seriesSourceFingerprint(for: $0.providerId)
                )
            }
        )
        guard persist(record, token: token) else { return .abandoned }
        seriesRuns[id]?.books = Dictionary(
            zip(record.entries.map(\.uniqueId), targets), uniquingKeysWith: { first, _ in first }
        )
        seriesRuns[id]?.isListing = false
        return await drainSeries(id: id, token: token)
    }

    private func startDrain(id: String, token: UUID) {
        seriesRuns[id]?.task = Task { [weak self] in
            guard let self else { return }
            let end = await drainSeries(id: id, token: token)
            conclude(id: id, token: token, end)
        }
    }

    private func conclude(id: String, token: UUID, _ end: SeriesRunEnd) {
        guard seriesRuns[id]?.token == token else { return }
        switch end {
        case .finished:
            if let unavailable = seriesRuns[id]?.unavailable, unavailable > 0, seriesNotices[id] == nil {
                seriesNotices[id] = unavailable == 1
                    ? "1 book is no longer available from its source."
                    : "\(unavailable.formatted()) books are no longer available from their source."
            }
            seriesRuns[id] = nil
            do {
                try seriesQueue?.remove(id: id)
            } catch {
                AppLogger.network.error("Series download queue not cleared: \(error.localizedDescription)")
                seriesNotices[id] = Self.seriesQueueSaveFailure
            }
        case .deferred:
            seriesRuns[id]?.task = nil
        case .abandoned:
            break
        }
    }

    /// Hands the batch's books to the service in order, saving each change before it is acted on.
    private func drainSeries(id: String, token: UUID) async -> SeriesRunEnd {
        while true {
            guard !service.isRetired, let run = seriesRuns[id], run.token == token, var record = run.record else {
                return .abandoned
            }
            guard let entry = record.entries.first else { return .finished }
            if let reason = seriesBlockedReason(overrideCellular: run.overrideCellular) {
                seriesRuns[id]?.deferralNotice = reason
                return .deferred
            }
            var resolution: SeriesBookResolution
            if entry.sourceFingerprint != seriesSourceFingerprint(for: entry.providerId) {
                resolution = .missing
            } else if let listed = run.books[entry.uniqueId] {
                resolution = .book(listed)
            } else {
                resolution = await resolveSeriesBook(entry)
                guard !service.isRetired, seriesRuns[id]?.token == token else { return .abandoned }
                if entry.sourceFingerprint != seriesSourceFingerprint(for: entry.providerId) { resolution = .missing }
            }

            var attempted = false
            var failed = false
            switch resolution {
            case .unreachable:
                seriesRuns[id]?.deferralNotice = "Couldn't reach the server. The series continues when it's back."
                return .deferred
            case .missing:
                seriesRuns[id]?.unavailable += 1
            case .book(let book):
                // The book may have been saved or queued on its own while earlier ones transferred.
                let existing = relevantTasksByBookKey()[book.downloadKey]
                switch SeriesDownloadPolicy.step(
                    admissions: entry.admissions, isDownloaded: isDownloaded(book), isSupported: canDownload(book),
                    taskStatus: existing?.status
                ) {
                case .skip:
                    break
                case .fail:
                    attempted = true
                    failed = true
                case .awaitTransfer:
                    await awaitTransfer(of: book.downloadKey)
                    guard !service.isRetired, seriesRuns[id]?.token == token else { return .abandoned }
                    attempted = true
                    failed = !isDownloaded(book) && relevantTasksByBookKey()[book.downloadKey]?.status == .failed
                case .download:
                    record.entries[0].admissions += 1
                    guard persist(record, token: token) else { return .abandoned }
                    // The per-book download replaces a failed entry, which is how a single book is retried.
                    await service.download(book: book, overrideCellular: run.overrideCellular)
                    guard !service.isRetired, seriesRuns[id]?.token == token else { return .abandoned }
                    let outcome = service.tasks.last { $0.bookId == book.downloadKey }
                    let downloaded = isDownloaded(book)
                    let resumeBlocked = existing?.status == .paused && outcome?.status == .paused
                        && service.downloadBlockedReason != nil
                    // No queue entry means the network check turned the book away, and a paused transfer resumes only
                    // under the Settings cellular rule; either way the book was never admitted and waits with the rest.
                    if !downloaded, outcome == nil || resumeBlocked {
                        record.entries[0].admissions -= 1
                        guard persist(record, token: token) else { return .abandoned }
                        seriesRuns[id]?.deferralNotice =
                            seriesBlockedReason(overrideCellular: !resumeBlocked && run.overrideCellular)
                            ?? Self.seriesWaitingForNetwork
                        return .deferred
                    }
                    attempted = true
                    failed = outcome?.status == .failed
                }
            }

            record.entries.removeFirst()
            if attempted { record.consecutiveFailures = failed ? record.consecutiveFailures + 1 : 0 }
            // Every failure raises its own alert, so a source that keeps failing is not asked for the whole series.
            if record.consecutiveFailures >= Self.seriesFailureLimit {
                seriesNotices[id] = "Stopped after \(Self.seriesFailureLimit) downloads failed in a row. Try again to continue."
                return .finished
            }
            guard record.entries.isEmpty || persist(record, token: token) else { return .abandoned }
            seriesRuns[id]?.record = record
        }
    }

    /// A batch saved without its book row looks the book up from its own connection; nothing else may stand in for it.
    private func resolveSeriesBook(_ entry: SeriesDownloadEntry) async -> SeriesBookResolution {
        let deleted = (profileSession?.deletedBooks ?? DeletedBooksTombstoneStore.shared).allDeleted
        if entry.usesFingerprints {
            var cursor: Book?
            while !Task.isCancelled {
                let page: [Book]
                if entry.libraryId.isEmpty {
                    page = await appState.bookStore.pagedBooks(providerId: entry.providerId, after: cursor, limit: 200, mediaType: nil)
                } else {
                    page = await appState.bookStore.pagedBooks(
                        libraryId: entry.libraryId, providerId: entry.providerId, after: cursor, limit: 200
                    )
                }
                if let book = page.first(where: entry.identifies) {
                    return deleted.contains(book.downloadKey) ? .missing : .book(book)
                }
                guard page.count == 200, let last = page.last, last.uniqueId != cursor?.uniqueId else { break }
                cursor = last
            }
            return .missing
        }
        guard !deleted.contains(entry.downloadKey) else { return .missing }
        var stored = appState.bookInMemory(uniqueId: entry.uniqueId)
        if stored == nil { stored = await appState.bookStore.book(uniqueId: entry.uniqueId) }
        if let stored { return entry.identifies(stored) ? .book(stored) : .missing }
        guard !entry.isStored, let provider = appState.getProvider(entry.providerId) else { return .missing }
        do {
            let book = try await provider.fetchFullBookDetails(bookId: entry.bookId, libraryId: entry.libraryId)
            return entry.identifies(book) ? .book(book) : .missing
        } catch {
            switch error as? ProviderError {
            case .unauthorized, .rateLimited: return .unreachable
            default: break
            }
            return RemoteCatalogConnectivity.isUnavailable(error) ? .unreachable : .missing
        }
    }

    private func seriesSourceFingerprint(for id: UUID) -> String? {
        guard let connection = appState.providerConnections.connections.first(where: { $0.id == id && !$0.isArchived })
        else { return nil }
        return SeriesDownloadEntry.fingerprint(for: connection)
    }

    private func awaitTransfer(of key: String) async {
        while !Task.isCancelled, !service.isRetired, service.tasks.contains(where: { $0.bookId == key && $0.isActive }) {
            try? await Task.sleep(for: .milliseconds(500))
        }
    }

    private func resumeDeferredSeriesRuns() {
        guard !service.isRetired else { return }
        for (id, run) in seriesRuns where !run.isListing && run.task == nil
            && seriesBlockedReason(overrideCellular: run.overrideCellular) == nil {
            seriesRuns[id]?.deferralNotice = nil
            startDrain(id: id, token: run.token)
        }
    }

    private func seriesBlockedReason(overrideCellular: Bool) -> String? {
        if !service.isNetworkAvailable { return Self.seriesWaitingForNetwork }
        if service.isCellularWithDownloadsDisabled && !overrideCellular {
            return "Waiting for Wi-Fi. Cellular downloads are off in Settings."
        }
        return nil
    }

    /// Saves the batch before anything acts on it. A batch that can't be saved stops, so a relaunch never repeats work
    /// the saved copy no longer describes beyond the last book it named.
    private func persist(_ record: SeriesDownloadRecord, token: UUID) -> Bool {
        guard seriesRuns[record.id]?.token == token else { return false }
        if let seriesQueue {
            do {
                try seriesQueue.save(record)
            } catch {
                AppLogger.network.error("Series download queue not saved: \(error.localizedDescription)")
                seriesNotices[record.id] = Self.seriesQueueSaveFailure
                seriesRuns[record.id] = nil
                return false
            }
        }
        seriesRuns[record.id]?.record = record
        return true
    }

    private static let seriesFailureLimit = 3
    private static let seriesWaitingForNetwork = "Waiting for a network connection."
    private static let seriesQueueSaveFailure = "Couldn't save the series download queue. Try again to continue."

    private var waitingSeriesKeys: Set<String> {
        Set(seriesRuns.values.flatMap { $0.record?.entries.map(\.downloadKey) ?? [] })
    }

    private func relevantTasksByBookKey() -> [String: BookDownloadTask] {
        tasks.reduce(into: [:]) { result, task in
            if let current = result[task.bookId],
                current.isActive != task.isActive ? current.isActive : current.updatedAt >= task.updatedAt {
                return
            }
            result[task.bookId] = task
        }
    }

    private func liveSeriesState(of book: Book) -> SeriesDownloadState {
        seriesState(of: book, isDownloaded: isDownloaded(book), tasks: relevantTasksByBookKey(), waiting: waitingSeriesKeys)
    }

    private func seriesState(
        of book: Book, isDownloaded: Bool, tasks: [String: BookDownloadTask], waiting: Set<String>
    ) -> SeriesDownloadState {
        if isDownloaded { return .downloaded }
        guard canDownload(book) else { return .unsupported }
        if waiting.contains(SeriesDownloadEntry.queueKey(for: book)) { return .active }
        switch tasks[book.downloadKey]?.status {
        case .queued, .downloading: return .active
        case .failed: return .failed
        case .paused, .cancelled, .completed, nil: return .available
        }
    }

    @discardableResult
    func removeDownload(for book: Book) async -> Bool {
        if book.mediaType == .ebook {
            guard book.source != .local else { return false }
            await service.deleteDownload(book: book)
            NotificationCenter.default.post(name: .bookStoreDidChange, object: nil)
        } else if usesReaderDownload(book) {
            try? importer.deleteRemoteEbookArtifacts(for: book)
            importer.removeReadaloudCache(forBookId: book.ebookStorageID, stableId: book.stableId)
            if let url = appState.bookInMemory(uniqueId: book.uniqueId)?.ebookFileURL {
                let managed =
                    Self.isContained(url, in: importer.serverEbooksRoot)
                    || Self.isContained(url, in: importer.remoteReaderCacheRoot)
                    || Self.isContained(url, in: importer.readaloudCacheRoot)
                if managed {
                    appState.mutateBook(uniqueId: book.uniqueId) { $0.ebookFileURL = nil }
                }
            }
            NotificationCenter.default.post(name: .bookStoreDidChange, object: nil)
        } else {
            await service.deleteDownload(book: book)
        }
        revision &+= 1
        return !isDownloaded(book)
    }

    func removeLibraryDownload(for book: Book) async {
        await removeDownload(for: book)
    }

    nonisolated private static func isContained(_ url: URL, in root: URL) -> Bool {
        let path = url.standardizedFileURL.path
        let rootPath = root.standardizedFileURL.path
        return path == rootPath || path.hasPrefix(rootPath + "/")
    }

    nonisolated private static func sizeOfItem(at url: URL) -> Int64 {
        let keys: Set<URLResourceKey> = [.isDirectoryKey, .fileSizeKey]
        guard let values = try? url.resourceValues(forKeys: keys) else { return 0 }
        if values.isDirectory != true {
            return Int64(values.fileSize ?? 0)
        }

        guard
            let enumerator = FileManager.default.enumerator(
                at: url,
                includingPropertiesForKeys: Array(keys),
                options: [.skipsHiddenFiles]
            )
        else { return 0 }

        var total: Int64 = 0
        while let fileURL = enumerator.nextObject() as? URL {
            total += Int64((try? fileURL.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0)
        }
        return total
    }
}
