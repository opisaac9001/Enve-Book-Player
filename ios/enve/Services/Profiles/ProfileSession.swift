import Combine
import Foundation
#if canImport(WebKit)
import WebKit
#endif

@MainActor
final class ProfileSession {
    static let owner: ProfileSession = {
        do {
            return try ProfileSession(profile: FamilyProfile(id: FamilyProfile.ownerID, name: "Adult", role: .adult))
        } catch {
            fatalError("Unable to open owner profile: \(error)")
        }
    }()

    let profile: FamilyProfile
    #if os(iOS)
    private(set) lazy var bookAnalysis = BookAnalysisService(storage: storage)
    private var clubsStorage: ClubConnectionStore?
    var clubs: ClubConnectionStore? {
        guard profile.role == .adult, !isRetired else { return nil }
        if let clubsStorage { return clubsStorage }
        let store = ClubConnectionStore(profileID: profile.id, defaults: defaults)
        clubsStorage = store
        store.bindPlayback { [weak self] in self?.playback.composition.controller.snapshots }
        return store
    }
    #endif
    let storage: ProfileStorageLocations
    let defaults: UserDefaults
    private let allowsSystemIntegrations: Bool
    let libraryDatabase: BookStoreManager
    let playbackQueue: PlaybackQueueStore
    let keychain: SharedKeychainStore
    let legacyKeychain: KeychainHelper
    let tokenStorage: SecureTokenStorage
    let transport: InsecureURLSession
    let mtls: MTLSManager
    let serverConfig: ServerConfigStore
    let sessionManager: SessionManager
    let plexAuth: PlexAuthStore
    let oauth: OAuthManager
    let providerConnections: ProviderConnectionStore
    let appState: AppState
    let localStorage: LocalStorageManager
    let ebooks: LocalEbookImporter
    let readingCache: ReadingCacheStore
    #if os(iOS)
    let comicStreamingPages: ServerPageStreamingService
    #endif
    let localLibraryService: LocalLibraryService
    let groupingOverrides: AudiobookGroupingOverrideStore
    let localLibrary: LocalLibraryStorageStore
    let preferences: LibraryDisplayPreferencesStore
    let playerState: PlayerStateStore
    let storageService: StorageService
    let playbackSpeed: PlaybackSpeedMemory
    let rejectedContent: RejectedContentStore
    let authenticationFailures: AuthenticationFailureStore
    let pendingSync: PendingSyncQueueStore
    let pendingBookEdits: PendingBookEditStore
    private let providerProgressQueue = PerBookSerialQueue()
    let readerArtifacts: ReaderArtifactsStore
    let bookProgress: BookProgressStore
    let userCollections: UserCollectionStore
    let smartCollections: SmartCollectionStore
    let savedBooks: SavedBooksStore
    let dismissedShelves: HearthDismissedShelfStore
    let lastOpened: LastOpenedBookStore
    let workOverrides: WorkOverrideStore
    let seriesAliases: SeriesAliasStore
    let podcastSubscriptions: PodcastSubscriptionStore
    let deletedBooks: DeletedBooksTombstoneStore
    let catalogCheckpoints: CatalogImportCheckpointStore
    let catalogRefreshGate = CatalogRefreshGate()
    let catalogMapping: CatalogMappingRevisionStore
    let remoteLibraryBrowse: RemoteLibraryBrowseStore
    let siloReaderArtifacts: SiloReaderArtifactIDStore
    let grimmoryBookNotes: GrimmoryBookNoteIDStore
    let comicReadingDirections: ComicReadingDirectionStore
    let mirrorCheckpoints: ServerMirrorCheckpointStore
    let opdsProgressionEndpoints: OPDSProgressionEndpointStore
    let opdsAuthentication: OPDSAuthenticationStore
    let metadataStorage: MetadataStorage
    let metadataManager: MetadataManager
    let appCache: AppCache
    let imageCache: DiskImageCache
    let matchQueue: MatchQueueStorage
    let historyStore: HistorySessionStore
    let listeningStore: ABSLocalListeningStore
    let crossProviderHistory: CrossProviderHistorySessionSync
    let historySync: ProviderHistorySessionSync
    let listeningStats: ListeningStatsTracker
    let readingStats: ReadingStatsTracker
    let downloads: UnifiedDownloadService
    let seriesDownloadQueue: SeriesDownloadQueueStore
    let downloadActivity: ProfileDownloadActivity
    let registry: PluginRegistry
    let autoSaver = ProgressAutoSaver()
    let narratedPositions: NarratedAudioPositionStore
    let rewindTracker: RemoteRewindTracker
    let ebookConflicts: EbookConflictStore
    let playbackHistory: PlaybackHistoryStore
    private var artworkOperations: [UUID: Task<Void, Never>] = [:]
    private var hasStarted = false
    private var retirementTask: Task<Void, Never>?
    private(set) var isRetired = false
    private(set) var allowsSystemAccess = false
    private var hasSystemAccessAuthority = false

