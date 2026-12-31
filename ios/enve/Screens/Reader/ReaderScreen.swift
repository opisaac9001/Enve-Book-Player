import Combine
@preconcurrency import ReadiumNavigator
@preconcurrency import ReadiumShared
import SwiftUI
import UIKit
import WebKit

struct ReaderScreen: View {
    let book: Book

    private let profileSession: ProfileSession
    private var engine: EnveEngine { profileSession.engine }
    @StateObject private var model: ClassicReaderModel
    @Environment(\.hearth) private var inheritedHearth
    @Environment(\.colorSchemeContrast) private var colorSchemeContrast
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.shellNavigationStyle) private var shellNavigationStyle
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var systemReduceMotion
    private var reduceMotion: Bool { systemReduceMotion || model.appearance.flatReferenceMode || model.effectiveAppearance.theme == .eink }
    private let hinge = HingeStateStore.shared

    @State private var canvasSize: CGSize = .zero
    @State private var canvasFold: FoldLine?
    @State private var sideColumn: SideColumn?
    @State private var chromeVisible = false
    @State private var showingClubStop = false
    @State private var tray: ReaderTray?
    private struct ListeningCue {
        let locator: Locator
        let time: TimeInterval
        let audiobookID: String
    }

    private struct ChapterCue {
        let index: Int
        let time: TimeInterval
        let audiobookID: String
    }

    @State private var listeningCue: ListeningCue?
    @State private var chapterCue: ChapterCue?
    @State private var listenFromHereMessage: String?
    @State private var listenFromHereTask: Task<Void, Never>?
    @State private var ambient: SwiftUI.Color = Hearth.accent
    @State private var editingMarkup = false
    private var inkColor: String { ReaderMarkupPreferences(defaults: profileSession.defaults).tool.colorHex }
    @State private var noteDraft: ReaderNoteDraft?
    @State private var bookmarkDraft: ReaderBookmarkDraft?
    @State private var clubPassageQuery: String?
    @State private var bookmarkToast: String?
    @State private var bookmarkToastTask: Task<Void, Never>?
    @State private var readAloudControlsVisible = false
    @State private var readAloudControlsHideTask: Task<Void, Never>?
    @State private var listenAlongControlsVisible = true
    @State private var listenAlongControlsHideTask: Task<Void, Never>?
    @State private var isListenAlongNarrating = false
    @State private var ttsControlsVisible = false
    @State private var ttsControlsPresentedForSession = false
    @State private var ttsControlsHideTask: Task<Void, Never>?
    @State private var defineRequest: ReaderDefineRequest?
    @State private var translationText: String?
    @State private var bilingualPage: BilingualPage?
    @State private var bilingualSelection = false
    @State private var openingBilingual = false
    @State private var wikipediaRequest: ReaderWikipediaRequest?
    @State private var progressConflict: EbookSyncConflict?
    @State private var linkedAudiobook: Book?
    @State private var switchToNarration = false
    @State private var storyGuide: LibrarianReadingContext?
    @State private var librarianConversation: LibrarianChatModel?
    @State private var pendingLibrarianPassage: ReaderLibrarianPassage?
    @State private var librarianPassage: ReaderLibrarianPassage?
    @State private var librarianPassageExit: ReaderLibrarianPassage.Exit?
    @State private var librarianMessage: String?
    @State private var comicScrubTargetIndex: Int?
    @State private var comicLensPinned = false
    @State private var comicActualPixels = false
    @State private var preparedNextIssueID: String?
    @State private var landing: ReaderLanding?
    @State private var epubScrubProgress: Double?
    private var heldPlace: ClassicReaderModel.HeldPlace? {
        get { model.journey.latestHeldPlace }
        nonmutating set {
            if let newValue {
                model.journey.hold(newValue, chapter: model.currentSectionTitle)
            } else if let id = model.journey.held.first?.id {
                _ = model.journey.release(id)
            }
        }
    }
    @State private var pdfReturn: ClassicReaderModel.HeldPlace?
    @State private var showingPDFReflow = false
    @State private var showingClosingPage = false
    @State private var celebratesFinish = false
    @State private var completionTracker = ReaderCompletionTracker()
    @State private var lastReadingJump: Int?
    @State private var showingPracticeBook = false
    @State private var chapterGoal: Int?
    @State private var reachedGoal = false
    @AppStorage("reader.hideFutureTitles") private var hideFutureTitles = false
    @State private var dock: ReaderDockPolicy
    @AppStorage(ReaderToolbarOptions.key) private var toolbarOptions = ReaderToolbarOptions()
    @State private var editingToolbar = false
    @State private var showingJourney = false
    @State private var showingStoryLinks = false

    private var tools: ReaderToolbarOptions.Layout { toolbarOptions.layout }
    private var toolSide: Int {
        switch tools.hand {
        case .automatic: dock.side
        case .left: -1
        case .right: 1
        }
    }
    private let controlSettings = ReaderControlsPreferenceStore.shared
    @State private var seriesContinuation: SeriesContinuation?
    private enum SeriesPromptMode { case automatic, requested, dismissed }
    @State private var seriesPromptMode = SeriesPromptMode.automatic
    @State private var restReminder = ReaderRestReminder()
    @State private var restPromptShowsSettingsHint = false
    @State private var showingRestReminderSettings = false
    @State private var showingListenAlongSettings = false
    #if DEBUG
    @State private var footnoteFixtureTriggered = false
    @State private var readAloudFixtureTriggered = false
    @State private var ttsPlaybackFixtureTriggered = false
    @State private var readerFontProbe: String?
    #endif

    init(book: Book, providerResolver: any LibraryProviderResolving, profileSession: ProfileSession = .owner) {
        self.profileSession = profileSession
        self.book = book
        _dock = State(initialValue: ReaderDockPolicy(defaults: profileSession.defaults))
        #if DEBUG
        let engineOverride = ProcessInfo.processInfo.arguments
            .first(where: { $0.hasPrefix("--reader-engine=") })
            .flatMap { ReaderEngineKind(rawValue: String($0.dropFirst("--reader-engine=".count))) }
        #else
        let engineOverride: ReaderEngineKind? = nil
        #endif
        _model = StateObject(
            wrappedValue: ClassicReaderModel(
                book: book,
                readerEngineOverride: engineOverride,
                providerResolver: providerResolver,
                profileSession: profileSession
            )
        )
    }

    private var hearth: HearthPalette {
        let scheme: ColorScheme = switch controlSettings.scheme {
        case .light: .light
        case .dark: .dark
        case .matchPage: model.preferredColorScheme ?? colorScheme
        }
        guard inheritedHearth.isInk != (scheme == .dark) else { return inheritedHearth }
        return Hearth.palette(
            for: scheme,
            oled: Hearth.oledEnabled,
            highContrast: ThemeManager.shared.isVisionMode || colorSchemeContrast == .increased,
            reduceTransparency: reduceTransparency
        )
    }

    var body: some View {
        readerLifecycle
            .modifier(ReaderEnvironmentAutomation(model: model))
            .sheet(isPresented: $editingMarkup) {
                ReaderMarkupSettingsSheet().enveEnvironment(session: profileSession)
            }
            .sheet(isPresented: $editingToolbar) {
                ReaderToolbarEditor(tapEdges: $model.appearance.tapEdgesTurnPages)
                    .enveEnvironment(session: profileSession)
            }
            .sheet(isPresented: $showingStoryLinks) {
                ReaderStoryLinks(model: model, hideFutureTitles: hideFutureTitles)
                    .presentationDetents([.medium, .large])
                    .enveEnvironment(session: profileSession)
            }
            .sheet(isPresented: $showingJourney) {
                NavigationStack {
                    ReaderJourneyView(model: model, journey: model.journey)
                        .navigationTitle("Reading journey")
                        .navigationBarTitleDisplayMode(.inline)
                        .toolbar {
                            ToolbarItem(placement: .confirmationAction) {
                                Button("Done") { showingJourney = false }
                            }
                        }
                }
                .presentationDetents([.medium, .large])
                .enveEnvironment(session: profileSession)
            }
            .environment(\.hearth, hearth)
            .environment(\.colorScheme, model.preferredColorScheme ?? colorScheme)
    }

    // Fixed type boundaries keep reader metadata construction within the device’s main-thread stack.
    private var readerStage: some View {
        let lectern = lecternHalves
        let spineCenter = if let fold = canvasFold, fold.axis == .vertical {
            fold.center
        } else {
            canvasSize.width / 2
        }
        // Preserve engine view identity and reading position when the fold changes.
        return ZStack {
            backdrop
            if let lectern {
                HearthSpineShadow(axis: .horizontal, depth: 1)
                    .frame(height: 84)
                    .frame(maxHeight: .infinity, alignment: .top)
                    .offset(y: lectern.foldCenter - 42)
                    .ignoresSafeArea(edges: .horizontal)
            }
            ZStack {
                content
                    .padding(.leading, showsEPUBSpine ? max(0, 2 * spineCenter - canvasSize.width) : 0)
                    .padding(.trailing, showsEPUBSpine ? max(0, canvasSize.width - 2 * spineCenter) : 0)
                if showsSpine && !model.appearance.flatReferenceMode && colorSchemeContrast != .increased {
                    HearthSpineShadow(axis: .vertical, depth: hinge.spineDepth(flat: 0.45))
                        .frame(width: 84)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .offset(x: spineCenter - 42)
                        .ignoresSafeArea(edges: .vertical)
                        .transition(.opacity)
                }
                if isEPUB, !model.isFixedLayoutBook, model.appearance.readingRuler.isEnabled {
                    ReaderRulerOverlay(
                        settings: model.appearance.readingRuler,
                        lineHeight: ReaderRulerLayout.estimatedLineHeight(
                            fontSize: model.appearance.fontSize,
                            lineHeight: model.appearance.lineHeight
                        )
                    )
                }
                if isEPUB, !model.isFixedLayoutBook, !model.appearance.flatReferenceMode {
                    if let background = model.appearance.studio.background {
                        ReaderStudioBackgroundLayer(background: background)
                            .blendMode(model.appearance.activeCustomTheme?.isDark ?? (model.appearance.theme == .midnight) ? .screen : .multiply)
                    }
                    if model.appearance.studio.paperTexture { ReaderPaperTexture(typography: model.appearance.studio.typography) }
                    if !tools.quiet { ReaderPageInfoOverlay(model: model) }
                }
                if isEPUB, !model.isFixedLayoutBook {
                    ReaderPaperTransition(paper: model.effectiveAppearance.shellBackgroundColor,
                                          reflowing: model.readerLayoutInProgress, quiet: reduceMotion,
                                          instant: model.appearance.flatReferenceMode || model.effectiveAppearance.theme == .eink)
                }
                if let landing, !reduceMotion {
                    ReaderLandingLeaves(landing: landing, paper: model.effectiveAppearance.shellBackgroundColor)
                        .id(landing.id)
                        .task {
                            try? await Task.sleep(for: .milliseconds(480))
                            if !Task.isCancelled, self.landing?.id == landing.id { self.landing = nil }
                        }
                }
                if !tools.quiet, model.state.isReady {
                    ReaderPageAccents(model: model, layout: tools, toolsVisible: chromeVisible)
                }
                readerDimmer
            }
            .frame(height: lectern?.upperHeight)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        }
        .coordinateSpace(.named("reader-spread-canvas"))
        .onGeometryChange(for: ReaderCanvasGeometry.self) {
            ReaderCanvasGeometry(size: $0.size, column: $0.hearthSideColumn(), fold: $0.hearthFold())
        } action: { geometry in
            canvasSize = geometry.size
            sideColumn = geometry.column
            var fold = geometry.fold
            #if DEBUG
            fold = fold ?? hinge.debugFold(canvas: geometry.size)
            #endif
            canvasFold = fold
        }
        .onChange(of: showsSpine, initial: true) { _, spread in
            model.setSpreadRequested(spread)
        }
        .onChange(of: showsPDFSpread(usesAccessibilityType: dynamicTypeSize.isAccessibilitySize), initial: true) { _, spread in
            model.setPDFSpread(spread)
        }
        .animation(reduceMotion ? nil : .smooth(duration: 0.3), value: showsSpine)
        .accessibilityIdentifier("reader-screen")
        #if DEBUG
        .overlay(alignment: .topLeading) {
            if let readerFontProbe {
                Text(readerFontProbe)
                    .font(.caption2)
                    .opacity(0.01)
                    .accessibilityIdentifier("reader-font-probe")
            }
        }
        #endif
    }

    private var markupDock: some View {
        let controller = model.annotationController
        return ReaderMarkupDock(
            isPenArmed: controller.isPenArmed, canUndo: controller.canUndo, canRedo: controller.canRedo,
            onTogglePen: { controller.isPenArmed.toggle() }, onUndo: controller.undo, onRedo: controller.redo
        )
    }

    private var readerChrome: some View {
        AnyView(readerStage)
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Reading page")
        .accessibilityIdentifier("reader-page-actions")
        .accessibilityAction(named: Text("Previous page")) { Task { await model.pageBackward() } }
        .accessibilityAction(named: Text("Next page")) { Task { await model.pageForward() } }
        .accessibilityAction(named: Text("Show reader controls")) { showReaderControls() }
        .overlay(alignment: .topTrailing) {
            if !chromeVisible, model.annotationController.isPenArmed {
                markupDock.padding(.trailing, 12)
            }
        }
        .overlay {
            if isEPUB && !model.isFixedLayoutBook {
                ReaderPassageLens(model: model, fraction: passagePreviewFraction)
                    .padding(.bottom, min(130, canvasSize.height * 0.2))
            } else if isPDF || isComicReader {
                ReaderPageLens(model: model, fraction: epubScrubProgress, comicIndex: comicScrubTargetIndex, hideFuture: isComicReader ? !model.appearance.previewFutureComicPages : hideFutureTitles)
                    .padding(.bottom, min(130, canvasSize.height * 0.2))
            }
        }
        .onChange(of: model.visiblePageRange) { old, new in
            guard let old, let new, old != new, model.state.isReady, !model.appearance.flatReferenceMode, tray == nil,
                  !model.isReadAloudMode, !isListenAlongActive, !model.readerLayoutInProgress,
                  !(isPDF ? model.appearance.pdfScrollEnabled : model.appearance.scrollEnabled),
                  old.upperBound + 1 == new.lowerBound || new.upperBound + 1 == old.lowerBound
            else { return }
            ReaderPaperSoundPlayer.shared.pageTurn()
        }
        .overlay {
            ReaderSceneWeatherGlimpse(glimpse: ReaderSceneAmbiencePlayer.shared.glimpse)
        }
        .overlay(alignment: .top) {
            if !tools.quiet && isEPUB && model.state.isReady {
                ReaderSceneSuggestionBanner(model: model)
                    .padding(.top, 64 + topChromeClearance)
            }
        }
        .overlay(alignment: .top) {
            if chromeVisible, model.state.isReady {
                topVeil
                    .transition(.opacity)
            }
        }
        .overlay(alignment: .bottom) {
            if let lectern = lecternHalves {
                lecternPanel
                    .frame(height: lectern.lowerHeight)
            } else if chromeVisible, model.state.isReady {
                bottomVeil
                    .transition(reduceMotion ? .opacity : .opacity.combined(with: .offset(y: 14)))
            }
        }
        .overlay(alignment: .topTrailing) {
            if chromeVisible, model.state.isReady, let column = chromeColumn {
                sideChrome(column: column)
                    .transition(.opacity)
            }
        }
        .overlay(alignment: .bottom) {
            if model.pendingSelection == nil || model.isReadAloudMode || model.annotationController.isPenArmed {
                floatingPills
                    .padding(.bottom, floatingPillsInset)
            }
        }
        .overlay(alignment: .top) {
            if model.isReadTogetherActive {
                ReaderTogetherBanner {
                    Task { await model.stopReadTogether() }
                }
                .padding(.top, (chromeVisible ? 64 : 8) + topChromeClearance)
                .transition(.move(edge: .top).combined(with: .opacity))
            }
        }
        .overlayPreferenceValue(ReaderNarrationControlsBoundsKey.self) { narrationBounds in
            if let selection = model.pendingSelection {
                annotateLayer(selection, narrationBounds: narrationBounds)
            }
        }
    }

    private var readerCanvas: some View {
        AnyView(readerChrome)
        .overlay {
            VolumeButtonNavigationCapture(
                isEnabled: model.appearance.volumeButtonsTurnPages && model.presentedIllustration == nil,
                onIncrease: { Task { await model.pageForward() } },
                onDecrease: { Task { await model.pageBackward() } }
            )
            .frame(width: 1, height: 1)
            .opacity(0.01)
        }
        .overlay {
            if model.presentedIllustration == nil {
                ReaderHardwareNavigationCapture(
                    isRightToLeft: model.isRightToLeftPageProgression,
                    keyboardEnabled: model.appearance.keyboardTurnsPages,
                    gameControllersEnabled: model.appearance.gameControllersTurnPages,
                    onForward: { Task { await model.pageForward() } },
                    onBackward: { Task { await model.pageBackward() } },
                    onPlace: confirmControllerPlace
                )
                .frame(width: 1, height: 1)
                .opacity(0.01)
            }
        }
        .overlay {
            if showsFullHeightTapZones {
                GeometryReader { geometry in
                    HStack(spacing: 0) {
                        Color.clear
                            .contentShape(Rectangle())
                            .frame(width: geometry.size.width * tools.edgeWidth)
                            .onTapGesture { performPageTap(at: 0) }
                        Color.clear
                            .allowsHitTesting(false)
                            .frame(maxWidth: .infinity)
                        Color.clear
                            .contentShape(Rectangle())
                            .frame(width: geometry.size.width * tools.edgeWidth)
                            .onTapGesture { performPageTap(at: 1) }
                    }
                }
            }
        }
        .overlay(alignment: .topTrailing) {
            if showsPageRibbon {
                ReaderSilkRibbon()
                    .fill(LinearGradient(colors: [hearth.ember, ambient], startPoint: .leading, endPoint: .trailing))
                    .frame(width: 16, height: 42)
                    .padding(.trailing, 28)
                    .transition(reduceMotion ? .identity : .move(edge: .top))
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            }
        }
        .animation(reduceMotion ? nil : .spring(duration: 0.38, bounce: 0.18), value: showsPageRibbon)
        .overlay(alignment: .top) {
            if let bookmarkToast {
                ReaderToast(message: bookmarkToast)
                    .padding(.top, 72 + topChromeClearance)
                    .transition(.move(edge: .top).combined(with: .opacity))
            }
        }
        .overlay(alignment: .top) {
            if let preview = model.pinchResizePreview {
                ReaderPinchResizeBadge(fontSize: preview)
                    .padding(.top, 72 + topChromeClearance)
                    .transition(reduceMotion ? .opacity : .scale(scale: 0.94).combined(with: .opacity))
            }
        }
        .overlay {
            if restReminder.isDue {
                ReaderRestPrompt(
                    minutes: restReminder.minutes,
                    colors: restPromptColors,
                    showsSettingsHint: restPromptShowsSettingsHint,
                    onOpenSettings: {
                        restReminder.dismiss()
                        showingRestReminderSettings = true
                    },
                    onDismiss: { restReminder.dismiss() }
                )
                .padding(.horizontal, 18)
                .transition(.scale(scale: 0.96).combined(with: .opacity))
            }
        }
        .overlay(alignment: nextSeriesPromptAlignment) {
            if let seriesContinuation, showsNextSeriesPrompt {
                ReaderSeriesContinuationCard(
                    plan: seriesContinuation, isComic: isComicBook(book), tint: ambient,
                    stop: comicContinuationStop(seriesContinuation),
                    onDismiss: dismissNextSeriesPrompt, onOpen: openNextIssue
                )
                .padding(.horizontal, 18)
                .padding(nextSeriesPromptPaddingEdge, 30)
                .transition(.move(edge: nextSeriesPromptTransitionEdge).combined(with: .opacity))
            }
        }
        .animation(reduceMotion ? nil : .smooth(duration: 0.25), value: chromeVisible)
        .animation(.smooth(duration: 0.25), value: model.pendingSelection != nil)
        .animation(.smooth(duration: 0.3), value: model.isReadTogetherActive)
        .animation(.smooth(duration: 0.25), value: bookmarkToast)
        .animation(.smooth(duration: 0.25), value: readAloudControlsVisible)
        .animation(.smooth(duration: 0.25), value: ttsControlsVisible)
        .animation(.smooth(duration: 0.28), value: showsNextSeriesPrompt)
        .animation(.smooth(duration: 0.3), value: restReminder.isDue)
        .animation(.smooth(duration: 0.2), value: model.pinchResizePreview != nil)
    }

    private var readerNavigation: some View {
        AnyView(readerCanvas)
        .sheet(
            item: Binding(
                get: { model.annotationController.editingAnnotation },
                set: { model.annotationController.editingAnnotation = $0 }
            )
        ) { annotation in
            ReaderAnnotationEditorSheet(
                annotation: annotation,
                onSave: { style, color, note in
                    model.annotationController.updateAnnotation(
                        annotation,
                        style: style,
                        colorHex: color,
                        note: note,
                        replaceNote: true
                    )
                    PlatformHaptics.impact(.light)
                },
                onRemove: { model.annotationController.removeAnnotation(annotation) }
            )
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            .hearthPresentationBackground()
            .enveEnvironment()
        }
        .sheet(isPresented: $showingListenAlongSettings) {
            NavigationStack {
                ScrollView {
                    VStack(alignment: .leading, spacing: 24) {
                        ReaderNarrationControls(model: model)
                        PassagePreparationCard(passages: profileSession.passageAlignment)
                    }
                    .padding(16)
                }
                .navigationTitle("Listen Along")
                .navigationBarTitleDisplayMode(.inline)
            }
            .presentationDragIndicator(.visible)
            .enveEnvironment()
        }
        .sheet(isPresented: $showingRestReminderSettings) {
            NavigationStack {
                RestReminderSettingsScreen(
                    appearance: Binding(get: { model.appearance }, set: { model.appearance = $0 })
                )
            }
            .enveEnvironment()
        }
        // Explicit captures avoid the reproduced iOS 17 sheet update loop.
        .sheet(item: $tray, onDismiss: { clubPassageQuery = nil }) { [model, ambient, book, clubPassageQuery] presented in
            Group {
                switch presented {
                case .contents:
                    ReaderContentsTray(model: model, ambient: ambient, profileSession: profileSession)
                case .appearance:
                    ReaderAppearanceTray(model: model)
                case .search:
                    ReaderSearchTray(model: model, initialQuery: clubPassageQuery)
                case .tts:
                    ReaderTTSSheet(model: model, linked: model.isLinkedReadAlongAvailable,
                                   onListen: { anchor in
                        tray = nil
                        listenFromHereTask?.cancel()
                        listenFromHereTask = Task { await listenFromHere(spoken: anchor) }
                    }) { model.startTTS() }
                case .readAloud:
                    ReaderReadAloudTray(model: model)
                case .export:
                    ReaderExportSheet(
                        book: book,
                        annotations: model.annotationController.annotations,
                        bookmarks: model.annotationController.bookmarks
                    )
                }
            }
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            .preferredColorScheme(model.preferredColorScheme)
            .enveEnvironment()
        }
        .sheet(item: $storyGuide) { context in
            StoryGuideSheet(context: context, chapters: model.tocEntries) { locator in
                model.navigateTo(locator: locator)
            }
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            .preferredColorScheme(model.preferredColorScheme)
            .hearthPresentationBackground()
            .enveEnvironment()
        }
        .fullScreenCover(item: $librarianConversation, onDismiss: showPendingLibrarianPassage) { conversation in
            LibrarianChatScreen(book: book, readerConversation: conversation) { citation in
                pendingLibrarianPassage = ReaderLibrarianPassage(citation: citation, conversation: conversation)
            }
            .enveEnvironment()
        }
        .sheet(item: $librarianPassage, onDismiss: finishLibrarianPassage) { passage in
            LibrarianPassageSheet(bookTitle: book.title, excerpt: passage.citation.excerpt) {
                librarianPassageExit = .book(passage.citation.locatorJSON)
            }
            .presentationDetents([.medium, .large])
            .presentationContentInteraction(.scrolls)
            .presentationDragIndicator(.visible)
            .preferredColorScheme(model.preferredColorScheme)
            .hearthPresentationBackground()
            .enveEnvironment()
        }
        .fullScreenCover(
            item: Binding(
                get: { model.presentedIllustration },
                set: { if $0 == nil { model.dismissIllustration() } }
            )
        ) { [model] illustration in
            ReaderImageViewer(
                illustration: illustration,
                backdrop: model.effectiveAppearance.theme == .eink ? .white : .black,
                onDismiss: { model.dismissIllustration() }
            )
            .preferredColorScheme(model.preferredColorScheme)
            .enveEnvironment()
        }
        .alert(
            "The librarian is away",
            isPresented: Binding(
                get: { librarianMessage != nil },
                set: { if !$0 { librarianMessage = nil } }
            )
        ) {
            Button("All right", role: .cancel) { librarianMessage = nil }
        } message: {
            Text(librarianMessage ?? "")
        }
        .alert(
            "Listen from here",
            isPresented: Binding(
                get: { listenFromHereMessage != nil },
                set: { if !$0 { listenFromHereMessage = nil } }
            )
        ) {
            if let cue = chapterCue {
                Button("Play chapter start · \(PlaybackTime.clock(cue.time))") {
                    listenFromHereTask?.cancel()
                    listenFromHereTask = Task {
                        await model.playChapterStart(index: cue.index, expectedTime: cue.time, audiobookID: cue.audiobookID)
                    }
                }
            }
            Button(chapterCue == nil ? "OK" : "Cancel", role: .cancel) { listenFromHereMessage = nil }
        } message: {
            Text(listenFromHereMessage ?? "")
        }
    }

    private var readerEditors: some View {
        readerNavigation
        .sheet(item: $noteDraft) { draft in
            ReaderNoteSheet(excerpt: draft.text) { note in
                saveNote(draft: draft, note: note)
            }
            .presentationDetents([.medium])
            .presentationDragIndicator(.visible)
            .preferredColorScheme(model.preferredColorScheme)
            .enveEnvironment()
        }
        .alert("Matched passage", isPresented: Binding(
            get: { listeningCue != nil }, set: { if !$0 { listeningCue = nil } }
        ), presenting: listeningCue) { cue in
            Button("Play here · \(PlaybackTime.clock(cue.time))") {
                guard linkedAudiobook?.stableId == cue.audiobookID else { return }
                listenFromHereTask?.cancel()
                listenFromHereTask = Task { await listenFromHere(spoken: cue.locator) }
            }
            Button("Cancel", role: .cancel) {}
        } message: { cue in
            Text(String((cue.locator.text.highlight ?? "").prefix(260)))
        }
        .sheet(isPresented: $showingPracticeBook) {
            ReaderPracticeBook(appearance: model.effectiveAppearance)
                .enveEnvironment(session: profileSession)
        }
        .sheet(isPresented: $showingClosingPage, onDismiss: {
            if showsClosingContinuation, seriesContinuation != nil { seriesPromptMode = .dismissed }
            celebratesFinish = false
        }) {
            ReaderClosingPage(
                book: book, defaults: profileSession.defaults, celebratesFinish: celebratesFinish,
                continuation: showsClosingContinuation ? seriesContinuation : nil,
                onDismissContinuation: dismissNextSeriesPrompt, onOpen: openNextIssue
            )
                .enveEnvironment(session: profileSession)
        }
        .sheet(isPresented: $showingPDFReflow) {
            PDFReflowReader(model: model).enveEnvironment(session: profileSession)
        }
        .sheet(item: $bookmarkDraft) { draft in
            ReaderNoteSheet(
                title: "Bookmark this spot",
                actionTitle: "Save Bookmark",
                excerpt: draft.context
            ) { note in
                saveBookmark(draft: draft, note: note)
            }
            .presentationDetents([.medium])
            .presentationDragIndicator(.visible)
            .preferredColorScheme(model.preferredColorScheme)
            .enveEnvironment()
        }
        .sheet(item: $defineRequest) { request in
            ReaderDefineSheet(
                term: request.term,
                vocabEntry: request.vocabEntry,
                initiallySaved: request.initialWrite != nil,
                offlineOnly: profileSession.preferences.loadPreferences().vocabOfflineOnly,
                librarianAllowed: profileSession.isOwner,
                onSaveWord: { model.annotationController.saveVocab($0) },
                onSaveCard: { entry, gloss, alreadySaved in
                    await request.initialWrite?.value
                    if !alreadySaved {
                        var card = entry
                        card.definitionSnapshot = gloss
                        await model.annotationController.saveVocab(card).value
                    }
                    if let gloss {
                        try await profileSession.bookStore.updateVocabDefinition(id: entry.id, definition: gloss, onlyIfMissing: false)
                    }
                }
            )
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            .preferredColorScheme(model.preferredColorScheme)
            .enveEnvironment()
        }
        .sheet(item: $wikipediaRequest) { request in
            ReaderWikipediaSheet(query: request.query)
                .presentationDragIndicator(.visible)
                .preferredColorScheme(model.preferredColorScheme)
                .enveEnvironment()
        }
        .modifier(ReaderTranslationPresenter(text: $translationText))
        .sheet(item: $bilingualPage) { page in
            bilingualSheet(page)
        }
        .modifier(StorytellerPositionPrompt(
            session: profileSession, book: model.state.isReady && !model.isPeeking ? book : nil,
            keep: keepStorytellerPosition, jump: jumpToStorytellerPosition
        ))
        .sheet(item: $progressConflict) { conflict in
            ReaderProgressConflictSheet(
                book: book,
                conflict: conflict,
                onKeepLocal: {
                    profileSession.sync.resolveEbookConflict(bookStableId: book.stableId, useServer: false)
                },
                onUseRemote: {
                    let serverLocator = conflict.serverLocator
                    profileSession.sync.resolveEbookConflict(bookStableId: book.stableId, useServer: true)
                    if let json = serverLocator, !json.isEmpty {
                        model.navigateTo(locatorJSON: json)
                    } else {
                        Task { await model.seek(toProgress: conflict.serverProgress) }
                    }
                }
            )
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            .preferredColorScheme(model.preferredColorScheme)
            .enveEnvironment()
        }
    }

    private var readerPlaybackObservers: some View {
        AnyView(readerEditors)
        .onReceive(model.ttsService.$highlightLocator.removeDuplicates()) { locator in
            model.applyTTSDecoration(locator)
        }
        .onReceive(
            model.ttsService.$followLocator
                .compactMap { $0 }
                .removeDuplicates()
                .throttle(for: .seconds(1), scheduler: RunLoop.main, latest: true)
        ) { locator in
            model.followTTSLocator(locator)
        }
        .onReceive(
            model.ttsService.$isPlaying
                .combineLatest(model.ttsService.$isPaused)
                .map { $0 || $1 }
                .removeDuplicates()
        ) { active in
            if active {
                if !ttsControlsPresentedForSession {
                    ttsControlsPresentedForSession = true
                    if tray == nil {
                        withAnimation(.smooth(duration: 0.35)) {
                            chromeVisible = false
                        }
                    }
                    if !ttsControlsVisible {
                        showTTSControls(autoHide: true)
                    }
                }
            } else {
                ttsControlsPresentedForSession = false
                hideTTSControls()
            }
        }
        .onChange(of: model.ttsService.downloadState(for: .kokoro), initial: true) { _, state in
            #if DEBUG
            guard debugRoute == "kokoroplayback", state == .ready, model.state.isReady else { return }
            startTTSPlaybackFixture()
            #endif
        }
        .preferredColorScheme(model.preferredColorScheme)
        // Hiding the status-bar column would repaginate the book on every chrome toggle.
        .statusBarHidden(!chromeVisible && !hinge.isKnown)
    }

    private func handleReadingProgress(_ previous: Double?, _ current: Double?) {
        guard !model.isPeeking, let current else { return }
        let distance = current - (previous ?? current)
        let turned = lastReadingJump == model.readingJump && distance > 0 &&
            distance <= max(0.02, 2.1 / Double(max(10, model.totalPages))) &&
            epubScrubProgress == nil && comicScrubTargetIndex == nil && !model.readerLayoutInProgress
        lastReadingJump = model.readingJump
        let finished = completionTracker.record(progress: current, movement: turned ? .pageTurn : .jump, at: .now)
        guard turned, let previous else { return }

        if let stop = readerClubStop, stop.pausesPlayback, previous < stop.fraction, current >= stop.fraction {
            pauseReadingAudio()
            PlatformHaptics.impact(.medium)
            AccessibilityNotification.Announcement("You reached your club stopping point").post()
        }
        let moments = ReaderCompletionMomentStore(defaults: profileSession.defaults)
        guard !showingClosingPage, !reachedGoal, !book.isComic, isReaderAtEnd,
              moments.shouldPresent(for: book, deliberateFinish: finished) else { return }
        chapterGoal = nil
        celebratesFinish = true
        showingClosingPage = true
    }

    private func pauseReadingAudio() {
        if model.overlayPlayer?.isPlaying == true { model.overlayPlayer?.pause() }
        if model.ttsService.isPlaying { model.ttsService.pause() }
        if isListenAlongNarrating { model.stopListenAlong() }
    }

    private var readerSessionObservers: some View {
        AnyView(readerPlaybackObservers)
        .onAppear(perform: beginSession)
        .onChange(of: model.currentProgress, initial: true, handleReadingProgress)
        .onChange(of: model.currentChapterIndex) { prior, next in
            guard let goal = chapterGoal, let prior, let next, prior == goal, next > goal else { return }
            chapterGoal = nil
            if next == goal + 1 { reachedGoal = true }
        }
        .task(id: shouldResolveSeries) {
            guard shouldResolveSeries, seriesContinuation == nil else { return }
            let plan = await SeriesContinuationSource.plan(for: book, engine: engine, session: profileSession)
            guard !Task.isCancelled, !profileSession.isRetired else { return }
            seriesContinuation = plan
        }
        // Tied to the offer being on screen: dismissing it or leaving the reader cancels the fetch.
        .task(id: showsNextSeriesPrompt && model.appearance.comicPrepareNextIssue) {
            guard showsNextSeriesPrompt, model.appearance.comicPrepareNextIssue, isComicBook(book),
                let plan = seriesContinuation,
                let next = plan.next, preparedNextIssueID != next.book.uniqueId
            else { return }
            preparedNextIssueID = next.book.uniqueId
            await SeriesContinuationSource.prepareOpeningPage(
                of: plan, after: book, optedIn: model.appearance.comicPrepareNextIssue, session: profileSession)
        }
        .onChange(of: isReaderAtEnd) { _, atEnd in
            if atEnd && chapterGoal != nil {
                chapterGoal = nil
                reachedGoal = true
            }
        }
        .confirmationDialog("You reached your chapter goal", isPresented: $reachedGoal, titleVisibility: .visible) {
            if model.overlayPlayer?.isPlaying == true || model.ttsService.isPlaying || isListenAlongNarrating {
                Button("Pause narration", action: pauseReadingAudio)
            }
            Button("Bookmark or add a note") { bookmarkDraft = makeBookmarkDraft(readAloud: model.isReadAloudMode) }
            Button("Keep reading", role: .cancel) {}
        }
        .onChange(of: restReminderInterval) { _, minutes in
            restReminder.update(minutes: minutes)
        }
        .onChange(of: restReminder.isDue) { _, isDue in
            guard isDue else { return }
            restPromptShowsSettingsHint = !model.appearance.restReminderIntroShown
            if restPromptShowsSettingsHint {
                model.appearance.restReminderIntroShown = true
                restReminder.keepPromptVisible()
            }
            PlatformHaptics.notification(.success)
            AccessibilityNotification.Announcement("Time to rest your eyes").post()
        }
        .onChange(of: colorScheme) { _, newValue in
            model.updateSystemColorScheme(newValue)
        }
        .onChange(of: model.pendingSelection != nil) { _, active in
            if active {
                withAnimation(.smooth) { chromeVisible = false }
            }
            if model.isReadAloudMode {
                showReadAloudControls(autoHide: !active)
            }
            if isListenAlongActive {
                showListenAlongControls(autoHide: !active)
            }
            if !active, ttsControlsVisible {
                showTTSControls(autoHide: true)
            }
        }
    }

    private var readerControlObservers: some View {
        readerSessionObservers
        .onChange(of: scenePhase) { _, phase in
            if phase == .active, model.isReadAloudMode {
                showReadAloudControls(autoHide: model.pendingSelection == nil)
            } else {
                readAloudControlsHideTask?.cancel()
            }
            if phase == .active, isListenAlongActive {
                showListenAlongControls(autoHide: model.pendingSelection == nil)
            } else if phase != .active {
                listenAlongControlsHideTask?.cancel()
            }
            if phase == .active, ttsControlsVisible {
                showTTSControls(autoHide: model.pendingSelection == nil)
            } else if phase != .active {
                ttsControlsHideTask?.cancel()
            }
        }
        .onChange(of: tools.quiet) { _, quiet in
            if quiet { chromeVisible = false }
        }
        .onChange(of: dock.side) { _, side in
            profileSession.defaults.set(side, forKey: "reader.dockSide")
        }
        .onChange(of: tray) { _, presented in
            guard presented == nil,
                !chromeVisible,
                isTTSActive
            else { return }
            showTTSControls(autoHide: true)
        }
        .onChange(of: model.state.isReady) { _, ready in
            guard ready else { return }
            #if DEBUG
            if [
                "ttsvoices", "kokorodownload",
            ].contains(debugRoute) {
                tray = .tts
            }
            if debugRoute == "kokoroplayback", model.ttsService.downloadState(for: .kokoro) == .ready {
                startTTSPlaybackFixture()
            }
            if !footnoteFixtureTriggered,
                ProcessInfo.processInfo.arguments.contains("--activate-first-footnote")
            {
                footnoteFixtureTriggered = true
                Task { await model.activateFirstFootnoteForTesting() }
            }
            if readerFontProbe == nil, ProcessInfo.processInfo.arguments.contains("--probe-reader-font") {
                probeOpenDyslexicFont()
            }
            if !readAloudFixtureTriggered,
                ProcessInfo.processInfo.arguments.contains("--exercise-read-aloud")
            {
                readAloudFixtureTriggered = true
                startReadAloudFixture(useTTS: false)
            }
            if !readAloudFixtureTriggered,
                ProcessInfo.processInfo.arguments.contains("--exercise-tts-play")
            {
                readAloudFixtureTriggered = true
                startReadAloudFixture(useTTS: true)
            }
            #endif
            withAnimation(reduceMotion || book.canonicalEbookProgress > 0 ? nil : .smooth) { chromeVisible = !tools.quiet }
        }
    }

    private var readerLifecycle: some View {
        readerControlObservers
        .onChange(of: model.linkedReadAlongStatus) {
            guard isListenAlongActive else { return }
            showListenAlongControls(autoHide: model.pendingSelection == nil)
        }
        .onReceive(profileSession.playback.composition.controller.snapshots) { (snapshot: PlaybackSnapshot) in
            // The subscription restarts on every render, so only a real change may reach the controls.
            let narrating = snapshot.isPlaying && snapshot.currentBook?.stableId == linkedAudiobook?.stableId
            if narrating != isListenAlongNarrating { isListenAlongNarrating = narrating }
        }
        .onChange(of: isListenAlongNarrating) {
            guard isListenAlongActive else { return }
            showListenAlongControls(autoHide: model.pendingSelection == nil)
        }
        .onChange(of: chromeVisible) { _, visible in
            guard !visible, isListenAlongActive else { return }
            showListenAlongControls(autoHide: model.pendingSelection == nil)
        }
        .onChange(of: isListenAlongActive) { _, active in
            if active {
                showListenAlongControls(autoHide: model.pendingSelection == nil)
            } else {
                listenAlongControlsHideTask?.cancel()
                listenAlongControlsVisible = false
            }
        }
        .onChange(of: model.isReadAloudMode) { _, active in
            if active {
                withAnimation(.smooth) { chromeVisible = false }
                showReadAloudControls(autoHide: model.pendingSelection == nil)
            } else {
                hideReadAloudControls()
            }
        }
        .onChange(of: model.state.isReady, initial: true) { _, ready in
            guard ready, let query = profileSession.clubs?.consumePassageSearch(for: book) else { return }
            clubPassageQuery = query
            tray = .search
        }
        .onDisappear(perform: endSession)
        .task {
            ambient = await AmbientColorStore(imageCache: profileSession.imageCache).resolve(for: book)
            #if DEBUG
            await startReadTogetherFixtureIfRequested()
            #endif
        }
    }

    #if DEBUG
    private func startReadTogetherFixtureIfRequested() async {
        guard ProcessInfo.processInfo.arguments.contains("-readerAutoReadTogether") else { return }
        for _ in 0..<120 {
            guard case .loading = model.state else { break }
            try? await Task.sleep(for: .milliseconds(500))
        }
        await model.startReadTogether()
    }

    private var debugRoute: String? {
        let arguments = ProcessInfo.processInfo.arguments
        guard let index = arguments.firstIndex(of: "-imagineScreen"),
            arguments.indices.contains(index + 1)
        else { return nil }
        return arguments[index + 1]
    }

    private func startReadAloudFixture(useTTS: Bool) {
        Task { @MainActor in
            func write(_ lines: [String]) {
                try? lines.joined(separator: "\n").write(
                    to: URL.documentsDirectory.appendingPathComponent("enve_read_aloud.txt"),
                    atomically: true,
                    encoding: .utf8
                )
            }

            let selection = model.readerEngineSelection
            write([
                "READ-ALOUD REPRO",
                "book: \(book.title)",
                "source: \(book.source.rawValue)",
                "epub3Features.hasMediaOverlay: \(String(describing: book.epub3Features?.hasMediaOverlay))",
                "detected media overlay: \(model.hasMediaOverlay)",
                "engine preferred/active: \(selection.preferred.rawValue)/\(selection.active.rawValue)",
                "mode: \(useTTS ? "tts" : "read-aloud")",
                "server locator: \(book.epubLocator ?? "nil")",
                "ebookProgress: \(String(describing: book.ebookProgress))",
                "state: pressing play…",
            ])

            if useTTS { model.startTTS() } else { model.toggleReadAloud() }

            var samples: [String] = []
            for tick in 0..<12 {
                try? await Task.sleep(for: .seconds(2))
                let time = model.overlayPlayer?.currentTime ?? -1
                let fragment = model.overlayPlayer?.currentFragmentId ?? "nil"
                samples.append("  t+\(tick * 2)s  audio=\(String(format: "%.2f", time))  fragment=\(fragment)")
            }

            let after = model.readerEngineSelection
            write(
                [
                    "READ-ALOUD REPRO",
                    "book: \(book.title)",
                    "source: \(book.source.rawValue)",
                    "epub3Features.hasMediaOverlay: \(String(describing: book.epub3Features?.hasMediaOverlay))",
                    "detected media overlay: \(model.hasMediaOverlay)",
                    "engine preferred/active: \(after.preferred.rawValue)/\(after.active.rawValue)",
                    "overlayPlayer: \(model.overlayPlayer == nil ? "nil" : "present")",
                    "isReadAloudMode: \(model.isReadAloudMode)",
                    "playing: \(String(describing: model.overlayPlayer?.isPlaying))",
                    "player time: \(String(describing: model.overlayPlayer?.currentTime))",
                    "tts playing/paused: \(model.ttsService.isPlaying)/\(model.ttsService.isPaused)",
                    "survived: yes",
                    "--- progression ---",
                ] + samples
            )
        }
    }

    private func startTTSPlaybackFixture() {
        guard !ttsPlaybackFixtureTriggered else { return }
        ttsPlaybackFixtureTriggered = true
        model.startTTS()
        guard ProcessInfo.processInfo.arguments.contains("--exercise-tts-navigation") else { return }
        Task { @MainActor in
            try? await Task.sleep(for: .seconds(3))
            await model.pageForward()
            try? await Task.sleep(for: .seconds(3))
            model.handleReaderDoubleTap(at: CGPoint(x: 196, y: 380))
        }
    }
    #endif

    @ViewBuilder
    private var content: some View {
        ZStack {
            readerPages
            ZStack {
                if !model.state.isReady, !openingFailed {
                    loadingView
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background(hearth.bg)
                        .transition(reduceMotion || book.canonicalEbookProgress > 0 ? .opacity : .modifier(
                            active: ReaderCoverOpening(open: true, reversed: model.isRightToLeftPageProgression),
                            identity: ReaderCoverOpening(open: false, reversed: model.isRightToLeftPageProgression)
                        ))
                }
            }
            .animation(reduceMotion || book.canonicalEbookProgress > 0 ? nil : .easeOut(duration: 0.36), value: model.state.isReady)
        }
    }

    private var openingFailed: Bool {
        if case .failed = model.state { return true }
        return false
    }

    @ViewBuilder
    private var readerPages: some View {
        switch model.state {
        case .loading, .readyEPUB, .readyFoliate:
            ZStack {
                if let adapter = model.activeReaderEngineAdapter {
                    ZStack {
                        ReaderEngineControllerBridge(
                            adapter: adapter,
                            onHighlight: {
                                withLiveSelection {
                                    model.annotationController.addAnnotationFromSelection(style: .highlight, colorHex: inkColor)
                                    PlatformHaptics.impact(.light)
                                }
                            },
                            onAnnotate: {
                                withLiveSelection {
                                    if let selection = adapter.currentSelection {
                                        model.pendingSelection = selection
                                        noteDraft = ReaderNoteDraft(text: selection.locator.text.highlight ?? "")
                                    }
                                }
                            },
                            onSelectionDismiss: {
                                dismissPendingSelection()
                            },
                            onDoubleTap: { point in
                                model.doubleTapHandler?(point)
                            },
                            isDoubleTapEnabled: model.isReadAloudMode
                                || model.isLinkedReadAlongRequested
                                || model.ttsService.isPlaying
                                || model.ttsService.isPaused,
                            allowsFoliatePageDrag: !model.appearance.scrollEnabled && model.liveCurlConfiguration == nil,
                            isSelectionActive: model.pendingSelection != nil,
                            isPinchResizeEnabled: isPinchResizeEnabled,
                            onPinchResize: { model.handlePinchResize($0) },
                            onPageDrag: { model.setPageDrag($0) }
                        )
                        .id(ObjectIdentifier(adapter.viewController))
                        .allowsHitTesting(model.state.isReady && !model.readerLayoutInProgress)
                        .ignoresSafeArea(edges: model.castingCanvasSize == nil ? .vertical : [])
                        .frame(width: model.castingCanvasSize?.width, height: model.castingCanvasSize?.height)
                        .scaleEffect(model.castingCanvasSize == nil ? 1 : 1.0 / 3.0)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)

                        if model.state.isReady, model.isReadTogetherActive {
                            ReaderCastingCover(model: model, bookTitle: book.title)
                        }
                    }
                }
            }
        case .readyPDF:
            if let controller = model.pdfController {
                GeometryReader { geometry in
                    // The PDF canvas extends through the status column; the fold is measured in the reader's safe area.
                    let bounds = geometry.frame(in: .named("reader-spread-canvas"))
                    let viewport = ReaderSpreadPolicy.pdfViewport(in: bounds, centeredOn: showsSpine ? canvasFold : nil)
                    PDFReaderBridge(controller: controller)
                        .onChange(of: model.appearance.pageTurnAnimation.usesCurl(
                            scrolling: model.appearance.pdfScrollEnabled, reduceMotion: reduceMotion
                        ), initial: true) { _, enabled in
                            model.configureInteractivePDFTurns(controller, enabled: enabled)
                        }
                        .onChange(of: model.isRightToLeftPageProgression, initial: true) { _, rtl in
                            controller.isRightToLeft = rtl
                        }
                        .frame(width: viewport.width, height: viewport.height)
                        .position(x: viewport.midX - bounds.minX, y: geometry.size.height / 2)
                }
                .ignoresSafeArea()
                .simultaneousGesture(pdfPageTurnGesture)
            }
        case .readyComic:
            ComicReaderBridge(
                pages: model.comicPages,
                pageData: { try await model.comicPageData(at: $0) },
                currentPageIndex: Binding(
                    get: { model.currentComicPageIndex },
                    set: { model.setComicPage($0) }
                ),
                layout: model.effectiveComicLayout,
                pageFit: model.appearance.comicPageFit,
                zoomEnabled: model.appearance.comicZoomEnabled,
                oneHandedZoom: model.appearance.comicOneHandedZoom,
                backgroundColor: model.appearance.comicBackgroundColor,
                spreadEnabled: model.appearance.comicLandscapeSpread,
                flatReference: model.appearance.flatReferenceMode,
                inspect: ComicInspectOptions(
                    holdToInspect: model.appearance.comicHoldToInspect,
                    showsOverviewMap: model.appearance.comicOverviewMap,
                    isLensPinned: comicLensPinned,
                    actualPixels: comicActualPixels
                ),
                contrastBoost: model.appearance.comicContrastBoost,
                onActualPixelsEnded: { comicActualPixels = false },
                // A page saved here is the one restored if the system ends the app for memory.
                onMemoryWarning: { if !model.isPeeking { model.saveProgress() } },
                onVisiblePageChange: { index in
                    model.setComicPage(index, shouldRecordStats: false)
                },
                onTap: { point, size in
                    handleTap(point, viewSize: size)
                }
            )
            .ignoresSafeArea()
        case .readyHTML(let webView):
            HTMLReaderBridge(webView: webView)
                .ignoresSafeArea()
        case .failed(let error):
            failedView(error)
        }
    }

    private var backdrop: some View {
        Group {
            if case .readyComic = model.state {
                model.appearance.comicBackgroundColor.swiftUIColor
            } else if model.state.isReady {
                Color(model.effectiveAppearance.shellBackgroundColor)
            } else {
                hearth.bg
            }
        }
        .ignoresSafeArea()
    }

    private var readerDimmer: some View {
        Color.black
            .opacity(max(0, 1 - model.appearance.brightness))
            .ignoresSafeArea()
            .allowsHitTesting(false)
    }

    private var loadingView: some View {
        VStack(spacing: 18) {
            if canvasSize.height > 520 && !dynamicTypeSize.isAccessibilitySize {
                CoverTile(book: book, width: min(154, canvasSize.height * 0.18), badges: false, featured: true)
                    .accessibilityHidden(true)
            }
            ProgressView()
                .tint(hearth.ember)
            Text(book.title)
                .font(.hearthBookTitle)
                .foregroundStyle(hearth.text)
                .multilineTextAlignment(.center)
            Text(book.isComic ? "Opening comic…" : "Opening book…")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
            ReaderCloseControl { dismiss in
                QuietButton(title: "Cancel", systemImage: "xmark") { dismiss() }
            }
            .padding(.top, 6)
        }
        .padding(.horizontal, 40)
    }

    private func failedView(_ error: Error) -> some View {
        VStack(spacing: 16) {
            Image(systemName: "book.closed")
                .font(.hearthUI(30))
                .foregroundStyle(hearth.ember)
            Text("This book wouldn't open.")
                .font(.hearthDisplay(22, weight: .semibold))
                .foregroundStyle(hearth.text)
            Text(readerOpenFailureMessage(error))
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .multilineTextAlignment(.center)
            EmberButton(title: "Try again", systemImage: "arrow.clockwise") { model.retryOpen() }
            ReaderCloseControl { dismiss in
                QuietButton(title: "Close") { dismiss() }
            }
                .padding(.top, 6)
        }
        .padding(.horizontal, 40)
    }

    private var topVeil: some View {
        ZStack(alignment: .top) {
            Group {
                if model.isPeeking {
                    ReaderCloseControl { dismiss in
                        Menu {
                            Button("Track from here") {
                                model.trackFromHere()
                                startTrackingSession()
                            }
                            Button("Discard and close") { dismiss() }
                        } label: {
                            Label("Peek", systemImage: "eye")
                                .font(.hearthUI(15))
                                .foregroundStyle(hearth.text)
                        }
                    }
                } else {
                    Overline(book.title)
                }
            }
                .multilineTextAlignment(.center)
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityLabel(model.isPeeking ? "Peek" : book.title)
                .padding(.horizontal, 16)
                .padding(.vertical, 13)
                .background {
                    HearthChromeBackground(
                        shape: .capsule,
                        fill: hearth.bgElevated,
                        stroke: hearth.hairline,
                        tint: hearth.bgElevated
                    )
                }
                .frame(minHeight: 44)
                .frame(maxWidth: 560)
                .padding(.horizontal, 76)
            if chromeColumn == nil {
                HStack {
                    Spacer()
                    closeButton
                }
                .padding(.trailing, 20)
            }
        }
        .padding(.top, 8 + topChromeClearance)
        .frame(maxWidth: .infinity)
    }

    private var closeButton: some View {
        ReaderCloseControl { dismiss in
            GlyphButton(systemImage: "xmark", label: "Close") {
                Task { @MainActor in
                    await model.saveProgressResolvingVisibleOverlay()
                    dismiss()
                }
            }
        }
    }

    private func sideChrome(column: SideColumn) -> some View {
        VStack(spacing: 10) {
            closeButton
            Spacer(minLength: 12)
            toolButtons(spacing: 10)
        }
        .padding(.top, column.statusBarBottom + 8)
        .padding(.bottom, 14)
        .frame(width: column.width)
        .frame(maxHeight: .infinity)
        .offset(x: column.width)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("reader-side-chrome")
    }

    private var chromeColumn: SideColumn? {
        guard hinge.isKnown, !isLectern, !dynamicTypeSize.isAccessibilitySize else { return nil }
        return sideColumn
    }

    private var topChromeClearance: CGFloat {
        chromeColumn?.topClearance ?? 0
    }

    private var isPDF: Bool {
        if case .readyPDF = model.state { return true }
        return false
    }

    private var readingMarks: [Bookmark] {
        model.annotationController.bookmarks.filter {
            $0.mediaType == .ebook && !$0.isRemotePlaceholder && (0...1).contains($0.position)
        }
    }

    private var showsPageRibbon: Bool {
        guard !chromeVisible, isEPUB || isPDF, let range = model.visiblePageRange else { return false }
        return readingMarks.contains { mark in
            if isPDF, let page = ReaderLocatorProgress.parsePDFLocator(mark.locator) {
                return range.contains(page + 1)
            }
            return model.isVisibleReadingMark(mark)
        }
    }

    private var readerClubStop: ClubReadingStop? {
        guard ClubReadingStop.isAvailable(to: profileSession), isEPUB || isPDF else { return nil }
        return ClubReadingStopStore.shared.stop(for: book.stableId, profileID: profileSession.profile.id)
    }

    private var passagePreviewFraction: Double? {
        guard let progress = epubScrubProgress, !hideFutureTitles,
              readerClubStop == nil else { return nil }
        return progress
    }

    private var readerPositionControls: some View {
        let progress = epubScrubProgress ?? model.currentProgress ?? 0
        let summary = epubScrubProgress.map { fraction in
            model.stripDestination(at: fraction) ?? model.positionSummaryText(atProgress: fraction)
        } ?? statusLine
        let conceal = hideFutureTitles && progress > (model.currentProgress ?? 0)
        return VStack(spacing: 0) {
            if (isEPUB || isPDF) && !(model.isReadAloudMode && model.overlayPlayer != nil) {
                ReaderPageStrip(
                    progress: progress, tint: ambient, ticks: ribbonTicks, flags: readingMarks,
                    held: heldPlace?.progress, reversed: model.stripReversed,
                    summary: summary ?? model.positionSummaryText(atProgress: progress),
                    destination: conceal || readerClubStop?.conceals(progress) == true ? nil : model.previewChapter(at: progress),
                    onScrub: { fraction in
                        landing = nil
                        epubScrubProgress = fraction
                    },
                    onCommit: { fraction in
                        chapterGoal = nil
                        PlatformHaptics.selection()
                        if isPDF { pdfReturn = model.stripPlace }
                        if isListenAlongActive, heldPlace == nil { heldPlace = model.stripPlace }
                        let delta = fraction - (model.currentProgress ?? 0)
                        let pages = Int((delta * Double(max(model.totalPages - 1, 1))).rounded())
                        if isPDF, abs(pages) == 1, model.visiblePageRange?.count == 1,
                           !model.appearance.pdfScrollEnabled, !reduceMotion {
                            Task {
                                if pages > 0 { await model.pageForward() } else { await model.pageBackward() }
                            }
                        } else {
                            if !reduceMotion {
                                landing = ReaderLanding(pages: pages, reversed: model.stripReversed,
                                                        scrolling: isPDF ? model.appearance.pdfScrollEnabled : model.appearance.scrollEnabled)
                            }
                            Task { await model.seek(toProgress: fraction) }
                        }
                    },
                    onFlag: { mark in
                        if isPDF { pdfReturn = model.stripPlace }
                        Task { await model.seekToBookmark(mark) }
                    },
                    onStep: { forward in
                        Task {
                            if forward { await model.pageForward() }
                            else { await model.pageBackward() }
                        }
                    },
                    clubStop: readerClubStop?.fraction, quiet: reduceMotion, live: model.liveReadingProgress
                )
            }
            if chapterGoal != nil, let minutes = model.minutesLeftInChapter {
                Label("Chapter goal · \(Self.minutesText(max(1, minutes))) left", systemImage: "target")
                    .font(.hearthCaption.monospacedDigit())
                    .foregroundStyle(hearth.text)
            }
            ReaderFooterCaption(
                statusLine: summary,
                chapterStatusLine: model.chapterPageSummaryText.flatMap { composedStatusLine(pages: $0) },
                isScrubbing: epubScrubProgress != nil
            )
            .padding(.horizontal, 18)
            .contextMenu {
                if ClubReadingStop.isAvailable(to: profileSession), isEPUB || isPDF {
                    Button(readerClubStop.map { "Club stop · \($0.label)" } ?? "Club stopping point", systemImage: "flag.checkered") {
                        showingClubStop = true
                    }
                }
            }
            .sheet(isPresented: $showingClubStop) {
                ClubReadingStopSheet(marks: model.clubChapterMarks, currentFraction: model.currentProgress ?? 0, initial: readerClubStop) {
                    ClubReadingStopStore.shared.set($0, for: book.stableId, profileID: profileSession.profile.id)
                }
                .preferredColorScheme(model.preferredColorScheme)
                .enveEnvironment()
            }

        }
        .padding(.horizontal, 8)
    }

    private var bottomControls: some View {
        VStack(spacing: 12) {
            if isComicReader {
                comicPositionControls
            } else {
                readerPositionControls
            }
            if let plan = seriesContinuation, isComicAtEnd, !model.isPeeking, !showsNextSeriesPrompt {
                QuietButton(title: "Next issue", systemImage: "arrow.forward.circle") {
                    if let next = plan.next, comicContinuationStop(plan) == nil {
                        openNextIssue(next.book)
                    } else {
                        seriesPromptMode = .requested
                    }
                }
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
            readAloudBar
            if isTTSActive {
                ReaderTTSControls(tts: model.ttsService, onSpeechSettings: { tray = .tts })
            }
            if let linkedAudiobook {
                ReaderListenAlongBar(
                    audiobook: linkedAudiobook, playback: profileSession.playback.composition.controller,
                    model: model, statusAction: listenAlongAction,
                    onSettings: { showingListenAlongSettings = true },
                    onListenFromPage: {
                        listenFromHereTask?.cancel()
                        listenFromHereTask = Task { await listenFromHere() }
                    }
                )
            }
            if isEPUB && (model.annotationController.canUndo || model.annotationController.canRedo) {
                markupDock
            }
            if chromeColumn == nil {
                toolButtons(spacing: 12)
                    .padding(.horizontal, 12)
                    .background(hearth.bgElevated.opacity(reduceTransparency ? 1 : tools.opacity), in: Capsule())
                    .overlay(Capsule().stroke(hearth.hairline))
                    .frame(maxWidth: .infinity, alignment: .center)
                    .padding(.horizontal, 12)
            }
        }
        .frame(maxWidth: 720)
    }

    @ViewBuilder
    private func toolButtons(spacing: CGFloat) -> some View {
        if chromeColumn != nil {
            VStack(spacing: spacing) { readerToolActions(labelLibrarian: false) }
        } else if showsLibrarian {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: spacing) { readerToolActions(labelLibrarian: true) }
                    .fixedSize(horizontal: true, vertical: false)
                HStack(spacing: min(spacing, 12)) { readerToolActions(labelLibrarian: false) }
            }
        } else {
            HStack(spacing: spacing) { readerToolActions(labelLibrarian: false) }
        }
    }

    private var orderedTools: [ReaderDockTool] {
        var policy = dock
        policy.side = toolSide
        let available = policy.tools(appearance: showsAppearance, search: isEPUB, librarian: showsLibrarian)
        return tools.order.isEmpty ? available : tools.orderedTools.filter { available.contains($0) }
    }

    private func readerToolGlyph(_ symbol: String) -> some View {
        Image(systemName: symbol)
            .font(.system(size: 17 * Hearth.visionFactor, weight: .semibold))
            .foregroundStyle(hearth.text)
            .frame(width: 44, height: 44)
            .background {
                HearthChromeBackground(
                    shape: .circle, fill: hearth.bgElevated,
                    stroke: hearth.hairline, tint: hearth.bgElevated
                )
            }
            .contentShape(Rectangle())
    }

    @ViewBuilder
    private func readerToolActions(labelLibrarian: Bool) -> some View {
        ForEach(orderedTools.filter { !tools.hidden.contains($0) }) { tool in
            switch tool {
            case .contents:
                if isEPUB || isPDF {
                    Menu {
                        Button("Reading journey", systemImage: "point.topleft.down.to.point.bottomright.curvepath") { showingJourney = true }
                        Button("Add bookmark", systemImage: "bookmark") { bookmarkDraft = makeBookmarkDraft(readAloud: false) }
                    } label: {
                        readerToolGlyph("list.bullet")
                    } primaryAction: {
                        presentTool(.contents, from: tool)
                    }
                    .accessibilityLabel("Contents")
                    .accessibilityShowsLargeContentViewer()
                    .keyboardShortcut("t", modifiers: [.command, .shift])
                } else {
                    GlyphButton(systemImage: "list.bullet", label: "Contents") { presentTool(.contents, from: tool) }
                        .keyboardShortcut("t", modifiers: [.command, .shift])
                }
            case .appearance:
                Menu {
                    Button("Reading controls", systemImage: "hand.tap") { editingToolbar = true }
                    Toggle("Distraction-free reading", isOn: $toolbarOptions.layout.quiet)
                } label: {
                    readerToolGlyph(isComicReader ? "slider.horizontal.3" : "textformat.size")
                } primaryAction: {
                    presentTool(.appearance, from: tool)
                }
                .accessibilityLabel(isComicReader ? "Comic settings" : "Appearance")
                .accessibilityShowsLargeContentViewer()
            case .search:
                GlyphButton(systemImage: "magnifyingglass", label: "Search") { presentTool(.search, from: tool) }
                    .keyboardShortcut("f", modifiers: .command)
            case .librarian:
                librarianControl(showLabel: labelLibrarian)
            }
        }
        if isComicReader {
            Menu {
                Toggle("Preview upcoming pages", isOn: $model.appearance.previewFutureComicPages)
            } label: {
                Image(systemName: "eye").frame(width: 44, height: 44)
            }
            .accessibilityLabel("Page previews")
        }
        if isComicReader {
            // Inspect lives under More so the compact bar keeps to page, issue, Display and More.
            Menu {
                comicInspectMenu
                toolbarMenu
            } label: {
                Image(systemName: "ellipsis").frame(width: 44, height: 44)
            }
            .accessibilityLabel("More")
        } else if isEPUB || isPDF || model.hasMediaOverlay {
            moreMenu
        }
    }

    private func presentTool(_ next: ReaderTray, from tool: ReaderDockTool) {
        dock.record(tool, defaults: profileSession.defaults)
        tray = next
    }

    @ViewBuilder
    private func librarianControl(showLabel: Bool) -> some View {
        if showLabel {
            Button {
                readerOpenLibrarian()
            } label: {
                Label("Librarian", systemImage: "books.vertical")
                    .font(.hearthUI(13, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .padding(.horizontal, 14)
                    .frame(minHeight: 44)
                    .background {
                        HearthChromeBackground(
                            shape: .capsule, fill: hearth.bgElevated,
                            stroke: hearth.hairline, tint: hearth.bgElevated
                        )
                    }
                    .contentShape(Capsule())
            }
            .buttonStyle(PressableStyle())
            .accessibilityIdentifier("Reader.Librarian")
        } else {
            GlyphButton(systemImage: "books.vertical", label: "Librarian") { readerOpenLibrarian() }
                .accessibilityIdentifier("Reader.Librarian")
        }
    }

    private var showsLibrarian: Bool {
        profileSession.isOwner && isEPUB && !model.isFixedLayoutBook
    }

    private var bottomVeil: some View {
        bottomControls
            .padding(.top, 30)
            .padding(.bottom, 14)
            .frame(maxWidth: .infinity)
            .background {
                // Floor keeps the scrubber and page label legible over text at the lowest chrome opacity.
                bottomVeilBackground.opacity(reduceTransparency || colorSchemeContrast == .increased ? 1 : 0.65 + 0.35 * tools.opacity)
            }
    }

    private var lecternPanel: some View {
        VStack(spacing: 14) {
            lecternPageTurns
            bottomControls
        }
        .padding(.top, 18)
        .padding(.bottom, 14)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background {
            Color(model.effectiveAppearance.shellBackgroundColor)
                .ignoresSafeArea(edges: [.horizontal, .bottom])
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Reading controls")
    }

    private var showsSpine: Bool {
        if case .readyPDF = model.state {
            return model.pdfLayout.twoPageEnabled && showsPDFSpread(usesAccessibilityType: false)
        }
        return showsEPUBSpine
    }

    private var showsEPUBSpine: Bool {
        isEPUB
            && ReaderSpreadPolicy.showsSpine(
                canvas: canvasSize,
                columnMode: model.appearance.columnMode,
                scrollEnabled: model.appearance.scrollEnabled,
                isFixedLayout: model.isFixedLayoutBook,
                usesAccessibilityType: dynamicTypeSize.isAccessibilitySize
            )
    }

    private func showsPDFSpread(usesAccessibilityType: Bool) -> Bool {
        guard case .readyPDF = model.state else { return false }
        return ReaderSpreadPolicy.showsPDFSpread(
            canvas: canvasSize, fold: canvasFold, scrollEnabled: model.appearance.pdfScrollEnabled,
            usesAccessibilityType: usesAccessibilityType
        )
    }

    // The left button always turns towards the left page, so a right-to-left book swaps the labels, not the glyphs.
    private var lecternPageTurns: some View {
        let isRightToLeft = model.isRightToLeftPageProgression
        return HStack(spacing: 28) {
            GlyphButton(systemImage: "chevron.left", size: 56, glyphSize: 19, label: isRightToLeft ? "Next page" : "Previous page") {
                turnPageFromLeftEdge()
            }
            GlyphButton(systemImage: "chevron.right", size: 56, glyphSize: 19, label: isRightToLeft ? "Previous page" : "Next page") {
                turnPageFromRightEdge()
            }
        }
        .accessibilityIdentifier("lectern-page-turns")
    }

    private var lecternHalves: FoldLine.Halves? {
        guard model.state.isReady, !dynamicTypeSize.isAccessibilitySize else { return nil }
        return ReaderSpreadPolicy.lecternHalves(canvas: canvasSize, pose: hinge.pose(for: canvasSize), fold: canvasFold)
    }

    private var isLectern: Bool { lecternHalves != nil }

    private var floatingPillsInset: CGFloat {
        if let lectern = lecternHalves {
            return canvasSize.height - lectern.upperHeight + 12
        }
        guard chromeVisible else { return 36 }
        return isTTSActive ? 228 : 172
    }

    /// Paused TTS is kept while Listen Along is on, but only the selected source shows its transport.
    private var isTTSActive: Bool {
        (model.ttsService.isPlaying || model.ttsService.isPaused) && !model.isLinkedReadAlongRequested
    }

    @ViewBuilder
    private var bottomVeilBackground: some View {
        if shellNavigationStyle == .liquidGlass {
            HearthChromeBackground(
                shape: .rounded(28),
                fill: hearth.bg,
                stroke: hearth.hairline,
                tint: ambient,
                interactive: false,
                shadow: true
            )
            .padding(.horizontal, 12)
            .padding(.bottom, 6)
        } else {
            LinearGradient(
                stops: [
                    .init(color: .clear, location: 0),
                    .init(color: hearth.bg.opacity(0.85), location: 0.12),
                    .init(color: hearth.bg, location: 0.24),
                    .init(color: hearth.bg, location: 1),
                ],
                startPoint: .top,
                endPoint: .bottom
            )
            .padding(.top, -24)
            .ignoresSafeArea(edges: [.horizontal, .bottom])
            .allowsHitTesting(false)
        }
    }

    @ViewBuilder
    private var comicPositionControls: some View {
        if comicPageTotal > 0 {
            let extent = Double(max(1, comicPageTotal - 1))
            ReaderPageStrip(
                progress: Double(comicScrubTargetIndex ?? comicCurrentPageIndex) / extent,
                tint: ambient, ticks: [], flags: readingMarks, held: nil,
                reversed: model.isRightToLeftPageProgression, summary: comicStatusLine, destination: nil,
                onScrub: { fraction in
                    comicScrubTargetIndex = fraction.map { Int(($0 * extent).rounded()) }
                },
                onCommit: { fraction in
                    PlatformHaptics.selection()
                    model.setComicPage(Int((fraction * extent).rounded()))
                },
                onFlag: { mark in Task { await model.seekToBookmark(mark) } },
                onStep: { forward in
                    Task {
                        if forward { await model.pageForward() } else { await model.pageBackward() }
                    }
                },
                isComic: true, quiet: reduceMotion
            )

            Text(comicStatusLine)
                .font(.hearthUI(13, weight: .medium).monospacedDigit())
                .foregroundStyle(hearth.textSecondary)
                .lineLimit(1)
        }
    }

    private var readAloudBar: AnyView {
        // Keep the inactive overlay's generic tree off the reader's main-thread stack.
        guard model.isReadAloudMode, let player = model.overlayPlayer else {
            return AnyView(EmptyView())
        }
        return AnyView(
            ReaderReadAloudBar(
                model: model,
                player: player,
                onBookmark: { bookmarkDraft = makeBookmarkDraft(readAloud: true) },
                onSettings: { tray = .readAloud },
                onStop: { model.toggleReadAloud() }
            )
            .padding(.horizontal, 16)
            .transition(.move(edge: .bottom).combined(with: .opacity))
        )
    }

    // The toolbar route to everything the hold gesture and pinch offer, for readers who cannot hold or pinch.
    @ViewBuilder
    private var comicInspectMenu: some View {
        Section("Inspect") {
            if model.effectiveComicLayout != .scroll {
                Toggle(isOn: $comicLensPinned) { Label("Magnifier", systemImage: "magnifyingglass") }
                Toggle(isOn: $comicActualPixels) { Label("Actual pixels", systemImage: "square.grid.3x3") }
            }
            Toggle(isOn: $model.appearance.comicOverviewMap) { Label("Page overview", systemImage: "map") }
            Toggle(isOn: $model.appearance.comicContrastBoost) {
                Label("Stronger contrast", systemImage: "circle.lefthalf.filled")
            }
        }
    }

    @ViewBuilder
    private var toolbarMenu: some View {
        ForEach(orderedTools.filter { tools.hidden.contains($0) }) { tool in
            Button(tool.title, systemImage: tool.icon) {
                switch tool {
                case .contents: presentTool(.contents, from: tool)
                case .appearance: presentTool(.appearance, from: tool)
                case .search: presentTool(.search, from: tool)
                case .librarian: readerOpenLibrarian()
                }
            }
        }
        Button("Reading controls", systemImage: "hand.tap") { editingToolbar = true }
    }

    private var moreMenu: some View {
        Menu {
            if isEPUB {
                Button {
                    Task {
                        if model.isReadTogetherActive {
                            await model.stopReadTogether()
                        } else {
                            await model.startReadTogether()
                        }
                    }
                } label: {
                    Label(
                        model.isReadTogetherActive ? "Stop reading on Apple TV" : "Read together on Apple TV",
                        systemImage: model.isReadTogetherActive ? "appletv.fill" : "appletv"
                    )
                }
                Divider()
                Button {
                    tray = .export
                } label: {
                    Label("Export notes", systemImage: "square.and.arrow.up")
                }
            }
            if model.isLinkedReadAlongAvailable {
                Button("Preview listening time", systemImage: "waveform") {
                    listenFromHereTask?.cancel()
                    listenFromHereTask = Task { await listenFromHere(preview: true) }
                }
                Button("Listen Along settings", systemImage: "slider.horizontal.3") {
                    showingListenAlongSettings = true
                }
                Button {
                    listenFromHereTask?.cancel()
                    listenFromHereTask = Task { await listenFromHere() }
                } label: {
                    Label("Listen from here", systemImage: "text.line.first.and.arrowtriangle.forward")
                }
                Button {
                    model.toggleLinkedReadAlong()
                } label: {
                    Label(model.isLinkedReadAlongRequested ? "Stop Listen Along" : "Listen Along", systemImage: "headphones")
                }
            }
            if model.hasMediaOverlay {
                Button {
                    tray = .readAloud
                } label: {
                    Label("Read Aloud settings", systemImage: "slider.horizontal.3")
                }
                Button {
                    model.toggleReadAloud()
                } label: {
                    Label(model.isReadAloudMode ? "Stop Read Aloud" : "Read Aloud", systemImage: "waveform")
                }
                if book.isStorytellerReadAloud, !model.isPeeking {
                    ReaderCloseControl { dismiss in
                        Button("Switch to listening", systemImage: "headphones") {
                            Task {
                                if model.overlayPlayer?.isPlaying == true { model.toggleReadAloudPlayback() }
                                await model.saveProgressResolvingVisibleOverlay()
                                guard !profileSession.isRetired, !model.isPeeking else { return }
                                switchToNarration = true
                                dismiss()
                            }
                        }
                    }
                }
            }
            if isEPUB {
                Button {
                    tray = .tts
                } label: {
                    Label("Read to me", systemImage: "speaker.wave.2")
                }
                if ReaderTranslationSupport.current == .bilingual {
                    Button {
                        guard !openingBilingual else { return }
                        openingBilingual = true
                        Task {
                            defer { openingBilingual = false }
                            bilingualSelection = false
                            bilingualPage = await model.bilingualPage() ?? BilingualPage(text: "")
                        }
                    } label: {
                        Label("Bilingual reading", systemImage: "translate")
                    }
                    .disabled(openingBilingual)
                }
            }
            Picker("Reader tools", selection: Binding(
                get: { toolSide },
                set: { side in
                    if tools.hand != .automatic { toolbarOptions.layout.reach(.automatic) }
                    dock.side = side
                }
            )) {
                Text("Right").tag(1)
                Text("Center").tag(0)
                Text("Left").tag(-1)
            }
            Button("Reading journey", systemImage: "point.topleft.down.to.point.bottomright.curvepath") { showingJourney = true }
            toolbarMenu
            Toggle("Hide upcoming chapter titles", isOn: $hideFutureTitles)
            Button("Practice book", systemImage: "book.pages") { showingPracticeBook = true }
            if isEPUB, !model.isFixedLayoutBook, model.spreadRequested {
                Toggle("Start chapters on a new spread", isOn: $model.appearance.startChaptersOnSpread)
            }
            if isEPUB || isPDF || isComicReader {
                Toggle("Flat reference mode", isOn: $model.appearance.flatReferenceMode)
            }
            Button("Hold my place", systemImage: "pin") {
                if let place = model.stripPlace {
                    heldPlace = place
                    showBookmarkToast("Place saved in Reading journey")
                }
            }
            .keyboardShortcut("h", modifiers: [.command, .shift])
            if isReaderAtEnd || profileSession.defaults.object(forKey: "reader.reflection.\(book.stableId)") != nil {
                Button("Closing thoughts", systemImage: "book.closed") { showingClosingPage = true }
            }
            if isEPUB, let index = model.currentChapterIndex, !isReaderAtEnd {
                let estimate = model.minutesLeftInChapter.flatMap { $0 > 0 ? " · \($0) min" : nil } ?? ""
                Button(chapterGoal == nil ? "Finish this chapter\(estimate)" : "Cancel chapter goal", systemImage: "target") {
                    chapterGoal = chapterGoal == nil ? index : nil
                    showBookmarkToast(chapterGoal == nil ? "Chapter goal cleared" : "We’ll check in at the end of this chapter")
                }
            }
            if isPDF {
                Button("Reflow PDF", systemImage: "text.alignleft") { showingPDFReflow = true }
            }
            if isEPUB, ReaderStoryLinks.index(in: model.readerPublication) != nil {
                Button("Links and media", systemImage: "link") { showingStoryLinks = true }
            }
            if isEPUB, !model.isFixedLayoutBook {
                Button(model.annotationController.isPenArmed ? "Put highlighter away" : "Use highlighter", systemImage: "highlighter") {
                    model.annotationController.isPenArmed.toggle()
                    if model.annotationController.isPenArmed { chromeVisible = false }
                }
                Button("Markup settings", systemImage: "paintpalette") { editingMarkup = true }
            }
        } label: {
            Image(systemName: "ellipsis")
                .font(.hearthUI(17, weight: .semibold))
                .foregroundStyle(hearth.text)
                .frame(width: 44, height: 44)
                .accessibilityLabel("More reader options")
                .accessibilityIdentifier("Reader.MoreMenu")
                .background {
                    HearthChromeBackground(
                        shape: .circle,
                        fill: hearth.bgElevated,
                        stroke: hearth.hairline,
                        tint: hearth.bgElevated
                    )
                }
        }
        .menuOrder(.fixed)
        .accessibilityLabel("More")
    }

    private var isEPUB: Bool {
        switch model.state {
        case .readyEPUB, .readyFoliate: true
        default: false
        }
    }

    private var isComicReader: Bool {
        if case .readyComic = model.state { return true }
        return model.isComicBook && !model.comicPages.isEmpty
    }

    private var isPinchResizeEnabled: Bool {
        isEPUB && !model.isFixedLayoutBook && model.castingCanvasSize == nil
    }

    private var showsAppearance: Bool {
        switch model.state {
        case .readyEPUB, .readyFoliate, .readyPDF, .readyComic: return true
        default: return false
        }
    }

    private var statusLine: String? {
        composedStatusLine(pages: model.pageSummary(printed: tools.showPrintedPages))
    }

    private func composedStatusLine(pages: String?) -> String? {
        var parts: [String] = []
        if let pages {
            parts.append(pages)
        }
        if let minutes = model.minutesLeftInChapter, minutes > 0 {
            parts.append("\(Self.minutesText(minutes)) left in chapter")
        } else if let minutes = model.minutesLeftInBook, minutes > 0 {
            parts.append("\(Self.minutesText(minutes)) left in the book")
        }
        parts.append(model.percentSummaryText)
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private var comicPageTotal: Int {
        max(model.totalPages, model.comicPages.count)
    }

    private var comicCurrentPageIndex: Int {
        let maxIndex = max(0, comicPageTotal - 1)
        return min(max(0, model.currentComicPageIndex), maxIndex)
    }

    private var comicStatusLine: String {
        let preview = comicScrubTargetIndex.map { model.comicSpread(at: $0) }
        let pages = preview.map { ($0.lowerBound + 1)...($0.upperBound + 1) } ?? model.visiblePageRange
        if let spread = pages, spread.count > 1, spread.upperBound <= comicPageTotal {
            let progress = Double(spread.upperBound - 1) / Double(max(comicPageTotal - 1, 1))
            return "Pages \(spread.lowerBound)–\(spread.upperBound) of \(comicPageTotal) · \(Int(progress * 100))%"
        }
        let displayIndex = min(max(0, comicScrubTargetIndex ?? comicCurrentPageIndex), max(0, comicPageTotal - 1))
        let progress = comicPageTotal > 1 ? Double(displayIndex) / Double(comicPageTotal - 1) : 1
        return "Page \(displayIndex + 1) of \(comicPageTotal) · \(Int(progress * 100))%"
    }

    private var isComicAtEnd: Bool {
        comicPageTotal > 0 && max(comicCurrentPageIndex, model.lastVisibleComicPageIndex) >= comicPageTotal - 1
    }

    private var shouldResolveSeries: Bool {
        guard !model.isPeeking, model.appearance.showNextSeriesPrompt || isComicBook(book) else { return false }
        return isReaderAtEnd || (model.currentProgress ?? book.canonicalEbookProgress) >= ReaderCompletionTracker.finalStretch
    }

    private var showsClosingContinuation: Bool {
        guard !model.isPeeking, isReaderAtEnd else { return false }
        switch seriesPromptMode {
        case .automatic: return model.appearance.showNextSeriesPrompt && completionTracker.reachedEndDeliberately
        case .requested: return true
        case .dismissed: return false
        }
    }

    private var showsNextSeriesPrompt: Bool {
        showsClosingContinuation && seriesContinuation != nil && !showingClosingPage && !reachedGoal
    }

    private var nextSeriesPromptAlignment: Alignment {
        model.appearance.nextSeriesPromptPlacement == .top ? .top : .bottom
    }

    private var nextSeriesPromptPaddingEdge: Edge.Set {
        model.appearance.nextSeriesPromptPlacement == .top ? .top : .bottom
    }

    private var nextSeriesPromptTransitionEdge: Edge {
        model.appearance.nextSeriesPromptPlacement == .top ? .top : .bottom
    }

    private var isReaderAtEnd: Bool {
        if isComicBook(book) {
            return isComicAtEnd
        }
        return (model.currentProgress ?? book.canonicalEbookProgress) >= 0.985
    }

    private var showsFullHeightTapZones: Bool {
        // EPUB engines already route taps; overlaying them intercepts native text selection.
        !chromeVisible
            && !isEPUB
            && model.state.isReady
            && model.appearance.tapEdgesTurnPages
            && model.pendingSelection == nil
            && !model.isReadAloudMode
            // The pinned magnifier has to reach lettering under the edge zones; comic pages route their own taps.
            && !(isComicReader && comicLensPinned)
    }

    private func turnPageFromLeftEdge() {
        Task {
            if model.isRightToLeftPageProgression {
                await model.pageForward()
            } else {
                await model.pageBackward()
            }
        }
    }

    private func turnPageFromRightEdge() {
        Task {
            if model.isRightToLeftPageProgression {
                await model.pageBackward()
            } else {
                await model.pageForward()
            }
        }
    }

    private static func minutesText(_ minutes: Int) -> String {
        minutes >= 60 ? "\(minutes / 60)h \(minutes % 60)m" : "\(minutes) min"
    }

    private var ribbonTicks: [Double] {
        guard isEPUB else { return [] }
        let ticks = Array(Set(model.tocTickProgressions)).sorted()
        return ticks.count <= 60 ? ticks : []
    }

    @ViewBuilder
    private var floatingPills: some View {
        VStack(spacing: 10) {
            if (heldPlace != nil || pdfReturn != nil || model.linkReturnLocatorJSON != nil) && epubScrubProgress == nil {
                linkReturnPill
            }
            if model.linkedReadAlongStatus == .browsing, epubScrubProgress == nil {
                Button {
                    model.resumeLinkedReadAlong()
                } label: {
                    let clock = profileSession.playback.composition.controller.snapshot.position
                    Label("Follow audio · \(PlaybackTime.clock(clock))", systemImage: "headphones")
                        .font(.hearthUI(14, weight: .semibold).monospacedDigit())
                        .foregroundStyle(hearth.text)
                        .padding(.horizontal, 16)
                        .frame(minHeight: 44)
                        .background(hearth.bgElevated, in: Capsule())
                }
                .buttonStyle(.plain)
                .keyboardShortcut("l", modifiers: [.command, .shift])
            }
            if !chromeVisible, listenAlongControlsVisible, isListenAlongActive, let linkedAudiobook {
                ReaderListenAlongPill(
                    playback: profileSession.playback.composition.controller, audiobook: linkedAudiobook, model: model,
                    statusAction: listenAlongAction,
                    onBookmark: { bookmarkDraft = makeBookmarkDraft(readAloud: false) },
                    onShowControls: { showReaderControls() }
                )
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
            if !chromeVisible, readAloudControlsVisible, model.isReadAloudMode, model.overlayPlayer != nil {
                ReaderNarratePill(
                    model: model,
                    onBookmark: { bookmarkDraft = makeBookmarkDraft(readAloud: true) },
                    onPlaybackToggle: { showReadAloudControls(autoHide: model.pendingSelection == nil) },
                    onMore: { showDetailedReadAloudControls() }
                )
                .anchorPreference(key: ReaderNarrationControlsBoundsKey.self, value: .bounds) { $0 }
            }
            if !chromeVisible, !isLectern, ttsControlsVisible, isTTSActive {
                ReaderTTSControls(
                    tts: model.ttsService,
                    onInteraction: { showTTSControls(autoHide: true) },
                    onSpeechSettings: { tray = .tts },
                    onShowReaderControls: { showReaderControls() }
                )
            }
        }
        .animation(.smooth(duration: 0.3), value: model.isReadAloudMode)
        .animation(.smooth(duration: 0.25), value: model.linkReturnLocatorJSON != nil)
    }

    private var listenAlongAction: ReaderListenAlongAction? {
        typealias Action = ReaderListenAlongAction
        switch model.linkedReadAlongRemedy {
        case .resumeFollowing:
            return Action(title: "Back to narration", systemImage: "text.line.first.and.arrowtriangle.forward") { model.resumeLinkedReadAlong() }
        case .play:
            return Action(title: "Play", systemImage: "play.fill") { model.resumeLinkedAudiobook() }
        case .download:
            return Action(title: "Download", systemImage: "arrow.down.circle") { model.downloadLinkedAudiobook() }
        case .storyAlignSettings:
            return Action(title: "Listen Along Settings", systemImage: "gearshape") { showingListenAlongSettings = true }
        case .appSettings:
            return Action(title: "Open Settings", systemImage: "gear") {
                if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
            }
        case .retry:
            return Action(title: "Try again", systemImage: "arrow.clockwise") { model.retryLinkedReadAlong() }
        case nil:
            return nil
        }
    }

    private func listenFromHere(at point: CGPoint? = nil, spoken: Locator? = nil, preview: Bool = false) async {
        chapterCue = nil
        switch await model.listenFromHere(at: point, spoken: spoken, preview: preview) {
        case .preview(let locator, let time, let id):
            listeningCue = ListeningCue(locator: locator, time: time, audiobookID: id)
        case .started:
            if let spoken { model.highlightHandoff(spoken) }
        case .cancelled:
            break
        case .notSpoken:
            listenFromHereMessage = "This text isn’t narrated. Choose a nearby sentence. Playback has not moved."
        case .ambiguous:
            listenFromHereMessage = "This passage appears more than once nearby, so Enve did not move playback."
        case .noMatch(let reason):
            guard !Task.isCancelled else { return }
            if let audio = linkedAudiobook, let index = model.currentChapterIndex,
               let time = profileSession.playback.linker.audiobookTimeForEbookChapter(index, ebook: book) {
                chapterCue = ChapterCue(index: index, time: time, audiobookID: audio.stableId)
                listenFromHereMessage = "Chapter match only. Enve couldn’t match this sentence. Start at the beginning of the linked chapter in \(audio.title)?"
            } else {
                listenFromHereMessage = reason
            }
        }
    }

    private var storytellerPlace: ClassicReaderModel.HeldPlace? {
        if model.isReadAloudMode, let timeline = model.narrationTimeline, let player = model.overlayPlayer {
            let time = player.currentTime
            if let locator = timeline.textLocatorJSONString(
                clipIndex: player.currentClipIndex, audioTime: time, isNarration: true
            ) {
                return ClassicReaderModel.HeldPlace(locator: locator, progress: timeline.readingProgression(atAudioTime: time))
            }
        }
        return model.stripPlace
    }

    private func keepStorytellerPosition() {
        guard !model.isPeeking, let place = storytellerPlace else { return }
        let now = Date()
        Task {
            guard !profileSession.isRetired, profileSession.progress.syncProgressToServer else { return }
            _ = try? await profileSession.playback.storytellerPositions.submit(
                book: book, locatorJSON: place.locator, observedAt: now
            )
        }
    }

    private func jumpToStorytellerPosition(_ position: StorytellerSyncedPosition) async -> Bool {
        guard let place = storytellerPlace, !model.isPeeking else { return false }
        if model.isReadAloudMode {
            guard let target = model.narrationTimeline?.resolveEPUB3Locator(locatorJSON: position.locatorJSON)
            else { return false }
            heldPlace = place
            model.seekReadAloud(toTime: target.audioTime)
            return true
        }
        var locator = position.locatorJSON
        if let timeline = model.narrationTimeline,
            let target = timeline.resolveEPUB3Locator(locatorJSON: locator),
            let text = timeline.textLocatorJSONString(clipIndex: target.clipIndex, audioTime: target.audioTime) {
            locator = text
        }
        let target = ClassicReaderModel.HeldPlace(locator: locator, progress: position.progression)
        guard await model.restoreStripPlace(target) else { return false }
        heldPlace = place
        return true
    }

    private var linkReturnPill: some View {
        HStack(spacing: 0) {
            Button {
                PlatformHaptics.selection()
                if let place = heldPlace ?? pdfReturn {
                    Task {
                        if await model.restoreStripPlace(place) {
                            if book.isStorytellerReadAloud, model.isReadAloudMode,
                                let target = model.narrationTimeline?.resolveEPUB3Locator(locatorJSON: place.locator)
                            {
                                model.seekReadAloud(toTime: target.audioTime)
                            }
                            heldPlace = nil
                            pdfReturn = nil
                        } else {
                            showBookmarkToast("Couldn’t return to that place")
                        }
                    }
                } else {
                    Task { await model.returnFromLinkJump() }
                }
            } label: {
                Label(heldPlace.map { "Return · \($0.progress.formatted(.percent.precision(.fractionLength(0))))" } ?? "Back to reading", systemImage: "arrow.uturn.backward")
                    .font(.hearthUI(14, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .padding(.leading, 16)
                    .padding(.trailing, 8)
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .keyboardShortcut("r", modifiers: [.command, .shift])
            Button {
                heldPlace = nil
                pdfReturn = nil
                model.dismissLinkReturn()
            } label: {
                Image(systemName: "xmark")
                    .font(.hearthUI(12, weight: .semibold))
                    .foregroundStyle(hearth.textSecondary)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityLabel("Stay here")
        }
        .background {
            HearthChromeBackground(
                shape: .capsule,
                fill: hearth.bgElevated,
                stroke: hearth.hairline,
                tint: hearth.bgElevated,
                shadow: true
            )
        }
        .transition(.move(edge: .bottom).combined(with: .opacity))
    }

    private func annotateLayer(
        _ selection: ReaderSelectionSnapshot,
        narrationBounds: Anchor<CGRect>?
    ) -> some View {
        GeometryReader { geo in
            ReaderAnnotateBar(
                onMark: { tool in annotateLiveSelection(style: tool.style, colorHex: tool.colorHex) },
                onNote: {
                    withLiveSelection {
                        let current = currentEPUBSelection(fallback: selection)
                        noteDraft = ReaderNoteDraft(text: current.locator.text.highlight ?? "")
                    }
                },
                onCopy: { withLiveSelection { copySelection(currentEPUBSelection(fallback: selection)) } },
                onDefine: { withLiveSelection { handleDefine() } },
                onTranslate: { withLiveSelection { handleTranslate(currentEPUBSelection(fallback: selection)) } },
                onBilingual: {
                    withLiveSelection {
                        let current = currentEPUBSelection(fallback: selection)
                        dismissPendingSelection()
                        guard let text = current.locator.text.highlight, !text.isEmpty else { return }
                        bilingualSelection = true
                        bilingualPage = BilingualPage(text: text)
                    }
                },
                onWikipedia: { withLiveSelection { handleWikipedia(currentEPUBSelection(fallback: selection)) } },
                onStoryGuide: showsLibrarian && selection.librarianName != nil ? {
                    withLiveSelection {
                        let current = currentEPUBSelection(fallback: selection)
                        guard current.librarianName != nil else { return }
                        Task {
                            storyGuide = await model.librarianReadingContext(selection: current)
                            dismissPendingSelection()
                            if storyGuide == nil {
                                librarianMessage = "Select a name or term on the current page and try again."
                            }
                        }
                    }
                } : nil,
                onLibrarian: showsLibrarian && selection.librarianName != nil ? {
                    withLiveSelection {
                        let current = currentEPUBSelection(fallback: selection)
                        guard current.librarianName != nil else { return }
                        readerOpenLibrarian(selection: current)
                    }
                } : nil,
                onMarkupSettings: { editingMarkup = true },
                shareText: selection.locator.text.highlight
            )
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("reader-annotation-toolbar")
            .position(
                ReaderAnnotationToolbarLayout.position(
                    for: selection.frame,
                    in: geo.size,
                    narrationBounds: narrationBounds.map { geo[$0] }
                )
            )
        }
        .ignoresSafeArea()
        .transition(.opacity)
    }

    private func readerOpenLibrarian(selection: ReaderSelectionSnapshot? = nil) {
        PlatformHaptics.selection()
        Task {
            guard let context = await model.librarianReadingContext(selection: selection) else {
                librarianMessage = "Enve couldn’t locate the current page. Turn a page, then try again."
                return
            }
            dismissPendingSelection()
            librarianConversation = LibrarianChatModel(book: book, readingContext: context, profileSession: profileSession)
        }
    }

    private func showPendingLibrarianPassage() {
        guard let passage = pendingLibrarianPassage else { return }
        pendingLibrarianPassage = nil
        librarianPassageExit = .librarian(passage.conversation)
        librarianPassage = passage
    }

    private func finishLibrarianPassage() {
        let destination = librarianPassageExit
        librarianPassageExit = nil
        switch destination {
        case .librarian(let conversation):
            librarianConversation = conversation
        case .book(let locatorJSON):
            model.navigateTo(locatorJSON: locatorJSON)
        case nil:
            break
        }
    }

    private func handleDefine() {
        guard let entry = model.annotationController.vocabEntryFromSelection() else {
            dismissPendingSelection()
            return
        }
        let shouldAutoSave = profileSession.preferences.loadPreferences().vocabAutoLogLookups
        let write = shouldAutoSave ? model.annotationController.saveVocab(entry) : nil
        defineRequest = ReaderDefineRequest(term: entry.word, vocabEntry: entry, initialWrite: write)
        dismissPendingSelection()
    }

    @ViewBuilder
    private func bilingualSheet(_ page: BilingualPage) -> some View {
        if #available(iOS 18.0, *), ReaderTranslationSupport.current == .bilingual {
            BilingualReader(
                initial: page, bookID: book.stableId, sourceLanguage: book.language, defaults: profileSession.defaults,
                turn: bilingualTurn,
                close: { bilingualPage = nil }
            )
            .presentationDetents([.large])
            .preferredColorScheme(model.preferredColorScheme)
            .enveEnvironment()
        }
    }

    private var bilingualTurn: (@MainActor (Bool) async -> BilingualPage?)? {
        guard !bilingualSelection else { return nil }
        return { forward in await model.bilingualPage(turn: forward) }
    }

    private func handleTranslate(_ selection: ReaderSelectionSnapshot) {
        let text = selection.locator.text.highlight?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        dismissPendingSelection()
        guard !text.isEmpty else { return }
        translationText = text
    }

    private func handleWikipedia(_ selection: ReaderSelectionSnapshot) {
        let query = ReaderLookup.wikipediaQuery(for: selection.locator.text.highlight ?? "")
        dismissPendingSelection()
        wikipediaRequest = query.map(ReaderWikipediaRequest.init(query:))
    }

    private func copySelection(_ selection: ReaderSelectionSnapshot) {
        let text = selection.locator.text.highlight?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard !text.isEmpty else {
            dismissPendingSelection()
            return
        }
        UIPasteboard.general.string = text
        PlatformHaptics.impact(.light)
        dismissPendingSelection()
    }

    private func withLiveSelection(_ action: @escaping () -> Void) {
        Task {
            await model.refreshEngineSelection()
            action()
        }
    }

    private func annotateLiveSelection(style: ReaderAnnotationStyle, colorHex: String) {
        withLiveSelection {
            model.annotationController.addAnnotationFromSelection(style: style, colorHex: colorHex)
            PlatformHaptics.impact(.light)
        }
    }

    private func currentEPUBSelection(
        fallback selection: ReaderSelectionSnapshot
    ) -> ReaderSelectionSnapshot {
        model.activeReaderEngineAdapter?.currentSelection ?? selection
    }

    private func dismissPendingSelection() {
        model.pendingSingleTapTask?.cancel()
        model.activeReaderEngineAdapter?.clearSelection()
        model.pendingSelection = nil
    }

    private func saveNote(draft: ReaderNoteDraft, note: String?) {
        if model.pendingSelection != nil {
            model.annotationController.addAnnotationFromSelection(style: .highlight, colorHex: inkColor, note: note)
        } else if !draft.text.isEmpty {
            model.annotationController.addAnnotation(text: draft.text, note: note, style: .highlight, colorHex: inkColor)
        }
        PlatformHaptics.impact(.light)
        dismissPendingSelection()
    }

    private func makeBookmarkDraft(readAloud: Bool) -> ReaderBookmarkDraft {
        ReaderBookmarkDraft(
            context: model.annotationSummaryText,
            readAloud: readAloud
        )
    }

    private func saveBookmark(draft: ReaderBookmarkDraft, note: String?) {
        if draft.readAloud {
            model.addReadAloudBookmark(note: note)
        } else {
            model.annotationController.addBookmark(note: note)
        }
        PlatformHaptics.impact(.light)
        showBookmarkToast(note == nil ? "Bookmark saved" : "Bookmark saved with note")
    }

    private func confirmControllerPlace(save: Bool) {
        guard isEPUB || isPDF, let place = save ? model.stripPlace : heldPlace else {
            if !save { showBookmarkToast("No place held in this book") }
            return
        }
        let title = model.previewChapter(at: place.progress) ?? model.positionSummaryText(atProgress: place.progress)
        let prompt = "\(save ? "↑ Hold" : "↓ Return") · \(book.title) · \(title) · Press again"
        guard bookmarkToast == prompt else {
            showBookmarkToast(prompt)
            return
        }
        if save {
            heldPlace = place
            showBookmarkToast("Place saved in Reading journey")
        } else {
            bookmarkToast = nil
            Task {
                if await model.restoreStripPlace(place) {
                    heldPlace = nil
                    pdfReturn = nil
                } else {
                    showBookmarkToast("Couldn’t return to that place")
                }
            }
        }
    }

    private func showBookmarkToast(_ message: String) {
        bookmarkToastTask?.cancel()
        bookmarkToast = message
        bookmarkToastTask = Task { @MainActor in
            try? await Task.sleep(for: .seconds(2.0))
            guard !Task.isCancelled else { return }
            withAnimation(.smooth) {
                bookmarkToast = nil
            }
        }
    }

    private func handleTap(_ point: CGPoint, viewSize size: CGSize) {
        if model.pendingSelection != nil {
            dismissPendingSelection()
            return
        }
        if model.isReadAloudMode, model.overlayPlayer != nil {
            if chromeVisible {
                hideReadAloudControls()
                withAnimation(.smooth(duration: 0.35)) { chromeVisible = false }
            } else if readAloudControlsVisible {
                hideReadAloudControls()
            } else {
                showReadAloudControls(autoHide: true)
            }
            return
        }

        guard size.width > 0, model.appearance.tapEdgesTurnPages else {
            handleCenterTap()
            return
        }
        performPageTap(at: point.x / size.width)
    }

    private func performPageTap(at fraction: Double) {
        switch tools.action(at: fraction, reversed: model.isRightToLeftPageProgression) {
        case .tools: handleCenterTap()
        case .previous: Task { await model.pageBackward() }
        case .next: Task { await model.pageForward() }
        }
    }

    private func handleCenterTap() {
        if chromeVisible {
            toggleChrome()
            if isTTSActive {
                showTTSControls(autoHide: true)
            }
        } else {
            showReaderControls()
        }
    }

    private var pdfPageTurnGesture: some Gesture {
        DragGesture(minimumDistance: 28, coordinateSpace: .local)
            .onEnded { value in
                guard case .readyPDF = model.state, !model.appearance.pdfScrollEnabled,
                    model.pdfController?.isInteractiveCurlAvailable != true,
                    model.pdfController?.allowsSwipePageTurns != false
                else { return }
                let dx = value.translation.width
                let dy = value.translation.height
                guard abs(dx) > 48, abs(dx) > abs(dy) * 1.2 else { return }
                Task {
                    if (dx < 0) != model.isRightToLeftPageProgression {
                        if model.isRightToLeftPageProgression {
                            await model.pageBackward()
                        } else {
                            await model.pageForward()
                        }
                    } else {
                        if model.isRightToLeftPageProgression {
                            await model.pageForward()
                        } else {
                            await model.pageBackward()
                        }
                    }
                }
            }
    }

    #if DEBUG
    private func probeOpenDyslexicFont() {
        readerFontProbe = "pending"
        let previous = model.appearance.fontFamily
        model.appearance.fontFamily = .openDyslexic
        Task { @MainActor in
            var result: String?
            for _ in 0..<40 {
                try? await Task.sleep(for: .milliseconds(250))
                result = await model.readerFontProbeForTesting()
                if result?.contains("Enve OpenDyslexic") == true, result?.contains("loaded") == true { break }
            }
            readerFontProbe = result ?? "unavailable"
            model.appearance.fontFamily = previous
        }
    }
    #endif

    private func toggleChrome() {
        withAnimation(reduceMotion ? nil : .smooth(duration: 0.35)) {
            chromeVisible.toggle()
        }
    }

    private func showReaderControls() {
        ttsControlsHideTask?.cancel()
        withAnimation(reduceMotion ? nil : .smooth(duration: 0.35)) {
            chromeVisible = true
        }
    }

    private func showReadAloudControls(autoHide: Bool) {
        readAloudControlsHideTask?.cancel()
        withAnimation(.smooth(duration: 0.25)) { readAloudControlsVisible = true }
        guard autoHide else { return }
        readAloudControlsHideTask = Task { @MainActor in
            try? await Task.sleep(for: .seconds(4))
            guard !Task.isCancelled,
                scenePhase == .active,
                model.isReadAloudMode,
                model.overlayPlayer?.isPlaying == true,
                model.pendingSelection == nil,
                tray == nil,
                bookmarkDraft == nil,
                !UIAccessibility.isVoiceOverRunning
            else { return }
            withAnimation(.smooth(duration: 0.25)) { readAloudControlsVisible = false }
        }
    }

    private func hideReadAloudControls() {
        readAloudControlsHideTask?.cancel()
        withAnimation(.smooth(duration: 0.25)) { readAloudControlsVisible = false }
    }

    private var isListenAlongActive: Bool {
        model.isLinkedReadAlongAvailable && model.isLinkedReadAlongRequested && linkedAudiobook != nil
    }

    private func showListenAlongControls(autoHide: Bool) {
        listenAlongControlsHideTask?.cancel()
        withAnimation(.smooth(duration: 0.25)) { listenAlongControlsVisible = true }
        guard autoHide else { return }
        listenAlongControlsHideTask = Task { @MainActor in
            try? await Task.sleep(for: .seconds(4))
            // Any other status carries a message or remedy the reader needs to see.
            guard !Task.isCancelled,
                scenePhase == .active,
                isListenAlongNarrating,
                model.linkedReadAlongStatus == .following,
                model.pendingSelection == nil,
                tray == nil,
                bookmarkDraft == nil,
                !UIAccessibility.isVoiceOverRunning
            else { return }
            withAnimation(.smooth(duration: 0.25)) { listenAlongControlsVisible = false }
        }
    }

    private func showTTSControls(autoHide: Bool) {
        ttsControlsHideTask?.cancel()
        if !ttsControlsVisible {
            withAnimation(.smooth(duration: 0.25)) {
                ttsControlsVisible = true
            }
        }
        guard autoHide else { return }
        ttsControlsHideTask = Task { @MainActor in
            try? await Task.sleep(for: .seconds(4))
            guard !Task.isCancelled,
                scenePhase == .active,
                model.ttsService.isPlaying,
                model.pendingSelection == nil,
                tray == nil,
                noteDraft == nil,
                bookmarkDraft == nil,
                defineRequest == nil,
                wikipediaRequest == nil,
                translationText == nil,
                bilingualPage == nil,
                progressConflict == nil,
                !showingRestReminderSettings,
                librarianConversation == nil,
                librarianPassage == nil,
                !UIAccessibility.isVoiceOverRunning
            else { return }
            withAnimation(.smooth(duration: 0.25)) {
                ttsControlsVisible = false
            }
        }
    }

    private func hideTTSControls() {
        ttsControlsHideTask?.cancel()
        withAnimation(.smooth(duration: 0.25)) {
            ttsControlsVisible = false
        }
    }

    private func showDetailedReadAloudControls() {
        hideReadAloudControls()
        showReaderControls()
    }

    private var restPromptColors: ReaderRestPrompt.Colors {
        if case .readyComic = model.state {
            let background = model.appearance.comicBackgroundColor
            let text: SwiftUI.Color = background == .white ? .black : .white
            return .init(background: background.swiftUIColor, text: text, tint: text)
        }
        let appearance = model.effectiveAppearance
        let text = SwiftUI.Color(appearance.shellTextColor)
        return .init(
            background: SwiftUI.Color(appearance.shellBackgroundColor),
            text: text,
            tint: appearance.theme == .eink ? text : hearth.ember
        )
    }

    private var restReminderInterval: Int {
        model.appearance.restReminderEnabled ? model.appearance.restReminderMinutes : 0
    }

    private func beginSession() {
        model.updateSystemColorScheme(colorScheme)
        model.tapHandler = { handleTap($0, viewSize: $1) }
        model.doubleTapHandler = { [weak model] point in
            model?.handleReaderDoubleTap(at: point)
        }
        model.linkedLineTapHandler = { point in
            listenFromHereTask?.cancel()
            listenFromHereTask = Task { await listenFromHere(at: point) }
        }
        NotificationCenter.default.post(name: .ebookReaderPresented, object: nil)
        BookStoreChangeNotifier.beginQuietPeriod()
        model.startIfNeeded()
        restReminder.start(minutes: restReminderInterval)
        guard !model.isPeeking else { return }
        startTrackingSession()
        Task {
            await profileSession.sync.pullOnOpen(
                book: book,
                domain: .ebook,
                excludingProvider: book.source == .storyteller
            )
            progressConflict = profileSession.ebookConflicts.find(stableId: book.stableId)
        }
    }

    private func startTrackingSession() {
        profileSession.lastOpened.record(book)
        model.sessionStartProgress = model.currentProgress ?? book.canonicalEbookProgress
        Task {
            await profileSession.readingStats.startSession(
                bookId: book.stableId,
                positionProgression: model.currentProgress ?? 0,
                location: model.currentSectionTitle
            )
        }
        Task { if profileSession.isOwner { await HardcoverSyncService.shared.syncBookStarted(book: book) } }
        model.startAutoSaveTimer()
        Task {
            linkedAudiobook = await profileSession.ebookLinker.linkedAudiobookAsync(for: book)
        }
    }

    private func endSession() {
        ReaderSceneAmbiencePlayer.shared.stop()
        BookStoreChangeNotifier.endQuietPeriod()
        guard !profileSession.isRetired else { return }
        bookmarkToastTask?.cancel()
        restReminder.stop()
        readAloudControlsHideTask?.cancel()
        ttsControlsHideTask?.cancel()
        model.tapHandler = nil
        model.doubleTapHandler = nil
        model.linkedLineTapHandler = nil
        listenFromHereTask?.cancel()
        let preservesListeningPosition = model.endLinkedReadAlong()
        NotificationCenter.default.post(name: .ebookReaderDismissed, object: nil)
        if !model.isPeeking && !preservesListeningPosition { readerSyncAudiobookOnDismissIfNeeded() }
        let wasReadAloud = model.isReadAloudMode && model.overlayPlayer != nil
        if wasReadAloud {
            model.flushProgressToServer(reason: "close")
        } else {
            model.saveProgress()
            model.flushProgressToServer(reason: "close")
        }
        model.cleanupOverlayPlayer()
        model.ttsService.tearDown()
        model.flushPendingAppearanceUpdate()
        model.stopAutoSaveTimer()
        model.endServerPageStreamingSession()
        guard !model.isPeeking else { return }
        if switchToNarration && !profileSession.isRetired {
            switchToNarration = false
            engine.playback.playAlignedReadAloud(book)
        }
        model.saveReadingSpeedRecord()

        let progress = model.currentProgress ?? 0
        if progress >= Book.finishedProgressThreshold {
            Task {
                if profileSession.isOwner { await HardcoverSyncService.shared.syncBookFinished(book: book) }
                if profileSession.preferences.loadPreferences().autoDeleteFinishedBooks,
                    book.source != .local
                {
                    try? profileSession.ebooks.deleteRemoteEbookArtifacts(for: book)
                    profileSession.appState.mutateBook(uniqueId: book.uniqueId) { $0.ebookFileURL = nil }
                }
            }
        } else if progress > 0 {
            Task { if profileSession.isOwner { await HardcoverSyncService.shared.syncProgress(book: book, progress: progress) } }
        }

        let capturedBook = book
        let startProgress = model.sessionStartProgress
        let locatorJSON = model.lastKnownLocatorJSON
        let deliversGrimmorySession = book.source == .booklore && profileSession.progress.syncProgressToServer
        var bgTaskId: UIBackgroundTaskIdentifier = .invalid
        if deliversGrimmorySession {
            bgTaskId = UIApplication.shared.beginBackgroundTask {
                UIApplication.shared.endBackgroundTask(bgTaskId)
                bgTaskId = .invalid
            }
        }
        let finalProgression = model.currentProgress
        let sectionTitle = model.currentSectionTitle
        Task {
            defer {
                if bgTaskId != .invalid {
                    UIApplication.shared.endBackgroundTask(bgTaskId)
                }
            }
            let session = await profileSession.readingStats.endSession(
                bookId: capturedBook.stableId,
                finalProgression: finalProgression,
                location: sectionTitle,
                uploadToServer: !deliversGrimmorySession
            )
            guard deliversGrimmorySession, let session else { return }

            let outbox = profileSession.grimmoryReadingSessions
            if let provider = profileSession.appState.getProvider(capturedBook.providerId) as? BookloreProvider,
                let readingSession = provider.ebookReadingSession(
                    for: capturedBook,
                    startTime: session.startTime,
                    endTime: session.endTime,
                    activeSeconds: session.durationSeconds,
                    startProgress: session.startProgress ?? startProgress,
                    endProgress: session.endProgress ?? progress,
                    epubLocator: locatorJSON
                ) {
                outbox.enqueue(
                    GrimmoryReadingSessionEvent(
                        connectionId: provider.connection.id,
                        serverKey: provider.readingSessionServerKey,
                        accountID: provider.connection.userId.flatMap(Int.init).map(String.init),
                        username: provider.connection.username,
                        bookStableId: capturedBook.stableId,
                        session: readingSession
                    )
                )
            }
            async let replay: Void = outbox.flush()
            _ = await profileSession.historySync.submit(session)
            await replay
        }
    }

    private func readerSyncAudiobookOnDismissIfNeeded() {
        guard !book.isReadAloudBook, book.epub3Features?.hasMediaOverlay != true else { return }
        let playback = profileSession.playback.composition.controller
        guard let audiobook = linkedAudiobook,
            playback.snapshot.currentBook?.stableId == audiobook.stableId,
            !playback.snapshot.isPlaying
        else { return }
        guard let chapterIndex = model.currentChapterIndex,
            let seekTime = profileSession.ebookLinker.audiobookTimeForEbookChapter(chapterIndex, ebook: book)
        else { return }
        playback.seek(to: seekTime)
    }

    private func openNextIssue(_ issue: Book) {
        model.saveProgress()
        seriesPromptMode = .dismissed
        PlatformHaptics.selection()
        engine.playback.openEbook(issue, readingSequence: engine.readerOpen.readingSequence)
    }

    private func dismissNextSeriesPrompt() {
        seriesPromptMode = .dismissed
        PlatformHaptics.impact(.light)
    }

    private func comicContinuationStop(_ plan: SeriesContinuation) -> SeriesContinuation.Stop? {
        guard isComicBook(book) else { return nil }
        return plan.stop(after: book, isOnline: NetworkPolicyService.shared.isConnected)
    }

    private func isComicBook(_ book: Book) -> Bool {
        if book.isComic { return true }
        if let format = book.ebookFormat?.lowercased(), ["cbz", "cbr", "cb7", "cbt"].contains(format) {
            return true
        }
        guard let ext = book.ebookFileURL?.pathExtension.lowercased() else { return false }
        return ["cbz", "cbr", "cb7", "cbt"].contains(ext)
    }
}

private nonisolated struct ReaderCanvasGeometry: Equatable, Sendable {
    var size: CGSize
    var column: SideColumn?
    var fold: FoldLine?
}

// Keep dismiss out of the sheet presenter to avoid an iOS 17 update loop.
private struct ReaderCloseControl<Content: View>: View {
    @Environment(\.dismiss) private var dismiss
    let content: (DismissAction) -> Content

    var body: some View {
        content(dismiss)
    }
}

private enum ReaderTray: String, Identifiable {
    case contents, appearance, search, tts, readAloud, export
    var id: String { rawValue }
}

private struct ReaderNoteDraft: Identifiable {
    let id = UUID()
    let text: String
}

private struct ReaderFooterCaption: View {
    let statusLine: String?
    let chapterStatusLine: String?
    let isScrubbing: Bool

    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @AppStorage("reader.showsChapterPages") private var showsChapterPages = false

    var body: some View {
        VStack(spacing: 0) {
            if let chapterStatusLine {
                let showsChapter = showsChapterPages && !isScrubbing
                Button {
                    guard !isScrubbing else { return }
                    showsChapterPages.toggle()
                } label: {
                    caption(showsChapter ? chapterStatusLine : statusLine ?? chapterStatusLine)
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .top)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(isScrubbing)
                .accessibilityValue(showsChapter ? "Pages in chapter" : "Pages in book")
                .accessibilityHint(showsChapterPages ? "Show pages in book" : "Show pages in chapter")
                .accessibilityIdentifier("reader-page-scope-toggle")
            } else if let statusLine {
                caption(statusLine)
            }
        }
    }

    private func caption(_ text: String) -> some View {
        Text(text)
            .font(.hearthUI(13, weight: .semibold).monospacedDigit())
            .foregroundStyle(hearth.text)
            .multilineTextAlignment(.center)
            .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
            .minimumScaleFactor(dynamicTypeSize.isAccessibilitySize ? 1 : 0.82)
            .fixedSize(horizontal: false, vertical: true)
    }

}

private struct ReaderBookmarkDraft: Identifiable {
    let id = UUID()
    let context: String
    let readAloud: Bool
}

private struct ReaderDefineRequest: Identifiable {
    let id = UUID()
    let term: String
    let vocabEntry: VocabEntry?
    let initialWrite: Task<Void, Never>?
}

private struct ReaderToast: View {
    let message: String

    @Environment(\.hearth) private var hearth

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: "bookmark.fill")
                .font(.hearthUI(13, weight: .semibold))
            Text(message)
                .font(.hearthUI(13, weight: .semibold))
                .lineLimit(1)
        }
        .foregroundStyle(hearth.text)
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .background {
            HearthChromeBackground(
                shape: .capsule,
                fill: hearth.bgElevated,
                stroke: hearth.hairline,
                tint: hearth.bgElevated,
                shadow: true
            )
        }
    }
}

private struct ReaderRestPrompt: View {
    struct Colors {
        let background: SwiftUI.Color
        let text: SwiftUI.Color
        let tint: SwiftUI.Color
    }

    let minutes: Int
    let colors: Colors
    let showsSettingsHint: Bool
    let onOpenSettings: () -> Void
    let onDismiss: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .top, spacing: 12) {
                Image(systemName: "eye")
                    .font(.hearthUI(18, weight: .semibold))
                    .foregroundStyle(colors.tint)
                    .frame(width: 28, height: 28)
                VStack(alignment: .leading, spacing: 4) {
                    Text("REST YOUR EYES")
                        .font(.hearthUI(11, weight: .semibold))
                        .tracking(1.6)
                        .foregroundStyle(colors.text.opacity(0.65))
                    Text("Look up for a moment")
                        .font(.hearthDisplay(20, weight: .semibold))
                        .foregroundStyle(colors.text)
                    Text("You've been reading for \(minutes) minutes. Look at something far away for about 20 seconds.")
                        .font(.hearthUI(13, weight: .medium))
                        .foregroundStyle(colors.text.opacity(0.72))
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 8)
                Button(action: onDismiss) {
                    Image(systemName: "xmark")
                        .font(.hearthUI(12, weight: .semibold))
                        .foregroundStyle(colors.text.opacity(0.65))
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle())
                .accessibilityLabel("Dismiss rest reminder")
            }

            if showsSettingsHint {
                Text("Turn this reminder off or customize it in Settings.")
                    .font(.hearthUI(13, weight: .medium))
                    .foregroundStyle(colors.text.opacity(0.72))
                    .fixedSize(horizontal: false, vertical: true)
                Button(action: onOpenSettings) {
                    Label("Rest reminder settings", systemImage: "gearshape")
                        .font(.hearthUI(14, weight: .semibold))
                        .foregroundStyle(colors.text)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 10)
                        .overlay(Capsule().strokeBorder(colors.text.opacity(0.28), lineWidth: 1))
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle())
            }
        }
        .padding(18)
        .background {
            let shape = RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous)
            shape
                .fill(colors.background)
                .overlay(shape.fill(colors.text.opacity(0.06)))
                .overlay(shape.strokeBorder(colors.text.opacity(0.18), lineWidth: 1))
                .shadow(color: .black.opacity(0.25), radius: 14, y: 6)
        }
        .accessibilityElement(children: .contain)
    }
}

