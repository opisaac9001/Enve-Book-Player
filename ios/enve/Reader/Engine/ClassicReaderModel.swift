import Combine
import Logging
import PDFKit
@preconcurrency import ReadiumAdapterGCDWebServer
@preconcurrency import ReadiumNavigator
@preconcurrency import ReadiumShared
@preconcurrency import ReadiumStreamer
import SwiftUI
import UIKit
import WebKit

@MainActor
final class ClassicReaderModel: NSObject, ObservableObject, EPUBNavigatorDelegate {
    let book: Book
    private var bookDiagnosticID: String { DiagnosticLogSanitizer.identifier(for: book.stableId) }
    private let readerEngineOverride: ReaderEngineKind?
    private let providerResolver: any LibraryProviderResolving
    private let libraryCache: LibraryBookCache
    private let presentation: AppPresentationState
    private(set) var readerEngineSelection = ReaderEngineSelection(
        preferred: .readium,
        active: .readium,
        fallbackReason: nil
    )
    @Published private var readerEngineAdapter: (any ReaderEngineAdapter)?
    private var epubBridgeSession: EpubBridgeSession?
    private var epubBridgeIdentity: (bookKey: String, publicationFingerprint: String)?
    private var ttsStartTask: Task<Void, Never>?
    private var ttsRetargetTask: Task<Void, Never>?
    private var ttsNavigationTask: Task<Void, Never>?
    private var pendingTTSNavigationLocator: Locator?
    private var isTTSFollowSuspendedByUser = false
    private var appliedTTSDecorationLocatorJSON: String?
    private var lastNarrationFocus: ReaderNarrationFocus?
    private var followedTTSLocatorJSON: String?

    var activeReaderEngineAdapter: (any ReaderEngineAdapter)? { readerEngineAdapter }
    var activeReaderEngineKind: ReaderEngineKind { readerEngineAdapter?.kind ?? readerEngineSelection.active }

    enum State {
        case loading
        case readyEPUB(EPUBNavigatorViewController)
        case readyFoliate(FoliateReaderEngineAdapter)
        case readyPDF(PDFKit.PDFDocument)
        case readyComic
        case readyHTML(WKWebView)
        case failed(Error)

        var isReady: Bool {
            switch self {
            case .readyEPUB, .readyFoliate, .readyPDF, .readyComic, .readyHTML:
                return true
            default:
                return false
            }
        }
    }

    @Published var state: State = .loading
    @Published var totalPages = 0

    var sessionStartProgress: Double = 0
    @Published private var sessionSnapshot = ReaderSessionSnapshot()
    var tocEntries: [ClassicTOCEntry] {
        get { tocIndex.entries }
        set { tocIndex.entries = newValue }
    }
    @Published var pendingSelection: ReaderSelectionSnapshot? {
        didSet {
            annotationController.selectionDidChange(pendingSelection)
            guard (pendingSelection != nil) != (oldValue != nil) else { return }
            if pendingSelection != nil {
                cancelTTSFollow()
            }
            readAloud.selectionDidChange()
        }
    }
    @Published private(set) var linkReturnLocatorJSON: String?
    @Published private(set) var presentedIllustration: ReaderIllustration?
    @Published private(set) var pinchResizePreview: Double?
    private var pinchResizeStartFontSize: Double?
    private var pinchResizePreviewClearTask: Task<Void, Never>?
    private var tapsSuppressedUntil = Date.distantPast

    private var unreadChapterTask: Task<Void, Never>?
    private var visibleStoryChapter: String?

