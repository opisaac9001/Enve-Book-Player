import Foundation
import Logging
@preconcurrency import ReadiumNavigator
@preconcurrency import ReadiumShared
import UIKit

@MainActor
protocol ReaderProgressHosting: AnyObject {
    var progressReaderState: ClassicReaderModel.State { get }
    var progressEngineAdapter: (any ReaderEngineAdapter)? { get }
    var progressPublication: Publication? { get }
    var progressPublicationFileURL: URL? { get }
    /// While Listen Along has the linked audiobook loaded, reading saves never move its listening position.
    var progressPreservesListeningPosition: Bool { get }
    var progressBridgeSession: EpubBridgeSession? { get }
    var progressCurrentProgress: Double? { get set }
    var progressObservedProgression: Double? { get }
    var progressSectionTitle: String? { get }
    var progressTotalPages: Int { get }
    var progressComicPageIndex: Int { get }
    var progressLastVisibleComicPageIndex: Int { get }
    var progressStablePDFPageIndex: Int { get }
    var progressPDFController: PDFReaderController? { get }
    func progressLocatorAtOrBefore(progression: Double) -> Locator?
    func progressRestorePDFPage(_ index: Int)
    func progressRestoreComicPage(_ index: Int)
}

// A checkpoint may only be written once a user interaction has been rendered.
struct ReaderBridgeWriteGate: Equatable {
    private(set) var isWriteArmed = false
    private(set) var isUserInteractionPending = false
    private(set) var hasCommittedUserPosition = false

    mutating func noteUserInteraction() {
        isUserInteractionPending = true
    }

    mutating func armIfUserInteractionPending() {
        guard isUserInteractionPending else { return }
        isUserInteractionPending = false
        isWriteArmed = true
    }

    mutating func noteCommittedWrite() {
        isWriteArmed = false
        hasCommittedUserPosition = true
    }

    mutating func reset() {
        self = ReaderBridgeWriteGate()
    }
}

// Positions the reader holds without the user moving: where it opened or restored to, or what it last saved or pushed.
// Saving or pushing one of them again would restamp an unchanged position as newer.
struct ReaderPositionBaseline {
    private enum Anchor: Equatable {
        case exact(String)
        case fragments(href: String, [String])
        case page(href: String, progression: Double?, totalProgression: Double?)
    }

    private struct Position {
        let progression: Double
        let anchor: Anchor?
    }

    private static let tolerance = 0.000_001
    private var positions: [Position]

    init(progression: Double, locatorJSON: String?) {
        positions = [Position(progression: progression, anchor: Self.anchor(for: locatorJSON))]
    }

    func contains(progression: Double, locatorJSON: String?) -> Bool {
        let candidate = Position(progression: progression, anchor: Self.anchor(for: locatorJSON))
        return positions.contains { Self.matches($0, candidate) }
    }

    mutating func include(progression: Double, locatorJSON: String?) {
        guard !contains(progression: progression, locatorJSON: locatorJSON) else { return }
        positions.append(Position(progression: progression, anchor: Self.anchor(for: locatorJSON)))
    }

    private static func matches(_ lhs: Position, _ rhs: Position) -> Bool {
        let sameProgression = abs(lhs.progression - rhs.progression) <= tolerance
        switch (lhs.anchor, rhs.anchor) {
        case (nil, nil):
            return sameProgression
        case (.exact(let a), .exact(let b)):
            return a == b
        case (.fragments(let aHref, let a), .fragments(let bHref, let b)):
            return aHref == bHref && a == b
        case (.page(let aHref, let aProgression, let aTotal), .page(let bHref, let bProgression, let bTotal)):
            return aHref == bHref
                && sameFraction(aProgression, bProgression)
                && sameFraction(aTotal, bTotal)
                && sameProgression
        default:
            return false
        }
    }

    private static func sameFraction(_ lhs: Double?, _ rhs: Double?) -> Bool {
        guard let lhs, let rhs else { return true }
        return abs(lhs - rhs) <= tolerance
    }

    // Enrichment only adds `text`, so a locator's identity is its resource plus fragments or page offsets.
    private static func anchor(for locatorJSON: String?) -> Anchor? {
        guard let raw = locatorJSON?.trimmingCharacters(in: .whitespacesAndNewlines), !raw.isEmpty else {
            return nil
        }
        if let cfi = EpubLocationBridge.canonicalFullEPUBCFI(EpubLocationBridge.epubCFI(from: raw)) {
            return .exact(cfi)
        }
        guard let data = raw.data(using: .utf8),
            let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
            let href = json["href"] as? String
        else {
            return .exact(raw)
        }
        let locations = json["locations"] as? [String: Any] ?? [:]
        let normalizedHref = EpubLocationBridge.normalizedHref(href)
        let fragments = (locations["fragments"] as? [String] ?? []).filter { !$0.hasPrefix("t=") }
        if !fragments.isEmpty {
            return .fragments(href: normalizedHref, fragments)
        }
        return .page(
            href: normalizedHref,
            progression: (locations["progression"] as? NSNumber)?.doubleValue,
            totalProgression: (locations["totalProgression"] as? NSNumber)?.doubleValue
        )
    }
}

struct ReaderReadAloudPositionCommit {
    let progression: Double
    let locatorJSON: String?
    let audioTime: TimeInterval
    let audioDuration: TimeInterval
    let observedAt: Date
    let isAuthoritative: Bool
    let schedulesRemoteSync: Bool

    func applyingEbookPosition(to book: Book) -> Book {
        var updated = book
        updated.ebookProgress = progression
        updated.epubLocator = locatorJSON
        updated.lastUpdate = observedAt
        return updated
    }
}

@MainActor
final class ReaderProgressController {
    weak var host: (any ReaderProgressHosting)?

    private let book: Book
    private let providerResolver: any LibraryProviderResolving
    private let libraryCache: LibraryBookCache
    private let bookStore: BookStoreRepository
    private let locatorProgress: ReaderLocatorProgress
    private let readAloud: ReaderReadAloudController

    private var hydrateTask: Task<String?, Never>?
    private var hydratedResetAt: Date?
    private var hydrationApplyTask: Task<Void, Never>?
    private(set) var hasResolvedInitialHydration = false
    private var initialEPUBLocationAtOpen: Locator?
    private var userNavigatedEPUBBeforeHydration = false
    private var lastRenderedEngineRelocation: ReaderEngineRelocation?

    private var bridgeWriteGate = ReaderBridgeWriteGate()
    // Opening, including a restore to a newer server position, is not a reading position of its own.
    private var hasReaderActivitySinceOpen = false
    private var readiumBridgeRestoreTask: Task<Void, Never>?

