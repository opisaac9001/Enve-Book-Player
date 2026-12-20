import Foundation
import Logging

@MainActor
@Observable
final class ReaderOpenCoordinator {
    static let shared = ReaderOpenCoordinator()

    enum Phase: Equatable {
        case downloading
        case preparing
        case failed(String)
    }

    struct Activity: Identifiable, Equatable {
        let id: UUID
        let book: Book
        let locator: String?
        var phase: Phase
        var directProgress: Double?
    }

    private(set) var activity: Activity?
    private(set) var readingSequence: [String]?

    @ObservationIgnored private let appState: AppState
    @ObservationIgnored private let downloads: UnifiedDownloadService
    @ObservationIgnored private let linkedProgress: LinkedBookProgressCoordinator
    @ObservationIgnored private let present: (Book) -> Void
    @ObservationIgnored private let pullRemoteProgress: (Book) async -> Void
    @ObservationIgnored private let localProgressWait: TimeInterval
    @ObservationIgnored private var requestTask: Task<Void, Never>?
    @ObservationIgnored private var requestedBookID: String?
    @ObservationIgnored private var preparedAsset: (bookID: String, owner: String)?

    private unowned let profileSession: ProfileSession

    init(
        appState: AppState = .shared,
        downloads: UnifiedDownloadService = .shared,
        linkedProgress: LinkedBookProgressCoordinator = .shared,
        present: ((Book) -> Void)? = nil,
        profileSession: ProfileSession = .owner,
        pullRemoteProgress: ((Book) async -> Void)? = nil,
        localProgressWait: TimeInterval = 0.25
    ) {
        self.profileSession = profileSession
        self.appState = appState
        self.downloads = downloads
        self.linkedProgress = linkedProgress
        self.localProgressWait = localProgressWait
        self.pullRemoteProgress = pullRemoteProgress ?? { [unowned profileSession] book in
            if book.source == .webdav {
                await profileSession.webDAVActivity.refresh(book)
            }
            guard profileSession.isOwner, profileSession.serverSyncEnabled, !profileSession.isRetired,
                KOReaderSyncService.shared.config.autoSyncEnabled
            else { return }
            await KOReaderSyncService.shared.pullAndMerge(book: book)
        }
        self.present =
            present ?? { [lastOpened = profileSession.lastOpened, defaults = profileSession.defaults] book in
                if !PeekModeStore(defaults: defaults).isPeeking(book) {
                    lastOpened.record(book)
                }
                appState.presentation.selectedEbookForDetail = book
            }
    }

    // Only pass a locator for an explicit jump. A stale book copy could overwrite newer server progress.
    func open(_ book: Book, at locator: String? = nil, readingSequence: [String]? = nil) {
        let requestedLocator = locator?.isEmpty == false ? locator : nil
        if requestedBookID == book.uniqueId, requestTask != nil {
            return
        }
        if requestedLocator != nil {
            AppLogger.general.info("[ReaderOpen] opening at an explicit locator bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: book.stableId))")
        }

        cancelCurrentRequest(removeActivity: true, preservingPreparedBookID: book.uniqueId)
        self.readingSequence = readingSequence?.contains(book.uniqueId) == true ? readingSequence : nil

        let hasLocalFile = hasLocalReaderFile(book)
        guard requiresPreparation(book, hasLocalFile: hasLocalFile) else {
            requestedBookID = book.uniqueId
            requestTask = Task { @MainActor [weak self] in
                guard let self else { return }
                let resolved = await self.resolveLinkedProgress(
                    for: book,
                    requestedLocator: requestedLocator,
                    hasLocalFile: hasLocalFile
                )
                guard !Task.isCancelled, self.requestedBookID == book.uniqueId else { return }
                self.present(resolved)
                self.requestTask = nil
                self.requestedBookID = nil
            }
            return
        }

        let requestID = UUID()
        requestedBookID = book.uniqueId
        activity = Activity(
            id: requestID,
            book: book,
            locator: requestedLocator,
            phase: .downloading,
            directProgress: nil
        )
        requestTask = Task { @MainActor [weak self] in
            await self?.prepareAndOpen(
                book,
                requestID: requestID,
                requestedLocator: requestedLocator
            )
        }
    }

    func retire() async {
        let task = requestTask
        cancel()
        await task?.value
    }

    func cancel() {
        cancelCurrentRequest(removeActivity: true)
    }

    func retry() {
        guard let activity else { return }
        cancelCurrentRequest(removeActivity: true)
        open(activity.book, at: activity.locator, readingSequence: readingSequence)
    }

    func dismissFailure() {
        guard let currentActivity = activity, case .failed = currentActivity.phase else { return }
        activity = nil
    }