    private func observeStoryChapter(_ href: String) {
        guard book.source == .local, book.mediaType == .ebook else { return }
        let key = ReaderTOCIndex.normalizedResourcePath(href)
        guard key != visibleStoryChapter else { return }
        visibleStoryChapter = key
        unreadChapterTask?.cancel()
        let service = profileSession.engine.sources.webFollows
        guard let story = service.follows.first(where: { $0.book?.bookID == book.id }),
              let path = story.unreadHrefs.first(where: { WebStoryEPUBChapter.matches(key, $0) }) else { return }
        unreadChapterTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(1))
            guard !Task.isCancelled, let self, !profileSession.isRetired, visibleStoryChapter == key else { return }
            service.markChapterRead(bookID: book.id, href: path)
        }
    }

    lazy var environmentController: ReaderEnvironmentController = {
        let defaults = profileSession.defaults
        let custom = appearanceOverrides.hasOverride(forBook: book.stableId)
        return ReaderEnvironmentController(
            defaults: defaults,
            bookID: custom ? "book." + book.stableId : "profile",
            readAppearance: { [weak self] in self?.appearance ?? ClassicReaderAppearance() },
            writeAppearance: { [weak self] in self?.appearance = $0 },
            applyToolbar: { preset in
                switch preset {
                case .oneHanded: ReaderToolbarOptions.apply(.oneHanded, defaults: defaults)
                case .focus: ReaderToolbarOptions.apply(.focus, defaults: defaults)
                case .study: ReaderToolbarOptions.apply(.study, defaults: defaults)
                case nil: ReaderToolbarOptions.apply(.restore, defaults: defaults)
                }
            }
        )
    }()

    var isPeeking: Bool { progress.isPeeking }
    lazy var journey = ReaderJourneyStore(bookID: book.stableId, defaults: profileSession.defaults, readOnly: isPeeking)
    lazy var recentPlaces = ReaderRecentPlaces(bookID: book.stableId, defaults: profileSession.defaults)
    lazy var studioLibrary = ReaderStudioLibrary(defaults: profileSession.defaults)
    lazy var presetStore = ReaderPresetStore(defaults: profileSession.defaults)
    let annotationController: ReaderAnnotationController
    private var markDecorationTask: Task<Void, Never>?
    private let locatorProgress: ReaderLocatorProgress
    private let progress: ReaderProgressController
    var lastKnownLocator: Locator? { locatorProgress.lastKnownLocator }
    var lastKnownLocatorJSON: String? { locatorProgress.lastKnownLocatorJSON }
    private let pagedContent: ReaderPagedContentController
    var comicPages: [URL] { pagedContent.comicPages }
    func comicPageData(at url: URL) async throws -> Data {
        try await pagedContent.comicPageData(at: url)
    }
    var currentComicPageIndex: Int { pagedContent.currentComicPageIndex }
    var lastVisibleComicPageIndex: Int { pagedContent.lastVisibleComicPageIndex }
    var pdfController: PDFReaderController? { pagedContent.pdfController }
    let appearanceOverrides: ReaderAppearanceOverrideStore
    private let appearanceController: ReaderAppearanceController
    var appearance: ClassicReaderAppearance {
        get { appearanceController.appearance }
        set { appearanceController.appearance = newValue }
    }

    private let searchModel = ReaderSearchModel()
    private let navigatorWrapper = ReaderNavigatorWrapper()
    private let pageTurnAnimator = ReaderPageTurnAnimator()
    private lazy var liveCurl: ReaderCurlLiveTurnController = {
        let controller = ReaderCurlLiveTurnController(animator: pageTurnAnimator)
        controller.host = self
        return controller
    }()
    var searchService: EbookSearchService { searchModel.searchService }
    let ttsService = EbookTTSService()

    private let readAloud: ReaderReadAloudController
    /// The player Listen Along drives; the profile's main player unless another is supplied.
    private let linkedPlayback: any PlaybackControlling
    private var quietPageTurns: Bool { appearance.flatReferenceMode || effectiveAppearance.theme == .eink || reduceMotionEnabled() }
    private lazy var resume = ReaderResumeController(
        quietMotion: { [weak self] in self?.quietPageTurns ?? true },
        isLayoutInProgress: { [weak self] in (self?.readerLayoutInProgress ?? false) || self?.pendingSpread != nil },
        preferredLocation: { [weak self] in
            guard let self, preservesStorytellerPosition else { return nil }
            return readAloud.pendingReadingLocation
        }
    )
    private let reduceMotionEnabled: () -> Bool
    private var preservesListeningPositionOnClose = false
    private lazy var linkedReadAlong: ReaderLinkedReadAlongController = {
        let controller = ReaderLinkedReadAlongController(
            book: book, profileSession: profileSession, playback: linkedPlayback,
            adapter: { [weak self] in self?.readerEngineAdapter },
            openedFileURL: { [weak self] in self?.publicationSession.fileURL },
            highlightColor: { [weak self] in self?.appearance.readAloudHighlightColor ?? .gold }
        )
        controller.onChange = { [weak self] in self?.objectWillChange.send() }
        // One narration at a time: the linked audiobook replaces TTS or Read Aloud only once it actually starts.
        controller.coordinate(with: ttsService)
        controller.onNarrationWillStart = { [weak self] in
            guard let self, isReadAloudMode else { return }
            readAloud.toggle()
        }
        return controller
    }()
    var isLinkedReadAlongAvailable: Bool { linkedReadAlong.isAvailable }
    var isLinkedReadAlongRequested: Bool { linkedReadAlong.isFollowRequested }
    var linkedReadAlongStatus: ReaderLinkedReadAlongController.Status { linkedReadAlong.status }
    var liveReadingProgress: Double? { linkedReadAlong.liveReadingProgress }

    func playChapterStart(index: Int, expectedTime: TimeInterval, audiobookID: String) async {
        guard currentChapterIndex == index else { return }
        await linkedReadAlong.playChapterStart(index: index, expectedTime: expectedTime, audiobookID: audiobookID)
    }

    func stripDestination(at fraction: Double) -> String? {
        guard readerEngineAdapter != nil else { return nil }
        if let page = tocIndex.pageMarkers.last(where: { $0.progression <= fraction }) {
            return "Page \(page.label)"
        }
        guard let index = tocIndex.chapterIndex(for: fraction), let end = tocIndex.chapterEndProgression(atChapter: index) else { return nil }
        let start = tocIndex.progressions[index].progression
        guard end > start else { return nil }
        let percent = Int((max(0, min(1, (fraction - start) / (end - start))) * 100).rounded())
        return "\(percent)% through chapter"
    }
    #if DEBUG
    var debugLinkedReadAlong: ReaderLinkedReadAlongController { linkedReadAlong }
    #endif
    var overlayPlayer: MediaOverlayPlayer? { readAloud.player }
    var narrationTimeline: MediaOverlayTimeline? { readAloud.timeline }
    var isReadAloudMode: Bool { readAloud.isActive }
    @Published var isFixedLayoutBook: Bool = false
    var hasMediaOverlay: Bool { readAloud.hasMediaOverlay }
    var overlayClipCount: Int { readAloud.clipCount }
    var currentOverlayClipIndex: Int? { readAloud.currentClipIndex }

    var tapHandler: ((CGPoint, CGSize) -> Void)?
    var doubleTapHandler: ((CGPoint) -> Void)?
    /// A double-tap while Listen Along runs picks narration up at the tapped line; the screen reports the outcome.
    var linkedLineTapHandler: ((CGPoint) -> Void)?
    var longPressHandler: (() -> Void)?
    var pendingSingleTapTask: Task<Void, Never>?

    private var cachedCustomFontJS: (familyName: String, js: String)?
    private var lastAppliedScrollEnabled: Bool? = nil
    private var userNavigationGeneration = 0
    /// Readium relocations carry no reason, so a touch or key press just before one marks it as the user's.
    private var readiumInteractionAt: ContinuousClock.Instant?
    private var readerLayoutGeneration = 0
    @Published private(set) var readerLayoutInProgress = false
    private var readerLayoutTask: Task<Void, Never>?
    private var pendingSpread: UUID?
    private var lastLayout: ReaderLayoutState?
    private let reflowCover = ReaderReflowCover()
    private var readerTopInset: (windowSize: CGSize, top: CGFloat)?

    private let speedTracker = ReadingSpeedTracker()

    private let companion: ReaderCompanionController
    var isReadTogetherActive: Bool { companion.isActive }
    var castingCanvasSize: CGSize? { companion.castingCanvasSize }

    var preferredColorScheme: ColorScheme? {
        appearanceController.preferredColorScheme
    }

    var effectiveAppearance: ClassicReaderAppearance {
        appearanceController.effectiveAppearance
    }

    func updateSystemColorScheme(_ colorScheme: ColorScheme) {
        appearanceController.updateSystemColorScheme(colorScheme)
    }

    func flushPendingAppearanceUpdate() {
        appearanceController.flushPendingUpdate()
    }

    var currentProgress: Double? {
        get { sessionSnapshot.progress }
        set { updateSessionSnapshot { $0.progress = newValue } }
    }

    var visiblePageRange: ClosedRange<Int>? {
        get { sessionSnapshot.visiblePageRange }
        set { updateSessionSnapshot { $0.visiblePageRange = newValue } }
    }

    var currentSectionTitle: String? {
        get { sessionSnapshot.sectionTitle }
        set { updateSessionSnapshot { $0.sectionTitle = newValue } }
    }

    var currentTOCEntryId: String? {
        get { sessionSnapshot.tocEntryId }
        set { updateSessionSnapshot { $0.tocEntryId = newValue } }
    }

    var minutesLeftInChapter: Int? {
        get { sessionSnapshot.minutesLeftInChapter }
        set { updateSessionSnapshot { $0.minutesLeftInChapter = newValue } }
    }

    var minutesLeftInBook: Int? {
        get { sessionSnapshot.minutesLeftInBook }
        set { updateSessionSnapshot { $0.minutesLeftInBook = newValue } }
    }

    var readingSpeedDisplay: String? {
        get { sessionSnapshot.readingSpeedDisplay }
        set { updateSessionSnapshot { $0.readingSpeedDisplay = newValue } }
    }

    private func updateSessionSnapshot(_ update: (inout ReaderSessionSnapshot) -> Void) {
        var next = sessionSnapshot
        update(&next)
        if next != sessionSnapshot {
            sessionSnapshot = next
        }
    }

    var isComicBook: Bool { pagedContent.isComicBook }

    var effectiveComicLayout: ReaderComicLayoutOption { pagedContent.effectiveComicLayout }

    var autoComicLayout: ReaderComicLayoutOption { pagedContent.autoComicLayout }

    var comicLayoutOverride: ReaderComicLayoutOption? {
        pagedContent.comicDirectionOverride.map(ReaderComicLayoutOption.init)
    }

    func setComicLayoutOverride(_ layout: ReaderComicLayoutOption?) {
        pagedContent.setComicDirectionOverride(layout?.readingDirection)
    }

    var isRightToLeftPageProgression: Bool { pagedContent.isRightToLeftPageProgression || stripReversed }

    var pdfLayout: PDFReadingLayout { pagedContent.pdfLayout }

    func setPDFSpread(_ spread: Bool) { pagedContent.setPDFSpread(spread) }

    func setPDFLayout(_ layout: PDFReadingLayout) {
        pagedContent.setPDFLayout(layout)
    }

    var backwardButtonIconName: String {
        isRightToLeftPageProgression ? "chevron.right" : "chevron.left"
    }

    var forwardButtonIconName: String {
        isRightToLeftPageProgression ? "chevron.left" : "chevron.right"
    }

    var chapterFraction: Double? {
        guard let currentProgress, let index = tocIndex.chapterIndex(for: currentProgress),
              tocIndex.progressions.indices.contains(index),
              let end = tocIndex.chapterEndProgression(atChapter: index) else { return nil }
        let start = tocIndex.progressions[index].progression
        guard end > start else { return nil }
        return min(1, max(0, (currentProgress - start) / (end - start)))
    }

    var printPageLabel: String? {
        visiblePageRange.flatMap { tocIndex.pageLabel(atPage: max(1, $0.lowerBound)) }
    }

    var pageSummaryText: String? { pageSummary(printed: true) }

    func pageSummary(printed: Bool) -> String? {
        guard totalPages > 0 else { return nil }
        if let range = visiblePageRange {
            let lo = max(1, range.lowerBound)
            let hi = max(lo, range.upperBound)
            if printed, let current = tocIndex.pageLabel(atPage: lo) {
                let last = tocIndex.lastPageLabel ?? String(totalPages)
                return "Page \(current) of \(last)"
            }
            return lo == hi ? "Page \(lo) of \(totalPages)" : "Pages \(lo)-\(hi) of \(totalPages)"
        }
        let page = max(1, min(totalPages, Int(round((currentProgress ?? 0) * Double(totalPages)))))
        return "Page \(page) of \(totalPages)"
    }

    var chapterPageSummaryText: String? {
        switch state {
        case .readyEPUB, .readyFoliate: break
        default: return nil
        }
        guard totalPages > 0 else { return nil }
        let visible =
            visiblePageRange
            ?? {
                let page = tocIndex.pageNumber(forProgression: currentProgress ?? 0)
                    ?? max(1, min(totalPages, Int(round((currentProgress ?? 0) * Double(totalPages)))))
                return page...page
            }()
        // Resolve in the displayed page units; the engine's section ID can lag a relocation.
        guard let entry = tocIndex.entries.last(where: {
            tocIndex.entryLengths.pageRanges[$0.id]?.contains(visible.lowerBound) == true
        }), let chapter = tocIndex.entryLengths.pageRanges[entry.id]
        else { return nil }
        let count = chapter.count
        let lo = min(max(visible.lowerBound - chapter.lowerBound + 1, 1), count)
        let hi = min(max(visible.upperBound - chapter.lowerBound + 1, lo), count)
        return lo == hi ? "Page \(lo) of \(count) in chapter" : "Pages \(lo)-\(hi) of \(count) in chapter"
    }

    var bottomBarPrimarySummaryText: String? {
        chapterPagesLeftSummaryText ?? pageSummaryText
    }

    private var chapterPagesLeftSummaryText: String? {
        guard totalPages > 0,
            let chapterIndex = currentChapterIndex,
            let chapterEndProgression = tocIndex.chapterEndProgression(atChapter: chapterIndex)
        else {
            return nil
        }

        let visibleUpperPage = max(
            1,
            min(
                totalPages,
                visiblePageRange?.upperBound
                    ?? Int(round((currentProgress ?? 0) * Double(totalPages)))
            )
        )
        let chapterEndPage = max(visibleUpperPage, min(totalPages, Int(ceil(chapterEndProgression * Double(totalPages)))))
        let pagesLeft = max(0, chapterEndPage - visibleUpperPage)

        if pagesLeft == 1 {
            return "1 page left in chapter"
        }
        return "\(pagesLeft) pages left in chapter"
    }

    var percentSummaryText: String {
        "\(Int((currentProgress ?? 0) * 100))%"
    }

    var progressSummaryText: String {
        [pageSummaryText, percentSummaryText].compactMap { $0 }.joined(separator: " • ")
    }

    private var hasStarted = false
    var readerPublication: Publication? { publicationSession.publication }
    private let publicationSession: ReaderPublicationSession
    private let initialLocationResolver: ReaderInitialLocationResolver
    private let tocIndex: ReaderTOCIndex
    private let locationPipeline = ReaderLocationPipeline()
    private let sectionTitleResolver = ReaderSectionTitleResolver()

    var currentChapterIndex: Int? {
        chapterIndex(for: currentProgress)
    }

    private func chapterIndex(for progress: Double?) -> Int? {
        tocIndex.chapterIndex(for: progress)
    }

    private(set) var readingJump = 0

    var clubChapterMarks: [ClubReadingStopMark] {
        var ends = Set<Double>()
        return tocIndex.progressions.enumerated().compactMap { index, item in
            guard let end = tocIndex.chapterEndProgression(atChapter: index),
                  end > item.progression, end <= 1, ends.insert(end).inserted else { return nil }
            return ClubReadingStopMark(title: item.entry.displayTitle, fraction: end)
        }
    }

    var tocTickProgressions: [Double] {
        tocIndex.tickProgressions
    }

    var tocEntryLengths: ReaderTOCIndex.EntryLengths {
        tocIndex.entryLengths
    }
    private var pendingInitialChapterSelection: EbookReaderInitialSelection?
    nonisolated(unsafe) private var seekObserver: NSObjectProtocol?
    nonisolated(unsafe) private var backgroundObserver: NSObjectProtocol?
    nonisolated(unsafe) private var foregroundObserver: NSObjectProtocol?

    func startTTS(from requestedLocator: Locator? = nil) {
        guard let publication = publicationSession.publication,
            ttsStartTask == nil,
            !ttsService.isPlaying,
            !ttsService.isPaused
        else { return }
        if ttsService.synthesizer == nil {
            ttsService.configure(
                with: publication,
                title: book.title,
                author: book.author ?? book.authors?.joined(separator: ", "),
                artworkURL: book.coverURL,
                contentIdentifier: book.id
            )
        }
        isTTSFollowSuspendedByUser = false
        progress.noteUserNavigation()

        ttsStartTask = Task { @MainActor [weak self] in
            guard let self else { return }
            defer { ttsStartTask = nil }
            await speedTracker.pause()
            guard !Task.isCancelled else { return }

            let visibleLocator: Locator?
            if let requestedLocator {
                visibleLocator = requestedLocator
            } else {
                visibleLocator = await readerEngineAdapter?.ttsLocator(at: nil)
            }

            guard !Task.isCancelled else { return }
            let persistedLocator = book.epubLocator
                .flatMap { try? Locator(jsonString: $0) }
            ttsService.startSpeaking(from: visibleLocator ?? persistedLocator)
        }
    }

    func handleReaderDoubleTap(at point: CGPoint) {
        pendingSingleTapTask?.cancel()
        pendingSingleTapTask = nil

        if isReadAloudMode, case .readyEPUB(let navigator) = state {
            handleReadAloudTap(at: point, in: navigator)
            return
        }
        if linkedReadAlong.isFollowRequested, let linkedLineTapHandler {
            linkedLineTapHandler(point)
            return
        }

        guard ttsService.isPlaying || ttsService.isPaused else { return }
        ttsRetargetTask?.cancel()
        ttsRetargetTask = Task { @MainActor [weak self] in
            guard let self, let adapter = readerEngineAdapter else { return }
            defer { ttsRetargetTask = nil }
            guard let locator = await adapter.ttsLocator(at: point),
                !Task.isCancelled
            else { return }
            isTTSFollowSuspendedByUser = false
            ttsService.stop()
            await Task.yield()
            guard !Task.isCancelled else { return }
            startTTS(from: locator)
        }
    }

    private let profileSession: ProfileSession

    init(
        book: Book,
        initialChapterSelection: EbookReaderInitialSelection? = nil,
        readerEngineOverride: ReaderEngineKind? = nil,
        providerResolver: any LibraryProviderResolving,
        libraryCache: LibraryBookCache? = nil,
        presentation: AppPresentationState? = nil,
        bookStore: BookStoreRepository? = nil,
        profileSession: ProfileSession = .owner,
        linkedPlayback: (any PlaybackControlling)? = nil,
        reduceMotionEnabled: @escaping () -> Bool = { UIAccessibility.isReduceMotionEnabled }
    ) {
        self.profileSession = profileSession
        self.linkedPlayback = linkedPlayback ?? profileSession.playback.composition.controller
        self.reduceMotionEnabled = reduceMotionEnabled
        let libraryCache = libraryCache ?? profileSession.appState.libraryCache
        let presentation = presentation ?? profileSession.appState.presentation
        let bookStore = bookStore ?? profileSession.bookStore
        let notebookSync = ProviderReaderNotebookSync(book: book, providerResolver: providerResolver, siloIDMap: profileSession.siloReaderArtifacts, bookNoteIDs: profileSession.grimmoryBookNotes, bookOrbitQueue: profileSession.isOwner ? .shared : nil, allowsExternalSync: profileSession.isOwner)
        self.book = book
        self.readerEngineOverride = readerEngineOverride
        self.providerResolver = providerResolver
        self.libraryCache = libraryCache
        self.presentation = presentation
        self.annotationController = ReaderAnnotationController(
            book: book,
            store: ReaderArtifactsAdapter(book: book, store: profileSession.readerArtifacts, profileSession: profileSession),
            sync: notebookSync,
            persistVocab: { await bookStore.upsertVocabEntry($0) },
            fillDefinition: { id, definition in
                try? await bookStore.updateVocabDefinition(id: id, definition: definition, onlyIfMissing: true)
            },
            defineWord: { word, language in
                let lookup = DefinitionLookupService.shared
                if profileSession.preferences.loadPreferences().vocabOfflineOnly {
                    return await lookup.offlineDefinition(for: word)
                }
                return await lookup.definition(for: word, language: language)
            }
        )
        let overrides = ReaderAppearanceOverrideStore(defaults: { profileSession.defaults })
        self.appearanceOverrides = overrides
        let appearance = overrides.appearanceToOpen(bookID: book.stableId, fallback: ClassicReaderAppearance())
        let appearanceController = ReaderAppearanceController(appearance: appearance, persist: { look in
            overrides.save(look, forBook: book.stableId)
        })
        let locatorProgress = ReaderLocatorProgress()
        self.appearanceController = appearanceController
        self.locatorProgress = locatorProgress
        let readAloud = ReaderReadAloudController(
            book: book,
            libraryCache: libraryCache,
            appearanceController: appearanceController,
            locatorProgress: locatorProgress,
            profileSession: profileSession
        )
        self.readAloud = readAloud
        let tocIndex = ReaderTOCIndex()
        self.tocIndex = tocIndex
        self.initialLocationResolver = ReaderInitialLocationResolver(
            book: book,
            libraryCache: libraryCache,
            tocIndex: tocIndex,
            readAloud: readAloud,
            profileSession: profileSession
        )
        self.progress = ReaderProgressController(
            book: book,
            providerResolver: providerResolver,
            libraryCache: libraryCache,
            bookStore: bookStore,
            locatorProgress: locatorProgress,
            readAloud: readAloud,
            profileSession: profileSession
        )
        self.companion = ReaderCompanionController(book: book, profileSession: profileSession)
        self.pagedContent = ReaderPagedContentController(
            book: book,
            providerResolver: providerResolver,
            libraryCache: libraryCache,
            appearanceController: appearanceController,
            profileSession: profileSession
        )
        self.pendingInitialChapterSelection = initialChapterSelection
        self.publicationSession = ReaderPublicationSession(
            book: book,
            providerResolver: providerResolver,
            profileSession: profileSession
        )
        super.init()
        ttsService.pronunciations = ReaderPronunciations(bookID: book.stableId, defaults: profileSession.defaults)
        profileSession.playback.registerReader(self)
        notebookSync.bookOrbitSpineHrefs = { [weak self] in
            guard let publication = self?.publicationSession.publication else { return [:] }
            return Dictionary(uniqueKeysWithValues: publication.readingOrder.enumerated().map { index, link in
                ("/6/\(2 * (index + 1))", link.href)
            })
        }
        notebookSync.activeReaderEngine = { [weak self] in self?.activeReaderEngineKind ?? .readium }
        notebookSync.epubFileURL = { [weak self] in self?.publicationSession.fileURL }
        currentProgress = book.canonicalEbookProgress
        locationPipeline.reset(initialProgression: book.canonicalEbookProgress)
        annotationController.markupPreferences = { ReaderMarkupPreferences(defaults: profileSession.defaults) }
        annotationController.onChange = { [weak self] in
            self?.objectWillChange.send()
        }
        annotationController.onDecorationRefresh = { [weak self] in
            self?.applyAnnotationDecorations()
        }
        annotationController.locationProvider = { [weak self] in
            self?.currentArtifactLocation()
        }
        annotationController.contextProvider = { [weak self] in
            guard let self else { return nil }
            return ReaderAnnotationController.Context(
                selection: pendingSelection ?? readerEngineAdapter?.currentSelection,
                engineKind: activeReaderEngineKind,
                progress: currentProgress,
                chapterTitle: currentSectionTitle
            )
        }
        annotationController.clearSelection = { [weak self] in
            self?.readerEngineAdapter?.clearSelection()
            self?.pendingSelection = nil
        }
        tocIndex.onEntriesChange = { [weak self] in
            self?.objectWillChange.send()
        }
        readAloud.host = self
        companion.host = self
        progress.host = self
        pagedContent.host = self

        appearanceController.onChange = { [weak self] in
            self?.objectWillChange.send()
        }
        appearanceController.onApply = { [weak self] appearance in
            self?.applyAppearance(appearance)
        }
        appearanceController.onAppearanceChange = { [weak self] appearance in
            self?.pagedContent.appearanceDidChange(appearance)
        }

        seekObserver = NotificationCenter.default.addObserver(
            forName: NSNotification.Name("SeekToEbookBookmark"),
            object: nil,
            queue: .main
        ) { [weak self] notification in
            guard let bookmark = notification.object as? Bookmark,
                let self = self,
                bookmark.bookId == self.book.stableId || bookmark.bookId == self.book.id
            else { return }
            Task { await self.seekToBookmark(bookmark) }
        }

        backgroundObserver = NotificationCenter.default.addObserver(
            forName: UIApplication.didEnterBackgroundNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self else { return }
                await self.speedTracker.pause()
                if self.readAloud.isPlaybackActive {
                    self.readAloud.syncPositionNow()
                    self.flushProgressToServer(reason: "background")
                } else {
                    _ = await self.readerEngineAdapter?.flushPosition()
                    self.saveProgress()
                    self.flushProgressToServer(reason: "background")
                }
            }
        }

        foregroundObserver = NotificationCenter.default.addObserver(
            forName: UIApplication.willEnterForegroundNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.readAloud.reconcileAfterForeground()
            }
        }
    }

    deinit {
        ttsStartTask?.cancel()
        ttsRetargetTask?.cancel()
        ttsNavigationTask?.cancel()
        pinchResizePreviewClearTask?.cancel()
        readerLayoutTask?.cancel()
        if let seekObserver { NotificationCenter.default.removeObserver(seekObserver) }
        if let backgroundObserver { NotificationCenter.default.removeObserver(backgroundObserver) }
        if let foregroundObserver { NotificationCenter.default.removeObserver(foregroundObserver) }
    }

    private var isRetired = false

    func retire() async {
        guard !isRetired else { return }
        isRetired = true
        markDecorationTask?.cancel()
        resume.invalidate()
        reflowCover.uncover()
        journeyCaptureTask?.cancel()
        pageTurnAnimator.cancelQueuedMoves()
        pageTurnAnimator.retire()
        liveCurl.detach()
        searchService.cancel()
        let tasks = [ttsStartTask, ttsRetargetTask, ttsNavigationTask, pendingSingleTapTask, pinchResizePreviewClearTask, readerLayoutTask]
        tasks.forEach { $0?.cancel() }
        if let seekObserver { NotificationCenter.default.removeObserver(seekObserver) }
        if let backgroundObserver { NotificationCenter.default.removeObserver(backgroundObserver) }
        if let foregroundObserver { NotificationCenter.default.removeObserver(foregroundObserver) }
        await publicationSession.retire()
        await readAloud.retire()
        linkedReadAlong.retire()
        await progress.retire()
        await companion.stop()
        endServerPageStreamingSession()
        for task in tasks { await task?.value }
        guard !isPeeking else { return }
        await profileSession.readingStats.endSession(bookId: book.stableId, uploadToServer: false)
        await profileSession.readingStats.flush()
        await profileSession.listeningStats.flush()
    }

    func startIfNeeded() {
        guard !isRetired else { return }
        guard !hasStarted else { return }
        hasStarted = true
        progress.beginHydration()
        publicationSession.begin { [weak self] in
            guard let self else { return }
            await self.open()
            self.progress.beginRestorationWhenReady()
        }
    }

    private func open() async {
        defer {
            Task { @MainActor [weak self] in
                await self?.annotationController.syncNotebookEntriesIfNeeded()
            }
        }
        if !publicationSession.hasLocalAsset {
            await pagedContent.refreshServerFormatIfNeeded()
            do {
                if try await pagedContent.openServerStreamedComicIfAvailable() { return }
            } catch is CancellationError {
                return
            } catch {
                state = .failed(error)
                return
            }
        }

        let fileURL: URL
        switch await publicationSession.resolveAsset(openStreamed: { session in
            try await self.openPublication(streamedWith: session)
        }) {
        case .file(let url):
            fileURL = url
        case .streamed, .cancelled:
            return
        case .downloadFailed(let error):
            AppLogger.general.error("Reader asset preparation failed: \(error)")
            presentation.presentError(
                title: "Could Not Download Ebook",
                message: "\(book.title): \(error.localizedDescription)"
            )
            state = .failed(error)
            return
        case .notFound:
            let fileNotFoundError = ClassicReaderError.fileNotFound(book.filePath ?? book.ebookFileURL?.path)
            presentation.presentError(
                title: "Ebook Not Found",
                message: "\(book.title): The file could not be located. Try re-downloading it."
            )
            state = .failed(fileNotFoundError)
            return
        }

        var isDir: ObjCBool = false
        if FileManager.default.fileExists(atPath: fileURL.path, isDirectory: &isDir), isDir.boolValue {
            do {
                try await openImageFolder(at: fileURL)
            } catch is CancellationError {
                return
            } catch {
                state = .failed(error)
            }
            return
        }

        let ext = fileURL.pathExtension.lowercased()
        if ext == EbookFormat.fb2.rawValue || isFB2File(fileURL) {
            do {
                try await openFoliateFile(at: fileURL, format: .fb2)
            } catch is CancellationError {
                return
            } catch {
                presentation.presentError(
                    title: "Could Not Open FictionBook",
                    message: "\(book.title): \(error.localizedDescription)"
                )
                state = .failed(error)
            }
            return
        }

        if ext == EbookFormat.pdf.rawValue {
            do {
                try await openPDF(at: fileURL)
            } catch is CancellationError {
                return
            } catch {
                presentation.presentError(
                    title: "Could Not Open PDF",
                    message: "\(book.title): \(error.localizedDescription)"
                )
                state = .failed(error)
            }
            return
        }

        var isComicArchive = ext == EbookFormat.cbz.rawValue || ext == EbookFormat.cbr.rawValue
        if !isComicArchive, ext == EbookFormat.epub.rawValue,
            isComicBook || providerResolver.capability(ServerPageProvider.self, for: book) != nil {
            isComicArchive = await pagedContent.isComicArchiveWithoutEPUBContainer(fileURL)
        }
        if isComicArchive {
            do {
                try await openComicArchive(at: fileURL)
            } catch is CancellationError {
                return
            } catch {
                presentation.presentError(
                    title: "Could Not Open Comic Book",
                    message: "\(book.title): \(error.localizedDescription)"
                )
                state = .failed(error)
            }
            return
        }

        if ext == EbookFormat.azw3.rawValue, FoliateRuntimeSupport.isAvailable {
            do {
                try await openFoliateFile(at: fileURL, format: .azw3)
                return
            } catch is CancellationError {
                return
            } catch {
                guard !isRetired, !Task.isCancelled else { return }
                AppLogger.library.debug("Direct AZW3 open failed, trying Kindle conversion")
            }
        }

        if EbookFormat.mobiExtensions.contains(ext) {
            do {
                let epubURL = try await profileSession.ebooks.convertMobiToEpub(fileURL)
                try await openPublication(at: epubURL)
            } catch is CancellationError {
                return
            } catch let error as MobiConversionError where error == .encrypted {
                presentation.presentError(
                    title: "DRM-Protected File",
                    message: "\(book.title): This Kindle file is DRM-protected and cannot be opened. Please use a DRM-free copy."
                )
                state = .failed(error)
            } catch {
                AppLogger.general.warning("EPUB path failed bookDiagnosticID=\(bookDiagnosticID); trying HTML fallback: \(error.localizedDescription)")
                do {
                    try await openMobiAsHTML(fileURL)
                } catch is CancellationError {
                    return
                } catch {
                    presentation.presentError(
                        title: "Could Not Open Kindle File",
                        message: "\(book.title): \(error.localizedDescription)"
                    )
                    state = .failed(error)
                }
            }
            return
        }

        if !ext.isEmpty && ext != EbookFormat.epub.rawValue {
            let supportedExtensions = EbookFormat.allExtensions
            if !supportedExtensions.contains(ext) {
                let error = ClassicReaderError.unsupportedFormat(ext)
                presentation.presentError(
                    title: "Unsupported File Format",
                    message: "\(book.title): .\(ext) files are not supported. Supported formats: EPUB, PDF, CBZ, CBR, MOBI, AZW3, FB2."
                )
                state = .failed(error)
                return
            }
        }

        do {
            try await openPublication(at: fileURL)
        } catch is CancellationError {
            return
        } catch {
            if book.source == .local,
                let stagedURL = try? profileSession.ebooks.copyToCanonicalLocation(fileURL),
                stagedURL != fileURL
            {
                do {
                    try await openPublication(at: stagedURL)
                    Task { @MainActor in
                        libraryCache.mutateBook(uniqueId: book.uniqueId) { $0.ebookFileURL = stagedURL }
                    }
                    return
                } catch is CancellationError {
                    return
                } catch {
                    presentation.presentError(
                        title: "Could Not Open Ebook",
                        message: "\(book.title): \(readerOpenFailureMessage(error))"
                    )
                    state = .failed(error)
                    return
                }
            }
            publicationSession.discardUnreadableAsset(at: fileURL)
            presentation.presentError(
                title: "Could Not Open Ebook",
                message: "\(book.title): \(readerOpenFailureMessage(error))"
            )
            state = .failed(error)
        }
    }

    func retryOpen() {
        guard case .failed = state, !isRetired else { return }
        publicationSession.cleanup()
        pagedContent.endServerPageStreamingSession()
        state = .loading
        publicationSession.begin { [weak self] in
            guard let self else { return }
            await self.open()
            self.progress.beginRestorationWhenReady()
        }
    }

    private func openMobiAsHTML(_ fileURL: URL) async throws {
        let html = try await MobiConverter.extractHTMLForWebKit(mobiURL: fileURL)
        let wv = await MainActor.run { () -> WKWebView in
            let webView = WKWebView()
            webView.loadHTMLString(html, baseURL: nil)
            return webView
        }
        state = .readyHTML(wv)
    }

    private func openFoliateFile(at fileURL: URL, format: EbookFormat) async throws {
        guard FoliateRuntimeSupport.isAvailable else {
            throw FoliateReaderError.runtimeUnavailable
        }
        annotationController.loadBookmarks()
        annotationController.loadAnnotations()
        tocEntries = []
        totalPages = 0
        isFixedLayoutBook = false
        readerEngineSelection = ReaderEngineSelection(
            preferred: .foliate,
            active: .foliate,
            fallbackReason: nil
        )
        epubBridgeSession?.close()
        epubBridgeSession = nil
        epubBridgeIdentity = nil

        let currentBook = libraryCache.bookInMemory(uniqueId: book.uniqueId) ?? book
        let initialLocatorJSON = currentBook.epubLocator.flatMap { locatorJSON -> String? in
            if format == .azw3, EpubLocationBridge.sourceEngine(from: locatorJSON) != .foliate {
                return nil
            }
            return (try? Locator(jsonString: locatorJSON)) == nil ? nil : locatorJSON
        }
        let adapter = try await makeFoliateAdapter(
            source: .file(fileURL, fileExtension: format.rawValue),
            initialLocatorJSON: initialLocatorJSON,
            initialProgression: currentBook.canonicalEbookProgress
        )
        readerEngineAdapter = adapter
        state = .readyFoliate(adapter)
        wireFoliateAdapter(adapter)
        AppLogger.library.debug("Using Foliate reader engine bookDiagnosticID=\(bookDiagnosticID)")
    }

    private func makeFoliateAdapter(
        source: FoliateBookSource,
        initialLocatorJSON: String?,
        initialProgression: Double
    ) async throws -> FoliateReaderEngineAdapter {
        guard !isRetired else { throw CancellationError() }
        var preparedAdapter: FoliateReaderEngineAdapter?
        do {
            let adapter = try await FoliateReaderEngineAdapter.make(
                source: source,
                initialLocatorJSON: initialLocatorJSON,
                initialProgression: initialProgression,
                appearance: spreadAdjusted(effectiveAppearance),
                annotations: annotationController.annotations,
                onPrepared: { [weak self] adapter in
                    preparedAdapter = adapter
                    guard let self, !isRetired else {
                        adapter.tearDown()
                        return
                    }
                    readerEngineAdapter = adapter
                }
            )
            guard !isRetired else { throw CancellationError() }
            return adapter
        } catch {
            preparedAdapter?.tearDown()
            if let preparedAdapter, readerEngineAdapter?.viewController === preparedAdapter.viewController {
                readerEngineAdapter = nil
            }
            throw error
        }
    }

    private func openPublication(at fileURL: URL) async throws {
        try await applyOpenedPublication(publicationSession.open(at: fileURL))
    }

    private func openPublication(streamedWith session: GrimmoryEpubStreamingSession) async throws {
        try await applyOpenedPublication(publicationSession.openStreamed(session))
    }

    private func isFB2File(_ fileURL: URL) -> Bool {
        guard fileURL.pathExtension.caseInsensitiveCompare(EbookFormat.epub.rawValue) == .orderedSame,
            let handle = try? FileHandle(forReadingFrom: fileURL)
        else {
            return false
        }
        defer { try? handle.close() }
        let prefix = (try? handle.read(upToCount: 65_536)) ?? Data()
        return String(decoding: prefix, as: UTF8.self).range(
            of: "<FictionBook",
            options: .caseInsensitive
        ) != nil
    }

    private func schedulePositionIndex(positions: [[Locator]]? = nil) {
        publicationSession.schedulePositionIndex(positions: positions) { [weak self] publication, positionsByReadingOrder in
            guard let self else { return }
            await finishPositionIndex(in: publication, positions: positionsByReadingOrder)
        }
    }

    private func finishPositionIndex(in publication: Publication, positions: [[Locator]]) async {
        let markers = await ReaderTOCIndex.resolvePageMarkers(in: publication)
        let anchors = await ReaderTOCIndex.resolveAnchorFractions(for: tocIndex.entries, in: publication)
        guard !Task.isCancelled, !isRetired else { return }
        tocIndex.loadPositions(positions)
        tocIndex.loadPageMarkers(markers)
        tocIndex.loadAnchorFractions(anchors)
        totalPages = tocIndex.pageCount
        if !isPeeking { await profileSession.readingStats.updateBookTotalPages(bookId: book.id, totalPages: totalPages) }
        guard !Task.isCancelled, !isRetired else { return }
        buildTOCProgressionTable(readingOrderPositions: positions)
        updateEPUBPageState(using: lastKnownLocator)
    }

    private func applyOpenedPublication(_ opened: ReaderPublicationSession.Opened) async throws {
        try Task.checkCancellation()
        let publication = opened.publication
        let fileURL = opened.fileURL
        ttsService.configure(
            with: publication,
            title: book.title,
            author: book.author ?? book.authors?.joined(separator: ", "),
            artworkURL: book.coverURL,
            contentIdentifier: book.id
        )

        let toc = (try? await publication.tableOfContents().get()) ?? []
        if toc.isEmpty {
            tocEntries = publication.readingOrder.enumerated().map { index, link in
                let cleaned = link.title?.trimmingCharacters(in: .whitespacesAndNewlines)
                let title = (cleaned?.isEmpty == false ? cleaned : nil) ?? "Chapter \(index + 1)"
                return ClassicTOCEntry(id: "spine-\(index)-\(link.href)", link: link, depth: 0, displayTitle: title)
            }
        } else {
            tocEntries = ReaderTOCIndex.flatten(toc)
        }
        let smilResources = publication.resources.filterByMediaType(.smil)
        let manifestHasOverlays =
            !smilResources.isEmpty
            || publication.resources.contains {
                let href = $0.href.lowercased()
                return href.hasSuffix(".smil") || href.contains(".smil#")
            }

        var archiveFeatures: EPUB3Features?
        if !manifestHasOverlays,
            book.epub3Features?.hasMediaOverlay != true,
            let fileURL,
            EbookFormat.from(fileExtension: fileURL.pathExtension) == .epub
        {
            archiveFeatures = await EPUB3SMILParser.detectFeatures(epubFileURL: fileURL)
        }
        let hasOverlayResources =
            manifestHasOverlays
            || archiveFeatures?.hasMediaOverlay == true
        let usesMediaOverlayPosition = book.hasEPUB3MediaOverlay || hasOverlayResources
        isFixedLayoutBook =
            publication.metadata.layout == .fixed
            || archiveFeatures?.hasFixedLayout == true
        if book.source == .storyteller, let fileURL {
            let revision = await ReaderMarkRecovery.revision(fileURL: fileURL)
            try Task.checkCancellation()
            let recovery = ReaderMarkRecovery(
                revision: revision, bookID: book.uniqueId, defaults: profileSession.defaults,
                readOnly: isPeeking, hrefs: publication.readingOrder.map(\.href)
            )
            annotationController.markRecovery = recovery
            annotationController.enrichMarkLocation = { [weak self] location in
                guard let self, let json = location.locator else { return location }
                let anchor: String?
                if let stored = try? Locator(jsonString: json), !stored.locations.fragments.isEmpty {
                    anchor = await ReaderMarkRecovery.fragmentAnchor(json, fileURL: fileURL)
                } else {
                    anchor = await visibleMarkAnchor(for: json)
                }
                return ReaderArtifactLocation(
                    position: location.position, locator: recovery.stamp(json, anchor: anchor), chapterTitle: location.chapterTitle
                )
            }
        }
        annotationController.loadBookmarks()
        annotationController.loadAnnotations()
        try await configureReaderEngine(
            publication: publication,
            fileURL: fileURL,
            hasMediaOverlay: hasOverlayResources
        )
        try Task.checkCancellation()

        var deferredPositions: [[Locator]]?
        if fileURL == nil {
            tocIndex.clearPositions()
            totalPages = 0
            schedulePositionIndex()
        } else {
            let positionsByReadingOrder = (try? await publication.positionsByReadingOrder().get()) ?? []
            if usesMediaOverlayPosition || isFixedLayoutBook {
                await finishPositionIndex(in: publication, positions: positionsByReadingOrder)
            } else {
                tocIndex.loadPositions(positionsByReadingOrder)
                totalPages = tocIndex.pageCount
                deferredPositions = positionsByReadingOrder
            }
        }

        // A dual item's audiobook shares this cache key, and untimed contents would replace its chapters.
        if !hasOverlayResources, book.mediaType == .ebook, !tocEntries.isEmpty {
            let bookChapters = tocEntries.map { Chapter(id: $0.id, start: 0, end: 0, title: $0.displayTitle) }
            profileSession.readerArtifacts.saveCachedChapters(bookId: book.id, chapters: bookChapters)
        }

        let initial = await initialLocationResolver.resolve(
            ReaderInitialLocationResolver.Request(
                publication: publication,
                pendingSelection: pendingInitialChapterSelection,
                bridge: epubBridgeSession.map {
                    ReaderInitialLocationResolver.BridgeCheckpoint(
                        observedAt: $0.checkpointObservedAt,
                        locatorJSON: $0.initialReadiumLocatorJSON
                    )
                },
                engineKind: readerEngineSelection.active,
                usesMediaOverlayPosition: usesMediaOverlayPosition,
                epubFileURL: publicationSession.fileURL
            )
        )
        pendingInitialChapterSelection = nil
        let initialLocation = initial.locator
        let initialLocatorJSON = initial.locatorJSON
        epubBridgeSession?.setRestoreTarget(
            locatorJSON: initialLocatorJSON,
            fallbackProgression: usesMediaOverlayPosition
                ? nil
                : initialLocation?.locations.totalProgression
                    ?? initialLocation?.locations.progression
        )

        progress.noteInitialLocation(initialLocation)
        var readiumNavigator: EPUBNavigatorViewController?
        if readerEngineSelection.active == .foliate {
            do {
                func makeAdapter(source: FoliateBookSource) async throws -> FoliateReaderEngineAdapter {
                    try await makeFoliateAdapter(
                        source: source,
                        initialLocatorJSON: initialLocatorJSON,
                        initialProgression: usesMediaOverlayPosition
                            ? 0
                            : initialLocation?.locations.totalProgression
                                ?? initialLocation?.locations.progression
                                ?? currentProgress
                                ?? 0
                    )
                }

                let adapter: FoliateReaderEngineAdapter
                do {
                    adapter = try await makeAdapter(source: publicationSession.foliateSource())
                } catch is CancellationError {
                    throw CancellationError()
                } catch {
                    guard publicationSession.isStreaming else { throw error }
                    AppLogger.library.info("Retrying Foliate with a downloaded EPUB bookDiagnosticID=\(bookDiagnosticID)")
                    let downloadedURL = try await profileSession.downloads.prepareReaderAsset(for: book)
                    adapter = try await makeAdapter(
                        source: .file(downloadedURL, fileExtension: downloadedURL.pathExtension)
                    )
                }
                readerEngineAdapter = adapter
                state = .readyFoliate(adapter)
                wireFoliateAdapter(adapter)
                AppLogger.library.debug("Using Foliate reader engine bookDiagnosticID=\(bookDiagnosticID)")
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                let failure = error as NSError
                AppLogger.library.warning(
                    "Foliate unavailable bookDiagnosticID=\(bookDiagnosticID); falling back to Readium: \(error.localizedDescription) (\(failure.domain) \(failure.code))"
                )
                readerEngineSelection = ReaderEngineSelection(
                    preferred: .foliate,
                    active: .readium,
                    fallbackReason: .foliateUnavailable
                )
                restartEpubBridgeSession()
                epubBridgeSession?.setRestoreTarget(
                    locatorJSON: initialLocatorJSON,
                    fallbackProgression: usesMediaOverlayPosition
                        ? nil
                        : initialLocation?.locations.totalProgression
                            ?? initialLocation?.locations.progression
                )
            }
        }
        if readerEngineSelection.active == .readium {
            let safeInitialLocation =
                initialLocatorJSON
                .flatMap(EpubLocationBridge.locatorForReadiumRestore)
                .flatMap { try? Locator(jsonString: $0) }
            let navigator = try EPUBNavigatorViewController(
                publication: publication,
                initialLocation: safeInitialLocation,
                config: makeConfig(from: effectiveAppearance)
            )
            navigator.delegate = self
            let adapter = ReadiumReaderEngineAdapter(
                navigator: navigator,
                publication: publication
            )
            adapter.onUserInteraction = { [weak self, weak navigator] in
                self?.readiumInteractionAt = .now
                self?.markUserEPUBNavigation(interactingAt: navigator?.currentLocation)
            }
            readerEngineAdapter = adapter
            state = .readyEPUB(navigator)
            liveCurl.attach(to: navigator.view)
            readiumNavigator = navigator
            progress.noteInitialLocation(navigator.currentLocation ?? safeInitialLocation)
            annotationController.observeDecorationInteractions(on: navigator)
        }
        applyAnnotationDecorations()

        lastAppliedScrollEnabled = appearance.scrollEnabled

        lastLayout = nil
        applyAppearance(effectiveAppearance)
        if !isFixedLayoutBook, !book.hasEPUB3MediaOverlay, initialLocation != nil, let navigator = readiumNavigator {
            resume.emphasizeOnOpen(savedLocator: initialLocation, in: navigator)
        }

        if book.source == .storyteller, !book.isFinished {
            Task {
                if let provider = providerResolver.provider(for: book.providerId) as? StorytellerProvider {
                    await provider.syncFinishedStatus(for: book)
                }
            }
        }

        if book.epub3Features == nil {
            let hasOverlays = hasOverlayResources
            let isFixed = isFixedLayoutBook
            if hasOverlays || isFixed {
                let detected =
                    archiveFeatures
                    ?? EPUB3Features(
                        hasMediaOverlay: hasOverlays,
                        hasFixedLayout: isFixed,
                        smilFileCount: smilResources.count
                    )
                readAloud.noteDetectedFeatures(detected)
                Task { @MainActor in
                    libraryCache.mutateBook(uniqueId: book.uniqueId) { $0.epub3Features = detected }
                }
            }
        }

        if hasMediaOverlay, !isPeeking, let navigator = readiumNavigator {
            readAloud.beginPreparation(publication: publication, navigator: navigator)
        } else if !isPeeking {
            Task { await linkedReadAlong.prepare() }
        }

        if let loc = initialLocation {
            refreshSectionTitle(using: loc)
        }
        if let deferredPositions {
            schedulePositionIndex(positions: deferredPositions)
        }
    }

    private func configureReaderEngine(
        publication: Publication,
        fileURL: URL?,
        hasMediaOverlay: Bool
    ) async throws {
        let isEPUB =
            fileURL.flatMap { EbookFormat.from(fileExtension: $0.pathExtension) } == .epub
            || book.ebookFormat.flatMap { EbookFormat.from(fileExtension: $0) } == .epub
            || publicationSession.isStreaming
        let context = ReaderEnginePolicy.Context(
            source: book.source,
            isReflowableEPUB: isEPUB && publication.metadata.layout != .fixed,
            isReadAloud: book.isReadAloudBook,
            hasMediaOverlay: hasMediaOverlay || book.epub3Features?.hasMediaOverlay == true,
            isFixedLayout: publication.metadata.layout == .fixed
        )

        readerEngineSelection = ReaderEnginePolicy.selection(
            for: context,
            override: readerEngineOverride,
            foliateAvailable: FoliateRuntimeSupport.isAvailable
        )

        epubBridgeSession?.close()
        epubBridgeSession = nil
        epubBridgeIdentity = nil
        guard context.isReflowableEPUB,
            !context.isReadAloud,
            !context.hasMediaOverlay,
            !context.isFixedLayout,
            context.source != .storyteller
        else {
            return
        }
        guard let fileURL else {
            return
        }

        do {
            let fingerprint = try await EpubPublicationFingerprint.sha256(fileURL: fileURL)
            try Task.checkCancellation()
            epubBridgeIdentity = (
                bookKey: EpubBridgeBookKey.make(for: book, fileURL: fileURL),
                publicationFingerprint: fingerprint
            )
            restartEpubBridgeSession()
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            AppLogger.library.error(
                "Unable to initialize EPUB engine bridge bookDiagnosticID=\(bookDiagnosticID): \(error.localizedDescription)"
            )
            throw error
        }
    }

    func trackFromHere() {
        guard isPeeking, !isRetired, state.isReady else { return }
        objectWillChange.send()
        restartEpubBridgeSession(readOnly: false)
        epubBridgeSession?.setRestoreTarget(locatorJSON: nil, fallbackProgression: nil)
        epubBridgeSession?.confirmRestore(observedLocatorJSON: nil, fallbackProgression: nil)
        progress.trackFromHere()
        journey = ReaderJourneyStore(bookID: book.stableId, defaults: profileSession.defaults)
    }

    private func restartEpubBridgeSession(readOnly: Bool? = nil) {
        progress.resetBridgeWriteState()
        epubBridgeSession?.close()
        guard let epubBridgeIdentity else {
            epubBridgeSession = nil
            return
        }
        epubBridgeSession = EpubBridgeSession(
            bookKey: epubBridgeIdentity.bookKey,
            publicationFingerprint: epubBridgeIdentity.publicationFingerprint,
            engine: readerEngineSelection.active,
            readOnly: readOnly ?? isPeeking
        )
    }

    func search(query: String) {
        let anchor = (readerEngineAdapter?.currentLocatorJSON ?? lastKnownLocatorJSON)
            .flatMap { try? Locator(jsonString: $0) }
        guard let adapter = readerEngineAdapter, adapter.kind == .foliate else {
            searchModel.search(in: publicationSession.publication, query: query, from: anchor)
            return
        }
        searchService.search(in: adapter, query: query, from: anchor)
    }

    func librarianReadingContext(selection: ReaderSelectionSnapshot?) async -> LibrarianReadingContext? {
        guard !isRetired, profileSession.isOwner, !isFixedLayoutBook,
            let publication = publicationSession.publication,
            let adapter = readerEngineAdapter
        else { return nil }

        if let selection, let name = selection.librarianName {
            return LibrarianReadingContext(publication: publication, locator: selection.locator, selectedName: name)
        }

        let generation = userNavigationGeneration
        var previous: Locator?
        for attempt in 0..<8 {
            if attempt > 0 { try? await Task.sleep(for: .milliseconds(120)) }
            guard !isRetired, !Task.isCancelled, generation == userNavigationGeneration else { return nil }
            let visible = await adapter.ttsLocator(at: nil)
            guard !isRetired, !Task.isCancelled, generation == userNavigationGeneration else { return nil }
            let page = adapter.currentLocatorJSON.flatMap { try? Locator(jsonString: $0) }
            guard let locator = visible ?? page, page == nil || page?.href.removingFragment() == locator.href.removingFragment() else {
                previous = nil
                continue
            }
            let stable = previous?.href == locator.href && previous?.locations.progression == locator.locations.progression &&
                previous?.text.highlight == locator.text.highlight && previous?.text.before == locator.text.before
            previous = locator
            if stable, visible?.text.highlight?.isEmpty == false || attempt == 7 {
                let boundary = visible ?? locator.copy(text: { $0 = Locator.Text() })
                return LibrarianReadingContext(publication: publication, locator: boundary, selectedName: nil)
            }
        }
        return nil
    }

    private func visibleMarkAnchor(for json: String) async -> String? {
        guard let stored = try? Locator(jsonString: json),
            let visible = await readerEngineAdapter?.ttsLocator(at: nil),
            !ReaderLocationController.locationsDiffer(stored, visible)
        else { return nil }
        return try? visible.jsonString()
    }

    private func jump(_ action: (any ReaderEngineAdapter) async -> Bool) async {
        readingJump &+= 1
        guard let adapter = readerEngineAdapter, await prepareUserEPUBNavigation() else { return }
        let origin = adapter.currentLocatorJSON ?? lastKnownLocatorJSON
        var recent = origin
        if !isPeeking, let recovery = annotationController.markRecovery, let origin {
            let generation = userNavigationGeneration
            recent = recovery.stamp(origin, anchor: await visibleMarkAnchor(for: origin))
            guard generation == userNavigationGeneration, !isRetired, !Task.isCancelled else { return }
        }
        let chapter = currentSectionTitle
        let progress = currentProgress
        guard await action(adapter), !isRetired, let origin else { return }
        if journey.back.last?.locator != origin {
            journey.recordDeparture(from: .init(locator: origin, progress: progress ?? 0, chapter: chapter))
        }
        if !isPeeking, let recent {
            recentPlaces.record(.init(locator: recent, chapter: chapter, progress: progress, visited: Date()))
        }
        linkReturnLocatorJSON = origin
    }

    func navigateTo(locator: Locator) {
        Task { await jump { await $0.navigate(to: locator, animated: true) } }
    }

    func navigateTo(locatorJSON: String) {
        Task { await jump { await $0.restore(locatorJSON: locatorJSON, animated: true) } }
    }

    func navigateToSavedPlace(_ json: String, selectedText: String? = nil) {
        Task {
            if await recoverMarkIfNeeded(json, selectedText: selectedText) { return }
            await jump { await $0.restore(locatorJSON: json, animated: true) }
        }
    }

    private func recoverMarkIfNeeded(_ json: String?, selectedText: String? = nil) async -> Bool {
        guard let recovery = annotationController.markRecovery, recovery.needsRecovery(json),
            let publication = readerPublication else { return false }
        let generation = userNavigationGeneration
        let target = await recovery.recover(json, selectedText: selectedText, in: publication)
        guard !isRetired, !Task.isCancelled, generation == userNavigationGeneration else { return true }
        if let target {
            await jump { await $0.navigate(to: target, animated: false) }
        } else {
            presentation.presentError(
                title: "Passage Not Found",
                message: "Enve couldn’t locate this passage in the current edition. The original is still saved."
            )
        }
        return true
    }

    func navigateTo(searchResult: EbookSearchResult) {
        if let locatorJSON = searchResult.locatorJSON,
            let adapter = readerEngineAdapter,
            adapter.kind == .foliate
        {
            Task {
                await jump { engine in
                    await engine.clearSearch()
                    return await engine.restore(locatorJSON: locatorJSON, animated: true)
                }
            }
        } else {
            if case .readyEPUB(let navigator) = state {
                let style = Decoration.Style.highlight(
                    tint: UIColor(Hearth.accent).withAlphaComponent(appearance.studio.highlightOpacity),
                    isActive: true
                )
                navigator.apply(
                    decorations: [Decoration(id: "search-current", locator: searchResult.locator, style: style)],
                    in: "reader-search"
                )
            }
            navigateTo(locator: searchResult.locator)
        }
    }

    func clearSearchDecoration() {
        if case .readyEPUB(let navigator) = state {
            navigator.apply(decorations: [], in: "reader-search")
        }
        if let adapter = readerEngineAdapter, adapter.kind == .foliate {
            Task {
                await adapter.clearSearch()
            }
        }
    }

    struct HeldPlace {
        let locator: String
        let progress: Double
    }

    var stripPlace: HeldPlace? {
        let locator: String?
        if case .readyPDF = state {
            locator = ReaderLocatorProgress.makePDFLocator(pageIndex: pdfController?.currentPageIndex() ?? progressStablePDFPageIndex)
        } else {
            locator = readerEngineAdapter?.currentLocatorJSON ?? lastKnownLocatorJSON
        }
        guard let locator else { return nil }
        return HeldPlace(locator: locator, progress: currentProgress ?? 0)
    }

    func restoreStripPlace(_ place: HeldPlace) async -> Bool {
        readingJump &+= 1
        switch state {
        case .readyPDF:
            guard let page = ReaderLocatorProgress.parsePDFLocator(place.locator) else { return false }
            pagedContent.requestPDFPage(page)
        case .readyEPUB, .readyFoliate:
            guard let adapter = readerEngineAdapter, await prepareUserEPUBNavigation() else { return false }
            clearPendingSelectionForNavigation()
            guard await adapter.restore(locatorJSON: place.locator, animated: false) else { return false }
        default:
            return false
        }
        dismissLinkReturn()
        return true
    }

    var stripReversed: Bool {
        guard readerEngineAdapter != nil else { return false }
        switch appearance.writingDirection {
        case .rtl: return true
        case .ltr: return false
        case .auto: return publicationSession.publication?.metadata.readingProgression == .rtl
        }
    }

    func isVisibleReadingMark(_ mark: Bookmark) -> Bool {
        guard let range = visiblePageRange, totalPages > 0 else { return false }
        let page = tocIndex.pageNumber(forProgression: mark.position)
            ?? max(1, min(totalPages, Int(round(mark.position * Double(totalPages)))))
        return range.contains(page)
    }

    func passageResource(href: String) async -> Data? {
        guard let publication = publicationSession.publication,
              let link = publication.readingOrder.first(where: {
                  ReaderTOCIndex.normalizedResourcePath($0.href) == ReaderTOCIndex.normalizedResourcePath(href)
              }),
              let resource = publication.get(link) else { return nil }
        return try? await resource.read().get()
    }

    func previewChapter(at progress: Double) -> String? {
        tocIndex.progressions.last { $0.progression <= progress + 0.000001 }?.entry.displayTitle
    }

    func seek(toProgress progress: Double) async {
        readingJump &+= 1
        await speedTracker.pause()
        switch state {
        case .readyEPUB, .readyFoliate:
            await jump { adapter in
                clearPendingSelectionForNavigation()
                let origin = stripPlace
                let chapter = currentSectionTitle
                let moved = await adapter.navigate(toFraction: min(max(progress, 0), 1), animated: false)
                if moved, let origin, let landing = stripPlace {
                    journey.beginScrub(from: .init(locator: origin.locator, progress: origin.progress, chapter: chapter))
                    journey.endScrub(at: .init(locator: landing.locator, progress: progress, chapter: currentSectionTitle))
                }
                return moved
            }
        case .readyPDF:
            guard totalPages > 0 else { return }
            let page = Int((min(max(progress, 0), 1) * Double(totalPages - 1)).rounded())
            if let origin = stripPlace {
                journey.beginScrub(from: .init(locator: origin.locator, progress: origin.progress, chapter: currentSectionTitle))
                journey.endScrub(at: .init(locator: ReaderLocatorProgress.makePDFLocator(pageIndex: page), progress: progress, chapter: nil))
            }
            pagedContent.requestPDFPage(page)
        default:
            return
        }
    }

    func positionSummaryText(atProgress progress: Double) -> String {
        let bounded = min(max(progress, 0), 1)
        var parts: [String] = []
        if totalPages > 0 {
            let page: Int
            if case .readyPDF = state {
                page = Int((bounded * Double(totalPages - 1)).rounded()) + 1
            } else {
                page = tocIndex.pageNumber(forProgression: bounded)
                    ?? max(1, min(totalPages, Int(round(bounded * Double(totalPages)))))
            }
            if let label = tocIndex.pageLabel(atPage: page) {
                let lastPage = tocIndex.lastPageLabel ?? String(totalPages)
                parts.append("Page \(label) of \(lastPage)")
            } else {
                parts.append("Page \(page) of \(totalPages)")
            }
        }
        parts.append("\(Int(bounded * 100))%")
        return parts.joined(separator: " · ")
    }

    private func openComicArchive(at fileURL: URL) async throws {
        try await pagedContent.openComicArchive(at: fileURL, initialSelection: pendingInitialChapterSelection)
        pendingInitialChapterSelection = nil
    }

    private func openPDF(at fileURL: URL) async throws {
        try await pagedContent.openPDF(at: fileURL, initialSelection: pendingInitialChapterSelection)
        pendingInitialChapterSelection = nil
    }

    private func openImageFolder(at folderURL: URL) async throws {
        try await pagedContent.openImageFolder(at: folderURL, initialSelection: pendingInitialChapterSelection)
        pendingInitialChapterSelection = nil
    }

    func pageForward() async {
        switch state {
        case .readyEPUB, .readyFoliate:
            guard await prepareUserEPUBNavigation() else { return }
            clearPendingSelectionForNavigation()
            await turnEPUBPage(forward: true)
        case .readyPDF:
            clearPendingSelectionForNavigation()
            await turnPDFPage(forward: true)
        case .readyComic:
            clearPendingSelectionForNavigation()
            pagedContent.stepComicPage(by: 1)
        default:
            return
        }
    }

    func pageBackward() async {
        switch state {
        case .readyEPUB, .readyFoliate:
            guard await prepareUserEPUBNavigation() else { return }
            clearPendingSelectionForNavigation()
            await turnEPUBPage(forward: false)
        case .readyPDF:
            clearPendingSelectionForNavigation()
            await turnPDFPage(forward: false)
        case .readyComic:
            clearPendingSelectionForNavigation()
            pagedContent.stepComicPage(by: -1)
        default:
            return
        }
    }

    private func turnEPUBPage(forward: Bool) async {
        await liveCurl.retire()
        guard let adapter = readerEngineAdapter else { return }
        let operation: (Bool) async -> Bool = { animated in
            if forward { return await adapter.pageForward(animated: animated) }
            return await adapter.pageBackward(animated: animated)
        }
        if appearance.pageTurnAnimation.usesCurl(scrolling: !isFixedLayoutBook && appearance.scrollEnabled, reduceMotion: quietPageTurns) {
            let view = adapter.viewController.viewIfLoaded
            _ = await pageTurnAnimator.turn(
                in: view, forward: forward, isRightToLeft: stripReversed,
                spine: wantsSpread ? (view?.bounds.width ?? 0) / 2 : 0,
                paper: effectiveAppearance.shellBackgroundColor, operation: operation
            )
        } else {
            _ = await operation(!quietPageTurns)
        }
    }

    func configureInteractivePDFTurns(_ controller: PDFReaderController, enabled: Bool) {
        controller.pageTurnAnimator = pageTurnAnimator
        controller.onTurn = { [weak self] forward in
            guard let self else { return }
            clearPendingSelectionForNavigation()
            pagedContent.stepPDFPage(by: forward ? 1 : -1)
        }
        controller.isInteractiveCurlEnabled = enabled
        controller.locksReferenceZoom = appearance.flatReferenceMode
    }

    private func turnPDFPage(forward: Bool) async {
        pdfController?.retireInteractiveTurn()
        if appearance.pageTurnAnimation.usesCurl(scrolling: appearance.pdfScrollEnabled, reduceMotion: quietPageTurns) {
            let paper = pdfController?.curlPaper
            _ = await pageTurnAnimator.turn(
                in: pdfController?.viewIfLoaded, forward: forward,
                isRightToLeft: pdfController?.isRightToLeft ?? false,
                spine: pdfController?.currentCurlSpine ?? 0, paper: paper?.color ?? .white, paperRect: paper?.rect
            ) { [self] _ in
                let previous = pdfController?.currentPageIndex()
                pagedContent.stepPDFPage(by: forward ? 1 : -1)
                return pdfController?.currentPageIndex() != previous
            }
        } else {
            pagedContent.stepPDFPage(by: forward ? 1 : -1)
        }
    }

    private func clearPendingSelectionForNavigation(navigator: EPUBNavigatorViewController? = nil) {
        guard pendingSelection != nil else { return }
        if let navigator {
            navigator.clearSelection()
        } else {
            readerEngineAdapter?.clearSelection()
        }
        pendingSelection = nil
    }

    private func markUserEPUBNavigation(afterRenderedMove: Bool = false, interactingAt location: Locator? = nil) {
        resume.userDidNavigate(interactingAt: location)
        pendingSpread = nil
        pendingSingleTapTask?.cancel()
        readerLayoutTask?.cancel()
        reflowCover.uncover()
        readerLayoutGeneration += 1
        readerLayoutInProgress = false
        userNavigationGeneration += 1
        if ttsService.isPlaying || ttsService.isPaused {
            isTTSFollowSuspendedByUser = true
            cancelTTSFollow()
        }
        progress.noteUserNavigation(afterRenderedMove: afterRenderedMove)
        readAloud.clearVisibleClipCache()
    }

    private func prepareUserEPUBNavigation() async -> Bool {
        let pendingLayout = readerLayoutTask
        markUserEPUBNavigation()
        linkedReadAlong.userDidNavigate()
        let generation = userNavigationGeneration
        await pendingLayout?.value
        return !Task.isCancelled && !isRetired && userNavigationGeneration == generation
    }

    func navigateTo(link: ReadiumShared.Link) async {
        await speedTracker.pause()
        await jump { await $0.navigate(toHref: link.href, animated: false) }
    }

    func navigateToTOCEntry(_ entry: ClassicTOCEntry) async {
        readingJump &+= 1
        await speedTracker.pause()
        switch state {
        case .readyEPUB, .readyFoliate:
            await jump { adapter in
                if let link = entry.link, let locator = await publicationSession.publication?.locate(link) {
                    return await adapter.navigate(to: locator, animated: false)
                }
                return await adapter.navigate(toHref: entry.href, animated: false)
            }
        default:
            break
        }
    }

    func seekToBookmark(_ bookmark: Bookmark) async {
        readingJump &+= 1
        await speedTracker.pause()
        switch state {
        case .readyEPUB, .readyFoliate:
            guard let locatorJSON = bookmark.locator else { return }
            if await recoverMarkIfNeeded(locatorJSON) { return }
            await jump { await $0.restore(locatorJSON: locatorJSON, animated: false) }
        case .readyPDF:
            pagedContent.seekPDFToBookmark(bookmark)
        case .readyComic:
            pagedContent.seekComicToBookmark(bookmark)
        default:
            return
        }
    }

    func startAutoSaveTimer() {
        progress.startAutoSaveTimer()
    }

    func stopAutoSaveTimer() {
        unreadChapterTask?.cancel()
        visibleStoryChapter = nil
        progress.stopAutoSaveTimer()
    }

    func saveProgressResolvingVisibleOverlay() async {
        await progress.saveProgressResolvingVisibleOverlay()
    }

    func saveProgress() {
        progress.saveProgress()
    }

    func flushProgressToServer(reason: String = "close") {
        progress.flushProgressToServer(reason: reason)
    }

    var bookmarkSummaryText: String {
        if let pageSummaryText {
            return pageSummaryText
        }
        return percentSummaryText
    }

    var annotationSummaryText: String {
        [sectionLabelText, bookmarkSummaryText].joined(separator: " • ")
    }

    var sectionLabelText: String {
        if let currentSectionTitle, !currentSectionTitle.isEmpty {
            return currentSectionTitle
        }
        return "Reading"
    }

    private func currentArtifactLocation() -> ReaderArtifactLocation? {
        if let readAloudLocation = readAloud.currentArtifactLocation(
            chapterTitle: currentSectionTitle?.isEmpty == false ? currentSectionTitle : nil
        ) {
            return readAloudLocation
        }
        switch state {
        case .readyEPUB(let nav):
            guard let currentLocation = nav.currentLocation else { return nil }
            let locatorJSON = try? currentLocation.jsonString()
            return ReaderArtifactLocation(
                position: currentLocation.locations.totalProgression ?? currentLocation.locations.progression ?? currentProgress ?? 0,
                locator: EpubLocationBridge.markingSourceEngine(
                    .readium,
                    in: locatorJSON
                ) ?? locatorJSON,
                chapterTitle: currentSectionTitle?.isEmpty == false ? currentSectionTitle : nil
            )
        case .readyFoliate:
            guard let locatorJSON = readerEngineAdapter?.currentLocatorJSON,
                let locator = try? Locator(jsonString: locatorJSON)
            else {
                return nil
            }
            return ReaderArtifactLocation(
                position: locator.locations.totalProgression
                    ?? locator.locations.progression
                    ?? currentProgress
                    ?? 0,
                locator: EpubLocationBridge.markingSourceEngine(
                    .foliate,
                    in: locatorJSON
                ) ?? locatorJSON,
                chapterTitle: currentSectionTitle?.isEmpty == false ? currentSectionTitle : nil
            )
        case .readyPDF:
            return pagedContent.pdfArtifactLocation(
                chapterTitle: currentSectionTitle?.isEmpty == false ? currentSectionTitle : nil
            )
        case .readyComic:
            return pagedContent.comicArtifactLocation(
                chapterTitle: currentSectionTitle?.isEmpty == false ? currentSectionTitle : nil
            )
        default:
            return nil
        }
    }

    func seekToAnnotation(_ annotation: ReaderAnnotation) async {
        readingJump &+= 1
        await speedTracker.pause()
        switch state {
        case .readyEPUB, .readyFoliate:
            break
        default:
            return
        }
        guard let adapter = readerEngineAdapter else { return }
        if await recoverMarkIfNeeded(annotation.locator, selectedText: annotation.text) { return }

        guard await prepareUserEPUBNavigation() else { return }
        if let locator = annotation.locator,
            await adapter.restore(locatorJSON: locator, animated: false)
        {
            return
        }

        let query = annotation.text.trimmingCharacters(in: .whitespacesAndNewlines)
        if ReaderInitialLocationPolicy.isSnippetSearchable(query) {
            let preferredHref = annotation.locator
                .flatMap { try? Locator(jsonString: $0) }?
                .href.string
            let results = await adapter.search(query: query)
            let result = results.first(where: { preferredHref != nil && $0.locator.href.string == preferredHref })
                ?? results.first
            if let result, await adapter.navigate(to: result.locator, animated: false) {
                return
            }
        }

        _ = await adapter.navigate(toFraction: min(max(annotation.position, 0), 1), animated: false)
    }

    func applyTTSDecoration(_ locator: Locator?, force: Bool = false) {
        if locator == nil {
            isTTSFollowSuspendedByUser = false
            cancelTTSFollow()
        }
        let focus = ReaderNarrationFocus(appearance)
        let target = focus.highlights ? locator.map { focus.speechLocator($0, paragraph: ttsService.narrationAnchor) } : nil
        let key = target.flatMap { try? $0.jsonString() }
        guard force || key != appliedTTSDecorationLocatorJSON else { return }
        appliedTTSDecorationLocatorJSON = key
        if case .readyFoliate(let adapter) = state {
            Task { await adapter.applyTTSDecoration(locatorJSON: key) }
            return
        }
        guard case .readyEPUB(let navigator) = state else { return }
        let decorations = target.map { [Decoration(id: "tts-current", locator: $0, style: focus.decoration)] } ?? []
        navigator.apply(decorations: decorations, in: "tts-highlight")
    }

    private func cancelTTSFollow() {
        pendingTTSNavigationLocator = nil
        followedTTSLocatorJSON = nil
        ttsNavigationTask?.cancel()
        ttsNavigationTask = nil
    }

    func followTTSLocator(_ locator: Locator) {
        guard state.isReady, appearance.readAloudFollowEnabled, !isTTSFollowSuspendedByUser, pendingSelection == nil else { return }
        guard let locatorJSON = try? locator.jsonString(),
            locatorJSON != followedTTSLocatorJSON
        else { return }
        followedTTSLocatorJSON = locatorJSON
        pendingTTSNavigationLocator = locator
        guard ttsNavigationTask == nil else { return }

        ttsNavigationTask = Task { @MainActor [weak self] in
            guard let self else { return }
            defer { if !Task.isCancelled { ttsNavigationTask = nil } }

            while !Task.isCancelled, pendingSelection == nil, appearance.readAloudFollowEnabled,
                let locator = pendingTTSNavigationLocator {
                pendingTTSNavigationLocator = nil
                guard let adapter = readerEngineAdapter else { return }
                let focus = ReaderNarrationFocus(appearance)
                let sentence = focus.unit == .sentenceOnly ? focus.speechLocator(locator, paragraph: ttsService.narrationAnchor) : nil
                if appearance.scrollEnabled, case .readyEPUB(let navigator) = state,
                    navigator.currentLocation?.href.isEquivalentTo(locator.href) == true,
                    let viewport = await ReaderNarrationViewport.measure(speech: locator, sentence: sentence, in: navigator)
                {
                    guard !Task.isCancelled, pendingSelection == nil, appearance.readAloudFollowEnabled else { return }
                    let delta = viewport.scrollDelta(byParagraph: appearance.readAloudGranularityMode == .paragraph)
                    if delta != 0 {
                        _ = await navigator.evaluateJavaScript("window.scrollBy({ top: \(delta), behavior: 'auto' })")
                    }
                    continue
                }
                guard !Task.isCancelled, let locatorJSON = try? locator.jsonString() else { continue }
                await adapter.followTTS(locatorJSON: locatorJSON)
            }
        }
    }

    private func applyAnnotationDecorations() {
        markDecorationTask?.cancel()
        guard annotationController.markRecovery != nil, let publication = readerPublication else {
            renderAnnotationDecorations()
            return
        }
        markDecorationTask = Task { [weak self, annotationController] in
            await annotationController.recoverMarks(in: publication)
            guard !Task.isCancelled else { return }
            self?.renderAnnotationDecorations()
        }
    }

    private func renderAnnotationDecorations() {
        if case .readyFoliate = state {
            Task { [weak self] in
                guard let self else { return }
                await readerEngineAdapter?.updateAnnotations(annotationController.foliateAnnotations)
            }
            return
        }
        guard case .readyEPUB(let navigator) = state else { return }
        annotationController.highlightOpacity = appearance.studio.highlightOpacity
        let decorations = annotationController.readiumDecorations
        navigator.apply(decorations: decorations.annotations, in: ReaderAnnotationController.annotationDecorationGroup)
        navigator.apply(decorations: decorations.noteIndicators, in: ReaderAnnotationController.noteIndicatorDecorationGroup)
    }

    private func effectiveReflowablePreferences(_ appearance: ClassicReaderAppearance) -> EPUBPreferences {
        spreadAdjusted(appearance).readiumPreferences
    }

    private(set) var spreadRequested = false

    func setSpreadRequested(_ requested: Bool) {
        guard spreadRequested != requested else { return }
        spreadRequested = requested
        AppLogger.library.info("[Spread] requested=\(requested) state=\(self.state.isReady ? "ready" : "loading")")
        reapplyReflowableLayout(onLayoutSettled: {})
    }

    private func spreadAdjusted(_ appearance: ClassicReaderAppearance) -> ClassicReaderAppearance {
        guard !appearance.scrollEnabled else { return appearance }
        var adjusted = appearance
        if let columns = companion.columnOverride {
            adjusted.columnMode = columns == .two ? .two : .one
        } else if appearance.columnMode == .auto {
            adjusted.columnMode = spreadRequested ? .two : .one
        }
        return adjusted
    }

    private func makeConfig(from appearance: ClassicReaderAppearance) -> EPUBNavigatorViewController.Configuration {
        return EPUBNavigatorViewController.Configuration(
            preferences: isFixedLayoutBook
                ? appearance.readiumPreferencesForFixedLayout
                : effectiveReflowablePreferences(appearance),
            editingActions: EditingAction.defaultActions,
            disablePageTurnsWhileScrolling: true,
            contentInset: [
                .compact: (top: 0, bottom: 0),
                .regular: (top: 0, bottom: 0),
            ],
            decorationTemplates: annotationController.decorationTemplates,
            fontFamilyDeclarations: ReaderFontLibrary.shared.readiumDeclarations
        )
    }

    private func applyAppearance(_ value: ClassicReaderAppearance) {
        if case .readyFoliate(let adapter) = state {
            lastAppliedScrollEnabled = value.scrollEnabled
            let adjusted = spreadAdjusted(value)
            let layout = ReaderLayoutState(adjusted, preferences: adjusted.readiumPreferences)
            let reflows = lastLayout != nil && lastLayout != layout
            lastLayout = layout
            if reflows {
                readerLayoutGeneration += 1
                readerLayoutTask?.cancel()
                reflowCover.cover(adapter.view, showPage: !readerLayoutInProgress) { [weak self] in
                    self?.readerLayoutInProgress = false
                }
                readerLayoutInProgress = true
                readerLayoutTask = Task { [weak self] in
                    await adapter.applyAppearance(adjusted)
                    try? await Task.sleep(for: .milliseconds(180))
                    guard !Task.isCancelled, let self else { return }
                    readerLayoutInProgress = false
                    reflowCover.uncover()
                }
            } else {
                Task { await adapter.applyAppearance(adjusted) }
            }
        } else if case .readyEPUB(let nav) = state {
            let preferences = isFixedLayoutBook ? value.readiumPreferencesForFixedLayout : effectiveReflowablePreferences(value)
            let layout = ReaderLayoutState(value, preferences: preferences)
            if lastLayout != layout {
                applyLayout(layout, in: nav)
            } else if annotationController.highlightOpacity != value.studio.highlightOpacity {
                applyAnnotationDecorations()
            }
        }

        pdfController?.locksReferenceZoom = value.flatReferenceMode
        pagedContent.applyAppearance(value)

        readAloud.applySyncOffset(value.readAloudSyncOffset)

        let focus = ReaderNarrationFocus(value)
        (readerEngineAdapter as? ReadiumReaderEngineAdapter)?.narrationFocus = focus
        if focus != lastNarrationFocus {
            linkedReadAlong.updateFocus(focus)
            let previous = lastNarrationFocus
            lastNarrationFocus = focus
            readAloud.refreshPresentation()
            if let spoken = ttsService.highlightLocator {
                applyTTSDecoration(spoken, force: true)
            }
            if !focus.follows {
                cancelTTSFollow()
            } else if previous?.follows == false || previous?.unit != focus.unit {
                if previous?.follows == false { isTTSFollowSuspendedByUser = false }
                cancelTTSFollow()
                if let locator = ttsService.followLocator { followTTSLocator(locator) }
            }
        }
    }

    private var preservesStorytellerPosition: Bool {
        book.isStorytellerReadAloud && !readAloud.isActive && !ttsService.isPlaying && !ttsService.isPaused
            && !linkedReadAlong.isMovingPage
    }

    private func applyLayout(_ layout: ReaderLayoutState, in nav: EPUBNavigatorViewController) {
        let preservePosition = !isFixedLayoutBook && !readAloud.isActive &&
            (!book.hasEPUB3MediaOverlay || (lastLayout != nil && preservesStorytellerPosition))
        let showPreviousPage = lastLayout != nil && !readerLayoutInProgress
        pendingSpread = nil
        lastLayout = layout
        lastAppliedScrollEnabled = appearance.scrollEnabled
        let fallbackAnchor = locatorProgress.lastKnownLocatorJSON.flatMap { try? Locator(jsonString: $0) }
            ?? locatorProgress.lastKnownLocator ?? nav.currentLocation
        let anchor = preservePosition ? resume.layoutAnchor(current: nav.currentLocation) ?? fallbackAnchor : fallbackAnchor
        if preservePosition {
            readerLayoutTask?.cancel()
            readerLayoutGeneration += 1
            readerLayoutInProgress = true
            locatorProgress.invalidateMeasurement()
        }

        if preservePosition {
            reflowCover.cover(nav.view, showPage: showPreviousPage, untilRestored: preservesStorytellerPosition) { [weak self, weak nav] in
                guard let self, let nav, !isRetired, readerLayoutInProgress else { return }
                readerLayoutTask?.cancel()
                readerLayoutTask = nil
                readerLayoutGeneration += 1
                readerLayoutInProgress = false
                guard let fallbackAnchor else { return }
                let generation = userNavigationGeneration
                Task { [weak self] in
                    guard let self, !isRetired, userNavigationGeneration == generation else { return }
                    _ = await nav.go(to: fallbackAnchor, options: .init(animated: false))
                }
            }
        }
        nav.submitPreferences(layout.preferences)

        if preservePosition {
            let generation = readerLayoutGeneration
            readerLayoutTask = Task { [weak self] in
                guard let self else { return }
                defer {
                    if readerLayoutGeneration == generation {
                        readerLayoutInProgress = false
                        reflowCover.uncover()
                    }
                }
                await speedTracker.pause()
                try? await Task.sleep(for: .milliseconds(250))
                guard !Task.isCancelled, readerLayoutGeneration == generation else { return }
                _ = await nav.evaluateJavaScript(ReaderWideContentScript.remeasure)
                guard !book.hasEPUB3MediaOverlay || preservesStorytellerPosition else { return }
                if let anchor { await resume.restore(anchor, fallback: fallbackAnchor, in: nav) }
                try? await Task.sleep(for: .milliseconds(150))
            }
        }

        let safeAreaCSS = """
            (function(){
                if (!document.getElementById('enveeSafeAreaFix')) {
                    var style = document.createElement('style');
                    style.id = 'enveeSafeAreaFix';
                    style.textContent = 'html { padding-top: 8px; } body { padding-top: 0; }';
                    document.head.appendChild(style);
                }
            })();
            """
        Task { _ = await nav.evaluateJavaScript(safeAreaCSS) }

        injectCustomFontCSS(into: nav)
        injectReadingEffects(into: nav)
        injectSpreadCSS(into: nav)

        DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { [weak self] in
            self?.applyAnnotationDecorations()
        }
    }

    // Override ReadiumCSS’s 60em cutoff only on a canvas that requested a spread.
    private var wantsSpread: Bool {
        spreadRequested && appearance.columnMode != .one && !appearance.scrollEnabled && !isFixedLayoutBook
    }

    private func injectSpreadCSS(into nav: EPUBNavigatorViewController) {
        let script = """
            (function(){
                var existing = document.getElementById('enveSpreadColumns');
                if (\(wantsSpread)) {
                    if (existing) { return; }
                    var style = document.createElement('style');
                    style.id = 'enveSpreadColumns';
                    style.textContent = ':root[style*="--USER__colCount: 2"], :root[style*="--USER__colCount:2"] { --RS__colWidth: auto; --RS__colCount: 2; --RS__maxLineLength: 39.99rem; }';
                    document.head.appendChild(style);
                } else if (existing) {
                    existing.remove();
                }
            })();
            \(ReaderSpreadScript.chapterStarts(enabled: wantsSpread && appearance.startChaptersOnSpread))
            """
        ReaderSpreadScript.evaluate(script, in: nav)
    }

    private func injectCustomFontCSS(into nav: EPUBNavigatorViewController) {
        guard appearance.usesCustomFont,
            let fontFamilyName = appearance.customFontFamilyName,
            !fontFamilyName.isEmpty,
            let family = ReaderFontLibrary.shared.fontFamily(named: fontFamilyName)
        else {
            cachedCustomFontJS = nil
            return
        }

        let js: String
        if let cached = cachedCustomFontJS, cached.familyName == fontFamilyName {
            js = cached.js
        } else {
            let safeId =
                "enve-custom-font-"
                + fontFamilyName
                .components(separatedBy: CharacterSet.alphanumerics.inverted)
                .joined(separator: "-")

            let missingFiles = family.files.filter { !FileManager.default.fileExists(atPath: $0.filePath) }
            if !missingFiles.isEmpty {
                AppLogger.library.warning(
                    "[CustomFont] \(missingFiles.count) font file(s) missing for '\(fontFamilyName)', attempting reinstall..."
                )
                Task {
                    let success = await ReaderFontLibrary.shared.reinstallIfNeeded(fontFamilyName)
                    if success {
                        AppLogger.library.info("[CustomFont] Reinstalled '\(fontFamilyName)', re-injecting...")
                        self.cachedCustomFontJS = nil
                        self.injectCustomFontCSS(into: nav)
                    } else {
                        AppLogger.library.error("[CustomFont] Failed to reinstall '\(fontFamilyName)'")
                    }
                }
                return
            }

            let fontFaceRules = family.files.compactMap { file -> String? in
                guard let data = try? Data(contentsOf: URL(fileURLWithPath: file.filePath)) else {
                    AppLogger.library.error(
                        "[CustomFont] Failed to read \(DiagnosticLogSanitizer.fileDescriptor(for: URL(fileURLWithPath: file.filePath)))"
                    )
                    return nil
                }
                let ext = URL(fileURLWithPath: file.filePath).pathExtension.lowercased()
                let mimeType = ext == "otf" ? "font/otf" : "font/ttf"
                let formatHint = ext == "otf" ? "opentype" : "truetype"
                let base64 = data.base64EncodedString()
                let style = file.style == .italic ? "italic" : "normal"
                let escapedName = fontFamilyName.replacingOccurrences(of: "'", with: "\\'")
                let weightRange: String
                switch file.weightKind {
                case .standardNormal: weightRange = "400"
                case .standardBold: weightRange = "700"
                case .variable(let r): weightRange = "\(r.lowerBound) \(r.upperBound)"
                }
                return
                    "@font-face { font-family: '\(escapedName)'; src: url('data:\(mimeType);base64,\(base64)') format('\(formatHint)'); font-style: \(style); font-weight: \(weightRange); font-display: block; }"
            }.joined(separator: "\n")
            guard !fontFaceRules.isEmpty else {
                AppLogger.library.error("[CustomFont] No valid font faces generated for '\(fontFamilyName)'")
                return
            }
            let escapedId = safeId.replacingOccurrences(of: "'", with: "\\'")
            let escapedCSS =
                fontFaceRules
                .replacingOccurrences(of: "\\", with: "\\\\")
                .replacingOccurrences(of: "`", with: "\\`")
            js = """
                (function(){
                    if (!document.getElementById('\(escapedId)')) {
                        var s = document.createElement('style');
                        s.id = '\(escapedId)';
                        s.textContent = `\(escapedCSS)`;
                        document.head.appendChild(s);
                    }
                })();
                """
            cachedCustomFontJS = (familyName: fontFamilyName, js: js)
        }

        Task {
            let result = await nav.evaluateJavaScript(js)
            if case .failure(let err) = result {
                AppLogger.library.error("[CustomFont] JS inject failed: \(err)")
            } else {
                AppLogger.library.info("[CustomFont] Injected @font-face for '\(fontFamilyName)'")
            }
        }
    }

    func navigator(_ navigator: EPUBNavigatorViewController, setupUserScripts userContentController: WKUserContentController) {
        // The initial layout can run before Readium has a visible chapter to evaluate scripts in.
        func install(_ script: String) {
            userContentController.addUserScript(WKUserScript(
                source: script, injectionTime: .atDocumentEnd, forMainFrameOnly: true
            ))
        }

        let look = effectiveAppearance
        if look.bionicReading {
            install(ReaderBionicScript.makeScript(enabled: true))
        }
        guard !isFixedLayoutBook else { return }
        if ReaderReadingFocusScript.needsScript(look) {
            install(ReaderReadingFocusScript.makeScript(for: look))
        }
        if look.minimumFontSize > 0 {
            Task { [weak self, weak navigator] in
                guard let self, let view = navigator?.viewIfLoaded else { return }
                ReaderReadingFocusScript.applyMinimumFontSize(effectiveAppearance.minimumFontSize, under: view)
            }
        }
    }

    private func injectReadingEffects(into nav: EPUBNavigatorViewController) {
        let look = effectiveAppearance
        var script = ReaderBionicScript.makeScript(enabled: look.bionicReading)
        if !isFixedLayoutBook {
            ReaderReadingFocusScript.applyMinimumFontSize(look.minimumFontSize, under: nav.view)
            // A preloaded chapter can still have dialogue ranges from before the settings changed.
            script += "\n" + ReaderReadingFocusScript.makeScript(for: look)
        }
        Task { _ = await nav.evaluateJavaScript(script) }
    }

    private func injectWideContentFit(into nav: EPUBNavigatorViewController, anchor: Locator?) {
        guard !isFixedLayoutBook, !readAloud.isActive, !book.hasEPUB3MediaOverlay,
            !ttsService.isPlaying, !readerLayoutInProgress else { return }
        let navigationGeneration = userNavigationGeneration
        readerLayoutGeneration += 1
        let generation = readerLayoutGeneration
        readerLayoutInProgress = true
        locatorProgress.invalidateMeasurement()
        readerLayoutTask = Task { [weak self] in
            guard let self else { return }
            defer {
                if readerLayoutGeneration == generation {
                        readerLayoutInProgress = false
                        reflowCover.uncover()
                    }
            }
            await speedTracker.pause()
            let result = ReaderWideContentScript.parse(
                try? await nav.evaluateJavaScript(ReaderWideContentScript.source).get()
            )
            guard result == .changed, !Task.isCancelled,
                userNavigationGeneration == navigationGeneration,
                let anchor = anchor ?? nav.currentLocation,
                nav.currentLocation?.href == anchor.href,
                !readAloud.isActive, !ttsService.isPlaying
            else { return }
            _ = await nav.go(to: anchor, options: .init(animated: false))
            try? await Task.sleep(for: .milliseconds(150))
        }
    }

    func cleanupOverlayPlayer() {
        publicationSession.cleanup()
        ttsStartTask?.cancel()
        ttsStartTask = nil
        ttsRetargetTask?.cancel()
        ttsRetargetTask = nil
        ttsNavigationTask?.cancel()
        ttsNavigationTask = nil
        pendingTTSNavigationLocator = nil
        progress.cleanup()
        epubBridgeSession?.close()
        epubBridgeSession = nil
        epubBridgeIdentity = nil
        liveCurl.detach()
        readerEngineAdapter?.tearDown()
        readerEngineAdapter = nil
        readAloud.cleanup()
        presentedIllustration = nil
        pinchResizePreviewClearTask?.cancel()
        pinchResizePreviewClearTask = nil
        pinchResizePreview = nil
        pinchResizeStartFontSize = nil
    }

    func toggleReadAloud() {
        if !isReadAloudMode { linkedReadAlong.yieldNarration() }
        readAloud.toggle()
    }

    /// Starting only turns following on; stopping pauses the linked audiobook too, like Stop in Read Aloud and TTS.
    func toggleLinkedReadAlong() {
        if linkedReadAlong.isFollowRequested {
            stopListenAlong()
        } else {
            linkedReadAlong.startFollowing()
        }
    }

    func resumeLinkedReadAlong() {
        if !appearance.readAloudFollowEnabled { appearance.readAloudFollowEnabled = true }
        linkedReadAlong.resumeFollowing()
    }

    var linkedReadAlongRemedy: ReaderLinkedReadAlongController.Remedy? { linkedReadAlong.remedy }

    @discardableResult
    func saveReaderPreset(named name: String, appearance includesAppearance: Bool, narration includesNarration: Bool) -> ReaderPreset? {
        presetStore.save(
            name: name,
            appearance: includesAppearance ? appearance : nil,
            narration: includesNarration ? ttsService.narrationSettings : nil
        )
    }

    @discardableResult
    func applyReaderPreset(_ preset: ReaderPreset) -> Bool {
        if let saved = preset.appearance, saved != appearance { appearance = saved }
        guard let narration = preset.narration else { return true }
        return ttsService.applyNarrationSettings(narration)
    }

    func resumeLinkedAudiobook() {
        Task { await linkedReadAlong.resumeLinkedAudiobook() }
    }

    func stopListenAlong() {
        Task { await linkedReadAlong.stopListenAlong() }
    }

    func toggleLinkedNarrationPlayback() {
        Task { await linkedReadAlong.toggleNarrationPlayback() }
    }

    func skipLinkedNarration(by seconds: TimeInterval) {
        Task { await linkedReadAlong.skipNarration(by: seconds) }
    }

    func seekLinkedNarration(to time: TimeInterval) {
        Task { await linkedReadAlong.seekNarration(to: time) }
    }

    func setLinkedNarrationRate(_ rate: Double) {
        Task { await linkedReadAlong.setNarrationRate(rate) }
    }

    /// Pauses or resumes the linked audiobook in place, or starts it at the reading position.
    func toggleLinkedListening(audiobook: Book) {
        let playback = profileSession.playback.composition.controller
        if playback.currentBook?.stableId != audiobook.stableId || !playback.snapshot.isLoaded { saveProgress() }
        let locatorJSON = lastKnownLocatorJSON
        let chapterIndex = currentChapterIndex
        Task { await linkedReadAlong.toggleListening(audiobook: audiobook, readingLocatorJSON: locatorJSON, chapterIndex: chapterIndex) }
    }

    func retryLinkedReadAlong() {
        linkedReadAlong.retryPreparation()
    }

    var linkedReadAlongNeedsAudiobookDownload: Bool { linkedReadAlong.needsAudiobookDownload }

    func downloadLinkedAudiobook() {
        linkedReadAlong.downloadLinkedAudiobook()
    }

    func listenFromHere(at point: CGPoint? = nil, spoken: Locator? = nil, preview: Bool = false) async -> ReaderLinkedReadAlongController.ListenResult {
        await linkedReadAlong.listenFromHere(at: point, spoken: spoken, preview: preview)
    }

    private var handoffTask: Task<Void, Never>?

    func highlightHandoff(_ locator: Locator) {
        handoffTask?.cancel()
        if case .readyFoliate(let adapter) = state {
            handoffTask = Task { await adapter.highlightHandoff(locator) }
            return
        }
        guard case .readyEPUB(let navigator) = state else { return }
        let style = Decoration.Style.highlight(tint: UIColor(Hearth.accent).withAlphaComponent(0.32), isActive: true)
        navigator.apply(decorations: [Decoration(id: "handoff", locator: locator, style: style)], in: "reader-handoff")
        handoffTask = Task { [weak navigator] in
            try? await Task.sleep(for: .seconds(2))
            if !Task.isCancelled { navigator?.apply(decorations: [], in: "reader-handoff") }
        }
    }

    /// Reader dismissal: a Listen from here still in flight must never seek or start playback afterwards.
    @discardableResult
    func endLinkedReadAlong() -> Bool {
        preservesListeningPositionOnClose = progressPreservesListeningPosition
        linkedReadAlong.retire()
        return preservesListeningPositionOnClose
    }

    func syncAudioToVisiblePage() {
        readAloud.syncAudioToVisiblePage()
    }

    func handleReadAloudTap(at point: CGPoint, in navigator: EPUBNavigatorViewController) {
        readAloud.handleTap(at: point, in: navigator)
    }

    func toggleReadAloudPlayback() {
        if overlayPlayer?.isPlaying == false { linkedReadAlong.yieldNarration() }
        readAloud.togglePlayback()
    }

    func previousReadAloudSegment() {
        readAloud.previousSegment()
    }

    func nextReadAloudSegment() {
        readAloud.nextSegment()
    }

    func skipReadAloudBackward(seconds: TimeInterval = 15) {
        readAloud.skipBackward(seconds: seconds)
    }

    func skipReadAloudForward(seconds: TimeInterval = 30) {
        readAloud.skipForward(seconds: seconds)
    }

    func seekReadAloud(toTime time: TimeInterval) {
        readAloud.seek(toTime: time)
    }

    func setReadAloudSpeed(_ speed: Double) {
        readAloud.setSpeed(speed)
    }

    func toggleReadAloudHighlighting() {
        appearance.readAloudHighlightEnabled.toggle()
    }

    func toggleReadAloudSkipSkippables() {
        readAloud.toggleSkipSkippables()
    }

    func addReadAloudBookmark(title: String? = nil, note: String? = nil) {
        readAloud.syncPositionForUserAction()
        annotationController.addBookmark(title: title, note: note)
    }

    private func refreshSectionTitle(using locator: Locator) {
        let fallbackTitle = tocIndex.fallbackSectionTitle(from: locator)
        let tocEntry = tocIndex.entry(for: locator)
        updateSessionSnapshot {
            $0.tocEntryId = tocEntry?.id
            if let fallbackTitle {
                $0.sectionTitle = fallbackTitle
            }
        }

        let lookupKey = "\(ReaderTOCIndex.normalizedResourcePath(locator.href.string))|\(tocEntry?.id ?? "")"
        sectionTitleResolver.scheduleLookup(
            key: lookupKey,
            locator: locator,
            fallbackTitle: fallbackTitle,
            resolveVisibleTitle: { [weak self] locator in
                guard let self else { return nil }
                return await self.visibleTOCTitle(for: locator)
            },
            apply: { [weak self] resolvedTitle in
                guard let self, self.currentSectionTitle != resolvedTitle else { return }
                self.updateSessionSnapshot { $0.sectionTitle = resolvedTitle }
            }
        )
    }

    private func updateEPUBPageState(using locator: Locator?) {
        guard let progression = locator?.locations.totalProgression,
            let page = tocIndex.pageNumber(forProgression: progression)
        else {
            return
        }
        if visiblePageRange != page...page {
            visiblePageRange = page...page
        }
    }

    private func visibleTOCTitle(for locator: Locator) async -> String? {
        if case .readyFoliate = state { return locator.title }
        guard case .readyEPUB(let navigator) = state else { return nil }

        let candidates = tocIndex.fragmentTitleCandidates(for: locator)
        guard !candidates.isEmpty else { return nil }

        guard
            let data = try? JSONSerialization.data(
                withJSONObject: candidates.map { ["fragment": $0.fragment, "title": $0.title] },
                options: []
            ),
            let json = String(data: data, encoding: .utf8)
        else {
            return nil
        }

        let script = """
            (() => {
              const entries = \(json);
              const viewportTop = 96;
              const viewportLeft = 0;
              const viewportRight = window.innerWidth;
              const viewportBottom = window.innerHeight;
              const visible = [];
              for (const item of entries) {
                const fragment = decodeURIComponent(item.fragment);
                const el = document.getElementById(fragment) || document.getElementsByName(fragment)[0];
                if (!el) continue;
                const rect = el.getBoundingClientRect();
                const intersects = rect.right >= viewportLeft && rect.left <= viewportRight && rect.bottom >= 0 && rect.top <= viewportBottom;
                visible.push({
                  title: item.title,
                  top: rect.top,
                  left: rect.left,
                  intersects: intersects,
                  // A paginated heading on an earlier page sits left of the viewport at any height.
                  atOrAboveTop: rect.right <= viewportLeft || (rect.top <= viewportTop && rect.left <= viewportRight)
                });
              }
              if (!visible.length) return null;
              const sortVisible = (a, b) => a.left === b.left ? a.top - b.top : a.left - b.left;
              const passed = visible.filter(v => v.atOrAboveTop).sort(sortVisible);
              if (passed.length) return passed[passed.length - 1].title;
              const inView = visible.filter(v => v.intersects).sort(sortVisible);
              if (inView.length) return inView[0].title;
              visible.sort(sortVisible);
              return visible[0].title;
            })();
            """

        switch await navigator.evaluateJavaScript(script) {
        case .success(let value as String):
            let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
            return trimmed.isEmpty ? nil : trimmed
        default:
            return nil
        }
    }

    private func buildTOCProgressionTable(readingOrderPositions: [[Locator]]) {
        guard let publication = publicationSession.publication,
            let progressions = tocIndex.buildProgressions(
                readingOrder: publication.readingOrder,
                readingOrderPositions: readingOrderPositions
            )
        else { return }

        profileSession.linkedProgress.recordChapterLandmarks(
            for: book,
            landmarks: progressions.map {
                LinkedBookChapterLandmark(
                    title: $0.entry.displayTitle,
                    progression: $0.progression
                )
            }
        )
    }

    func navigatorContentInset(_ navigator: any VisualNavigator) -> UIEdgeInsets? {
        let remToPt: CGFloat = 16.0
        let topPt = CGFloat(appearance.topMargins) * remToPt
        let bottomPt = CGFloat(appearance.bottomMargins) * remToPt
        // The navigator's own window describes the scene it renders in; a resize produces a new window size,
        // which drops the remembered minimum so the inset follows the new geometry.
        let window = (navigator as? UIViewController)?.viewIfLoaded?.window
        // Showing the status bar with the chrome grows the top inset on notchless devices and repaginates; keep the smallest.
        let safeTop: CGFloat = {
            guard let window else { return 0 }
            var top = window.safeAreaInsets.top
            if let readerTopInset, readerTopInset.windowSize == window.bounds.size {
                top = min(top, readerTopInset.top)
            }
            readerTopInset = (window.bounds.size, top)
            return top
        }()
        let safeBottom: CGFloat = window?.safeAreaInsets.bottom ?? 0
        return UIEdgeInsets(
            top: max(safeTop, topPt),
            left: 0,
            bottom: max(safeBottom, bottomPt),
            right: 0
        )
    }

    // WebKit doesn't emit `selectionchange` in Foliate's section frames while a selection handle is dragged.
    func refreshEngineSelection() async {
        guard let foliate = readerEngineAdapter as? FoliateReaderEngineAdapter else { return }
        _ = await foliate.refreshSelection()
    }

    private func wireFoliateAdapter(_ adapter: FoliateReaderEngineAdapter) {
        if let json = adapter.currentLocatorJSON, let rendered = try? Locator(jsonString: json) {
            progress.noteInitialLocation(rendered)
        }
        adapter.onProcessTermination = { [weak self, weak adapter] in
            guard let self, let adapter, !isRetired, readerEngineAdapter?.viewController === adapter else { return }
            saveProgress()
            liveCurl.detach()
            adapter.tearDown()
            readerEngineAdapter = nil
            state = .failed(FoliateReaderError.commandFailed)
            retryOpen()
        }
        liveCurl.attach(to: adapter.view)
        adapter.onRelocation = { [weak self] relocation in
            self?.handleEngineRelocation(relocation, readiumNavigator: nil)
        }
        adapter.onSelectionChange = { [weak self] selection in
            self?.pendingSelection = selection
        }
        adapter.onAnnotationResolution = { [weak self] resolution in
            self?.annotationController.updateAnchorResolution(resolution)
        }
        adapter.onAnnotationActivated = { [weak self] id in
            self?.annotationController.activateAnnotation(id: id)
        }
        adapter.onTap = { [weak self, weak adapter] point, size in
            guard let self, !isTapSuppressed else { return }
            pendingSingleTapTask?.cancel()
            pendingSingleTapTask = Task { @MainActor [weak self] in
                guard let self, !isTapSuppressed, let adapter else { return }
                switch await adapter.tapTarget(at: point) {
                case .link:
                    return
                case .annotation(let id):
                    annotationController.activateAnnotation(id: id)
                    return
                case .illustration(let reference):
                    if await presentIllustration(reference) { return }
                case .none:
                    break
                }
                guard !Task.isCancelled else { return }
                tapHandler?(point, size)
            }
        }
        adapter.onExternalLink = { url in
            UIApplication.shared.open(url)
        }
        adapter.onInternalLinkNavigation = { [weak self] locatorJSON in
            self?.noteLinkJump(from: locatorJSON)
        }
    }

    private func noteLinkJump(from locatorJSON: String?) {
        markUserEPUBNavigation()
        linkedReadAlong.userDidNavigate()
        if let locatorJSON {
            journey.recordDeparture(from: .init(locator: locatorJSON, progress: currentProgress ?? 0, chapter: currentSectionTitle, kind: .link))
            if !isPeeking {
                let saved = annotationController.markRecovery?.stamp(locatorJSON) ?? locatorJSON
                recentPlaces.record(.init(locator: saved, chapter: currentSectionTitle, progress: currentProgress, visited: Date()))
            }
            if linkReturnLocatorJSON == nil { linkReturnLocatorJSON = locatorJSON }
        }
    }

    func returnFromLinkJump() async {
        guard let locatorJSON = linkReturnLocatorJSON, let adapter = readerEngineAdapter else { return }
        linkReturnLocatorJSON = nil
        guard await prepareUserEPUBNavigation() else { return }
        clearPendingSelectionForNavigation()
        _ = await adapter.restore(locatorJSON: locatorJSON, animated: false)
    }

    func dismissLinkReturn() {
        linkReturnLocatorJSON = nil
    }

    private var touchBecameDrag = false
    private var isTapSuppressed: Bool { touchBecameDrag || Date() < tapsSuppressedUntil }

    func setPageDrag(_ dragging: Bool) {
        touchBecameDrag = dragging
        if dragging { pendingSingleTapTask?.cancel() }
    }

    func dismissIllustration() {
        Task { await speedTracker.pause() }
        presentedIllustration = nil
    }

    private func presentIllustrationIfTapped(at point: CGPoint) async -> Bool {
        guard presentedIllustration == nil, pendingSelection == nil, !isFixedLayoutBook,
            let adapter = readerEngineAdapter as? ReadiumReaderEngineAdapter
        else { return false }
        let generation = userNavigationGeneration
        guard let reference = await adapter.illustration(at: point),
            userNavigationGeneration == generation, !isRetired
        else { return false }
        return await presentIllustration(reference)
    }

    private func presentIllustration(_ reference: ReaderIllustrationReference) async -> Bool {
        guard presentedIllustration == nil, pendingSelection == nil, !isFixedLayoutBook else { return false }
        let generation = userNavigationGeneration
        guard let illustration = await loadIllustration(reference), !Task.isCancelled,
            userNavigationGeneration == generation, !isRetired else { return false }
        await speedTracker.pause()
        presentedIllustration = illustration
        return true
    }

    func loadIllustration(_ reference: ReaderIllustrationReference) async -> ReaderIllustration? {
        guard let publication = publicationSession.publication,
            let encoded = reference.href.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed),
            let url = AnyURL(string: encoded),
            let link = publication.linkWithHREF(url),
            let resource = publication.get(link)
        else { return nil }
        let result = await resource.read(range: 0..<(32 * 1024 * 1024 + 1))
        guard let data = try? result.get(),
            data.count <= 32 * 1024 * 1024,
            let image = await Task.detached(priority: .userInitiated, operation: {
                ReaderIllustrationDecoder.image(from: data)
            }).value
        else {
            return nil
        }
        return ReaderIllustration(
            image: image,
            alt: reference.alt,
            caption: reference.caption,
            hasTransparency: ReaderIllustrationDecoder.hasAlpha(image)
        )
    }

    func handlePinchResize(_ event: ReaderPinchResizeEvent) {
        switch event {
        case .began:
            guard !isFixedLayoutBook else { return }
            switch state {
            case .readyEPUB, .readyFoliate: break
            default: return
            }
            pendingSingleTapTask?.cancel()
            pinchResizePreviewClearTask?.cancel()
            pinchResizeStartFontSize = appearance.fontSize
        case .changed(let scale):
            guard let start = pinchResizeStartFontSize else { return }
            pinchResizePreview = ReaderPinchResize.target(startSize: start, scale: scale)
        case .ended(let scale):
            guard let start = pinchResizeStartFontSize else { return }
            pinchResizeStartFontSize = nil
            suppressTapsAfterPinch()
            guard let target = ReaderPinchResize.target(startSize: start, scale: scale) else {
                pinchResizePreview = nil
                return
            }
            if target != appearance.fontSize {
                appearance.fontSize = target
                PlatformHaptics.selection()
                AccessibilityNotification.Announcement("Text size \(ReaderPinchResize.percentLabel(target))").post()
            }
            pinchResizePreview = target
            schedulePinchPreviewDismissal()
        case .cancelled:
            pinchResizeStartFontSize = nil
            pinchResizePreview = nil
            suppressTapsAfterPinch()
        }
    }

    private func suppressTapsAfterPinch() {
        pendingSingleTapTask?.cancel()
        tapsSuppressedUntil = Date().addingTimeInterval(ReaderPinchResize.tapGuard)
    }

    private func schedulePinchPreviewDismissal() {
        pinchResizePreviewClearTask?.cancel()
        pinchResizePreviewClearTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(700))
            guard !Task.isCancelled else { return }
            self?.pinchResizePreview = nil
        }
    }

    func navigator(_ navigator: any ReadiumNavigator.Navigator, locationDidChange locator: ReadiumShared.Locator) {
        guard let locatorJSON = try? locator.jsonString() else { return }
        handleEngineRelocation(
            ReaderEngineRelocation(
                locator: locator,
                locatorJSON: locatorJSON,
                visiblePageRange: visiblePageRange
            ),
            readiumNavigator: navigator as? EPUBNavigatorViewController
        )
    }

    private func handleEngineRelocation(
        _ relocation: ReaderEngineRelocation,
        readiumNavigator: EPUBNavigatorViewController?
    ) {
        if readerLayoutInProgress && !relocation.isUserInitiated && !readAloud.isActive { return }
        let locator = relocation.locator
        updateEPUBPageState(using: locator)
        if relocation.isUserInitiated {
            markUserEPUBNavigation(afterRenderedMove: true)
            linkedReadAlong.userDidNavigate()
        } else if readiumNavigator != nil, let interaction = readiumInteractionAt,
            ContinuousClock.now - interaction < .seconds(1), !linkedReadAlong.isMovingPage
        {
            readiumInteractionAt = nil
            linkedReadAlong.userDidNavigate()
        }
        progress.armBridgeWriteIfUserInteractionPending()
        let enginePageRange: ClosedRange<Int>? = {
            if let start = relocation.visibleStart, let end = locator.locations.totalProgression, totalPages > 0 {
                @MainActor func page(_ fraction: Double) -> Int {
                    tocIndex.pageNumber(forProgression: fraction)
                        ?? max(1, min(totalPages, Int(floor(fraction * Double(totalPages))) + 1))
                }
                let first = page(start)
                return first...max(first, page(max(0, end - 0.000_002)))
            }
            if tocIndex.hasPageMarkers { return visiblePageRange }
            if readiumNavigator != nil { return relocation.visiblePageRange }
            guard totalPages > 0, let progress = locator.locations.totalProgression else { return nil }
            let page = max(1, min(totalPages, Int(round(progress * Double(totalPages)))))
            return page...page
        }()
        if let range = enginePageRange, visiblePageRange != range {
            visiblePageRange = range
        }
        if !readAloud.isActive {
            readAloud.clearVisibleClipCache()
        }
        // Narration can update the locator while the user is still selecting text.
        // Explicit reader navigation already clears the selection before moving.
        let isNarrating = readAloud.isActive || ttsService.isPlaying || ttsService.isPaused
        if !isNarrating || pendingSelection == nil || relocation.isUserInitiated {
            clearPendingSelectionForNavigation(navigator: readiumNavigator)
        }

        let update = locationPipeline.observe(
            locator: locator,
            locatorProgress: locatorProgress,
            fallbackProgress: currentProgress,
            publishedProgress: currentProgress,
            chapterIndex: { [weak self] progress in self?.chapterIndex(for: progress) }
        )
        if update.shouldPublishProgress {
            updateSessionSnapshot { $0.progress = update.progression }
        }
        refreshSectionTitle(using: locator)

        readAloud.markManualNavigationIfNeeded(at: locator)

        if let readiumNavigator {
            if !isFixedLayoutBook {
                resume.noteRelocation(
                    locator, in: readiumNavigator, isUserInitiated: relocation.isUserInitiated,
                    isEligible: !isNarrating && !linkedReadAlong.isMovingPage
                        && (!book.hasEPUB3MediaOverlay || book.isStorytellerReadAloud)
                )
            }
            progress.scheduleLocatorEnrichment(locator: locator, navigator: readiumNavigator)
        }
        progress.noteRelocation(relocation, readiumNavigator: readiumNavigator)
        observeStoryChapter(locator.href.string)

        if let readiumNavigator {
            let resourcePath = ReaderTOCIndex.normalizedResourcePath(locator.href.string)
            guard locationPipeline.shouldEnhanceResource(path: resourcePath) else {
                processLocationSideEffects(update: update)
                return
            }
            injectCustomFontCSS(into: readiumNavigator)
            injectReadingEffects(into: readiumNavigator)
            injectSpreadCSS(into: readiumNavigator)
            injectWideContentFit(into: readiumNavigator, anchor: locator)
        }

        processLocationSideEffects(update: update)
    }

    private var journeyCaptureTask: Task<Void, Never>?

    func scheduleJourneyExcerpt() {
        journeyCaptureTask?.cancel()
        guard journey.collectsExcerpts, !isFixedLayoutBook, readerEngineAdapter != nil else { return }
        journeyCaptureTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(3))
            guard let self, !Task.isCancelled, !isRetired, UIApplication.shared.applicationState == .active,
                  let position = currentProgress, let chapter = currentSectionTitle,
                  let text = await readerEngineAdapter?.currentPageText(), !Task.isCancelled,
                  journey.collectsExcerpts, currentProgress == position else { return }
            journey.noteSeen(text: text, chapter: chapter, progress: position)
        }
    }

    private func processLocationSideEffects(update: ReaderLocationPipeline.Update) {
        guard !isPeeking else { return }
        scheduleJourneyExcerpt()
        companion.locationDidChange()

        readAloud.handleUserPageTurn()

        if locationPipeline.shouldRecordStats(progression: update.progression) {
            let observedAt = ProcessInfo.processInfo.systemUptime
            let generation = readerLayoutGeneration
            let wasManualReading = !readAloud.isActive && !ttsService.isPlaying && !ttsService.isPaused
            Task {
                await profileSession.readingStats.recordTick(bookId: book.stableId, positionProgression: update.progression, isReading: true)
                if update.progression >= Book.finishedProgressThreshold {
                    await profileSession.readingStats.markBookAsFinished(bookId: book.stableId)
                    if book.source == .storyteller {
                        var finishedBook = book
                        finishedBook.isFinished = true
                        if let provider = providerResolver.provider(for: book.providerId) as? StorytellerProvider {
                            await provider.syncFinishedStatus(for: finishedBook)
                        }
                    }
                }

                if update.progression != update.previousProgression && wasManualReading &&
                    !readAloud.isActive && !ttsService.isPlaying && !ttsService.isPaused && !readerLayoutInProgress && readerLayoutGeneration == generation &&
                    UIApplication.shared.applicationState == .active && presentedIllustration == nil {
                    await speedTracker.recordPageTurn(progress: update.progression,
                        totalPositions: tocIndex.positionLocators.count, at: observedAt)
                    await updateReadingSpeedEstimates(progression: update.progression)
                } else if !wasManualReading || ttsService.isPlaying || ttsService.isPaused {
                    await speedTracker.pause()
                }
            }
        }

        if let newChapter = update.newChapterIndex,
            let oldChapter = update.previousChapterIndex,
            newChapter != oldChapter,
            progress.hasResolvedInitialHydration
        {
            saveProgress()
            flushProgressToServer(reason: "chapterBoundary")
        }
    }

    private func updateReadingSpeedEstimates(progression: Double) async {
        if await readAloud.updateTimeEstimatesIfOverlayActive(totalProgression: progression) {
            return
        }

        guard let ppm = await speedTracker.progressPerMinute, ppm > 0 else {
            await MainActor.run {
                updateSessionSnapshot {
                    $0.minutesLeftInBook = nil
                    $0.minutesLeftInChapter = nil
                    $0.readingSpeedDisplay = nil
                }
            }
            return
        }

        let bookSec = await speedTracker.timeRemaining(from: progression)
        let bookMin = bookSec.map { max(1, Int(ceil($0 / 60))) }

        let chapterEnd = await MainActor.run { self.tocIndex.nextChapterProgression(after: progression) }
        let chapterMin: Int? = {
            guard let end = chapterEnd, end > progression + 0.0005 else { return nil }
            let secs = (end - progression) / ppm * 60
            return secs > 0 ? max(1, Int(ceil(secs / 60))) : nil
        }()

        await MainActor.run {
            self.updateSessionSnapshot {
                $0.minutesLeftInBook = bookMin
                $0.minutesLeftInChapter = chapterMin
                $0.readingSpeedDisplay = nil
            }
        }
    }

    @MainActor
    func saveReadingSpeedRecord() {
        Task {
            let totals = await speedTracker.totals
            guard totals.seconds > 30 else { return }
            let ppm = await speedTracker.progressPerMinute ?? 0
            let record = ReadingSpeedRecord(
                bookId: book.stableId,
                averageProgressPerMinute: ppm,
                totalReadingSeconds: totals.seconds,
                lastUpdated: Date()
            )
            await profileSession.listeningStats.recordReadingSession(bookId: book.stableId, record: record)
        }
    }

    func navigator(_ navigator: any SelectableNavigator, shouldShowMenuForSelection selection: Selection) -> Bool {
        let snapshot = ReaderSelectionSnapshot(selection)
        pendingSelection = snapshot
        if let adapter = readerEngineAdapter as? ReadiumReaderEngineAdapter {
            Task { @MainActor [weak self] in
                guard let self, let cfi = await adapter.selectionEPUBCFI(),
                    self.pendingSelection?.locatorJSON == snapshot.locatorJSON
                else { return }
                self.pendingSelection = ReaderSelectionSnapshot(
                    locator: snapshot.locator,
                    locatorJSON: snapshot.locatorJSON,
                    frame: snapshot.frame,
                    epubCFI: cfi
                )
            }
        }
        return false
    }

    func navigator(_ navigator: any ViewportObservingNavigator, viewportDidChange viewport: NavigatorViewport?) {
        if case .readyEPUB(let nav) = state, !isFixedLayoutBook { resume.noteViewportChange(in: nav) }
        guard !tocIndex.hasPageMarkers else { return }
        let range = navigatorWrapper.visiblePageRange(from: viewport)
        if visiblePageRange != range {
            visiblePageRange = range
        }
    }

    func navigator(_ navigator: VisualNavigator, didTapAt point: CGPoint) {
        guard !isTapSuppressed else { return }
        let size = (navigator as? UIViewController)?.view.bounds.size ?? .zero
        pendingSingleTapTask?.cancel()
        pendingSingleTapTask = Task { @MainActor [weak self] in
            guard let self, !isTapSuppressed else { return }
            if await presentIllustrationIfTapped(at: point) { return }
            guard !Task.isCancelled else { return }
            tapHandler?(point, size)
        }
    }

    func navigator(
        _ navigator: any ReadiumNavigator.Navigator,
        shouldNavigateToNoteAt link: ReadiumShared.Link,
        content: String,
        referrer: String?
    ) -> Bool {
        guard case .readyEPUB(let controller) = state else { return true }
        presentFootnote(content: content, referrer: referrer, over: controller)
        return false
    }

    // Readium only routes exact-suffix `epub:type="noteref"` anchors to notes; other note references arrive here.
    func navigator(_ navigator: VisualNavigator, shouldNavigateToLink link: ReadiumShared.Link) -> Bool {
        guard case .readyEPUB(let controller) = state,
            let publication = publicationSession.publication
        else {
            return true
        }
        let origin = controller.currentLocation.flatMap { try? $0.jsonString() }
        Task { @MainActor [weak self] in
            if let note = await ReadiumNoteLinkResolver.note(for: link, publication: publication, navigator: controller) {
                self?.presentFootnote(content: note.content, referrer: note.referrer, over: controller)
                return
            }
            guard let self, case .readyEPUB(let current) = state, current === controller else { return }
            noteLinkJump(from: origin)
            _ = await controller.go(to: link, options: .init(animated: false))
        }
        return false
    }

    private func presentFootnote(content: String, referrer: String?, over controller: UIViewController) {
        guard controller.presentedViewController == nil else { return }
        let footnote = ReadiumFootnoteViewController(content: content, referrer: referrer)
        let navigation = UINavigationController(rootViewController: footnote)
        navigation.modalPresentationStyle = .pageSheet
        navigation.navigationBar.tintColor = UIColor(red: 245 / 255, green: 146 / 255, blue: 26 / 255, alpha: 1)
        if let sheet = navigation.sheetPresentationController {
            sheet.detents = [.medium(), .large()]
            sheet.prefersGrabberVisible = true
        }
        controller.present(navigation, animated: true)
    }

    #if DEBUG
    func activateFirstFootnoteForTesting() async {
        for _ in 0..<50 {
            let activated: Bool
            switch state {
            case .readyEPUB(let navigator):
                let script = """
                    (function() {
                        const link = document.querySelector('#ref-local') ?? Array.from(document.querySelectorAll('a')).find(element => {
                            const semantics = `${element.getAttribute('epub:type') ?? ''} ${element.getAttribute('role') ?? ''}`;
                            return semantics.split(/\\s+/).some(value => value === 'noteref' || value === 'doc-noteref');
                        });
                        if (!link) return false;
                        link.click();
                        return true;
                    })();
                    """
                if case .success(let value) = await navigator.evaluateJavaScript(script) {
                    activated = value as? Bool == true
                } else {
                    activated = false
                }
            case .readyFoliate(let adapter):
                activated = await adapter.activateFirstFootnoteForTesting()
            default:
                return
            }
            if activated { return }
            try? await Task.sleep(for: .milliseconds(100))
        }
    }
    #endif

    #if DEBUG
    func readerFontProbeForTesting() async -> String? {
        guard case .readyFoliate(let adapter) = state else { return nil }
        return await adapter.readerFontProbeForTesting()
    }
    #endif

    func navigator(_ navigator: any ReadiumNavigator.Navigator, presentError error: ReadiumNavigator.NavigatorError) {
        state = .failed(error)
    }

    func comicSpread(at index: Int) -> ClosedRange<Int> {
        pagedContent.comicSpread(at: index)
    }

    func setComicPage(_ index: Int, shouldRecordStats: Bool = true) {
        pagedContent.setComicPage(index, shouldRecordStats: shouldRecordStats)
    }

    func endServerPageStreamingSession() {
        pagedContent.endServerPageStreamingSession()
    }
}