private struct ReaderReadAloudBar: View {
    @ObservedObject var model: ClassicReaderModel
    @ObservedObject var player: MediaOverlayPlayer
    let onBookmark: () -> Void
    let onSettings: () -> Void
    let onStop: () -> Void

    var body: some View {
        ReaderNarrationBar(
            source: "Read Aloud",
            identifier: "Reader.ReadAloud",
            isPlaying: player.isPlaying,
            rate: player.playbackRate,
            timeline: {
                ReaderNarrationTimeline(
                    elapsed: player.currentTime,
                    duration: player.totalDuration,
                    fallbackProgress: model.overlayClipCount > 0
                        ? Double(player.currentClipIndex) / Double(model.overlayClipCount) : 0
                )
            },
            onTogglePlayback: { model.toggleReadAloudPlayback() },
            onSkipBackward: { model.skipReadAloudBackward() },
            onSkipForward: { model.skipReadAloudForward() },
            onSeek: { model.seekReadAloud(toTime: $0) },
            onRate: { model.setReadAloudSpeed($0) },
            onPreviousSegment: { model.previousReadAloudSegment() },
            onNextSegment: { model.nextReadAloudSegment() },
            onSettings: onSettings,
            onStop: onStop
        ) {
            ReaderNarrationIconButton(systemImage: "bookmark", label: "Bookmark current Read Aloud position", action: onBookmark)
            ReaderNarrationIconButton(systemImage: "arrow.triangle.2.circlepath", label: "Sync audio to visible page") {
                model.syncAudioToVisiblePage()
            }
            ReaderNarrationIconButton(
                systemImage: model.appearance.readAloudHighlightEnabled ? "eye.slash" : "eye",
                label: model.appearance.readAloudHighlightEnabled ? "Hide Read Aloud highlight" : "Show Read Aloud highlight"
            ) {
                model.toggleReadAloudHighlighting()
            }
        } speedOptions: {
            Section {
                Button {
                    model.toggleReadAloudHighlighting()
                } label: {
                    ReaderCheckedMenuLabel(title: "Highlight Spoken Text", isChecked: model.appearance.readAloudHighlightEnabled)
                }
                Button {
                    model.appearance.readAloudFollowEnabled.toggle()
                } label: {
                    ReaderCheckedMenuLabel(title: "Follow Narration", isChecked: model.appearance.readAloudFollowEnabled)
                }
                Button {
                    model.toggleReadAloudSkipSkippables()
                } label: {
                    ReaderCheckedMenuLabel(title: "Skip Footnotes & Sidebars", isChecked: player.skipSkippables)
                }
            }
        }
    }
}

