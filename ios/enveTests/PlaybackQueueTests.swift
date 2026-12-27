import Combine
import Foundation
import Testing

@testable import enve

@MainActor
struct PlaybackQueuePolicyTests {
    @Test func playAllUsesUnfinishedAudioWhenAnyRemain() {
        let providerID = UUID()
        let books = [
            book("finished", providerID: providerID, isFinished: true),
            book("next", providerID: providerID),
            book("ebook", providerID: providerID, mediaType: .ebook),
            book("later", providerID: providerID, currentTime: 40, duration: 100),
        ]

        #expect(PlaybackQueuePolicy.playAllCandidates(books).map(\.id) == ["next", "later"])
    }

    @Test func playAllIncludesCompletedAudioWhenEverythingIsFinished() {
        let providerID = UUID()
        let books = [
            book("one", providerID: providerID, isFinished: true),
            book("two", providerID: providerID, currentTime: 100, duration: 100),
        ]

        #expect(PlaybackQueuePolicy.playAllCandidates(books).map(\.id) == ["one", "two"])
    }

    @Test func playAllKeepsTheFirstCopyOfEachBook() {
        let providerID = UUID()
        let books = [
            book("one", providerID: providerID),
            book("two", providerID: providerID),
            book("one", providerID: providerID),
        ]

        #expect(PlaybackQueuePolicy.playAllCandidates(books).map(\.id) == ["one", "two"])
    }

    private func book(
        _ id: String,
        providerID: UUID,
        mediaType: AppMediaType = .audiobook,
        currentTime: TimeInterval = 0,
        duration: TimeInterval = 600,
        isFinished: Bool = false
    ) -> Book {
        Book(
            id: id,
            title: id,
            duration: duration,
            mediaType: mediaType,
            currentTime: currentTime,
            isFinished: isFinished,
            providerId: providerID,
            libraryId: "library"
        )
    }
}

@MainActor
private final class BookPlaybackStarterSpy: BookPlaybackStarting {
    private(set) var started: [(book: Book, presentPlayer: Bool, startPosition: TimeInterval?)] = []

    func play(_ book: Book, from startPosition: TimeInterval?, presentPlayer: Bool) {
        started.append((book, presentPlayer, startPosition))
    }
}

@MainActor
private final class FakePlaybackController: PlaybackControlling, PlaybackEventPublishing {
    private let snapshotSubject = CurrentValueSubject<PlaybackSnapshot, Never>(.idle)
    private let eventSubject = PassthroughSubject<PlaybackEvent, Never>()

    let ownsProgressPersistence = false
    private(set) var seeks: [TimeInterval] = []

    var snapshot: PlaybackSnapshot { snapshotSubject.value }
    var snapshots: AnyPublisher<PlaybackSnapshot, Never> { snapshotSubject.eraseToAnyPublisher() }
    var playbackEvents: AnyPublisher<PlaybackEvent, Never> { eventSubject.eraseToAnyPublisher() }

    func becomeActive(with book: Book, isLoading: Bool = false, isLoaded: Bool? = nil) {
        snapshotSubject.send(
            PlaybackSnapshot(
                currentBook: book,
                isPlaying: !isLoading,
                position: 0,
                duration: book.duration ?? 0,
                playbackSpeed: 1,
                volume: 1,
                isLoaded: isLoaded ?? !isLoading,
                isLoading: isLoading,
                isOverlayPlaybackActive: false,
                errorDescription: nil
            )
        )
    }

    func send(_ event: PlaybackEvent) {
        eventSubject.send(event)
    }

    func play() {}
    func pause() {}
    func stop() {}
    func togglePlay() {}
    func seek(to time: TimeInterval) { seeks.append(time) }
    func skipForward(seconds: TimeInterval) {}
    func skipBackward(seconds: TimeInterval) {}
    func setPlaybackRate(_ rate: Double) {}
    func setVolume(_ volume: Double) {}
    func fadeOutAndPause(duration: TimeInterval, steps: Int) async {}
}