extension ClassicReaderModel {
    func startReadTogether() async {
        await companion.start()
    }

    func stopReadTogether() async {
        await companion.stop()
    }
}

extension ClassicReaderModel: ReaderCurlLiveTurnHost {
    var liveCurlConfiguration: ReaderCurlLiveTurnController.Configuration? {
        guard state.isReady, let adapter = readerEngineAdapter, pendingSelection == nil, adapter.currentSelection == nil,
            !isRetired,
            appearance.pageTurnAnimation.usesCurl(
                scrolling: !isFixedLayoutBook && appearance.scrollEnabled, reduceMotion: quietPageTurns
            )
        else { return nil }
        return ReaderCurlLiveTurnController.Configuration(
            isRightToLeft: stripReversed,
            showsSpread: wantsSpread,
            paper: effectiveAppearance.shellBackgroundColor
        )
    }

    var liveCurlLocation: String? { readerEngineAdapter?.currentLocatorJSON }

    func liveCurlStep(forward: Bool) async -> Bool {
        guard await prepareUserEPUBNavigation(), let adapter = readerEngineAdapter else { return false }
        clearPendingSelectionForNavigation()
        if forward { return await adapter.pageForward(animated: false) }
        return await adapter.pageBackward(animated: false)
    }

    func liveCurlRestore(_ location: String?, forward: Bool) async {
        guard !isRetired, let adapter = readerEngineAdapter else { return }
        markUserEPUBNavigation()
        if let location, await adapter.restore(locatorJSON: location, animated: false) { return }
        if forward {
            _ = await adapter.pageBackward(animated: false)
        } else {
            _ = await adapter.pageForward(animated: false)
        }
    }
}

