import Foundation
import Testing
import SwiftData

@testable import enve

@MainActor
struct BookOrbitMixedFormatTests {
    private static func detail(audioPrimary: Bool = true, overlay: Bool = true) -> String {
        """
        {"id":41,"libraryId":1,"title":"Mixed formats","files":[
          {"id":410,"format":"mp3","role":"\(audioPrimary ? "primary" : "content")","durationSeconds":120},
          {"id":411,"format":"epub","role":"\(audioPrimary ? "content" : "primary")"},
          {"id":412,"format":"epub","role":"content","mediaOverlay":{"available":\(overlay),"durationSeconds":120}},
          {"id":413,"format":"epub","role":"supplementary","mediaOverlay":{"available":true}}
        ],"readStatus":{"status":"reading","updatedAt":"2026-12-01T12:00:00Z"},"readingProgress":75}
        """
    }

    private static func page(_ item: String) -> String {
        "{\"items\":[\(item)],\"total\":1,\"page\":0,\"size\":200}"
    }

    @Test(arguments: [true, false])
    func mixedCatalogKeepsAudioIdentityAndLinksNarratedEbook(audioPrimary: Bool) async throws {
        let fixture = BookOrbitFixtureServer([.init(status: 200, json: Self.page(Self.detail(audioPrimary: audioPrimary)))])
        defer { fixture.close() }
        let source = try await fixture.provider.makeCatalogBatchSource(libraryId: "1", resumeAfter: nil, expectedSnapshotIdentifier: nil)
        let batch = try #require(await source.next())
        #expect(batch.totalCount == 1)
        #expect(batch.completesSnapshot)
        #expect(try await source.next() == nil)
        let audio = try #require(batch.books.first { $0.mediaType == .audiobook })
        let ebook = try #require(batch.books.first { $0.mediaType == .ebook })
        #expect(batch.books.count == 2)
        #expect(audio.id == "41")
        #expect(ebook.id == "41_ebook_412")
        #expect(ebook.audioFileIno == "412")
        #expect(ebook.audioTracks == nil)
        #expect(ebook.audioFileInos == nil)
        #expect(ebook.duration == nil)
        #expect(ebook.ebookProgress == nil)
        #expect(ebook.epub3Features?.hasMediaOverlay == true)
        #expect(audio.epub3Features == nil)
        #expect(audio.audioFileInos == ["410"])
        #expect(ebook.linkedAudiobookStableId == audio.stableId)
        #expect(audio.linkedAudiobookStableId == ebook.stableId)
        #expect(audio.ebookStorageID != ebook.ebookStorageID)
    }

