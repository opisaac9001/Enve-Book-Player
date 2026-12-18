import Foundation
import SwiftData
import Testing

@testable import enve

@MainActor
struct BookStoreRepositoryContractTests {
    @Test func backgroundReadFetchesOutsideTheMainThread() async throws {
        let store = try makeStore()
        await store.upsertBooks([makeBook()])

        let count = await store.readInBackground("background read test", fallback: nil) { context -> Int? in
            #expect(!Thread.isMainThread)
            return try context.fetchCount(FetchDescriptor<BookRecord>())
        }
        #expect(count == 1)
    }

    @Test func rediscoverPagesPreserveProgressAndExcludeDeletedBooks() async throws {
        let store = try makeStore()
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        var books = (0..<23).map { index in
            var book = makeBook(id: String(format: "book-%02d", index), source: .silo)
            book.title = "Book \(index)"
            book.mediaType = .ebook
            book.addedAt = now.addingTimeInterval(-45 * 86400)
            book.description = String(repeating: "Large metadata payload. ", count: 2000)
            return book
        }
        books[0].isFinished = true
        books[0].series = "Across Pages"
        books[0].seriesSequence = "1"
        books[22].series = "Across Pages"
        books[22].seriesSequence = "2"
        await store.upsertBooks(books)
        await store.setHidden(true, stableId: books[0].stableId)
        await store.setDeleted(true, stableId: books[1].stableId)

        var candidates: [RediscoverPolicy.Candidate] = []
        var cursor: String?
        var pageCounts: [Int] = []
        while true {
            let page = await store.rediscoverCandidates(after: cursor, limit: 7)
            guard let last = page.last else { break }
            pageCounts.append(page.count)
            candidates.append(contentsOf: page)
            cursor = last.uniqueId
        }

        #expect(pageCounts == [7, 7, 7, 1])
        #expect(Set(candidates.map(\.stableId)) == Set(books.filter { $0.id != books[1].id }.map(\.stableId)))
        #expect(candidates.first { $0.stableId == books[0].stableId }?.completed == true)
        let selections = RediscoverPolicy.selections(from: candidates, now: now, calendar: .current)
        #expect(selections.first?.id == books[22].stableId)
        #expect(selections.first?.reason == .nextInSeries)
        let selected = await store.booksByStableIds(Set(selections.map(\.id)))
        #expect(selected[books[22].stableId]?.description == books[22].description)
    }

    @Test func queryAndWriteFacetsShareOneAuthoritativeStore() async throws {
        let store = try makeStore()
        let querying: any BookQuerying = store
        let writing: any BookWriting = store
        let book = makeBook()

        await writing.upsertBooks([book])

        #expect(await querying.book(uniqueId: book.uniqueId)?.stableId == book.stableId)
        #expect(await querying.bookCount() == 1)
        #expect(await querying.allBookUniqueIds() == [book.uniqueId])
    }

    @Test func progressFacetRoundTripsAuthoritativeProgress() async throws {
        let store = try makeStore()
        let writing: any BookWriting = store
        let progress: any ProgressRepository = store
        let book = makeBook()
        let observedAt = Date(timeIntervalSince1970: 500)
        await writing.upsertBooks([book])

        await progress.upsertProgress(
            bookUniqueId: book.uniqueId,
            stableId: book.stableId,
            currentTime: 120,
            duration: 600,
            ebookProgress: nil,
            epubLocator: nil,
            isFinished: false,
            lastUpdate: observedAt,
            hideFromContinue: false,
            preserveEbookPosition: false
        )

        let snapshot = await progress.progress(forBookUniqueId: book.uniqueId)
        #expect(snapshot?.currentTime == 120)
        #expect(snapshot?.duration == 600)
        #expect(snapshot?.lastUpdate == observedAt)
    }