extension ClassicReaderModel: ReaderCompanionHosting {
    var companionIsFixedLayoutBook: Bool { isFixedLayoutBook }

    var companionHasMediaOverlay: Bool { hasMediaOverlay }

    var companionScrollEnabled: Bool { appearance.scrollEnabled }

    var companionOverlayPlayer: MediaOverlayPlayer? { overlayPlayer }

    var companionProgress: Double? { currentProgress }

    var companionTotalPages: Int { totalPages }

    var companionChapterTitle: String? { currentSectionTitle }

    var companionPageSourceViewController: UIViewController? { readerEngineAdapter?.viewController }

    var companionHighlightSourceViewController: UIViewController? {
        guard case .readyEPUB(let navigator) = state else { return nil }
        return navigator
    }

    func companionDidChange() {
        objectWillChange.send()
    }

    func companionPageForward() async {
        await pageForward()
    }

    func companionPageBackward() async {
        await pageBackward()
    }

    func companionToggleReadAloud() {
        toggleReadAloud()
    }

    func companionReapplyReflowableLayout(onLayoutSettled: @escaping @MainActor () async -> Void) {
        reapplyReflowableLayout(onLayoutSettled: onLayoutSettled)
    }

    private func reapplyReflowableLayout(onLayoutSettled: @escaping @MainActor () async -> Void) {
        guard !isFixedLayoutBook else { return }
        if case .readyFoliate = state, let adapter = readerEngineAdapter {
            let companionAppearance = spreadAdjusted(effectiveAppearance)
            Task {
                await adapter.applyAppearance(companionAppearance)
                try? await Task.sleep(for: .milliseconds(200))
                await onLayoutSettled()
            }
        } else if case .readyEPUB(let nav) = state {
            let preferences = effectiveReflowablePreferences(effectiveAppearance)
            lastLayout = ReaderLayoutState(effectiveAppearance, preferences: preferences)
            let current = nav.currentLocation
            let token = UUID()
            pendingSpread = token
            let target = resume.layoutAnchor(current: current) ?? current
            nav.submitPreferences(preferences)
            injectSpreadCSS(into: nav)
            Task { [weak self] in
                try? await Task.sleep(for: .milliseconds(200))
                if let self, !isRetired, pendingSpread == token {
                    pendingSpread = nil
                    if let target, !readerLayoutInProgress {
                        await resume.restore(target, fallback: current, in: nav)
                    }
                }
                await onLayoutSettled()
            }
        }
    }
}

