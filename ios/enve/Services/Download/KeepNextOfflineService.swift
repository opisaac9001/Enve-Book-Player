import Combine
import Foundation
import Logging

enum KeepNextOfflinePolicy {
    nonisolated static func seriesCandidates(current: Book, books: [Book]) -> [Book] {
        SeriesAutoAdvancePolicy.candidates(after: current, in: books, allowUnnumbered: true)
    }

    nonisolated static func podcastCandidates(
        current: Book,
        episodes: [Book],
        newestFirst: Bool
    ) -> [Book] {
        let ordered = episodes.sorted { lhs, rhs in
            let left = lhs.addedAt ?? .distantPast
            let right = rhs.addedAt ?? .distantPast
            if left != right { return newestFirst ? left > right : left < right }
            return lhs.title.localizedStandardCompare(rhs.title) == .orderedAscending
        }
        return candidates(after: current, in: ordered)
    }

    nonisolated static func companion(for audio: Book, ebooks: [Book], manual: [String: String]) -> Book? {
        let explicit = ebooks.filter { manual[$0.stableId] == audio.stableId }
        if !explicit.isEmpty { return explicit.count == 1 ? explicit.first : nil }
        let matches = ebooks.filter { ebook in
            manual[ebook.stableId] == nil && (ebook.linkedAudiobookStableId == audio.stableId ||
                (ebook.linkedAudiobookStableId == nil && audio.linkedAudiobookStableId == ebook.stableId))
        }
        return matches.count == 1 ? matches.first : nil
    }

    nonisolated static func downloadsNeeded(
        from candidates: [Book],
        targetCount: Int,
        companions: [String: Book] = [:],
        isKeptOffline: (Book) -> Bool
    ) -> [Book] {
        let window = candidates.prefix(max(1, targetCount))
        var keys = Set(window.map(\.downloadKey))
        let ebooks = window.compactMap { companions[$0.stableId] }.filter {
            $0.mediaType == .ebook && keys.insert($0.downloadKey).inserted
        }
        return (Array(window) + ebooks).filter { !isKeptOffline($0) }
    }

    nonisolated static func matches(_ lhs: Book, _ rhs: Book) -> Bool {
        if let leftEpisode = lhs.episodeId, let rightEpisode = rhs.episodeId {
            return leftEpisode == rightEpisode
        }
        return lhs.stableId == rhs.stableId
    }

    nonisolated private static func candidates(after current: Book, in ordered: [Book]) -> [Book] {
        guard let index = ordered.firstIndex(where: { matches($0, current) }) else { return [] }
        return ordered.dropFirst(index + 1).filter { !$0.isCompleted }
    }
}

@MainActor
final class KeepNextOfflineService {
    static let allowedCounts = [1, 2, 3, 5, 10]

    private let downloads: DownloadsEngine
    private let appState: AppState
    private let playback: any PlaybackControlling
    private var cancellables: Set<AnyCancellable> = []
    private var reconcileTask: Task<Void, Never>?

    private unowned let profileSession: ProfileSession?
    private var isRetired = false

    init(profileSession: ProfileSession? = nil,
        downloads: DownloadsEngine,
        appState: AppState = .shared,
        playback: any PlaybackControlling = ActivePlayback.controller
    ) {
        self.profileSession = profileSession
        self.downloads = downloads
        self.appState = appState
        self.playback = playback

        playback.snapshots
            .map { $0.currentBook?.stableId }
            .removeDuplicates()
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in self?.scheduleReconcile() }
            .store(in: &cancellables)