    private var autoSaveTimer: Timer?
    private var serverSyncTask: Task<Void, Never>?
    private var locatorEnrichmentTask: Task<Void, Never>?
    private var progressSaveTask: Task<Void, Never>?
    private var lastReadAloudPosition: ReaderReadAloudPositionCommit?
    private var savedPosition: ReaderPositionBaseline
    private var pushedPosition: ReaderPositionBaseline

    // Storyteller positions persist only on deliberate activity, so nil also gates the save.
    var storytellerPositionActivityAt: Date?

    private var isRetired = false
    private let profileSession: ProfileSession
    private(set) var isPeeking: Bool

    init(
        book: Book,
        providerResolver: any LibraryProviderResolving,
        libraryCache: LibraryBookCache,
        bookStore: BookStoreRepository,
        locatorProgress: ReaderLocatorProgress,
        readAloud: ReaderReadAloudController,
        profileSession: ProfileSession = .owner
    ) {
        self.profileSession = profileSession
        isPeeking = PeekModeStore(defaults: profileSession.defaults).isPeeking(book)
        self.book = book
        self.providerResolver = providerResolver
        self.libraryCache = libraryCache
        self.bookStore = bookStore
        self.locatorProgress = locatorProgress
        self.readAloud = readAloud
        savedPosition = ReaderPositionBaseline(
            progression: book.canonicalEbookProgress,
            locatorJSON: book.epubLocator
        )
        pushedPosition = savedPosition
    }

    deinit {
        locatorEnrichmentTask?.cancel()
        progressSaveTask?.cancel()
        readiumBridgeRestoreTask?.cancel()
        hydrationApplyTask?.cancel()
    }

    private var bookDiagnosticID: String { DiagnosticLogSanitizer.identifier(for: book.stableId) }
    private var state: ClassicReaderModel.State { host?.progressReaderState ?? .loading }
    private var engineAdapter: (any ReaderEngineAdapter)? { host?.progressEngineAdapter }
    private var bridgeSession: EpubBridgeSession? { host?.progressBridgeSession }
    private var observedProgression: Double? { host?.progressObservedProgression }

    private var currentProgress: Double? {
        get { host?.progressCurrentProgress }
        set { host?.progressCurrentProgress = newValue }
    }

    func trackFromHere() {
        guard isPeeking, !isRetired else { return }
        PeekModeStore(defaults: profileSession.defaults).track(book)
        isPeeking = false
        hasResolvedInitialHydration = true
        noteUserNavigation(afterRenderedMove: true)
        armBridgeWriteIfUserInteractionPending()
        saveProgress()
    }

    func beginHydration() {
        guard !isPeeking else { return }
        hasResolvedInitialHydration = false
        hydratedResetAt = nil
        hydrateTask = Task { await hydrateServerPositionIfNeeded() }
    }

    func beginRestorationWhenReady() {
        if isPeeking {
            completeInitialHydration()
            return
        }
        if !book.isStorytellerReadAloud, !book.hasEPUB3MediaOverlay,
            let fileURL = host?.progressPublicationFileURL,
            fileURL.isFileURL, FileManager.default.fileExists(atPath: fileURL.path) {
            switch state {
            case .readyEPUB, .readyFoliate: completeInitialHydration()
            default: break
            }
        }
        hydrationApplyTask = Task { [weak self] in await self?.applyHydratedServerPositionWhenReady() }
    }

    func noteInitialLocation(_ locator: Locator?) {
        initialEPUBLocationAtOpen = locator
    }

    private func hydrateServerPositionIfNeeded() async -> String? {
        guard profileSession.serverSyncEnabled else { return nil }
        guard profileSession.pendingSync.entries[book.stableId]?.domainRaw != "ebook" else { return nil }
        #if os(iOS)
        let target = profileSession.progress.syncProgressToServer
            ? await profileSession.engine.grimmoryUploads.linkedBook(for: book) ?? book : book
        #else
        let target = book
        #endif
        guard profileSession.pendingSync.entries[target.stableId]?.domainRaw != "ebook",
              let provider = providerResolver.provider(for: target.providerId),
            !profileSession.pendingBookEdits.hasGrimmoryReset(for: target, connection: provider.connection),
            provider.syncCapability.contains(.pullProgress)
        else { return nil }
        if book.isStorytellerReadAloud,
            let storyteller = provider as? StorytellerProvider
        {
            return await hydrateStorytellerPosition(through: storyteller)
        }
        guard let progressProvider = provider as? any EbookProgressPulling,
            let result = try? await progressProvider.fetchEbookProgress(for: target)
        else { return nil }

        guard profileSession.serverSyncEnabled else { return nil }
        guard profileSession.pendingSync.entries[book.stableId]?.domainRaw != "ebook" else { return nil }
        guard profileSession.pendingSync.entries[target.stableId]?.domainRaw != "ebook" else { return nil }
        guard !profileSession.pendingBookEdits.hasGrimmoryReset(for: target, connection: provider.connection) else { return nil }
        let serverProgress = result.progress
        let serverLocator = result.locator
        let serverDate = result.updatedAt ?? .distantPast
        if target.source == .enveLibrary, serverProgress == 0, serverLocator == nil, let timestamp = result.updatedAt {
            guard !hasReaderActivitySinceOpen, !userNavigatedEPUBBeforeHydration,
                await profileSession.sync.applyLibraryReset(for: book, domain: .ebook, at: timestamp)
            else { return nil }
            guard !hasReaderActivitySinceOpen, !userNavigatedEPUBBeforeHydration else { return nil }
            hydratedResetAt = timestamp
            currentProgress = 0
            includeUnmovedPosition(progression: 0, locatorJSON: nil)
            return nil
        }
        let sourceName = provider.connection.name.isEmpty
            ? provider.connection.type.rawValue
            : provider.connection.name
        let local = await MainActor.run { () -> (direction: SyncDirection, book: Book, progress: Double, locator: String?)? in
            guard let current = libraryCache.bookInMemory(uniqueId: self.book.uniqueId) else { return nil }
            let localProgress = current.canonicalEbookProgress
            let localDate = current.lastUpdate

            var direction = ProgressConflictResolver.resolve(
                localPosition: localProgress,
                localDate: localDate,
                serverPosition: serverProgress,
                serverDate: serverDate,
                protectsAgainstBackwardProgress: true,
                localLocator: current.epubLocator,
                serverLocator: serverLocator
            )
            // SyncCoordinator.pullOnOpen may already have stored this server position; the open reader still has to move to it.
            if direction == .none, current.lastUpdate == serverDate, self.book.lastUpdate != serverDate {
                direction = .pull
            }
            if direction == .conflict {
                // A backward server position only hydrates once the tracker has seen the server advance
                // from it on its own. Otherwise SyncCoordinator's conflict prompt owns the decision.
                let verdict = profileSession.rewindTracker.assess(
                    scope: RemoteProgressScope(book: current, domain: .ebook, source: sourceName),
                    observation: RemoteProgressObservation(
                        progress: serverProgress,
                        positionSeconds: nil,
                        locator: serverLocator,
                        observedAt: serverDate
                    ),
                    localProgress: localProgress
                )
                direction = verdict == .confirmed ? .pull : SyncDirection.none
            }
            return (direction, current, localProgress, current.epubLocator)
        }
        guard let local else { return nil }

        if local.direction == .push, local.book.source == .storyteller, provider is StorytellerProvider
        {
            var syncBook = syncSourceBook(for: local.book)
            syncBook.ebookProgress = local.progress
            syncBook.epubLocator = local.locator
            syncBook.lastUpdate = local.book.lastUpdate
            await profileSession.sync.pushProgress(
                book: syncBook,
                forceImmediate: true,
                domain: .ebook
            )
            return nil
        }

        guard local.direction == .pull else { return nil }

        let hydratedBook = await MainActor.run { () -> Book? in
            guard
                let updated = libraryCache.mutateBook(
                    uniqueId: self.book.uniqueId,
                    { book in
                        book.ebookProgress = serverProgress
                        if let loc = serverLocator, !loc.isEmpty {
                            book.epubLocator = loc
                        } else if target.source == .booklore {
                            book.epubLocator = nil
                        }
                        book.lastUpdate = serverDate
                    }
                )
            else { return nil }
            profileSession.ebookLinks.saveLinks()

            AppLogger.sync.debug("Hydrated server position bookDiagnosticID=\(bookDiagnosticID) percent=\(Int(serverProgress * 100))")
            return updated
        }
        guard let hydratedBook else { return nil }
        includeUnmovedPosition(progression: serverProgress, locatorJSON: hydratedBook.epubLocator)
        #if os(iOS)
        await profileSession.engine.grimmoryUploads.mirrorPosition(of: hydratedBook)
        #endif
        await profileSession.linkedProgress.recordEbookProgress(
            book: hydratedBook,
            progression: serverProgress,
            observedAt: serverDate,
            authoritative: true
        )
        return (serverLocator?.isEmpty == false) ? serverLocator : nil
    }