extension ClassicReaderModel: ReaderProgressHosting {
    var progressReaderState: State { state }

    var progressEngineAdapter: (any ReaderEngineAdapter)? { readerEngineAdapter }

    var progressPublication: Publication? { publicationSession.publication }

    var progressPublicationFileURL: URL? { publicationSession.fileURL }

    var progressPreservesListeningPosition: Bool { preservesListeningPositionOnClose || linkedReadAlong.ownsListeningPosition }

    var progressBridgeSession: EpubBridgeSession? { epubBridgeSession }

    var progressCurrentProgress: Double? {
        get { currentProgress }
        set { currentProgress = newValue }
    }

    var progressObservedProgression: Double? { locationPipeline.latestObservedProgression }

    var progressSectionTitle: String? { currentSectionTitle }

    var progressTotalPages: Int { totalPages }

    var progressComicPageIndex: Int { pagedContent.currentComicPageIndex }
    var progressLastVisibleComicPageIndex: Int { pagedContent.lastVisibleComicPageIndex }

    var progressStablePDFPageIndex: Int { pagedContent.lastStablePDFPageIndex }

    var progressPDFController: PDFReaderController? { pagedContent.pdfController }

    func progressLocatorAtOrBefore(progression: Double) -> Locator? {
        tocIndex.locatorAtOrBefore(progression: progression)
    }

