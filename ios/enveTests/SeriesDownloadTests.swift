import Foundation
import Testing

@testable import enve

@MainActor
private final class SeriesPageScript {
    var pages: [String: RemoteCatalogPage] = [:]
    var requested: [String?] = []

    func page(_ cursor: String?) throws -> RemoteCatalogPage {
        requested.append(cursor)
        guard let page = pages[cursor ?? "start"] else { throw URLError(.badServerResponse) }
        return page
    }
}

@MainActor
@Suite(.serialized, .timeLimit(.minutes(1)))
struct SeriesDownloadTests {
    private let provider = UUID()

    private func book(_ id: String, source: Book.BookSource = .plex, mediaType: AppMediaType = .audiobook, sequence: String? = nil) -> Book {
        var book = Book(id: id, ratingKey: id, title: id, source: source, mediaType: mediaType, ebookFormat: nil, providerId: provider, libraryId: "library")
        book.series = "Fixture Run"
        book.seriesSequence = sequence
        return book
    }

    @Test func aSeriesRunStartsOnlyMissingAndFailedBooksInReadingOrder() {
        let books = ["one", "two", "three", "four", "five", "two"].map { book($0) }
        let states: [String: SeriesDownloadState] = [
            "one": .downloaded, "two": .failed, "three": .active, "four": .unsupported, "five": .available,
        ]
        let targets = SeriesDownloadPolicy.targets(in: books) { states[$0.id] ?? .available }
        #expect(targets.map(\.id) == ["two", "five"])
    }

    @Test func aggregateStatusCountsEachBookOnceAndLeavesUnsupportedWorksOutOfTheTotal() {
        let books = ["one", "two", "three", "four", "five", "one"].map { book($0) }
        let states: [String: SeriesDownloadState] = [
            "one": .downloaded, "two": .failed, "three": .active, "four": .unsupported, "five": .available,
        ]
        let status = SeriesDownloadPolicy.status(
            of: books, state: { states[$0.id] ?? .available }, transferProgress: { $0.id == "three" ? 0.5 : 0 }
        )
        #expect(status == SeriesDownloadStatus(total: 4, downloaded: 1, active: 1, failed: 1, unsupported: 1, progress: 1.5 / 4))
        #expect(status.remaining == 2)
        #expect(!status.isComplete)
        #expect(SeriesDownloadPolicy.status(of: [], state: { _ in .available }, transferProgress: { _ in 0 }).isComplete == false)
    }

    @Test func unopenedSeriesBooksAppearAlongsideLocalProgress() async throws {
        let books = (1...127).map { index -> Book in
            var value = book(String(index), source: .silo, mediaType: .ebook, sequence: String(index))
            value.author = "Ada North"
            return value
        }
        var current = books[55]
        current.author = nil
        current.epubLocator = "chapter-8"
        current.ebookProgress = 0.43
        let walk = try await RemoteSeriesWalk.books { cursor in
            let start = cursor.flatMap(Int.init) ?? 0
            let end = min(books.count, start + 50)
            return RemoteCatalogPage(books: Array(books[start..<end]), nextCursor: end == books.count ? nil : String(end))
        }
        let shelf = LibraryEngine.mergingRelatedBooks([current], remote: walk.books)
        #expect(shelf.map(\.id) == books.map(\.id))
        let restored = try #require(shelf.first { $0.uniqueId == current.uniqueId })
        #expect(restored.author == "Ada North")
        #expect(restored.epubLocator == "chapter-8")
        #expect(restored.ebookProgress == 0.43)
    }

    @Test func aRemoteSeriesIsFollowedPastItsFirstPage() async throws {
        let script = SeriesPageScript()
        script.pages = [
            "start": RemoteCatalogPage(books: [book("one")], nextCursor: "b"),
            "b": RemoteCatalogPage(books: [book("two")], nextCursor: "c"),
            "c": RemoteCatalogPage(books: [book("three")], nextCursor: nil),
        ]
        let walk = try await RemoteSeriesWalk.books { try script.page($0) }
        #expect(walk.books.map(\.id) == ["one", "two", "three"])
        #expect(walk.isComplete)
        #expect(script.requested == [nil, "b", "c"])
    }