    private func hydrateStorytellerPosition(
        through provider: StorytellerProvider
    ) async -> String? {
        guard
            let authoritative = await profileSession.playback.storytellerPositions.authoritativePosition(
                for: book,
                through: provider
            ),
            let position = await profileSession.playback.mediaOverlay.readingPosition(authoritative.position, for: book)
        else { return nil }
        let current = libraryCache.bookInMemory(uniqueId: book.uniqueId) ?? book
        guard profileSession.serverSyncEnabled, !Task.isCancelled, !hasReaderActivitySinceOpen,
            profileSession.pendingSync.entries[book.stableId]?.domainRaw != "ebook",
            position.canResumeReading(over: current)
        else { return nil }
        let updatedBook = libraryCache.mutateBook(uniqueId: book.uniqueId) { updated in
            updated.ebookProgress = position.progression
            updated.epubLocator = position.locatorJSON
            updated.lastUpdate = position.observedAt
            updated.isFinished = position.progression >= Book.finishedProgressThreshold
        }
        guard profileSession.serverSyncEnabled, let updatedBook else { return nil }
        includeUnmovedPosition(progression: position.progression, locatorJSON: position.locatorJSON)
        profileSession.ebookLinks.saveLinks()
        await bookStore.updateEbookProgress(
            uniqueId: updatedBook.uniqueId,
            ebookProgress: position.progression,
            epubLocator: position.locatorJSON,
            isFinished: updatedBook.isFinished,
            lastUpdate: position.observedAt
        )
        await profileSession.linkedProgress.recordEbookProgress(
            book: updatedBook,
            progression: position.progression,
            observedAt: position.observedAt,
            authoritative: true
        )
        return position.locatorJSON
    }

    private func completeInitialHydration() {
        hasResolvedInitialHydration = true
        includeRenderedPositionIfUnmoved()
        if let lastRenderedEngineRelocation {
            let readiumNavigator: EPUBNavigatorViewController? = {
                guard case .readyEPUB(let navigator) = state else { return nil }
                return navigator
            }()
            confirmBridgeRestore(from: lastRenderedEngineRelocation, readiumNavigator: readiumNavigator)
        }
    }