struct ReaderNarrationTimeline {
    var elapsed: TimeInterval
    var duration: TimeInterval
    /// Shown while the duration is unknown, such as Read Aloud's clip index.
    var fallbackProgress: Double = 0
}

struct ReaderNarrationBar<PositionControls: View, SpeedOptions: View>: View {
    let source: String
    let identifier: String
    let isPlaying: Bool
    var isLoaded = true
    let rate: Double
    let timeline: () -> ReaderNarrationTimeline
    let onTogglePlayback: () -> Void
    let onSkipBackward: () -> Void
    let onSkipForward: () -> Void
    let onSeek: (TimeInterval) -> Void
    let onRate: (Double) -> Void
    var onPreviousSegment: (() -> Void)?
    var onNextSegment: (() -> Void)?
    let onSettings: () -> Void
    let onStop: () -> Void
    @ViewBuilder let positionControls: () -> PositionControls
    @ViewBuilder let speedOptions: () -> SpeedOptions

    @Environment(\.hearth) private var hearth
    @State private var scrubTime: TimeInterval?

    private let speeds = ReaderCompanionSnapshot.readAloudSpeeds

    var body: some View {
        VStack(spacing: 10) {
            TimelineView(.periodic(from: Date(), by: 0.5)) { _ in
                let timeline = timeline()
                let displayTime = scrubTime ?? timeline.elapsed
                let remainingTime = max(0, timeline.duration - displayTime)
                VStack(spacing: 6) {
                    GeometryReader { geo in
                        let progress = timeline.duration > 0
                            ? min(max(displayTime / timeline.duration, 0), 1)
                            : min(max(timeline.fallbackProgress, 0), 1)
                        ZStack(alignment: .leading) {
                            Capsule()
                                .fill(hearth.text.opacity(0.12))
                                .frame(height: 4)
                            Capsule()
                                .fill(hearth.ember)
                                .frame(width: geo.size.width * progress, height: 4)
                                .animation(.easeInOut(duration: 0.25), value: progress)
                        }
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .contentShape(Rectangle())
                        .gesture(
                            DragGesture(minimumDistance: 0)
                                .onChanged { value in
                                    guard isLoaded, timeline.duration > 0 else { return }
                                    scrubTime = ReaderScrubGeometry.time(
                                        at: value.location.x,
                                        width: geo.size.width,
                                        duration: timeline.duration
                                    )
                                }
                                .onEnded { value in
                                    guard isLoaded, timeline.duration > 0 else { return }
                                    onSeek(
                                        ReaderScrubGeometry.time(
                                            at: value.location.x,
                                            width: geo.size.width,
                                            duration: timeline.duration
                                        )
                                    )
                                    scrubTime = nil
                                }
                        )
                    }
                    .frame(height: 44)
                    .accessibilityElement()
                    .accessibilityLabel("\(source) position")
                    .accessibilityValue("\(timeText(displayTime)) elapsed, \(timeText(remainingTime)) remaining")
                    .accessibilityAdjustableAction { direction in
                        guard isLoaded else { return }
                        let step: TimeInterval = 30
                        switch direction {
                        case .increment: onSeek(min(timeline.duration, displayTime + step))
                        case .decrement: onSeek(max(0, displayTime - step))
                        @unknown default: break
                        }
                    }

                    HStack {
                        Text(timeText(displayTime))
                        Spacer()
                        Text("\(timeText(remainingTime)) left")
                    }
                    .font(.hearthUI(11, weight: .medium).monospacedDigit())
                    .foregroundStyle(hearth.textSecondary)
                }
            }

            HStack(spacing: 8) {
                if let onPreviousSegment {
                    ReaderNarrationIconButton(systemImage: "backward.end.fill", label: "Previous \(source) segment", action: onPreviousSegment)
                        .accessibilityIdentifier("\(identifier).Previous")
                }

                ReaderNarrationIconButton(systemImage: "gobackward.15", label: "Rewind \(source) 15 seconds", action: onSkipBackward)
                    .disabled(!isLoaded)
                    .opacity(isLoaded ? 1 : 0.4)

                Button(action: onTogglePlayback) {
                    Image(systemName: isPlaying ? "pause.fill" : "play.fill")
                        .font(.hearthUI(17, weight: .bold))
                        .foregroundStyle(hearth.bg)
                        .frame(width: 42, height: 42)
                        .background(Circle().fill(hearth.ember))
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle())
                .accessibilityLabel(isPlaying ? "Pause \(source)" : "Play \(source)")
                .accessibilityIdentifier("\(identifier).PlayPause")

                ReaderNarrationIconButton(systemImage: "goforward.30", label: "Skip \(source) 30 seconds", action: onSkipForward)
                    .disabled(!isLoaded)
                    .opacity(isLoaded ? 1 : 0.4)

                if let onNextSegment {
                    ReaderNarrationIconButton(systemImage: "forward.end.fill", label: "Next \(source) segment", action: onNextSegment)
                        .accessibilityIdentifier("\(identifier).Next")
                }
            }

            // Narrow widths such as compact Slide Over cannot fit six 44pt targets in one row.
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    positionControls()
                    playbackOptionControls
                }
                VStack(spacing: 8) {
                    HStack(spacing: 8) { positionControls() }
                    HStack(spacing: 8) { playbackOptionControls }
                }
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
        .background {
            HearthChromeBackground(
                shape: .rounded(22),
                fill: hearth.bgElevated,
                stroke: hearth.hairline,
                tint: hearth.bgElevated,
                shadow: true
            )
        }
        .accessibilityIdentifier(identifier)
    }

