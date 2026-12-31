import SwiftUI

struct HearthScreen: View {

    var isActive: Bool = true
    let profileSession: ProfileSession

    init(isActive: Bool = true, profileSession: ProfileSession) {
        self.isActive = isActive
        self.profileSession = profileSession
        let preferences = profileSession.preferences.loadPreferences()
        _sectionOrder = State(initialValue: preferences.visibleHomeSections)
        #if os(iOS)
        _kavita = State(initialValue: HearthKavitaModel(session: profileSession))
        _kavitaHiddenLibraries = State(initialValue: preferences.excludedLibraryIds)
        #endif
    }

    @Environment(EnveEngine.self) private var engine
    @Environment(AppState.self) private var appState
    @Environment(ProfileSwitchCoordinator.self) private var profiles
    @Environment(\.hearth) private var hearth
    @Environment(\.mantelInset) private var mantelInset
    @Environment(\.facingPageBookId) private var facingPageBookId
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.showDownloadedLibrary) private var showDownloadedLibrary

    @State private var reading: [Book] = []
    @State private var listening: [Book] = []
    @State private var fresh: [Book] = []
    @State private var downloaded: [Book] = []
    @State private var rediscover: [RediscoverPick] = []
    @State private var rediscoverRefreshDate: Date?
    @State private var rediscoverLibraryCount: Int?
    @State private var heroTint: Color = Hearth.accent
    @State private var loaded = false
    @State private var seeAll: HearthSeeAll?
    @State private var lastOpenedBook: Book?
    @State private var pendingUnread: Book?
    @State private var showFilesImport = false
    @State private var showProfiles = false
    @State private var sectionOrder: [UserPreferences.HomeSection]
    @State private var heroCounterpartId: String?
    @State private var linkedEditions: [String: Book] = [:]
    @State private var readingGoal: ReadingGoalProgress?
    @Namespace private var coverNamespace

    #if os(iOS)
    @Environment(\.scenePhase) private var scenePhase
    @State private var clubDestination: HearthClubDestination?
    @State private var kavita: HearthKavitaModel
    @State private var kavitaDestination: HearthKavitaDestination?
    @State private var kavitaHiddenLibraries: Set<String>
    #endif

    private var profilesIcon: some View {
        Image(systemName: profileSession.profile.role == .child ? "figure.child.circle" : "person.crop.circle")
            .font(.hearthUI(22, weight: .medium))
            .foregroundStyle(hearth.ember)
            .frame(width: 44, height: 44)
    }

    private var shouldRefreshFeed: Bool {
        isActive && appState.presentation.selectedEbookForDetail == nil
    }

    private var lastOpened: LastOpenedBookStore { profileSession.lastOpened }

    var body: some View {
        GeometryReader { geo in
            ScrollView {
                VStack(alignment: .leading, spacing: 32) {
                    header

                    if !engine.downloads.isNetworkAvailable {
                        offlineBanner
                            .padding(.horizontal, 24)
                    }

                    if loaded {
                        quote
                            .padding(.horizontal, 24)
                    } else {
                        loadingLibrary
                            .padding(.horizontal, 24)
                    }

                    if let hero {
                        if hero.stableId != facingPageBookId {
                            HearthBookCard(book: hero, sourceLabel: sourceLabel(for: hero), prominent: true)
                                .contextMenu { markUnreadButton(for: hero) }
                                .padding(.horizontal, 24)
                        }
                        if hero.needsStoryReminder {
                            StoryCompanionButton(book: hero, session: profileSession)
                                .padding(.horizontal, 24)
                        }
                        if let readingGoal {
                            HearthGoalRing(progress: readingGoal, tint: heroTint)
                                .padding(.horizontal, 24)
                        }
                        HearthPulse(
                            activeCount: activeBookCount,
                            downloadedCount: downloaded.count,
                            freshCount: fresh.count,
                            tint: heroTint
                        )
                        .padding(.horizontal, 24)
                    } else if loaded {
                        emptyHearth
                            .padding(.horizontal, 24)
                    }

                    #if os(iOS)
                    StoryUpdatesShelf(session: profileSession)
                    if let clubs = profileSession.clubs {
                        HearthClubBooks(connections: clubs, session: profileSession) { clubDestination = $0 }
                    }
                    HearthKavitaShelves(model: kavita, shelf: { shelf(books: $0) }) { kavitaDestination = $0 }
                    if loaded, profileSession.hearthRoom.isShown {
                        HearthRoomSection(
                            session: profileSession,
                            desk: roomDesk,
                            arrivals: sectionOrder.contains(.recentlyAdded) ? shelfFresh : [],
                            goal: readingGoal,
                            width: HearthAdaptive.contentWidth(for: geo.size.width, maximum: HearthAdaptive.wideReadableWidth)
                        ) { book in
                            shelfMenu(for: book, dismissable: false)
                        }
                        // A switched profile starts from its own room, never the previous reader's books or passage.
                        .id(profileSession.profile.id)
                    }
                    #endif

                    ForEach(shownSections) { section in
                        homeSection(section)
                    }
                }
                .hearthReadableFrame(width: geo.size.width, maximum: HearthAdaptive.wideReadableWidth)
                .padding(.top, 8)
                .padding(.bottom, mantelInset + 16)
            }
            .environment(\.coverTransitionNamespace, coverNamespace)
            .scrollIndicators(.hidden)
            .refreshable {
                await engine.sync.manualSync()
                await engine.sources.refreshHearthCatalog()
                rediscoverRefreshDate = nil
                await load()
                #if os(iOS)
                await profileSession.clubs?.refreshSignedInClubs()
                await kavita.refresh()
                #endif
            }
        }
        #if os(iOS)
        .task(id: activeClubAccounts) {
            if activeClubAccounts != nil { await profileSession.clubs?.refreshSignedInClubs() }
        }
        // Shelves load once per set of visible connections; returning to Hearth reuses them and pull-to-refresh renews them.
        .task(id: kavitaScope) {
            guard isActive else { return }
            await kavita.sync(connections: kavitaConnections, hiddenLibraryKeys: kavitaHiddenLibraries)
        }
        .navigationDestination(item: $kavitaDestination) { destination in
            HearthKavitaScreen(destination: destination, model: kavita)
        }
        .sheet(item: $clubDestination, onDismiss: finishClubVisit) { destination in
            if let clubs = profileSession.clubs {
                HearthClubSheet(destination: destination, connections: clubs, session: profileSession) { clubDestination = nil }
                    .enveEnvironment(session: profileSession)
                    .hearthPresentationBackground()
            }
        }
        #endif
        .accessibilityIdentifier("hearth-screen")
        .navigationDestination(item: $seeAll) { destination in
            HearthSeeAllScreen(destination: destination)
        }
        .fullScreenCover(isPresented: $showProfiles) {
            NavigationStack { ProfilesScreen() }
                .enveEnvironment(session: profileSession)
        }
        // Presented from the screen, not the empty state, so the sheet outlives the first imported book.
        .sheet(isPresented: $showFilesImport) {
            SourcesFilesScreen(onAdded: { showFilesImport = false })
                .enveEnvironment(session: profileSession)
                .hearthPresentationBackground()
        }
        .background(HearthBackground())
        .task(id: "\(shouldRefreshFeed):\(lastOpened.openedAt?.timeIntervalSince1970 ?? 0)") {
            guard shouldRefreshFeed else { return }
            // Subscribe before the first load so imports finishing during it still trigger a reload.
            let changes = engine.library.libraryChanges()
            rediscoverRefreshDate = nil
            await load()
            guard !Task.isCancelled else { return }
            var pendingReload: Task<Void, Never>?
            defer { pendingReload?.cancel() }
            for await _ in changes {
                pendingReload?.cancel()
                pendingReload = Task {
                    try? await Task.sleep(nanoseconds: 150_000_000)
                    guard !Task.isCancelled else { return }
                    await load()
                }
            }
        }
        .task(id: shouldRefreshFeed) {
            guard shouldRefreshFeed else { return }
            for await _ in AppRefreshEvents.stream(names: [.bookProgressDidChange], debounce: .milliseconds(500)) {
                await load(rediscovering: false)
            }
        }
        .task {
            for await _ in NotificationCenter.default.notifications(named: .preferencesDidChange) {
                let preferences = profileSession.preferences.loadPreferences()
                sectionOrder = preferences.visibleHomeSections
                #if os(iOS)
                kavitaHiddenLibraries = preferences.excludedLibraryIds
                #endif
                rediscoverRefreshDate = nil
                await load()
            }
        }
        .toolbar(.hidden, for: .navigationBar)
        .confirmationDialog(
            "Mark as unread?",
            isPresented: Binding(
                get: { pendingUnread != nil },
                set: { if !$0 { pendingUnread = nil } }
            ),
            titleVisibility: .visible,
            presenting: pendingUnread
        ) { book in
            Button("Mark as Unread", role: .destructive) { markUnread(book) }
            Button("Cancel", role: .cancel) {}
        } message: { book in
            Text("Your place in \"\(book.title)\" goes back to the beginning wherever it syncs. Bookmarks, highlights, and downloads stay.")
        }
    }

    #if os(iOS)
    private var activeClubAccounts: String? {
        guard isActive, scenePhase == .active, let clubs = profileSession.clubs, clubs.hasSignedInInstance else { return nil }
        return clubs.signedInStores.map { $0.origin.id + "|" + ($0.account?.id ?? "") }.joined(separator: ",")
    }

    private func finishClubVisit() {
        guard let clubs = profileSession.clubs else { return }
        clubs.openQueuedBook(using: engine.playback)
        Task { await clubs.refreshSignedInClubs() }
    }

    private var kavitaConnections: [ServerConnection] {
        profileSession.preferences.readingEnabled ? engine.sources.activeConnections(type: .kavita) : []
    }

    private var kavitaScope: String {
        let connections = kavitaConnections.map { connection in
            [
                connection.id.uuidString, connection.name, connection.url, connection.username ?? "",
                (connection.selectedLibraryIds ?? []).sorted().joined(separator: ","),
            ].joined(separator: "|")
        }
        return ([String(isActive)] + connections + kavitaHiddenLibraries.sorted()).joined(separator: "\n")
    }
    #endif

    @ViewBuilder
    private func homeSection(_ section: UserPreferences.HomeSection) -> some View {
        switch section {
        case .continueReading:
            if !shelfReading.isEmpty {
                VStack(alignment: .leading, spacing: 14) {
                    ShelfHeader(title: "Continue Reading", actionTitle: "See all") {
                        seeAll = HearthSeeAll(title: "Continue Reading", kind: .reading)
                    }
                    HearthContinueCarousel(books: shelfReading, sourceLabel: sourceLabel, linkedEdition: { linkedEditions[$0.stableId] }) { book in
                        shelfMenu(for: book, dismissable: true)
                    }
                }
            }
        case .continueListening:
            if !shelfListening.isEmpty {
                VStack(alignment: .leading, spacing: 14) {
                    ShelfHeader(title: "Continue Listening", actionTitle: "See all") {
                        seeAll = HearthSeeAll(title: "Continue Listening", kind: .listening)
                    }
                    HearthContinueCarousel(books: shelfListening, sourceLabel: sourceLabel, linkedEdition: { linkedEditions[$0.stableId] }) { book in
                        shelfMenu(for: book, dismissable: true)
                    }
                }
            }
        case .recentlyAdded:
            if !shelfFresh.isEmpty {
                VStack(alignment: .leading, spacing: 14) {
                    ShelfHeader(title: "Recently Added", actionTitle: "See all") {
                        seeAll = HearthSeeAll(title: "Recently Added", kind: .fresh)
                    }
                    shelf(books: shelfFresh, scope: "fresh")
                }
            }
        case .rediscover:
            if !rediscover.isEmpty {
                HearthRediscoverShelf(picks: rediscover) { book in
                    shelfMenu(for: book, dismissable: true)
                }
            }
        case .downloaded:
            if !downloaded.isEmpty {
                VStack(alignment: .leading, spacing: 14) {
                    ShelfHeader(title: "On this device", actionTitle: "See all") { showDownloadedLibrary() }
                    shelf(books: downloaded, scope: "downloaded")
                }
            }
        case .doorways:
            if loaded, hero != nil {
                doorways
            }
        }
    }

    private var header: some View {
        TabHeader(overline: HearthFormat.greeting(), title: "Hearth") {
            if let synced = engine.sync.lastSyncDate {
                Text("Last progress check \(synced.formatted(.relative(presentation: .named)))")
                    .font(.hearthUI(11))
                    .foregroundStyle(hearth.textTertiary)
            }
            if engine.sources.recentCatalogRefreshFailed {
                NavigationLink {
                    LibraryHealthScreen(profileSession: profileSession)
                } label: {
                    HStack(spacing: 4) {
                        Text(catalogFailureMessage)
                            .multilineTextAlignment(.leading)
                        Image(systemName: "chevron.right")
                            .font(.hearthUI(9, weight: .semibold))
                            .accessibilityHidden(true)
                    }
                    .font(.hearthUI(11))
                    .foregroundStyle(hearth.textSecondary)
                    .frame(minHeight: 44, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle())
                .accessibilityHint("Opens Library Health")
                .accessibilityIdentifier("hearth-catalog-refresh-failure")
            }
        } trailing: {
            if profiles.isEnabled {
                Group {
                    if #available(iOS 18, *) {
                        NavigationLink { ProfilesScreen() } label: { profilesIcon }
                    } else {
                        // Pushing Profiles from Hearth can stall SwiftUI on iOS 17.
                        Button { showProfiles = true } label: { profilesIcon }
                    }
                }
                .accessibilityLabel("Profiles, \(profiles.activeProfile.name)")
                .accessibilityIdentifier("home-profiles")
            }
            NavigationLink {
                SettingsScreen(profileSession: profileSession)
            } label: {
                Image(systemName: "gearshape")
                    .font(.hearthUI(17, weight: .medium))
                    .foregroundStyle(hearth.textSecondary)
                    .frame(width: 40, height: 40)
                    .background {
                        Circle()
                            .fill(hearth.bgElevated)
                            .hearthOutlined(Circle())
                    }
            }
            .accessibilityLabel("Settings")
        }
    }

    private var catalogFailureMessage: String {
        let failed = profileSession.catalog.recentCatalogFailures
        let names = engine.sources.librarySourceSnapshot.connections
            .filter { failed.contains($0.id) }
            .map(\.name)
            .filter { !$0.isEmpty }
        switch names.count {
        case 0: return "Couldn't check for new books."
        case 1: return "Couldn't check \(names[0]) for new books."
        default: return "Couldn't check \(names.count) sources for new books."
        }
    }

    private var hero: Book? {
        [lastOpenedBook, engine.playback.currentBook, reading.first, listening.first, fresh.first]
            .compactMap { $0 }
            .first(where: profileSession.preferences.includesLibraryBook)
    }

    private var heroEditionIds: Set<String> {
        guard let hero else { return [] }
        return Set([hero.stableId, heroCounterpartId].compactMap { $0 })
    }

    private var shelfReading: [Book] {
        let excluded = heroEditionIds.union(pairedIntoOtherShelf)
        return reading.filter { !excluded.contains($0.stableId) }
    }

    private var shelfListening: [Book] {
        let excluded = heroEditionIds.union(pairedIntoOtherShelf)
        return listening.filter { !excluded.contains($0.stableId) }
    }

    // Linked editions on both continue shelves appear once, as a paired card on whichever shelf comes first.
    private var pairedIntoOtherShelf: Set<String> {
        guard let readingIndex = sectionOrder.firstIndex(of: .continueReading),
            let listeningIndex = sectionOrder.firstIndex(of: .continueListening)
        else { return [] }
        let kept = readingIndex < listeningIndex ? reading : listening
        return Set(kept.compactMap { linkedEditions[$0.stableId]?.stableId })
    }

    private var shelfFresh: [Book] {
        guard let hero else { return fresh }
        return fresh.filter { $0.stableId != hero.stableId }
    }

    // The room's shelves hold the same books as the rows it replaces, so those rows step aside.
    private var shownSections: [UserPreferences.HomeSection] {
        #if os(iOS)
        if profileSession.hearthRoom.device.display == .replacesRows {
            return sectionOrder.filter { ![.continueReading, .continueListening, .recentlyAdded].contains($0) }
        }
        #endif
        return sectionOrder
    }

    #if os(iOS)
    private var roomDesk: [Book] {
        HearthRoomRows.unique(sectionOrder.flatMap { section -> [Book] in
            switch section {
            case .continueReading: shelfReading
            case .continueListening: shelfListening
            default: []
            }
        })
    }
    #endif

    private var activeBookCount: Int {
        Set((reading + listening).map(\.stableId)).count
    }

    private func shelf(books: [Book], scope: String = "shelf") -> some View {
        let shelfRatio = books.map(\.hearthCoverRatio).max() ?? 1
        return ScrollView(.horizontal) {
            LazyHStack(alignment: .top, spacing: 16) {
                ForEach(books, id: \.stableId) { book in
                    let transitionID = "hearth-\(scope)|\(book.stableId)"
                    NavigationLink {
                        BookDetailScreen(book: book)
                            .coverTransitionDestination(transitionID)
                    } label: {
                        VStack(alignment: .center, spacing: 16) {
                            ShelfCoverCell(book: book, width: 96, cellRatio: shelfRatio, showsProgress: false)
                                .coverTransitionSource(transitionID)
                            VStack(alignment: .center, spacing: 2) {
                                Text(book.title)
                                    .font(.hearthDisplay(13, weight: .medium))
                                    .foregroundStyle(hearth.text)
                                    .lineLimit(2)
                                    .multilineTextAlignment(.center)
                                if let byline = shelfByline(for: book) {
                                    Text(byline)
                                        .font(.hearthUI(11))
                                        .foregroundStyle(hearth.textSecondary)
                                        .lineLimit(1)
                                        .multilineTextAlignment(.center)
                                }
                                HearthSourceBadge(text: sourceLabel(for: book))
                            }
                            .frame(width: 96, alignment: .center)
                        }
                    }
                    .buttonStyle(CoverLiftStyle())
                    .contextMenu {
                        shelfMenu(for: book, dismissable: false)
                    }
                }
            }
            // The ledge sits in front of the covers so their bindings tuck behind the shelf lip.
            .overlay(alignment: .top) {
                ShelfLedge()
                    .padding(.top, 96 * shelfRatio - 1)
                    .padding(.horizontal, -10)
                    .allowsHitTesting(false)
            }
            .padding(.horizontal, 24)
        }
        .scrollIndicators(.hidden)
    }

    @ViewBuilder
    private func shelfMenu(for book: Book, dismissable: Bool) -> some View {
        let plan = quickActionPlan(for: book)
        Section {
            if plan.canUseOffline || plan.offersServerActions {
                openButton(for: book)
            }
            if let linked = linkedEditions[book.stableId] {
                let linkedPlan = quickActionPlan(for: linked)
                if linkedPlan.canUseOffline || linkedPlan.offersServerActions {
                    openButton(for: linked)
                }
            }
            if dismissable {
                Button("Hide from Hearth", systemImage: "minus.circle") {
                    dismissFromShelf(book)
                }
            }
        }
        Section {
            if let notice = plan.serverNotice {
                Text(notice)
            }
            Button(
                book.isFinished ? "Mark Unfinished" : "Mark Finished",
                systemImage: book.isFinished ? "circle" : "checkmark.circle"
            ) {
                toggleFinished(book)
            }
            if hasProgress(book) {
                Button("Reset Progress", systemImage: "arrow.counterclockwise") {
                    resetProgress(book)
                }
            }
            markUnreadButton(for: book)
        }
    }

    private func openButton(for book: Book) -> some View {
        Button(book.mediaType == .ebook ? "Read" : "Listen", systemImage: book.mediaType == .ebook ? "book" : "play") {
            engine.playback.play(book)
        }
    }

    private func quickActionPlan(for book: Book) -> LibraryQuickActionPlan {
        LibraryQuickActionPlan.make(
            book: book,
            isDownloaded: engine.downloads.isLibraryDownloaded(book),
            isConnectionReachable: engine.downloads.isNetworkAvailable
                && !engine.library.unreachableCatalogProviderIds(for: .connection(book.providerId)).contains(book.providerId)
        )
    }

    @ViewBuilder
    private func markUnreadButton(for book: Book) -> some View {
        if engine.library.canMarkUnread(book) {
            Button("Mark as Unread", systemImage: "book.closed") {
                if engine.library.markUnreadNeedsConfirmation(book) {
                    pendingUnread = book
                } else {
                    markUnread(book)
                }
            }
        }
    }

    private func shelfByline(for book: Book) -> String? {
        if book.isPodcastEpisode {
            return book.podcastName ?? PodcastsFormat.displayAuthor(book.author)
        }
        return book.author
    }

    private var doorways: some View {
        VStack(alignment: .leading, spacing: 14) {
            ShelfHeader(title: "Doorways")
            VStack(spacing: 1) {
                HearthDoorway(glyph: "sparkles", title: "Discover", line: "Trending, bestsellers, and fresh releases") {
                    DiscoverScreen()
                }
                if hasPodcasts {
                    HearthDoorway(glyph: "dot.radiowaves.left.and.right", title: "Podcasts", line: "Your shows and new episodes") {
                        PodcastsHomeScreen()
                    }
                }
                if profileSession.isOwner && SettingsManager.shared.hardcoverApiKey != nil {
                    HearthDoorway(glyph: "person.2", title: "Hardcover", line: "Your reading circle") {
                        HardcoverHubScreen()
                    }
                }
            }
            .background(hearth.bgElevated)
            .clipShape(RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous))
            .hearthOutlined(RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous), raised: true)
            .padding(.horizontal, 24)
        }
    }

    private func sourceLabel(for book: Book) -> String {
        if let connection = engine.library.sourceConnection(for: book), !connection.name.isEmpty {
            return connection.name
        }
        return book.source.hearthDisplayName
    }

    private func hasProgress(_ book: Book) -> Bool {
        book.isFinished || book.currentTime > 0 || book.canonicalEbookProgress > 0.001
    }

    private var hasPodcasts: Bool {
        !profileSession.podcastSubscriptions.feeds.isEmpty
            || engine.sources.hasActiveConnection(type: .audiobookshelf)
    }

    private var quote: some View {
        let q = HearthQuotes.daily
        return VStack(alignment: .leading, spacing: 8) {
            Text("\u{201C}\(q.text)\u{201D}")
                .font(.hearthDisplay(16, weight: .regular))
                .italic()
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            Overline(q.author, color: hearth.textTertiary)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("hearth-quote")
    }

    private var loadingLibrary: some View {
        HStack(spacing: 10) {
            ProgressView()
                .tint(hearth.ember)
            Text("Loading your library…")
                .font(.hearthUI(13, weight: .medium))
                .foregroundStyle(hearth.textSecondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("hearth-loading")
    }

    private var offlineBanner: some View {
        Button {
            showDownloadedLibrary()
        } label: {
            HStack(spacing: 10) {
                Image(systemName: "wifi.slash")
                    .font(.hearthUI(13, weight: .medium))
                    .foregroundStyle(hearth.statusWarn)
                    .accessibilityHidden(true)
                Text("Offline. Your downloads are still here.")
                    .font(.hearthUI(13, weight: .medium))
                    .foregroundStyle(hearth.textSecondary)
                    .multilineTextAlignment(.leading)
                Spacer(minLength: 4)
                Image(systemName: "chevron.right")
                    .font(.hearthUI(11, weight: .semibold))
                    .foregroundStyle(hearth.textTertiary)
                    .accessibilityHidden(true)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 11)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .background {
                Capsule()
                    .fill(hearth.bgElevated)
                    .hearthOutlined(Capsule())
            }
            .contentShape(Capsule())
        }
        .buttonStyle(PressableStyle())
        .accessibilityHint("Shows downloaded books in Library")
        .accessibilityIdentifier("hearth-offline-banner")
    }

    private func dismissFromShelf(_ book: Book, includingLinked: Bool = true) {
        let linked = includingLinked ? linkedEditions[book.stableId]?.stableId : nil
        let ids = Set([book.stableId, linked].compactMap { $0 })
        for id in ids {
            profileSession.dismissedShelves.insert(stableId: id)
        }
        withAnimation(reduceMotion ? nil : .snappy) {
            reading.removeAll { ids.contains($0.stableId) }
            listening.removeAll { ids.contains($0.stableId) }
            rediscover.removeAll { ids.contains($0.id) }
        }
        PlatformHaptics.impact(.light)
    }

    private func toggleFinished(_ book: Book) {
        let updated = engine.library.toggleFinished(book)
        replaceShelfBook(updated)
        PlatformHaptics.impact(book.isFinished ? .light : .medium)
        Task { await load() }
    }

    private func resetProgress(_ book: Book) {
        engine.library.resetProgressToBeginning(for: book)
        dismissFromShelf(book, includingLinked: false)
        Task { await load() }
    }

    private func markUnread(_ book: Book) {
        reading.removeAll { $0.stableId == book.stableId }
        listening.removeAll { $0.stableId == book.stableId }
        if lastOpenedBook?.stableId == book.stableId {
            lastOpenedBook = nil
        }
        PlatformHaptics.impact(.light)
        Task {
            await engine.library.markUnread(book)
            await load()
        }
    }

    private func replaceShelfBook(_ book: Book) {
        if let index = reading.firstIndex(where: { $0.stableId == book.stableId }) {
            reading[index] = book
        }
        if let index = listening.firstIndex(where: { $0.stableId == book.stableId }) {
            listening[index] = book
        }
    }

    private var emptyHearth: some View {
        VStack(alignment: .leading, spacing: 18) {
            ZStack {
                EmberGlow(tint: Hearth.accent, isBreathing: true, intensity: 0.8)
                    .frame(height: 180)
                    .mask(EllipticalGradient(colors: [.black, .clear], center: .center, startRadiusFraction: 0.15, endRadiusFraction: 0.5))
                VStack(spacing: 0) {
                    Image(systemName: "books.vertical.fill")
                        .font(.hearthUI(44))
                        .foregroundStyle(hearth.ember)
                    ShelfLedge()
                        .frame(width: 120)
                }
            }
            .frame(maxWidth: .infinity)
            .accessibilityHidden(true)

            Text("Light the fire.")
                .font(.hearthDisplay(26))
                .foregroundStyle(hearth.text)
            Text("Connect a server or import your books, and your reading life gathers here.")
                .font(.hearthBody)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)

            NavigationLink {
                SourcesQuickConnectScreen()
            } label: {
                HStack(spacing: 8) {
                    Image(systemName: "server.rack")
                        .font(.hearthUI(15, weight: .semibold))
                    Text("Connect a server")
                        .font(.hearthUI(16, weight: .semibold))
                }
                .foregroundStyle(hearth.readableOnEmber)
                .padding(.horizontal, 24)
                .padding(.vertical, 14)
                .background {
                    HearthChromeBackground(shape: .capsule, fill: hearth.ember, tint: hearth.ember)
                }
            }
            .buttonStyle(PressableStyle())
            .accessibilityHint("Also offers every other source and restoring from a backup")
            .accessibilityIdentifier("hearth-empty-connect-server")

            SourcesCard {
                Button {
                    showFilesImport = true
                } label: {
                    SettingsLinkRow(
                        title: "Import a file",
                        subtitle: "Audiobooks and ebooks from Files or iCloud Drive",
                        systemImage: "folder"
                    )
                }
                .buttonStyle(PressableStyle())
                .accessibilityIdentifier("hearth-empty-import-file")
                SampleBookRow()
            }
        }
        .padding(.vertical, 12)
    }

    private func load(rediscovering: Bool = true) async {
        if let stableId = lastOpened.stableId {
            let book = await engine.library.book(stableId: stableId)
            // A retired profile's task must not clear the persisted last-opened book.
            guard !Task.isCancelled else { return }
            lastOpenedBook = book
            if book == nil {
                lastOpened.clear()
                if appState.currentBook?.stableId == stableId {
                    appState.currentBook = nil
                }
            }
        } else {
            lastOpenedBook = nil
        }
        let feed = await engine.library.hearthFeed(
            dismissedStableIds: profileSession.dismissedShelves.stableIds,
            currentStableId: hero?.stableId
        )
        guard !Task.isCancelled else { return }
        let feedReading = profileSession.preferences.readingEnabled ? feed.reading : []
        let listeningById = Dictionary(feed.listening.map { ($0.stableId, $0) }, uniquingKeysWith: { first, _ in first })
        var pairs: [String: Book] = [:]
        for book in feedReading where book.mediaType == .ebook {
            guard let other = await engine.library.linkedCounterpart(for: book),
                let audiobook = listeningById[other.stableId]
            else { continue }
            pairs[book.stableId] = audiobook
            pairs[audiobook.stableId] = book
        }
        guard !Task.isCancelled else { return }
        linkedEditions = pairs
        listening = feed.listening
        reading = feedReading
        fresh = feed.fresh.filter(profileSession.preferences.includesLibraryBook)
        downloaded = feed.downloaded.filter(profileSession.preferences.includesLibraryBook)
        loaded = true

        var shown = Set((listening + reading).map(\.stableId))
        if let hero { shown.insert(hero.stableId) }
        var indexedCount: Int?
        var refreshPicks = false
        if rediscovering, sectionOrder.contains(.rediscover) {
            indexedCount = await appState.bookStore.bookCount()
            let expired = rediscoverRefreshDate.map { Date().timeIntervalSince($0) >= 15 * 60 } ?? true
            refreshPicks = expired || indexedCount != rediscoverLibraryCount
        }
        guard !Task.isCancelled else { return }
        if refreshPicks {
            let picks = await rediscoverPicks(excluding: shown)
            guard !Task.isCancelled else { return }
            rediscover = picks
            rediscoverRefreshDate = Date()
            rediscoverLibraryCount = indexedCount
        } else {
            let currentBooks = await appState.bookStore.booksByStableIds(Set(rediscover.map(\.id)))
            var remaining: [RediscoverPick] = []
            for pick in rediscover where !shown.contains(pick.id) {
                guard let current = currentBooks[pick.id],
                    !RediscoverPolicy.isCompleted(current)
                else { continue }
                guard !Task.isCancelled else { return }
                if pick.reason != .waiting && pick.reason != .nextInSeries || !RediscoverPolicy.isStarted(current) {
                    remaining.append(RediscoverPick(book: current, reason: pick.reason))
                }
            }
            guard !Task.isCancelled else { return }
            rediscover = remaining
        }

        if let hero {
            heroTint = await profileSession.ambientColors.resolve(for: hero)
            var counterpart: Book?
            if hero.mediaType != .podcast {
                counterpart = await engine.library.linkedCounterpart(for: hero)
            }
            guard !Task.isCancelled else { return }
            heroCounterpartId = counterpart?.stableId
        } else {
            heroCounterpartId = nil
        }
        let goalStore = profileSession.readingGoal
        if goalStore.targetMinutes != nil, profileSession.preferences.readingEnabled {
            let ledger = await ReadingGoalLedger.load(session: profileSession)
            guard !Task.isCancelled else { return }
            readingGoal = goalStore.progress(ledger: ledger)
        } else {
            readingGoal = nil
        }
    }

    // Progress writes also notify library changes, so unchanged book counts reuse picks for 15 minutes.
    private func rediscoverPicks(excluding shown: Set<String>) async -> [RediscoverPick] {
        guard sectionOrder.contains(.rediscover) else { return [] }
        let library = profileSession.preferences
        let preferences = library.loadPreferences()
        let store = appState.bookStore
        var candidates: [RediscoverPolicy.Candidate] = []
        var cursor: String?
        while !Task.isCancelled {
            let page = await store.rediscoverCandidates(after: cursor, limit: 500)
            guard let last = page.last else { break }
            candidates.append(contentsOf: page.filter {
                library.readingEnabled || $0.mediaType != .ebook || $0.hasMediaOverlay
            })
            cursor = last.uniqueId
        }
        guard !Task.isCancelled else { return [] }
        let exclusions = RediscoverPolicy.Exclusions(
            stableIds: shown
                .union(profileSession.dismissedShelves.stableIds)
                .union(preferences.hiddenBookIds)
                .union(profileSession.deletedBooks.allDeleted),
            libraryKeys: preferences.excludedLibraryIds
        )
        let now = Date()
        let selections = await Task.detached(priority: .utility) { [candidates] in
            RediscoverPolicy.selections(from: candidates, now: now, calendar: .current, exclusions: exclusions)
        }.value
        guard !Task.isCancelled else { return [] }
        let books = await store.booksByStableIds(Set(selections.map(\.id)))
        return selections.compactMap { selection in
            books[selection.id].map { RediscoverPick(book: $0, reason: selection.reason) }
        }
    }
}

private struct HearthRediscoverShelf<MenuItems: View>: View {
    let picks: [RediscoverPick]
    @ViewBuilder let menu: (Book) -> MenuItems

    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .footnote) private var scaledCoverWidth: CGFloat = 104

    private var coverWidth: CGFloat { min(scaledCoverWidth, dynamicTypeSize.isAccessibilitySize ? 220 : 150) }

    private var shelfRatio: CGFloat {
        picks.map(\.book.hearthCoverRatio).max() ?? 1
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            ShelfHeader(title: "Rediscover")
            ScrollView(.horizontal) {
                LazyHStack(alignment: .top, spacing: 16) {
                    ForEach(picks) { pick in
                        cell(pick)
                    }
                }
                .overlay(alignment: .top) {
                    ShelfLedge()
                        .padding(.top, coverWidth * shelfRatio - 1)
                        .padding(.horizontal, -10)
                        .allowsHitTesting(false)
                }
                .padding(.horizontal, 24)
            }
            .scrollIndicators(.hidden)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("hearth-rediscover")
    }

    private func cell(_ pick: RediscoverPick) -> some View {
        let book = pick.book
        let transitionID = "hearth-rediscover|\(book.stableId)"
        return NavigationLink {
            BookDetailScreen(book: book)
                .coverTransitionDestination(transitionID)
        } label: {
            VStack(alignment: .center, spacing: 14) {
                ShelfCoverCell(book: book, width: coverWidth, cellRatio: shelfRatio, showsProgress: pick.reason != .waiting)
                    .coverTransitionSource(transitionID)
                VStack(alignment: .center, spacing: 6) {
                    reasonLabel(pick.reason)
                    Text(book.title)
                        .font(.hearthDisplay(13, weight: .medium))
                        .foregroundStyle(hearth.text)
                        .lineLimit(dynamicTypeSize.isAccessibilitySize ? 4 : 2)
                        .multilineTextAlignment(.center)
                    if let author = book.author, !author.isEmpty {
                        Text(author)
                            .font(.hearthUI(11))
                            .foregroundStyle(hearth.textSecondary)
                            .lineLimit(1)
                    }
                }
                .frame(width: coverWidth)
            }
        }
        .buttonStyle(CoverLiftStyle())
        .contextMenu { menu(book) }
        .accessibilityLabel(accessibilityLabel(for: pick))
        .accessibilityHint("Opens book details")
        .accessibilityAction(named: book.mediaType == .ebook ? "Read" : "Listen") {
            engine.playback.play(book)
        }
        .accessibilityIdentifier("hearth-rediscover-\(book.stableId)")
    }

    private func reasonLabel(_ reason: RediscoverPick.Reason) -> some View {
        HStack(spacing: 4) {
            Image(systemName: reason.glyph)
                .foregroundStyle(hearth.ember)
                .accessibilityHidden(true)
            Text(reason.label)
                .foregroundStyle(hearth.text)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
        }
        .font(.hearthUI(10, weight: .semibold))
        .padding(.horizontal, 8)
        .padding(.vertical, 4)
        .background {
            Capsule()
                .fill(hearth.emberSoft)
                .overlay(Capsule().strokeBorder(hearth.hairline.opacity(0.75), lineWidth: 1))
        }
    }

    private func accessibilityLabel(for pick: RediscoverPick) -> String {
        var parts = [pick.book.title]
        if let author = pick.book.author, !author.isEmpty { parts.append(author) }
        parts.append(pick.reason.label)
        return parts.joined(separator: ", ")
    }
}