    @Test func aRepeatedCursorEndsTheWalkAndReportsItIncomplete() async throws {
        let script = SeriesPageScript()
        script.pages = [
            "start": RemoteCatalogPage(books: [book("one")], nextCursor: "b"),
            "b": RemoteCatalogPage(books: [book("two")], nextCursor: "b"),
        ]
        let walk = try await RemoteSeriesWalk.books { try script.page($0) }
        #expect(walk.books.map(\.id) == ["one", "two"])
        #expect(!walk.isComplete)
        #expect(script.requested == [nil, "b"])
    }

    @Test func aRestartedSnapshotReplacesEarlierRowsOnceThenStopsTheWalk() async throws {
        let script = SeriesPageScript()
        script.pages = [
            "start": RemoteCatalogPage(books: [book("stale")], nextCursor: "b"),
            "b": RemoteCatalogPage(books: [book("one")], nextCursor: "c", startsOver: true),
            "c": RemoteCatalogPage(books: [book("two")], nextCursor: nil),
        ]
        let restarted = try await RemoteSeriesWalk.books { try script.page($0) }
        #expect(restarted.books.map(\.id) == ["one", "two"])
        #expect(restarted.isComplete)

        script.pages["c"] = RemoteCatalogPage(books: [book("again")], nextCursor: "d", startsOver: true)
        let unstable = try await RemoteSeriesWalk.books { try script.page($0) }
        #expect(unstable.books.map(\.id) == ["one"])
        #expect(!unstable.isComplete)
    }