@MainActor
@Suite(.serialized)
struct PlaybackQueueRoutingTests {
    @Test func playingDownloadedAudioFillsOnlyTheMissingLinkedEbook() async throws {
        let audioProvider = UUID()
        let books = ["1", "1.25", "1.5"].map { sequence in
            Book(id: sequence, title: "Part " + sequence, seriesInfo: SeriesInfo(name: "Series", sequence: sequence),
                duration: 120, libraryId: "audio", providerId: audioProvider)
        }
        var paused = BookDownloadTask.create(bookId: books[2].downloadKey, title: books[2].title, source: books[2].source)
        paused.status = .paused
        let fixture = try DownloadLifecycleFixture(queue: [paused])
        let session = fixture.session
        let controller = FakePlaybackController()
        let downloads = session.engine.downloads
        let service = KeepNextOfflineService(
            profileSession: session, downloads: downloads, appState: session.appState, playback: controller
        )
        do {
            let provider = DownloadLinkRecoveryTests.GatedEbookProvider()
            session.registry.register(libraryProviderFactory: { _ in provider }, for: .kavita)
            session.providerConnections.connections = [provider.connection]
            for book in books.prefix(2) {
                let directory = session.localStorage.bookAudioDirectory(for: book.downloadKey)
                try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                try Data(repeating: 7, count: 120_000).write(to: directory.appendingPathComponent("chapter_0.mp3"))
            }
            session.localStorage.invalidateDownloadedIdsCache()
            let ebook = DownloadLinkRecoveryTests.Lab.kavitaEbook("linked", provider: provider, linkedTo: books[1])
            await session.bookStore.upsertBooks(books + [ebook])
            try await fixture.startNetwork()
            var preferences = session.preferences.loadPreferences()
            preferences.keepNextItemsOfflineEnabled = true
            preferences.keepNextItemsOfflineCount = 2
            preferences.keepNextOfflineEbookCompanions = true
            session.preferences.savePreferences(preferences)
            #expect(session.preferences.loadPreferences().keepNextOfflineEbookCompanions)
            #expect(downloads.isAudiobookDownloaded(books[0]))
            #expect(downloads.isAudiobookDownloaded(books[1]))
            #expect(downloads.canDownload(ebook))
            #expect(downloads.isNetworkAvailable)
            #expect(!downloads.isCellularWithDownloadsDisabled)
            let listed = await session.appState.bookStore.books(inSeries: "Series")
            let candidates = KeepNextOfflinePolicy.seriesCandidates(current: books[0], books: listed)
            #expect(listed.map(\.id).sorted() == ["1", "1.25", "1.5"])
            #expect(candidates.map(\.id) == ["1.25", "1.5"])
            controller.becomeActive(with: books[0])
            await waitUntil { !downloads.completedTasks.isEmpty || !downloads.failedTasks.isEmpty }
            #expect(downloads.isDownloaded(ebook))
            let stored = try #require(await session.bookStore.book(uniqueId: ebook.uniqueId))
            #expect(stored.epubLocator == ebook.epubLocator)
            #expect(stored.ebookProgress == ebook.ebookProgress)
            service.reconcile()
            try await Task.sleep(for: .milliseconds(650))
            #expect(provider.requests == 1)
            #expect(downloads.completedTasks.map(\.bookId) == [ebook.downloadKey])
            #expect(downloads.pausedTasks.map(\.id) == [paused.id])
            #expect(downloads.tasks.count == 2)
        } catch {
            await service.retire()
            await fixture.close()
            throw error
        }
        await service.retire()
        await fixture.close()
    }

    @Test(arguments: [false, true])
    func selectingAChapterDuringStartupReplacesThePendingStart(isLoading: Bool) async throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        let book = makeBook("chapter-during-startup")
        fixture.controller.becomeActive(with: book, isLoading: isLoading, isLoaded: true)
        let engine = PlaybackEngine(
            appState: fixture.appState,
            playbackController: fixture.controller, playbackEvents: fixture.controller,
            queueStore: fixture.store, playbackStarter: fixture.starter
        )
        let chapter = Chapter(id: "selected", start: 42, end: 90, title: "Selected", index: 0)

        engine.playChapter(chapter, in: book)