    lazy var ebookSystem = EbookSystemService(books: bookStore, lastOpened: lastOpened) { [weak self] in
        guard let self else { return false }
        return EbookSystemService.permittedSession === self
    }

    lazy var readingGoal = ReadingGoalStore(defaults: defaults)
    lazy var hearthRoom = HearthRoomStore(defaults: defaults)
    lazy var focusTimer = HearthFocusTimer(defaults: defaults)

    private var didCreateNetworkSession = false
    lazy var networkSession: URLSession = {
        didCreateNetworkSession = true
        return transport.makeSession(configuration: isOwner ? .default : .ephemeral)
    }()
    lazy var webDAVActivity = WebDAVActivitySync(session: self)
    lazy var bookOrbitArtifacts = BookOrbitReaderArtifactSync(
        defaults: defaults, artifacts: readerArtifacts, bookStore: bookStore
    )
    lazy var cloudKit = CloudKitProgressSync(
        isSyncEnabled: { [unowned self] in sync.syncEnabled },
        isSyncAvailable: { [unowned self] in sync.isCloudKitAvailable },
        userProgress: progress,
        bookProgress: bookProgress
    )
    private var didCreateCloudProgress = false
    lazy var cloudProgress: CloudProgressService = {
        precondition(isOwner)
        didCreateCloudProgress = true
        return CloudProgressService(libraryCache: appState.libraryCache, connectionStore: providerConnections,
            bookRepository: bookStore, playbackState: playback.composition.controller, cloudKit: cloudKit, profileSession: self)
    }()
    private var didCreateKoreaderSink = false
    lazy var koreaderSink: BookloreKoreaderSink = {
        didCreateKoreaderSink = true
        return BookloreKoreaderSink(providerConnections: providerConnections, profileSession: self)
    }()
    private var didCreateOPDSBulkImport = false
    lazy var opdsBulkImport: OPDSBulkImportService = {
        didCreateOPDSBulkImport = true
        return OPDSBulkImportService(profileSession: self)
    }()
    private var didCreateOPDSLogin = false
    lazy var opdsLogin: OPDSAuthenticationService = {
        didCreateOPDSLogin = true
        return OPDSAuthenticationService(store: opdsAuthentication, certificateTransport: transport, ephemeralBrowser: !isOwner)
    }()
    lazy var currentPlaybackPersister = CurrentPlaybackPersister(playbackState: playback.composition.controller, coordinator: sync, cloudSync: cloudKit)
    #if os(iOS)
    private var didCreateWidgetBridge = false
    lazy var widgetBridge: BookWidgetBridge = {
        didCreateWidgetBridge = true
        return BookWidgetBridge(playback: playback.composition.controller, profileSession: self)
    }()
    private var didCreateWatchBridge = false
    lazy var watchBridge: WatchSessionBridge = {
        didCreateWatchBridge = true
        return WatchSessionBridge(providerResolver: providerConnections,
            bookQuerying: bookStore, libraryCache: appState.libraryCache,
            playback: playback.composition.controller, profileSession: self)
    }()
    #endif
    #if canImport(WebKit)
    lazy var websiteDataStore: WKWebsiteDataStore = isOwner ? .default() : WKWebsiteDataStore(forIdentifier: UUID(uuidString: profile.id)!)
    #endif
    lazy var metadataLayering = MetadataLayeringManager(localStorage: localStorage, providerConnections: providerConnections)
    lazy var embyProvider = EmbyProvider(connection: ServerConnection(name: "Emby", url: "", type: .emby), profileSession: self)
    lazy var embyService = EmbyService(profileSession: self)
    lazy var jellyfinQuickConnect = JellyfinQuickConnectService(session: networkSession)
    lazy var theme = ThemeManager(defaults: defaults)
    #if os(iOS)
    lazy var ambientColors = AmbientColorStore(imageCache: imageCache)
    #endif
    lazy var absService = AudiobookshelfService(session: networkSession)