    @Test func ebookProgressUpdateMirrorsExactLocatorIntoProgressFacet() async throws {
        let store = try makeStore()
        let writing: any BookWriting = store
        let progress: any ProgressRepository = store
        var book = makeBook()
        book.mediaType = .ebook
        book.lastUpdate = Date(timeIntervalSince1970: 100)
        let locator = #"{"href":"OEBPS/c11.xhtml","locations":{"totalProgression":0.0034722222222222225,"progression":0.5,"enveSourceEngine":"readium","position":6},"type":"application/xhtml+xml"}"#
        let observedAt = Date(timeIntervalSince1970: 700)
        await writing.upsertBooks([book])

        await progress.updateEbookProgress(
            uniqueId: book.uniqueId,
            ebookProgress: 0.0034722222222222225,
            epubLocator: locator,
            isFinished: false,
            lastUpdate: observedAt
        )

        let snapshot = await progress.progress(forBookUniqueId: book.uniqueId)
        #expect(snapshot?.ebookProgress == 0.0034722222222222225)
        #expect(snapshot?.epubLocator == locator)
        #expect(snapshot?.lastUpdate == observedAt)
        #expect(await store.book(uniqueId: book.uniqueId)?.epubLocator == locator)
    }

    @Test func ebookBookSnapshotUpsertMirrorsExactLocatorIntoProgressFacet() async throws {
        let store = try makeStore()
        let writing: any BookWriting = store
        let progress: any ProgressRepository = store
        var book = makeBook()
        book.mediaType = .ebook
        book.ebookProgress = 0.4753787878787879
        book.currentTime = 21.392045454545457
        book.duration = 45
        book.lastUpdate = Date(timeIntervalSince1970: 900)
        let locator = #"{"href":"OEBPS/c2AA.xhtml","locations":{"enveSourceEngine":"readium","progression":0.9375,"totalProgression":0.4753787878787879,"position":754},"type":"application/xhtml+xml"}"#
        book.epubLocator = locator

        await writing.upsertBooks([book])

        let snapshot = await progress.progress(forBookUniqueId: book.uniqueId)
        #expect(snapshot?.ebookProgress == book.ebookProgress)
        #expect(snapshot?.epubLocator == locator)
        #expect(snapshot?.currentTime == book.currentTime)
        #expect(snapshot?.duration == book.duration)
        #expect(snapshot?.lastUpdate == book.lastUpdate)
    }

    @Test func readerArtifactFacetRoundTripsIndependentArtifacts() async throws {
        let store = try makeStore()
        let artifacts: any ReaderArtifactRepository = store
        let bookmark = Bookmark(bookId: "book-1", position: 42, title: "Mark", mediaType: .audiobook)
        let annotation = ReaderAnnotation(bookId: "book-1", position: 0.5, text: "Note")

        await artifacts.upsertBookmark(bookmark, bookStableId: "stable-1")
        await artifacts.upsertAnnotation(annotation, bookStableId: "stable-1")
        await artifacts.cacheChapters(
            [Chapter(id: "chapter-1", start: 0, end: 60, title: "One", index: 0)],
            forBookStableId: "stable-1"
        )

        #expect(await artifacts.bookmarks(forBookStableId: "stable-1").map(\.id) == [bookmark.id])
        #expect(await artifacts.annotations(forBookStableId: "stable-1").map(\.id) == [annotation.id])
        #expect(await artifacts.cachedChapters(forBookStableId: "stable-1")?.map(\.id) == ["chapter-1"])
        #expect(await store.readerArtifactBookStableIds() == ["stable-1"])
    }