        if isLoading {
            await waitUntil { !fixture.starter.started.isEmpty }
            #expect(fixture.controller.seeks.isEmpty)
            #expect(fixture.starter.started.count == 1)
            #expect(fixture.starter.started.first?.book.uniqueId == book.uniqueId)
            #expect(fixture.starter.started.first?.startPosition == chapter.start)
            #expect(fixture.starter.started.first?.presentPlayer == true)
        } else {
            #expect(fixture.controller.seeks == [chapter.start])
            #expect(fixture.starter.started.isEmpty)
            #expect(fixture.appState.presentation.isPlayerPresented)
        }
        await engine.retire()
    }

    @Test func manualStartRoutesThroughInjectedBookStarter() async throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        let book = makeBook("manual-start")

        fixture.queue.playManually(book, presentPlayer: false)
        await waitUntil { !fixture.starter.started.isEmpty }

        #expect(fixture.starter.started.count == 1)
        #expect(fixture.starter.started.first?.book.uniqueId == book.uniqueId)
        #expect(fixture.starter.started.first?.presentPlayer == false)
        #expect(fixture.starter.started.first?.startPosition == nil)
    }

    @Test func anExplicitStartKeepsItsPositionThroughQueuedBookResolution() async throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        let book = makeBook("explicit-start")

        fixture.queue.playManually(book, presentPlayer: false, reconcilingLinkedPosition: false, startPosition: 3)
        await waitUntil { !fixture.starter.started.isEmpty }

        #expect(fixture.starter.started.count == 1)
        #expect(fixture.starter.started.first?.book.uniqueId == book.uniqueId)
        #expect(fixture.starter.started.first?.startPosition == 3)
    }

    @Test func aNormalStartSupersedingAnExplicitStartNeverInheritsItsPosition() async throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        let book = makeBook("superseded-explicit")

        fixture.queue.playManually(book, presentPlayer: false, reconcilingLinkedPosition: false, startPosition: 70)
        fixture.queue.playManually(book, presentPlayer: false, reconcilingLinkedPosition: false)
        await waitUntil { !fixture.starter.started.isEmpty }

        #expect(fixture.starter.started.count == 1)
        #expect(fixture.starter.started.first?.book.uniqueId == book.uniqueId)
        #expect(fixture.starter.started.first?.startPosition == nil)
    }

    @Test func supersedingAnExplicitStartWithAnotherBookKeepsTheNewBooksPosition() async throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        let first = makeBook("old-explicit")
        let second = makeBook("new-explicit")

        fixture.queue.playManually(first, presentPlayer: false, reconcilingLinkedPosition: false, startPosition: 70)
        fixture.queue.playManually(second, presentPlayer: false, reconcilingLinkedPosition: false, startPosition: 0)
        await waitUntil { !fixture.starter.started.isEmpty }

        #expect(fixture.starter.started.count == 1)
        #expect(fixture.starter.started.first?.book.uniqueId == second.uniqueId)
        #expect(fixture.starter.started.first?.startPosition == 0)
    }

    @Test func playAllStartsFirstQueuedBookThroughInjectedBookStarter() async throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        let first = makeBook("queued-first")
        let second = makeBook("queued-second")

        #expect(fixture.queue.playAll([first, second]))
        await waitUntil { !fixture.starter.started.isEmpty }

        #expect(fixture.starter.started.count == 1)
        #expect(fixture.starter.started.first?.book.uniqueId == first.uniqueId)
        #expect(fixture.starter.started.first?.presentPlayer == true)
        #expect(fixture.queue.entries.map(\.book.id) == [second.id])
    }

    @Test func manualPlayOfADifferentBookClearsTheQueue() async throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        let playing = makeBook("playing")
        let queued = makeBook("queued")
        fixture.controller.becomeActive(with: playing)
        fixture.store.addLast(queued)

        fixture.queue.playManually(makeBook("other"), presentPlayer: false)

        #expect(fixture.queue.entries.isEmpty)
    }

    @Test func manualPlayOfTheActiveBookKeepsTheQueue() async throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        let playing = makeBook("playing")
        let queued = makeBook("queued")
        fixture.controller.becomeActive(with: playing)
        fixture.store.addLast(queued)

        fixture.queue.playManually(playing, presentPlayer: false)

        #expect(fixture.queue.entries.map(\.book.id) == [queued.id])
    }

    @Test func addNextQueuesBehindActivePlaybackReportedByTheController() throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        fixture.controller.becomeActive(with: makeBook("playing"))
        fixture.store.addLast(makeBook("tail"))

        fixture.queue.addNext(makeBook("jumped"))

        #expect(fixture.queue.entries.map(\.book.id) == ["jumped", "tail"])
        #expect(fixture.starter.started.isEmpty)
    }

    @Test func addLastAppendsBehindActivePlaybackReportedByTheController() throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        fixture.controller.becomeActive(with: makeBook("playing"))
        fixture.store.addLast(makeBook("tail"))

        fixture.queue.addLast(makeBook("appended"))

        #expect(fixture.queue.entries.map(\.book.id) == ["tail", "appended"])
        #expect(fixture.starter.started.isEmpty)
    }

    @Test func loadingControllerStateStillCountsAsActivePlayback() throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        fixture.controller.becomeActive(with: makeBook("loading"), isLoading: true)

        fixture.queue.addNext(makeBook("queued"))

        #expect(fixture.queue.entries.map(\.book.id) == ["queued"])
        #expect(fixture.starter.started.isEmpty)
    }

    @Test func addNextStartsPlaybackWhenTheControllerReportsNothingActive() async throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        let book = makeBook("idle-start")

        fixture.queue.addNext(book)
        await waitUntil { !fixture.starter.started.isEmpty }

        #expect(fixture.starter.started.map(\.book.uniqueId) == [book.uniqueId])
        #expect(fixture.queue.entries.isEmpty)
    }

    @Test func completionEventStartsTheNextQueuedBookAndPreservesPresentation() async throws {
        let fixture = try makeFixture(continuousPlayback: true)
        defer { fixture.tearDown() }
        let playing = makeBook("finishing")
        let next = makeBook("up-next")
        fixture.controller.becomeActive(with: playing)
        fixture.store.addLast(next)

        fixture.appState.presentation.isPlayerPresented = true

        fixture.controller.send(.completed(playing))
        await waitUntil { !fixture.starter.started.isEmpty }

        #expect(fixture.starter.started.map(\.book.uniqueId) == [next.uniqueId])
        #expect(fixture.starter.started.first?.presentPlayer == true)
        #expect(fixture.queue.entries.isEmpty)
    }

    @Test func completionEventDoesNotAdvanceWhenContinuousPlaybackIsOff() async throws {
        let fixture = try makeFixture(continuousPlayback: false)
        defer { fixture.tearDown() }
        let playing = makeBook("finishing")
        let next = makeBook("up-next")
        fixture.controller.becomeActive(with: playing)
        fixture.store.addLast(next)

        fixture.controller.send(.completed(playing))
        try await Task.sleep(nanoseconds: 100_000_000)

        #expect(fixture.starter.started.isEmpty)
        #expect(fixture.queue.entries.map(\.book.id) == [next.id])
    }

    @Test func completionEventForABookTheControllerIsNoLongerPlayingIsIgnored() async throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        let stale = makeBook("stale-completion")
        let next = makeBook("still-queued")
        fixture.controller.becomeActive(with: makeBook("current"))
        fixture.store.addLast(next)

        fixture.controller.send(.completed(stale))
        try await Task.sleep(nanoseconds: 100_000_000)

        #expect(fixture.starter.started.isEmpty)
        #expect(fixture.queue.entries.map(\.book.id) == [next.id])
    }

    @Test func completedBookNoLongerCountsAsActivePlayback() async throws {
        let fixture = try makeFixture(continuousPlayback: true)
        defer { fixture.tearDown() }
        let playing = makeBook("finished")
        fixture.controller.becomeActive(with: playing)

        fixture.controller.send(.completed(playing))
        fixture.queue.addNext(makeBook("after-completion"))
        await waitUntil { !fixture.starter.started.isEmpty }

        #expect(fixture.starter.started.map(\.book.id) == ["after-completion"])
        #expect(fixture.queue.entries.isEmpty)
    }

    @Test func failureEventStartsTheNextQueuedBook() async throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        let playing = makeBook("failing")
        let next = makeBook("recovery")
        fixture.controller.becomeActive(with: playing)
        fixture.store.addLast(next)

        fixture.controller.send(.failed(playing))
        await waitUntil { !fixture.starter.started.isEmpty }

        #expect(fixture.starter.started.map(\.book.uniqueId) == [next.uniqueId])
        #expect(fixture.queue.entries.isEmpty)
    }

    @Test func retryingTheFailedBookManuallyKeepsTheNextBookQueued() async throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        let playing = makeBook("retry")
        let next = makeBook("still-queued")
        fixture.controller.becomeActive(with: playing)
        fixture.store.addLast(next)

        fixture.controller.send(.failed(playing))
        fixture.queue.playManually(playing, presentPlayer: true, startPosition: 42)
        await waitUntil { !fixture.starter.started.isEmpty }

        #expect(fixture.starter.started.map(\.book.id) == [playing.id])
        #expect(fixture.starter.started.first?.startPosition == 42)
        #expect(fixture.queue.entries.map(\.book.id) == [next.id])
    }

    @Test func retiringPlaybackDuringFailureRecoveryLeavesTheQueueIntact() async throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        let playing = makeBook("retiring")
        let next = makeBook("next")
        fixture.controller.becomeActive(with: playing)
        fixture.store.addLast(next)

        fixture.controller.send(.failed(playing))
        await fixture.queue.retire()

        #expect(fixture.starter.started.isEmpty)
        #expect(fixture.queue.entries.map(\.book.id) == [next.id])
    }

    @Test func duplicateFailureEventsAdvanceOnlyOnce() async throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        let playing = makeBook("failing-once")
        let first = makeBook("first-recovery")
        let second = makeBook("second-recovery")
        fixture.controller.becomeActive(with: playing)
        fixture.store.addLast(first)
        fixture.store.addLast(second)

        fixture.controller.send(.failed(playing))
        fixture.controller.send(.failed(playing))
        await waitUntil { !fixture.starter.started.isEmpty }

        #expect(fixture.starter.started.map(\.book.id) == [first.id])
        #expect(fixture.queue.entries.map(\.book.id) == [second.id])
    }

    @Test func failureEventForABookTheControllerIsNoLongerPlayingIsIgnored() async throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        let stale = makeBook("stale")
        let next = makeBook("still-queued")
        fixture.controller.becomeActive(with: makeBook("current"))
        fixture.store.addLast(next)

        fixture.controller.send(.failed(stale))
        try await Task.sleep(nanoseconds: 100_000_000)

        #expect(fixture.starter.started.isEmpty)
        #expect(fixture.queue.entries.map(\.book.id) == [next.id])
    }

    @Test func failureEventSupersededByANewBookDoesNotAdvance() async throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        let failing = makeBook("superseded")
        let next = makeBook("untouched")
        fixture.controller.becomeActive(with: failing)
        fixture.store.addLast(next)

        fixture.controller.send(.failed(failing))
        fixture.controller.becomeActive(with: makeBook("replacement"))
        try await Task.sleep(nanoseconds: 100_000_000)

        #expect(fixture.starter.started.isEmpty)
        #expect(fixture.queue.entries.map(\.book.id) == [next.id])
    }

    @Test func playQueuedReQueuesTheUnfinishedBookTheControllerWasPlaying() async throws {
        let fixture = try makeFixture()
        defer { fixture.tearDown() }
        let playing = makeBook("interrupted")
        let selected = makeBook("selected")
        fixture.controller.becomeActive(with: playing)
        fixture.store.addLast(selected)

        fixture.queue.playQueued(bookID: selected.uniqueId)
        await waitUntil { !fixture.starter.started.isEmpty }

        #expect(fixture.starter.started.map(\.book.uniqueId) == [selected.uniqueId])
        #expect(fixture.queue.entries.map(\.book.id) == [playing.id])
    }

    private func waitUntil(_ condition: () -> Bool) async {
        for _ in 0..<200 where !condition() {
            try? await Task.sleep(nanoseconds: 25_000_000)
        }
    }

    private struct Fixture {
        let directory: URL
        let appState: AppState
        let store: PlaybackQueueStore
        let controller: FakePlaybackController
        let starter: BookPlaybackStarterSpy
        let queue: PlaybackQueueCoordinator
        let originalPreferences: UserPreferences

        func tearDown() {
            LibraryDisplayPreferencesStore.shared.savePreferences(originalPreferences)
            try? FileManager.default.removeItem(at: directory)
        }
    }

    private func makeFixture(continuousPlayback: Bool = true) throws -> Fixture {
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("enve-queue-routing-tests-\(UUID().uuidString)", isDirectory: true)
        let store = PlaybackQueueStore(fileURL: directory.appendingPathComponent("queue.json"))
        let appState = AppState(bookStore: AppState.shared.bookStore, providerConnections: ProfileSession.owner.providerConnections)
        let controller = FakePlaybackController()
        let starter = BookPlaybackStarterSpy()
        let queue = PlaybackQueueCoordinator(
            appState: appState,
            playback: controller,
            playbackEvents: controller,
            playbackStarter: starter,
            store: store
        )

        let preferencesStore = LibraryDisplayPreferencesStore.shared
        let original = preferencesStore.loadPreferences()
        var updated = original
        updated.continuousPlaybackEnabled = continuousPlayback
        updated.autoPlayNextInSeries = false
        preferencesStore.savePreferences(updated)

        return Fixture(
            directory: directory,
            appState: appState,
            store: store,
            controller: controller,
            starter: starter,
            queue: queue,
            originalPreferences: original
        )
    }

    private func makeBook(_ id: String) -> Book {
        Book(
            id: id,
            title: id,
            duration: 600,
            providerId: UUID(),
            libraryId: "library"
        )
    }
}

