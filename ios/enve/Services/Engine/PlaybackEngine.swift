import Foundation

@MainActor
@Observable
final class PlaybackEngine {
    private let appState: AppState
    private let playbackController: any PlaybackControlling
    private let readerOpen: ReaderOpenCoordinator
    private let linkedProgress: LinkedBookProgressCoordinator
    private let readAloudPlayback: AlignedReadAloudSessionCoordinator
    @ObservationIgnored private var readAloudPlayTask: Task<Void, Never>?
    let queue: PlaybackQueueCoordinator

    @ObservationIgnored private unowned let profileSession: ProfileSession

    init(
        appState: AppState = .shared,
        playbackController: any PlaybackControlling = ActivePlayback.composition.controller,
        playbackEvents: any PlaybackEventPublishing = ActivePlayback.composition.eventPublisher,
        readerOpen: ReaderOpenCoordinator = .shared,
        linkedProgress: LinkedBookProgressCoordinator = .shared,
        readAloudPlayback: AlignedReadAloudSessionCoordinator = .shared,
        queueStore: PlaybackQueueStore = .shared,
        playbackStarter: any BookPlaybackStarting = ActivePlayback.composition.bookStarter,
        profileSession: ProfileSession = .owner
    ) {
        self.profileSession = profileSession
        self.appState = appState
        self.playbackController = playbackController
        self.readerOpen = readerOpen
        self.linkedProgress = linkedProgress
        self.readAloudPlayback = readAloudPlayback
        self.queue = PlaybackQueueCoordinator(
            appState: appState,
            progressStore: profileSession.progress,
            playback: playbackController,
            playbackEvents: playbackEvents,
            playbackStarter: playbackStarter,
            linkedProgress: linkedProgress,
            store: queueStore
        )
    }

    func retire() async {
        let task = readAloudPlayTask
        task?.cancel()
        await queue.retire()
        await task?.value
    }

    var currentBook: Book? {
        playbackController.snapshot.currentBook ?? appState.currentBook ?? profileSession.playback.player.currentBook
    }

    var currentChapter: Chapter? {
        profileSession.playback.player.currentChapter
    }

    func audioPeek(for book: Book) -> AudioPeek? {
        guard !profileSession.isRetired, book.mediaType == .audiobook, !book.hasEPUB3MediaOverlay,
              let track = profileSession.playback.manager.localPlaybackLayout(for: book)?.first,
              let url = URL(string: track.contentUrl), url.isFileURL else { return nil }
        return AudioPeek(url: url, playback: playbackController)
    }

    func play(_ book: Book, from startPosition: TimeInterval? = nil, presentPlayer: Bool = true) {
        if let startPosition {
            guard book.mediaType != .ebook, !book.hasEPUB3MediaOverlay else { return }
            queue.playManually(book, presentPlayer: presentPlayer, reconcilingLinkedPosition: false, startPosition: startPosition)
            return
        }
        if book.hasEPUB3MediaOverlay {
            playAlignedReadAloud(book, presentPlayer: presentPlayer)
            return
        }
        if book.mediaType == .ebook {
            openEbook(book)
            return
        }
        queue.playManually(book, presentPlayer: presentPlayer)
    }

    /// Starts an audiobook from its own saved position, without first moving it to a more recently read linked ebook.
    func resumeListening(_ audiobook: Book, presentPlayer: Bool) {
        guard audiobook.mediaType == .audiobook, !audiobook.hasEPUB3MediaOverlay else { return }
        queue.playManually(audiobook, presentPlayer: presentPlayer, reconcilingLinkedPosition: false)
    }

    func playAlignedReadAloud(_ book: Book, presentPlayer: Bool = true) {
        queue.prepareForManualReadAloud(book)
        readAloudPlayTask?.cancel()
        readAloudPlayTask = Task { @MainActor [weak self] in
            guard let self else { return }
            await self.linkedProgress.reconcilePair(for: book)
            guard !Task.isCancelled else { return }
            let playable = self.appState.bookInMemory(uniqueId: book.uniqueId) ?? book
            self.readAloudPlayback.play(playable, presentPlayer: presentPlayer)
            self.readAloudPlayTask = nil
        }
    }