    @ViewBuilder
    private var playbackOptionControls: some View {
        speedMenu

        ReaderNarrationIconButton(systemImage: "slider.horizontal.3", label: "\(source) settings", action: onSettings)

        ReaderNarrationIconButton(systemImage: "xmark", label: "Stop \(source)", action: onStop)
            .accessibilityIdentifier("\(identifier).Stop")
    }

    private var speedMenu: some View {
        Menu {
            Section("Speed") {
                ForEach(speeds, id: \.self) { speed in
                    Button {
                        onRate(speed)
                    } label: {
                        ReaderCheckedMenuLabel(title: speedLabel(speed), isChecked: abs(rate - speed) < 0.01)
                    }
                }
            }
            speedOptions()
        } label: {
            Text(speedLabel(rate))
                .font(.hearthUI(12, weight: .bold).monospacedDigit())
                .foregroundStyle(hearth.text)
                .frame(minWidth: 50, minHeight: 34)
                .padding(.horizontal, 2)
                .background {
                    Capsule()
                        .fill(hearth.text.opacity(0.10))
                }
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .disabled(!isLoaded)
        .accessibilityLabel("\(source) speed")
        .accessibilityIdentifier("\(identifier).Speed")
    }

    private func timeText(_ seconds: TimeInterval) -> String {
        guard seconds.isFinite, seconds > 0 else { return "0:00" }
        let totalSeconds = Int(seconds.rounded())
        let hours = totalSeconds / 3600
        let minutes = (totalSeconds / 60) % 60
        let remainingSeconds = totalSeconds % 60
        if hours > 0 {
            return String(format: "%d:%02d:%02d", hours, minutes, remainingSeconds)
        }
        return String(format: "%d:%02d", minutes, remainingSeconds)
    }

    private func speedLabel(_ speed: Double) -> String {
        String(format: "%gx", speed)
    }
}

struct ReaderCheckedMenuLabel: View {
    let title: String
    let isChecked: Bool

