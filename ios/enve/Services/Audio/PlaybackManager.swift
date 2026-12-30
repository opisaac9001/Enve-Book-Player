import AVFoundation
import Combine
import Foundation
import Logging
import MediaPlayer
import SwiftUI

enum GrimmoryOpenDecision: Equatable {
    case noServerData

    case adoptServer(resume: TimeInterval)

    case keepLocal(resume: TimeInterval, push: Bool)

    case conflict(local: TimeInterval, server: TimeInterval)
}

struct AudiobookNowPlayingMetadata: Equatable {
    let chapterTitle: String?
    let chapterNumber: Int?
    let chapterCount: Int?
    let elapsed: TimeInterval
    let duration: TimeInterval
}

func resolveAudiobookNowPlayingMetadata(
    book: Book,
    currentTime: TimeInterval,
    playbackDuration: TimeInterval
) -> AudiobookNowPlayingMetadata {
    let globalDuration = playbackDuration > 0 ? playbackDuration : max(0, book.duration ?? 0)
    let globalElapsed = globalDuration > 0
        ? min(max(0, currentTime), globalDuration)
        : max(0, currentTime)
    let chapters = book.chapters?.sorted(by: { $0.start < $1.start }) ?? []
    let chapterIndex =
        chapters.firstIndex { globalElapsed >= $0.start && globalElapsed < $0.end }
        ?? chapters.lastIndex { globalElapsed >= $0.start }

    return AudiobookNowPlayingMetadata(
        chapterTitle: chapterIndex.map { chapters[$0].title },
        chapterNumber: chapterIndex.map { $0 + 1 },
        chapterCount: chapterIndex == nil ? nil : chapters.count,
        elapsed: globalElapsed,
        duration: globalDuration
    )
}

func resolvePlaybackResumeTime(
    requestedTime: TimeInterval,
    sessionTime: TimeInterval?,
    duration: TimeInterval,
    tolerance: TimeInterval = 5
) -> TimeInterval {
    let requested = max(0, requestedTime)
    let session = max(0, sessionTime ?? 0)
    let candidate = requested > tolerance ? requested : max(requested, session)

    if duration > 0, candidate > duration + tolerance {
        return 0
    }
    return candidate
}

func decideGrimmoryOpen(
    localTime: TimeInterval,
    serverTime: TimeInterval,
    serverStamp: Date?,
    anchor: Date?,
    isFinished: Bool,
    tolerance: TimeInterval = 5
) -> GrimmoryOpenDecision {
    guard let serverStamp, serverTime > 0 else { return .noServerData }

    let serverChanged = anchor == nil || serverStamp > anchor!.addingTimeInterval(0.5)
    if !serverChanged {
        return .keepLocal(resume: max(localTime, serverTime), push: localTime > serverTime + tolerance)
    }
    if serverTime >= localTime - tolerance {
        return .adoptServer(resume: serverTime)
    }
    if isFinished {
        return .keepLocal(resume: localTime, push: false)
    }

    return .conflict(local: localTime, server: serverTime)
}

enum PlaybackError: LocalizedError {
    case invalidURL
    case noProvider
    case assetNotPlayable
    case mediaLoadTimeout
    case playerItemFailed(underlying: Error?)
    case noAudioSource
    case emptyPlaybackSession(bookTitle: String)
    case smbStreamFailed
    case downloadedFileEmpty(path: String)
    case trackIndexOutOfRange(index: Int, count: Int)

    var errorDescription: String? {
        switch self {
        case .invalidURL:
            return "Invalid audio URL"
        case .noProvider:
            return "No provider set for current book"
        case .assetNotPlayable:
            return "Asset is not playable"
        case .mediaLoadTimeout:
            return "Timeout waiting for media to load"
        case .playerItemFailed(let underlying):
            if let nsError = underlying as NSError? {
                if nsError.domain == NSURLErrorDomain {
                    let code = URLError.Code(rawValue: nsError.code)
                    switch code {
                    case .secureConnectionFailed,
                        .serverCertificateUntrusted,
                        .serverCertificateHasBadDate,
                        .serverCertificateNotYetValid:
                        return "Secure connection to the audio stream failed. The server certificate was rejected."
                    default:
                        break
                    }
                }
            }
            return underlying?.localizedDescription ?? "Player item failed to load"
        case .noAudioSource:
            return "No audio source found for book"
        case .emptyPlaybackSession(let bookTitle):
            return "No playable audio tracks were returned for \"\(bookTitle)\""
        case .smbStreamFailed:
            return "Failed to start SMB stream"
        case .downloadedFileEmpty(let path):
            return "Downloaded file is empty or corrupt at: \(path)"
        case .trackIndexOutOfRange(let index, let count):
            return "Track index \(index) out of range (total: \(count))"
        }
    }
}

@MainActor
@Observable
final class PlaybackManager {
    static var shared: PlaybackManager { ProfileSession.owner.playback.manager }

    let audioProcessor: AudioProcessor
    private unowned let profileSession: ProfileSession
    private var isRetired = false
    private var playbackGeneration = 0
    private var audioSessionGeneration = 0
    private var isStartPending = false
    private var rewindPause: (date: Date, interrupted: Bool)?
    private var needsResumeProgressRefresh = false
    private var isRefreshingResumeProgress = false
    private var operations: [UUID: Task<Void, Never>] = [:]
    private var startupTask: Task<Void, Never>?
    private let startupTimeout: TimeInterval
    private let progressTimeout: TimeInterval
    private let bookSession: any CurrentBookSession
    private let libraryCache: LibraryBookCache
    private let connectionStore: ProviderConnectionStore
    private let bookRepository: BookStoreRepository
    let positionHistory: PositionHistoryStore

    var isPlaying = false {
        didSet {
            isPlayingSubject.send(isPlaying)
            updateNowPlayingInfo()
            stateDidChangeSubject.send(())
        }
    }
    var currentTime: TimeInterval = 0 {
        didSet {
            currentTimeSubject.send(currentTime)
            updateNowPlayingInfo()
            stateDidChangeSubject.send(())
        }
    }
    var duration: TimeInterval = 0 {
        didSet {
            durationSubject.send(duration)
            updateNowPlayingInfo()
            stateDidChangeSubject.send(())
        }
    }
    var isLoading = false {
        didSet { stateDidChangeSubject.send(()) }
    }
    var playbackError: String? {
        didSet {
            if let playbackError, playbackError != oldValue {
                playbackErrorSubject.send(playbackError)
            }
            stateDidChangeSubject.send(())
        }
    }
    var currentBook: Book? {
        didSet {
            if oldValue?.stableId != currentBook?.stableId { rewindPause = nil }
            currentBookSubject.send(currentBook)
            updateNowPlayingInfo()
            stateDidChangeSubject.send(())
        }
    }
    var playbackSpeed: Float = AppConstants.Playback.defaultSpeed {
        didSet {
            playbackSpeedSubject.send(playbackSpeed)
            guard playbackSpeed != oldValue else { return }
            applyPlaybackSpeed()
            stateDidChangeSubject.send(())
        }
    }
    private var currentItemIsPodcast: Bool {
        currentBook?.isPodcastEpisode == true
    }
    private(set) var skipForwardInterval: TimeInterval = AppConstants.Playback.defaultSkipForward
    private(set) var skipBackwardInterval: TimeInterval = AppConstants.Playback.defaultSkipBackward

    private var currentSessionId: String? {
        didSet { stateDidChangeSubject.send(()) }
    }
    var isOverlayPlaybackActive: Bool {
        currentSessionId?.hasPrefix("overlay-") == true
    }
    private var currentProvider: (any PlaybackSessionProvider)?
    private var showedDownloadedProgressConflict = false
    private var presentedAudioBaseline: DownloadedProgressBaseline?
    private var playbackEndObserver: NSObjectProtocol?
    private var playbackFailureObserver: NSObjectProtocol?
    private var playbackStalledObserver: NSObjectProtocol?
    private var playbackRecoveryTask: Task<Void, Never>?
    private var playbackRecoveryAttempts = 0
    private var playbackRecoveryBaseline: TimeInterval = 0
    private let maxPlaybackRecoveryAttempts = 2
    private var syncTimer: Timer?
    private var timeListenedSinceLastSync: TimeInterval = 0
    private var reportedPlaybackSessionId: String?
    private var hasClearedNowPlayingWhenIdle = false
    private var nowPlayingUpdateTask: Task<Void, Never>?
    private var shouldResumeAfterInterruption = false
    private let verbosePlaybackLogs = false
    private var lastStatsTickAt: Date = .distantPast
    private let activeStatsTickInterval: TimeInterval = 5.0
    private let backgroundStatsTickInterval: TimeInterval = 20.0
    private let activeProgressSyncInterval: TimeInterval = 30.0
    private let backgroundProgressSyncInterval: TimeInterval = 120.0
    private let localProgressMinDelta: TimeInterval = 10.0
    private let localProgressMinInterval: TimeInterval = 20.0
    private var lastLocalPersistedTime: TimeInterval = -1
    private var lastLocalPersistedAt: Date = .distantPast
    private var lastLocalPersistedFinished: Bool?
    private var suspendNonEssentialBackgroundWork = false
    private var lastBackgroundTimePublishAt: Date = .distantPast
    private let backgroundTimePublishInterval: TimeInterval = 5.0

    private var currentTracks: [AudioTrackInfo] = []
    private var currentTrackIndex: Int = 0
    private var currentTrackStartOffset: TimeInterval = 0
    // Track offsets describe this item until a replacement is ready.
    private var activeItem: AVPlayerItem?

    private struct PendingTrackSwitch {
        let id: UUID
        let origin: TimeInterval
        let trackIndex: Int
        let localTime: TimeInterval
        let task: Task<Void, Never>?
    }
    private var pendingTrackSwitch: PendingTrackSwitch?

    var syncConflict: (local: TimeInterval, server: TimeInterval, bookId: String)? {
        didSet {
            syncConflictSubject.send(syncConflict)
            if syncConflict == nil { pendingGrimmoryServerStamp = nil }
        }
    }

    private var pendingGrimmoryServerStamp: Date?

    private var isSeeking = false
    private var player: AVPlayer? {
        didSet { stateDidChangeSubject.send(()) }
    }
    #if os(iOS)
    private var nowPlayingSession: MPNowPlayingSession?
    #endif
    private var timeObserver: Any?

    var hasActivePlayer: Bool { player != nil }

    /// Read-only: nil while seeking, loading or switching tracks, so the track offset always matches the item.
    var livePosition: TimeInterval? {
        guard let player, let activeItem, !isSeeking, !isLoading,
            player.currentItem === activeItem, activeItem.status == .readyToPlay
        else { return nil }
        let local = CMTimeGetSeconds(player.currentTime())
        guard local.isFinite, local >= 0 else { return nil }
        return local + currentTrackStartOffset
    }

    @ObservationIgnored let isPlayingSubject = CurrentValueSubject<Bool, Never>(false)
    @ObservationIgnored let currentTimeSubject = CurrentValueSubject<TimeInterval, Never>(0)
    @ObservationIgnored let durationSubject = CurrentValueSubject<TimeInterval, Never>(0)
    @ObservationIgnored let currentBookSubject = CurrentValueSubject<Book?, Never>(nil)
    @ObservationIgnored let playbackSpeedSubject = CurrentValueSubject<Float, Never>(1.0)
    @ObservationIgnored let stateDidChangeSubject = PassthroughSubject<Void, Never>()
    @ObservationIgnored let syncConflictSubject = CurrentValueSubject<(local: TimeInterval, server: TimeInterval, bookId: String)?, Never>(
        nil
    )
    @ObservationIgnored let playbackErrorSubject = PassthroughSubject<String, Never>()
    @ObservationIgnored let playbackCompletionSubject = PassthroughSubject<Book, Never>()

    @ObservationIgnored private var cancellables = Set<AnyCancellable>()
    private let storageService: StorageService

    private func debugLog(_ message: String) {
        guard verbosePlaybackLogs else { return }
        AppLogger.player.debug("\(message)")
    }

    private func diagnosticBookID(_ book: Book) -> String {
        DiagnosticLogSanitizer.identifier(for: book.stableId)
    }

    private func logStreamingFailureContext(
        _ error: Error,
        track: AudioTrackInfo,
        url: URL,
        playerItem: AVPlayerItem? = nil,
        phase: String
    ) {
        let nsError = error as NSError
        let providerType = currentProvider?.connection.type.rawValue ?? "none"
        let headerKeys = currentProvider?.getStreamingHeaders().keys.sorted().joined(separator: ", ") ?? "none"
        let customHeaderKeys = currentProvider?.connection.customHeaders?.keys.sorted().joined(separator: ", ") ?? "none"

        AppLogger.player.error("Stream failure during \(phase)")
        let bookID = currentBook.map(diagnosticBookID) ?? "none"
        let sessionID = currentSessionId.map(DiagnosticLogSanitizer.identifier) ?? "none"
        AppLogger.player.debug(
            "bookDiagnosticID=\(bookID) source=\(currentBook?.source.rawValue ?? "unknown") provider=\(providerType)"
        )
        AppLogger.player.debug("sessionDiagnosticID=\(sessionID) trackIndex=\(track.index) startOffset=\(track.startOffset)")
        AppLogger.player.debug("streamURL=\(url.redacted)")
        AppLogger.player.debug("authHeaders=\(headerKeys) customHeaders=\(customHeaderKeys)")
        AppLogger.player.error("errorDomain=\(nsError.domain) errorCode=\(nsError.code) error=\(nsError.localizedDescription)")

        if nsError.domain == NSURLErrorDomain {
            let code = URLError.Code(rawValue: nsError.code)
            AppLogger.player.error("urlError=\(code.rawValue) \(code)")
        }

        if let underlying = nsError.userInfo[NSUnderlyingErrorKey] as? NSError {
            AppLogger.player.debug(
                "underlyingDomain=\(underlying.domain) underlyingCode=\(underlying.code) underlying=\(underlying.localizedDescription)"
            )
        }

        if let playerItem {
            if let itemError = playerItem.error as NSError? {
                AppLogger.player.error(
                    "playerItemErrorDomain=\(itemError.domain) playerItemErrorCode=\(itemError.code) playerItemError=\(itemError.localizedDescription)"
                )
            }

            if let log = playerItem.errorLog(), let lastEvent = log.events.last {
                AppLogger.player.error("errorLogHasServer=\(lastEvent.serverAddress != nil)")
                AppLogger.player.error("errorLogStatus=\(lastEvent.errorStatusCode) comment=\(lastEvent.errorComment ?? "none")")
            }

            if let accessLog = playerItem.accessLog(), let lastEvent = accessLog.events.last {
                AppLogger.player.debug("accessLogHasServer=\(lastEvent.serverAddress != nil)")
                AppLogger.player.debug(
                    "accessLogPlaybackStartOffset=\(lastEvent.playbackStartOffset) observedBitrate=\(lastEvent.observedBitrate)"
                )
            }
        }
    }