    func progressRestoreComicPage(_ index: Int) {
        pagedContent.setComicPage(index, shouldRecordStats: false)
    }

    func progressRestorePDFPage(_ index: Int) {
        pagedContent.requestPDFPage(index, shouldRecordStats: false)
    }
}

extension ClassicReaderModel: ReaderPagedContentHosting {
    var pagedReaderState: State {
        get { state }
        set { state = newValue }
    }

    var pagedTotalPages: Int {
        get { totalPages }
        set { totalPages = newValue }
    }

    var pagedVisiblePageRange: ClosedRange<Int>? { visiblePageRange }

    var pagedCurrentProgress: Double? { currentProgress }

    var pagedPublicationFileURL: URL? { publicationSession.fileURL }

    func pagedWillChange() {
        objectWillChange.send()
    }

    func pagedPrepareArtifacts(loadingAnnotations: Bool) {
        tocEntries = []
        annotationController.loadBookmarks()
        if loadingAnnotations {
            annotationController.loadAnnotations()
        }
    }

    func pagedApplyPageState(visibleRange: ClosedRange<Int>, progress: Double, sectionTitle: String, isUserNavigation: Bool) {
        updateSessionSnapshot {
            $0.visiblePageRange = visibleRange
            $0.progress = progress
            $0.sectionTitle = sectionTitle
            $0.tocEntryId = nil
        }
        if case .readyPDF = state, isUserNavigation {
            self.progress.noteUserNavigation(afterRenderedMove: true)
            self.progress.saveProgress()
        }
    }