    var body: some View {
        if isChecked {
            Label(title, systemImage: "checkmark")
        } else {
            Text(title)
        }
    }
}

struct ReaderNarrationIconButton: View {
    let systemImage: String
    let label: String
    let action: () -> Void

    @Environment(\.hearth) private var hearth

    var body: some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.hearthUI(14, weight: .semibold))
                .foregroundStyle(hearth.text)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel(label)
    }
}

private struct ReaderLibrarianPassage: Identifiable {
    enum Exit {
        case librarian(LibrarianChatModel)
        case book(String)
    }

    let citation: LibrarianReadingCitation
    let conversation: LibrarianChatModel

    var id: Int { citation.id }
}

enum ReaderAnnotationToolbarLayout {
    static let barHeight: CGFloat = 54
    static let controlsGap: CGFloat = 10

    static func position(
        for frame: CGRect?,
        in size: CGSize,
        narrationBounds: CGRect?
    ) -> CGPoint {
        let compact = size.width < 390
        let barWidth = min(size.width - 24, compact ? 348 : 500)
        let halfWidth = barWidth / 2
        let sideInset = (size.width - barWidth) / 2
        let barOffset: CGFloat = 54
        let x: CGFloat
        let preferredY: CGFloat
        if let frame, frame != .zero {
            x = min(max(frame.midX, sideInset + halfWidth), size.width - sideInset - halfWidth)
            let above = frame.minY - barOffset
            preferredY = above > 90 ? above : min(frame.maxY + barOffset, size.height - 110)
        } else {
            x = size.width / 2
            preferredY = size.height - 140
        }
        // Include safe-area insets when locating the pill so selections leave both toolbars accessible.
        let y: CGFloat
        if let narrationBounds {
            y = max(barHeight / 2, min(preferredY, narrationBounds.minY - barHeight / 2 - controlsGap))
        } else {
            y = preferredY
        }
        return CGPoint(x: x, y: y)
    }
}

