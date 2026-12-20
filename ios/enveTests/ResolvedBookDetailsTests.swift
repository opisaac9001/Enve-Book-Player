import Foundation
import SwiftData
import Testing
@testable import enve

@MainActor
struct ResolvedBookDetailsTests {
    @Test func cacheKeepsFreshProgressAndEdits() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let seed = Book(id: "1", title: "Story", mediaType: .ebook, epubLocator: "first", ebookProgress: 0.2)
        var embedded = seed
        embedded.author = "A Writer"
        embedded.description = "From the EPUB"
        let external = OpenLibraryMetadataLayer(publishedYear: 2024, coverUrl: "https://covers.openlibrary.org/b/id/4.jpg", subjects: ["Fantasy"])
        let cache = ResolvedBookDetails(book: embedded, external: external)
        let path = ResolvedBookDetails.location(for: seed, in: root)
        await cache.save(path)
        let loaded = try #require(await ResolvedBookDetails.load(path))
        var live = seed
        live.description = "My edit"
        live.epubLocator = "later"
        live.ebookProgress = 0.81
        let result = loaded.applying(to: live, includeExternal: true)
        #expect(result.description == "My edit")
        #expect(result.author == "A Writer")
        #expect(result.ebookProgress == 0.81)
        #expect(result.epubLocator == "later")
        #expect(result.genres == ["Fantasy"])
        #expect(result.thumb == external.coverUrl)
        #expect(loaded.applying(to: live, includeExternal: false).publishedYear == nil)
        live.providerId = UUID()
        #expect(path != ResolvedBookDetails.location(for: live, in: root))
        await ResolvedBookDetails(book: embedded, external: nil, saved: .distantPast).save(path)
        #expect(await ResolvedBookDetails.load(path) == nil)
    }

    @Test func catalogMatchRequiresIdentity() {
        var book = Book(id: "a", title: "The Story", author: "A. Writer")
        #expect(book.matchesCatalogEntry(title: "the story", authors: ["A Writer"], identifiers: []))
        #expect(!book.matchesCatalogEntry(title: "the story", authors: ["B Writer"], identifiers: []))
        book.isbn = "978-0-306-40615-7"
        #expect(!book.matchesCatalogEntry(title: book.title, authors: ["A Writer"], identifiers: ["9781234567890"]))
        #expect(book.matchesCatalogEntry(title: nil, authors: nil, identifiers: ["9780306406157"]))
    }

    @Test func partialPageIsRetainedAndMarkedIncomplete() async throws {
        let book = Book(id: "a", title: "A")
        let page = try await RemoteSeriesWalk.books(keepingPartialResults: true) { cursor in
            if cursor != nil { throw URLError(.timedOut) }
            return RemoteCatalogPage(books: [book], nextCursor: "more")
        }
        #expect(page.books == [book])
        #expect(!page.isComplete)
    }

    @Test func numberedSeriesOnlyReturnsItsOwnVolumes() async throws {
        let schema = Schema(versionedSchema: BookStoreSchemaV2.self)
        let config = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let store = SwiftDataBookStore(container: try ModelContainer(for: schema, configurations: [config]))
        let books = ["Series 10", "Series 10, Book 2", "Series 100", "Series 995"].enumerated().map { index, name in
            Book(id: String(index), title: "Book \(index)", series: name, seriesNumber: index + 1)
        }
        await store.upsertBooks(books)
        let matches = await store.books(inSeries: "Series 10")
        #expect(matches.map(\.id) == ["0", "1"])
    }

    @Test func seriesGapsIgnoreLargeJumpsAndFractionalVolumes() {
        let books = [2, 2, 4, 2000, 2002].map { (number: Int) in
            Book(id: String(number), title: "Book \(number)", seriesNumber: number)
        }
        var extra = Book(id: "extra", title: "Extra")
        extra.seriesSequence = "3⅔"
        #expect(SeriesVolume.missingNumbers(in: books + [extra]) == [1, 3, 2001])
        #expect(SeriesVolume.parse("Book 3⅔") == 3 + 2.0 / 3)
        #expect(SeriesVolume.parse("⅞") == 0.875)
        #expect(SeriesVolume.parse("3 1⁄2") == 3.5)
        #expect(SeriesVolume.parse("2,5") == 2.5)
    }

    @Test func authorShelvesPreserveStandaloneAndFractionalOrder() {
        let books = ["10", "2.5", "2", ""].map { number in
            var book = Book(id: number, title: "Volume \(number)", author: "A Writer")
            if !number.isEmpty {
                book.series = "Stories"
                book.seriesSequence = number
            }
            return book
        }
        let shelves = SeriesShelfSection.sections(TitleGrouping.groups(books))
        #expect(shelves.map(\.seriesName) == ["Stories", nil])
        #expect(shelves.first?.groups.map(\.representative.id) == ["2", "2.5", "10"])
        #expect(SeriesVolume.parse("3 1/2") == 3.5)
    }
}