    #if os(iOS)
    private var storyAlignServiceStorage: AnyObject?
    var storyAlignService: StoryAlignService {
        precondition(isOwner)
        if let service = storyAlignServiceStorage as? StoryAlignService { return service }
        let service = StoryAlignService(libraryCache: appState.libraryCache, bookRepository: bookStore, profileSession: self)
        storyAlignServiceStorage = service
        return service
    }

    private var passageAlignmentStorage: PassageAlignmentService?
    var passageAlignment: PassageAlignmentService {
        if let passageAlignmentStorage { return passageAlignmentStorage }
        let service = PassageAlignmentService(profileSession: self)
        passageAlignmentStorage = service
        return service
    }
    var createdPassageAlignment: PassageAlignmentService? { passageAlignmentStorage }

    #else
    var storyAlignService: StoryAlignService { .shared }
    #endif
    var isOwner: Bool { profile.id == FamilyProfile.ownerID }
    var serverSyncEnabled: Bool {
        ProfileServerSyncPreferences(defaults: defaults, isOwner: isOwner).isEnabled
    }
    var bookStore: BookStoreRepository { appState.bookStore }
    private var didCreatePlayback = false
    lazy var playback: ProfilePlaybackSession = {
        didCreatePlayback = true
        return ProfilePlaybackSession(profileSession: self)
    }()
    #if os(iOS)
    private var didCreateFileSharing = false
    lazy var fileSharing: FileSharingImportCoordinator = {
        didCreateFileSharing = true
        return FileSharingImportCoordinator(profileSession: self)
    }()
    #endif
    private var didCreateRemoteImport = false
    lazy var remoteImport: RemoteImportService = {
        didCreateRemoteImport = true
        return RemoteImportService(profileSession: self)
    }()
    #if os(iOS)
    lazy var podcastsModel = PodcastsModel(profileSession: self)
    lazy var journalListening = JournalListeningStatsModel(profileSession: self)
    lazy var journalReading = JournalReadingStatsModel(profileSession: self)
    lazy var journalHub = JournalHubModel(profileSession: self, journal: engine.journal, providerConnections: providerConnections)
    lazy var journalLibraryStats = JournalLibraryStatsModel(library: bookStore)
    lazy var journalInsights = JournalInsightsModel(library: bookStore, history: historyStore, progressCache: bookProgress)
    lazy var achievements = EnveAchievementsModel(journal: engine.journal, books: bookStore, history: historyStore)
    lazy var libraryModel = LibraryModel(profileSession: self)
    #endif
    private var didCreateEngine = false
    lazy var engine: EnveEngine = {
        didCreateEngine = true
        return EnveEngine(profileSession: self)
    }()
    var linkedProgress: LinkedBookProgressCoordinator { playback.linkedProgress }
    lazy var ebookLinker = EbookAudiobookLinker(libraryCache: appState.libraryCache, bookRepository: bookStore, profileSession: self)
    lazy var ebookChapters = EbookChapterSyncService(importer: ebooks)
    lazy var ebookLinks = EbookLinkStore(library: appState.libraryCache, repository: bookStore, books: bookStore)
    lazy var annotationSync = AnnotationSyncService(defaults: defaults, providerResolver: providerConnections, readerArtifacts: readerArtifacts)
    private var didCreateReadwise = false
    lazy var readwise: ReadwiseExportService = {
        didCreateReadwise = true
        return ReadwiseExportService(keychain: keychain, defaults: defaults)
    }()
    private var didCreateProgress = false
    lazy var progress: UserProgressStore = {
        didCreateProgress = true
        return UserProgressStore(
        library: appState.libraryCache, session: appState, bookStore: bookStore,
        providerConnections: providerConnections,
        progressFileURL: storage.documentsDirectory.appendingPathComponent("enve_user_progress.json"),
        progressCache: bookProgress, defaults: defaults, pendingSync: pendingSync,
        smartCollections: smartCollections, annotationSync: annotationSync,
        syncCoordinator: { [unowned self] in sync },
        playbackState: { [unowned self] in playback.composition.controller },
        onWebDAVChange: { [weak self] in self?.webDAVActivity.changed($0) }
    )
    }()
    private var didCreateCatalog = false
    lazy var catalog: LibraryCatalogCoordinator = {
        didCreateCatalog = true
        return LibraryCatalogCoordinator(
        library: appState.libraryCache, session: appState, presentation: appState.presentation,
        bookStore: bookStore, providerConnections: providerConnections, progress: progress,
        mirrorCheckpoints: mirrorCheckpoints,
        metadataFileURL: storage.documentsDirectory.appendingPathComponent("enve_metadata.json"), profileSession: self
    )
    }()
    private var didCreateRecovery = false
    lazy var recovery: LibraryRecoveryCoordinator = {
        didCreateRecovery = true
        return LibraryRecoveryCoordinator(
        library: appState.libraryCache, session: appState, presentation: appState.presentation,
        startup: appState, catalog: catalog, progress: progress, bookStore: bookStore,
        providerConnections: providerConnections, stores: .live(profileSession: self),
        defaults: defaults, profileSession: self
    )
    }()
    private var didCreateBookEdits = false
    lazy var bookEdits: PendingBookEditQueue = {
        didCreateBookEdits = true
        let queue = PendingBookEditQueue(
            store: pendingBookEdits,
            transport: ProviderPendingBookEditTransport(
                providerResolver: providerConnections,
                bookLookup: { [appState, bookStore] uniqueId in
                    let stored = await bookStore.book(uniqueId: uniqueId)
                    if let cached = appState.bookInMemory(uniqueId: uniqueId),
                        stored.map({ cached.lastUpdate >= $0.lastUpdate }) ?? true
                    {
                        return cached
                    }
                    return stored
                },
                serialQueue: providerProgressQueue
            ),
            connection: { [providerConnections] id in providerConnections.connections.first { $0.id == id } },
            isEnabled: { [unowned self] in !isRetired && serverSyncEnabled }
        )
        // Providers without a mapping overlay can have a refresh restore the old rating while the edit waits.
        queue.onAcknowledged = { [appState] edit in
            guard case .rating(let rating) = edit.value,
                appState.mutateBook(uniqueId: edit.key.uniqueId, { $0.personalRating = Double(rating) }) != nil
            else { return }
            appState.allBooksChanged.send(())
        }
        return queue
    }()
    private var didCreateGrimmoryReadingSessions = false
    lazy var grimmoryReadingSessions: GrimmoryReadingSessionOutbox = {
        didCreateGrimmoryReadingSessions = true
        return GrimmoryReadingSessionOutbox(
            fileURL: storage.applicationSupportDirectory.appending(
                path: "Enve/ReadingState/grimmory-reading-sessions.json"
            ),
            resolveEndpoint: { [providerConnections] id in
                guard let connection = providerConnections.connections.first(where: { $0.id == id }),
                    connection.type == .booklore
                else { return .removed }
                guard let endpoint = providerConnections.provider(for: id) as? any GrimmoryReadingSessionEndpoint else {
                    return .unavailable
                }
                return .available(endpoint)
            },
            isEnabled: { [unowned self] in !isRetired && serverSyncEnabled && progress.syncProgressToServer }
        )
    }()
    private var didCreateSync = false
    lazy var sync: SyncCoordinator = {
        didCreateSync = true
        return SyncCoordinator(
        providerResolver: providerConnections,
        pendingSyncFlusher: PendingSyncQueueFlusher(
            store: pendingSync,
            transport: ProviderPendingSyncTransport(providerResolver: providerConnections,
                storytellerPositions: { [unowned self] in playback.storytellerPositions },
                bookLookup: { [bookStore] in await bookStore.book(stableId: $0) },
                pendingSync: pendingSync, serialQueue: providerProgressQueue,
                isDownloaded: { [localStorage] in localStorage.isAudiobookDownloaded($0) },
                serverSyncEnabled: { [unowned self] in !isRetired && serverSyncEnabled })
        ),
        recentlyPlayedSync: RecentlyPlayedSyncService(
            playbackState: playback.composition.controller, providerConnections: providerConnections,
            bookQuerying: bookStore, bookWriting: bookStore, progressRepository: bookStore,
            progressAPI: AudiobookshelfRecentlyPlayedProgressAPI(service: absService),
            progressCache: bookProgress, libraryCache: appState, ebookLinks: ebookLinks, strategyRegistry: registry, pendingSync: pendingSync
        ), profileSession: self, serialQueue: providerProgressQueue
    )
    }()