    @discardableResult
    func playAll(_ books: [Book], groupKey: String? = nil) -> Bool {
        queue.playAll(books, groupKey: groupKey)
    }

    func addNext(_ book: Book) {
        queue.addNext(book)
    }

    func addLast(_ book: Book) {
        queue.addLast(book)
    }

    func addLast(_ books: [Book], groupKey: String? = nil) {
        queue.addLast(books, groupKey: groupKey)
    }

    func playQueued(bookID: String) {
        queue.playQueued(bookID: bookID)
    }

    func removeQueued(bookID: String) {
        queue.remove(bookID: bookID)
    }

    func moveQueued(bookID: String, by delta: Int) {
        queue.move(bookID: bookID, by: delta)
    }

    func moveQueued(fromOffsets offsets: IndexSet, toOffset destination: Int) {
        queue.move(fromOffsets: offsets, toOffset: destination)
    }

    func clearQueue() {
        queue.clear()
    }

    func dismissPlayer() {
        if appState.presentation.isPlayerPresented {
            appState.presentation.isPlayerPresented = false
        }
    }

    func openEbook(_ book: Book, at locator: String? = nil, readingSequence: [String]? = nil) {
        guard profileSession.preferences.readingEnabled else { return }
        readerOpen.open(book, at: locator, readingSequence: readingSequence)
    }

    func presentReader(for book: Book) {
        openEbook(book)
    }

    func presentReaderAfterDismissingPlayer(for book: Book, at locator: String? = nil) {
        guard profileSession.preferences.readingEnabled else { return }
        dismissPlayer()
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) {
            self.openEbook(book, at: locator)
        }
    }

    func restoreLastPlayedIntoMantelIfAvailable() -> Bool {
        if appState.currentBook != nil { return true }
        guard let restored = profileSession.playback.player.currentBook else { return false }
        appState.currentBook = restored
        return true
    }

    func openDebugRouteBook(_ book: Book) {
        #if DEBUG
        if book.hasEPUB3MediaOverlay,
            ProcessInfo.processInfo.arguments.contains("--exercise-listen")
        {
            playAlignedReadAloud(book, presentPlayer: false)
            return
        }
        #endif
        if book.mediaType == .ebook {
            presentReader(for: book)
        } else {
            play(book)
        }
    }

    func playChapter(_ chapter: Chapter, in book: Book) {
        if playbackController.snapshot.currentBook?.stableId == book.stableId,
            playbackController.snapshot.isLoaded,
            !playbackController.snapshot.isLoading
        {
            playbackController.seek(to: chapter.start)
            appState.presentation.isPlayerPresented = true
            return
        }

        guard book.hasEPUB3MediaOverlay else {
            play(book, from: chapter.start)
            return
        }

        play(book)
        Task {
            for _ in 0..<20 {
                if playbackController.snapshot.currentBook?.stableId == book.stableId,
                    !playbackController.snapshot.isLoading
                {
                    break
                }
                try? await Task.sleep(nanoseconds: 150_000_000)
            }
            guard playbackController.snapshot.currentBook?.stableId == book.stableId else { return }
            playbackController.seek(to: chapter.start)
        }
    }

    func isLive(_ book: Book) -> Bool {
        playbackController.snapshot.currentBook?.stableId == book.stableId
            && playbackController.snapshot.isLoaded
    }

    func position(for book: Book) -> TimeInterval {
        isLive(book) ? playbackController.snapshot.position : book.currentTime
    }

    func duration(for book: Book) -> TimeInterval? {
        isLive(book) ? playbackController.snapshot.duration : book.duration
    }

    var currentDurationFallback: TimeInterval {
        currentBook?.duration ?? 0
    }

    var currentChapters: [Chapter] {
        currentBook?.chapters ?? []
    }

    func progressFraction(for book: Book) -> Double {
        if book.mediaType == .ebook {
            return book.canonicalEbookProgress
        }
        return Book.audioProgressFraction(currentTime: position(for: book), duration: duration(for: book))
    }
}