private struct ReaderNarrationControlsBoundsKey: PreferenceKey {
    nonisolated static var defaultValue: Anchor<CGRect>? { nil }

    nonisolated static func reduce(value: inout Anchor<CGRect>?, nextValue: () -> Anchor<CGRect>?) {
        value = nextValue() ?? value
    }
}

private struct ReaderNarratePill: View {
    @ObservedObject var model: ClassicReaderModel
    let onBookmark: () -> Void
    let onPlaybackToggle: () -> Void
    let onMore: () -> Void

    var body: some View {
        ReaderNarrationCapsule(identifier: "reader-narration-controls") {
            ReaderNarrationPillButton(systemImage: "gobackward.15", label: "Rewind Read Aloud 15 seconds") {
                model.skipReadAloudBackward()
            }
            ReaderNarrationPillButton(
                systemImage: model.overlayPlayer?.isPlaying == true ? "pause.fill" : "play.fill",
                label: model.overlayPlayer?.isPlaying == true ? "Pause Read Aloud" : "Play Read Aloud",
                primary: true
            ) {
                model.toggleReadAloudPlayback()
                onPlaybackToggle()
            }
            ReaderNarrationPillButton(systemImage: "goforward.30", label: "Skip Read Aloud 30 seconds") {
                model.skipReadAloudForward()
            }
            ReaderNarrationPillButton(systemImage: "bookmark", label: "Bookmark current Read Aloud position", action: onBookmark)
            ReaderNarrationPillButton(systemImage: "ellipsis", label: "Show Read Aloud controls", action: onMore)
        }
        .transition(.move(edge: .bottom).combined(with: .opacity))
    }
}

