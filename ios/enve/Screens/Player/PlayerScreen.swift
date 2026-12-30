import SwiftUI

enum PlayerPresentation {
    case cover
    case page
    case dock
}

struct PlayerScreen: View {
    var presentation: PlayerPresentation = .cover
    var topInset: CGFloat = 0
    var onShowDetails: ((Book) -> Void)? = nil
    var onExpand: (() -> Void)? = nil

    @Environment(\.profileSession) private var capturedSession
    private var profileSession: ProfileSession { capturedSession ?? .owner }
    @Environment(EnveEngine.self) private var engine
    @Environment(PlayerViewModel.self) private var playerVM
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    private let hinge = HingeStateStore.shared

    @State private var backgroundStyle: UserPreferences.PlayerBackgroundStyle = .albumArt
    @State private var ambient: Color = Hearth.accent
    @State private var sortedChapters: [Chapter] = []
    @State private var scrubTime: TimeInterval?
    @State private var showingClubStop = false
    @State private var landmarks: [PlayerLandmark] = []
    private let listeningStore = PlayerListeningStore.shared
    @State private var readModeOn = false
    @State private var isReadAloudBook = false
    @State private var liveCaptionsOn = false
    @State private var activeSheet: PlayerSheet?
    @State private var sleepChapterLabel: String?
    @State private var linkedEbook: Book?
    @State private var nextInSeries: SeriesNextDownloadPolicy.Selection?
    @AppStorage("player.showPercentRemaining") private var showPercentRemaining = false
    @AppStorage("player.scrubScope") private var scrubScopeRaw = PlayerScrubScope.book.rawValue

    private var playerSurface: some View {
        ZStack {
            if presentation != .page {
                background
            }
            // Measure the foreground after its inset so transport controls stay within the pane.
            Group {
                if let book = engine.playback.currentBook {
                    content(book: book)
                } else {
                    topRow
                        .frame(maxHeight: .infinity, alignment: .top)
                        .padding(.horizontal, 20)
                        .padding(.top, 8)
                }
            }
            .padding(.top, topInset)
        }
        .task(id: engine.playback.currentBook?.uniqueId) {
            nextInSeries = nil
            linkedEbook = nil
            guard let book = engine.playback.currentBook else { return }
            refreshReadAloudAvailability()
            ambient = await AmbientColorStore.shared.resolve(for: book)
            let linked = book.mediaType == .audiobook ? await profileSession.ebookLinker.linkedEbookAsync(for: book) : nil
            guard !Task.isCancelled else { return }
            linkedEbook = linked
            if let series = book.seriesInfo?.name, !book.isPodcastEpisode {
                let stored = await engine.library.detailBooks(series: series)
                let remote = await engine.library.relatedCatalogBooks(.series, named: series)
                let seriesBooks = LibraryEngine.mergingRelatedBooks(stored, remote: remote)
                let groups = await engine.library.titleGroups(seriesBooks)
                guard !Task.isCancelled else { return }
                nextInSeries = SeriesNextDownloadPolicy.nextBook(after: book, in: groups, canDownload: engine.downloads.canDownload)
            }
        }
        .onAppear {
            backgroundStyle = profileSession.preferences.loadPreferences().playerBackgroundStyle
            playerVM.refreshFromCurrentPlayback()
            refreshReadAloudAvailability()
            rebuildChapters()
            refreshLandmarks()
        }
        .onChange(of: playerVM.bookmarks) { refreshLandmarks() }
        .onChange(of: playerVM.sleepTimer != nil) { refreshLandmarks() }
        .onChange(of: activeSheet) { _, sheet in
            if sheet == nil { refreshLandmarks() }
        }
        .task {
            #if DEBUG
            let arguments = ProcessInfo.processInfo.arguments
            if arguments.contains("-sleepInsightsFixture") {
                try? await Task.sleep(for: .milliseconds(700))
                activeSheet = .sleep
                return
            }
            if let routeIndex = arguments.firstIndex(of: "-imagineScreen"),
                arguments.indices.contains(routeIndex + 1)
            {
                try? await Task.sleep(for: .milliseconds(700))
                switch arguments[routeIndex + 1] {
                case "queue": activeSheet = .queue
                case "leveling": activeSheet = .audio
                default: break
                }
            }
            #endif
        }
    }

    private var observedPlayer: some View {
        playerSurface
        .modifier(StorytellerPositionPrompt(
            session: profileSession, book: playerVM.isPlaybackLoaded ? engine.playback.currentBook : nil,
            keep: keepStorytellerPosition, jump: jumpToStorytellerPosition
        ))
        .onChange(of: engine.playback.currentBook?.stableId) {
            scrubTime = nil
            liveCaptionsOn = false
            playerVM.refreshFromCurrentPlayback()
            refreshReadAloudAvailability()
            rebuildChapters()
            refreshLandmarks()
        }
        .onChange(of: playerVM.chapters) { rebuildChapters() }
        .onChange(of: profileSession.preferences.readingEnabled) { refreshReadAloudAvailability() }
        .onChange(of: playerVM.currentBook?.chapters) { rebuildChapters() }
        .onChange(of: engine.playback.currentBook?.chapters) { rebuildChapters() }
        .onChange(of: playerVM.duration) {
            refreshReadAloudAvailability()
            rebuildChapters()
        }
        .onChange(of: playerVM.sleepTimer) { _, timer in
            if timer == nil { sleepChapterLabel = nil }
        }
        .onDisappear {
            if presentation == .cover {
                engine.playback.dismissPlayer()
            }
        }
    }