    private func normalizedTracks(_ tracks: [AudioTrackInfo]) -> [AudioTrackInfo] {
        tracks.sorted {
            if $0.startOffset == $1.startOffset {
                return $0.index < $1.index
            }
            return $0.startOffset < $1.startOffset
        }
    }

    private func normalizeChaptersIfNeeded(totalDuration: TimeInterval) {
        guard totalDuration > 0,
            var updatedBook = currentBook,
            let chapters = updatedBook.chapters,
            !chapters.isEmpty
        else {
            return
        }

        let normalized: [Chapter]
        let hasAnyPositiveStart = chapters.contains { $0.start > 0 }

        if !hasAnyPositiveStart && chapters.count > 1 {
            let estimatedChapterDuration = totalDuration / Double(chapters.count)
            normalized = chapters.enumerated().map { index, chapter in
                let start = estimatedChapterDuration * Double(index)
                let end =
                    index == chapters.count - 1
                    ? totalDuration
                    : estimatedChapterDuration * Double(index + 1)
                return Chapter(
                    id: chapter.id,
                    start: start,
                    end: end,
                    title: chapter.title,
                    index: chapter.index == 0 ? index : chapter.index
                )
            }
        } else {
            var rebuilt: [Chapter] = []
            rebuilt.reserveCapacity(chapters.count)

            for index in chapters.indices {
                let chapter = chapters[index]
                let previousEnd = rebuilt.last?.end ?? 0
                let start = max(chapter.start, previousEnd)
                let nextStart = chapters[(index + 1)...].map(\.start).first(where: { $0 > start }) ?? totalDuration
                let end = max(chapter.end > start ? chapter.end : nextStart, start)
                rebuilt.append(
                    Chapter(
                        id: chapter.id,
                        start: start,
                        end: min(end, totalDuration),
                        title: chapter.title,
                        index: chapter.index
                    )
                )
            }

            normalized = rebuilt
        }

        guard normalized != chapters else { return }

        AppLogger.player.info("Normalized \(normalized.count) chapter timings using player duration \(Int(totalDuration))s")
        updatedBook.chapters = normalized
        currentBook = updatedBook
        self.bookSession.currentBook = updatedBook
        self.libraryCache.mutateBook(uniqueId: updatedBook.uniqueId) { $0.chapters = normalized }
        profileSession.readerArtifacts.saveCachedChapters(bookId: updatedBook.stableId, chapters: normalized)
        if updatedBook.id != updatedBook.stableId {
            profileSession.readerArtifacts.saveCachedChapters(bookId: updatedBook.id, chapters: normalized)
        }
    }

    private func persistRecentPlaybackSnapshot() {
        guard var book = currentBook else { return }
        if isOverlayPlaybackActive,
            let current = libraryCache.bookInMemory(uniqueId: book.uniqueId)
        {
            book.ebookProgress = current.ebookProgress
            book.epubLocator = current.epubLocator
            book.isFinished = current.isFinished
        }
        book.currentTime = currentTime
        if duration > 0 {
            book.duration = duration
        }
        book.lastUpdate = Date()
        profileSession.bookProgress.saveRecentlyPlayed(book)
        let snapshot = book
        Task(priority: .utility) { await self.bookRepository.upsertBooks([snapshot]) }
        NotificationCenter.default.post(name: .continueListeningNeedsRefresh, object: nil)
    }

    init(profileSession: ProfileSession, startupTimeout: TimeInterval = 20, progressTimeout: TimeInterval = 1.5) {
        self.profileSession = profileSession
        self.startupTimeout = startupTimeout
        self.progressTimeout = progressTimeout
        audioProcessor = AudioProcessor(preferencesStore: profileSession.preferences)
        storageService = profileSession.storageService
        bookSession = profileSession.appState
        libraryCache = profileSession.appState.libraryCache
        connectionStore = profileSession.providerConnections
        bookRepository = profileSession.appState.bookStore
        positionHistory = PositionHistoryStore(storage: profileSession.storage)
        setupAudioSession(activate: false)
        setupObservers()
        registerEnvePlaybackHandoff()
        loadPlaybackPreferences()
    }

    private func runOperation(_ operation: @escaping @MainActor () async -> Void) {
        _ = makeOperation(operation)
    }

    private func makeOperation(_ operation: @escaping @MainActor () async -> Void) -> Task<Void, Never>? {
        guard !isRetired else { return nil }
        let id = UUID()
        let task = Task { [weak self] in
            await operation()
            self?.operations.removeValue(forKey: id)
        }
        operations[id] = task
        return task
    }

    private func startPlaybackPreparation(
        for book: Book,
        operation: @escaping @MainActor () async throws -> Void
    ) {
        startupTask?.cancel()
        let generation = playbackGeneration
        isLoading = true
        playbackError = nil
        startupTask = makeOperation { [self] in
            do {
                try await PlaybackStartupDeadline.run(seconds: startupTimeout, operation: operation)
                guard !Task.isCancelled, !isRetired, generation == playbackGeneration else { return }
                isLoading = false
                isRefreshingResumeProgress = false
                startupTask = nil
                play()
            } catch {
                guard !Task.isCancelled, !isRetired, generation == playbackGeneration else { return }
                isRefreshingResumeProgress = false
                startupTask = nil
                if let sessionID = currentSessionId, !sessionID.hasPrefix("local-"), let provider = currentProvider {
                    let closingPosition = currentTime
                    Task { await provider.reportPlayback(.stopped, book: book, sessionId: sessionID, position: closingPosition) }
                    currentSessionId = nil
                }
                player?.pause()
                if let timeObserver, let player { player.removeTimeObserver(timeObserver) }
                timeObserver = nil
                clearPlaybackItemObservers()
                resetPlaybackRecovery()
                clearNowPlayingSession()
                player = nil
                activeItem = nil
                isPlaying = false
                isLoading = false
                let detail = (error as? URLError)?.code == .timedOut
                    ? "Playback took too long to start. Check the connection and try again."
                    : error.localizedDescription
                playbackError = "Unable to play \"\(book.title)\": \(detail)"
                AppLogger.player.warning("Playback preparation failed for bookDiagnosticID=\(diagnosticBookID(book))")
            }
        }
    }

    func retire() async {
        guard !isRetired else { return }
        isRetired = true
        let jobs = Array(operations.values)
        jobs.forEach { $0.cancel() }
        let finalBook = currentBook
        let finalPosition = currentTime
        let finalDuration = duration
        cancellables.removeAll()
        playbackRecoveryTask?.cancel()
        stop()
        if let finalBook {
            await profileSession.listeningStats.endSession(
                bookId: finalBook.stableId, finalPosition: finalPosition,
                duration: finalDuration, uploadToServer: false
            )
        }
        for job in jobs { await job.value }
        operations.removeAll()
        await profileSession.listeningStats.flush()
        await positionHistory.flush()
        #if os(iOS)
        CFNotificationCenterRemoveEveryObserver(
            CFNotificationCenterGetDarwinNotifyCenter(), Unmanaged.passUnretained(self).toOpaque()
        )
        #endif
    }

    private func registerEnvePlaybackHandoff() {
        #if os(iOS)
        CFNotificationCenterAddObserver(
            CFNotificationCenterGetDarwinNotifyCenter(),
            Unmanaged.passUnretained(self).toOpaque(),
            { _, observer, _, _, _ in
                guard let observer else { return }
                let manager = Unmanaged<PlaybackManager>.fromOpaque(observer).takeUnretainedValue()
                Task { @MainActor [weak manager] in manager?.pauseForMusicPlayback() }
            },
            "com.enve.music.playback.started" as CFString,
            nil,
            .deliverImmediately
        )
        #endif
    }

    private func announcePlaybackOwnership() {
        #if os(iOS)
        CFNotificationCenterPostNotification(
            CFNotificationCenterGetDarwinNotifyCenter(),
            CFNotificationName("com.enve.book.playback.started" as CFString),
            nil,
            nil,
            true
        )
        #endif
    }

    private func pauseForMusicPlayback() {
        guard isPlaying else { return }
        pause(userInitiated: false)
    }

    private func loadPlaybackPreferences() {
        let preferences = profileSession.preferences.loadPreferences()
        let requestedSpeed: Double
        if currentItemIsPodcast {
            let fallback = profileSession.defaults.float(forKey: "podcastPlaybackSpeed")
            requestedSpeed = fallback > 0 ? Double(fallback) : preferences.podcastPlaybackSpeed
        } else {
            let fallbackSpeed = profileSession.defaults.float(forKey: "playbackSpeed")
            let global =
                preferences.playbackSpeed != UserPreferences.default.playbackSpeed
                ? preferences.playbackSpeed
                : (fallbackSpeed > 0 ? Double(fallbackSpeed) : Double(UserPreferences.default.playbackSpeed))
            let perBook = currentBook.flatMap { profileSession.playbackSpeed.speed(forStableId: $0.stableId) }
            requestedSpeed = perBook ?? global
        }

        let clampedSpeed = clampedPlaybackSpeed(Float(requestedSpeed))
        if playbackSpeed != clampedSpeed {
            playbackSpeed = clampedSpeed
        }
        skipForwardInterval = max(1, preferences.skipForwardAmount)
        skipBackwardInterval = max(1, preferences.skipBackwardAmount)
        updateRemoteSkipIntervals()
        updateNowPlayingInfo()
    }

    func switchSpeedForCurrentBook() {
        let prefs = profileSession.preferences.loadPreferences()
        let target: Float
        if currentItemIsPodcast {
            let fallback = profileSession.defaults.float(forKey: "podcastPlaybackSpeed")
            target = clampedPlaybackSpeed(
                Float(
                    fallback > 0 ? Double(fallback) : prefs.podcastPlaybackSpeed
                )
            )
        } else {
            let fallback = profileSession.defaults.float(forKey: "playbackSpeed")
            let global =
                prefs.playbackSpeed != UserPreferences.default.playbackSpeed
                ? prefs.playbackSpeed
                : (fallback > 0 ? Double(fallback) : Double(UserPreferences.default.playbackSpeed))
            let perBook = currentBook.flatMap { profileSession.playbackSpeed.speed(forStableId: $0.stableId) }
            target = clampedPlaybackSpeed(Float(perBook ?? global))
        }
        if playbackSpeed != target {
            playbackSpeed = target
        }
    }

    private func clampedPlaybackSpeed(_ speed: Float) -> Float {
        max(AppConstants.Playback.minSpeed, min(speed, AppConstants.Playback.maxSpeed))
    }

    private func applyPlaybackSpeed() {
        player?.rate = isPlaying && !isStartPending && pendingTrackSwitch == nil ? playbackSpeed : 0
        if currentItemIsPodcast {
            let existing = profileSession.defaults.float(forKey: "podcastPlaybackSpeed")
            if existing != playbackSpeed {
                profileSession.defaults.set(playbackSpeed, forKey: "podcastPlaybackSpeed")
            }
            var prefs = profileSession.preferences.loadPreferences()
            let target = Double(playbackSpeed)
            if prefs.podcastPlaybackSpeed != target {
                prefs.podcastPlaybackSpeed = target
                profileSession.preferences.savePreferences(prefs)
            }
        } else {
            let existing = profileSession.defaults.float(forKey: "playbackSpeed")
            if existing != playbackSpeed {
                profileSession.defaults.set(playbackSpeed, forKey: "playbackSpeed")
            }
            var prefs = profileSession.preferences.loadPreferences()
            let target = Double(playbackSpeed)
            if prefs.playbackSpeed != target {
                prefs.playbackSpeed = target
                profileSession.preferences.savePreferences(prefs)
            }
        }
        updateNowPlayingInfo()
    }

