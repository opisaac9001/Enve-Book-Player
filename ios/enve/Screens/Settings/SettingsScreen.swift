import SwiftUI

struct SettingsScreen: View {
    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @Environment(\.profileSession) private var profileSession

    @Environment(ProfileSwitchCoordinator.self) private var profiles

    @State private var showTour = false
    @State private var showBookClubs = false
    @State private var bookCounts: [UUID: Int] = [:]
    @State private var smbSources: [SMBLibrarySource] = []
    @State private var showArchived = false
    @State private var koReaderDetail: String?
    @State private var hardcoverDetail: String?
    @State private var syncDetail: String?
    @State private var metadataKeysDetailText: String?
    @State private var rejectedContentStore: RejectedContentStore
    @State private var searchText = ""
    @State private var searchExpanded = false
    @FocusState private var searchFocused: Bool
    @Environment(\.mantelInset) private var mantelInset

    init(profileSession: ProfileSession = .owner) {
        _rejectedContentStore = State(initialValue: profileSession.rejectedContent)
    }

    private var session: ProfileSession { profileSession ?? .owner }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 30) {
                header
                if searchText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    settingsHub
                } else {
                    searchResults
                        .simultaneousGesture(TapGesture().onEnded { searchFocused = false })
                }
            }
            .padding(.horizontal, 24)
            .padding(.top, 8)
            .padding(.bottom, 16)
        }
        .accessibilityIdentifier("settings-screen")
        .scrollIndicators(.hidden)
        .scrollDismissesKeyboard(.interactively)
        .background(HearthBackground())
        .toolbar(.hidden, for: .navigationBar)
        .hearthInteractiveBack()
        .safeAreaInset(edge: .bottom, spacing: 0) {
            HearthFloatingSearch(
                text: $searchText, expanded: $searchExpanded, focused: $searchFocused,
                restInset: mantelInset, prompt: "Search settings", label: "Search settings",
                focusOnPresentation: searchText.isEmpty
            )
        }
        .fullScreenCover(isPresented: $showTour) {
            HearthTour().enveEnvironment()
        }
        #if os(iOS)
        .sheet(isPresented: $showBookClubs, onDismiss: {
            session.clubs?.openQueuedBook(using: engine.playback)
        }) {
            if let clubs = session.clubs {
                ClubsHomeScreen(connections: clubs, session: session)
                    .enveEnvironment(session: session)
                    .hearthPresentationBackground()
            }
        }
        #endif
        .onAppear(perform: refreshDetailChips)
        .task {
            refreshDetailChips()
            await loadBookCounts()
        }
        .task {
            guard session.isOwner else { return }
            smbSources = await SMBLibraryService.shared.getSources()
        }
    }

    private var header: some View {
        HStack(alignment: .top, spacing: 14) {
            SettingsBackButton()
            VStack(alignment: .leading, spacing: 6) {
                Overline("Sources & settings")
                Text("Settings")
                    .font(.hearthScreenTitle)
                    .foregroundStyle(hearth.text)
            }
            Spacer(minLength: 0)
        }
    }

    private var sourcesSnapshot: SettingsSourcesSnapshot {
        engine.sources.settingsSnapshot
    }

    private var activeConnections: [ServerConnection] {
        sourcesSnapshot.activeConnections
    }

    private var archivedConnections: [ServerConnection] {
        sourcesSnapshot.archivedConnections
    }

    private var showsBookClubs: Bool {
        #if os(iOS)
        session.clubs != nil
        #else
        false
        #endif
    }

    @ViewBuilder
    private var settingsHub: some View {
        VStack(alignment: .leading, spacing: 12) {
            SourcesCard {
                entry(.sources)
                entry(.profiles)
            }
        }
        VStack(alignment: .leading, spacing: 12) {
            Overline("Preferences")
            SourcesCard {
                categoryLink("Appearance & navigation", "Theme, Home, library layout and accessibility", "paintbrush.fill") {
                    group(nil, [.appearance, .home, .libraryDisplay, .accessibility])
                }
                categoryLink("Reading", "Text, themes, voices and dictionaries", "book.fill") {
                    group(nil, [.readerDefaults, .narratorModels, .comicReader, .restReminder])
                    group("Words", [.dictionaries, .vocabulary])
                }
                categoryLink("Playback", "Speed, skips, sleep timer and podcasts", "play.circle.fill") {
                    group(nil, [.playback, .librarian, .podcastRoutines])
                }
            }
        }
        VStack(alignment: .leading, spacing: 12) {
            Overline("Library")
            SourcesCard {
                categoryLink("Books & metadata", "Pair editions, organize and recover books", "books.vertical.fill") {
                    group("Organize", [.collections, .bookSync, .storyAlign])
                    group("Catalogs & matching", [.metadataMatching, .pendingMatches, .externalServices, .metadataKeys])
                    group("Cleanup & recovery", [.duplicates, .hiddenBooks, .recentlyDeleted, .rejectedContent, .orphanedBooks])
                }
                categoryLink("Connected apps", session.isOwner ? "KOReader, Hardcover, Obsidian and Readwise" : "Export highlights to Readwise", "link") {
                    group(nil, [.koReader, .hardcover, .obsidian, .readwise])
                }
                if showsBookClubs { entry(.bookClubs) }
            }
        }
        VStack(alignment: .leading, spacing: 12) {
            Overline("Data & support")
            SourcesCard {
                if session.isOwner {
                    categoryLink("Sync & transfer", "iCloud, QR codes and encrypted backups", "arrow.left.arrow.right") {
                        group(nil, [.sync, .settingsBackup])
                    }
                }
                categoryLink("Downloads & storage", "Offline books, automatic downloads and cleanup", "arrow.down.circle.fill", detail: activeDownloadDetail) {
                    group(nil, [.downloads, .storage, .dataManagement])
                }
                categoryLink("Health & support", "Library status, history and reporting", "heart.text.square.fill") {
                    group(nil, [.libraryHealth, .playbackHistory, .reportIssue])
                    #if DEBUG
                    if session.isOwner {
                        SourcesCard {
                            settingsNav(SettingsParentGate { DiagnosticsScreen() }) {
                                SettingsLinkRow(title: "Diagnostics", subtitle: "Synthetic library tooling", systemImage: "ladybug.fill")
                            }
                        }
                    }
                    #endif
                }
                categoryLink("About Enve", "Version \(Self.versionString), news and tour", "info.circle.fill") {
                    group(nil, [.news, .tour, .video, .tipJar])
                }
            }
        }
    }

    private var sourceSummary: String {
        let count = activeConnections.count + smbSources.count
        let failures = activeConnections.filter { sourcesSnapshot.reauthConnectionIds.contains($0.id) }.count
        if let progress = sourcesSnapshot.importProgress, !progress.isComplete { return progress.displayText }
        guard count > 0 else { return "Add a source or import books" }
        let label = count == 1 ? "1 source" : "\(count) sources"
        guard failures > 0 else { return label + " · Add or manage sources" }
        return label + (failures == 1 ? " · 1 needs sign-in" : " · \(failures) need sign-in")
    }

    private func categoryLink<Content: View>(
        _ title: String, _ subtitle: String, _ icon: String, detail: String? = nil,
        @ViewBuilder content: @escaping () -> Content
    ) -> some View {
        NavigationLink {
            SettingsScaffold(overline: "Settings", title: title, subtitle: subtitle, content: content)
        } label: {
            SettingsLinkRow(title: title, subtitle: subtitle, detail: detail, systemImage: icon)
        }
        .buttonStyle(PressableStyle())
    }

    @ViewBuilder
    private func group(_ name: String?, _ destinations: [SettingsSearchDestination]) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            if let name { Overline(name) }
            SourcesCard {
                ForEach(destinations, id: \.self) { destination in
                    entry(destination)
                }
            }
        }
    }

    @ViewBuilder
    private func entry(_ destination: SettingsSearchDestination) -> some View {
        if let item = SettingsSearchItem.byDestination[destination], destination.isAvailable(owner: session.isOwner, clubs: showsBookClubs) {
            let row = SettingsLinkRow(
                title: item.title, subtitle: destination == .sources ? sourceSummary : item.subtitle,
                detail: detail(for: destination), systemImage: item.systemImage
            )
            switch destination {
            case .tour:
                Button { showTour = true } label: { row }
                    .buttonStyle(PressableStyle())
            case .bookClubs:
                Button { showBookClubs = true } label: { row }
                    .buttonStyle(PressableStyle())
                    .accessibilityIdentifier("settings-book-clubs")
            default:
                settingsNav(self.searchDestination(destination)) { row }
            }
        }
    }

    private func detail(for destination: SettingsSearchDestination) -> String? {
        switch destination {
        case .sync: syncDetail
        case .koReader: koReaderDetail
        case .hardcover: hardcoverDetail
        case .downloads: activeDownloadDetail
        case .metadataKeys: metadataKeysDetailText
        case .rejectedContent: rejectedContentStore.entries.isEmpty ? nil : String(rejectedContentStore.entries.count)
        default: nil
        }
    }

    @ViewBuilder
    private var searchResults: some View {
        let results = SettingsSearchItem.matches(searchText, owner: session.isOwner, clubs: showsBookClubs)
        if results.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                Text("No settings found")
                    .font(.hearthDisplay(20, weight: .semibold))
                    .foregroundStyle(hearth.text)
                Text("Try a feature, service, or setting name.")
                    .font(.hearthBody)
                    .foregroundStyle(hearth.textSecondary)
            }
            .padding(.vertical, 12)
        } else {
            VStack(alignment: .leading, spacing: 12) {
                Overline(results.count == 1 ? "1 result" : "\(results.count) results")
                SourcesCard {
                    ForEach(results) { entry($0.destination) }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    @ViewBuilder
    private func searchDestination(_ destination: SettingsSearchDestination) -> some View {
        switch destination {
        case .profiles: ProfilesScreen()
        case .sources:
            AnyView(SettingsScaffold(overline: "Settings", title: "Sources & imports", subtitle: sourceSummary) {
                connectionsCard
                group("Bring in a library", [.opds, .dragAndDrop, .podcastTransfer, .statsImport])
                group("Manage", [.advanced])
            })
        case .libraryHealth: LibraryHealthScreen(profileSession: session)
        case .opds: SettingsParentGate { SourcesOPDSBrowseScreen() }
        case .video: VideoPromoScreen()
        case .libraryDisplay: LibraryDisplayScreen(profileSession: session)
        case .metadataMatching: MetadataBatchScreen()
        case .pendingMatches: PendingMatchesScreen()
        case .collections: CollectionsScreen()
        case .duplicates: WorkSuggestionsScreen()
        case .bookSync: BookSyncScreen()
        case .storyAlign: StoryAlignScreen()
        case .koReader: KOReaderScreen()
        case .hardcover: HardcoverHubScreen()
        case .vocabulary: VocabularyHubScreen()
        case .dictionaries: DictionariesScreen()
        case .obsidian: ObsidianScreen()
        case .readwise: ReadwiseScreen()
        case .dragAndDrop: DragAndDropScreen()
        case .hiddenBooks: HiddenBooksScreen(profileSession: session)
        case .recentlyDeleted: RecentlyDeletedScreen()
        case .rejectedContent: RejectedContentScreen(profileSession: session)
        case .home: HomePreferencesScreen(profileSession: session)
        case .comicReader: ComicReaderSettingsScreen()
        case .restReminder: StoredRestReminderSettingsScreen()
        case .readerDefaults: ReaderDefaultsScreen()
        case .librarian: PlaybackScreen(profileSession: session, librarianOnly: true)
        case .playback: PlaybackScreen(profileSession: session)
        case .appearance: AppearanceScreen(profileSession: session)
        case .accessibility: AccessibilityScreen(profileSession: session)
        case .playbackHistory: PlaybackHistoryScreen(profileSession: session)
        case .downloads: DownloadsScreen()
        case .narratorModels: NarratorModelsScreen()
        case .storage: SettingsParentGate { StorageScreen(profileSession: session) }
        case .dataManagement: SettingsParentGate { DataManagementScreen() }
        case .settingsBackup: SettingsParentGate { SettingsBackupScreen() }
        case .sync: SyncScreen()
        case .achievements: AchievementsScreen()
        case .statsImport: StatsImportScreen()
        case .advanced:
            SettingsParentGate {
                SettingsScaffold(overline: "Sources & imports", title: "Server tools", subtitle: "Manage supported servers") { adminGroup }
            }
        case .podcastTransfer: SettingsParentGate { PodcastTransferScreen() }
        case .podcastRoutines: PodcastRoutinesScreen()
        case .externalServices: SettingsParentGate { ExternalServicesScreen() }
        case .metadataKeys:
            if session.isOwner { SettingsParentGate { MetadataKeysScreen() } }
        case .orphanedBooks: SettingsParentGate { OrphanedBookMatcherScreen() }
        case .news: NewsScreen()
        case .tipJar: TipJarScreen()
        case .reportIssue: ReportIssueScreen()
        case .bookClubs, .tour:
            EmptyView()
        }
    }

    private var connectionsCard: some View {
        SourcesCard {
            if let progress = sourcesSnapshot.importProgress, !progress.isComplete {
                HStack(spacing: 10) {
                    ProgressView()
                        .tint(hearth.ember)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(progress.headerText)
                            .font(.hearthCaption.weight(.medium))
                            .foregroundStyle(hearth.text)
                        Text(progress.displayText)
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                    }
                }
            }

            NavigationLink {
                SettingsParentGate { SourcesQuickConnectScreen() }
            } label: {
                HStack(spacing: 8) {
                    Image(systemName: "plus")
                        .font(.hearthUI(15, weight: .semibold))
                    Text("Add a source")
                        .font(.hearthUI(16, weight: .semibold))
                }
                .foregroundStyle(hearth.readableOnEmber)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 13)
                .background(hearth.ember, in: Capsule())
            }
            .buttonStyle(PressableStyle())

            if activeConnections.isEmpty && smbSources.isEmpty {
                Text("Nothing connected yet.")
                    .font(.hearthBody)
                    .foregroundStyle(hearth.textSecondary)
            }

            ForEach(activeConnections) { connection in
                NavigationLink {
                    SettingsParentGate { SourceDetailScreen(connectionId: connection.id) }
                } label: {
                    SettingsSourceRow(
                        connection: connection,
                        needsReauth: sourcesSnapshot.reauthConnectionIds.contains(connection.id),
                        bookCount: bookCounts[connection.id]
                    )
                }
                .buttonStyle(PressableStyle())
            }

            ForEach(smbSources) { source in
                SettingsSMBRow(source: source) {
                    guard (try? profiles.authorizeChanges(in: session)) != nil else { return }
                    Task {
                        await SMBLibraryService.shared.deleteSource(id: source.id)
                        smbSources = await SMBLibraryService.shared.getSources()
                    }
                }
            }

            if !archivedConnections.isEmpty {
                Button {
                    withAnimation(.snappy) { showArchived.toggle() }
                } label: {
                    HStack(spacing: 6) {
                        Image(systemName: "chevron.right")
                            .font(.hearthUI(11, weight: .semibold))
                            .rotationEffect(.degrees(showArchived ? 90 : 0))
                        Text("\(archivedConnections.count) archived")
                            .font(.hearthCaption)
                    }
                    .foregroundStyle(hearth.textTertiary)
                }
                if showArchived {
                    ForEach(archivedConnections) { connection in
                        NavigationLink {
                            SettingsParentGate { SourceDetailScreen(connectionId: connection.id) }
                        } label: {
                            SettingsSourceRow(connection: connection, needsReauth: false, bookCount: nil)
                                .opacity(0.55)
                        }
                        .buttonStyle(PressableStyle())
                    }
                }
            }
        }
    }

    private var activeDownloadDetail: String? {
        let active = engine.downloads.activeTasks.count
        let failed = engine.downloads.failedTasks.count
        let parts = [active > 0 ? "\(active) active" : nil, failed > 0 ? "\(failed) failed" : nil].compactMap { $0 }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private static let serverHubTypes: Set<ProviderType> = [
        .audiobookshelf, .plex, .jellyfin, .emby, .komga, .booklore, .silo, .kavita, .enveLibrary, .bookOrbit,
        .storyteller,
    ]

    private var adminConnections: [ServerConnection] {
        activeConnections.filter { Self.serverHubTypes.contains($0.type) }
    }

    @ViewBuilder
    private var adminGroup: some View {
        let connections = adminConnections
        VStack(alignment: .leading, spacing: 12) {
            SourcesCard {
                if connections.isEmpty {
                    Text("Server tools appear here once a supported source is connected.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                } else {
                    ForEach(connections) { connection in
                        settingsNav(AdminHubScreen(connection: connection)) {
                            SettingsLinkRow(title: connection.name, subtitle: "Server tools", systemImage: "server.rack")
                        }
                    }
                }
            }
        }
    }

    private static var versionString: String {
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "-"
        let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String
        if let build { return "\(version) (\(build))" }
        return version
    }

    private var metadataKeysDetail: String? {
        let google = !(SettingsManager.shared.googleBooksApiKey?.isEmpty ?? true)
        let comic = !(SettingsManager.shared.comicVineApiKey?.isEmpty ?? true)
        switch (google, comic) {
        case (true, true): return "2 saved"
        case (true, false), (false, true): return "1 saved"
        case (false, false): return nil
        }
    }

    private func refreshDetailChips() {
        if session.isOwner {
            koReaderDetail = KOReaderSyncService.shared.config.isConfigured ? "Connected" : nil
            hardcoverDetail = SettingsManager.shared.hardcoverApiKey == nil ? nil : "Connected"
            syncDetail = engine.sync.syncEnabled ? "On" : "Off"
        }
        metadataKeysDetailText = session.isOwner ? metadataKeysDetail : nil
    }

    private func settingsNav<Destination: View, Label: View>(
        _ destination: @autoclosure @escaping () -> Destination,
        @ViewBuilder label: () -> Label
    ) -> some View {
        NavigationLink {
            destination()
        } label: {
            label()
        }
        .buttonStyle(PressableStyle())
    }

    private func loadBookCounts() async {
        let counts = await engine.sources.bookCountsByConnection(activeConnections)
        guard !Task.isCancelled else { return }
        bookCounts = counts
    }
}

enum SettingsSearchDestination: String, CaseIterable {
    case readerDefaults, librarian
    case profiles, bookClubs, sources, libraryHealth, opds, video, libraryDisplay, metadataMatching, pendingMatches, collections, duplicates
    case bookSync, storyAlign, koReader, hardcover, vocabulary, dictionaries, obsidian, readwise, dragAndDrop
    case hiddenBooks, recentlyDeleted, rejectedContent, home, comicReader, restReminder, playback, appearance, accessibility
    case playbackHistory, downloads, narratorModels, storage, dataManagement, settingsBackup, sync, achievements, statsImport, advanced, metadataKeys
    case podcastTransfer, podcastRoutines, externalServices, orphanedBooks, news, tipJar, reportIssue, tour

    func isAvailable(owner: Bool, clubs: Bool) -> Bool {
        (owner || !isOwnerOnly) && (self != .bookClubs || clubs)
    }

    private var isOwnerOnly: Bool {
        [.koReader, .hardcover, .obsidian, .settingsBackup, .sync, .metadataKeys, .librarian].contains(self)
    }
}

struct SettingsSearchItem: Identifiable {
    let destination: SettingsSearchDestination
    let title: String
    let subtitle: String
    let systemImage: String
    let keywords: String

    var id: String { destination.rawValue }
    var searchableText: String { "\(title) \(subtitle) \(keywords)" }

    static func matches(_ searchText: String, owner: Bool, clubs: Bool) -> [SettingsSearchItem] {
        let words = searchText
            .folding(options: [.diacriticInsensitive, .caseInsensitive], locale: .current)
            .split(whereSeparator: \.isWhitespace)
        guard !words.isEmpty else { return [] }
        return SettingsSearchItem.all.filter { item in
            guard item.destination.isAvailable(owner: owner, clubs: clubs) else { return false }
            let haystack = item.searchableText.folding(
                options: [.diacriticInsensitive, .caseInsensitive],
                locale: .current
            )
            return words.allSatisfy { haystack.localizedStandardContains(String($0)) }
        }
    }

    static let byDestination = Dictionary(uniqueKeysWithValues: all.map { ($0.destination, $0) })

    static let all: [SettingsSearchItem] = [
        item(.readerDefaults, "Reader defaults", "Theme, text size, spacing and bionic reading", "textformat.size", "font minimum size line height ebook typography ereader"),
        item(.librarian, "Librarian setup", "Choose how Enve answers questions about your books", "books.vertical", "AI server apple intelligence provider model"),
        item(.profiles, "Profiles", "Separate libraries and positions for each person", "person.2.fill", "family child kids users accounts switch people household"),
        item(.bookClubs, "Book Clubs", "Read together, vote and discuss books with your library", "person.3.fill", "book clubs join server invitation account"),
        item(.sources, "Sources & imports", "Connections and server libraries", "server.rack", "add source smb plex jellyfin emby audiobookshelf komga kavita booklore silo enve library bookorbit sources servers login sign in local files"),
        item(.libraryHealth, "Library health", "Sources, sync, downloads, and this phone", "heart.text.square.fill", "status check catalog reading progress failed refresh retry reconnect problems errors"),
        item(.podcastTransfer, "Move your shows", "Subscriptions and listening history", "arrow.left.arrow.right", "podcast import export migration opml overcast pocket casts move your podcasts"),
        item(.podcastRoutines, "Podcast routines", "Episode queues from your shows", "list.bullet.rectangle", "podcasts newest next episodes unplayed playlist listening routines"),
        item(.opds, "OPDS catalogue", "Browse a feed, search it, and download", "tray.and.arrow.down.fill", "catalog feed opds search"),
        item(.video, "Video player", "The companion video app", "play.tv.fill", "plex movies television"),
        item(.libraryDisplay, "Library display", "Cards, titles, and grouping", "text.book.closed.fill", "covers shelves sort audiobooks only reading"),
        item(.externalServices, "Catalog privacy", "Catalog and metadata privacy", "hand.raised.fill", "privacy audible apple itunes google books open library comicvine network external services"),
        item(.metadataMatching, "Bulk metadata matching", "Match an entire library", "wand.and.stars", "google books comicvine isbn"),
        item(.pendingMatches, "Pending matches", "Review uncertain metadata", "checklist", "metadata review"),
        item(.collections, "Collections", "Smart and handmade shelves", "rectangle.stack.fill", "groups shelves"),
        item(.duplicates, "Possible duplicates", "Review duplicate books", "square.on.square", "copies identifiers"),
        item(.bookSync, "Pair ebook & audio", "Join ebook and audiobook editions", "arrow.left.arrow.right", "readaloud progress book sync pair linking"),
        item(.storyAlign, "StoryAlign", "Make read-aloud EPUBs", "waveform", "alignment audio text epub"),
        item(.koReader, "KOReader", "Share positions with your e-reader", "book.pages", "kosync progress"),
        item(.hardcover, "Hardcover", "Profile, goals, friends, and trending", "book.closed.fill", "social sync"),
        item(.vocabulary, "Vocabulary", "Saved words and flashcards", "character.book.closed.fill", "words study"),
        item(.dictionaries, "Dictionaries", "Offline StarDict lookups", "character.book.closed", "definition language"),
        item(.obsidian, "Obsidian", "Export notes as Markdown", "doc.text.fill", "vault highlights annotations"),
        item(.readwise, "Readwise", "Send a book's highlights when you choose", "highlighter", "highlights notes annotations export reader token"),
        item(.dragAndDrop, "Drag & drop", "Files dropped in from a computer", "arrow.down.doc.fill", "import files"),
        item(.hiddenBooks, "Hidden books", "Manage books hidden from the library", "eye.slash", "visibility"),
        item(.recentlyDeleted, "Recently deleted", "Recover removed books", "trash", "restore"),
        item(.rejectedContent, "Rejected content", "Items a source couldn't import", "exclamationmark.triangle.fill", "broken malformed skipped error"),
        item(.home, "Home & startup", "Start tab, last book and Hearth shelf order", "house.fill", "launch start screen reopen resume last book"),
        item(.comicReader, "Comic reader", "Streaming, preloading, and page cache", "books.vertical.fill", "cbz manga pages"),
        item(.restReminder, "Rest your eyes", "Reading break reminders", "eye", "eye strain break health timer look away"),
        item(.playback, "Playback controls", "Speed, skips, smart rewind, and sleep timer", "play.circle.fill", "audio shake snooze sleep health autoplay auto play continuous playback lock screen"),
        item(.appearance, "Appearance", "Theme, accent, and navigation", "paintbrush.fill", "dark light oled color dark mode light mode player background cover blur"),
        item(.accessibility, "Accessibility", "Vision-impaired mode and VoiceOver", "accessibility", "text size reduce motion"),
        item(.playbackHistory, "Playback & sync history", "Recent listening, sync results, and problems", "clock.arrow.circlepath", "activity log events errors conflicts progress resume failed"),
        item(.downloads, "Downloads", "Active, failed, and finished", "arrow.down.circle.fill", "offline queue"),
        item(.narratorModels, "Narrator models", "Offline voices, downloads, and storage", "waveform", "tts kokoro supertonic pocket speech narration"),
        item(.storage, "Storage", "Files on this phone and cleanup rules", "internaldrive.fill", "disk cache space auto-download automatic downloads keep next items offline auto download include ebooks companion ebooks series"),
        item(.dataManagement, "Data management", "Clear caches, metadata, or downloads", "trash.circle.fill", "erase reset cleanup"),
        item(.settingsBackup, "Backup & transfer", "Move settings between devices or save a backup", "arrow.left.arrow.right", "import export restore qr code six digits sign-in migration sources"),
        item(.sync, "iCloud sync", "iCloud across your devices", "icloud.and.arrow.up.fill", "cloud backup progress apple tv servers connections device progress"),
        item(.achievements, "Achievements", "Levels and milestones", "trophy.fill", "goals awards journal"),
        item(.statsImport, "Import listening history", "Bring stats in from another app", "square.and.arrow.down", "statistics data"),
        item(.advanced, "Server tools", "Administration and recovery", "gearshape.2.fill", "advanced developer diagnostics admin"),
        item(.metadataKeys, "Book details & API keys", "Automatic lookups, Google Books and ComicVine", "key.fill", "metadata credentials"),
        item(.orphanedBooks, "Recover progress from removed sources", "Re-home progress from removed sources", "questionmark.folder", "recovery missing orphaned books"),
        item(.news, "News", "Notes from the developer", "newspaper.fill", "updates changelog"),
        item(.tipJar, "Tip jar", "Support Enve", "heart.circle.fill", "donate"),
        item(.reportIssue, "Report an issue", "Send logs with secrets scrubbed", "exclamationmark.bubble.fill", "bug support feedback"),
        item(.tour, "Replay the tour", "See the welcome walkthrough again", "questionmark.circle.fill", "help onboarding tutorial"),
    ]

    private static func item(
        _ destination: SettingsSearchDestination,
        _ title: String,
        _ subtitle: String,
        _ systemImage: String,
        _ keywords: String
    ) -> SettingsSearchItem {
        SettingsSearchItem(
            destination: destination,
            title: title,
            subtitle: subtitle,
            systemImage: systemImage,
            keywords: keywords
        )
    }
}

private struct SettingsSourceRow: View {
    let connection: ServerConnection
    let needsReauth: Bool
    let bookCount: Int?

    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        HStack(spacing: 12) {
            SourcesProviderLogo(assetName: connection.iconAssetName, systemName: connection.iconSystemName)
            VStack(alignment: .leading, spacing: 2) {
                Text(connection.name)
                    .font(.hearthBody.weight(.medium))
                    .foregroundStyle(hearth.text)
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                Text(URL(string: connection.url)?.host ?? connection.url)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer()
            if let bookCount {
                Text(bookCount.formatted())
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.text)
            }
            Circle()
                .fill(statusColor)
                .frame(width: 8, height: 8)
            Image(systemName: "chevron.right")
                .font(.hearthUI(12, weight: .semibold))
                .foregroundStyle(hearth.textTertiary)
        }
        .contentShape(Rectangle())
    }

    private var statusColor: Color {
        if needsReauth { return hearth.statusWarn }
        return connection.isConnected ? hearth.statusOK : hearth.textTertiary
    }
}

private struct SettingsSMBRow: View {
    let source: SMBLibrarySource
    let onDelete: () -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var isScanning = false

    var body: some View {
        HStack(spacing: 12) {
            SourcesProviderLogo(assetName: nil, systemName: "externaldrive.connected.to.line.below")
            VStack(alignment: .leading, spacing: 2) {
                Text(source.name)
                    .font(.hearthBody.weight(.medium))
                    .foregroundStyle(hearth.text)
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                Text("\(source.hostname)/\(source.shareName)")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
            }
            Spacer()
            if isScanning {
                ProgressView().tint(hearth.ember)
            }
        }
        .contentShape(Rectangle())
        .contextMenu {
            Button {
                isScanning = true
                Task {
                    _ = try? await SMBLibraryService.shared.scanLibrary(source, mode: .quick)
                    NotificationCenter.default.post(name: .localLibraryUpdated, object: nil)
                    isScanning = false
                }
            } label: {
                Label("Scan again", systemImage: "arrow.triangle.2.circlepath")
            }
            Button(role: .destructive, action: onDelete) {
                Label("Remove", systemImage: "trash")
            }
        }
    }
}