    func pagedHandleTap(at point: CGPoint, in size: CGSize) {
        tapHandler?(point, size)
    }
}

extension ClassicReaderModel: ReaderReadAloudHosting {
    var readAloudNavigator: EPUBNavigatorViewController? {
        guard case .readyEPUB(let navigator) = state else { return nil }
        return navigator
    }

    var readAloudPublication: Publication? { publicationSession.publication }

    var readAloudPublicationFileURL: URL? { publicationSession.fileURL }

    var readAloudObservedProgression: Double? { locationPipeline.latestObservedProgression }

    var readAloudProgress: Double? { currentProgress }

    var readAloudHasActiveSelection: Bool { pendingSelection != nil }

    var readAloudStorytellerActivityAt: Date? {
        get { progress.storytellerPositionActivityAt }
        set { progress.storytellerPositionActivityAt = newValue }
    }

    func readAloudDidChange() {
        objectWillChange.send()
    }

    func readAloudDidPublishPlayerState() {
        objectWillChange.send()
        companion.readAloudStateDidChange()
    }

    func readAloudDidDeactivate() {
        if case .readyFoliate = state { searchService.cancel() }
    }

    func readAloudDidAdvanceHighlight() async {
        await companion.broadcastHighlightFrameIfActive()
    }

    func readAloudDidUpdateTimeEstimates(chapterMinutes: Int?, bookMinutes: Int?) {
        updateSessionSnapshot {
            $0.minutesLeftInChapter = chapterMinutes
            $0.minutesLeftInBook = bookMinutes
            $0.readingSpeedDisplay = nil
        }
    }