struct ReaderNarrationCapsule<Content: View>: View {
    let identifier: String
    var spacing: CGFloat = 4
    @ViewBuilder let content: () -> Content

    @Environment(\.hearth) private var hearth

    var body: some View {
        HStack(spacing: spacing) { content() }
            .padding(.horizontal, 8)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier(identifier)
            .background {
                HearthChromeBackground(
                    shape: .capsule,
                    fill: hearth.bgElevated,
                    stroke: hearth.hairline,
                    tint: hearth.bgElevated,
                    shadow: true
                )
            }
    }
}

struct ReaderNarrationPillButton: View {
    let systemImage: String
    let label: String
    var primary = false
    let action: () -> Void

    @Environment(\.hearth) private var hearth

    var body: some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.hearthUI(primary ? 15 : 13, weight: .semibold))
                .foregroundStyle(primary ? hearth.text : hearth.textSecondary)
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel(label)
    }
}

private struct ReaderTTSControls: View {
    @ObservedObject var tts: EbookTTSService
    var onInteraction: () -> Void = {}
    let onSpeechSettings: () -> Void
    var onShowReaderControls: (() -> Void)?

    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var isSpeaking: Bool { tts.isPlaying && !tts.isPaused }

    private var rateText: String {
        "\(Double(tts.rate).formatted(.number.precision(.fractionLength(0...2))))×"
    }