    @Test func optimizedLibraryProjectionsReturnOnlyRelevantRows() async throws {
        let store = try makeStore()
        var downloaded = makeBook()
        downloaded.isFinished = true
        downloaded.lastUpdate = Date(timeIntervalSince1970: 1_000)

        let other = Book(
            id: "book-2",
            title: "Other Book",
            source: .local,
            backendId: "unit",
            providerId: downloaded.providerId,
            libraryId: "library-1"
        )
        await store.upsertBooks([downloaded, other])

        let storageKey = LocalStorageManager.sanitizedId(for: downloaded.downloadKey)
        let downloadedBooks = await store.downloadedAudiobooks(storageKeys: [storageKey])
        #expect(downloadedBooks.map(\.stableId) == [downloaded.stableId])

        let finished = await store.finishedBookSummaries()
        #expect(finished == [FinishedBookSummary(
            stableId: downloaded.stableId,
            mediaType: .audiobook,
            lastUpdate: downloaded.lastUpdate
        )])

        let slices = await store.bookStatisticsSlices()
        #expect(Set(slices.map(\.id)) == [downloaded.id, other.id])
        #expect(slices.first(where: { $0.id == downloaded.id })?.progress == 1)
    }

    @Test func seriesAggregatesScopeToTheSourceInsteadOfASample() async throws {
        let store = try makeStore()
        let abs = UUID()
        let komga = UUID()
        func book(_ id: String, series: String, provider: UUID, library: String) -> Book {
            var book = Book(
                id: id,
                title: id,
                source: .audiobookshelf,
                backendId: "unit",
                providerId: provider,
                libraryId: library
            )
            book.series = series
            book.mediaType = .ebook
            return book
        }
        await store.upsertBooks([
            book("a1", series: "Gutenberg", provider: abs, library: "books"),
            book("a2", series: "Gutenberg", provider: abs, library: "books"),
            book("a3", series: "Austen", provider: abs, library: "classics"),
            book("k1", series: "Comics", provider: komga, library: "books"),
        ])

        let connection = await store.browseSeriesAggregates(mediaType: "ebook", providerId: abs, libraryId: nil)
        let library = await store.browseSeriesAggregates(mediaType: "ebook", providerId: abs, libraryId: "classics")

        #expect(Dictionary(uniqueKeysWithValues: connection.map { ($0.name, $0.bookCount) }) == ["Gutenberg": 2, "Austen": 1])
        #expect(library.map(\.name) == ["Austen"])
    }

    @Test func continueShelvesExcludeGrimmoryUnreadAndAbandonedCachedProgress() async throws {
        let store = try makeStore()
        var books: [Book] = []
        for mediaType in [AppMediaType.ebook, .audiobook] {
            for status in ["UNREAD", "ABANDONED", "READ", "READING", "RE_READING", "IN_PROGRESS"] {
                var book = makeBook(id: "\(mediaType.rawValue)-\(status)", source: .booklore)
                book.mediaType = mediaType
                book.ebookProgress = 0.3
                book.currentTime = 30
                book.serverReadStatus = status
                books.append(book)
            }
        }
        await store.upsertBooks(books)

        let reading = await store.continueReadingBooks(limit: 20)
        let listening = await store.continueListeningBooks(limit: 20)
        #expect(Set(reading.compactMap(\.serverReadStatus)) == ["READING", "RE_READING", "IN_PROGRESS"])
        #expect(Set(listening.compactMap(\.serverReadStatus)) == ["READING", "RE_READING", "IN_PROGRESS"])
    }

    @Test func zeroProgressDoesNotConsumeContinueReadingLimit() async throws {
        let store = try makeStore()
        var started = makeBook()
        started.mediaType = .ebook
        started.ebookProgress = 0.3
        started.lastUpdate = Date(timeIntervalSince1970: 100)
        var untouched = makeBook(id: "untouched")
        untouched.mediaType = .ebook
        untouched.ebookProgress = 0
        untouched.lastUpdate = Date(timeIntervalSince1970: 200)
        await store.upsertBooks([started, untouched])

        #expect(await store.continueReadingBooks(limit: 1).map(\.id) == [started.id])
    }

    private func makeStore() throws -> SwiftDataBookStore {
        let schema = Schema(versionedSchema: BookStoreSchemaV2.self)
        let config = ModelConfiguration(
            "BookStoreContractTests-\(UUID().uuidString)",
            schema: schema,
            isStoredInMemoryOnly: true,
            cloudKitDatabase: .none
        )
        return SwiftDataBookStore(
            container: try ModelContainer(for: schema, configurations: [config])
        )
    }

    private func makeBook(id: String = "book-1", source: Book.BookSource = .local) -> Book {
        Book(
            id: id,
            title: "Repository Contract",
            source: source,
            backendId: "unit",
            providerId: UUID(uuidString: "037F7AEC-8674-481B-AE53-8F93B92B9401")!,
            libraryId: "library-1"
        )
    }
}