    func readAloudRequestsProgressFlush(reason: String) {
        flushProgressToServer(reason: reason)
    }

    func readAloudDidCommitPosition(_ commit: ReaderReadAloudPositionCommit) {
        progress.commitReadAloudPosition(commit)
    }
}

func readerOpenFailureMessage(_ error: Error) -> String {
    if let retrieval = error as? AssetRetrieveURLError {
        switch retrieval {
        case .formatNotSupported:
            return readerInvalidEpubMessage
        case .schemeNotSupported(let scheme):
            return "This location type is not supported: \(scheme.rawValue)."
        case .reading(let cause):
            return readerReadErrorMessage(cause)
        }
    }
    if let retrieval = error as? AssetRetrieveError {
        switch retrieval {
        case .formatNotSupported:
            return readerInvalidEpubMessage
        case .reading(let cause):
            return readerReadErrorMessage(cause)
        }
    }
    if let open = error as? PublicationOpenError {
        switch open {
        case .formatNotSupported:
            return readerInvalidEpubMessage
        case .reading(let cause):
            return readerReadErrorMessage(cause)
        }
    }
    return error.localizedDescription
}

private func readerReadErrorMessage(_ error: ReadError) -> String {
    switch error {
    case .access(let cause):
        return readerMessage("The file could not be read.", cause)
    case .decoding(let cause):
        return readerMessage("The file is damaged or incomplete. It will be re-downloaded on the next attempt.", cause)
    case .outOfMemory:
        return "This book is too large to open on this device."
    case .unsupportedOperation(let cause):
        return readerMessage("The file could not be opened.", cause)
    case .cancelled:
        return "Opening was cancelled."
    }
}

private func readerMessage(_ lead: String, _ cause: Error?) -> String {
    guard let detail = readerCauseDetail(cause), !detail.isEmpty else { return lead }
    return "\(lead) (\(detail))"
}

private func readerCauseDetail(_ error: Error?, depth: Int = 0) -> String? {
    guard let error, depth < 4 else { return nil }
    if let debug = error as? DebugError {
        let nested = debug.cause.flatMap { readerCauseDetail($0, depth: depth + 1) }
        return nested.map { "\(debug.message) \($0)" } ?? debug.message
    }
    return String(describing: error)
}

private let readerInvalidEpubMessage =
    "The file is not a valid EPUB package. The server may have returned an error page or a different format."

enum ClassicReaderError: LocalizedError {
    case fileNotFound(String?)
    case invalidURL(String)
    case invalidComicArchive(String)
    case invalidPDF(String)
    case unsupportedFormat(String)

    var errorDescription: String? {
        switch self {
        case .fileNotFound(let path):
            return "Ebook file not found at \(path ?? "unknown path")"
        case .invalidURL(let path):
            return "Invalid file URL: \(path)"
        case .invalidComicArchive(let path):
            return "Could not read any comic pages from \(path)"
        case .invalidPDF(let path):
            return "Could not open PDF at \(path)"
        case .unsupportedFormat(let ext):
            return "Unsupported file format: .\(ext). Supported formats are EPUB, PDF, CBZ, and CBR."
        }
    }
}