    private func setupAudioSession(activate: Bool = true, then start: @escaping @MainActor @Sendable () -> Void = {}) {
        #if os(iOS)
        audioSessionGeneration &+= 1
        let generation = audioSessionGeneration
        let voiceMode = profileSession.preferences.loadPreferences().basicVoiceMode.audioSessionMode
        let policy: AVAudioSession.RouteSharingPolicy = voiceMode == .voicePrompt ? .default : .longFormAudio
        AudioSessionQueue.perform {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playback, mode: voiceMode, policy: policy, options: [])
            if activate { try session.setActive(true) }
        } completion: { [weak self] failure in
            guard let self, self.audioSessionGeneration == generation, !self.isRetired else { return }
            if let failure {
                AppLogger.player.error("Failed to setup audio session: \(failure)")
            }
            start()
        }
        #else
        start()
        #endif
        NowPlayingCoordinator.shared.setActive(self)
    }

    private func updateNowPlayingInfo() {
        guard let book = currentBook else {
            if hasClearedNowPlayingWhenIdle { return }
            NowPlayingCoordinator.shared.clearNowPlaying(if: self)
            hasClearedNowPlayingWhenIdle = true
            return
        }
        hasClearedNowPlayingWhenIdle = false

        let metadata = resolveAudiobookNowPlayingMetadata(
            book: book,
            currentTime: currentTime,
            playbackDuration: duration
        )
        let info = NowPlayingInfo(
            title: book.title,
            artist: metadata.chapterTitle ?? book.author ?? "Unknown Author",
            albumTitle: book.author,
            duration: metadata.duration,
            elapsed: metadata.elapsed,
            showsProgress: profileSession.preferences.loadPreferences().showLockScreenProgressBar,
            rate: isPlaying ? Double(playbackSpeed) : 0,
            defaultRate: Double(playbackSpeed),
            mediaType: .audio,
            contentIdentifier: book.stableId,
            collectionIdentifier: book.providerId.uuidString,
            serviceIdentifier: Bundle.main.bundleIdentifier ?? "com.enve.enve",
            playbackQueueIndex: 0,
            playbackQueueCount: 1,
            chapterNumber: metadata.chapterNumber,
            chapterCount: metadata.chapterCount,
            artworkURL: book.coverURL
        )
        nowPlayingUpdateTask?.cancel()
        nowPlayingUpdateTask = Task { @MainActor [weak self] in
            guard self != nil else { return }
            NowPlayingCoordinator.shared.updateNowPlaying(info)
        }
    }

    func refreshNowPlayingInfo() {
        updateNowPlayingInfo()
    }

    private func setupObservers() {
        NotificationCenter.default.publisher(for: .preferencesDidChange)
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in
                self?.loadPlaybackPreferences()
            }
            .store(in: &cancellables)

        #if os(iOS)
        NotificationCenter.default.publisher(for: UIApplication.didEnterBackgroundNotification)
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in
                guard let self else { return }
                self.suspendNonEssentialBackgroundWork = true
                self.lastBackgroundTimePublishAt = .distantPast
                if self.isPlaying {
                    self.syncProgress(forceLocalWrite: true)
                    self.startSyncTimer()
                } else {
                    self.stopSyncTimer()
                }
            }
            .store(in: &cancellables)

        NotificationCenter.default.publisher(for: UIApplication.willEnterForegroundNotification)
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in
                guard let self else { return }
                self.suspendNonEssentialBackgroundWork = false
                self.lastBackgroundTimePublishAt = .distantPast
                if self.isOverlayPlaybackActive {
                    self.syncProgress(forceLocalWrite: true)
                }
                if self.isPlaying {
                    self.startSyncTimer()
                }
            }
            .store(in: &cancellables)

        NotificationCenter.default.publisher(for: AVAudioSession.routeChangeNotification)
            .receive(on: RunLoop.main)
            .sink { [weak self] notification in
                guard let info = notification.userInfo,
                    let reasonValue = info[AVAudioSessionRouteChangeReasonKey] as? UInt,
                    let reason = AVAudioSession.RouteChangeReason(rawValue: reasonValue),
                    let previousRoute = info[AVAudioSessionRouteChangePreviousRouteKey] as? AVAudioSessionRouteDescription
                else { return }

                self?.handleAudioRouteChange(
                    reason: reason,
                    previousOutputs: previousRoute.outputs.map(\.portType),
                    currentOutputs: AVAudioSession.sharedInstance().currentRoute.outputs.map(\.portType)
                )
            }
            .store(in: &cancellables)

        NotificationCenter.default.publisher(for: AVAudioSession.interruptionNotification)
            .receive(on: RunLoop.main)
            .sink { [weak self] notification in
                guard let self = self,
                    let userInfo = notification.userInfo,
                    let typeValue = userInfo[AVAudioSessionInterruptionTypeKey] as? UInt,
                    let type = AVAudioSession.InterruptionType(rawValue: typeValue)
                else {
                    return
                }

                #if targetEnvironment(simulator)

                AppLogger.player.info("Ignoring audio-session interruption on simulator (type: \(type.rawValue))")
                return
                #else

                switch type {
                case .began:
                    let wasPlaying = self.isPlaying
                    self.shouldResumeAfterInterruption = wasPlaying

                    if wasPlaying {
                        AppLogger.player.info("Audio interrupted; pausing playback")
                        self.pause(userInitiated: false, interrupted: true)
                    }

                case .ended:
                    let optionsRaw = userInfo[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0
                    let options = AVAudioSession.InterruptionOptions(rawValue: optionsRaw)
                    let shouldResume = options.contains(.shouldResume)

                    guard self.shouldResumeAfterInterruption else {
                        self.shouldResumeAfterInterruption = false
                        return
                    }

                    self.shouldResumeAfterInterruption = false

                    guard shouldResume, self.currentBook != nil else {
                        AppLogger.player.info("Interruption ended without resume signal")
                        return
                    }

                    AppLogger.player.info("Interruption ended; auto-resuming playback")
                    self.play()

                @unknown default:
                    self.shouldResumeAfterInterruption = false
                }
                #endif
            }
            .store(in: &cancellables)
        #endif
    }

    #if os(iOS)
    func handleAudioRouteChange(
        reason: AVAudioSession.RouteChangeReason,
        previousOutputs: [AVAudioSession.Port],
        currentOutputs: [AVAudioSession.Port]
    ) {
        guard reason == .oldDeviceUnavailable || reason == .routeConfigurationChange,
            previousOutputs.contains(.carAudio), !currentOutputs.contains(.carAudio),
            isPlaying || shouldResumeAfterInterruption || isRefreshingResumeProgress
        else { return }

        shouldResumeAfterInterruption = false
        pause()
    }
    #endif

    private var currentStatsTickInterval: TimeInterval {
        #if os(iOS)
        return UIApplication.shared.applicationState == .active ? activeStatsTickInterval : backgroundStatsTickInterval
        #else
        return activeStatsTickInterval
        #endif
    }

    private var currentProgressSyncInterval: TimeInterval {
        #if os(iOS)
        return UIApplication.shared.applicationState == .active ? activeProgressSyncInterval : backgroundProgressSyncInterval
        #else
        return activeProgressSyncInterval
        #endif
    }

    private var isAppActive: Bool {
        #if os(iOS)
        return UIApplication.shared.applicationState == .active
        #else
        return true
        #endif
    }

    private func updateRemoteSkipIntervals() {
        NowPlayingCoordinator.shared.updateSkipIntervals(
            forward: skipForwardInterval,
            backward: skipBackwardInterval
        )
    }

    func playDirectURL(_ book: Book, url: URL, startPosition: TimeInterval? = nil) {
        guard !isRetired else { return }
        let requestedStart = startPosition.map { max(0, $0) }
        AppLogger.player.debug("playDirectURL bookDiagnosticID=\(diagnosticBookID(book)) url=\(url.redacted)")

        if currentBook?.stableId == book.stableId && player != nil {
            if let requestedStart { seek(to: requestedStart) }
            resume()
            return
        }

        stop()

        var resumeTime: TimeInterval = 0
        if let requestedStart {
            resumeTime = requestedStart
        } else if let stored = profileSession.bookProgress.loadProgress(for: book) {
            resumeTime = stored.progress
        } else if let appProgress = profileSession.progress.progress(for: book) {
            resumeTime = appProgress.currentTime
        }

        currentBook = book
        currentProvider = nil
        switchSpeedForCurrentBook()
        duration = book.duration ?? 0
        currentTime = resumeTime
        isLoading = true
        playbackError = nil

        let track = AudioTrackInfo(
            index: 0,
            startOffset: 0,
            duration: book.duration ?? 0,
            contentUrl: url.absoluteString,
            mimeType: "audio/mpeg"
        )
        currentTracks = [track]
        currentTrackIndex = 0
        currentTrackStartOffset = 0

        runOperation { [self] in
            do {
                try await loadAndPlayTrack(track, seekTime: resumeTime)
                await MainActor.run {
                    self.isLoading = false
                    self.play()
                }
            } catch {
                AppLogger.player.error("Direct URL playback failed: \(error)")
                await MainActor.run {
                    self.isLoading = false
                    self.playbackError = "Unable to play \"\(book.title)\": \(error.localizedDescription)"
                }
            }
        }
    }

    func playOverlayTracks(
        _ tracks: [AudioTrackInfo],
        book: Book,
        totalDuration: TimeInterval,
        resumeTime: TimeInterval
    ) async throws -> String {
        if isOverlayPlaybackActive,
            currentBook?.uniqueId == book.uniqueId,
            player != nil
        {
            isLoading = false
            if !isPlaying { resume() }
            return currentSessionId ?? "overlay-\(book.uniqueId)"
        }
        guard !tracks.isEmpty else { throw PlaybackError.assetNotPlayable }

        stop(invalidatePendingOverlayPreparation: false)

        currentBook = book
        currentProvider = nil
        switchSpeedForCurrentBook()
        duration = totalDuration
        currentTime = resumeTime
        isLoading = true
        playbackError = nil
        let sessionId = "overlay-\(book.uniqueId)-\(UUID().uuidString)"
        currentSessionId = sessionId

        let orderedTracks = normalizedTracks(tracks)
        self.currentTracks = orderedTracks

        do {
            if let state = orderedTracks.playbackState(at: resumeTime) {
                currentTrackIndex = state.index
                currentTrackStartOffset = state.track.startOffset
                try await loadAndPlayTrack(
                    state.track,
                    seekTime: state.localTime,
                    expectedSessionId: sessionId
                )
            } else {
                currentTrackIndex = 0
                currentTrackStartOffset = orderedTracks[0].startOffset
                try await loadAndPlayTrack(
                    orderedTracks[0],
                    seekTime: 0,
                    expectedSessionId: sessionId
                )
            }
            guard currentSessionId == sessionId else { throw CancellationError() }
            isLoading = false
            return sessionId
        } catch {
            if currentSessionId == sessionId {
                stop(invalidatePendingOverlayPreparation: false)
                isLoading = false
            }
            throw error
        }
    }

    func playLocalBook(
        _ book: Book, startPosition: TimeInterval? = nil, provider: (any PlaybackSessionProvider)? = nil
    ) {
        guard !isRetired else { return }
        let requestedStart = startPosition.map { max(0, $0) }
        AppLogger.player.debug("playLocalBook bookDiagnosticID=\(diagnosticBookID(book)) source=\(book.source)")

        let hasDownload = profileSession.localStorage.isAudiobookDownloaded(book)
        let hasLocalPlayer = (player?.currentItem?.asset as? AVURLAsset)?.url.isFileURL == true
        if currentBook?.stableId == book.stableId,
            player?.currentItem?.status == .readyToPlay, !isLoading, !hasDownload || hasLocalPlayer {
            AppLogger.player.info("Same book already loaded, resuming...")
            if let requestedStart { seek(to: requestedStart) }
            resume()
            return
        }

        stop()

        var resumeTime = hasDownload ? max(0, book.currentTime) : 0
        var localUpdate = hasDownload && (resumeTime > 0 || book.isFinished) ? book.lastUpdate : .distantPast
        if let storedProgress = profileSession.bookProgress.loadProgress(for: book) {
            resumeTime = storedProgress.progress
            localUpdate = Date(timeIntervalSince1970: storedProgress.lastUpdated)
            AppLogger.player.info("Using stored progress: \(resumeTime)s")
        } else if let appProgress = profileSession.progress.progress(for: book) {
            resumeTime = appProgress.currentTime
            localUpdate = appProgress.lastUpdate
            AppLogger.player.info("Using AppState progress: \(resumeTime)s")
        }

        currentBook = book
        currentProvider = provider ?? connectionStore.capability(PlaybackSessionProvider.self, for: book)
        switchSpeedForCurrentBook()
        duration = book.duration ?? 0
        currentTime = requestedStart ?? resumeTime
        isLoading = true
        playbackError = nil

        if hasDownload {
            if profileSession.progress.syncProgressToServer {
                profileSession.sync.protectDownloadedProgress(for: book, position: resumeTime, updatedAt: localUpdate, duration: duration)
            }
            startPlaybackPreparation(for: book) { [self] in
                try await setupLocalPlayer(for: book, resumeTime: requestedStart ?? resumeTime)
            }
            return
        }

        runOperation { [self] in
            do {
                let resolvedResumeTime = if let requestedStart {
                    requestedStart
                } else {
                    await resolveProviderOpenResumeTime(
                        for: book,
                        provider: currentProvider,
                        initialResumeTime: resumeTime,
                        localUpdate: localUpdate
                    )
                }
                try await setupLocalPlayer(for: book, resumeTime: resolvedResumeTime)
                await MainActor.run {
                    self.isLoading = false
                    self.play()
                }
            } catch {
                AppLogger.player.error("Failed to setup local player: \(error)")
                await MainActor.run {
                    self.isLoading = false
                    self.playbackError = "Unable to play \"\(book.title)\": \(error.localizedDescription)"
                }
            }
        }
    }

    private func startLocalTracks(_ tracks: [AudioTrackInfo], sessionId: String, resumeTime: TimeInterval) async throws {
        currentSessionId = sessionId
        currentTracks = normalizedTracks(tracks)
        let state = currentTracks.playbackState(at: resumeTime)
        let index = state?.index ?? 0
        let track = currentTracks[index]
        currentTrackIndex = index
        currentTrackStartOffset = track.startOffset
        try await loadAndPlayTrack(track, seekTime: state?.localTime ?? 0)
    }

    private func setupLocalPlayer(for book: Book, resumeTime: TimeInterval) async throws {
        AppLogger.player.debug("Setting up local player bookDiagnosticID=\(diagnosticBookID(book))")

        if let localPlaybackIssue = profileSession.localStorage.unsupportedLocalPlaybackReason(for: book) {
            throw NSError(
                domain: "PlaybackManager",
                code: 5,
                userInfo: [NSLocalizedDescriptionKey: localPlaybackIssue]
            )
        }

        if var localTracks = makeLocalTracks(for: book), !localTracks.isEmpty {
            if localTracks.count == 1, let fileURL = URL(string: localTracks[0].contentUrl), fileURL.isFileURL {
                if DownloadArchiveFileSystem.isZipFile(at: fileURL) {
                    AppLogger.player.info("Downloaded file is actually a ZIP archive, extracting...")
                    let dir = fileURL.deletingLastPathComponent()
                    try await DownloadArchiveFileSystem.extractZip(at: fileURL, to: dir)
                    if let newTracks = makeLocalTracks(for: book), !newTracks.isEmpty {
                        localTracks = newTracks
                        AppLogger.player.info("Extracted \(localTracks.count) audio file(s) from ZIP")
                    } else {
                        throw PlaybackError.downloadedFileEmpty(path: "ZIP archive contained no playable audio files")
                    }
                }
            }
            if localTracks.count > 1 {
                AppLogger.player.info("Found \(localTracks.count) local downloaded file(s)")
            } else {
                let localURL = URL(string: localTracks[0].contentUrl)
                let descriptor = localURL.map(DiagnosticLogSanitizer.fileDescriptor) ?? "file[unresolved]"
                AppLogger.player.debug("Found local download: \(descriptor)")
            }
            try await startLocalTracks(localTracks, sessionId: "local-\(book.id)", resumeTime: resumeTime)
            return
        }

        if book.source == .smb {
            AppLogger.player.info("SMB book not downloaded, starting streaming server...")
            guard profileSession.isOwner else { throw URLError(.unsupportedURL) }
            guard let streamURLs = try await SMBStreamingServer.shared.startStreamingAllFiles(book: book),
                !streamURLs.isEmpty
            else {
                throw PlaybackError.smbStreamFailed
            }

            AppLogger.player.info("SMB streaming \(streamURLs.count) file(s)")
            let bookTracks = book.audioTracks ?? []
            var cumulativeOffset: TimeInterval = 0
            var smbTracks: [AudioTrackInfo] = []

            for (index, url) in streamURLs.enumerated() {
                let trackDuration: TimeInterval
                if index < bookTracks.count, bookTracks[index].duration > 0 {
                    trackDuration = bookTracks[index].duration
                } else if let totalDuration = book.duration, totalDuration > 0, streamURLs.count > 0 {
                    trackDuration = totalDuration / Double(streamURLs.count)
                } else {
                    trackDuration = 3600
                }

                let ext = url.pathExtension.lowercased()
                let mime: String
                switch ext {
                case "m4b", "m4a": mime = "audio/mp4"
                case "mp3": mime = "audio/mpeg"
                case "flac": mime = "audio/flac"
                default: mime = "audio/mpeg"
                }

                smbTracks.append(
                    AudioTrackInfo(
                        index: index,
                        startOffset: cumulativeOffset,
                        duration: trackDuration,
                        contentUrl: url.absoluteString,
                        mimeType: mime
                    )
                )
                cumulativeOffset += trackDuration
            }

            try await startLocalTracks(smbTracks, sessionId: "smb-stream-\(book.id)", resumeTime: resumeTime)
            return
        }

        if let localTracks = buildLocalTrackInfos(from: book), !localTracks.isEmpty {
            AppLogger.player.info("Using \(localTracks.count) local track(s) from book metadata")
            try await startLocalTracks(localTracks, sessionId: "local-\(book.id)", resumeTime: resumeTime)
            return
        }

        if let filePath = book.filePath {
            let url = Self.resolveLocalPath(filePath)
            AppLogger.player.debug("Using local file: \(DiagnosticLogSanitizer.fileDescriptor(for: url))")
            let track = AudioTrackInfo(
                index: 0,
                startOffset: 0,
                duration: book.duration ?? 0,
                contentUrl: url.absoluteString,
                mimeType: "audio/mp4"
            )
            self.currentSessionId = "local-\(book.id)"
            self.currentTracks = [track]
            self.currentTrackIndex = 0
            self.currentTrackStartOffset = 0
            try await loadAndPlayTrack(track, seekTime: resumeTime)
            return
        }

        throw PlaybackError.noAudioSource
    }

    func playBook(_ book: Book, provider: any PlaybackSessionProvider, startPosition: TimeInterval? = nil) {
        guard !isRetired else { return }
        if profileSession.localStorage.isAudiobookDownloaded(book),
            profileSession.localStorage.unsupportedLocalPlaybackReason(for: book) == nil
        {
            playLocalBook(book, startPosition: startPosition, provider: provider)
            return
        }
        let requestedStart = startPosition.map { max(0, $0) }
        AppLogger.player.debug("playBook bookDiagnosticID=\(diagnosticBookID(book))")
        AppLogger.player.debug("Provider: \(type(of: provider))")
        let currentBookID = currentBook.map(diagnosticBookID) ?? "none"
        AppLogger.player.debug("Current bookDiagnosticID=\(currentBookID)")
        AppLogger.player.debug("Player exists: \(player != nil)")
        AppLogger.player.debug("Is playing: \(isPlaying)")
        AppLogger.player.debug("Current time in memory: \(currentTime)s")

        if currentBook?.stableId == book.stableId, !isLoading, playbackError == nil,
            currentSessionId != nil, player?.currentItem === activeItem, activeItem?.status == .readyToPlay
        {
            AppLogger.player.info("Same book already loaded, resuming from currentTime: \(currentTime)s...")
            refreshCurrentTimeFromPlayer()
            if let requestedStart { seek(to: requestedStart) }
            resume()
            return
        }

        AppLogger.player.info("Loading new book...")
        AppLogger.player.debug("Book diagnosticID: \(diagnosticBookID(book))")
        stop()

        let localProgress = profileSession.progress.progress(for: book)
        var localTime = localProgress?.currentTime ?? 0
        var localUpdate = localProgress?.lastUpdate ?? Date.distantPast
        AppLogger.player.info("AppState progress: \(localTime)s, lastUpdate: \(localUpdate)")

        if let storedProgress = profileSession.bookProgress.loadProgress(for: book) {
            AppLogger.player.debug("Stored playback position=\(storedProgress.progress)s")
            if storedProgress.progress > localTime {
                localTime = storedProgress.progress
                localUpdate = Date(timeIntervalSince1970: storedProgress.lastUpdated)
                AppLogger.player.info("Using StorageService progress as it's higher: \(localTime)s")
            }
        } else {
            AppLogger.player.debug("No scoped playback progress found for bookDiagnosticID=\(diagnosticBookID(book))")
        }

        if let requestedStart {
            startResolvedPlayback(book: book, provider: provider, resumeTime: requestedStart, usesSessionResume: false)
            return
        }

        #if os(tvOS)
        if localTime == 0, book.currentTime > 0, book.lastUpdate > localUpdate {
            localTime = book.currentTime
            localUpdate = book.lastUpdate
        }
        #endif

        if book.source == .booklore, book.mediaType == .audiobook {
            currentBook = book
            currentProvider = provider
            duration = book.duration ?? 0
            currentTime = localTime
            isLoading = true
            let generation = playbackGeneration
            startupTask = makeOperation { [self] in
                await reconcileGrimmoryAudiobook(book: book, provider: provider, localTime: localTime, generation: generation)
            }
            return
        }

        let freshBook = self.libraryCache.bookInMemory(uniqueId: book.uniqueId)
        let serverTime = freshBook?.currentTime ?? book.currentTime
        let serverUpdate = freshBook?.lastUpdate ?? book.lastUpdate

        AppLogger.player.info("Server/book progress: \(serverTime)s, lastUpdate: \(String(describing: serverUpdate))")

        let recentlySynced = localUpdate.timeIntervalSinceNow > -AppConstants.Playback.recentSyncWindow

        if abs(localTime - serverTime) > AppConstants.Playback.syncConflictThreshold && serverTime > 0 && localTime > 0 && !recentlySynced {
            AppLogger.player.debug(
                "Sync conflict for bookDiagnosticID=\(diagnosticBookID(book)). Local: \(localTime)s, Server: \(serverTime)s"
            )
            self.syncConflict = (local: localTime, server: serverTime, bookId: book.id)
            self.currentBook = book
            self.currentProvider = provider
            self.currentTime = localTime
            return
        }

        let resumeTime: TimeInterval
        if localTime > 0 {
            resumeTime = localTime
            AppLogger.player.info("Using local storage progress: \(localTime)s")
        } else if serverTime > 0 {
            resumeTime = serverTime
            AppLogger.player.info("Using book.currentTime progress: \(serverTime)s")
        } else {
            resumeTime = 0
            AppLogger.player.info("Starting from beginning")
        }

        currentBook = book
        currentProvider = provider
        switchSpeedForCurrentBook()
        duration = book.duration ?? 0
        currentTime = resumeTime

        isLoading = true
        playbackError = nil

        startPlaybackPreparation(for: book) { [self] in
            let resolvedResumeTime = await resolveProviderOpenResumeTime(
                for: book,
                provider: provider,
                initialResumeTime: resumeTime,
                localUpdate: localUpdate
            )
            try Task.checkCancellation()
            try await setupPlayer(for: book, provider: provider, resumeTime: resolvedResumeTime)
        }
    }

    private func reconcileGrimmoryAudiobook(
        book: Book,
        provider: any PlaybackSessionProvider,
        localTime: TimeInterval,
        generation: Int
    ) async {
        guard profileSession.serverSyncEnabled else {
            startResolvedPlayback(book: book, provider: provider, resumeTime: localTime)
            return
        }
        let grimmory = provider as? BookloreProvider
        func isCurrent() -> Bool {
            !Task.isCancelled && !isRetired && generation == playbackGeneration && currentBook?.uniqueId == book.uniqueId
        }

        var resolvedBook = book
        var duration = book.duration ?? 0
        if duration <= 0, let grimmory,
            let session = try? await PlaybackStartupDeadline.run(seconds: progressTimeout, operation: {
                try await grimmory.startPlaybackSession(for: book)
            })
        {
            let trackDuration = session.audioTracks.reduce(0.0) { $0 + max($1.duration, 0) }
            if trackDuration > 0 {
                duration = trackDuration
                resolvedBook.duration = duration
            }
        }
        guard isCurrent() else { return }

        var serverTime: TimeInterval = 0
        var serverStamp: Date?
        if let grimmory,
            let result = try? await PlaybackStartupDeadline.run(seconds: progressTimeout, operation: {
                try await grimmory.fetchAudiobookProgress(for: resolvedBook)
            }),
            let stamp = result.updatedAt
        {
            serverTime =
                result.positionSeconds > 0
                ? result.positionSeconds
                : (duration > 0 ? result.percentage * duration : 0)
            serverStamp = stamp
        }
        guard isCurrent() else { return }

        guard profileSession.serverSyncEnabled else {
            startResolvedPlayback(book: resolvedBook, provider: provider, resumeTime: localTime)
            return
        }
        let decision = decideGrimmoryOpen(
            localTime: localTime,
            serverTime: serverTime,
            serverStamp: serverStamp,
            anchor: profileSession.bookProgress.loadServerStamp(for: resolvedBook),
            isFinished: resolvedBook.isFinished || resolvedBook.serverReadStatus == "READ"
        )

        switch decision {
        case .noServerData:
            startResolvedPlayback(book: resolvedBook, provider: provider, resumeTime: localTime)

        case .adoptServer(let resume):
            profileSession.bookProgress.saveProgress(for: resolvedBook, progress: resume, duration: duration)
            if let serverStamp { profileSession.bookProgress.saveServerStamp(for: resolvedBook, serverStamp) }
            AppLogger.player.debug(
                "[Booklore open] pulling server \(Int(resume))s over local \(Int(localTime))s for bookDiagnosticID=\(diagnosticBookID(resolvedBook))"
            )
            startResolvedPlayback(book: resolvedBook, provider: provider, resumeTime: resume)

        case .keepLocal(let resume, let push):
            if let serverStamp { profileSession.bookProgress.saveServerStamp(for: resolvedBook, serverStamp) }
            startResolvedPlayback(book: resolvedBook, provider: provider, resumeTime: resume)
            if push {
                runOperation { [self] in
                    await profileSession.sync.pushProgress(
                        book: resolvedBook,
                        forceImmediate: true,
                        domain: .audiobook
                    )
                }
            }

        case .conflict(let local, let server):

            AppLogger.player.debug(
                "[Booklore open] conflict: server \(Int(server))s behind local \(Int(local))s for bookDiagnosticID=\(diagnosticBookID(resolvedBook))"
            )
            currentBook = resolvedBook
            currentProvider = provider
            self.duration = duration
            currentTime = local
            isLoading = false
            startupTask = nil
            pendingGrimmoryServerStamp = serverStamp
            syncConflict = (local: local, server: server, bookId: resolvedBook.id)
        }
    }

    private func startResolvedPlayback(
        book: Book,
        provider: any PlaybackSessionProvider,
        resumeTime: TimeInterval,
        usesSessionResume: Bool = true
    ) {
        currentBook = book
        currentProvider = provider
        switchSpeedForCurrentBook()
        duration = book.duration ?? 0
        currentTime = resumeTime
        isLoading = true
        playbackError = nil
        startPlaybackPreparation(for: book) { [self] in
            try await setupPlayer(for: book, provider: provider, resumeTime: resumeTime, usesSessionResume: usesSessionResume)
        }
    }

    private func resolveProviderOpenResumeTime(
        for book: Book,
        provider: (any PlaybackSessionProvider)?,
        initialResumeTime: TimeInterval,
        localUpdate: Date? = nil
    ) async -> TimeInterval {
        let generation = playbackGeneration
        guard profileSession.serverSyncEnabled, NetworkPolicyService.shared.isConnected,
            let provider,
            book.mediaType == .audiobook,
            book.source != .local,
            book.source != .smb,
            book.source != .booklore,
            let progressProvider = provider as? any AudiobookProgressPulling,
            let result = try? await PlaybackStartupDeadline.run(seconds: progressTimeout, operation: {
                try await progressProvider.fetchAudiobookProgress(for: book)
            })
        else {
            return initialResumeTime
        }

        guard !Task.isCancelled, !isRetired, generation == playbackGeneration,
            currentBook?.uniqueId == book.uniqueId, profileSession.serverSyncEnabled else { return initialResumeTime }
        var serverTime = result.positionSeconds
        if serverTime <= 0,
            let duration = book.duration,
            duration > 0,
            result.percentage > 0
        {
            serverTime = result.percentage * duration
        }

        if provider.capabilities.contains(.audiobookProgressRefreshOnResume),
            let serverDate = result.updatedAt, serverDate > .distantPast,
            let localUpdate, localUpdate > .distantPast
        {
            guard serverDate > localUpdate, serverTime.isFinite, serverTime >= 0,
                abs(serverTime - initialResumeTime) > 0.5 else { return initialResumeTime }
            applyOpenResumeTime(serverTime, for: book, updatedAt: serverDate, persist: true)
            return serverTime
        }

        guard serverTime > 0 else { return initialResumeTime }

        let tolerance = AppConstants.Playback.syncConflictThreshold
        if book.source == .storyteller, let serverStamp = result.updatedAt {
            if let localUpdate, localUpdate >= serverStamp { return initialResumeTime }
            let anchor = profileSession.bookProgress.loadServerStamp(for: book)
            let serverChanged = anchor == nil || serverStamp > anchor!.addingTimeInterval(0.5)
            if serverChanged || initialResumeTime <= tolerance {
                applyOpenResumeTime(serverTime, for: book, updatedAt: serverStamp, persist: true)
                profileSession.bookProgress.saveServerStamp(for: book, serverStamp)
                AppLogger.player.info(
                    "Using Storyteller server progress at open: \(Int(serverTime))s (local was \(Int(initialResumeTime))s)"
                )
                return serverTime
            }
        }

        let serverIsNewer =
            result.updatedAt.map { stamp in
                localUpdate.map { stamp > $0 } ?? true
            } ?? false
        let shouldAdopt =
            initialResumeTime <= tolerance
            || serverTime > initialResumeTime + tolerance
            || (serverIsNewer && abs(serverTime - initialResumeTime) > tolerance)

        guard shouldAdopt else { return initialResumeTime }

        applyOpenResumeTime(serverTime, for: book, updatedAt: result.updatedAt, persist: true)
        AppLogger.player.info("Using provider progress at open: \(Int(serverTime))s (local was \(Int(initialResumeTime))s)")
        return serverTime
    }

    private func applyOpenResumeTime(_ time: TimeInterval, for book: Book, updatedAt: Date?, persist: Bool) {
        currentTime = time
        let stamp = updatedAt ?? Date()

        if var activeBook = currentBook, activeBook.uniqueId == book.uniqueId {
            activeBook.currentTime = time
            activeBook.lastUpdate = stamp
            currentBook = activeBook
            self.bookSession.currentBook = activeBook
        } else if var activeBook = self.bookSession.currentBook, activeBook.uniqueId == book.uniqueId {
            activeBook.currentTime = time
            activeBook.lastUpdate = stamp
            self.bookSession.currentBook = activeBook
        }

        self.libraryCache.mutateBook(uniqueId: book.uniqueId) {
            $0.currentTime = time
            $0.lastUpdate = stamp
        }

        guard persist, time >= 0 else { return }

        let duration = book.duration ?? self.duration
        profileSession.bookProgress.saveProgress(
            for: book,
            progress: time,
            duration: duration,
            at: stamp
        )
        profileSession.progress.update(
            UserMediaProgress(
                id: UUID().uuidString,
                libraryItemId: book.isPodcastEpisode ? (book.podcastLibraryItemId ?? book.id) : book.id,
                providerId: book.providerId,
                episodeId: book.episodeId,
                currentTime: time,
                progress: duration > 0 ? time / duration : 0,
                isFinished: duration > 0 && time >= duration - 5,
                duration: duration,
                lastUpdate: stamp,
                ebookProgress: nil
            )
        )
        guard !isRetired, profileSession.pendingSync.entries[book.stableId]?.downloadedBaseline == nil else { return }
        runOperation { [self] in
            await profileSession.playback.linkedProgress.recordAudiobookProgress(
                book: book,
                currentTime: time,
                isFinished: duration > 0 && time >= duration - 5,
                observedAt: stamp,
                authoritative: true
            )
        }
    }

    private func setupPlayer(for book: Book, provider: any PlaybackSessionProvider, resumeTime: TimeInterval, usesSessionResume: Bool = true) async throws {
        let generation = playbackGeneration
        try Task.checkCancellation()
        AppLogger.player.debug("Setting up player bookDiagnosticID=\(diagnosticBookID(book))")
        AppLogger.player.debug("Resume time: \(resumeTime)s")
        self.currentProvider = provider
        let localPlaybackIssue = profileSession.localStorage.unsupportedLocalPlaybackReason(for: book)

        if localPlaybackIssue == nil,
            let localTracks = makeLocalTracks(for: book), !localTracks.isEmpty
        {
            let reason = NetworkPolicyService.shared.isConnected ? "downloaded book" : "offline mode"
            AppLogger.player.info("Using \(localTracks.count) local file(s) (\(reason))")
            try await startLocalTracks(localTracks, sessionId: "local-\(book.id)", resumeTime: resumeTime)
            return
        }

        if let localPlaybackIssue {
            AppLogger.player.warning("Skipping local playback for unsupported download: \(localPlaybackIssue)")
        }

        AppLogger.player.info("No local download, starting playback session...")
        let session: PlaybackSessionInfo
        do {
            session = try await startStreamingSession(for: book, provider: provider)
            do {
                guard !isRetired, generation == playbackGeneration else { throw CancellationError() }
                try Task.checkCancellation()
            } catch {
                let sessionID = session.sessionId
                Task { await provider.reportPlayback(.stopped, book: book, sessionId: sessionID, position: resumeTime) }
                throw error
            }
            AppLogger.player.info("Playback session started successfully")
        } catch {
            try Task.checkCancellation()
            if localPlaybackIssue == nil,
                let localTracks = makeLocalTracks(for: book), !localTracks.isEmpty
            {
                AppLogger.player.error("Streaming session failed, falling back to \(localTracks.count) local file(s): \(error)")
                try await startLocalTracks(localTracks, sessionId: "local-\(book.id)", resumeTime: resumeTime)
                return
            }
            throw error
        }

        self.currentSessionId = session.sessionId
        let orderedTracks = normalizedTracks(session.audioTracks)
        guard let firstTrack = orderedTracks.first else {
            AppLogger.player.warning(
                "Playback session returned zero audio tracks for bookDiagnosticID=\(diagnosticBookID(book))"
            )
            throw PlaybackError.emptyPlaybackSession(bookTitle: book.title)
        }
        let sessionDuration = orderedTracks.totalDuration
        let playbackBook = book.withPlaybackSessionTimeline(
            tracks: orderedTracks,
            duration: sessionDuration > 0 ? sessionDuration : book.duration
        )
        self.currentBook = playbackBook
        self.bookSession.currentBook = playbackBook
        self.libraryCache.mutateBook(uniqueId: playbackBook.uniqueId) {
            $0.duration = playbackBook.duration
            $0.currentTime = playbackBook.currentTime
            $0.lastUpdate = playbackBook.lastUpdate
        }
        self.currentTracks = orderedTracks

        let hasUnknownTrackDuration = orderedTracks.count > 1 && orderedTracks.contains { $0.duration <= 0 }
        let effectiveResumeTime = resolvePlaybackResumeTime(
            requestedTime: resumeTime,
            sessionTime: profileSession.serverSyncEnabled && usesSessionResume ? session.serverCurrentTime : nil,
            duration: hasUnknownTrackDuration ? 0 : sessionDuration,
            tolerance: AppConstants.Playback.resumeTimeTolerance
        )
        if profileSession.serverSyncEnabled, resumeTime <= AppConstants.Playback.resumeTimeTolerance,
            let serverTime = session.serverCurrentTime,
            effectiveResumeTime == serverTime
        {
            AppLogger.player.info("Using server session currentTime: \(Int(serverTime))s")
        } else if effectiveResumeTime != resumeTime {
            AppLogger.player.info("Resume time \(resumeTime)s exceeds duration \(sessionDuration)s; resetting to 0")
        }
        if sessionDuration > 0 {
            self.duration = sessionDuration
        }
        if abs(currentTime - effectiveResumeTime) > AppConstants.Playback.seekCorrectionThreshold {
            applyOpenResumeTime(effectiveResumeTime, for: playbackBook, updatedAt: nil, persist: effectiveResumeTime > 0)
        }

        AppLogger.player.debug(
            "Session diagnosticID: \(DiagnosticLogSanitizer.identifier(for: session.sessionId))"
        )
        AppLogger.player.debug("Audio tracks count: \(orderedTracks.count)")

        for (index, track) in orderedTracks.enumerated() {
            AppLogger.player.info("Track \(index): startOffset=\(track.startOffset)s, duration=\(track.duration)s")
        }

        guard let state = orderedTracks.playbackState(at: effectiveResumeTime) else {
            AppLogger.player.info("Could not find track for time \(effectiveResumeTime), defaulting to start")
            currentTrackIndex = 0
            currentTrackStartOffset = firstTrack.startOffset
            try await loadAndPlayTrack(firstTrack, seekTime: 0)
            return
        }

        currentTrackIndex = state.index
        let targetTrack = state.track
        let localSeekTime = state.localTime
        currentTrackStartOffset = targetTrack.startOffset

        AppLogger.player.info("Selected track index: \(state.index) (Property Index: \(targetTrack.index))")
        AppLogger.player.info("Track start offset: \(targetTrack.startOffset)s")
        AppLogger.player.info("Local seek time within track: \(localSeekTime)s")

        guard let url = URL(string: targetTrack.contentUrl) else {
            AppLogger.player.error("Invalid audio URL for track \(targetTrack.index)")
            throw PlaybackError.invalidURL
        }

        AppLogger.player.info("Selected track URL: \(url.redacted)")
        AppLogger.player.info("Chapters: \(session.chapters.count)")

        if !session.chapters.isEmpty && ((book.chapters?.isEmpty ?? true) || (self.currentBook?.chapters?.isEmpty ?? true)) {
            AppLogger.player.warning("Updating missing chapters from session...")

            let sessionChapters = session.chapters

            profileSession.readerArtifacts.saveCachedChapters(bookId: book.stableId, chapters: sessionChapters)
            if book.id != book.stableId {
                profileSession.readerArtifacts.saveCachedChapters(bookId: book.id, chapters: sessionChapters)
            }

            await MainActor.run {
                if var updatedBook = self.currentBook {
                    updatedBook.chapters = sessionChapters
                    self.currentBook = updatedBook
                    self.bookSession.currentBook = updatedBook
                    self.libraryCache.mutateBook(uniqueId: updatedBook.uniqueId) { $0.chapters = sessionChapters }
                }
            }
        }

        try await loadAndPlayTrack(targetTrack, seekTime: localSeekTime)
    }

    private func startStreamingSession(for book: Book, provider: any PlaybackSessionProvider) async throws -> PlaybackSessionInfo {
        if let silo = provider as? SiloProvider {
            return try await silo.startOnDemandPlaybackSession(for: book)
        }
        return try await provider.startPlaybackSession(for: book)
    }

    private func clearPlaybackItemObservers() {
        if let playbackEndObserver {
            NotificationCenter.default.removeObserver(playbackEndObserver)
            self.playbackEndObserver = nil
        }
        if let playbackFailureObserver {
            NotificationCenter.default.removeObserver(playbackFailureObserver)
            self.playbackFailureObserver = nil
        }
        if let playbackStalledObserver {
            NotificationCenter.default.removeObserver(playbackStalledObserver)
            self.playbackStalledObserver = nil
        }
    }

    private func resetPlaybackRecovery() {
        playbackRecoveryTask?.cancel()
        playbackRecoveryTask = nil
        playbackRecoveryAttempts = 0
        playbackRecoveryBaseline = 0
    }

    private func schedulePlaybackRecovery(
        track: AudioTrackInfo,
        playerItem: AVPlayerItem,
        phase: String,
        delayNanoseconds: UInt64
    ) {
        guard playbackRecoveryTask == nil, isPlaying, currentBook != nil else { return }
        guard playbackRecoveryAttempts < maxPlaybackRecoveryAttempts else {
            failPlaybackRecovery(phase: phase, error: playerItem.error)
            return
        }

        let sessionId = currentSessionId
        let itemIdentifier = ObjectIdentifier(playerItem)
        let stalledAt = currentTime
        playbackRecoveryTask = Task { @MainActor [weak self] in
            do {
                try await Task.sleep(nanoseconds: delayNanoseconds)
            } catch {
                return
            }

            guard let self else { return }
            guard self.currentSessionId == sessionId,
                self.isPlaying,
                let activeItem = self.player?.currentItem,
                ObjectIdentifier(activeItem) == itemIdentifier,
                abs(self.currentTime - stalledAt) < 1.5
            else {
                self.playbackRecoveryTask = nil
                return
            }

            self.playbackRecoveryAttempts += 1
            self.playbackRecoveryBaseline = self.currentTime
            let attempt = self.playbackRecoveryAttempts
            guard let state = self.currentTracks.playbackState(at: self.currentTime) else {
                self.playbackRecoveryTask = nil
                self.failPlaybackRecovery(phase: phase, error: playerItem.error)
                return
            }

            AppLogger.player.warning(
                "Recovering \(phase) on track \(state.index), attempt \(attempt)/\(self.maxPlaybackRecoveryAttempts)"
            )

            do {
                try await self.loadAndPlayTrack(
                    state.track,
                    seekTime: state.localTime,
                    expectedSessionId: sessionId,
                    isRecovery: true
                )
                guard self.currentSessionId == sessionId else {
                    self.playbackRecoveryTask = nil
                    return
                }
                self.playbackRecoveryTask = nil
            } catch {
                if error is CancellationError { return }
                AppLogger.player.error("Playback recovery attempt \(attempt) failed: \(error.localizedDescription)")
                self.playbackRecoveryTask = nil
                if attempt >= self.maxPlaybackRecoveryAttempts {
                    self.failPlaybackRecovery(phase: phase, error: error)
                } else if let retryItem = self.player?.currentItem {
                    self.schedulePlaybackRecovery(
                        track: track,
                        playerItem: retryItem,
                        phase: phase,
                        delayNanoseconds: 1_000_000_000
                    )
                }
            }
        }
    }

    private func failPlaybackRecovery(phase: String, error: Error?) {
        playbackRecoveryTask?.cancel()
        playbackRecoveryTask = nil
        player?.pause()
        isPlaying = false
        stopSyncTimer()
        syncProgress(forceLocalWrite: true)
        let detail = error?.localizedDescription ?? phase
        playbackError = "Unable to continue \"\(currentBook?.title ?? "this book")\": \(detail)"
    }

    private func loadPlayableStatus(
        _ asset: AVURLAsset,
        expectedSessionId: String?,
        generation: Int
    ) async throws -> Bool {
        do {
            let playable = try await asset.load(.isPlayable)
            try validatePlaybackSession(expectedSessionId, expectedGeneration: generation)
            return playable
        } catch {
            try validatePlaybackSession(expectedSessionId, expectedGeneration: generation)
            throw error
        }
    }

    static func isLocalPlaybackProxy(_ url: URL, provider: (any PlaybackSessionProvider)?, book: Book?, assetID: String?) -> Bool {
        guard url.host == "127.0.0.1" || url.host == "localhost" || url.host == "::1" || url.host == "[::1]" else { return false }
        // A library on a loopback tunnel still needs authentication. Local playback proxies do not.
        guard let library = provider as? EnveLibraryProvider,
            let book, book.source == .enveLibrary, book.providerId == library.connection.id,
            let bookID = Int(book.id), let assetID, !assetID.isEmpty, !assetID.contains("/"),
            library.audiobookAssetURL(bookId: bookID, assetId: assetID) == url
        else { return true }
        return false
    }

    private func loadAndPlayTrack(
        _ requestedTrack: AudioTrackInfo,
        seekTime: TimeInterval = 0,
        expectedSessionId: String? = nil,
        isRecovery: Bool = false
    ) async throws {
        let expectedSessionId = expectedSessionId ?? currentSessionId
        let generation = playbackGeneration
        try validatePlaybackSession(expectedSessionId, expectedGeneration: generation)
        if !isRecovery {
            resetPlaybackRecovery()
        }

        let trackIndex: Int
        if let foundIndex = currentTracks.firstIndex(where: {
            $0.startOffset == requestedTrack.startOffset && $0.contentUrl == requestedTrack.contentUrl
        }) {
            trackIndex = foundIndex
        } else {
            debugLog(" [PlaybackManager] Track index fallback")
            trackIndex = currentTracks.firstIndex(where: { $0.index == requestedTrack.index }) ?? 0
        }

        let track: AudioTrackInfo
        if let silo = currentProvider as? SiloProvider, let book = currentBook, let expectedSessionId {
            let streamTrack = try await silo.streamTrack(
                requestedTrack, book: book, sessionId: expectedSessionId, localTime: seekTime, recovering: isRecovery
            )
            try validatePlaybackSession(expectedSessionId, expectedGeneration: generation)
            if currentTracks.indices.contains(trackIndex) { currentTracks[trackIndex] = streamTrack }
            track = streamTrack
        } else {
            track = requestedTrack
        }

        guard let url = URL(string: track.contentUrl) else {
            AppLogger.player.error("Invalid audio URL for track \(track.index)")
            throw PlaybackError.invalidURL
        }

        let isLocalProxy = Self.isLocalPlaybackProxy(url, provider: currentProvider, book: currentBook, assetID: track.id)
        let isPodcastDirect = currentBook?.isPodcastEpisode == true && currentProvider == nil

        if !url.isFileURL && !isLocalProxy && !isPodcastDirect && currentProvider == nil {
            throw PlaybackError.noProvider
        }

        debugLog(" [PlaybackManager] Loading track index: \(track.index)")
        debugLog(" [PlaybackManager] Track URL: \(url.redacted)")
        debugLog(" [PlaybackManager] Is local proxy: \(isLocalProxy)")

        let asset: AVURLAsset
        if url.isFileURL || isLocalProxy || isPodcastDirect {
            asset = AVURLAsset(url: url)
        } else {
            let headers = currentProvider?.getStreamingHeaders() ?? [:]
            AppLogger.player.info("Streaming headers: \(headers.keys.joined(separator: ", "))")
            let options = ["AVURLAssetHTTPHeaderFieldsKey": headers]
            asset = AVURLAsset(url: url, options: options)
        }

        var playableAsset = asset
        let isPlayable = try await loadPlayableStatus(asset, expectedSessionId: expectedSessionId, generation: generation)
        try validatePlaybackSession(expectedSessionId, expectedGeneration: generation)
        if !isPlayable {
            if url.isFileURL, let correctedURL = Self.correctFileExtensionIfNeeded(for: url) {
                AppLogger.player.debug(
                    "File format mismatch corrected: \(DiagnosticLogSanitizer.fileDescriptor(for: correctedURL))"
                )
                let retryAsset = AVURLAsset(url: correctedURL)
                let retryPlayable = try await loadPlayableStatus(retryAsset, expectedSessionId: expectedSessionId, generation: generation)
                try validatePlaybackSession(expectedSessionId, expectedGeneration: generation)
                if retryPlayable {
                    playableAsset = retryAsset
                    if let idx = currentTracks.firstIndex(where: { $0.contentUrl == track.contentUrl }) {
                        currentTracks[idx] = AudioTrackInfo(
                            id: currentTracks[idx].id,
                            index: currentTracks[idx].index,
                            startOffset: currentTracks[idx].startOffset,
                            duration: currentTracks[idx].duration,
                            contentUrl: correctedURL.absoluteString,
                            mimeType: Self.mimeType(forFileExtension: correctedURL.pathExtension),
                            title: currentTracks[idx].title
                        )
                    }
                } else {
                    Self.logLocalFileInfo(url)
                    throw PlaybackError.assetNotPlayable
                }
            } else {
                Self.logLocalFileInfo(url)
                throw PlaybackError.assetNotPlayable
            }
        }
        let playerItem = AVPlayerItem(asset: playableAsset)

        #if targetEnvironment(simulator)
        AppLogger.player.warning("Skipping audio tap on simulator")
        #else
        if let assetTrack = try? await playableAsset.loadTracks(withMediaType: AVMediaType.audio).first {
            try validatePlaybackSession(expectedSessionId, expectedGeneration: generation)
            let audioMix = AVMutableAudioMix()
            let parameters = AVMutableAudioMixInputParameters(track: assetTrack)
            if let tap = audioProcessor.createTap() {
                parameters.audioTapProcessor = tap
                AppLogger.player.info("Attached audio processing tap")
            }
            audioMix.inputParameters = [parameters]
            playerItem.audioMix = audioMix
        }
        #endif
        try validatePlaybackSession(expectedSessionId, expectedGeneration: generation)

        let replacedItem = activeItem
        let restoreTime = player?.currentTime() ?? .zero
        if let player = self.player {
            player.pause()
            player.replaceCurrentItem(with: playerItem)
        } else {
            let player = AVPlayer(playerItem: playerItem)
            self.player = player
        }

        guard let player = self.player else { return }
        activateNowPlayingSession(for: player)

        do {
            let startTime = Date()
            while playerItem.status != .readyToPlay && playerItem.status != .failed {
                if Date().timeIntervalSince(startTime) > AppConstants.Playback.mediaLoadTimeout {
                    throw PlaybackError.mediaLoadTimeout
                }
                try await Task.sleep(nanoseconds: 100_000_000)
                try validatePlaybackSession(expectedSessionId, expectedGeneration: generation)
            }

            if playerItem.status == .failed {
                if let itemError = playerItem.error {
                    logStreamingFailureContext(itemError, track: track, url: url, playerItem: playerItem, phase: "playerItemStatusFailed")
                }
                throw PlaybackError.playerItemFailed(underlying: playerItem.error)
            }

            AppLogger.player.info("Player item ready, duration: \(playerItem.duration.seconds)s")

            let itemDuration = playerItem.duration.seconds
            if itemDuration.isFinite && itemDuration > 0 && self.duration <= 0 {
                if let idx = currentTracks.firstIndex(where: { $0.contentUrl == track.contentUrl }),
                    currentTracks[idx].duration <= 0
                {
                    currentTracks[idx] = AudioTrackInfo(
                        id: currentTracks[idx].id,
                        index: currentTracks[idx].index,
                        startOffset: currentTracks[idx].startOffset,
                        duration: itemDuration,
                        contentUrl: currentTracks[idx].contentUrl,
                        mimeType: currentTracks[idx].mimeType,
                        title: currentTracks[idx].title
                    )
                }
                let totalDuration: TimeInterval
                if currentTracks.count <= 1 {
                    totalDuration = itemDuration
                } else {
                    let sum = currentTracks.reduce(TimeInterval(0)) { acc, t in
                        if t.contentUrl == track.contentUrl {
                            return acc + max(itemDuration, t.duration)
                        }
                        return acc + max(t.duration, 0)
                    }
                    totalDuration = sum > 0 ? sum : track.startOffset + itemDuration
                }
                AppLogger.player.info("Updating duration from player item: \(totalDuration)s (\(currentTracks.count) track(s))")
                self.duration = totalDuration
                if var updatedBook = self.currentBook, (updatedBook.duration ?? 0) <= 0 {
                    updatedBook.duration = totalDuration
                    self.currentBook = updatedBook
                    self.bookSession.currentBook = updatedBook
                    self.libraryCache.mutateBook(uniqueId: updatedBook.uniqueId) { $0.duration = totalDuration }
                }
            }
            if itemDuration.isFinite && itemDuration > 0 {
                let chapterDuration: TimeInterval
                if self.duration > 0 {
                    chapterDuration = self.duration
                } else if currentTracks.count > 1 {
                    let sum = currentTracks.totalDuration
                    chapterDuration = sum > 0 ? sum : track.startOffset + itemDuration
                } else {
                    chapterDuration = itemDuration
                }
                normalizeChaptersIfNeeded(totalDuration: chapterDuration)
            }

            if seekTime > 0 {
                let safeSeek = min(seekTime, playerItem.duration.seconds - 0.1)
                AppLogger.player.info("Seeking to local position: \(safeSeek)s")
                let seekCMTime = CMTime(seconds: safeSeek, preferredTimescale: 1000)
                await player.seek(to: seekCMTime)
                try validatePlaybackSession(expectedSessionId, expectedGeneration: generation)
            }
        } catch {
            // The replaced item's observers were never cleared, so putting it back restores it fully.
            if player.currentItem === playerItem, let replacedItem {
                player.replaceCurrentItem(with: replacedItem)
                await player.seek(to: restoreTime, toleranceBefore: .zero, toleranceAfter: .zero)
            }
            throw error
        }

        currentTrackIndex = trackIndex
        currentTrackStartOffset = track.startOffset
        activeItem = playerItem

        clearPlaybackItemObservers()
        playbackFailureObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemFailedToPlayToEndTime,
            object: playerItem,
            queue: .main
        ) { [weak self] notification in
            let error = notification.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? Error
            MainActor.assumeIsolated {
                guard self?.player?.currentItem === playerItem else { return }
                self?.runOperation { @MainActor [weak self] in
                    guard let self else { return }
                    if let error {
                        self.logStreamingFailureContext(
                            error,
                            track: track,
                            url: url,
                            playerItem: playerItem,
                            phase: "AVPlayerItemFailedToPlayToEndTime"
                        )
                    }
                    self.schedulePlaybackRecovery(
                        track: track,
                        playerItem: playerItem,
                        phase: "failed to play to end",
                        delayNanoseconds: 250_000_000
                    )
                }
            }
        }
        playbackStalledObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemPlaybackStalled,
            object: playerItem,
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                guard self?.player?.currentItem === playerItem else { return }
                self?.runOperation { @MainActor [weak self] in
                    guard let self else { return }
                    AppLogger.player.warning("Playback stalled on track \(track.index); monitoring for recovery")
                    self.schedulePlaybackRecovery(
                        track: track,
                        playerItem: playerItem,
                        phase: "playback stalled",
                        delayNanoseconds: 3_000_000_000
                    )
                }
            }
        }

        setupTimeObserver(for: player)

        if let playbackEndObserver {
            NotificationCenter.default.removeObserver(playbackEndObserver)
        }
        let endSessionId = currentSessionId
        playbackEndObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime,
            object: playerItem,
            queue: .main
        ) { [weak self] notification in
            guard let object = notification.object as AnyObject? else { return }
            let endedItem = ObjectIdentifier(object)
            MainActor.assumeIsolated {
                self?.runOperation { @MainActor [weak self] in
                    guard let self,
                        self.currentSessionId == endSessionId,
                        let currentItem = self.player?.currentItem,
                        ObjectIdentifier(currentItem) == endedItem
                    else { return }
                    self.advanceAfterPlaybackFinished(expectedSessionId: endSessionId)
                }
            }
        }

        if isPlaying && !isStartPending {
            player.play()
            player.rate = playbackSpeed
        }
    }

    private func validatePlaybackSession(_ expectedSessionId: String?, expectedGeneration: Int) throws {
        guard !isRetired, expectedGeneration == playbackGeneration else { throw CancellationError() }
        if let expectedSessionId, currentSessionId != expectedSessionId {
            throw CancellationError()
        }
        try Task.checkCancellation()
    }

    private func advanceAfterPlaybackFinished(expectedSessionId: String?) {
        guard currentSessionId == expectedSessionId else { return }
        debugLog(" [PlaybackManager] Finished playing track \(currentTrackIndex)")

        guard currentTrackIndex + 1 < currentTracks.count else {
            debugLog(" [PlaybackManager] Finished all tracks in book")
            let completedBook = currentBook
            if duration > 0 {
                currentTime = duration
            }
            isPlaying = false
            stopSyncTimer()
            syncProgress(forceLocalWrite: true)
            if let completedBook {
                playbackCompletionSubject.send(completedBook)
            }
            return
        }

        let nextIndex = currentTrackIndex + 1
        let nextTrack = currentTracks[nextIndex]
        debugLog("[PlaybackManager] Advancing to track \(nextIndex)")
        switchTrack(to: nextTrack, index: nextIndex, localTime: 0, globalTime: nextTrack.startOffset)
    }

    private var committedPosition: TimeInterval {
        guard let player, let activeItem, player.currentItem === activeItem else { return currentTime }
        let local = player.currentTime().seconds
        return local.isFinite && local >= 0 ? local + currentTrackStartOffset : currentTime
    }

    private func publishPosition(_ time: TimeInterval) {
        currentTime = time
        if var book = bookSession.currentBook {
            book.currentTime = time
            bookSession.currentBook = book
        }
    }

    private func switchTrack(to track: AudioTrackInfo, index: Int, localTime: TimeInterval, globalTime: TimeInterval) {
        let origin = pendingTrackSwitch?.origin ?? committedPosition
        pendingTrackSwitch?.task?.cancel()
        player?.pause()
        isSeeking = true
        publishPosition(globalTime)
        let id = UUID()
        let sessionId = currentSessionId
        let generation = playbackGeneration
        let task = makeOperation { [self] in
            do {
                try await loadTrackReopeningSessionOnce(
                    track, localTime: localTime, globalTime: globalTime,
                    origin: origin, sessionId: sessionId, generation: generation
                )
                guard pendingTrackSwitch?.id == id else { return }
                pendingTrackSwitch = nil
                isSeeking = false
                currentTime = globalTime
                updateNowPlayingInfo()
                syncProgress(forceLocalWrite: true)
            } catch {
                guard pendingTrackSwitch?.id == id else { return }
                pendingTrackSwitch = nil
                isSeeking = false
                publishPosition(origin)
                if error is CancellationError { return }
                AppLogger.player.error("Failed to switch to track \(track.index): \(error.localizedDescription)")
                failPlaybackRecovery(phase: "track switch", error: error)
            }
        }
        pendingTrackSwitch = PendingTrackSwitch(id: id, origin: origin, trackIndex: index, localTime: localTime, task: task)
    }

    private func loadTrackReopeningSessionOnce(
        _ track: AudioTrackInfo,
        localTime: TimeInterval,
        globalTime: TimeInterval,
        origin: TimeInterval,
        sessionId: String?,
        generation: Int
    ) async throws {
        do {
            try await loadAndPlayTrack(track, seekTime: localTime, expectedSessionId: sessionId)
        } catch {
            try validatePlaybackSession(sessionId, expectedGeneration: generation)
            guard !(error is CancellationError),
                let sessionId,
                let url = URL(string: track.contentUrl), !url.isFileURL,
                let provider = currentProvider, let book = currentBook,
                !Self.isLocalPlaybackProxy(url, provider: provider, book: book, assetID: track.id)
            else { throw error }
            AppLogger.player.warning("Track \(track.index) failed to load; reopening the playback session once")
            // Await the close: a late stop for the old session can tear down the replacement's server-side state.
            await provider.reportPlayback(.stopped, book: book, sessionId: sessionId, position: origin)
            if currentSessionId == sessionId { currentSessionId = nil }
            try validatePlaybackSession(nil, expectedGeneration: generation)
            let session = try await startStreamingSession(for: book, provider: provider)
            let tracks = normalizedTracks(session.audioTracks)
            guard (try? validatePlaybackSession(nil, expectedGeneration: generation)) != nil,
                tracks.map(\.startOffset) == currentTracks.map(\.startOffset),
                let state = tracks.playbackState(at: globalTime)
            else {
                let staleSessionId = session.sessionId
                Task { await provider.reportPlayback(.stopped, book: book, sessionId: staleSessionId, position: origin) }
                try validatePlaybackSession(nil, expectedGeneration: generation)
                throw error
            }
            currentSessionId = session.sessionId
            currentTracks = tracks
            try await loadAndPlayTrack(state.track, seekTime: state.localTime, expectedSessionId: session.sessionId)
            if isPlaying {
                reportPlayback(.started)
                reportedPlaybackSessionId = session.sessionId
            }
        }
    }

    private func abandonTrackSwitch() {
        guard let pending = pendingTrackSwitch else { return }
        pendingTrackSwitch = nil
        pending.task?.cancel()
        if let player, let activeItem, player.currentItem !== activeItem {
            player.replaceCurrentItem(with: activeItem)
            let local = CMTime(seconds: max(0, pending.origin - currentTrackStartOffset), preferredTimescale: 1000)
            player.seek(to: local, toleranceBefore: .zero, toleranceAfter: .zero)
        }
        isSeeking = false
        publishPosition(pending.origin)
    }

    private func setupTimeObserver(for player: AVPlayer) {
        if let old = timeObserver {
            player.removeTimeObserver(old)
            timeObserver = nil
        }
        let interval = CMTime(seconds: 1.0, preferredTimescale: CMTimeScale(NSEC_PER_SEC))
        timeObserver = player.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self, weak player] time in
            MainActor.assumeIsolated {
                guard let self, let player, !self.isSeeking,
                    let activeItem = self.activeItem, player.currentItem === activeItem
                else { return }
                let oldTime = self.currentTime
                let localTime = CMTimeGetSeconds(time)
                let newTime = localTime + self.currentTrackStartOffset
                let now = Date()
                if self.playbackRecoveryAttempts > 0,
                    newTime >= self.playbackRecoveryBaseline + 5
                {
                    self.playbackRecoveryAttempts = 0
                    self.playbackRecoveryBaseline = newTime
                }
                if self.isAppActive {
                    self.currentTime = newTime
                } else if now.timeIntervalSince(self.lastBackgroundTimePublishAt) >= self.backgroundTimePublishInterval {
                    self.currentTime = newTime
                    self.lastBackgroundTimePublishAt = now
                }

                if !self.suspendNonEssentialBackgroundWork,
                    let book = self.currentBook,
                    now.timeIntervalSince(self.lastStatsTickAt) >= self.currentStatsTickInterval
                {
                    self.lastStatsTickAt = now
                    self.runOperation { [self] in
                        await self.profileSession.listeningStats.recordTick(
                            bookId: book.stableId,
                            position: newTime,
                            playbackRate: Double(self.playbackSpeed),
                            isPlaying: self.isPlaying
                        )
                    }
                }

                if self.duration <= 0,
                    let item = player.currentItem
                {
                    let itemDur = item.duration.seconds
                    if itemDur.isFinite && itemDur > 0 {
                        let total: TimeInterval
                        if self.currentTracks.count <= 1 {
                            total = itemDur
                        } else {
                            let sum = self.currentTracks.totalDuration
                            total = sum > 0 ? sum : self.currentTrackStartOffset + itemDur
                        }
                        AppLogger.player.info("Late duration update from player: \(total)s (\(self.currentTracks.count) track(s))")
                        self.duration = total
                        if var updatedBook = self.currentBook, (updatedBook.duration ?? 0) <= 0 {
                            updatedBook.duration = total
                            self.currentBook = updatedBook
                            self.bookSession.currentBook = updatedBook
                            self.libraryCache.mutateBook(uniqueId: updatedBook.uniqueId) { $0.duration = total }
                        }
                        self.normalizeChaptersIfNeeded(totalDuration: total)
                    }
                }

                // ABS counts wall-clock listening, so undo the playback speed; larger jumps are seeks.
                let speed = Double(max(self.playbackSpeed, 0.1))
                let advanced = newTime - oldTime
                if self.isPlaying && advanced > 0 && advanced < 2.0 * speed + 1 {
                    self.timeListenedSinceLastSync += advanced / speed
                }
            }
        }
    }

    func play() {
        guard !isRetired, !isRefreshingResumeProgress else { return }
        AppLogger.player.info("play() called")
        guard let player, activeItem?.status == .readyToPlay, playbackError == nil,
            currentProvider == nil || currentSessionId != nil
        else {
            isPlaying = false
            guard !isLoading, let book = currentBook else { return }
            if let provider = currentProvider {
                let resumeTime = committedPosition
                stop()
                playBook(book, provider: provider, startPosition: resumeTime)
            } else if currentTracks.count == 1,
                let url = URL(string: currentTracks[0].contentUrl)
            {
                stop()
                playDirectURL(book, url: url)
            }
            return
        }

        if needsResumeProgressRefresh, !isPlaying,
            let book = currentBook, book.mediaType == .audiobook,
            let provider = currentProvider,
            provider.capabilities.contains(.audiobookProgressRefreshOnResume),
            profileSession.serverSyncEnabled,
            !profileSession.localStorage.isAudiobookDownloaded(book)
        {
            needsResumeProgressRefresh = false
            isRefreshingResumeProgress = true
            refreshCurrentTimeFromPlayer()
            let position = currentTime
            let updatedAt = profileSession.bookProgress.loadProgress(for: book)
                .map { Date(timeIntervalSince1970: $0.lastUpdated) } ?? book.lastUpdate
            let generation = playbackGeneration
            let sessionId = currentSessionId
            startPlaybackPreparation(for: book) { [self] in
                let resolved = await resolveProviderOpenResumeTime(
                    for: book, provider: provider, initialResumeTime: position, localUpdate: updatedAt
                )
                try validatePlaybackSession(sessionId, expectedGeneration: generation)
                if abs(resolved - position) > 0.25 {
                    rewindPause = nil
                    seekInCurrentSession(to: resolved)
                }
            }
            return
        }
        needsResumeProgressRefresh = false

        if duration > 0, currentTime >= duration {
            seek(to: 0)
        } else if let pause = rewindPause {
            rewindPause = nil
            let seconds = profileSession.preferences.loadPreferences().rewindSeconds(
                after: Date().timeIntervalSince(pause.date), interrupted: pause.interrupted
            )
            if seconds > 0 { seekInCurrentSession(to: max(0, currentTime - seconds)) }
        }

        announcePlaybackOwnership()
        activateNowPlayingSession(for: player)
        isStartPending = true
        isPlaying = true
        let sessionId = currentSessionId
        setupAudioSession { [weak self] in
            guard let self, self.currentSessionId == sessionId else { return }
            self.beginPlayback()
        }
    }

    private func beginPlayback() {
        guard let player else { return }
        isStartPending = false
        AppLogger.player.info("Setting player rate to \(playbackSpeed)x")
        if pendingTrackSwitch == nil { player.rate = playbackSpeed }
        isPlaying = true
        AppLogger.player.info("Now playing at \(playbackSpeed)x speed")

        startSyncTimer()
        updateNowPlayingInfo()
        lastStatsTickAt = .distantPast
        reportPlayback(reportedPlaybackSessionId != nil && reportedPlaybackSessionId == currentSessionId ? .resumed : .started)
        reportedPlaybackSessionId = currentSessionId

        if let book = currentBook {
            runOperation { [self] in
                await profileSession.listeningStats.startSession(
                    bookId: book.stableId,
                    position: currentTime,
                    playbackRate: Double(playbackSpeed),
                    duration: duration
                )
            }
        }
    }

    func pause() {
        pause(userInitiated: true)
    }

    private func pause(userInitiated: Bool, interrupted: Bool = false) {
        if isPlaying, !isOverlayPlaybackActive, currentBook?.mediaType == .audiobook {
            rewindPause = (.now, interrupted)
        }
        if userInitiated, isPlaying { recordPositionMark(.pause) }
        AppLogger.player.info("pause() called")
        let wasRefreshingResumeProgress = isRefreshingResumeProgress
        isRefreshingResumeProgress = false
        needsResumeProgressRefresh = true
        refreshCurrentTimeFromPlayer()
        abandonTrackSwitch()
        playbackGeneration &+= 1
        audioSessionGeneration &+= 1
        startupTask?.cancel()
        startupTask = nil
        isLoading = false
        isStartPending = false
        player?.pause()
        isPlaying = false
        stopSyncTimer()
        lastStatsTickAt = .distantPast
        if !wasRefreshingResumeProgress { reportPlayback(.paused) }
        AppLogger.player.info("Paused")

        guard userInitiated, !wasRefreshingResumeProgress else { return }
        let pausedOverlayPlayback = isOverlayPlaybackActive
        let pausedBook = currentBook
        let pausedTime = currentTime
        let pausedDuration = duration
        if !pausedOverlayPlayback, let pausedBook {
            profileSession.bookProgress.saveProgress(for: pausedBook, progress: pausedTime, duration: pausedDuration)
        }
        syncProgress(forceLocalWrite: true, includeLocalState: pausedOverlayPlayback, position: pausedTime)

        runOperation { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 450_000_000)
            guard let self,
                !self.isPlaying,
                self.currentBook?.uniqueId == pausedBook?.uniqueId
            else { return }
            if !pausedOverlayPlayback {
                self.updateLocalState(to: pausedTime, force: true)
            }
            self.persistRecentPlaybackSnapshot()

            if let book = pausedBook {
                await profileSession.listeningStats.endSession(
                    bookId: book.stableId,
                    finalPosition: pausedTime,
                    duration: pausedDuration, uploadToServer: !self.isRetired
                )
            }
        }
    }

    func fadeOutAndPause(duration: TimeInterval = 3.0, steps: Int = 20) async {
        guard let player else {
            pause()
            return
        }

        let safeSteps = max(1, steps)
        let stepDelay = duration / Double(safeSteps)
        let originalVolume = player.volume

        for step in stride(from: safeSteps, through: 1, by: -1) {
            let volume = originalVolume * Float(step) / Float(safeSteps)
            player.volume = volume
            try? await Task.sleep(nanoseconds: UInt64(stepDelay * 1_000_000_000))
        }

        pause()
        player.volume = originalVolume
    }

    func outputVolume() -> Float {
        player?.volume ?? 1.0
    }

    func setOutputVolume(_ volume: Float) {
        player?.volume = max(0, min(1, volume))
    }

    func resume() {
        AppLogger.player.info("resume() called")
        play()
    }

    func stop(invalidatePendingOverlayPreparation: Bool = true) {
        rewindPause = nil
        shouldResumeAfterInterruption = false
        AppLogger.player.info("stop() called")
        let wasRefreshingResumeProgress = isRefreshingResumeProgress
        isRefreshingResumeProgress = false
        needsResumeProgressRefresh = false
        abandonTrackSwitch()
        if showedDownloadedProgressConflict {
            syncConflict = nil
            presentedAudioBaseline = nil
            showedDownloadedProgressConflict = false
        }
        let wasOverlayPlayback = isOverlayPlaybackActive
        let stoppedBook = currentBook
        let finalPosition = currentTime
        let finalDuration = duration
        #if os(iOS)
        if invalidatePendingOverlayPreparation {
            profileSession.playback.mediaOverlay.cancelPendingPlay()
            profileSession.playback.readAloud.cancel()
        }
        #endif

        playbackGeneration &+= 1
        startupTask?.cancel()
        startupTask = nil
        isStartPending = false
        audioSessionGeneration &+= 1
        player?.pause()
        isPlaying = false

        if let observer = timeObserver, let currentPlayer = player {
            AppLogger.player.info("Removing time observer")
            currentPlayer.removeTimeObserver(observer)
            timeObserver = nil
        }

        clearPlaybackItemObservers()
        resetPlaybackRecovery()
        clearNowPlayingSession()
        player = nil
        activeItem = nil

        stopSyncTimer()
        lastStatsTickAt = .distantPast
        if !wasRefreshingResumeProgress { syncProgress(forceLocalWrite: true, closingSession: true) }
        reportedPlaybackSessionId = nil
        if var b = self.bookSession.currentBook,
            b.uniqueId == stoppedBook?.uniqueId
        {
            b.currentTime = finalPosition
            self.bookSession.currentBook = b
        }
        persistRecentPlaybackSnapshot()

        let bookForStats = stoppedBook
        runOperation { [self] in
            if let book = bookForStats {
                await profileSession.listeningStats.endSession(
                    bookId: book.stableId,
                    finalPosition: finalPosition,
                    duration: finalDuration, uploadToServer: !self.isRetired
                )
            }
        }

        currentBook = nil
        currentProvider = nil
        currentSessionId = nil
        currentTime = 0
        timeListenedSinceLastSync = 0
        currentTracks = []
        currentTrackIndex = 0
        currentTrackStartOffset = 0
        isLoading = false
        updateNowPlayingInfo()
        #if os(iOS)
        if wasOverlayPlayback {
            profileSession.playback.mediaOverlay.clearActiveResult()
        }
        #endif
    }

    func stopOverlaySession(ifMatching sessionId: String) {
        guard currentSessionId == sessionId, isOverlayPlaybackActive else { return }
        stop(invalidatePendingOverlayPreparation: false)
    }

    private func activateNowPlayingSession(for player: AVPlayer) {
        #if os(iOS)
        if #available(iOS 16.0, *) {
            if nowPlayingSession?.players.contains(where: { $0 === player }) != true {
                let session = MPNowPlayingSession(players: [player])
                session.automaticallyPublishesNowPlayingInfo = false
                nowPlayingSession = session
            }
            if let session = nowPlayingSession {
                NowPlayingCoordinator.shared.setNowPlayingSession(session, for: self)
                session.becomeActiveIfPossible { _ in }
            }
        }
        #endif
    }

    private func clearNowPlayingSession() {
        #if os(iOS)
        if #available(iOS 16.0, *) {
            NowPlayingCoordinator.shared.clearNowPlayingSession(if: self)
            nowPlayingSession = nil
        }
        #endif
    }

    func seek(to time: TimeInterval) {
        // Background seeks come from sync; lock-screen scrubs are marked in `remoteSeek`.
        if UIApplication.shared.applicationState != .background { recordPositionMark(.seek, before: time) }
        cancelResumeProgressRefresh()
        seekInCurrentSession(to: time)
    }

    private func recordPositionMark(_ reason: PositionHistoryReason, before target: TimeInterval? = nil) {
        guard let book = currentBook, !isOverlayPlaybackActive, player != nil, !isLoading, !isRefreshingResumeProgress
        else { return }
        let origin = livePosition ?? currentTime
        let key = PositionHistoryKey(book: book)
        guard let target else {
            positionHistory.recordPause(at: origin, key: key)
            return
        }
        guard abs(target - origin) >= PositionHistoryStore.minimumSeparation else { return }
        positionHistory.recordJump(from: origin, reason: reason, key: key)
    }

    private func cancelResumeProgressRefresh() {
        rewindPause = nil
        needsResumeProgressRefresh = false
        guard isRefreshingResumeProgress else { return }
        isRefreshingResumeProgress = false
        playbackGeneration &+= 1
        startupTask?.cancel()
        startupTask = nil
        isLoading = false
    }

    private func seekInCurrentSession(to time: TimeInterval) {
        if let state = currentTracks.playbackState(at: time),
            state.index != currentTrackIndex || pendingTrackSwitch != nil
        {
            AppLogger.player.info("Seeking to global \(time)s requires track switch to index \(state.index)")
            switchTrack(to: state.track, index: state.index, localTime: state.localTime, globalTime: time)
            return
        }

        isSeeking = true
        currentTime = time

        if var b = self.bookSession.currentBook {
            b.currentTime = time
            self.bookSession.currentBook = b
        }

        let optimisticLocalTime = time - currentTrackStartOffset

        AppLogger.player.info("Seeking to global: \(time)s, local: \(optimisticLocalTime)s")

        guard let state = currentTracks.playbackState(at: time) else {
            AppLogger.player.info("Could not find track for seek time \(time)")
            isSeeking = false
            return
        }

        let localSeekTime = state.localTime
        let cmTime = CMTime(seconds: localSeekTime, preferredTimescale: CMTimeScale(NSEC_PER_SEC))

        player?.seek(to: cmTime, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] finished in
            DispatchQueue.main.async {
                guard let self = self else { return }

                self.isSeeking = false

                if finished {
                    let actualLocalTime = self.player?.currentTime().seconds ?? 0
                    let actualGlobalTime = actualLocalTime + self.currentTrackStartOffset
                    AppLogger.player.info("Seek completed to local: \(actualLocalTime)s, global: \(actualGlobalTime)s")
                    self.currentTime = actualGlobalTime

                    self.updateNowPlayingInfo()
                } else {
                    AppLogger.player.info("Seek did not complete")
                }
            }
        }

        syncProgress(forceLocalWrite: true)
    }

    private var hasReliableTrackTimeline: Bool {
        guard currentTracks.count > 1 else { return true }
        guard currentTracks.allSatisfy({ $0.duration > 0 }) else { return false }
        return zip(currentTracks, currentTracks.dropFirst()).allSatisfy { previous, next in
            next.startOffset > previous.startOffset
        }
    }

    private func seekRelativelyInQueue(by delta: TimeInterval) {
        cancelResumeProgressRefresh()
        guard !currentTracks.isEmpty else { return }

        var durations = currentTracks.map(\.duration)
        let index: Int
        let localPosition: TimeInterval
        if let pending = pendingTrackSwitch {
            index = pending.trackIndex
            localPosition = pending.localTime
        } else {
            index = min(max(currentTrackIndex, 0), currentTracks.count - 1)
            localPosition =
                player?.currentTime().seconds.isFinite == true
                ? max(0, player?.currentTime().seconds ?? 0)
                : max(0, currentTime - currentTrackStartOffset)
            if let itemDuration = player?.currentItem?.duration.seconds,
                itemDuration.isFinite,
                itemDuration > 0
            {
                durations[index] = itemDuration
            }
        }

        let target = resolveRelativeTrackSeek(
            durations: durations,
            currentIndex: index,
            currentPosition: localPosition,
            delta: delta
        )
        let targetTrack = currentTracks[target.index]
        let targetGlobalTime = targetTrack.startOffset + target.position

        if target.index != currentTrackIndex || pendingTrackSwitch != nil {
            switchTrack(to: targetTrack, index: target.index, localTime: target.position, globalTime: targetGlobalTime)
            return
        }

        isSeeking = true
        publishPosition(targetGlobalTime)

        let seekTime = CMTime(seconds: target.position, preferredTimescale: CMTimeScale(NSEC_PER_SEC))
        player?.seek(to: seekTime, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] finished in
            DispatchQueue.main.async {
                guard let self else { return }
                self.isSeeking = false
                if finished {
                    let actualLocalTime = self.player?.currentTime().seconds ?? target.position
                    self.currentTime = self.currentTrackStartOffset + actualLocalTime
                    self.updateNowPlayingInfo()
                }
            }
        }
        syncProgress(forceLocalWrite: true)
    }

    func presentDownloadedProgressConflict(stableId: String, serverPosition: TimeInterval) {
        guard let book = currentBook, book.stableId == stableId, !showedDownloadedProgressConflict,
            profileSession.pendingSync.entries[stableId]?.downloadedBaseline != nil
        else { return }
        presentedAudioBaseline = profileSession.pendingSync.conflictingAudio[stableId]
        showedDownloadedProgressConflict = true
        syncConflict = (local: currentTime, server: serverPosition, bookId: book.id)
    }

    func resolveConflict(useServer: Bool) {
        guard let conflict = syncConflict, let book = currentBook, let provider = currentProvider else {
            syncConflict = nil
            return
        }

        let grimmoryStamp = pendingGrimmoryServerStamp
        let isDownloadedConflict = showedDownloadedProgressConflict
        let targetTime = useServer ? conflict.server : (isDownloadedConflict ? currentTime : conflict.local)
        if isDownloadedConflict {
            let pending = profileSession.pendingSync
            let server = presentedAudioBaseline
            presentedAudioBaseline = nil
            pending.resolveDownloadedProgress(stableId: book.stableId)
            if let server {
                pending.confirmedAudio[book.stableId] = server
                profileSession.sync.enqueuePendingSync(
                    book: book, position: targetTime, duration: book.duration ?? 0,
                    serverItemId: book.partKey ?? book.id, isFinished: useServer ? server.isFinished : book.isFinished,
                    downloadedBaseline: server
                )
            }
            showedDownloadedProgressConflict = false
        }
        syncConflict = nil

        if let grimmoryStamp {
            profileSession.bookProgress.saveServerStamp(for: book, grimmoryStamp)
            if !useServer {
                runOperation { [self] in
                    await profileSession.sync.pushProgress(
                        book: book,
                        forceImmediate: true,
                        domain: .audiobook
                    )
                }
            }
        }

        duration = book.duration ?? 0
        if isDownloadedConflict {
            applyOpenResumeTime(targetTime, for: book, updatedAt: nil, persist: true)
            if targetTime == 0 {
                profileSession.bookProgress.saveProgress(for: book, progress: 0, duration: duration)
            }
        } else {
            currentTime = targetTime
        }

        isLoading = true

        startPlaybackPreparation(for: book) { [self] in
            try await setupPlayer(for: book, provider: provider, resumeTime: targetTime)
        }
    }

    func makeLocalTracks(for book: Book) -> [AudioTrackInfo]? {
        guard let files = profileSession.localStorage.localAudiobookFilesIfExists(for: book), !files.isEmpty else { return nil }
        return Self.downloadedTracks(for: book, files: files)
    }

    /// The on-device track layout playback would use for this book: the timeline passage mappings are expressed in.
    func localPlaybackLayout(for book: Book) -> [AudioTrackInfo]? {
        if let tracks = makeLocalTracks(for: book), !tracks.isEmpty { return tracks }
        if let tracks = buildLocalTrackInfos(from: book) { return normalizedTracks(tracks) }
        guard let filePath = book.filePath else { return nil }
        let url = Self.resolveLocalPath(filePath)
        guard FileManager.default.fileExists(atPath: url.path) else { return nil }
        return [AudioTrackInfo(index: 0, startOffset: 0, duration: book.duration ?? 0, contentUrl: url.absoluteString, mimeType: Self.mimeType(forFileExtension: url.pathExtension))]
    }

    func readAlongPlaybackLayout(for book: Book) -> (tracks: [AudioTrackInfo], headers: [String: String], streamSession: String?)? {
        if let local = localPlaybackLayout(for: book) { return (local, [:], nil) }
        guard !isRetired, currentBook?.stableId == book.stableId, let currentSessionId,
            !currentTracks.isEmpty, currentTracks.allSatisfy({ $0.duration.isFinite && $0.duration > 0 && $0.startOffset.isFinite }), hasReliableTrackTimeline
        else { return nil }
        return (currentTracks, currentProvider?.getStreamingHeaders() ?? [:], "\(currentSessionId):\(playbackGeneration)")
    }

    func skipForward(seconds: TimeInterval? = nil) {
        let interval = seconds ?? skipForwardInterval
        recordPositionMark(.skip, before: currentTime + interval)
        if hasReliableTrackTimeline {
            seek(to: currentTime + interval)
        } else {
            seekRelativelyInQueue(by: interval)
        }
    }

    func skipBackward(seconds: TimeInterval? = nil) {
        let interval = seconds ?? skipBackwardInterval
        recordPositionMark(.skip, before: max(0, currentTime - interval))
        if hasReliableTrackTimeline {
            seek(to: max(0, currentTime - interval))
        } else {
            seekRelativelyInQueue(by: -interval)
        }
    }

    func setPlaybackSpeed(_ speed: Float) {
        let clamped = clampedPlaybackSpeed(speed)
        playbackSpeed = clamped

        if let book = currentBook, !book.isPodcastEpisode {
            profileSession.playbackSpeed.remember(Double(clamped), forStableId: book.stableId)
        }
    }

    #if DEBUG

    func debugApplyPerBookSpeed(for book: Book) {
        currentBook = book
        switchSpeedForCurrentBook()
    }
    #endif

    private func statusDescription(_ status: AVPlayerItem.Status) -> String {
        switch status {
        case .unknown: return "Unknown"
        case .readyToPlay: return "Ready to Play"
        case .failed: return "Failed"
        @unknown default: return "Unknown (\(status.rawValue))"
        }
    }

    private func startSyncTimer() {
        syncTimer?.invalidate()
        let interval = currentProgressSyncInterval
        syncTimer = Timer.scheduledTimer(withTimeInterval: interval, repeats: true) { [weak self] _ in
            Task { @MainActor in
                self?.syncProgress()
            }
        }
        syncTimer?.tolerance = min(5.0, interval * 0.25)
    }

    // Lets media servers show what's playing and record it in their own history.
    private func reportPlayback(_ event: ServerPlaybackEvent) {
        guard !isRetired, let book = currentBook, let sessionId = currentSessionId, let provider = currentProvider,
            profileSession.serverSyncEnabled, profileSession.progress.syncProgressToServer,
            profileSession.pendingSync.entries[book.stableId]?.downloadedBaseline == nil
        else { return }
        let position = currentTime
        runOperation { [self] in
            guard profileSession.serverSyncEnabled,
                profileSession.pendingSync.entries[book.stableId]?.downloadedBaseline == nil
            else { return }
            await provider.reportPlayback(event, book: book, sessionId: sessionId, position: position)
        }
    }

    private func stopSyncTimer() {
        syncTimer?.invalidate()
        syncTimer = nil
    }

    private func syncProgress(forceLocalWrite: Bool = false, includeLocalState: Bool = true, closingSession: Bool = false, position: TimeInterval? = nil) {
        guard let book = currentBook, pendingTrackSwitch == nil else { return }
        let provider = currentProvider
        if position == nil { refreshCurrentTimeFromPlayer() }
        let time = position ?? currentTime
        let finished = isFinishedLocal()
        let sessionId = currentSessionId

        if includeLocalState {
            updateLocalState(to: time, force: forceLocalWrite)
        }

        guard currentProvider is any AudiobookProgressPushing else {
            debugLog(" [PlaybackManager] No remote provider; saved local progress only")
            return
        }

        guard !isRetired, profileSession.serverSyncEnabled, profileSession.progress.syncProgressToServer else {
            if closingSession, let silo = provider as? SiloProvider, let sessionId {
                Task { await silo.reportPlayback(.stopped, book: book, sessionId: sessionId, position: time) }
            }
            debugLog(" [PlaybackManager] Server sync disabled (syncProgressToServer=false)")
            return
        }

        let listenedTime = timeListenedSinceLastSync
        let resolution = profileSession.pendingSync.downloadedProgressResolution(for: book.stableId)
        runOperation { [self] in
            guard profileSession.pendingSync.downloadedProgressResolution(for: book.stableId) == resolution else { return }
            await profileSession.sync.pushAudiobookProgress(
                book: book,
                position: time,
                sessionId: sessionId,
                isFinished: finished,
                timeListened: listenedTime,
                forceImmediate: true
            )
            if currentBook?.stableId == book.stableId, currentSessionId == sessionId,
                profileSession.pendingSync.entries[book.stableId]?.downloadedBaseline == nil
            {
                timeListenedSinceLastSync = max(0, timeListenedSinceLastSync - listenedTime)
            }
            if profileSession.serverSyncEnabled, closingSession, let sessionId, let provider,
                profileSession.pendingSync.entries[book.stableId]?.downloadedBaseline == nil,
                profileSession.pendingSync.downloadedProgressResolution(for: book.stableId) == resolution
            {
                await provider.reportPlayback(.stopped, book: book, sessionId: sessionId, position: time)
            }
            if book.source == .storyteller {
                profileSession.bookProgress.saveServerStamp(for: book, Date())
            }
        }
    }

    private func updateLocalState(to time: TimeInterval, force: Bool = false) {
        guard let book = currentBook else { return }
        let finished = isFinishedLocal()
        let persistedDuration = duration > 0 ? duration : (book.duration ?? 0)

        if time < 1 && !force {
            if let existing = profileSession.bookProgress.loadProgress(for: book),
                existing.progress > 5
            {
                return
            }
        }

        let now = Date()
        if !force {
            let delta = abs(time - lastLocalPersistedTime)
            let elapsed = now.timeIntervalSince(lastLocalPersistedAt)
            let finishedChanged = (lastLocalPersistedFinished == nil) || (lastLocalPersistedFinished != finished)
            guard delta >= localProgressMinDelta || elapsed >= localProgressMinInterval || finishedChanged else {
                return
            }
        }

        #if os(iOS)
        if isOverlayPlaybackActive {
            profileSession.playback.mediaOverlay.syncEbookPositionFromAudio(
                audioTime: time,
                book: book,
                authoritative: force
            )
            lastLocalPersistedTime = time
            lastLocalPersistedAt = now
            lastLocalPersistedFinished = finished
            return
        }
        #endif

        let progress = UserMediaProgress(
            id: UUID().uuidString,
            libraryItemId: book.isPodcastEpisode ? (book.podcastLibraryItemId ?? book.id) : book.id,
            providerId: book.providerId,
            episodeId: book.episodeId,
            currentTime: time,
            progress: persistedDuration > 0 ? time / persistedDuration : 0,
            isFinished: finished,
            duration: persistedDuration,
            lastUpdate: now,
            ebookProgress: nil
        )

        profileSession.progress.update(progress)
        profileSession.bookProgress.saveProgress(
            for: book,
            progress: time,
            duration: persistedDuration,
            at: now
        )
        lastLocalPersistedTime = time
        lastLocalPersistedAt = now
        lastLocalPersistedFinished = finished

        guard !isRetired else { return }
        runOperation { [self] in
            await profileSession.playback.linkedProgress.recordAudiobookProgress(
                book: book,
                currentTime: time,
                isFinished: finished,
                observedAt: now,
                authoritative: force
            )
        }

        let fanBook = book
        let fanFraction = persistedDuration > 0 ? time / persistedDuration : 0
        runOperation { [self] in await profileSession.playback.workProgress.fanOut(from: fanBook, fraction: fanFraction, isFinished: finished, force: force) }
    }

    private func refreshCurrentTimeFromPlayer() {
        guard !isSeeking, let player, let activeItem, player.currentItem === activeItem else { return }
        let localTime = player.currentTime().seconds
        guard localTime.isFinite, localTime >= 0 else { return }
        let globalTime = max(0, localTime + currentTrackStartOffset)
        guard abs(globalTime - currentTime) > 0.25 else { return }
        currentTime = globalTime
        if var book = currentBook {
            book.currentTime = globalTime
            currentBook = book
            self.bookSession.currentBook = book
        }
    }

    private func isFinishedLocal() -> Bool {
        guard duration > 0 else { return false }
        return currentTime >= (duration - 5)
    }

}

extension PlaybackManager: RemoteCommandTarget {
    func remotePlay() { play() }
    func remotePause() { pause() }
    func remoteToggle() { isPlaying ? pause() : play() }
    func remoteNext() { skipForward() }
    func remotePrevious() { skipBackward() }
    func remoteSkipForward(by seconds: TimeInterval?) { skipForward(seconds: seconds) }
    func remoteSkipBackward(by seconds: TimeInterval?) { skipBackward(seconds: seconds) }
    func remoteSeek(to positionTime: TimeInterval) {
        recordPositionMark(.seek, before: positionTime)
        seek(to: positionTime)
    }
    var remoteSkipForwardInterval: TimeInterval { skipForwardInterval }
    var remoteSkipBackwardInterval: TimeInterval { skipBackwardInterval }
}