    init(
        profile: FamilyProfile,
        storage suppliedStorage: ProfileStorageLocations? = nil,
        defaults suppliedDefaults: UserDefaults? = nil,
        libraryDatabase suppliedDatabase: BookStoreManager? = nil
    ) throws {
        self.profile = profile
        allowsSystemIntegrations = suppliedStorage == nil
        let storage = suppliedStorage ?? ProfileStorageLocations(profileID: profile.id)
        precondition(storage.profileID == profile.id)
        self.storage = storage
        let defaults = try suppliedDefaults ?? storage.openPreferences()
        self.defaults = defaults
        if let suppliedDatabase {
            libraryDatabase = suppliedDatabase
        } else {
            libraryDatabase = profile.id == FamilyProfile.ownerID && suppliedStorage == nil ? .shared : try BookStoreManager(storage: storage, defaults: defaults)
        }
        playbackQueue = try PlaybackQueueStore(storage: storage)
        let keychain = SharedKeychainStore(profileID: profile.id)
        self.keychain = keychain
        let legacyKeychain = KeychainHelper(profileID: profile.id)
        self.legacyKeychain = legacyKeychain
        tokenStorage = SecureTokenStorage(profileID: profile.id)
        let mtls = MTLSManager(keychain: legacyKeychain)
        self.mtls = mtls
        let serverConfig = ServerConfigStore(profileID: profile.id, defaults: defaults, keychain: legacyKeychain)
        self.serverConfig = serverConfig
        sessionManager = SessionManager(defaults: defaults, startAutomatically: false)
        plexAuth = PlexAuthStore(defaults: defaults, keychain: legacyKeychain)
        oauth = OAuthManager(session: URLSession(configuration: .ephemeral), ephemeralBrowser: true)
        rejectedContent = RejectedContentStore(defaults: defaults)
        let authenticationFailures = AuthenticationFailureStore(defaults: defaults)
        self.authenticationFailures = authenticationFailures
        let pendingSync = PendingSyncQueueStore(defaults: defaults)
        self.pendingSync = pendingSync
        pendingBookEdits = PendingBookEditStore(defaults: defaults)
        let registry = profile.id == FamilyProfile.ownerID && suppliedStorage == nil ? PluginRegistry.shared : PluginRegistry()
        self.registry = registry
        providerConnections = ProviderConnectionStore(
            profileID: profile.id, defaults: defaults, keychain: keychain, serverConfig: serverConfig,
            authenticationFailures: authenticationFailures, pendingSync: pendingSync,
            providerFactory: { registry.makeLibraryProvider(for: $0) }
        )
        let appState = AppState(bookStore: libraryDatabase.repository, providerConnections: providerConnections)
        self.appState = appState
        let activity = ProfileDownloadActivity()
        downloadActivity = activity
        localStorage = try LocalStorageManager(storage: storage, isDownloadActive: { activity.isActive($0) })
        ebooks = try LocalEbookImporter(storage: storage)
        let readingCache = ReadingCacheStore(cachesDirectory: storage.cachesDirectory, defaults: defaults)
        self.readingCache = readingCache
        #if os(iOS)
        comicStreamingPages = ServerPageStreamingService(cachesDirectory: storage.cachesDirectory, cache: readingCache)
        #endif
        localLibrary = LocalLibraryStorageStore(defaults: defaults, storage: storage)
        groupingOverrides = AudiobookGroupingOverrideStore(defaults: defaults)
        localLibraryService = LocalLibraryService(storage: storage, localLibrary: localLibrary, ebooks: ebooks, groupingOverrides: groupingOverrides)
        preferences = LibraryDisplayPreferencesStore(defaults: defaults)
        playerState = PlayerStateStore(defaults: defaults)
        storageService = StorageService(defaults: defaults, preferencesDomain: storage.preferencesDomain ?? Bundle.main.bundleIdentifier!)
        playbackSpeed = PlaybackSpeedMemory(defaults: defaults)
        readerArtifacts = ReaderArtifactsStore(defaults: defaults)
        bookProgress = BookProgressStore(defaults: defaults)
        userCollections = UserCollectionStore(defaults: defaults)
        smartCollections = SmartCollectionStore(defaults: defaults)
        savedBooks = SavedBooksStore(defaults: defaults)
        dismissedShelves = HearthDismissedShelfStore(defaults: defaults)
        lastOpened = LastOpenedBookStore(defaults: defaults)
        workOverrides = WorkOverrideStore(defaults: defaults)
        seriesAliases = SeriesAliasStore(defaults: defaults)
        podcastSubscriptions = PodcastSubscriptionStore(defaults: defaults)
        deletedBooks = DeletedBooksTombstoneStore(defaults: defaults)
        catalogCheckpoints = CatalogImportCheckpointStore(storage: storage)
        catalogMapping = CatalogMappingRevisionStore(defaults: defaults)
        remoteLibraryBrowse = RemoteLibraryBrowseStore(defaults: defaults)
        siloReaderArtifacts = SiloReaderArtifactIDStore(defaults: defaults)
        grimmoryBookNotes = GrimmoryBookNoteIDStore(defaults: defaults)
        comicReadingDirections = ComicReadingDirectionStore(defaults: defaults)
        mirrorCheckpoints = ServerMirrorCheckpointStore(defaults: defaults)
        opdsProgressionEndpoints = OPDSProgressionEndpointStore(defaults: defaults)
        opdsAuthentication = OPDSAuthenticationStore(defaults: defaults, tokens: KeychainOPDSTokenStore(storage: tokenStorage))
        metadataStorage = try MetadataStorage(storage: storage)
        metadataManager = MetadataManager(storage: metadataStorage)
        appCache = AppCache(storage: storage, defaults: defaults)
        imageCache = DiskImageCache(cacheDirectory: storage.cachesDirectory.appendingPathComponent("BookCovers"))
        matchQueue = MatchQueueStorage(defaults: defaults)
        narratedPositions = NarratedAudioPositionStore(defaults: defaults)
        rewindTracker = RemoteRewindTracker()
        ebookConflicts = EbookConflictStore()
        playbackHistory = PlaybackHistoryStore(storage: storage)
        historyStore = try HistorySessionStore(directory: storage.historyDirectory)
        listeningStore = ABSLocalListeningStore(defaults: defaults)
        crossProviderHistory = CrossProviderHistorySessionSync(defaults: defaults, bookQuerying: appState.bookStore, providerResolver: providerConnections, historyStore: historyStore, listeningStore: listeningStore, serverSyncEnabled: { ProfileServerSyncPreferences(defaults: defaults, isOwner: profile.id == FamilyProfile.ownerID).isEnabled }, historyUploadAllowed: { ProfileServerSyncPreferences(defaults: defaults, isOwner: profile.id == FamilyProfile.ownerID).allowsHistoryUpload(startedAt: $0.startTime) })
        historySync = ProviderHistorySessionSync(defaults: defaults, bookQuerying: appState.bookStore, providerResolver: providerConnections, historyStore: historyStore, crossProviderSync: crossProviderHistory, serverSyncEnabled: { ProfileServerSyncPreferences(defaults: defaults, isOwner: profile.id == FamilyProfile.ownerID).isEnabled }, historyUploadAllowed: { ProfileServerSyncPreferences(defaults: defaults, isOwner: profile.id == FamilyProfile.ownerID).allowsHistoryUpload(startedAt: $0.startTime) })
        listeningStats = try ListeningStatsTracker(storage: storage, historyStore: historyStore, historySync: historySync)
        readingStats = try ReadingStatsTracker(storage: storage, historyStore: historyStore, historySync: historySync)
        let connections = providerConnections
        let clientCertificate: @Sendable (String) async -> URLCredential? = { host in
            await MainActor.run {
                guard let connection = connections.connections.first(where: { URL(string: $0.url)?.host == host }),
                    let identity = mtls.identity(for: connection.id)
                else { return nil }
                return URLCredential(identity: identity, certificates: nil, persistence: .forSession)
            }
        }
        transport = InsecureURLSession(clientCertificate: clientCertificate)
        let manager = BookDownloadManager(storage: localStorage, activity: activity, clientCertificate: clientCertificate)
        downloads = try UnifiedDownloadService(
            storage: storage, defaults: defaults, storageManager: localStorage, ebookImporter: ebooks,
            localLibrary: localLibrary, preferences: preferences, readerArtifacts: readerArtifacts,
            downloadManager: manager, providerConnections: connections, presentation: appState.presentation,
            bookQuerying: appState.bookStore, bookWriting: appState.bookStore, libraryCache: appState,
            clientCertificate: clientCertificate
        )
        seriesDownloadQueue = SeriesDownloadQueueStore(storage: storage)
        appState.bind(to: self)
        configureProviderFactories()
        providerConnections.syncProviders()
    }

