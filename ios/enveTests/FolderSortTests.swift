import Foundation
import SwiftData
import Testing
@testable import enve

@MainActor
struct FolderSortTests {
    @Test func fullPublicationDateAndDownloadOrder() async throws {
        let profile = try SyncTestProfile()
        let library = profile.session.engine.library
        let context = BookloreCatalogMapper.Context(providerId: UUID(), libraryId: "1", source: .booklore, serverURL: "https://books.example/")
        func book(_ id: Int, _ date: String) throws -> Book {
            let json = """
                {"id":\(id),"metadata":{"title":"Book \(id)","publishedDate":"\(date)"},"primaryFile":{"bookType":"EPUB"}}
                """
            let record = try JSONDecoder().decode(BookloreLegacyBook.self, from: Data(json.utf8))
            return BookloreCatalogMapper.book(from: record, context: context)
        }
        let late = try book(1, "2024-09-23")
        let early = try book(2, "2024-02-02")
        let unknown = try book(3, "")
        let year = try book(4, "2023")
        let books = [late, unknown, early, year]
        #expect(late.releaseDate != nil)
        #expect(BookRecord(from: late).toBook()?.releaseDate == late.releaseDate)
        #expect(library.folderBooks(books, options: .init(), dates: [:]).map(\.id) == books.map(\.id))
        var settings = FolderOptions(rules: [.init(field: .publication, direction: .ascending)])
        #expect(library.folderBooks(books, options: settings, dates: [:]).map(\.id) == ["4","2","1","3"])
        settings.rules[0].direction = .descending
        #expect(library.folderBooks(books, options: settings, dates: [:]).map(\.id) == ["1","2","4","3"])
        settings.rules = [.init(field: .download, direction: .descending), .init(field: .library(.title), direction: .ascending)]
        let dates = [early.uniqueId: Date(timeIntervalSince1970: 500), late.uniqueId: Date(timeIntervalSince1970: 100)]
        #expect(library.folderBooks(books, options: settings, dates: dates).map(\.id) == ["2","1","3","4"])
        settings.status = .finished
        #expect(library.folderBooks(books, options: settings, dates: dates).isEmpty)
        #expect(try JSONDecoder().decode(FolderOptions.self, from: JSONEncoder().encode(settings)) == settings)
        await profile.tearDown()
    }

    @Test func savedAudioHasDownloadDateEvenWithoutServerDates() async throws {
        let profile = try SyncTestProfile()
        let session = profile.session
        let audio = Book(id: "audio", title: "A", source: .booklore, backendId: "qa", providerId: UUID(), libraryId: "a")
        let url = session.localStorage.bookAudioDirectory(for: audio.downloadKey)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        try Data(repeating: 0, count: 110_000).write(to: url.appendingPathComponent("chapter_0.mp3"))
        session.localStorage.invalidateDownloadedIdsCache()
        let dates = await session.engine.downloads.folderDownloadDates([audio])
        #expect(dates[audio.uniqueId] != nil)
        try FileManager.default.removeItem(at: url)
        let removed = await session.engine.downloads.folderDownloadDates([audio])
        #expect(removed.isEmpty)
        await profile.tearDown()
    }

    @Test func migrateExistingBookWithoutLosingPosition() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let url = dir.appendingPathComponent("Library.sqlite")
        do {
            let schema = Schema(versionedSchema: BookStoreSchemaV3.self)
            let config = ModelConfiguration("BookStore", schema: schema, url: url, cloudKitDatabase: .none)
            let container = try ModelContainer(for: schema, configurations: [config])
            let record = BookStoreSchemaV3.BookRecord()
            record.title = "Migrated"
            record.epubLocator = "exact position"
            record.publishedYear = 2018
            record.currentTime = 742
            container.mainContext.insert(record)
            try container.mainContext.save()
        }
        let schema = Schema(versionedSchema: BookStoreSchemaV4.self)
        let config = ModelConfiguration("BookStore", schema: schema, url: url, cloudKitDatabase: .none)
        let container = try ModelContainer(for: schema, migrationPlan: BookStoreMigrationPlan.self, configurations: [config])
        let record = try #require(container.mainContext.fetch(FetchDescriptor<BookRecord>()).first)
        #expect(record.title == "Migrated")
        #expect(record.epubLocator == "exact position")
        #expect(record.currentTime == 742)
        #expect(record.publishedYear == 2018)
        #expect(record.releaseDate == nil)
    }
}