    private func prepareAndOpen(
        _ book: Book,
        requestID: UUID,
        requestedLocator: String?
    ) async {
        let owner = "reader-preparation-\(requestID)"
        let cache = profileSession.readingCache
        var handedToReader = false
        defer {
            if !handedToReader {
                Task { await cache.release(owner: owner) }
            }
        }
        do {
            await cache.protect([profileSession.ebooks.remoteReaderCacheRoot], owner: owner)
            try Task.checkCancellation()
            let fileURL = try await downloads.prepareReaderAsset(for: book) { [weak self] progress in
                Task { @MainActor [weak self] in
                    guard self?.activity?.id == requestID else { return }
                    self?.activity?.directProgress = min(max(progress, 0), 1)
                }
            }
            try Task.checkCancellation()
            guard activity?.id == requestID else { return }

            activity?.phase = .preparing
            var prepared = await appState.bookStore.book(uniqueId: book.uniqueId) ?? book
            prepared.ebookFileURL = fileURL
            let resolved = await resolveLinkedProgress(
                for: prepared,
                requestedLocator: requestedLocator
            )
            try Task.checkCancellation()
            guard activity?.id == requestID else { return }
            appState.hotCache.insert(PeekModeStore(defaults: profileSession.defaults).isPeeking(prepared) ? prepared : resolved)
            preparedAsset = (book.uniqueId, owner)
            cache.retainPreparation(owner: owner, for: book.uniqueId)
            handedToReader = true
            present(resolved)
            activity = nil
            requestTask = nil
            requestedBookID = nil
        } catch is CancellationError {
            guard activity?.id == requestID else { return }
            activity = nil
            requestTask = nil
            requestedBookID = nil
        } catch {
            guard activity?.id == requestID else { return }
            activity?.phase = .failed(error.localizedDescription)
            requestTask = nil
        }
    }

    func hasLocalReaderFile(_ book: Book) -> Bool {
        downloads.existingReaderAsset(for: book)?.isFileURL == true
    }

    func requiresPreparation(_ book: Book, hasLocalFile: Bool) -> Bool {
        if book.source == .local || book.isComic || book.isReadAloudBook {
            return false
        }
        if appState.providerConnections.capability(ServerPageProvider.self, for: book)?.canStreamPages(for: book) == true {
            return false
        }
        if hasLocalFile {
            return false
        }
        if GrimmoryEpubStreaming.isEligible(book) {

            return false
        }
        return book.mediaType == .ebook
            || book.hasAlternateFormat
            || book.epub3Features?.hasMediaOverlay == true
    }

    private func resolveLinkedProgress(
        for book: Book,
        requestedLocator: String?,
        hasLocalFile: Bool = false
    ) async -> Book {
        if PeekModeStore(defaults: profileSession.defaults).isPeeking(book) {
            var preview = book
            if let requestedLocator { preview.epubLocator = requestedLocator }
            return preview
        }
        if let requestedLocator {
            var requested = book
            requested.epubLocator = requestedLocator
            guard book.mediaType == .ebook,
                let progression = Book.progressFromEbookLocator(requestedLocator)
            else {
                return requested
            }

            let observedAt = Date()
            requested.ebookProgress = progression
            requested.isFinished = progression >= Book.finishedProgressThreshold
            requested.serverReadStatus = requested.isFinished ? "READ" : nil
            requested.lastUpdate = observedAt
            if appState.mutateBook(
                uniqueId: requested.uniqueId,
                {
                    $0.epubLocator = requestedLocator
                    $0.ebookProgress = progression
                    $0.isFinished = progression >= Book.finishedProgressThreshold
                    $0.serverReadStatus = progression >= Book.finishedProgressThreshold ? "READ" : nil
                    $0.lastUpdate = observedAt
                }
            ) == nil {
                appState.hotCache.insert(requested)
            }
            profileSession.ebookLinks.saveLinks()
            await appState.bookStore.updateEbookProgress(
                uniqueId: requested.uniqueId,
                ebookProgress: progression,
                epubLocator: requestedLocator,
                isFinished: requested.isFinished,
                lastUpdate: observedAt
            )
            await linkedProgress.recordEbookProgress(
                book: requested,
                progression: progression,
                observedAt: observedAt,
                authoritative: true
            )
            return requested
        }

        if hasLocalFile, book.mediaType == .ebook, !book.isComic, !book.hasEPUB3MediaOverlay {
            _ = try? await PlaybackStartupDeadline.run(seconds: localProgressWait) { [pullRemoteProgress] in
                await pullRemoteProgress(book)
            }
        } else {
            await pullRemoteProgress(book)
        }
        guard !Task.isCancelled, !profileSession.isRetired else { return book }
        await linkedProgress.reconcilePair(for: book)
        if let current = appState.bookInMemory(uniqueId: book.uniqueId) {
            return current
        }
        // Outside the in-memory window the reader's saves and conflict choices would have nothing to mutate.
        if let stored = await appState.bookStore.book(uniqueId: book.uniqueId) {
            appState.hotCache.insert(stored)
            return stored
        }
        return book
    }

    private func cancelCurrentRequest(removeActivity: Bool, preservingPreparedBookID: String? = nil) {
        if let preparedAsset, preparedAsset.bookID != preservingPreparedBookID {
            self.preparedAsset = nil
            profileSession.readingCache.discardPreparation(owner: preparedAsset.owner, for: preparedAsset.bookID)
            Task { [cache = profileSession.readingCache] in await cache.release(owner: preparedAsset.owner) }
        }
        if let book = activity?.book {
            downloads.cancelReaderAssetPreparation(for: book)
        }
        requestTask?.cancel()
        requestTask = nil
        requestedBookID = nil
        if removeActivity {
            activity = nil
        }
    }
}