@MainActor
struct PlaybackQueueStoreTests {
    @Test func queueMutationsPreserveOrderAndUniqueness() throws {
        let fixture = try makeFixture()
        defer { try? FileManager.default.removeItem(at: fixture.directory) }

        let books = makeBooks()
        fixture.store.replace(with: books, origin: .playAll, groupKey: "series:test")
        fixture.store.addNext(books[2])
        fixture.store.addLast(books[0])
        fixture.store.move(bookID: books[0].uniqueId, by: -1)

        #expect(fixture.store.entries.map(\.book.id) == ["three", "one", "two"])
        #expect(fixture.store.takeNext()?.book.id == "three")
        #expect(fixture.store.entries.map(\.book.id) == ["one", "two"])

        fixture.store.move(fromOffsets: IndexSet(integer: 0), toOffset: 2)
        #expect(fixture.store.entries.map(\.book.id) == ["two", "one"])
    }

    @Test func queueSurvivesStoreRecreation() throws {
        let fixture = try makeFixture()
        defer { try? FileManager.default.removeItem(at: fixture.directory) }

        fixture.store.replace(with: makeBooks(), origin: .playAll, groupKey: "author:test")
        let restored = PlaybackQueueStore(fileURL: fixture.file)

        #expect(restored.entries.map(\.book.id) == ["one", "two", "three"])
        #expect(restored.entries.allSatisfy { $0.origin == .playAll })
        #expect(restored.entries.allSatisfy { $0.groupKey == "author:test" })
    }

    private func makeFixture() throws -> (directory: URL, file: URL, store: PlaybackQueueStore) {
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("enve-queue-tests-\(UUID().uuidString)", isDirectory: true)
        let file = directory.appendingPathComponent("queue.json")
        return (directory, file, PlaybackQueueStore(fileURL: file))
    }

    private func makeBooks() -> [Book] {
        let providerID = UUID()
        return ["one", "two", "three"].map {
            Book(
                id: $0,
                title: $0,
                duration: 600,
                providerId: providerID,
                libraryId: "library"
            )
        }
    }
}
