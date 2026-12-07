import SwiftUI

struct SettingsScreen: View {
    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @Environment(\.mantelInset) private var mantelInset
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
    @State private var isSearchPresented = false
    @FocusState private var isSearchFocused: Bool

    init(profileSession: ProfileSession = .owner) {
        _rejectedContentStore = State(initialValue: profileSession.rejectedContent)
    }

    private var session: ProfileSession { profileSession ?? .owner }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 30) {
                header
                if !isSearchPresented || searchText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    connectedServicesGroup
                    settingsHub
                } else {
                    searchResults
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
            searchDock
                .padding(.horizontal, 24)
                .padding(.bottom, isSearchFocused ? 8 : mantelInset)
        }
        .onChange(of: isSearchPresented) { _, presented in
            if presented {
                isSearchFocused = true
            }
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

    private var settingsHub: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Browse")
            SourcesCard {
                NavigationLink {
                    ProfilesScreen()
                } label: {
                    SettingsLinkRow(
                        title: "Profiles",
                        subtitle: "Separate libraries and positions for each person",
                        systemImage: "person.2.fill"
                    )
                }
                if showsBookClubs {
                    Button {
                        showBookClubs = true
                    } label: {
                        SettingsLinkRow(
                            title: "Book Clubs",
                            subtitle: "Connect a server, join clubs, and manage your account",
                            systemImage: "person.3.fill"
                        )
                    }
                    .buttonStyle(PressableStyle())
                    .accessibilityIdentifier("settings-book-clubs")
                }
                settingsNav(
                    settingsCategory(
                        title: "Imports & companion apps",
                        subtitle: "Bring in books and podcasts, or find a companion app"
                    ) { sourceUtilitiesGroup }
                ) {
                    SettingsLinkRow(
                        title: "Imports & companion apps",
                        subtitle: "Podcasts, OPDS catalogs, and the Enve video app",
                        systemImage: "square.and.arrow.down.on.square.fill"
                    )
                }
                settingsNav(
                    settingsCategory(
                        title: "Library & content",
                        subtitle: "How books are organized, matched, and connected"
                    ) { libraryGroup }
                ) {
                    SettingsLinkRow(
                        title: "Library & content",
                        subtitle: "Display, metadata, collections, and reading tools",
                        systemImage: "books.vertical.fill"
                    )
                }
                settingsNav(
                    settingsCategory(
                        title: "Playback & experience",
                        subtitle: "Tune how Enve looks, sounds, and behaves"
                    ) { experienceGroup }
                ) {
                    SettingsLinkRow(
                        title: "Playback & experience",
                        subtitle: "Home, playback, appearance, and accessibility",
                        systemImage: "play.circle.fill"
                    )
                }
                settingsNav(
                    settingsCategory(
                        title: "Downloads & sync",
                        subtitle: "Offline files, storage, and iCloud sync"
                    ) { storageGroup }
                ) {
                    SettingsLinkRow(
                        title: "Downloads & sync",
                        subtitle: "Downloads, storage, data, and iCloud",
                        detail: activeDownloadDetail,
                        systemImage: "icloud.fill"
                    )
                }
                settingsNav(
                    settingsCategory(
                        title: "Stats & history",
                        subtitle: "Milestones and listening history from other apps"
                    ) { statsGroup }
                ) {
                    SettingsLinkRow(
                        title: "Stats & history",
                        subtitle: "Achievements and imported listening history",
                        systemImage: "chart.bar.fill"
                    )
                }
                settingsNav(
                    SettingsParentGate {
                        settingsCategory(
                            title: "Advanced",
                            subtitle: "Server administration, API keys, and recovery tools"
                        ) { adminGroup }
                    }
                ) {
                    SettingsLinkRow(
                        title: "Advanced",
                        subtitle: "Server tools, API keys, and diagnostics",
                        systemImage: "gearshape.2.fill"
                    )
                }
                settingsNav(
                    settingsCategory(
                        title: "About Enve",
                        subtitle: "Version, news, support, and the welcome tour"
                    ) { aboutGroup }
                ) {
                    SettingsLinkRow(
                        title: "About Enve",
                        subtitle: "Version \(Self.versionString), news, and support",
                        systemImage: "info.circle.fill"
                    )
                }
                settingsNav(TipJarScreen()) {
                    SettingsLinkRow(title: "Tip jar", subtitle: "Entirely optional", systemImage: "heart.circle.fill")
                }
            }
        }
    }

    @ViewBuilder
    private var searchDock: some View {
        if isSearchPresented {
            HStack(spacing: 10) {
                HStack(spacing: 10) {
                    Image(systemName: "magnifyingglass")
                        .font(.hearthUI(15, weight: .medium))
                        .foregroundStyle(hearth.textTertiary)
                    TextField("Search settings", text: $searchText)
                        .font(.hearthBody)
                        .foregroundStyle(hearth.text)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .submitLabel(.search)
                        .focused($isSearchFocused)
                    if !searchText.isEmpty {
                        Button {
                            searchText = ""
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .font(.hearthUI(16))
                                .foregroundStyle(hearth.textTertiary)
                                .frame(minWidth: 44, minHeight: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Clear search")
                    }
                }
                .padding(.leading, 15)
                .padding(.trailing, searchText.isEmpty ? 15 : 3)
                .frame(minHeight: 50)
                .background {
                    Capsule()
                        .fill(hearth.bgElevated)
                        .overlay(Capsule().strokeBorder(hearth.hairline, lineWidth: 1))
                        .shadow(color: .black.opacity(0.12), radius: 14, y: 5)
                }

                Button {
                    dismissSearch()
                } label: {
                    Text("Done")
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .font(.hearthUI(14, weight: .semibold))
                .foregroundStyle(hearth.ember)
                .buttonStyle(.plain)
            }
            .transition(.move(edge: .trailing).combined(with: .opacity))
        } else {
            HStack {
                Spacer()
                Button {
                    withAnimation(.snappy) {
                        isSearchPresented = true
                    }
                } label: {
                    Image(systemName: "magnifyingglass")
                        .font(.system(size: 18 * Hearth.visionFactor, weight: .semibold))
                        .foregroundStyle(hearth.text)
                        .frame(width: 52, height: 52)
                        .background {
                            Circle()
                                .fill(hearth.bgElevated)
                                .overlay(Circle().strokeBorder(hearth.hairline, lineWidth: 1))
                                .shadow(color: .black.opacity(0.14), radius: 14, y: 5)
                        }
                }
                .buttonStyle(PressableStyle())
                .accessibilityLabel("Search settings")
                .accessibilityShowsLargeContentViewer()
            }
            .transition(.scale(scale: 0.8, anchor: .trailing).combined(with: .opacity))
        }
    }

    private func dismissSearch() {
        isSearchFocused = false
        searchText = ""
        withAnimation(.snappy) {
            isSearchPresented = false
        }
    }

    @ViewBuilder
    private var searchResults: some View {
        let results = filteredSearchItems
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
                    ForEach(results) { item in
                        if item.destination == .tour || item.destination == .bookClubs {
                            Button {
                                if item.destination == .tour {
                                    showTour = true
                                } else {
                                    isSearchFocused = false
                                    showBookClubs = true
                                }
                            } label: {
                                SettingsLinkRow(
                                    title: item.title,
                                    subtitle: item.subtitle,
                                    systemImage: item.systemImage
                                )
                            }
                            .buttonStyle(PressableStyle())
                        } else {
                            settingsNav(searchDestination(item.destination)) {
                                SettingsLinkRow(
                                    title: item.title,
                                    subtitle: item.subtitle,
                                    systemImage: item.systemImage
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private var filteredSearchItems: [SettingsSearchItem] {
        let words = searchText
            .folding(options: [.diacriticInsensitive, .caseInsensitive], locale: .current)
            .split(whereSeparator: \.isWhitespace)
        guard !words.isEmpty else { return [] }
        return SettingsSearchItem.all.filter { item in
            guard session.isOwner || !item.destination.isOwnerOnly else { return false }
            guard item.destination != .bookClubs || showsBookClubs else { return false }
            let haystack = item.searchableText.folding(
                options: [.diacriticInsensitive, .caseInsensitive],
                locale: .current
            )
            return words.allSatisfy { haystack.localizedStandardContains(String($0)) }
        }
    }

    @ViewBuilder
    private func searchDestination(_ destination: SettingsSearchDestination) -> some View {
        switch destination {
        case .profiles: ProfilesScreen()
        case .sources:
            settingsCategory(title: "Sources & servers", subtitle: "Connections, imports, and server libraries") { sourcesGroup }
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
                settingsCategory(title: "Advanced", subtitle: "Server administration, API keys, and recovery tools") { adminGroup }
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

    private var connectedServicesGroup: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Connected services")
            connectionsCard
        }
    }

    private var sourcesGroup: some View {
        VStack(alignment: .leading, spacing: 12) {
            connectionsCard
            sourceUtilitiesGroup
        }
    }

    private var sourceUtilitiesGroup: some View {
        SourcesCard {
            settingsNav(SettingsParentGate { PodcastTransferScreen() }) {
                SettingsLinkRow(
                    title: "Move your podcasts",
                    subtitle: "Import and export subscriptions and listening history",
                    systemImage: "arrow.left.arrow.right"
                )
            }
            settingsNav(PodcastRoutinesScreen()) {
                SettingsLinkRow(
                    title: "Listening routines",
                    subtitle: "Queues that pick fresh episodes from your shows",
                    systemImage: "list.bullet.rectangle"
                )
            }
            settingsNav(SettingsParentGate { SourcesOPDSBrowseScreen() }) {
                SettingsLinkRow(
                    title: "OPDS catalogue",
                    subtitle: "Browse a feed, search it, and download",
                    systemImage: "tray.and.arrow.down.fill"
                )
            }
            settingsNav(VideoPromoScreen()) {
                SettingsLinkRow(title: "Video player", subtitle: "Now its own free app", systemImage: "play.tv.fill")
            }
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
            .padding(.top, 4)
        }
    }

    private var libraryGroup: some View {
        VStack(alignment: .leading, spacing: 12) {
            SourcesCard {
                settingsNav(LibraryDisplayScreen(profileSession: session)) {
                    SettingsLinkRow(title: "Library display", subtitle: "Cards, titles, grouping", systemImage: "text.book.closed.fill")
                }
                settingsNav(SettingsParentGate { ExternalServicesScreen() }) {
                    SettingsLinkRow(
                        title: "External services",
                        subtitle: "Choose which public catalogs Enve can contact",
                        systemImage: "hand.raised.fill"
                    )
                }
                settingsNav(MetadataBatchScreen()) {
                    SettingsLinkRow(
                        title: "Bulk metadata matching",
                        subtitle: "Match an entire library at once",
                        systemImage: "wand.and.stars"
                    )
                }
                settingsNav(PendingMatchesScreen()) {
                    SettingsLinkRow(title: "Pending matches", subtitle: "Review uncertain metadata matches", systemImage: "checklist")
                }
                settingsNav(CollectionsScreen()) {
                    SettingsLinkRow(title: "Collections", subtitle: "Smart and handmade shelves", systemImage: "rectangle.stack.fill")
                }
                settingsNav(WorkSuggestionsScreen()) {
                    SettingsLinkRow(
                        title: "Possible duplicates",
                        subtitle: "Review copies that share an identifier",
                        systemImage: "square.on.square"
                    )
                }
                settingsNav(BookSyncScreen()) {
                    SettingsLinkRow(title: "Book sync", subtitle: "Ebook and audiobook, joined", systemImage: "arrow.left.arrow.right")
                }
                settingsNav(StoryAlignScreen()) {
                    SettingsLinkRow(title: "StoryAlign", subtitle: "Make read-aloud EPUBs", systemImage: "waveform")
                }
                if session.isOwner {
                    settingsNav(KOReaderScreen()) {
                        SettingsLinkRow(
                            title: "KOReader",
                            subtitle: "Share positions with your e-reader",
                            detail: koReaderDetail,
                            systemImage: "book.pages"
                        )
                    }
                    settingsNav(HardcoverHubScreen()) {
                        SettingsLinkRow(
                            title: "Hardcover",
                            subtitle: "Profile, goals, friends, trending",
                            detail: hardcoverDetail,
                            systemImage: "book.closed.fill"
                        )
                    }
                }
            }
            SourcesCard {
                settingsNav(VocabularyHubScreen()) {
                    SettingsLinkRow(title: "Vocabulary", subtitle: "Saved words and flashcards", systemImage: "character.book.closed.fill")
                }
                settingsNav(DictionariesScreen()) {
                    SettingsLinkRow(title: "Dictionaries", subtitle: "Offline StarDict lookups", systemImage: "character.book.closed")
                }
                if session.isOwner {
                    settingsNav(ObsidianScreen()) {
                        SettingsLinkRow(title: "Obsidian", subtitle: "Notes as Markdown, into your vault", systemImage: "doc.text.fill")
                    }
                }
                settingsNav(ReadwiseScreen()) {
                    SettingsLinkRow(title: "Readwise", subtitle: "Send a book's highlights when you choose", systemImage: "highlighter")
                }
                settingsNav(DragAndDropScreen()) {
                    SettingsLinkRow(title: "Drag & drop", subtitle: "Files dropped in from a computer", systemImage: "arrow.down.doc.fill")
                }
                settingsNav(HiddenBooksScreen(profileSession: session)) {
                    SettingsLinkRow(title: "Hidden books", systemImage: "eye.slash")
                }
                settingsNav(RecentlyDeletedScreen()) {
                    SettingsLinkRow(title: "Recently deleted", systemImage: "trash")
                }
                settingsNav(RejectedContentScreen(profileSession: session)) {
                    SettingsLinkRow(
                        title: "Rejected content",
                        subtitle: "Items a source couldn't import",
                        detail: rejectedContentStore.entries.isEmpty ? nil : "\(rejectedContentStore.entries.count)",
                        systemImage: "exclamationmark.triangle.fill"
                    )
                }
            }
        }
    }

    private var experienceGroup: some View {
        VStack(alignment: .leading, spacing: 12) {
            SourcesCard {
                settingsNav(HomePreferencesScreen(profileSession: session)) {
                    SettingsLinkRow(title: "Home & startup", subtitle: "Start tab and Hearth shelf order", systemImage: "house.fill")
                }
                settingsNav(ComicReaderSettingsScreen()) {
                    SettingsLinkRow(
                        title: "Comic reader",
                        subtitle: "Streaming, preloading, and page cache",
                        systemImage: "books.vertical.fill"
                    )
                }
                settingsNav(StoredRestReminderSettingsScreen()) {
                    SettingsLinkRow(title: "Rest your eyes", subtitle: "Reading break reminders", systemImage: "eye")
                }
                settingsNav(PlaybackScreen(profileSession: session)) {
                    SettingsLinkRow(title: "Playback", subtitle: "Speed, skips, smart rewind, sleep timer", systemImage: "play.circle.fill")
                }
                settingsNav(AppearanceScreen(profileSession: session)) {
                    SettingsLinkRow(title: "Appearance", subtitle: "Theme, accent, navigation", systemImage: "paintbrush.fill")
                }
                settingsNav(AccessibilityScreen(profileSession: session)) {
                    SettingsLinkRow(title: "Accessibility", subtitle: "Vision-impaired mode, VoiceOver", systemImage: "accessibility")
                }
            }
        }
    }

    private var storageGroup: some View {
        VStack(alignment: .leading, spacing: 12) {
            SourcesCard {
                settingsNav(LibraryHealthScreen(profileSession: session)) {
                    SettingsLinkRow(
                        title: "Library health",
                        subtitle: "Sources, sync, downloads, and this phone",
                        systemImage: "heart.text.square.fill"
                    )
                }
                settingsNav(PlaybackHistoryScreen(profileSession: session)) {
                    SettingsLinkRow(
                        title: "Playback & sync history",
                        subtitle: "Recent listening, sync results, and problems",
                        systemImage: "clock.arrow.circlepath"
                    )
                }
                settingsNav(DownloadsScreen()) {
                    SettingsLinkRow(
                        title: "Downloads",
                        subtitle: "Active, failed, and finished",
                        detail: activeDownloadDetail,
                        systemImage: "arrow.down.circle.fill"
                    )
                }
                settingsNav(NarratorModelsScreen()) {
                    SettingsLinkRow(
                        title: "Narrator models",
                        subtitle: "Offline voices, downloads, and storage",
                        systemImage: "waveform"
                    )
                }
                settingsNav(SettingsParentGate { StorageScreen(profileSession: session) }) {
                    SettingsLinkRow(
                        title: "Storage",
                        subtitle: "What's on the phone, and the cleanup rules",
                        systemImage: "internaldrive.fill"
                    )
                }
                settingsNav(SettingsParentGate { DataManagementScreen() }) {
                    SettingsLinkRow(
                        title: "Data management",
                        subtitle: "Clear caches, metadata, or downloads",
                        systemImage: "trash.circle.fill"
                    )
                }
                if session.isOwner {
                    settingsNav(SyncScreen()) {
                        SettingsLinkRow(
                            title: "Sync",
                            subtitle: "iCloud progress and library sources",
                            detail: syncDetail,
                            systemImage: "icloud.and.arrow.up.fill"
                        )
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

    private var statsGroup: some View {
        VStack(alignment: .leading, spacing: 12) {
            SourcesCard {
                settingsNav(AchievementsScreen()) {
                    SettingsLinkRow(title: "Achievements", subtitle: "Levels and milestones", systemImage: "trophy.fill")
                }
                settingsNav(StatsImportScreen()) {
                    SettingsLinkRow(
                        title: "Import listening history",
                        subtitle: "Bring stats in from elsewhere",
                        systemImage: "square.and.arrow.down"
                    )
                }
            }
        }
    }

    private static let serverHubTypes: Set<ProviderType> = [
        .audiobookshelf, .plex, .jellyfin, .emby, .komga, .booklore, .silo, .kavita, .bookOrbit,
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

                Divider().overlay(hearth.hairline)

                if session.isOwner {
                    settingsNav(MetadataKeysScreen()) {
                        SettingsLinkRow(
                            title: "Metadata API keys",
                            subtitle: "Google Books and ComicVine",
                            detail: metadataKeysDetailText,
                            systemImage: "key.fill"
                        )
                    }
                }
                settingsNav(OrphanedBookMatcherScreen()) {
                    SettingsLinkRow(
                        title: "Orphaned books",
                        subtitle: "Re-home progress from removed sources",
                        systemImage: "questionmark.folder"
                    )
                }
                #if DEBUG
                if session.isOwner {
                    settingsNav(DiagnosticsScreen()) {
                        SettingsLinkRow(title: "Diagnostics", subtitle: "Synthetic library tooling", systemImage: "ladybug.fill")
                    }
                }
                #endif
            }
        }
    }

    private var aboutGroup: some View {
        VStack(alignment: .leading, spacing: 12) {
            SourcesCard {
                HStack {
                    Text("Enve")
                        .font(.hearthBody)
                        .foregroundStyle(hearth.text)
                    Spacer()
                    Text(Self.versionString)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
                settingsNav(NewsScreen()) {
                    SettingsLinkRow(title: "News", subtitle: "Notes from the developer", systemImage: "newspaper.fill")
                }
                settingsNav(ReportIssueScreen()) {
                    SettingsLinkRow(
                        title: "Report an issue",
                        subtitle: "Logs included, secrets scrubbed",
                        systemImage: "exclamationmark.bubble.fill"
                    )
                }
                Button {
                    showTour = true
                } label: {
                    SettingsLinkRow(
                        title: "Replay the tour",
                        subtitle: "See the welcome walkthrough again",
                        systemImage: "questionmark.circle.fill"
                    )
                }
                .buttonStyle(PressableStyle())
            }
            SourcesCard {
                VStack(alignment: .leading, spacing: 12) {
                    Image(systemName: "flame")
                        .font(.hearthUI(18))
                        .foregroundStyle(hearth.ember)
                    Text(
                        "This version of Enve is a complete rework of the iOS app, with the same feature set and a quieter Hearth interface."
                    )
                    .font(.hearthDisplay(16, weight: .regular))
                    .foregroundStyle(hearth.textSecondary)
                    .lineSpacing(4)
                    .fixedSize(horizontal: false, vertical: true)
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
        _ destination: Destination,
        @ViewBuilder label: () -> Label
    ) -> some View {
        NavigationLink {
            AnyView(destination)
        } label: {
            label()
        }
        .buttonStyle(PressableStyle())
    }

    private func settingsCategory<Content: View>(
        title: String,
        subtitle: String,
        @ViewBuilder content: () -> Content
    ) -> some View {
        SettingsScaffold(overline: "Settings", title: title, subtitle: subtitle) {
            content()
        }
    }

    private func loadBookCounts() async {
        let counts = await engine.sources.bookCountsByConnection(activeConnections)
        guard !Task.isCancelled else { return }
        bookCounts = counts
    }
}

private enum SettingsSearchDestination: String {
    case profiles, bookClubs, sources, libraryHealth, opds, video, libraryDisplay, metadataMatching, pendingMatches, collections, duplicates
    case bookSync, storyAlign, koReader, hardcover, vocabulary, dictionaries, obsidian, readwise, dragAndDrop
    case hiddenBooks, recentlyDeleted, rejectedContent, home, comicReader, restReminder, playback, appearance, accessibility
    case playbackHistory, downloads, narratorModels, storage, dataManagement, settingsBackup, sync, achievements, statsImport, advanced, metadataKeys
    case podcastTransfer, podcastRoutines, externalServices, orphanedBooks, news, tipJar, reportIssue, tour

    var isOwnerOnly: Bool {
        [.koReader, .hardcover, .obsidian, .settingsBackup, .sync, .metadataKeys].contains(self)
    }
}

private struct SettingsSearchItem: Identifiable {
    let destination: SettingsSearchDestination
    let title: String
    let subtitle: String
    let systemImage: String
    let keywords: String

    var id: String { destination.rawValue }
    var searchableText: String { "\(title) \(subtitle) \(keywords)" }

    static let all: [SettingsSearchItem] = [
        item(.profiles, "Profiles", "Separate libraries and positions for each person", "person.2.fill", "family child kids users accounts switch people household"),
        item(.bookClubs, "Book Clubs", "Connect a server, join clubs, and manage your account", "person.3.fill", "book clubs join server invitation account"),
        item(.sources, "Sources & servers", "Connections and server libraries", "server.rack", "add source smb plex jellyfin emby audiobookshelf komga kavita booklore silo bookorbit"),
        item(.libraryHealth, "Library health", "Sources, sync, downloads, and this phone", "heart.text.square.fill", "status check catalog reading progress failed refresh retry reconnect problems errors"),
        item(.podcastTransfer, "Move your podcasts", "Subscriptions and listening history", "arrow.left.arrow.right", "podcast import export migration opml overcast pocket casts"),
        item(.podcastRoutines, "Listening routines", "Episode queues from your shows", "list.bullet.rectangle", "podcasts newest next episodes unplayed playlist"),
        item(.opds, "OPDS catalogue", "Browse a feed, search it, and download", "tray.and.arrow.down.fill", "catalog feed opds search"),
        item(.video, "Video player", "The companion video app", "play.tv.fill", "plex movies television"),
        item(.libraryDisplay, "Library display", "Cards, titles, and grouping", "text.book.closed.fill", "covers shelves sort audiobooks only reading"),
        item(.externalServices, "External services", "Catalog and metadata privacy", "hand.raised.fill", "privacy audible apple itunes google books open library comicvine network"),
        item(.metadataMatching, "Bulk metadata matching", "Match an entire library", "wand.and.stars", "google books comicvine isbn"),
        item(.pendingMatches, "Pending matches", "Review uncertain metadata", "checklist", "metadata review"),
        item(.collections, "Collections", "Smart and handmade shelves", "rectangle.stack.fill", "groups shelves"),
        item(.duplicates, "Possible duplicates", "Review duplicate books", "square.on.square", "copies identifiers"),
        item(.bookSync, "Book sync", "Join ebook and audiobook editions", "arrow.left.arrow.right", "readaloud progress"),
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
        item(.home, "Home & startup", "Start tab and Hearth shelf order", "house.fill", "launch start screen"),
        item(.comicReader, "Comic reader", "Streaming, preloading, and page cache", "books.vertical.fill", "cbz manga pages"),
        item(.restReminder, "Rest your eyes", "Reading break reminders", "eye", "eye strain break health timer look away"),
        item(.playback, "Playback", "Speed, skips, smart rewind, and sleep timer", "play.circle.fill", "audio shake snooze sleep health"),
        item(.appearance, "Appearance", "Theme, accent, and navigation", "paintbrush.fill", "dark light oled color"),
        item(.accessibility, "Accessibility", "Vision-impaired mode and VoiceOver", "accessibility", "text size reduce motion"),
        item(.playbackHistory, "Playback & sync history", "Recent listening, sync results, and problems", "clock.arrow.circlepath", "activity log events errors conflicts progress resume failed"),
        item(.downloads, "Downloads", "Active, failed, and finished", "arrow.down.circle.fill", "offline queue"),
        item(.narratorModels, "Narrator models", "Offline voices, downloads, and storage", "waveform", "tts kokoro supertonic pocket speech narration"),
        item(.storage, "Storage", "Files on this phone and cleanup rules", "internaldrive.fill", "disk cache space"),
        item(.dataManagement, "Data management", "Clear caches, metadata, or downloads", "trash.circle.fill", "erase reset cleanup"),
        item(.settingsBackup, "Backup & transfer", "Move settings between devices or save a backup", "arrow.left.arrow.right", "import export restore qr code six digits sign-in migration sources"),
        item(.sync, "Sync", "iCloud across your devices", "icloud.and.arrow.up.fill", "cloud backup progress apple tv servers connections"),
        item(.achievements, "Achievements", "Levels and milestones", "trophy.fill", "goals awards journal"),
        item(.statsImport, "Import listening history", "Bring stats in from another app", "square.and.arrow.down", "statistics data"),
        item(.advanced, "Server tools", "Administration and recovery", "gearshape.2.fill", "advanced developer diagnostics admin"),
        item(.metadataKeys, "Metadata API keys", "Google Books and ComicVine", "key.fill", "credentials"),
        item(.orphanedBooks, "Orphaned books", "Re-home progress from removed sources", "questionmark.folder", "recovery missing"),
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