private extension Book.BookSource {
    var hearthDisplayName: String {
        switch self {
        case .audiobookshelf: "Audiobookshelf"
        case .plex: "Plex"
        case .jellyfin: "Jellyfin"
        case .emby: "Emby"
        case .local: "On Device"
        case .smb: "SMB"
        case .webdav: "WebDAV"
        case .booklore: "Grimmory"
        case .realdebrid: "RealDebrid"
        case .torbox: "TorBox"
        case .komga: "Komga"
        case .kavita: "Kavita"
        case .opds: "OPDS"
        case .storyteller: "Storyteller"
        case .enveLibrary: "Enve Library"
        case .bookOrbit: "BookOrbit"
        case .silo: "Silo"
        case .oneDrive: "OneDrive"
        }
    }
}

private struct HearthSourceBadge: View {
    let text: String

    @Environment(\.hearth) private var hearth

    var body: some View {
        Text(text)
            .font(.hearthUI(10, weight: .semibold))
            .foregroundStyle(hearth.textTertiary)
            .lineLimit(1)
            .padding(.horizontal, 7)
            .padding(.vertical, 3)
            .background {
                Capsule()
                    .fill(hearth.bg.opacity(0.62))
                    .overlay(Capsule().strokeBorder(hearth.hairline.opacity(0.75), lineWidth: 1))
            }
    }
}