    var body: some View {
        observedPlayer
        .sheet(item: $activeSheet) { sheet in
            Group {
                switch sheet {
                case .speed:
                    PlayerSpeedSheet(tint: ambient)
                        .presentationDetents([.height(430), .large])
                case .sleep:
                    PlayerSleepSheet(tint: ambient, chapters: sortedChapters, chapterLabel: $sleepChapterLabel)
                        .presentationDetents([.medium, .large])
                case .chapters:
                    PlayerChaptersSheet(chapters: sortedChapters, currentIndex: currentChapterIndex, tint: ambient)
                        .presentationDetents([.medium, .large])
                case .bookmarks:
                    PlayerBookmarksSheet(tint: ambient)
                        .presentationDetents([.medium, .large])
                case .audio:
                    PlayerAudioSheet(tint: ambient)
                        .presentationDetents([.medium, .large])
                case .queue:
                    PlayerQueueSheet(tint: ambient)
                        .presentationDetents([.medium, .large])
                case .ambient:
                    PlayerAmbientSheet(tint: ambient)
                        .presentationDetents([.medium, .large])
                case .story:
                    if let book = engine.playback.currentBook {
                        StoryCompanionSheet(book: book, session: profileSession)
                    }
                case .librarian:
                    if let book = engine.playback.currentBook {
                        LibrarianChatScreen(book: book)
                            .presentationDetents([.large])
                    }
                case .passage:
                    if let ebook = linkedEbook, let audiobook = engine.playback.currentBook {
                        PlayerPassageSheet(ebook: ebook, audiobook: audiobook)
                            .presentationDetents([.medium, .large])
                    } else {
                        ContentUnavailableView("Link an ebook first", systemImage: "books.vertical", description: Text("Link this audiobook to its ebook from book details, then download both books to find matching passages on this device."))
                            .presentationDetents([.medium])
                    }
                case .find:
                    if let book = engine.playback.currentBook {
                        FindNarrationView(
                            book: book,
                            chapters: sortedChapters,
                            heardThrough: max(playerVM.heldPosition ?? 0, playerVM.progress),
                            library: enveLibraryProvider(for: book),
                            tint: ambient
                        )
                        .id(book.uniqueId)
                        .presentationDetents([.medium, .large])
                    }
                case .practice:
                    PlayerPracticeSheet(tint: ambient, chapters: sortedChapters)
                        .presentationDetents([.medium, .large])
                case .positions:
                    if let book = engine.playback.currentBook {
                        PlayerPositionHistorySheet(book: book)
                            .id(book.uniqueId)
                            .presentationDetents([.medium, .large])
                    }
                case .history:
                    if let book = engine.playback.currentBook {
                        PlaybackHistoryScreen(profileSession: profileSession, bookStableId: book.stableId, bookTitle: book.title)
                            .presentationDetents([.medium, .large])
                    }
                case .author:
                    if let author = engine.playback.currentBook?.author {
                        NavigationStack {
                            LibraryDetailListScreen(scope: .author(author))
                        }
                        .presentationDetents([.large])
                    }
                case .series:
                    if let series = engine.playback.currentBook?.seriesInfo?.name {
                        NavigationStack {
                            LibraryDetailListScreen(scope: .series(series))
                        }
                        .presentationDetents([.large])
                    }
                case .companions:
                    if let book = engine.playback.currentBook, let provider = companionProvider(for: book) {
                        PlayerCompanionSheet(book: book, provider: provider, tint: ambient)
                            .id(book.uniqueId)
                            .presentationDetents([.medium, .large])
                    }
                }
            }
            .hearthPresentationBackground()
            .presentationDragIndicator(.visible)
            .enveEnvironment()
        }
        .alert("Two places in this book", isPresented: syncConflictPresented) {
            if let conflict = playerVM.playbackConflict {
                Button("Stay here (\(HearthFormat.clock(conflict.local)))") {
                    playerVM.resolvePlaybackConflict(useServer: false)
                }
                Button("Go to server (\(HearthFormat.clock(conflict.server)))") {
                    playerVM.resolvePlaybackConflict(useServer: true)
                }
                Button("Not now", role: .cancel) { playerVM.dismissPlaybackConflict() }
            }
        } message: {
            Text("This device and the server remember different positions. Choose where to pick up.")
        }
        .hearthDismissGesture(.cover, isEnabled: presentation == .cover) { dismiss() }
    }

    @ViewBuilder
    private func content(book: Book) -> some View {
        if presentation == .dock {
            dockLayout(book: book)
        } else {
            resizingContent(book: book)
        }
    }

    private func resizingContent(book: Book) -> some View {
        GeometryReader { geo in
            let usesAccessibilityType = dynamicTypeSize.isAccessibilitySize
            let pose = hinge.pose(for: geo.size)
            let column = presentation == .cover && hinge.isKnown && !usesAccessibilityType ? geo.hearthSideColumn() : nil
            let arrangement = PlayerLayoutPolicy.arrangement(
                for: geo.size,
                usesAccessibilityType: usesAccessibilityType,
                pose: pose,
                fold: fold(in: geo)
            )
            let coverWidth = PlayerLayoutPolicy.coverWidth(
                for: geo.size,
                arrangement: arrangement,
                coverRatio: book.hearthCoverRatio,
                usesAccessibilityType: usesAccessibilityType,
                showsError: playerVM.error != nil
            )
            let showsTopRow = column == nil
            Group {
                if usesAccessibilityType {
                    ScrollView {
                        stackedLayout(book: book, coverWidth: coverWidth, showsTopRow: showsTopRow)
                    }
                    .scrollIndicators(.hidden)
                } else {
                    switch arrangement {
                    case .nightstand(let halves):
                        nightstandLayout(
                            book: book,
                            coverWidth: coverWidth,
                            halves: halves,
                            isWide: PlayerLayoutPolicy.nightstandFaceIsWide(width: geo.size.width),
                            showsTopRow: showsTopRow
                        )
                            .frame(width: geo.size.width, height: geo.size.height)
                    case .sideBySide:
                        sideBySideLayout(book: book, coverWidth: coverWidth, showsTopRow: showsTopRow, width: geo.size.width)
                            .frame(maxWidth: PlayerLayoutPolicy.sideBySideContentWidth)
                            .frame(width: geo.size.width, height: geo.size.height)
                            .background {
                                if pose == .book {
                                    HearthSpineShadow(axis: .vertical, depth: 1)
                                        .ignoresSafeArea()
                                }
                            }
                    case .stacked:
                        // Short panes must scroll to keep the top controls reachable.
                        ScrollView {
                            stackedLayout(book: book, coverWidth: coverWidth, showsTopRow: showsTopRow)
                                .frame(maxWidth: PlayerLayoutPolicy.stackedContentWidth)
                                .frame(maxWidth: .infinity, minHeight: geo.size.height)
                        }
                        .scrollIndicators(.hidden)
                        .scrollBounceBehavior(.basedOnSize)
                        .frame(width: geo.size.width, height: geo.size.height)
                    }
                }
            }
            .overlay(alignment: .topTrailing) {
                if let column {
                    sideChrome(column: column)
                }
            }
            .animation(reduceMotion ? nil : .smooth(duration: 0.35), value: arrangement)
        }
    }

    private func fold(in geo: GeometryProxy) -> FoldLine? {
        #if DEBUG
        return geo.hearthFold() ?? hinge.debugFold(canvas: geo.size)
        #else
        return geo.hearthFold()
        #endif
    }

    private func sideChrome(column: SideColumn) -> some View {
        VStack(spacing: 10) {
            closeOrDetailsButton
            readingOptionsMenu
            queueButton
            airPlayButton
        }
        .padding(.top, column.statusBarBottom + 8)
        .frame(width: column.width)
        .offset(x: column.width)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("player-side-chrome")
    }

