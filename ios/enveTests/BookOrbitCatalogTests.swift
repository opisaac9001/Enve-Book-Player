import Foundation
import Testing

@testable import enve

nonisolated private final class BookOrbitCatalogProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        guard let url = request.url else { return }
        let indices: [Any] = ["2", "2.5", 2, 2.5, NSNull(), "1–3", "0.50"]
        var cards: [[String: Any]] = indices.enumerated().map { offset, index in
            ["id": offset + 1, "title": "Fixture", "seriesName": "Series", "seriesIndex": index,
             "files": [["id": offset + 1, "format": "epub", "role": "primary"]]]
        }
        cards.append(["id": 8, "title": "Without series index", "seriesName": "Series",
                      "files": [["id": 8, "format": "PDF", "role": "primary"]]])
        let payload: Any
        if url.path == "/api/v1/audiobooks/9/playback-state" {
            if request.httpMethod == "PUT" {
                var body = request.httpBody ?? Data()
                if let stream = request.httpBodyStream {
                    stream.open()
                    defer { stream.close() }
                    var buffer = [UInt8](repeating: 0, count: 1024)
                    while stream.hasBytesAvailable {
                        let count = stream.read(&buffer, maxLength: buffer.count)
                        guard count > 0 else { break }
                        body.append(contentsOf: buffer.prefix(count))
                    }
                }
                let json = (try? JSONSerialization.jsonObject(with: body)) as? [String: Any]
                guard json?["assetId"] as? String == "asset-b",
                      json?["positionMs"] as? Int == 15_000,
                      json?["baseRevision"] as? Int == 4,
                      json?["manifestRevision"] as? String == "manifest-1" else {
                    client?.urlProtocol(self, didFailWithError: URLError(.badServerResponse))
                    return
                }
            }
            payload = [
                "assetId": "asset-b", "positionMs": 15_000, "percentage": 62.5,
                "revision": 4, "manifestRevision": "manifest-1"
            ]
        } else if url.path == "/api/v1/audiobooks/9/manifest" {
            payload = [
                "revision": "manifest-1",
                "assets": [
                    ["assetId": "asset-b", "sequence": 1, "format": "mp3", "durationMs": 60_000],
                    ["assetId": "asset-a", "sequence": 0, "format": "mp3", "durationMs": 60_000]
                ],
                "chapters": [["title": "Opening", "startMs": 0]],
                "totalDurationMs": 120_000
            ]
        } else if url.path == "/api/v1/books/9" {
            payload = ["id": 9, "title": "Two-track audiobook", "files": [
                ["id": 90, "format": "mp3", "role": "primary", "durationSeconds": 60],
                ["id": 91, "format": "mp3", "role": "content", "durationSeconds": 60]
            ]]
        } else if url.path.hasSuffix("/books") {
            payload = ["items": cards, "total": cards.count, "page": 0, "size": 200]
        } else if let id = Int(url.lastPathComponent), (1...cards.count).contains(id) {
            payload = cards[id - 1]
        } else {
            client?.urlProtocol(self, didFailWithError: URLError(.unsupportedURL))
            return
        }
        do {
            let data = try JSONSerialization.data(withJSONObject: payload)
            let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil,
                                           headerFields: ["Content-Type": "application/json"])!
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: data)
            client?.urlProtocolDidFinishLoading(self)
        } catch {
            client?.urlProtocol(self, didFailWithError: error)
        }
    }

    override func stopLoading() {}
}