    @Test func detailAndProgressUseTheSelectedNarratedFile() async throws {
        let fixture = BookOrbitFixtureServer([
            .init(status: 200, json: Self.detail(audioPrimary: false)),
            .init(status: 204, json: ""),
            .init(status: 200, json: "{\"percentage\":23,\"cfi\":\"epubcfi(/6/2!/4/2:0)\"}"),
            .init(status: 204, json: ""),
            .init(status: 204, json: ""),
            .init(status: 204, json: ""),
        ])
        defer { fixture.close() }
        let ebook = try await fixture.provider.fetchFullBookDetails(bookId: "41_ebook_412", libraryId: "1")
        #expect(ebook.id == "41_ebook_412" && ebook.mediaType == .ebook)
        #expect(ebook.audioFileIno == "412")
        #expect(ebook.epub3Features?.hasMediaOverlay == true)
        try await fixture.provider.updateEbookProgress(for: ebook, progress: 0.23, epubLocator: nil)
        let progress = try #require(await fixture.provider.fetchEbookProgress(for: ebook))
        #expect(progress.progress == 0.23)
        try await fixture.provider.updateReadStatus(for: ebook, status: .reading)
        try await fixture.provider.updatePersonalRating(for: ebook, rating: 4)
        try await fixture.provider.addBooks(["41", "41_ebook_412"], toCollection: "7")
        #expect(fixture.requests.map { $0.url!.path } == [
            "/api/v1/books/41", "/api/v1/books/files/412/progress", "/api/v1/books/files/412/progress",
            "/api/v1/books/41/status", "/api/v1/books/bulk-set-rating", "/api/v1/collections/7/books",
        ])
        #expect(try fixture.jsonBody(4)["bookIds"] as? [Int] == [41])
        #expect(try fixture.jsonBody(5)["bookIds"] as? [Int] == [41])
    }

    @Test func plainEbookFallbackExcludesSupplementaryFiles() async throws {
        let fixture = BookOrbitFixtureServer([.init(status: 200, json: Self.detail(audioPrimary: false, overlay: false))])
        defer { fixture.close() }
        let ebook = try await fixture.provider.fetchFullBookDetails(bookId: "41_ebook_411", libraryId: "1")
        #expect(ebook.audioFileIno == "411")
        #expect(ebook.epub3Features == nil)
    }

    @Test func ebookOnlyKeepsItsOriginalIdentityAndRecognizesNarration() async throws {
        let item = """
        {"id":42,"files":[{"id":420,"format":"epub","role":"primary","mediaOverlay":{"available":true}}]}
        """
        let fixture = BookOrbitFixtureServer([.init(status: 200, json: Self.page(item))])
        defer { fixture.close() }
        let books = try await fixture.provider.fetchBooks(libraryId: "1")
        #expect(books.count == 1)
        #expect(books.first?.id == "42")
        #expect(books.first?.epub3Features?.hasMediaOverlay == true)
        #expect(books.first?.linkedAudiobookStableId == nil)
    }

    @Test func activityKeepsReadingAndListeningPositionsSeparate() async throws {
        let fixture = BookOrbitFixtureServer([
            .init(status: 200, json: "[{\"id\":1,\"name\":\"Fixture\"}]"),
            .init(status: 200, json: Self.page(Self.detail())),
            .init(status: 200, json: "{\"assetId\":\"410\",\"positionMs\":90000,\"percentage\":75,\"revision\":1,\"manifestRevision\":\"v1\"}"),
            .init(status: 200, json: "{\"percentage\":23,\"cfi\":\"epubcfi(/6/2!/4/2:0)\",\"textUpdatedAt\":\"2026-12-01T11:00:00Z\"}"),
        ])
        defer { fixture.close() }
        let records = try await fixture.provider.fetchActivitySnapshot()
        #expect(records.map(\.bookId) == ["41", "41_ebook_412"])
        #expect(records.map(\.progress) == [0.75, 0.23])
        #expect(records[0].epubCFI == nil)
        #expect(records[1].epubCFI == "epubcfi(/6/2!/4/2:0)")
        #expect(records[1].updatedAt == ISO8601Timestamp.parse("2026-12-01T11:00:00Z"))
    }

    @Test func collectionExpansionDoesNotChangeServerPaginationOrSavedMembership() async throws {
        let collection = """
        [{"id":7,"name":"Enve Favorites","syncToKobo":false,"displayOrder":0,"bookCount":1,"isOwner":true}]
        """
        let fixture = BookOrbitFixtureServer([
            .init(status: 200, json: collection),
            .init(status: 200, json: Self.page(Self.detail())),
            .init(status: 200, json: Self.page(Self.detail())),
        ])
        defer { fixture.close() }
        let saved = try await fixture.provider.fetchSavedBookIDs(libraryIds: ["1"])
        #expect(saved[.favorites] == ["41", "41_ebook_412"])
        let scope = try await fixture.provider.fetchSmartScopeBooks(scopeId: 1, query: .init())
        #expect(scope.books.map(\.id) == ["41", "41_ebook_412"])
        #expect(scope.total == 1 && !scope.hasMore)
    }

    @Test func historyAndBookmarksStayWithTheirMedia() async throws {
        let sessions = """
        {"items":[
          {"id":1,"bookFileId":410,"format":"mp3","startedAt":"2026-12-01T11:00:00Z","endedAt":"2026-12-01T11:01:00Z","durationSeconds":60},
          {"id":2,"bookFileId":412,"format":"epub","startedAt":"2026-12-01T11:02:00Z","endedAt":"2026-12-01T11:03:00Z","durationSeconds":60},
          {"id":3,"bookFileId":412,"format":"epub","startedAt":"2026-12-01T11:02:00Z","endedAt":"2026-12-01T11:03:00Z","durationSeconds":\(Int.min)}
        ],"total":3,"page":1,"pageSize":100}
        """
        let bookmarks = """
        [{"id":1,"title":"Audio bookmark","positionSeconds":30,"createdAt":"2026-12-01T11:00:00Z"},
         {"id":2,"title":"Text bookmark","cfi":"epubcfi(/6/2!/4/2:0)","createdAt":"2026-12-01T11:00:00Z"}]
        """
        let fixture = BookOrbitFixtureServer([
            .init(status: 200, json: Self.page(Self.detail())),
            .init(status: 200, json: sessions), .init(status: 200, json: sessions),
            .init(status: 200, json: bookmarks), .init(status: 200, json: bookmarks),
        ])
        defer { fixture.close() }
        let books = try await fixture.provider.fetchBooks(libraryId: "1")
        #expect(try await fixture.provider.fetchReadingSessions(for: books[0]).map(\.id) == [1])
        #expect(try await fixture.provider.fetchReadingSessions(for: books[1]).map(\.id) == [2])
        #expect(try await fixture.provider.fetchReaderBookmarks(for: books[0]).map(\.id) == [1])
        #expect(try await fixture.provider.fetchReaderBookmarks(for: books[1]).map(\.id) == [2])
    }
    @Test func selectedFileKeepsItsIdentityWhenAnotherNarratedFileAppears() async throws {
        let fixture = BookOrbitFixtureServer([
            .init(status: 200, json: Self.detail()),
            .init(status: 200, json: Self.detail()),
        ])
        defer { fixture.close() }
        let plain = try await fixture.provider.fetchFullBookDetails(bookId: "41_ebook_411", libraryId: "1")
        let narrated = try await fixture.provider.fetchFullBookDetails(bookId: "41_ebook_412", libraryId: "1")
        #expect(plain.audioFileIno == "411" && plain.epub3Features == nil)
        #expect(plain.ebookStorageID != narrated.ebookStorageID)
    }

    @Test(arguments: [200, 204, 404, 0])
    func absentFileProgressDoesNotBorrowAudiobookPosition(status: Int) async throws {
        let fixture = BookOrbitFixtureServer([
            .init(status: 200, json: "[{\"id\":1,\"name\":\"Fixture\"}]"),
            .init(status: 200, json: Self.page(Self.detail())),
            .init(status: 200, json: "null"),
            .init(status: status == 0 ? 200 : status, json: status == 0 ? "{\"percentage\":0,\"cfi\":null,\"textUpdatedAt\":null}" : (status == 200 ? "null" : "")),
        ])
        defer { fixture.close() }
        let records = try await fixture.provider.fetchActivitySnapshot()
        #expect(records.map(\.bookId) == ["41", "41_ebook_412"])
        #expect(records.allSatisfy { !$0.hasProgress })
    }

    @Test func pendingBookEditsAndFavoritesApplyToBothFormats() async throws {
        let fixture = BookOrbitFixtureServer([.init(status: 200, json: Self.page(Self.detail()))])
        defer { fixture.close() }
        let connection = fixture.provider.connection
        let key = PendingBookEditKey(connectionId: connection.id,
            accountKey: ServerMirrorFingerprint.accountKey(for: connection), bookId: "41_ebook_412", kind: .rating)
        fixture.pendingEdits.enqueue(.rating(4), key: key)
        let books = try await fixture.provider.fetchBooks(libraryId: "1")
        #expect(books.allSatisfy { $0.personalRating == 4 })
        #expect(fixture.provider.pendingEditBookIds(.rating) == ["41"])
        let ids = Set(books.map(\.uniqueId))
        #expect(fixture.provider.relatedSavedBookIDs(for: books[0]) == ids)
        #expect(fixture.provider.relatedSavedBookIDs(for: books[1]) == ids)
    }

    @Test func importedPairResolvesBeforeLinkCacheIsWarm() async throws {
        let fixture = BookOrbitFixtureServer([.init(status: 200, json: Self.page(Self.detail()))])
        defer { fixture.close() }
        let books = try await fixture.provider.fetchBooks(libraryId: "1")
        let schema = Schema(versionedSchema: BookStoreSchemaV2.self)
        let config = ModelConfiguration("BookOrbitLinks-\(UUID().uuidString)", schema: schema,
            isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let store = SwiftDataBookStore(container: try ModelContainer(for: schema, configurations: [config]))
        await store.upsertBooks(books)
        let linker = EbookAudiobookLinker(libraryCache: LibraryBookCache(writer: store), bookRepository: store)
        #expect(await linker.linkedEbookAsync(for: books[0])?.stableId == books[1].stableId)
        linker.invalidateCache()
        #expect(await linker.linkedAudiobookAsync(for: books[1])?.stableId == books[0].stableId)
        let other = Book(id: "41_ebook_411", title: "Plain EPUB", source: .bookOrbit,
            mediaType: .ebook, providerId: books[0].providerId, libraryId: "1")
        await store.upsertBooks([other])
        await store.upsertLink(ebookStableId: other.stableId, audiobookStableId: books[0].stableId, chapterOffset: 0)
        linker.invalidateCache()
        #expect(await linker.linkedEbookAsync(for: books[0])?.stableId == other.stableId)
    }

}