    var body: some View {
        if tts.isPlaying || tts.isPaused {
            ReaderNarrationCapsule(identifier: "reader-tts-controls", spacing: 2) {
                ReaderNarrationPillButton(systemImage: "backward.fill", label: "Previous paragraph") {
                    onInteraction()
                    tts.previousParagraph()
                }
                ReaderNarrationPillButton(
                    systemImage: isSpeaking ? "pause.fill" : "play.fill",
                    label: isSpeaking ? "Pause reading aloud" : "Resume reading aloud",
                    primary: true
                ) {
                    onInteraction()
                    tts.togglePlayPause()
                }
                ReaderNarrationPillButton(systemImage: "forward.fill", label: "Next paragraph") {
                    onInteraction()
                    tts.nextParagraph()
                }
                Rectangle()
                    .fill(hearth.hairline)
                    .frame(width: 1, height: 22)
                    .accessibilityHidden(true)
                Button(action: onSpeechSettings) {
                    HStack(spacing: 5) {
                        Image(systemName: "person.wave.2")
                        Text(rateText)
                            .monospacedDigit()
                            .lineLimit(1)
                    }
                    .font(.hearthUI(13, weight: .semibold))
                    .foregroundStyle(hearth.textSecondary)
                    .padding(.horizontal, 8)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle())
                .accessibilityLabel("Voice and speed")
                .accessibilityValue(rateText)
                if let onShowReaderControls {
                    ReaderNarrationPillButton(systemImage: "chevron.up", label: "Show reader controls", action: onShowReaderControls)
                }
            }
            .transition(reduceMotion ? .opacity : .move(edge: .bottom).combined(with: .opacity))
        }
    }
}