    private func applyHydratedServerPositionWhenReady() async {
        defer { completeInitialHydration() }
        var serverLocatorJSON = await hydrateTask?.value
        guard profileSession.serverSyncEnabled else { return }

        for _ in 0..<50 {
            if state.isReady { break }
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        guard profileSession.serverSyncEnabled else { return }
        if case .readyPDF = state {
            guard !hasReaderActivitySinceOpen,
                let currentBook = libraryCache.bookInMemory(uniqueId: book.uniqueId),
                let host
            else { return }
            let page = ReaderLocatorProgress.restorePDFPageIndex(book: currentBook, totalPages: host.progressTotalPages)
            host.progressRestorePDFPage(page)
            return
        }
        if case .readyComic = state {
            guard book.source == .booklore, !hasReaderActivitySinceOpen, let serverLocatorJSON,
                let page = ReaderLocatorProgress.parseComicLocator(serverLocatorJSON)
            else { return }
            host?.progressRestoreComicPage(page)
            return
        }
        if let hydratedResetAt, let start = await host?.progressPublication?.locate(progression: 0) {
            guard !hasReaderActivitySinceOpen, let current = libraryCache.bookInMemory(uniqueId: book.uniqueId),
                current.lastUpdate == hydratedResetAt, current.epubLocator == nil, current.canonicalEbookProgress == 0
            else { return }
            serverLocatorJSON = try? start.jsonString()
        }
        guard let serverLocatorJSON, let adapter = engineAdapter else { return }
        let usesMediaOverlayPosition = book.hasEPUB3MediaOverlay || readAloud.hasMediaOverlay

        func readerMovedSinceOpen() -> Bool {
            let currentLocation = adapter.currentLocatorJSON.flatMap {
                try? Locator(jsonString: $0)
            }
            return userNavigatedEPUBBeforeHydration
                || ReaderLocationController.locationsDiffer(initialEPUBLocationAtOpen, currentLocation)
        }
        if readerMovedSinceOpen() {
            AppLogger.sync.debug("Skipping server jump bookDiagnosticID=\(bookDiagnosticID): user moved")
            return
        }

        let targetJSON: String?
        var fallbackProgression = EpubLocationBridge.totalProgression(from: serverLocatorJSON)
        if !usesMediaOverlayPosition,
            adapter.kind == .foliate,
            EpubLocationBridge.canStoreAlongsidePercentageSync(serverLocatorJSON)
        {
            targetJSON = serverLocatorJSON
        } else {
            let serverLocator = try? Locator(jsonString: serverLocatorJSON)
            let targetLocator: Locator
            if usesMediaOverlayPosition {
                guard let publication = host?.progressPublication,
                    let resolved = await readAloud.resolvedInitialLocation(
                        rawLocator: serverLocatorJSON,
                        parsed: serverLocator,
                        publication: publication
                    )
                else {
                    AppLogger.sync.warning(
                        "Rejected hydrated EPUB3 media-overlay position bookDiagnosticID=\(bookDiagnosticID)"
                    )
                    return
                }
                targetLocator = resolved
                fallbackProgression = nil
            } else if book.source == .bookOrbit || book.source == .storyteller, adapter.kind == .readium,
                let resolved = await ReaderInitialLocationResolver.readiumLocatorFromCFI(
                    serverLocatorJSON, epubFileURL: host?.progressPublicationFileURL,
                    publication: host?.progressPublication
                )
            {
                targetLocator = resolved
            } else if book.source == .enveLibrary, adapter.kind == .readium,
                let resolved = await ReaderInitialLocationResolver.libraryReadiumLocator(
                    serverLocatorJSON, progress: fallbackProgression ?? book.canonicalEbookProgress,
                    publication: host?.progressPublication
                )
            {
                targetLocator = resolved
            } else if let serverLocator, EpubLocationBridge.canRestoreDirectly(serverLocatorJSON) {
                targetLocator = serverLocator
            } else {
                let serverProgression = EpubLocationBridge.totalProgression(from: serverLocatorJSON)
                    ?? serverLocator?.locations.progression ?? 0
                guard let location = host?.progressLocatorAtOrBefore(progression: serverProgression) ?? serverLocator else { return }
                targetLocator = location
                fallbackProgression = serverProgression
            }
            targetJSON = try? targetLocator.jsonString()
        }
        // The reader may have moved while the server location was resolving.
        guard profileSession.serverSyncEnabled, !readerMovedSinceOpen() else { return }
        bridgeSession?.setRestoreTarget(
            locatorJSON: targetJSON,
            fallbackProgression: fallbackProgression
        )
        guard let targetJSON,
            await adapter.restore(locatorJSON: targetJSON, animated: false)
        else {
            AppLogger.sync.warning(
                "Selected reader could not apply hydrated server position bookDiagnosticID=\(bookDiagnosticID)"
            )
            return
        }
        if hydratedResetAt != nil, !hasReaderActivitySinceOpen, !userNavigatedEPUBBeforeHydration {
            currentProgress = 0
        }
        AppLogger.sync.debug("Applied hydrated server position bookDiagnosticID=\(bookDiagnosticID)")
    }

    func noteReadingActivity() {
        includeRenderedPositionIfUnmoved()
        hasReaderActivitySinceOpen = true
    }

    private func includeUnmovedPosition(progression: Double, locatorJSON: String?) {
        savedPosition.include(progression: progression, locatorJSON: locatorJSON)
        pushedPosition.include(progression: progression, locatorJSON: locatorJSON)
    }

    private func includeRenderedPositionIfUnmoved() {
        guard !hasReaderActivitySinceOpen, let position = currentReadingPosition() else { return }
        includeUnmovedPosition(progression: position.progression, locatorJSON: position.locatorJSON)
    }

    private func currentReadingPosition() -> (progression: Double, locatorJSON: String?, overlayAudioTime: TimeInterval?)? {
        guard
            let snapshot = locatorProgress.snapshot(
                state: state,
                currentProgress: observedProgression ?? currentProgress,
                currentComicPageIndex: host?.progressComicPageIndex ?? 0,
                lastVisibleComicPageIndex: host?.progressLastVisibleComicPageIndex ?? 0,
                lastStablePDFPageIndex: host?.progressStablePDFPageIndex ?? 0,
                totalPages: host?.progressTotalPages ?? 0,
                pdfController: host?.progressPDFController
            )
        else { return nil }
        let overlayPosition =
            readAloud.isActive
            ? nil
            : readAloud.overlayLocatorForCurrentReadingPosition(progression: snapshot.progression)
        return (
            snapshot.progression,
            overlayPosition?.locatorJSON ?? snapshot.locatorJSON,
            overlayPosition?.audioTime
        )
    }

    private var awaitsReaderActivity: Bool {
        switch state {
        case .readyEPUB, .readyFoliate: !hasReaderActivitySinceOpen
        default: false
        }
    }

    // A rendered move has already replaced the engine's location, so it cannot stand for the unmoved position.
    func noteUserNavigation(afterRenderedMove: Bool = false) {
        locatorProgress.invalidateMeasurement()
        locatorEnrichmentTask?.cancel()
        if !afterRenderedMove {
            includeRenderedPositionIfUnmoved()
        }
        hasReaderActivitySinceOpen = true
        if book.isStorytellerReadAloud {
            storytellerPositionActivityAt = Date()
        }
        userNavigatedEPUBBeforeHydration = true
        readiumBridgeRestoreTask?.cancel()
        readiumBridgeRestoreTask = nil
        bridgeSession?.noteUserInteraction()
        bridgeWriteGate.noteUserInteraction()
    }

    func armBridgeWriteIfUserInteractionPending() {
        bridgeWriteGate.armIfUserInteractionPending()
    }

    func noteRelocation(
        _ relocation: ReaderEngineRelocation,
        readiumNavigator: EPUBNavigatorViewController?
    ) {
        lastRenderedEngineRelocation = relocation
        guard hasResolvedInitialHydration else { return }
        includeRenderedPositionIfUnmoved()
        confirmBridgeRestore(from: relocation, readiumNavigator: readiumNavigator)
        scheduleProgressSave()
    }

    func resetBridgeWriteState() {
        readiumBridgeRestoreTask?.cancel()
        readiumBridgeRestoreTask = nil
        bridgeWriteGate.reset()
    }

    private func confirmBridgeRestore(
        from relocation: ReaderEngineRelocation,
        readiumNavigator: EPUBNavigatorViewController? = nil
    ) {
        guard hasResolvedInitialHydration, let session = bridgeSession else { return }
        let targetLocatorJSON = session.restoreTargetLocatorJSON
        let requiresPortableReadiumRestore =
            readiumNavigator != nil
            && targetLocatorJSON.flatMap {
                EpubBridgePosition(
                    readiumLocatorJSON: $0,
                    fallbackProgression: currentProgress
                )
            }?.hasPortableAnchor == true
        if !requiresPortableReadiumRestore,
            session.confirmRestore(
                observedLocatorJSON: relocation.locatorJSON,
                fallbackProgression: relocation.locator.locations.totalProgression
                    ?? relocation.locator.locations.progression
                    ?? currentProgress
            )
        {
            return
        }
        guard let readiumNavigator,
            readiumBridgeRestoreTask == nil,
            requiresPortableReadiumRestore,
            let targetLocatorJSON
        else {
            return
        }
        readiumBridgeRestoreTask = Task { @MainActor [weak self, weak readiumNavigator] in
            defer { self?.readiumBridgeRestoreTask = nil }
            guard let self, let readiumNavigator else { return }
            await self.confirmReadiumPortableRestore(
                targetLocatorJSON: targetLocatorJSON,
                navigator: readiumNavigator
            )
        }
    }

    private func confirmReadiumPortableRestore(
        targetLocatorJSON: String,
        navigator: EPUBNavigatorViewController
    ) async {
        var isJavaScriptReady = false
        for _ in 0..<50 {
            guard !Task.isCancelled else { return }
            if case .success(let value) = await navigator.evaluateJavaScript(
                "(function(){ return 'ready'; })();"
            ), value as? String == "ready" {
                isJavaScriptReady = true
                break
            }
            try? await Task.sleep(for: .milliseconds(100))
        }
        // User interaction clears the session's restore target; never jump after the reader moved.
        guard !Task.isCancelled,
            isJavaScriptReady,
            bridgeSession?.restoreTargetLocatorJSON != nil,
            let script = ReadiumPortableAnchorScript.restore(
                locatorJSON: targetLocatorJSON
            ),
            case .success(let result) = await navigator.evaluateJavaScript(script),
            !Task.isCancelled,
            result as? String == "true"
        else {
            return
        }

        try? await Task.sleep(for: .milliseconds(300))
        for attempt in 0..<5 {
            guard !Task.isCancelled,
                let session = bridgeSession,
                let locator = navigator.currentLocation,
                let enriched = await Self.locatorWithMiddlePageAnchor(
                    locator: locator,
                    navigator: navigator
                )
            else {
                return
            }
            if session.confirmPortableRestore(
                observedLocatorJSON: enriched,
                fallbackProgression: locator.locations.totalProgression
                    ?? locator.locations.progression
                    ?? currentProgress
            ) {
                locatorProgress.updateLocatorJSON(enriched)
                return
            }
            if attempt < 4 {
                try? await Task.sleep(for: .milliseconds(250))
            }
        }
    }

    func startAutoSaveTimer() {
        guard !isPeeking else { return }
        stopAutoSaveTimer()
        autoSaveTimer = Timer.scheduledTimer(withTimeInterval: 30, repeats: true) { [weak self] _ in
            Task { @MainActor in
                guard let self = self else { return }

                let current = self.observedProgression ?? self.currentProgress ?? 0
                if self.book.source != .enveLibrary, self.locatorProgress.shouldSkipAutoSave(currentProgress: current) {
                    return
                }
                _ = await self.engineAdapter?.flushPosition()
                self.saveProgress()

                if let progress = self.observedProgression ?? self.currentProgress {
                    await self.profileSession.readingStats.recordTick(
                        bookId: self.book.stableId,
                        positionProgression: progress,
                        isReading: true,
                        location: self.host?.progressSectionTitle
                    )
                }
            }
        }
    }

    func stopAutoSaveTimer() {
        autoSaveTimer?.invalidate()
        autoSaveTimer = nil
    }

    func scheduleLocatorEnrichment(locator: ReadiumShared.Locator, navigator: EPUBNavigatorViewController) {
        locatorEnrichmentTask?.cancel()
        let generation = locatorProgress.measurementGeneration
        locatorEnrichmentTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(280))
            guard !Task.isCancelled, let self, !self.readAloud.isActive else { return }
            if await self.readAloud.captureVisibleOverlayPosition(in: navigator, locator: locator) {
                return
            }
            guard let enriched = await Self.locatorWithMiddlePageAnchor(locator: locator, navigator: navigator) else { return }
            guard !Task.isCancelled, !self.readAloud.isActive else { return }
            self.locatorProgress.acceptMeasurement(enriched, generation: generation)
        }
    }

    private func scheduleProgressSave() {
        progressSaveTask?.cancel()
        progressSaveTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(3))
            guard !Task.isCancelled, let self, self.hasResolvedInitialHydration else { return }
            if case .readyEPUB(let navigator) = self.state {
                _ = await self.readAloud.captureVisibleOverlayPosition(in: navigator)
            } else if case .readyFoliate = self.state {
                _ = await self.engineAdapter?.flushPosition()
            }
            self.saveProgress()
        }
    }

    func saveProgressResolvingVisibleOverlay() async {
        switch state {
        case .readyComic, .readyPDF:
            saveProgress()
            return
        default:
            break
        }
        if readAloud.isActive {
            readAloud.syncPositionNow(allowRegression: true)
            return
        }
        await readAloud.waitForOverlayTimelineIfPreparing()
        if case .readyEPUB(let navigator) = state {
            let capturedOverlay = await readAloud.captureVisibleOverlayPosition(in: navigator)
            if !capturedOverlay, book.source == .bookOrbit, let locator = navigator.currentLocation {
                let generation = locatorProgress.measurementGeneration
                if let exact = await Self.locatorWithMiddlePageAnchor(locator: locator, navigator: navigator) {
                    locatorProgress.acceptMeasurement(exact, generation: generation)
                }
            }
        } else if case .readyFoliate = state {
            _ = await engineAdapter?.flushPosition()
        }
        saveProgress()
    }

    func saveProgress() {
        guard !isPeeking else { return }
        guard hasResolvedInitialHydration else { return }
        if readAloud.isActive {
            readAloud.syncPositionNow()
            return
        }
        guard !awaitsReaderActivity else { return }
        if book.isStorytellerReadAloud, storytellerPositionActivityAt == nil {
            return
        }
        guard let position = currentReadingPosition(),
            !savedPosition.contains(progression: position.progression, locatorJSON: position.locatorJSON)
        else { return }

        var progression = position.progression
        var sourceEngine: ReaderEngineKind?
        var locatorJSON = position.locatorJSON

        if let bridgeSession {
            guard bridgeWriteGate.isWriteArmed else { return }
            guard let candidateLocator = locatorJSON else {
                AppLogger.library.warning("Skipping EPUB save without bridgeable locator bookDiagnosticID=\(bookDiagnosticID)")
                return
            }
            do {
                let checkpoint = try bridgeSession.commit(
                    locatorJSON: candidateLocator,
                    fallbackProgression: progression,
                    observedAt: Date()
                )
                progression = checkpoint.totalProgression
                sourceEngine = checkpoint.sourceEngine
                locatorJSON =
                    checkpoint.readiumLocatorJSON
                    ?? EpubLocationBridge.readiumLocator(
                        from: checkpoint.position,
                        sourceEngine: checkpoint.sourceEngine
                    )
                bridgeWriteGate.noteCommittedWrite()
            } catch {
                AppLogger.library.warning(
                    "Skipping EPUB save before bridge restore confirmation bookDiagnosticID=\(bookDiagnosticID): \(error.localizedDescription)"
                )
                return
            }
        }

        let existingProgress = book.canonicalEbookProgress
        guard bridgeSession != nil || progression > 0.001 || existingProgress < 0.001 else {
            AppLogger.general.debug("Skipping zero-percent save bookDiagnosticID=\(bookDiagnosticID) existingPercent=\(Int(existingProgress * 100))")
            return
        }

        let reachedPosition = ReaderPositionBaseline(
            progression: position.progression,
            locatorJSON: position.locatorJSON
        )
        savedPosition = reachedPosition
        locatorProgress.markSaved(progression: progression)
        locatorProgress.updateLocatorJSON(locatorJSON)

        let fileURL = host?.progressPublicationFileURL ?? book.ebookFileURL
        let effectiveDuration = readAloud.totalAudioDuration ?? book.duration ?? 0
        let mirroredCurrentTime =
            position.overlayAudioTime
            ?? (effectiveDuration > 0 ? progression * effectiveDuration : 0)
        let now = storytellerPositionActivityAt ?? Date()
        storytellerPositionActivityAt = nil
        libraryCache.mutateBook(uniqueId: book.uniqueId) { updated in
            updated.epubLocator = locatorJSON
            updated.ebookProgress = progression
            if effectiveDuration > 0 {
                updated.duration = effectiveDuration
                updated.currentTime = mirroredCurrentTime
            }
            updated.ebookFileURL = fileURL
            updated.lastUpdate = now
        }
        mirrorToReadAloudSourceBook(
            progression: progression,
            locatorJSON: locatorJSON,
            observedAt: now,
            clearsMissingLocator: false
        )
        if effectiveDuration > 0 {
            profileSession.bookProgress.saveProgress(
                for: book,
                progress: mirroredCurrentTime,
                duration: effectiveDuration
            )
            profileSession.progress.update(
                UserMediaProgress(
                    id: UUID().uuidString,
                    libraryItemId: book.id,
                    providerId: book.providerId,
                    episodeId: nil,
                    currentTime: mirroredCurrentTime,
                    progress: progression,
                    isFinished: progression >= Book.finishedProgressThreshold,
                    duration: effectiveDuration,
                    lastUpdate: now,
                    ebookProgress: progression
                )
            )
        }

        guard !isRetired else { return }
        serverSyncTask?.cancel()
        if book.source == .webdav { profileSession.webDAVActivity.changed(book.stableId) }
        let capturedProgression = progression
        let capturedLocator = locatorJSON
        let capturedBook = book
        let capturedSourceEngine = sourceEngine ?? EpubLocationBridge.sourceEngine(from: capturedLocator)
        #if os(iOS)
        if let clubs = profileSession.clubs, clubs.sharesProgress(for: capturedBook) {
            let chapters = libraryCache.bookInMemory(uniqueId: capturedBook.uniqueId)?.chapters ?? capturedBook.chapters ?? []
            let titles = chapters.map { ClubsStore.chapterKey($0.title) }
            clubs.record(book: capturedBook, fraction: capturedProgression, at: now, active: true,
                         chapter: host?.progressSectionTitle, chapterOrder: titles)
        }
        #endif
        if host?.progressPreservesListeningPosition != true {
            Task {
                await profileSession.linkedProgress.recordEbookProgress(
                    book: capturedBook,
                    progression: capturedProgression,
                    locatorJSON: capturedLocator,
                    observedAt: now
                )
            }
        }
        serverSyncTask = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            guard !Task.isCancelled else { return }
            self.pushedPosition = reachedPosition
            let syncBook = self.syncSourceBook(for: capturedBook)
            await bookStore.updateEbookProgress(
                uniqueId: syncBook.uniqueId,
                ebookProgress: capturedProgression,
                epubLocator: capturedLocator,
                isFinished: capturedProgression >= Book.finishedProgressThreshold,
                lastUpdate: now
            )
            guard !Task.isCancelled else { return }
            if capturedBook.isStorytellerReadAloud {
                do {
                    guard let capturedLocator else { return }
                    try await profileSession.playback.storytellerPositions.submit(
                        book: capturedBook,
                        locatorJSON: capturedLocator,
                        observedAt: now
                    )
                } catch is CancellationError {
                    return
                } catch {
                    AppLogger.general.error(
                        "Debounced Storyteller position push failed bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: syncBook.stableId)): \(error.localizedDescription)"
                    )
                }
                return
            }
            var ebookForPush = libraryCache.bookInMemory(uniqueId: capturedBook.uniqueId) ?? capturedBook
            ebookForPush.ebookProgress = capturedProgression
            ebookForPush.epubLocator = capturedLocator
            ebookForPush.isFinished = capturedProgression >= Book.finishedProgressThreshold
            ebookForPush.lastUpdate = now
            await profileSession.sync.pushProgress(
                book: ebookForPush,
                forceImmediate: true,
                sourceEngine: capturedSourceEngine,
                domain: .ebook
            )
        }
        AppLogger.general.debug("Saved ebook progress bookDiagnosticID=\(bookDiagnosticID) percent=\(Int(progression * 100))")
    }

    func flushProgressToServer(reason: String = "close") {
        guard !isPeeking else { return }
        guard !isRetired else { return }
        guard hasResolvedInitialHydration else { return }

        let isReadAloudFlush = readAloud.isPlaybackActive
        if isReadAloudFlush {
            readAloud.syncPositionNow(allowRegression: true, scheduleRemoteSync: false)
            guard lastReadAloudPosition != nil else { return }
        }
        let audioPosition = isReadAloudFlush ? lastReadAloudPosition : nil
        guard isReadAloudFlush || !awaitsReaderActivity else { return }

        let flushedPosition =
            audioPosition.map { (progression: $0.progression, locatorJSON: $0.locatorJSON) }
            ?? currentReadingPosition().map { (progression: $0.progression, locatorJSON: $0.locatorJSON) }
        if let flushedPosition,
            pushedPosition.contains(progression: flushedPosition.progression, locatorJSON: flushedPosition.locatorJSON)
        {
            return
        }
        serverSyncTask?.cancel()
        serverSyncTask = nil

        let committedBridgeBook: Book? = {
            guard bridgeSession != nil else { return nil }
            guard bridgeWriteGate.hasCommittedUserPosition else { return nil }
            return libraryCache.bookInMemory(uniqueId: book.uniqueId) ?? book
        }()
        if bridgeSession != nil, committedBridgeBook == nil {
            return
        }
        let progression =
            audioPosition?.progression
            ?? committedBridgeBook?.canonicalEbookProgress
            ?? currentProgress
            ?? book.canonicalEbookProgress
        guard committedBridgeBook != nil || progression > 0.001 else { return }
        if let flushedPosition {
            let reachedPosition = ReaderPositionBaseline(
                progression: flushedPosition.progression,
                locatorJSON: flushedPosition.locatorJSON
            )
            savedPosition = reachedPosition
            pushedPosition = reachedPosition
        }
        AppLogger.network.debug("[EbookReader] Flushing progress reason=\(reason) bookDiagnosticID=\(bookDiagnosticID) percent=\(Int(progression * 100))")

        let overlayPosition =
            isReadAloudFlush
            ? nil
            : readAloud.overlayLocatorForCurrentReadingPosition(progression: progression)
        let locator =
            isReadAloudFlush
            ? audioPosition?.locatorJSON
            : (committedBridgeBook?.epubLocator
                ?? overlayPosition?.locatorJSON
                ?? locatorProgress.lastKnownLocatorJSON)
        let capturedBook = book
        let capturedSourceEngine = committedBridgeBook.flatMap {
            EpubLocationBridge.sourceEngine(from: $0.epubLocator)
        }
        // Reading alone never moves the audio; only narration supplies an audio time.
        let capturedOverlayAudioTime = audioPosition?.audioTime
        let capturedOverlayAudioDuration =
            readAloud.totalAudioDuration
            ?? readAloud.player?.totalDuration
        let capturedAt = audioPosition?.observedAt ?? Date()
        let preservesListening = host?.progressPreservesListeningPosition == true

        var bgTaskId: UIBackgroundTaskIdentifier = .invalid
        bgTaskId = UIApplication.shared.beginBackgroundTask {
            UIApplication.shared.endBackgroundTask(bgTaskId)
            bgTaskId = .invalid
        }

        serverSyncTask = Task { @MainActor in
            defer {
                if bgTaskId != .invalid {
                    UIApplication.shared.endBackgroundTask(bgTaskId)
                }
            }
            if !preservesListening {
                await profileSession.linkedProgress.recordEbookProgress(
                    book: capturedBook,
                    progression: progression,
                    exactAudioTime: capturedOverlayAudioTime,
                    exactAudioDuration: capturedOverlayAudioDuration,
                    locatorJSON: locator,
                    observedAt: capturedAt,
                    authoritative: true
                )
            }
            let syncBook = self.syncSourceBook(for: capturedBook)
            await bookStore.updateEbookProgress(
                uniqueId: syncBook.uniqueId,
                ebookProgress: progression,
                epubLocator: locator,
                isFinished: progression >= Book.finishedProgressThreshold,
                lastUpdate: capturedAt
            )
            guard !Task.isCancelled else { return }
            if capturedBook.isStorytellerReadAloud {
                do {
                    guard let locator else { return }
                    try await profileSession.playback.storytellerPositions.submit(
                        book: capturedBook,
                        locatorJSON: locator,
                        observedAt: capturedAt
                    )
                } catch is CancellationError {
                    return
                } catch {
                    AppLogger.general.error("Flush Storyteller position push failed bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: syncBook.stableId)): \(error.localizedDescription)")
                }
                return
            }
            var ebookForPush = libraryCache.bookInMemory(uniqueId: syncBook.uniqueId) ?? syncBook
            ebookForPush.ebookProgress = progression
            ebookForPush.epubLocator = locator
            ebookForPush.isFinished = progression >= Book.finishedProgressThreshold
            ebookForPush.lastUpdate = capturedAt
            await profileSession.sync.pushProgress(
                book: ebookForPush,
                forceImmediate: true,
                sourceEngine: capturedSourceEngine,
                domain: .ebook
            )

            await profileSession.playback.workProgress.fanOut(from: ebookForPush, fraction: progression, isFinished: progression >= Book.finishedProgressThreshold, force: true)
        }

        Task {
            if profileSession.isOwner { await KOReaderSyncService.shared.pushIfLinked(book: capturedBook, progress: progression, locator: locator) }
        }
    }

    func commitReadAloudPosition(_ commit: ReaderReadAloudPositionCommit) {
        guard !isPeeking else { return }
        includeRenderedPositionIfUnmoved()
        hasReaderActivitySinceOpen = true
        lastReadAloudPosition = commit
        let reachedPosition = ReaderPositionBaseline(
            progression: commit.progression,
            locatorJSON: commit.locatorJSON
        )
        savedPosition = reachedPosition
        profileSession.narratedPositions.recordNarration(audioTime: commit.audioTime, for: book)
        currentProgress = commit.progression
        locatorProgress.updateLocatorJSON(commit.locatorJSON)
        locatorProgress.markSaved(progression: commit.progression)

        let mutated = libraryCache.mutateBook(uniqueId: book.uniqueId) { updated in
            updated = commit.applyingEbookPosition(to: updated)
            updated.currentTime = min(max(commit.audioTime, 0), commit.audioDuration)
            updated.duration = commit.audioDuration
        }
        if mutated != nil {
            profileSession.ebookLinks.saveLinks()
        }
        mirrorToReadAloudSourceBook(
            progression: commit.progression,
            locatorJSON: commit.locatorJSON,
            observedAt: commit.observedAt,
            clearsMissingLocator: true
        )

        if commit.audioDuration > 0 {
            let mirroredCurrentTime = min(max(commit.audioTime, 0), commit.audioDuration)
            profileSession.bookProgress.saveProgress(
                for: book,
                progress: mirroredCurrentTime,
                duration: commit.audioDuration,
                at: commit.observedAt
            )
            let mirroredProgress = UserMediaProgress(
                id: UUID().uuidString,
                libraryItemId: book.id,
                providerId: book.providerId,
                episodeId: nil,
                currentTime: mirroredCurrentTime,
                progress: mirroredCurrentTime / commit.audioDuration,
                isFinished: commit.progression >= Book.finishedProgressThreshold,
                duration: commit.audioDuration,
                lastUpdate: commit.observedAt,
                ebookProgress: commit.progression,
                epubLocator: commit.locatorJSON
            )
            profileSession.progress.update(mirroredProgress)
        }

        Task {
            await profileSession.linkedProgress.recordEbookProgress(
                book: book,
                progression: commit.progression,
                exactAudioTime: commit.audioTime,
                exactAudioDuration: commit.audioDuration,
                observedAt: commit.observedAt,
                authoritative: commit.isAuthoritative
            )
        }

        guard commit.schedulesRemoteSync else { return }
        let capturedBook = book
        let capturedProgress = commit.progression
        let capturedLocator = commit.locatorJSON
        let capturedAt = commit.observedAt
        serverSyncTask?.cancel()
        serverSyncTask = Task { @MainActor in
            guard !Task.isCancelled else { return }
            self.pushedPosition = reachedPosition
            let syncBook = commit.applyingEbookPosition(to: self.syncSourceBook(for: capturedBook))
            await self.bookStore.updateEbookProgress(
                uniqueId: syncBook.uniqueId,
                ebookProgress: capturedProgress,
                epubLocator: capturedLocator,
                isFinished: capturedProgress >= Book.finishedProgressThreshold,
                lastUpdate: capturedAt
            )
            guard !Task.isCancelled else { return }
            await profileSession.sync.pushProgress(
                book: syncBook,
                forceImmediate: true,
                sourceEngine: EpubLocationBridge.sourceEngine(from: capturedLocator),
                domain: .ebook
            )
        }
    }

    // A read-aloud book is a synthetic stand-in; progress belongs to the original library book.
    private func resolvedReadAloudSourceBook(for book: Book) -> Book? {
        guard let sourceStableId = book.readAloudSourceStableId,
            let source = libraryCache.bookInMemory(stableId: sourceStableId),
            source.readAloudSourceStableId == nil
        else { return nil }
        return source
    }

    private func syncSourceBook(for book: Book) -> Book {
        resolvedReadAloudSourceBook(for: book) ?? book
    }

    // Read-aloud commits clear a missing locator; ordinary saves keep the previous one.
    private func mirrorToReadAloudSourceBook(
        progression: Double,
        locatorJSON: String?,
        observedAt: Date,
        clearsMissingLocator: Bool
    ) {
        guard let sourceStableId = book.readAloudSourceStableId,
            resolvedReadAloudSourceBook(for: book) != nil
        else { return }
        libraryCache.mutateBook(stableId: sourceStableId) { sourceUpdated in
            if locatorJSON != nil || clearsMissingLocator {
                sourceUpdated.epubLocator = locatorJSON
            }
            sourceUpdated.ebookProgress = progression
            sourceUpdated.lastUpdate = observedAt
        }
    }

    func retire() async {
        isRetired = true
        stopAutoSaveTimer()
        saveProgress()
        if !isPeeking, let current = libraryCache.bookInMemory(uniqueId: book.uniqueId) {
            await bookStore.upsertBooks([current])
        }
        let jobs = [locatorEnrichmentTask, progressSaveTask, hydrationApplyTask, readiumBridgeRestoreTask, serverSyncTask]
        let hydration = hydrateTask
        jobs.forEach { $0?.cancel() }
        hydration?.cancel()
        for task in jobs { await task?.value }
        _ = await hydration?.value
        cleanup()
    }

    func cleanup() {
        locatorProgress.invalidateMeasurement()
        locatorEnrichmentTask?.cancel()
        locatorEnrichmentTask = nil
        progressSaveTask?.cancel()
        progressSaveTask = nil
        hydrateTask?.cancel()
        hydrateTask = nil
        hydrationApplyTask?.cancel()
        hydrationApplyTask = nil
        readiumBridgeRestoreTask?.cancel()
        readiumBridgeRestoreTask = nil
    }

    private static func locatorWithMiddlePageAnchor(
        locator: ReadiumShared.Locator,
        navigator: EPUBNavigatorViewController
    ) async -> String? {
        let js = """
            (function() {
                var SKIP = {SCRIPT:1, STYLE:1, NOSCRIPT:1, TEMPLATE:1, LINK:1, META:1};
                var BLOCKS = {P:1, LI:1, BLOCKQUOTE:1, DD:1, DT:1, FIGCAPTION:1, PRE:1};
                var HEADINGS = {H1:1, H2:1, H3:1, H4:1, H5:1, H6:1};

                function proseText(el) {
                    if (!el) return '';
                    var walker = document.createTreeWalker(el, NodeFilter.SHOW_ELEMENT | NodeFilter.SHOW_TEXT, {
                        acceptNode: function(n) {
                            if (n.nodeType === 1) {
                                if (SKIP[n.tagName]) return NodeFilter.FILTER_REJECT;
                                return NodeFilter.FILTER_SKIP;
                            }
                            return NodeFilter.FILTER_ACCEPT;
                        }
                    });
                    var parts = [], node;
                    while ((node = walker.nextNode())) parts.push(node.nodeValue || '');
                    return parts.join(' ').replace(/\\s+/g, ' ').trim();
                }

                var vw = window.innerWidth, vh = window.innerHeight;
                var vcx = vw / 2, vcy = vh / 2;

                var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_ELEMENT, {
                    acceptNode: function(n) {
                        return SKIP[n.tagName] ? NodeFilter.FILTER_REJECT : NodeFilter.FILTER_ACCEPT;
                    }
                });

                var visibleProse = [];
                var cur;
                while ((cur = walker.nextNode())) {
                    if (HEADINGS[cur.tagName]) continue;
                    var text = proseText(cur);
                    if (text.length < 40) continue;
                    var r = cur.getBoundingClientRect();
                    if (r.width === 0 || r.height === 0) continue;

                    var hasChildCandidate = false;
                    for (var i = 0; i < cur.children.length; i++) {
                        var child = cur.children[i];
                        if (SKIP[child.tagName] || HEADINGS[child.tagName]) continue;
                        if (proseText(child).length >= 40) { hasChildCandidate = true; break; }
                    }
                    if (hasChildCandidate) continue;

                    var bx = (r.left + r.right) / 2, by = (r.top + r.bottom) / 2;
                    if (bx < 0 || bx > vw || by < 0 || by > vh) continue;
                    visibleProse.push({text: text, distance: Math.hypot(bx - vcx, by - vcy)});
                }

                if (visibleProse.length === 0) return null;
                visibleProse.sort(function(a, b){ return a.distance - b.distance; });
                var full = visibleProse[0].text;
                if (full.length < 20) return null;

                var m = full.match(/^.{20,200}?[.!?](?=\\s|$)/);
                var highlight = m ? m[0].trim() : full.slice(0, Math.min(160, full.length));
                var idx = full.indexOf(highlight);
                var before = idx > 0 ? full.slice(Math.max(0, idx - 30), idx).trim() : '';
                var afterStart = idx + highlight.length;
                var after = afterStart < full.length ? full.slice(afterStart, Math.min(full.length, afterStart + 30)).trim() : '';
                return JSON.stringify({before: before, highlight: highlight, after: after});
            })();
            """

        guard case .success(let value) = await navigator.evaluateJavaScript(js),
            let jsonString = value as? String,
            let snippetData = jsonString.data(using: .utf8),
            let snippet = try? JSONSerialization.jsonObject(with: snippetData) as? [String: Any],
            let highlight = snippet["highlight"] as? String, !highlight.isEmpty
        else { return nil }

        guard let baseData = (try? locator.jsonString())?.data(using: .utf8),
            var base = try? JSONSerialization.jsonObject(with: baseData) as? [String: Any]
        else { return nil }

        var text: [String: Any] = (base["text"] as? [String: Any]) ?? [:]
        text["highlight"] = highlight
        if let before = snippet["before"] as? String, !before.isEmpty { text["before"] = before }
        if let after = snippet["after"] as? String, !after.isEmpty { text["after"] = after }
        base["text"] = text

        guard let merged = try? JSONSerialization.data(withJSONObject: base),
            let mergedString = String(data: merged, encoding: .utf8)
        else { return nil }
        return mergedString
    }
}