    func start() {
        Task { await readingCache.trim() }
        precondition(!isRetired)
        guard !hasStarted else { return }
        hasStarted = true
        if isOwner {
            readerArtifacts.activityChanged = { [weak self] id, edits, removals in
                self?.webDAVActivity.changed(id, edited: edits, removed: removals)
            }
        }
        playback.autoSleep.start()
        downloads.start()
        if seriesDownloadQueue.hasPendingBatches { engine.downloads.restoreSeriesDownloads() }
        configureSyncPlugins()
        #if os(iOS)
        _ = clubs
        engine.grimmoryUploads.resumeLinking()
        SettingsWebDAVBackup(session: self).backUpIfDue()
        #endif
        appState.start()
        sessionManager.start()
        sync.startAppIntegration()
        bookEdits.start()
        Task { await bookEdits.flush() }
        Task { await grimmoryReadingSessions.flush() }
    }

    func retire() async {
        if let retirementTask {
            await retirementTask.value
            return
        }
        guard !isRetired else { return }
        isRetired = true
        if hasSystemAccessAuthority { revokeSystemAccess() }
        let task = Task { await performRetirement() }
        retirementTask = task
        await task.value
        retirementTask = nil
    }

    private func performRetirement() async {
        #if os(iOS) && canImport(GoogleCast)
        if didCreatePlayback { await playback.cast.retire() }
        #endif
        if didCreateReadwise { readwise.retire() }
        #if os(iOS)
        if didCreateWidgetBridge { await widgetBridge.retire() }
        if didCreateWatchBridge { await watchBridge.retire() }
        #endif
        #if os(iOS)
        if let service = storyAlignServiceStorage as? StoryAlignService { await service.retire() }
        await passageAlignmentStorage?.retire()
        #endif
        await autoSaver.retire()
        if didCreateBookEdits { await bookEdits.retire() }
        if didCreateGrimmoryReadingSessions { await grimmoryReadingSessions.retire() }
        if didCreateCloudProgress { await cloudProgress.retire() }
        if didCreateKoreaderSink { koreaderSink.retire() }
        sessionManager.retire()
        oauth.retire()
        if didCreateOPDSBulkImport { await opdsBulkImport.retire() }
        if didCreateOPDSLogin { await opdsLogin.retire() }
        #if os(iOS)
        if didCreateFileSharing { await fileSharing.retire() }
        #endif
        if didCreateEngine { await engine.retire() }
        if didCreateRemoteImport { remoteImport.retire() }
        if didCreateNetworkSession { networkSession.invalidateAndCancel() }
        await downloads.retire()
        #if os(iOS)
        clubsStorage?.retire()
        await comicStreamingPages.retire()
        #endif
        await readingCache.trim()
        await providerConnections.retire()
        // AppState operations await catalog-owned tasks, so cancel those before joining AppState.
        if didCreateCatalog { await catalog.retire() }
        await appState.retire()
        if didCreatePlayback { await playback.retire() }
        if didCreateSync { await sync.retire() }
        if didCreateProgress { await progress.retire() }
        if didCreateRecovery { await recovery.retire() }
        for task in Array(artworkOperations.values) { await task.value }
        await listeningStats.flush()
        await readingStats.flush()
        await playbackHistory.flush()
        await appState.libraryCache.retire()
        registry.retire()
    }