@MainActor
struct BookOrbitCatalogTests {
    @Test(arguments: [true, false], [true, false])
    func catalogResumeHonorsServerOffset(native: Bool, beyondLimit: Bool) async throws {
        let lastPage = native ? 5_000 : 250
        let page = beyondLimit ? lastPage + 1 : lastPage
        let total = page * 200 + 1
        let cards = (1...200).map { #"{"id":\#($0),"title":"Book \#($0)"}"# }.joined(separator: ",")
        let first = #"{"items":[\#(cards)],"total":\#(total),"page":0,"size":200}"#
        let last = #"{"items":[{"id":\#(total),"title":"Last"}],"total":\#(total),"page":\#(page),"size":200}"#
        let fixture = LibraryFixtureServer<LibraryServiceProvider>([
            .init(status: 200, json: first), .init(status: 200, json: first), .init(status: 200, json: last)
        ], native: native)
        defer { fixture.close() }
        let provider = fixture.provider
        let start = try await provider.makeCatalogBatchSource(libraryId: "2", resumeAfter: nil, expectedSnapshotIdentifier: nil)
        let resumed = try await provider.makeCatalogBatchSource(
            libraryId: "2", resumeAfter: String(page), expectedSnapshotIdentifier: start.snapshotIdentifier
        )
        try #require(resumed.resumed)
        if beyondLimit {
            await #expect(throws: ProviderError.self) { _ = try await resumed.next() }
            #expect(fixture.requests.count == 2)
            return
        }
        let batch = try #require(try await resumed.next())
        #expect(batch.completesSnapshot)
        #expect(batch.loadedSoFar == total)
        #expect(batch.books.map(\.id) == [String(total)])
        try #require(fixture.requests.count == 3)
        #expect(fixture.requests[2].httpMethod == "POST")
        #expect(fixture.requests[2].url?.path == "/api/v1/libraries/2/books")
        let body = try fixture.jsonBody(2)
        #expect(body["pagination"] as? [String: Int] == ["page": page, "size": 200])
    }

    @Test(arguments: [true, false])
    func personalRatingUsesTheSelectedServerContract(native: Bool) async throws {
        let fixture = LibraryFixtureServer<LibraryServiceProvider>([.init(status: native ? 200 : 204, json: native ? #"{"id":41,"rating":4}"# : "")], native: native)
        defer { fixture.close() }
        let provider = fixture.provider
        let book = Book(id: "41_ebook_412", title: "Atlas", providerId: provider.connection.id,
                        source: native ? .enveLibrary : .bookOrbit)
        try await provider.updatePersonalRating(for: book, rating: 4)
        try #require(fixture.requests.count == 1)
        #expect(fixture.requests[0].httpMethod == (native ? "PATCH" : "POST"))
        #expect(fixture.requests[0].url?.path == (native ? "/api/v1/books/41/personal-rating" : "/api/v1/books/bulk-set-rating"))
        let body = try fixture.jsonBody(0)
        #expect(body["rating"] as? Int == 4)
        #expect(body["bookIds"] as? [Int] == (native ? nil : [41]))
    }

    @Test func lockedPersonalRatingSurfacesTheConflict() async throws {
        let fixture = EnveLibraryFixtureServer([.init(status: 409, json: #"{"message":"Rating is locked"}"#)])
        defer { fixture.close() }
        let provider = fixture.provider
        let book = Book(id: "41", title: "Atlas", providerId: provider.connection.id, source: .enveLibrary)
        do {
            try await provider.updatePersonalRating(for: book, rating: 2)
            Issue.record("A locked rating was accepted")
        } catch ProviderError.serverError(let message) {
            #expect(message == "Rating is locked")
        }
        #expect(fixture.requests.map(\.url?.path) == ["/api/v1/books/41/personal-rating"])
    }

    @Test func playerTimelinePreservesFileIdentityForProgress() async throws {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [BookOrbitCatalogProtocol.self]
        let session = URLSession(configuration: configuration)
        defer { session.invalidateAndCancel() }
        let provider = BookOrbitProvider(
            connection: ServerConnection(name: "Fixture", url: "https://bookorbit.invalid", type: .bookOrbit,
                                         token: "fixture-token"), session: session
        )
        let book = try await provider.fetchFullBookDetails(bookId: "9", libraryId: "1")
        let playback = try await provider.startPlaybackSession(for: book)
        let playingBook = book.withPlaybackSessionTimeline(tracks: playback.audioTracks, duration: 120)
        #expect(playback.audioTracks.map(\.id) == ["asset-a", "asset-b"])
        #expect(playback.audioTracks.map(\.contentUrl) == [
            "https://bookorbit.invalid/api/v1/audiobooks/9/assets/asset-a/content",
            "https://bookorbit.invalid/api/v1/audiobooks/9/assets/asset-b/content"
        ])
        #expect(playback.chapters.first?.title == "Opening")
        try await provider.updatePlaybackProgress(book: playingBook, sessionId: playback.sessionId,
                                                  currentTime: 75, isFinished: false, timeListened: 0)
        let remote = try #require(await provider.fetchAudiobookProgress(for: playingBook))
        #expect(remote.positionSeconds == 75)
        #expect(remote.trackIndex == 1)
    }

    @Test func importsSeriesIndicesFromCurrentAndOlderServers() async throws {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [BookOrbitCatalogProtocol.self]
        let session = URLSession(configuration: configuration)
        defer { session.invalidateAndCancel() }
        let provider = BookOrbitProvider(
            connection: ServerConnection(name: "Fixture", url: "https://bookorbit.invalid", type: .bookOrbit,
                                         token: "fixture-token"),
            session: session
        )
        let expected: [String?] = ["2", "2.5", "2", "2.5", nil, "1–3", "0.50", nil]
        let books = try await provider.fetchBooks(libraryId: "1")
        #expect(books.count == expected.count)
        #expect(books.map { $0.seriesInfo?.sequence } == expected)
        #expect(books.map(\.ebookFormat) == Array(repeating: "epub", count: 7) + ["pdf"])
        let recent = try await provider.fetchRecentBooks(libraryId: "1", limit: 10)
        #expect(recent.map { $0.seriesInfo?.sequence } == expected)
        for (book, sequence) in zip(books, expected) {
            let detail = try await provider.fetchFullBookDetails(bookId: book.id, libraryId: "1")
            #expect(detail.seriesInfo?.sequence == sequence)
            #expect(detail.ebookFormat == book.ebookFormat)
        }
    }
}