struct HearthGoalRing: View {
    let progress: ReadingGoalProgress
    let tint: Color

    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ScaledMetric(relativeTo: .body) private var ringSize: CGFloat = 46

    private var heading: String {
        let period = switch progress.period {
        case .day: "Daily"
        case .week: "Weekly"
        case .month: "Monthly"
        }
        return period + " " + progress.activity.rawValue + " goal"
    }

    var body: some View {
        HStack(spacing: 14) {
            ZStack {
                Circle()
                    .stroke(hearth.hairline, lineWidth: 5)
                Circle()
                    .trim(from: 0, to: progress.fraction)
                    .stroke(progress.isComplete ? hearth.statusOK : tint, style: StrokeStyle(lineWidth: 5, lineCap: .round))
                    .rotationEffect(.degrees(-90))
                    .animation(reduceMotion ? nil : .easeOut(duration: 0.5), value: progress.fraction)
                Text("\(progress.completedMinutes)")
                    .font(.hearthUI(13, weight: .bold))
                    .monospacedDigit()
                    .foregroundStyle(hearth.text)
                    .minimumScaleFactor(0.7)
            }
            .frame(width: ringSize, height: ringSize)
            .accessibilityHidden(true)

            VStack(alignment: .leading, spacing: 3) {
                Overline(heading, color: hearth.textTertiary)
                Text("\(progress.completedMinutes) of \(progress.targetMinutes) min")
                    .font(.hearthDisplay(17, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .monospacedDigit()
                Text(progress.isComplete ? "Goal met" : "\(progress.remainingMinutes) min to go")
                    .font(.hearthUI(12, weight: .medium))
                    .foregroundStyle(progress.isComplete ? hearth.statusOK : hearth.textSecondary)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 15)
        .padding(.vertical, 12)
        .background {
            RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous)
                .fill(hearth.bgElevated.opacity(0.82))
                .hearthOutlined(RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous), raised: true)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(heading)
        .accessibilityValue(
            progress.isComplete
                ? "\(progress.completedMinutes) of \(progress.targetMinutes) minutes, goal met"
                : "\(progress.completedMinutes) of \(progress.targetMinutes) minutes, \(progress.remainingMinutes) minutes to go"
        )
    }
}

struct HearthPulse: View {
    let activeCount: Int
    let downloadedCount: Int
    let freshCount: Int
    let tint: Color

    @Environment(\.hearth) private var hearth

    private let columns = Array(repeating: GridItem(.flexible(minimum: 58), spacing: 8), count: 3)

    var body: some View {
        VStack(alignment: .leading, spacing: 13) {
            HStack(spacing: 8) {
                Image(systemName: "books.vertical.fill")
                    .font(.hearthUI(12, weight: .semibold))
                    .foregroundStyle(tint)
                    .accessibilityHidden(true)
                Overline("Today's stack", color: hearth.textTertiary)
            }

            LazyVGrid(columns: columns, spacing: 8) {
                HearthPulseStat(icon: "flame", value: capped(activeCount, at: 32), label: "Continue", tint: tint)
                HearthPulseStat(icon: "arrow.down.circle", value: capped(downloadedCount, at: 16), label: "Saved", tint: hearth.statusOK)
                HearthPulseStat(icon: "sparkles", value: capped(freshCount, at: 12), label: "Added", tint: hearth.ember)
            }
        }
        .padding(15)
        .background {
            RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous)
                .fill(hearth.bgElevated.opacity(0.82))
                .hearthOutlined(RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous), raised: true)
        }
        .accessibilityElement(children: .contain)
    }

    private func capped(_ value: Int, at cap: Int) -> String {
        value >= cap ? "\(cap)+" : "\(value)"
    }
}

private struct HearthPulseStat: View {
    let icon: String
    let value: String
    let label: String
    let tint: Color

    @Environment(\.hearth) private var hearth

    var body: some View {
        VStack(spacing: 7) {
            Image(systemName: icon)
                .font(.hearthUI(13, weight: .semibold))
                .foregroundStyle(tint)
                .frame(height: 14)
            Text(value)
                .font(.hearthDisplay(19, weight: .semibold))
                .foregroundStyle(hearth.text)
                .lineLimit(1)
                .minimumScaleFactor(0.75)
            Text(label)
                .font(.hearthUI(10, weight: .medium))
                .foregroundStyle(hearth.textTertiary)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
        }
        .frame(maxWidth: .infinity)
        .frame(height: 82)
        .background {
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(hearth.bg.opacity(0.42))
                .overlay {
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .strokeBorder(hearth.hairline.opacity(0.75), lineWidth: 1)
                }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(label), \(value)")
    }
}