        downloads.networkChanges
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in self?.scheduleReconcile() }
            .store(in: &cancellables)

        NotificationCenter.default.publisher(for: .preferencesDidChange)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in self?.scheduleReconcile() }
            .store(in: &cancellables)

        NotificationCenter.default.publisher(for: .bookStoreDidChange)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in self?.scheduleReconcile() }
            .store(in: &cancellables)
    }

    func retire() async {
        isRetired = true
        cancellables.removeAll()
        let pending = reconcileTask
        pending?.cancel()
        await pending?.value
    }

    func reconcile() {
        scheduleReconcile()
    }

    private func scheduleReconcile() {
        guard !isRetired else { return }
        reconcileTask?.cancel()
        reconcileTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(400))
            guard !Task.isCancelled, let self else { return }
            await reconcileCurrentItem()
        }
    }

    private func reconcileCurrentItem() async {
        let signpost = PerfSignpost.begin("keep-next-offline")
        defer { PerfSignpost.end(signpost) }

        let preferences = (profileSession?.preferences ?? LibraryDisplayPreferencesStore.shared).loadPreferences()
        guard preferences.keepNextItemsOfflineEnabled,
            downloads.isNetworkAvailable,
            !downloads.isCellularWithDownloadsDisabled,
            let current = playback.snapshot.currentBook,
            current.mediaType == .audiobook,
            downloads.isAudiobookDownloaded(current)
        else {
            return
        }

        let candidates: [Book]
        if current.isPodcastEpisode {
            candidates = await podcastCandidates(for: current)
        } else {
            guard let series = current.series else { return }
            let books = await appState.bookStore.books(inSeries: series)
            guard !Task.isCancelled else { return }
            candidates = KeepNextOfflinePolicy.seriesCandidates(current: current, books: books)
        }

        var companions: [String: Book] = [:]
        if preferences.keepNextOfflineEbookCompanions && !current.isPodcastEpisode && !candidates.isEmpty {
            let window = Array(candidates.prefix(max(1, preferences.keepNextItemsOfflineCount)))
            let linked = await appState.bookStore.visibleLinkedEditions(for: window)
            guard !Task.isCancelled, !isRetired else { return }
            let ebooks = linked.books.filter { $0.mediaType == .ebook && downloads.canDownload($0) }
            for audio in window {
                if let ebook = KeepNextOfflinePolicy.companion(for: audio, ebooks: ebooks, manual: linked.audioByEbook) {
                    companions[audio.stableId] = ebook
                }
            }
        }
        let missing = KeepNextOfflinePolicy.downloadsNeeded(
            from: candidates,
            targetCount: preferences.keepNextItemsOfflineCount,
            companions: companions,
            isKeptOffline: isKeptOffline
        )
        guard !missing.isEmpty else { return }

        AppLogger.network.debug(
            "Keeping \(missing.count) upcoming item(s) offline after bookDiagnosticID=\(DiagnosticLogSanitizer.identifier(for: current.stableId))"
        )
        for book in missing {
            guard !Task.isCancelled, !isRetired, downloads.isNetworkAvailable,
                !downloads.isCellularWithDownloadsDisabled else { return }
            guard !isKeptOffline(book), downloads.canDownload(book) else { continue }
            await downloads.download(book)
        }
    }

    private func podcastCandidates(for current: Book) async -> [Book] {
        #if os(tvOS)
        return []
        #else
        await (profileSession?.podcastsModel ?? PodcastsModel.shared).loadIfNeeded()
        guard !Task.isCancelled else { return [] }

        let parentKey = current.podcastLibraryItemId
        guard
            let show = (profileSession?.podcastsModel ?? PodcastsModel.shared).allShows.first(where: { show in
                (parentKey != nil && (show.feedURL ?? show.id) == parentKey)
                    || show.episodes.contains(where: { KeepNextOfflinePolicy.matches($0, current) })
            })
        else {
            return []
        }

        let newestFirst = (profileSession?.defaults ?? UserDefaults.standard).object(forKey: "imagine.podcasts.show.newestFirst") as? Bool ?? true
        return KeepNextOfflinePolicy.podcastCandidates(
            current: current,
            episodes: show.episodes,
            newestFirst: newestFirst
        )
        #endif
    }

    private func isKeptOffline(_ book: Book) -> Bool {
        if downloads.isDownloaded(book) { return true }
        switch downloads.mostRelevantTask(for: book)?.status {
        case .queued, .downloading, .paused, .cancelled: return true
        default: return false
        }
    }
}