    private func nightstandLayout(
        book: Book,
        coverWidth: CGFloat,
        halves: FoldLine.Halves,
        isWide: Bool,
        showsTopRow: Bool
    ) -> some View {
        VStack(spacing: 0) {
            VStack(spacing: 0) {
                if showsTopRow {
                    topRow
                        .padding(.horizontal, 20)
                        .padding(.top, 8)
                }
                nightstandFace(book: book, coverWidth: coverWidth, isWide: isWide)
                    .padding(.horizontal, isWide ? 36 : 24)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            .frame(height: halves.upperHeight)
            Spacer(minLength: 0)
            ViewThatFits(in: .vertical) {
                nightstandDeck(book: book, showsScrubScope: true)
                nightstandDeck(book: book, showsScrubScope: false)
            }
            .padding(.horizontal, 28)
            .padding(.bottom, 14)
            .frame(maxWidth: PlayerLayoutPolicy.sideBySideContentWidth)
            .frame(maxWidth: .infinity)
            .frame(height: halves.lowerHeight)
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Playback controls")
        }
        .background(alignment: .top) {
            HearthSpineShadow(axis: .horizontal, depth: 1)
                .frame(height: 84)
                .offset(y: halves.foldCenter - 42)
                .ignoresSafeArea(edges: .horizontal)
        }
    }

    @ViewBuilder
    private func nightstandFace(book: Book, coverWidth: CGFloat, isWide: Bool) -> some View {
        if isWide {
            HStack(spacing: 32) {
                artwork(book: book, coverWidth: coverWidth)
                VStack(alignment: .leading, spacing: 14) {
                    nightstandClock(size: 96)
                    nightstandTitle(book: book)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        } else {
            VStack(spacing: 14) {
                nightstandClock(size: 68)
                HStack(spacing: 20) {
                    artwork(book: book, coverWidth: coverWidth)
                    nightstandTitle(book: book)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
    }

    private func nightstandClock(size: CGFloat) -> some View {
        TimelineView(.everyMinute) { context in
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text(context.date, format: .dateTime.hour(.defaultDigits(amPM: .omitted)).minute())
                    .font(.hearthDisplay(size, weight: .medium))
                    .foregroundStyle(hearth.text)
                    .lineLimit(1)
                    .minimumScaleFactor(0.5)
                if let period = Self.dayPeriod(for: context.date) {
                    Text(period)
                        .font(.hearthUI(size * 0.22, weight: .semibold))
                        .foregroundStyle(hearth.text)
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(context.date, format: .dateTime.hour().minute()))
        }
        .accessibilityIdentifier("nightstand-clock")
    }

    private static func dayPeriod(for date: Date) -> String? {
        let cycle = Locale.autoupdatingCurrent.hourCycle
        guard cycle == .oneToTwelve || cycle == .zeroToEleven else { return nil }
        let calendar = Calendar.autoupdatingCurrent
        return calendar.component(.hour, from: date) < 12 ? calendar.amSymbol : calendar.pmSymbol
    }

    private func nightstandTitle(book: Book) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            if playerVM.sleepTimer != nil {
                Overline("Sleep · \(sleepLabel)", color: ambient)
            }
            if let overline = chapterOverline {
                Overline(overline, color: hearth.text)
                    .lineLimit(1)
            }
            Text(book.title)
                .font(.hearthDisplay(28, weight: .semibold))
                .foregroundStyle(hearth.text)
                .lineLimit(2)
                .minimumScaleFactor(0.8)
            if let author = book.author {
                authorButton(author, font: .hearthUI(16))
            }
        }
    }

    private func nightstandDeck(book: Book, showsScrubScope: Bool) -> some View {
        VStack(spacing: 0) {
            Spacer(minLength: 0)
            scrubSection(showsScope: showsScrubScope)
            Spacer(minLength: 16)
            transportRow(book: book, playSize: 108, skipSize: 76, spacing: 44)
            errorNotice(book: book)
            Spacer(minLength: 16)
            utilityRow(book: book, isNightstand: true)
            Spacer(minLength: 0)
        }
    }

    @ViewBuilder
    private func scrubSection(showsScope: Bool) -> some View {
        if showsScope {
            ribbonSection
        } else {
            scrubber
        }
    }

    private func dockLayout(book: Book) -> some View {
        GeometryReader { geo in
            if PlayerLayoutPolicy.nightstandFaceIsWide(width: geo.size.width) {
                wideDock(book: book, size: geo.size)
            } else {
                ViewThatFits(in: .vertical) {
                    dockColumn(book: book, showsScrubScope: true)
                    dockColumn(book: book, showsScrubScope: false)
                }
                .padding(.horizontal, 24)
                .padding(.vertical, 12)
                .frame(width: geo.size.width, height: geo.size.height)
            }
        }
    }

    private func wideDock(book: Book, size: CGSize) -> some View {
        let columnWidth = min(size.width * 0.3, 220)
        let coverHeight = max(72, min(size.height - 104, 220))
        return HStack(spacing: 28) {
            Button {
                onExpand?()
            } label: {
                VStack(alignment: .leading, spacing: 10) {
                    CoverTile(book: book, width: min(columnWidth, coverHeight / book.hearthCoverRatio), badges: false)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(book.title)
                            .font(.hearthDisplay(20, weight: .semibold))
                            .foregroundStyle(hearth.text)
                            .lineLimit(2)
                            .multilineTextAlignment(.leading)
                        if let author = book.author {
                            Text(author)
                                .font(.hearthUI(14))
                                .foregroundStyle(hearth.textSecondary)
                                .lineLimit(1)
                        }
                    }
                }
                .frame(width: columnWidth, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityLabel("Open player, \(book.title)")
            VStack(spacing: 12) {
                scrubber
                transportRow(book: book, playSize: 88, skipSize: 64, spacing: 36)
                errorNotice(book: book)
                utilityRow(book: book)
            }
        }
        .padding(.horizontal, 32)
        .padding(.vertical, 12)
        .frame(width: size.width, height: size.height)
    }

    private func dockColumn(book: Book, showsScrubScope: Bool) -> some View {
        VStack(spacing: 12) {
            Button {
                onExpand?()
            } label: {
                dockHeader(book: book)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityLabel("Open player, \(book.title)")
            scrubSection(showsScope: showsScrubScope)
            transportRow(book: book)
            errorNotice(book: book)
            utilityRow(book: book)
        }
    }

    private func dockHeader(book: Book) -> some View {
        HStack(spacing: 14) {
            CoverTile(book: book, width: 56 / book.hearthCoverRatio, badges: false, corner: 8)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 4) {
                if let overline = chapterOverline {
                    Overline(overline, color: hearth.text)
                        .lineLimit(1)
                }
                Text(book.title)
                    .font(.hearthDisplay(18, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .lineLimit(2)
                if let author = book.author {
                    Text(author)
                        .font(.hearthUI(13))
                        .foregroundStyle(hearth.textSecondary)
                        .lineLimit(1)
                }
            }
            Spacer(minLength: 0)
        }
    }

    private func stackedLayout(book: Book, coverWidth: CGFloat, showsTopRow: Bool) -> some View {
        VStack(spacing: 0) {
            if showsTopRow {
                topRow
                    .padding(.horizontal, 20)
            }
            Spacer(minLength: 12).layoutPriority(-2)
            if dynamicTypeSize.isAccessibilitySize {
                artwork(book: book, coverWidth: coverWidth)
            } else {
                flexibleArtwork(book: book, maxWidth: coverWidth)
            }
            Spacer(minLength: 16).layoutPriority(-2)
            titleBlock(book: book)
            Spacer(minLength: 8).layoutPriority(-2)
            ribbonSection
                .padding(.horizontal, 28)
            Spacer(minLength: 18).layoutPriority(-2)
            transportRow(book: book)
            errorNotice(book: book)
            Spacer(minLength: 16).layoutPriority(-2)
            utilityRow(book: book)
                .padding(.horizontal, 20)
        }
        .padding(.top, 8)
        .padding(.bottom, 14)
    }

    private func sideBySideLayout(book: Book, coverWidth: CGFloat, showsTopRow: Bool, width: CGFloat) -> some View {
        VStack(spacing: 0) {
            if showsTopRow {
                topRow
                    .padding(.horizontal, 20)
            }
            HStack(alignment: .center, spacing: 28) {
                VStack(spacing: 18) {
                    flexibleArtwork(book: book, maxWidth: coverWidth)
                    titleBlock(book: book)
                }
                .frame(maxWidth: .infinity)
                VStack(spacing: 0) {
                    Spacer(minLength: 0)
                    ribbonSection
                    Spacer(minLength: 18)
                    transportRow(book: book, spacing: PlayerLayoutPolicy.transportSpacing(sideBySideWidth: width))
                    errorNotice(book: book)
                    Spacer(minLength: 18)
                    utilityRow(book: book)
                    Spacer(minLength: 0)
                }
                .frame(maxWidth: .infinity)
            }
            .padding(.horizontal, 24)
            .frame(maxHeight: .infinity)
        }
        .padding(.top, 8)
        .padding(.bottom, 14)
    }

    private func flexibleArtwork(book: Book, maxWidth: CGFloat) -> some View {
        let ratio = book.hearthCoverRatio
        let minimum = min(96, maxWidth) * ratio
        return GeometryReader { bounds in
            let width = min(bounds.size.width, bounds.size.height / ratio)
            artwork(book: book, coverWidth: width)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .frame(minHeight: minimum, idealHeight: minimum, maxHeight: maxWidth * ratio)
        .layoutPriority(-1)
    }

    private func artwork(book: Book, coverWidth: CGFloat) -> some View {
        Group {
            if readModeOn, isReadAloudBook {
                PlayerReadAloudLyricsView(
                    book: book,
                    width: coverWidth,
                    currentTime: displayTime,
                    ambient: ambient,
                    onSeek: { playerVM.seek(to: $0) }
                )
            } else if liveCaptionsOn, liveCaptionsAvailable(for: book) {
                PlayerLiveCaptionsView(
                    book: book,
                    width: coverWidth,
                    duration: totalDuration,
                    currentTime: playerVM.progress,
                    ambient: ambient,
                    onSeek: { playerVM.seek(to: $0) }
                )
            } else {
                CoverTile(book: book, width: coverWidth)
                    .accessibilityHidden(true)
            }
        }
        .shadow(color: ambient.opacity(0.25), radius: 24, y: 8)
    }

    @ViewBuilder
    private func errorNotice(book: Book) -> some View {
        if let error = playerVM.error, !playerVM.isLoading {
            VStack(spacing: 8) {
                Text(error.localizedDescription)
                    .font(.hearthUI(13))
                    .fixedSize(horizontal: false, vertical: true)
                    .multilineTextAlignment(.center)
                Button("Retry") { engine.playback.play(book) }
                    .font(.hearthUI(15, weight: .semibold))
                    .accessibilityIdentifier("playback-retry")
            }
            .foregroundStyle(hearth.text)
            .padding(.horizontal, 24)
            .padding(.top, 10)
        }
    }

    private var topRow: some View {
        HStack {
            closeOrDetailsButton
            Spacer()
            readingOptionsMenu
            queueButton
            #if os(iOS) && canImport(GoogleCast)
            castButton
            #endif
            airPlayButton
        }
    }

    #if os(iOS) && canImport(GoogleCast)
    private var castButton: some View {
        let connection = profileSession.playback.cast.connection
        return PlayerCastButton(tint: connection == .disconnected ? hearth.text : ambient)
            .frame(width: 44, height: 44)
            .background {
                HearthChromeBackground(
                    shape: .circle,
                    fill: hearth.bgElevated,
                    stroke: hearth.hairline,
                    tint: hearth.bgElevated
                )
            }
            .accessibilityLabel("Cast")
            .accessibilityValue(castAccessibilityValue(connection))
    }

    private func castAccessibilityValue(_ connection: CastConnectionState) -> String {
        switch connection {
        case .disconnected: "Not connected"
        case .connecting: "Connecting"
        case .connected(let deviceName): "Connected to \(deviceName)"
        }
    }
    #endif

    @ViewBuilder
    private var closeOrDetailsButton: some View {
        if presentation == .page {
            GlyphButton(systemImage: "info.circle", label: "Book details") {
                if let book = engine.playback.currentBook {
                    onShowDetails?(book)
                }
            }
        } else {
            GlyphButton(systemImage: "chevron.down", label: "Close player") { dismiss() }
        }
    }

    private var airPlayButton: some View {
        PlayerAirPlayButton(tint: hearth.text, activeTint: ambient)
            .frame(width: 44, height: 44)
            .background {
                HearthChromeBackground(
                    shape: .circle,
                    fill: hearth.bgElevated,
                    stroke: hearth.hairline,
                    tint: hearth.bgElevated
                )
            }
            .accessibilityLabel("AirPlay")
    }

    @ViewBuilder
    private var readingOptionsMenu: some View {
        if let book = engine.playback.currentBook, book.isStorytellerReadAloud, profileSession.preferences.readingEnabled {
            GlyphButton(systemImage: "book", label: "Switch to reading") {
                let playback = profileSession.playback
                guard playback.controller.snapshot.currentBook?.uniqueId == book.uniqueId else { return }
                let position = playback.controller.snapshot.position
                if playerVM.heldPosition == nil { playerVM.holdPlace() }
                playback.controller.pause()
                playback.mediaOverlay.syncEbookPositionFromAudio(audioTime: position, book: book, authoritative: true)
                let target = book.readAloudSourceStableId.flatMap { profileSession.appState.bookInMemory(stableId: $0) }
                    ?? profileSession.appState.bookInMemory(uniqueId: book.uniqueId) ?? book
                engine.playback.presentReaderAfterDismissingPlayer(for: target, at: target.epubLocator)
            }
        } else if engine.playback.currentBook?.mediaType == .audiobook, profileSession.preferences.readingEnabled {
            Menu {
                if linkedEbook != nil {
                    Button("Switch to reading", systemImage: "book", action: switchToReading)
                }
                Button("Find this passage in ebook", systemImage: "text.magnifyingglass") {
                    activeSheet = .passage
                }
            } label: {
                Image(systemName: "book")
                    .font(.system(size: 17 * Hearth.visionFactor))
                    .frame(width: 44, height: 44)
                    .foregroundStyle(hearth.text)
                    .background {
                        HearthChromeBackground(shape: .circle, fill: hearth.bgElevated, stroke: hearth.hairline, tint: hearth.bgElevated)
                    }
                    .contentShape(Rectangle())
            }
            .accessibilityLabel("Reading options")
            .accessibilityShowsLargeContentViewer()
        }
    }

    private var queueButton: some View {
        let count = engine.playback.queue.entries.count
        return ZStack(alignment: .topTrailing) {
            GlyphButton(
                systemImage: "text.line.first.and.arrowtriangle.forward",
                label: count == 0 ? "Up Next" : "Up Next, \(count) items"
            ) {
                activeSheet = .queue
            }
            if count > 0 {
                Text(count > 99 ? "99+" : "\(count)")
                    .font(.hearthUI(9, weight: .bold).monospacedDigit())
                    .foregroundStyle(HearthPalette.readableForeground(on: ambient, dark: hearth.onEmber))
                    .padding(.horizontal, 5)
                    .frame(minWidth: 17, minHeight: 17)
                    .background(Capsule().fill(ambient))
                    .offset(x: 2, y: -1)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            }
        }
    }

    @ViewBuilder
    private func nextDownloadItem(_ selection: SeriesNextDownloadPolicy.Selection) -> some View {
        let next = selection.book
        let label = selection.label
        if engine.downloads.isDownloaded(next) {
            Button("Next downloaded · \(label)", systemImage: "checkmark.circle") {}
                .disabled(true)
        } else if engine.downloads.mostRelevantTask(for: next)?.isActive == true {
            Button("Downloading next · \(label)", systemImage: "arrow.down.circle.dotted") {}
                .disabled(true)
        } else {
            Button("Download next book · \(label)", systemImage: "arrow.down.circle") {
                PlatformHaptics.impact(.light)
                Task { await engine.downloads.download(next) }
            }
        }
    }

    private func companionProvider(for book: Book) -> EnveLibraryProvider? {
        guard book.source == .enveLibrary, book.mediaType == .audiobook, !profileSession.isRetired else { return nil }
        return profileSession.providerConnections.provider(for: book.providerId) as? EnveLibraryProvider
    }

    private func keepStorytellerPosition() {
        let playback = profileSession.playback
        let snapshot = playback.controller.snapshot
        guard let current = snapshot.currentBook, current.source == .storyteller else { return }
        if snapshot.isOverlayPlaybackActive {
            playback.mediaOverlay.syncEbookPositionFromAudio(audioTime: snapshot.position, book: current, authoritative: true)
        } else {
            let now = Date()
            Task {
                guard !profileSession.isRetired, profileSession.progress.syncProgressToServer else { return }
                _ = try? await playback.storytellerPositions.submitAudioPosition(
                    book: current, currentTime: snapshot.position, observedAt: now
                )
            }
        }
    }

    private func jumpToStorytellerPosition(_ position: StorytellerSyncedPosition) async -> Bool {
        let session = profileSession
        let playback = session.playback
        guard let book = playback.controller.snapshot.currentBook,
            StorytellerPositionKey(book: book) == position.key else { return false }
        if playback.controller.snapshot.isOverlayPlaybackActive {
            guard let timeline = playback.mediaOverlay.narrationTimeline(for: book),
                let target = timeline.resolveEPUB3Locator(locatorJSON: position.locatorJSON)
            else { return false }
            if playerVM.heldPosition == nil { playerVM.holdPlace() }
            playback.manager.positionHistory.recordJump(
                from: playback.controller.snapshot.position, reason: .seek, key: PositionHistoryKey(book: book)
            )
            playback.controller.seek(to: target.audioTime)
            playback.mediaOverlay.syncEbookPositionFromAudio(audioTime: target.audioTime, book: book, authoritative: true)
        } else {
            guard let provider = session.providerConnections.provider(for: book.providerId) as? StorytellerProvider,
                let target = try? await provider.pipelineAudiobookProgress(from: position, for: book),
                !session.isRetired, session.serverSyncEnabled, session.progress.syncProgressToServer,
                playback.controller.snapshot.currentBook?.uniqueId == book.uniqueId,
                playback.storytellerPositions.live.hasOffer(position.key)
            else { return false }
            if playerVM.heldPosition == nil { playerVM.holdPlace() }
            playerVM.seek(to: target.positionSeconds)
        }
        return true
    }

    // Only Enve Library receives a typed phrase; every other source searches on this device.
    private func enveLibraryProvider(for book: Book) -> EnveLibraryProvider? {
        guard book.source == .enveLibrary, !profileSession.isRetired else { return nil }
        return profileSession.providerConnections.provider(for: book.providerId) as? EnveLibraryProvider
    }

    private func switchToReading() {
        guard let ebook = linkedEbook else { return }
        PlatformHaptics.impact(.light)
        if engine.playback.currentBook?.source == .storyteller {
            if playerVM.heldPosition == nil { playerVM.holdPlace() }
            profileSession.playback.controller.pause()
        }
        engine.playback.presentReaderAfterDismissingPlayer(for: ebook)
    }

    private func titleBlock(book: Book) -> some View {
        VStack(spacing: 7) {
            if let overline = chapterOverline {
                Overline(overline, color: hearth.text)
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
            }
            Text(book.title)
                .font(.hearthDisplay(24, weight: .semibold))
                .foregroundStyle(hearth.text)
                .multilineTextAlignment(.center)
                .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 2)
                .fixedSize(horizontal: false, vertical: true)
            if let author = book.author {
                authorButton(author, font: .hearthUI(14))
            }
            if let series = book.seriesInfo, !book.isPodcastEpisode {
                Button {
                    activeSheet = .series
                } label: {
                    Text(series.sequence.map { "\(series.name) · Book \($0)" } ?? series.name)
                        .font(.hearthUI(12, weight: .semibold))
                        .foregroundStyle(hearth.textSecondary)
                        .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 5)
                        .background {
                            HearthChromeBackground(shape: .capsule, fill: hearth.bgElevated, stroke: hearth.hairline, tint: hearth.bgElevated)
                        }
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle())
                .accessibilityLabel("Series, \(series.name)")
                .accessibilityHint("Shows the series in order")
            }
        }
        .padding(.horizontal, 28)
    }

    private func authorButton(_ author: String, font: Font) -> some View {
        Button {
            activeSheet = .author
        } label: {
            Text(author)
                .font(font)
                .foregroundStyle(hearth.text)
                .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .accessibilityHint("Shows this author's books")
    }

    private var ribbonSection: some View {
        let controls = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(spacing: 8))
            : AnyLayout(HStackLayout(spacing: 8))
        return VStack(spacing: 6) {
            scrubber
            controls {
                PlayerScrubScopeToggle(
                    selection: Binding(
                        get: { activeScrubScope },
                        set: { scrubScope = $0 }
                    ),
                    chapterEnabled: chapterScrubbingAvailable,
                    tint: ambient
                )
                browseToggle
            }
            if let browse = playerVM.browse {
                PlayerBrowsePanel(
                    browse: browse,
                    chapters: sortedChapters,
                    tint: ambient,
                    previewBook: isReadAloudBook && !readModeOn ? playerVM.currentBook : nil
                ) { activeSheet = .practice }
                .transition(reduceMotion ? .opacity : .move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(reduceMotion ? nil : .snappy(duration: 0.22), value: playerVM.browse == nil)
    }

    private var browseToggle: some View {
        let browsing = playerVM.browse != nil
        return Button {
            PlatformHaptics.selection()
            if browsing {
                playerVM.followAudio()
            } else {
                playerVM.browseTimeline(to: playerVM.progress)
            }
        } label: {
            ViewThatFits(in: .horizontal) {
                Text(browsing ? "Follow" : "Preview").fixedSize()
                Image(systemName: browsing ? "waveform" : "binoculars")
            }
            .font(.hearthUI(13, weight: .semibold))
            .foregroundStyle(browsing ? HearthPalette.readableForeground(on: ambient, dark: hearth.onEmber) : hearth.text)
            .padding(.horizontal, 12)
            .frame(minWidth: 44, minHeight: 44)
            .background {
                HearthChromeBackground(
                    shape: .capsule, fill: browsing ? ambient : hearth.bgElevated,
                    stroke: hearth.hairline, tint: browsing ? ambient : hearth.bgElevated
                )
            }
            .contentShape(Capsule())
        }
        .buttonStyle(PressableStyle())
        .disabled(!playerVM.isPlaybackLoaded || playerVM.practice != nil)
        .accessibilityLabel(browsing ? "Follow audio" : "Browse while listening")
        .accessibilityHint(browsing ? "Returns the timeline to the narration" : "Drag the timeline to look ahead or back without moving playback")
    }

    private var scrubber: some View {
        VStack(spacing: dynamicTypeSize.isAccessibilitySize ? 0 : -10) {
            chapterRibbon
            scrubLabels
        }
    }

    private var chapterRibbon: some View {
        PlayerChapterRibbon(
            chapters: sortedChapters,
            duration: totalDuration,
            currentTime: playerVM.progress,
            scope: activeScrubScope,
            currentChapter: activeChapter,
            tint: ambient,
            landmarks: visibleLandmarks,
            previewBook: isReadAloudBook && !readModeOn ? playerVM.currentBook : nil,
            clubStop: clubStop.map { $0.fraction * totalDuration },
            browseTime: playerVM.browse?.position,
            practiceLoop: playerVM.practice?.loop,
            scrubTime: $scrubTime
        ) { time in
            guard playerVM.isPlaybackLoaded else { return }
            if playerVM.browse != nil {
                playerVM.browseTimeline(to: time)
            } else {
                playerVM.seek(to: playerVM.duration > 0 ? min(time, playerVM.duration) : time)
            }
        }
        .id(playerVM.currentBook?.stableId)
        .sheet(isPresented: $showingClubStop) {
            if let stableId = playerVM.currentBook?.stableId {
                ClubReadingStopSheet(
                    marks: totalDuration > 0 ? sortedChapters.map { ClubReadingStopMark(title: $0.title, fraction: min($0.end / totalDuration, 1)) } : [],
                    currentFraction: totalDuration > 0 ? min(playerVM.progress / totalDuration, 1) : 0,
                    initial: clubStop
                ) { ClubReadingStopStore.shared.set($0, for: stableId, profileID: profileSession.profile.id) }
                .enveEnvironment(session: profileSession)
            }
        }
        .hearthDismissGestureExclusion()
    }

    private var scrubLabels: some View {
        let labelLayout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(spacing: 0))
            : AnyLayout(HStackLayout(spacing: 8))
        return labelLayout {
            Text(scrubLeftLabel)
            Spacer()
            if let centerLabel = scrubCenterLabel {
                Text(centerLabel)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
                Spacer()
            }
            Text(scrubRightLabel)
                .frame(minWidth: 44, minHeight: 30, alignment: .trailing)
                .contentShape(Rectangle())
                .onTapGesture {
                    guard activeScrubScope == .book else { return }
                    showPercentRemaining.toggle()
                    PlatformHaptics.selection()
                }
        }
        .font(.hearthUI(13, weight: .semibold).monospacedDigit())
        .foregroundStyle(hearth.text)
    }

    private func transportRow(
        book: Book,
        playSize: CGFloat = 76,
        skipSize: CGFloat = 56,
        spacing: CGFloat = 38
    ) -> some View {
        HStack(spacing: spacing) {
            GlyphButton(
                systemImage: skipBackGlyph,
                size: skipSize,
                glyphSize: skipSize * 22 / 56,
                label: "Skip back \(Int(playerVM.preferences.skipBackwardAmount)) seconds"
            ) {
                PlatformHaptics.impact(.light)
                playerVM.skipBackward()
            }
            .disabled(!playerVM.isPlaybackLoaded)
            PlayerPlayCircle(isPlaying: playerVM.isPlaying, isLoading: playerVM.isLoading, tint: ambient, diameter: playSize) {
                PlatformHaptics.impact(.medium)
                if !playerVM.isPlaybackLoaded || playerVM.currentBook?.stableId != book.stableId {
                    engine.playback.play(book)
                } else {
                    playerVM.togglePlay()
                }
            }
            .disabled(playerVM.isLoading)
            GlyphButton(
                systemImage: skipForwardGlyph,
                size: skipSize,
                glyphSize: skipSize * 22 / 56,
                label: "Skip forward \(Int(playerVM.preferences.skipForwardAmount)) seconds"
            ) {
                PlatformHaptics.impact(.light)
                playerVM.skipForward()
            }
            .disabled(!playerVM.isPlaybackLoaded)
        }
    }

    private func utilityRow(book: Book, isNightstand: Bool = false) -> some View {
        HStack(spacing: isNightstand ? 10 : 8) {
            if isNightstand {
                PlayerUtilityPill(
                    glyph: "moon.zzz",
                    label: sleepLabel,
                    tint: playerVM.sleepTimer != nil ? ambient : nil,
                    large: true
                ) {
                    activeSheet = .sleep
                }
            }
            PlayerUtilityPill(glyph: "gauge.with.needle", label: speedLabel, large: isNightstand) { activeSheet = .speed }
            PlayerUtilityPill(glyph: "list.bullet", label: "Chapters", disabled: sortedChapters.isEmpty, large: isNightstand) {
                activeSheet = .chapters
            }
            if isReadAloudBook {
                PlayerUtilityPill(
                    glyph: nil,
                    usesReadAloudMark: true,
                    label: "Read",
                    tint: readModeOn ? ambient : nil,
                    large: isNightstand
                ) {
                    readModeOn.toggle()
                }
                .accessibilityIdentifier("Player.ReadModeToggle")
            }
            Menu {
                if !isNightstand {
                    Button {
                        activeSheet = .sleep
                    } label: {
                        Label(playerVM.sleepTimer != nil ? "Sleep · \(sleepLabel)" : "Sleep", systemImage: "moon.zzz")
                    }
                }
                if playerVM.isPlaybackLoaded {
                    if playerVM.browse != nil {
                        Button("Follow audio", systemImage: "waveform") { playerVM.followAudio() }
                    } else if playerVM.practice == nil {
                        Button("Browse while listening", systemImage: "binoculars") {
                            playerVM.browseTimeline(to: playerVM.progress)
                        }
                    }
                    if let held = playerVM.heldPosition {
                        Button("Back to where I left · \(HearthFormat.clock(held))", systemImage: "arrow.uturn.backward") {
                            playerVM.returnToHeld()
                        }
                        Button("Clear held place", systemImage: "pin.slash") { playerVM.clearHeldPlace() }
                    } else {
                        Button("Hold my place", systemImage: "pin") { playerVM.holdPlace() }
                    }
                    if book.mediaType == .audiobook, !book.isPodcastEpisode {
                        Button("Find in audiobook", systemImage: "magnifyingglass") { activeSheet = .find }
                    }
                    Button("Rewind, resume & practice", systemImage: "repeat") { activeSheet = .practice }
                    if #available(iOS 26.0, *) {
                        if presentation != .dock, liveCaptionsAvailable(for: book) {
                            Toggle("Live captions", systemImage: "captions.bubble", isOn: $liveCaptionsOn)
                        }
                    }
                    Menu("Timeline marks", systemImage: "flag") {
                        ForEach(PlayerLandmark.Kind.allCases, id: \.self) { kind in
                            Toggle(kind.title, systemImage: kind.systemImage, isOn: landmarkVisibility(kind))
                        }
                    }
                    if ClubReadingStop.isAvailable(to: profileSession), !book.isPodcastEpisode {
                        Button(clubStop.map { "Club stop · \($0.label)" } ?? "Club stopping point", systemImage: "flag.checkered") {
                            showingClubStop = true
                        }
                    }
                }
                if let next = nextInSeries {
                    nextDownloadItem(next)
                }
                Button("Audio", systemImage: "waveform") { activeSheet = .audio }
                Button {
                    activeSheet = .queue
                } label: {
                    let count = engine.playback.queue.entries.count
                    Label(count == 0 ? "Up Next" : "Up Next (\(count))", systemImage: "text.line.first.and.arrowtriangle.forward")
                }
                Button {
                    activeSheet = .bookmarks
                } label: {
                    Label("Bookmarks", systemImage: "bookmark")
                }
                if companionProvider(for: book) != nil {
                    Button("Companion PDFs", systemImage: "doc.richtext") { activeSheet = .companions }
                }
                Button {
                    activeSheet = .ambient
                } label: {
                    Label("Ambient sound", systemImage: "water.waves")
                }
                Button {
                    activeSheet = .positions
                } label: {
                    Label("Session history", systemImage: "clock.arrow.circlepath")
                }
                Button {
                    activeSheet = .history
                } label: {
                    Label("Playback & sync history", systemImage: "list.bullet.rectangle")
                }
                if profileSession.isOwner && !profileSession.isRetired && !book.isPodcastEpisode {
                    Button {
                        activeSheet = .story
                    } label: {
                        Label("Where was I?", systemImage: "book.pages")
                    }
                }
                if profileSession.isOwner && !profileSession.isRetired && BookIntelligenceSettingsStore.shared.showPlayerButton && !book.isPodcastEpisode {
                    Button {
                        activeSheet = .librarian
                    } label: {
                        Label("Ask the Librarian", systemImage: "books.vertical")
                    }
                }
            } label: {
                PlayerUtilityPillLabel(
                    glyph: "ellipsis",
                    label: nil,
                    tint: playerVM.sleepTimer != nil && !isNightstand ? ambient : nil,
                    large: isNightstand
                )
                .contentShape(Rectangle())
            }
            .accessibilityLabel("More player tools")
            .accessibilityValue(playerVM.sleepTimer != nil && !isNightstand ? "Sleep timer, \(sleepLabel)" : "")
        }
    }

    private var background: some View {
        hearth.bgSunken
            .overlay {
                if backgroundStyle == .albumArt {
                    if let book = engine.playback.currentBook, book.coverURL != nil {
                        CachedAsyncCoverImage(
                            url: book.coverURL, fallbackColor: "Blue",
                            headers: CachedAsyncCoverImage.authHeaders(for: book), book: book
                        )
                        .scaleEffect(1.2)
                        .blur(radius: 56, opaque: true)
                        .opacity(0.25)
                    }
                    EmberGlow(tint: ambient, isBreathing: playerVM.isPlaying)
                    LinearGradient(
                        colors: [.clear, .black.opacity(hearth.isInk ? 0.5 : 0.12)],
                        startPoint: UnitPoint(x: 0.5, y: 0.45),
                        endPoint: .bottom
                    )
                }
            }
            .clipped()
            .ignoresSafeArea()
            .accessibilityHidden(true)
            .allowsHitTesting(false)
    }

    private var displayTime: TimeInterval { scrubTime ?? playerVM.browse?.position ?? playerVM.progress }

    private var visibleLandmarks: [PlayerLandmark] {
        let hidden = listeningStore.hiddenLandmarkKinds(profileID: profileSession.profile.id)
        return landmarks.filter { !hidden.contains($0.kind) }
    }

    private func landmarkVisibility(_ kind: PlayerLandmark.Kind) -> Binding<Bool> {
        let profileID = profileSession.profile.id
        return Binding(
            get: { !listeningStore.hiddenLandmarkKinds(profileID: profileID).contains(kind) },
            set: { listeningStore.setLandmarkKind(kind, visible: $0, profileID: profileID) }
        )
    }

    private func refreshLandmarks() {
        guard let book = playerVM.currentBook else {
            landmarks = []
            return
        }
        let clips = Dictionary(
            AudiobookClipService.shared.clips(bookId: book.stableId).map { ($0.bookmarkId, $0.startTime...max($0.startTime, $0.endTime)) },
            uniquingKeysWith: { first, _ in first }
        )
        landmarks = PlayerLandmark.make(
            bookmarks: playerVM.bookmarks,
            clips: clips,
            sleepStarts: listeningStore.sleepStarts(for: book.stableId, profileID: profileSession.profile.id)
        )
    }

    private func refreshReadAloudAvailability() {
        // The book reports overlay support before the playback session is ready.
        let available = engine.playback.currentBook?.epub3Features?.hasMediaOverlay == true
            || profileSession.playback.mediaOverlay.activeResult != nil
        isReadAloudBook = available && profileSession.preferences.readingEnabled
        if !isReadAloudBook { readModeOn = false }
    }

    /// Captions stand in for read-along only when the audiobook has no EPUB text of its own or linked to it.
    private func liveCaptionsAvailable(for book: Book) -> Bool {
        book.mediaType == .audiobook && !book.isPodcastEpisode && linkedEbook == nil
            && book.epub3Features?.hasMediaOverlay != true && !isReadAloudBook
    }

    private var scrubScope: PlayerScrubScope {
        get { PlayerScrubScope(rawValue: scrubScopeRaw) ?? .book }
        nonmutating set { scrubScopeRaw = newValue.rawValue }
    }

    private var activeScrubScope: PlayerScrubScope {
        scrubScope == .chapter && chapterScrubbingAvailable ? .chapter : .book
    }

    private var clubStop: ClubReadingStop? {
        guard ClubReadingStop.isAvailable(to: profileSession), let book = playerVM.currentBook, !book.isPodcastEpisode else { return nil }
        return ClubReadingStopStore.shared.stop(for: book.stableId, profileID: profileSession.profile.id)
    }

    private var totalDuration: TimeInterval {
        max(playerVM.duration, engine.playback.currentDurationFallback)
    }

    private var currentChapterIndex: Int? {
        guard !sortedChapters.isEmpty else { return nil }
        return sortedChapters.lastIndex { $0.start <= displayTime } ?? 0
    }

    private var activeChapter: Chapter? {
        guard let index = currentChapterIndex else { return nil }
        return sortedChapters[index]
    }

    private var chapterScrubbingAvailable: Bool {
        guard let chapter = activeChapter, chapter.duration > 0 else { return false }
        return displayTime >= chapter.start && displayTime <= chapter.end
    }

    private var chapterOverline: String? {
        guard let index = currentChapterIndex else { return nil }
        let label = "Chapter \(index + 1)"
        let title = sortedChapters[index].title.trimmingCharacters(in: .whitespaces)
        if title.isEmpty || title.lowercased() == label.lowercased() { return label }

        if title.lowercased().hasPrefix("chapter") { return title }
        return "\(label) · \(title)"
    }

    private var scrubLeftLabel: String {
        guard activeScrubScope == .chapter, let chapter = activeChapter else {
            return HearthFormat.clock(displayTime)
        }
        return HearthFormat.duration(max(0, displayTime - chapter.start))
    }

    private var scrubCenterLabel: String? {
        guard let index = currentChapterIndex else { return nil }
        if activeScrubScope == .chapter {
            return chapterLabel(at: index)
        }
        let left = max(0, sortedChapters[index].end - displayTime)
        return HearthFormat.duration(left) + " in chapter"
    }

    private func chapterLabel(at index: Int) -> String {
        let fallback = "Chapter \(index + 1)"
        let title = sortedChapters[index].title.trimmingCharacters(in: .whitespaces)
        return title.lowercased().hasPrefix("chapter") ? title : fallback
    }

    private var scrubRightLabel: String {
        if activeScrubScope == .chapter, let chapter = activeChapter {
            let speed = playerVM.playbackSpeed
            let remaining = max(0, chapter.end - displayTime)
            let atSpeed = speed > 0 ? remaining / speed : remaining
            let base = "-" + HearthFormat.duration(atSpeed)
            return abs(speed - 1.0) < 0.01 ? base : base + " at " + speedLabel
        }
        return remainingLabel
    }

    private var remainingLabel: String {
        if showPercentRemaining {
            let fraction = totalDuration > 0 ? min(max(displayTime / totalDuration, 0), 1) : 0
            return "\(Int((fraction * 100).rounded()))% complete"
        }
        let speed = playerVM.playbackSpeed
        let remaining = max(0, totalDuration - displayTime)
        let atSpeed = speed > 0 ? remaining / speed : remaining
        let base = "-" + HearthFormat.duration(atSpeed)
        return abs(speed - 1.0) < 0.01 ? base : base + " at " + speedLabel
    }

    private var speedLabel: String {
        let rounded = (playerVM.playbackSpeed * 100).rounded() / 100
        return String(format: "%g×", rounded)
    }

    private var sleepLabel: String {
        guard playerVM.sleepTimer != nil else { return "Sleep" }
        if let sleepChapterLabel { return sleepChapterLabel }
        return HearthFormat.clock(playerVM.sleepTimerRemainingSeconds)
    }

    private static let skipGlyphSteps: Set<Int> = [10, 15, 30, 45, 60, 75, 90]

    private var skipBackGlyph: String {
        let n = Int(playerVM.preferences.skipBackwardAmount)
        return Self.skipGlyphSteps.contains(n) ? "gobackward.\(n)" : "gobackward"
    }

    private var skipForwardGlyph: String {
        let n = Int(playerVM.preferences.skipForwardAmount)
        return Self.skipGlyphSteps.contains(n) ? "goforward.\(n)" : "goforward"
    }

    private func rebuildChapters() {
        let playbackChapters = playerVM.currentBook?.chapters ?? []
        let presentedChapters = engine.playback.currentBook?.chapters ?? []
        let sourceChapters = !playbackChapters.isEmpty ? playbackChapters
            : !presentedChapters.isEmpty ? presentedChapters : playerVM.chapters
        let raw = sourceChapters.sorted {
            if $0.start == $1.start { return $0.end < $1.end }
            return $0.start < $1.start
        }

        sortedChapters = raw.enumerated().map { index, chapter in
            let start = max(chapter.start, 0)
            let nextStart = raw.indices.contains(index + 1) ? max(raw[index + 1].start, start) : nil
            let fallbackEnd = nextStart ?? (totalDuration > 0 ? totalDuration : start + 1)
            let repairedEnd = chapter.end > start ? chapter.end : fallbackEnd
            let end = max(min(repairedEnd, fallbackEnd), start + 1)
            return Chapter(id: chapter.id, start: start, end: end, title: chapter.title, index: chapter.index)
        }
    }

    private var syncConflictPresented: Binding<Bool> {
        Binding(
            get: { playerVM.playbackConflict != nil },
            set: { if !$0 { playerVM.dismissPlaybackConflict() } }
        )
    }

}

private enum PlayerSheet: String, Identifiable {
    case speed, sleep, chapters, bookmarks, audio, queue, ambient, librarian, story, passage, find, practice, history, positions, author, series,
        companions
    var id: String { rawValue }
}

private struct PlayerScrubScopeToggle: View {
    @Binding var selection: PlayerScrubScope
    let chapterEnabled: Bool
    let tint: Color

    @Environment(\.hearth) private var hearth

    var body: some View {
        HStack(spacing: 4) {
            ForEach(PlayerScrubScope.allCases) { scope in
                Button {
                    guard scope == .book || chapterEnabled else { return }
                    selection = scope
                    PlatformHaptics.selection()
                } label: {
                    Text(scope.title)
                        .font(.hearthUI(12, weight: selection == scope ? .semibold : .medium))
                        .foregroundStyle(foreground(for: scope))
                        .padding(.horizontal, 8)
                        .frame(minWidth: 76, minHeight: 36)
                        .background {
                            Capsule()
                                .fill(selection == scope ? tint : .clear)
                        }
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle())
                .disabled(scope == .chapter && !chapterEnabled)
                .accessibilityAddTraits(selection == scope ? .isSelected : [])
            }
        }
        .padding(.horizontal, 4)
        .background {
            HearthChromeBackground(
                shape: .capsule,
                fill: hearth.bgElevated,
                stroke: hearth.hairline,
                tint: hearth.bgElevated
            )
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Scrub range")
    }

    private func foreground(for scope: PlayerScrubScope) -> Color {
        if selection == scope {
            return HearthPalette.readableForeground(on: tint, dark: hearth.onEmber)
        }
        return hearth.text
    }
}

private struct PlayerPlayCircle: View {
    let isPlaying: Bool
    let isLoading: Bool
    let tint: Color
    var diameter: CGFloat = 76
    let action: () -> Void

    @Environment(\.hearth) private var hearth

    var body: some View {
        Button(action: action) {
            ZStack {
                HearthChromeBackground(
                    shape: .circle,
                    fill: tint,
                    tint: tint
                )
                .shadow(color: tint.opacity(0.35), radius: 18, y: 6)
                if isLoading {
                    ProgressView()
                        .tint(glyphColor)
                } else {
                    Image(systemName: isPlaying ? "pause.fill" : "play.fill")
                        .font(.hearthUI(diameter * 30 / 76, weight: .bold))
                        .foregroundStyle(glyphColor)
                        .offset(x: isPlaying ? 0 : 2)
                }
            }
            .frame(width: diameter, height: diameter)
            .contentShape(Circle())
        }
        .buttonStyle(PressableStyle())
        .accessibilityLabel(isPlaying ? "Pause" : "Play")
    }

    private var glyphColor: Color {
        HearthPalette.readableForeground(on: tint, dark: hearth.onEmber)
    }
}

private struct PlayerUtilityPill: View {
    let glyph: String?
    var usesReadAloudMark = false
    let label: String
    var tint: Color?
    var disabled = false
    var large = false
    let action: () -> Void

    var body: some View {
        Button {
            PlatformHaptics.selection()
            action()
        } label: {
            ViewThatFits(in: .horizontal) {
                PlayerUtilityPillLabel(glyph: glyph, usesReadAloudMark: usesReadAloudMark, label: label, tint: tint, large: large)
                PlayerUtilityPillLabel(glyph: glyph, usesReadAloudMark: usesReadAloudMark, label: nil, tint: tint, large: large)
            }
        }
        .buttonStyle(PressableStyle())
        .disabled(disabled)
        .accessibilityLabel(label)
    }
}

private struct PlayerUtilityPillLabel: View {
    let glyph: String?
    var usesReadAloudMark = false
    let label: String?
    let tint: Color?
    var large = false

    @Environment(\.hearth) private var hearth

    var body: some View {
        let fontSize: CGFloat = large ? 16 : 13
        HStack(spacing: 6) {
            if usesReadAloudMark {
                StorytellerReadAloudMark()
                    .frame(width: 13, height: 15)
            } else if let glyph {
                Image(systemName: glyph)
                    .font(.hearthUI(fontSize, weight: .medium))
            }
            if let label {
                Text(label)
                    .font(.hearthUI(fontSize, weight: .medium).monospacedDigit())
                    .lineLimit(1)
                    .minimumScaleFactor(0.75)
            }
        }
        .foregroundStyle(tint ?? hearth.text)
        .padding(.vertical, large ? 16 : 11)
        .padding(.horizontal, 6)
        .frame(maxWidth: .infinity, minHeight: large ? 58 : 44)
        .background {
            HearthChromeBackground(
                shape: .capsule,
                fill: hearth.bgElevated,
                stroke: tint?.opacity(0.5) ?? hearth.hairline,
                tint: tint ?? hearth.bgElevated
            )
        }
    }
}