    @Test func aFailedPageSurfacesInsteadOfPassingForTheEndOfTheSeries() async {
        let script = SeriesPageScript()
        script.pages = ["start": RemoteCatalogPage(books: [book("one")], nextCursor: "missing")]
        await #expect(throws: URLError.self) {
            _ = try await RemoteSeriesWalk.books { try script.page($0) }
        }
    }

    @Test func mergedListingsKeepSeriesPositionAndArrivalOrderForTies() {
        let books = [
            book("third", sequence: "3"), book("first", sequence: "1"), book("unnumbered-a"),
            book("second", sequence: "2"), book("unnumbered-b"), book("first-edition", sequence: "1"),
        ]
        #expect(RemoteSeriesWalk.readingOrdered(books).map(\.id) == [
            "first", "first-edition", "second", "third", "unnumbered-a", "unnumbered-b",
        ])
    }

    @Test func engineStatusReflectsTheQueueSavedFilesAndUnsupportedWorks() async throws {
        let supported = ["queued", "failed", "paused", "completed", "untouched", "saved"].map { book($0) }
        let unsupported = [book("local", source: .local), book("comic-server-audio", source: .komga)]
        let statuses: [BookDownloadTask.DownloadStatus] = [.queued, .failed, .paused, .completed]
        let seeded = zip(supported, statuses).map { book, status -> BookDownloadTask in
            var task = BookDownloadTask.create(bookId: book.downloadKey, title: book.title, source: book.source)
            task.status = status
            return task
        }
        let fixture = try DownloadLifecycleFixture(queue: seeded)
        let engine = DownloadsEngine(profileSession: fixture.session, service: fixture.session.downloads, appState: fixture.session.appState)

        let status = engine.seriesDownloadStatus(for: supported + unsupported, downloadedIDs: [supported[5].uniqueId])
        #expect(status == SeriesDownloadStatus(total: 6, downloaded: 1, active: 1, failed: 1, unsupported: 2, progress: 1.0 / 6))
        #expect(status.remaining == 4)
        await fixture.close()
    }

    @Test func aRunWithNothingToStartFinishesAndKeepsItsListingNotice() async throws {
        let fixture = try DownloadLifecycleFixture()
        let engine = DownloadsEngine(profileSession: fixture.session, service: fixture.session.downloads, appState: fixture.session.appState)
        let local = book("local", source: .local)

        engine.downloadSeries(id: "series") { SeriesDownloadListing(books: [local], unreachedSources: ["Fixture Server"]) }
        #expect(engine.isListingSeries("series"))
        let deadline = ContinuousClock.now.advanced(by: .seconds(15))
        while engine.isSeriesDownloadRunning("series") {
            guard ContinuousClock.now < deadline else { throw URLError(.timedOut) }
            try await Task.sleep(for: .milliseconds(20))
        }
        #expect(engine.tasks.isEmpty)
        #expect(engine.listedSeriesBooks("series") == nil)
        #expect(engine.seriesDownloadNotice("series")?.contains("Fixture Server") == true)
        await fixture.close()
    }

    @Test func anInterruptedHandOffIsFollowedOrRetriedOnceWhileSeenOutcomesStayFinal() {
        func step(_ admissions: Int, downloaded: Bool = false, supported: Bool = true, _ status: BookDownloadTask.DownloadStatus?) -> SeriesDownloadStep {
            SeriesDownloadPolicy.step(admissions: admissions, isDownloaded: downloaded, isSupported: supported, taskStatus: status)
        }
        #expect(step(1, downloaded: true, nil) == .skip)
        #expect(step(0, supported: false, nil) == .skip)
        #expect(step(0, .downloading) == .skip)
        #expect(step(1, .downloading) == .awaitTransfer)
        #expect(step(1, .queued) == .awaitTransfer)
        #expect(step(0, .failed) == .download)
        #expect(step(0, .cancelled) == .download)
        #expect(step(1, .failed) == .download)
        #expect(step(1, nil) == .download)
        #expect(step(1, .cancelled) == .skip)
        #expect(step(SeriesDownloadPolicy.maxAdmissions, .failed) == .fail)
        #expect(step(SeriesDownloadPolicy.maxAdmissions, nil) == .fail)
    }

    @Test func savedBatchesKeepTheirOrderAcrossInstancesAndAnUnreadableFileIsSetAside() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let storage = ProfileStorageLocations(profileID: UUID().uuidString, documentsDirectory: root.appendingPathComponent("Documents"),
            applicationSupportDirectory: root.appendingPathComponent("Support"), cachesDirectory: root.appendingPathComponent("Caches"))
        let books = ["three", "one", "two"].map { book($0) }
        let store = SeriesDownloadQueueStore(storage: storage)
        #expect(!store.hasPendingBatches)

        try store.save(SeriesDownloadRecord(id: "a", entries: books.map { SeriesDownloadEntry(book: $0, isStored: true) }))
        try store.save(SeriesDownloadRecord(id: "b", entries: [SeriesDownloadEntry(book: books[0], isStored: false)], consecutiveFailures: 1))
        var reopened = try SeriesDownloadQueueStore(storage: storage).pendingBatches()
        #expect(reopened.map(\.id) == ["a", "b"])
        #expect(reopened[0].entries.map(\.bookId) == ["three", "one", "two"])
        #expect(reopened[0].entries.map(\.downloadKey) == books.map(\.downloadKey))
        #expect(reopened[1].consecutiveFailures == 1)

        try store.remove(id: "a")
        reopened = try SeriesDownloadQueueStore(storage: storage).pendingBatches()
        #expect(reopened.map(\.id) == ["b"])
        try store.remove(id: "b")
        let file = storage.applicationSupportDirectory.appendingPathComponent("Enve/Downloads/SeriesDownloadQueue.json")
        #expect(!FileManager.default.fileExists(atPath: file.path))

        try Data("not a queue".utf8).write(to: file)
        #expect(try SeriesDownloadQueueStore(storage: storage).pendingBatches().isEmpty)
        let names = try FileManager.default.contentsOfDirectory(atPath: file.deletingLastPathComponent().path)
        #expect(names.contains { $0.hasPrefix("SeriesDownloadQueue.corrupt-") })
    }

    @Test func aNewBatchIsSavedInReadingOrderBeforeItsFirstTransferStarts() async throws {
        let fixture = try DownloadLifecycleFixture()
        let gate = DownloadMetadataGate()
        let (first, second) = fixtureBooks(fixture, gate: gate)
        try await fixture.startNetwork()
        let engine = DownloadsEngine(profileSession: fixture.session, service: fixture.session.downloads, appState: fixture.session.appState)

        engine.downloadSeries(id: "series") { SeriesDownloadListing(books: [first, second]) }
        try await waitUntil { gate.entered }
        let saved = try SeriesDownloadQueueStore(storage: fixture.session.storage).pendingBatches()
        #expect(saved.first?.entries.map(\.uniqueId) == [first.uniqueId, second.uniqueId])
        #expect(saved.first?.entries.map(\.admissions) == [1, 0])
        #expect(saved.first?.entries.contains(where: \.isStored) == false)

        engine.stopSeriesDownload(id: "series")
        let admitted = try #require(fixture.session.downloads.activeTasks.first)
        fixture.session.downloads.cancel(taskId: admitted.id)
        gate.release()
        try await waitUntil { !fixture.session.downloads.tasks.contains(where: \.isActive) }
        await fixture.close()
    }

    @Test func entriesUseFingerprintsForAcquisitionUrls() throws {
        let url = "http://reader:fixture-password@example.test/acquire?token=fixture-ticket"
        let ebook = book(url, source: .opds, mediaType: .ebook)
        let entry = SeriesDownloadEntry(book: ebook, isStored: true)
        let encoded = try JSONEncoder().encode(entry)
        let json = try #require(String(data: encoded, encoding: .utf8))
        #expect(!json.contains("fixture-password"))
        #expect(!json.contains("fixture-ticket"))
        #expect(entry.identifies(ebook))
        #expect(!entry.identifies(book("an unrelated book", source: .opds, mediaType: .ebook)))
    }

    @Test func aRestoredBatchNeverDownloadsFromAReplacedConnection() async throws {
        let fixture = try DownloadLifecycleFixture()
        let (first, _) = fixtureBooks(fixture, gate: nil)
        let original = try #require(fixture.session.providerConnections.connections.first)
        let entry = SeriesDownloadEntry(
            book: first, isStored: false, sourceFingerprint: SeriesDownloadEntry.fingerprint(for: original)
        )
        try fixture.session.seriesDownloadQueue.save(SeriesDownloadRecord(id: "series", entries: [entry]))
        var replacement = original
        replacement.url = "http://127.0.0.1:2"
        fixture.session.providerConnections.connections = [replacement]
        let engine = DownloadsEngine(
            profileSession: fixture.session, service: fixture.session.downloads, appState: fixture.session.appState
        )

        engine.restoreSeriesDownloads()
        try await waitUntil { !engine.isSeriesDownloadRunning("series") }
        #expect(fixture.session.downloads.tasks.isEmpty)
        #expect(try fixture.session.seriesDownloadQueue.pendingBatches().isEmpty)
        await fixture.close()
    }

    @Test func aRestoredBatchSkipsRemovedBooksKeepsOrderAndStopLeavesTheAdmittedTransfer() async throws {
        let fixture = try DownloadLifecycleFixture()
        let gate = DownloadMetadataGate()
        let (first, second) = fixtureBooks(fixture, gate: gate)
        let connection = try #require(fixture.session.providerConnections.connections.first)
        let fingerprint = SeriesDownloadEntry.fingerprint(for: connection)
        let removed = Book(id: "fixture-removed", ratingKey: "fixture-removed", title: "Removed series fixture", source: .plex, providerId: first.providerId)
        for book in [first, second] { fixture.session.appState.libraryCache.hot.insert(book) }
        try fixture.session.seriesDownloadQueue.save(SeriesDownloadRecord(id: "series", entries: [
            SeriesDownloadEntry(book: removed, isStored: true, sourceFingerprint: fingerprint),
            SeriesDownloadEntry(book: first, isStored: false, sourceFingerprint: fingerprint),
            SeriesDownloadEntry(book: second, isStored: false, sourceFingerprint: fingerprint),
        ]))
        try await fixture.startNetwork()
        let engine = DownloadsEngine(profileSession: fixture.session, service: fixture.session.downloads, appState: fixture.session.appState)

        engine.restoreSeriesDownloads()
        #expect(engine.isSeriesDownloadRunning("series"))
        #expect(engine.listedSeriesBooks("series") == nil)
        try await waitUntil { gate.entered }
        #expect(fixture.session.downloads.tasks.map(\.bookId) == [first.downloadKey])
        let saved = try SeriesDownloadQueueStore(storage: fixture.session.storage).pendingBatches()
        #expect(saved.first?.entries.map(\.uniqueId) == [first.uniqueId, second.uniqueId])
        #expect(saved.first?.entries.map(\.admissions) == [1, 0])
        #expect(engine.seriesDownloadStatus(for: [first, second], downloadedIDs: []).active == 2)

        engine.stopSeriesDownload(id: "series")
        #expect(!engine.isSeriesDownloadRunning("series"))
        #expect(try SeriesDownloadQueueStore(storage: fixture.session.storage).pendingBatches().isEmpty)
        #expect(fixture.session.downloads.tasks.contains { $0.bookId == first.downloadKey && $0.isActive })

        let admitted = try #require(fixture.session.downloads.tasks.first { $0.bookId == first.downloadKey && $0.isActive })
        fixture.session.downloads.cancel(taskId: admitted.id)
        gate.release()
        try await waitUntil { !fixture.session.downloads.tasks.contains(where: \.isActive) }
        #expect(!fixture.session.downloads.tasks.contains { $0.bookId == second.downloadKey })
        await fixture.close()
    }

    @Test func aRestoredBatchCountsAnExhaustedHandOffAndStopsAtTheFailureLimit() async throws {
        let fixture = try DownloadLifecycleFixture()
        let (first, second) = fixtureBooks(fixture, gate: nil)
        let connection = try #require(fixture.session.providerConnections.connections.first)
        let fingerprint = SeriesDownloadEntry.fingerprint(for: connection)
        for book in [first, second] { fixture.session.appState.libraryCache.hot.insert(book) }
        var exhausted = SeriesDownloadEntry(book: first, isStored: false, sourceFingerprint: fingerprint)
        exhausted.admissions = SeriesDownloadPolicy.maxAdmissions
        try fixture.session.seriesDownloadQueue.save(SeriesDownloadRecord(
            id: "series",
            entries: [exhausted, SeriesDownloadEntry(book: second, isStored: false, sourceFingerprint: fingerprint)],
            consecutiveFailures: 2
        ))
        let engine = DownloadsEngine(profileSession: fixture.session, service: fixture.session.downloads, appState: fixture.session.appState)

        engine.restoreSeriesDownloads()
        try await waitUntil { !engine.isSeriesDownloadRunning("series") }
        #expect(engine.seriesDownloadNotice("series")?.contains("failed in a row") == true)
        #expect(fixture.session.downloads.tasks.isEmpty)
        #expect(try SeriesDownloadQueueStore(storage: fixture.session.storage).pendingBatches().isEmpty)
        await fixture.close()
    }

    private func fixtureBooks(_ fixture: DownloadLifecycleFixture, gate: DownloadMetadataGate?) -> (Book, Book) {
        let first = fixture.configure(gate: gate, urls: ["http://127.0.0.1:1/unused.mp3"])
        let second = Book(id: "fixture-second", ratingKey: "fixture-second", title: "Second series fixture", duration: 30,
            source: .plex,
            audioTracks: [AudioTrack(id: "0", index: 0, title: "Track", duration: 30, startOffset: 0)],
            providerId: first.providerId)
        return (first, second)
    }

    private func waitUntil(_ predicate: () -> Bool) async throws {
        let deadline = ContinuousClock.now.advanced(by: .seconds(15))
        while !predicate() {
            guard ContinuousClock.now < deadline else { throw URLError(.timedOut) }
            try await Task.sleep(for: .milliseconds(20))
        }
    }
}
