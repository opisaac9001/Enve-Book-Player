#if os(iOS)
import Foundation
import SwiftData
import Testing

@testable import enve

@MainActor
struct WidgetBookTests {
    private let books = ["a", "b", "c"].map {
        WidgetBook(id: $0, title: $0, author: "", isReader: $0 == "a", progress: 0.4, remaining: nil, isPlaying: false)
    }

    @Test func automaticAndPinnedPlacementsAreIndependent() {
        #expect(WidgetBook.selection(from: books, pin: nil, limit: 1) == [books[0]])
        #expect(WidgetBook.selection(from: books, pin: "c", limit: 1) == [books[2]])
        #expect(WidgetBook.selection(from: books, pin: "b", limit: 3).map(\.id) == ["b", "a", "c"])
        #expect(WidgetBook.selection(from: [], pin: nil, limit: 3).isEmpty)
    }

    @Test func nextUpFollowsTheOpenBookAndSkipsFinishedTitles() {
        #expect(WidgetBook.nextUpID(in: books) == nil)
        var shelf = books
        shelf[0].isCurrent = true
        shelf[1].progress = 1
        #expect(WidgetBook.nextUpID(in: shelf) == "c")
        shelf[2].progress = 0.995
        #expect(WidgetBook.nextUpID(in: shelf) == nil)
        #expect(WidgetBook.nextUpID(in: []) == nil)
    }

    @Test func journalSnapshotsAreOptInAndBoundToOneLocalDay() throws {
        #expect(BookshelfConfiguration().content == .shelf)
        var pacific = Calendar(identifier: .buddhist)
        pacific.timeZone = try #require(TimeZone(identifier: "America/Los_Angeles"))
        var tokyo = Calendar(identifier: .gregorian)
        tokyo.timeZone = try #require(TimeZone(identifier: "Asia/Tokyo"))
        let instant = try #require(ISO8601DateFormatter().date(from: "2026-11-15T01:00:00Z"))
        #expect(WidgetJournalSnapshot.dayKey(for: instant, calendar: pacific) == "2026-11-14")
        #expect(WidgetJournalSnapshot.dayKey(for: instant, calendar: tokyo) == "2026-11-15")
        #expect(WidgetJournalSnapshot.dayKey(for: instant, calendar: pacific) == ReadingGoalStore.dayKey(for: instant, calendar: pacific))

        let snapshot = WidgetJournalSnapshot(
            profile: WidgetBookRouter.key(type: "profile", uniqueID: FamilyProfile.ownerID), dayKey: "2026-11-14",
            goal: WidgetJournalSnapshot.Goal(title: "Today’s reading goal", completedMinutes: 30, targetMinutes: 20, streak: 2, isPaused: false)
        )
        #expect(snapshot.goal?.fraction == 1)
        #expect(snapshot.highlight == nil)
        #expect(!snapshot.profile.contains(FamilyProfile.ownerID))
        let decoded = try JSONDecoder().decode(WidgetJournalSnapshot.self, from: JSONEncoder().encode(snapshot))
        #expect(decoded == snapshot)
    }

    @Test func deletedPinsNeverResolveToADifferentTitle() async throws {
        let key = UUID().uuidString
        let choice = try await WidgetBookQuery().entities(for: [key])
        #expect(choice.first?.id == key)
        let selected = WidgetBook.selection(from: books, pin: choice.first?.id, limit: 1)
        #expect(selected.isEmpty)
    }

    @Test func routingKeyIsOpaqueAndSpecificToSourceAndFormat() {
        let provider = UUID()
        let book = Book(id: "local/private title", title: "Test", providerId: provider)
        let other = Book(id: book.id, title: book.title)
        let reader = Book(id: book.id, title: book.title, mediaType: .ebook, providerId: provider)
        let renamed = Book(id: book.id, title: "Renamed", progress: 0.5, providerId: provider)
        let id = WidgetBookRouter.key(for: book)
        #expect(id.count == 64)
        #expect(id.allSatisfy { $0.isHexDigit })
        #expect(id == WidgetBookRouter.key(for: renamed))
        #expect(id != WidgetBookRouter.key(for: reader))
        #expect(id != WidgetBookRouter.key(for: other))
    }

    @Test func librarySearchResolvesNonRecentPinsAndRespectsVisibility() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let config = ModelConfiguration(url: directory.appendingPathComponent("library.sqlite"), cloudKitDatabase: .none)
        let container = try ModelContainer(for: BookRecord.self, configurations: config)
        let context = container.mainContext
        let first = Book(id: "one", title: "Écho", author: "Rin Wells", narrator: "Mel Lee", duration: 3600)
        let second = Book(id: "two", title: first.title, author: first.author, mediaType: .ebook)
        let record = BookRecord(from: first)
        record.series = "Night Sky"
        record.libraryName = "West"
        let hidden = BookRecord(from: Book(id: "hidden", title: "Private"))
        hidden.isHidden = true
        let deleted = BookRecord(from: Book(id: "deleted", title: "Removed"))
        deleted.isDeleted = true
        let episode = BookRecord(from: Book(id: "podcast", title: "Episode", isPodcastEpisode: true))
        for item in [record, BookRecord(from: second), hidden, deleted, episode] { context.insert(item) }
        context.insert(BookRecord(from: Book(id: "exact", title: "A")))
        for i in 0..<115 { context.insert(BookRecord(from: Book(id: "n\(i)", title: "A \(i)"))) }
        try context.save()
        let store = SwiftDataBookStore(container: container)
        let worker = await store.makeBackgroundWorker()
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: url) }
        let catalog = WidgetCatalog(url: url)
        try await worker.writeWidgetCatalog(to: url, reading: true)
        let audio = WidgetBookRouter.key(for: first)
        let ebook = WidgetBookRouter.key(for: second)
        #expect(catalog.search("").count == 100)
        #expect(catalog.search("a").first?.title == "A")
        #expect(catalog.search("echo Rin").count == 2)
        #expect(catalog.search("mel sky West").map(\.id) == [audio])
        #expect(catalog.search("Removed").isEmpty)
        #expect(catalog.search("Private").isEmpty)
        #expect(catalog.search("Episode").isEmpty)
        #expect(catalog.search("' OR 1=1 --").isEmpty)
        #expect(WidgetBook.selection(from: books, pin: ebook, limit: 2, catalog: catalog).map(\.id) == [ebook, "a"])
        let resolved = try await worker.widgetBook(id: ebook, stableID: nil, title: second.title)
        #expect(resolved?.uniqueId == second.uniqueId)
        let absent = try await worker.widgetBook(id: "deleted", stableID: nil, title: second.title)
        #expect(absent == nil)
        try FileManager.default.removeItem(at: url)
        try await worker.writeWidgetCatalog(to: url, reading: false)
        #expect(catalog.book(id: ebook) == nil)
        #expect(catalog.book(id: audio)?.title == first.title)
    }

    @Test func coverLinkContainsOnlyTheWidgetKey() throws {
        let link = try #require(books[0].link)
        #expect(link.absoluteString == "enve-book://widget/a")
        #expect(try JSONDecoder().decode([WidgetBook].self, from: JSONEncoder().encode(books)) == books)
    }
}
#endif