    func activateSystemAccess() {
        guard allowsSystemIntegrations else { return }
        hasSystemAccessAuthority = true
        #if os(iOS)
        guard isOwner, !isRetired else { revokeSystemAccess(); return }
        allowsSystemAccess = true
        EbookSpotlightIndex.shared.refresh()
        widgetBridge.start()
        watchBridge.start()
        NotificationCenter.default.post(name: .profileSystemAccessChanged, object: self)
        #endif
    }

    func revokeSystemAccess() {
        allowsSystemAccess = false
        ebookSystem.revoke()
        guard allowsSystemIntegrations else { return }
        #if os(iOS)
        if didCreateWidgetBridge { widgetBridge.revoke() } else { BookWidgetBridge.clearSharedSnapshot() }
        EbookSpotlightIndex.shared.revoke()
        if didCreateWatchBridge { watchBridge.revoke() } else { WatchSessionBridge.clearSharedSnapshot() }
        NotificationCenter.default.post(name: .profileSystemAccessChanged, object: nil)
        #endif
    }

    func removeCachedArtwork(for book: Book) {
        guard !isRetired else { return }
        let id = UUID()
        artworkOperations[id] = Task {
            await appCache.removeCoverData(for: book)
            artworkOperations[id] = nil
        }
    }

    func clearCredentials() throws {
        precondition(!isOwner && isRetired)
        try keychain.clearProfileCredentials()
        try legacyKeychain.removeAll()
        try tokenStorage.clearAll()
    }
}

extension Notification.Name {
    static let profileSystemAccessChanged = Notification.Name("profileSystemAccessChanged")
}
