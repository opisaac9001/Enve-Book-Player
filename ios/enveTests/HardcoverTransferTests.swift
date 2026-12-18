import Foundation
import Testing

@testable import enve

nonisolated private final class HardcoverTransferProtocol: URLProtocol, @unchecked Sendable {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var responses: [String] = []
    nonisolated(unsafe) private static var bodies: [Data] = []
    nonisolated(unsafe) private static var delay: TimeInterval = 0

    static func reset(_ responses: [String], delay: TimeInterval = 0) {
        lock.withLock {
            self.responses = responses
            self.delay = delay
            bodies = []
        }
    }

    static func requests() throws -> [[String: Any]] {
        try lock.withLock { try bodies.map { try JSONSerialization.jsonObject(with: $0) as! [String: Any] } }
    }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        var body = request.httpBody ?? Data()
        if let stream = request.httpBodyStream {
            stream.open()
            defer { stream.close() }
            var buffer = [UInt8](repeating: 0, count: 4096)
            while stream.hasBytesAvailable {
                let count = stream.read(&buffer, maxLength: buffer.count)
                if count <= 0 { break }
                body.append(contentsOf: buffer.prefix(count))
            }
        }
        let (responseBody, delay) = Self.lock.withLock {
            Self.bodies.append(body)
            return (Self.responses.isEmpty ? nil : Self.responses.removeFirst(), Self.delay)
        }
        if delay > 0 { Thread.sleep(forTimeInterval: delay) }
        guard let responseBody else {
            client?.urlProtocol(self, didFailWithError: URLError(.badServerResponse))
            return
        }
        let response = HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(responseBody.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }

    override func stopLoading() {}
}

@MainActor
private final class FixtureToken {
    var value: String? = "fixture-token"
}

@MainActor
@Suite(.serialized)
struct HardcoverTransferTests {
    private let me = #"{"data":{"me":[{"id":7,"username":"fixture"}]}}"#

    private func client(_ responses: [String], token: FixtureToken = FixtureToken(), delay: TimeInterval = 0) -> (HardcoverService, URLSession) {
        HardcoverTransferProtocol.reset(responses, delay: delay)
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [HardcoverTransferProtocol.self]
        let session = URLSession(configuration: configuration)
        let service = HardcoverService(session: session, pacer: HardcoverRequestPacer(minimumInterval: 0), tokenProvider: { token.value })
        return (service, session)
    }

    private func book(_ id: Int, title: String = "Book") -> String {
        #"{"id":\#(id),"title":"\#(title)","slug":"book-\#(id)","cached_contributors":[],"image":{"url":"https://covers/\#(id)"},"contributions":[{"author":{"name":"Author \#(id)"}}],"featured_book_series":{"position":2.5,"series":{"name":"Saga"}}}"#
    }

    private func edition(_ id: Int, bookId: Int, pages: Int? = 400, seconds: Int? = nil, format: Int = 1) -> String {
        let pages = pages.map(String.init) ?? "null"
        let seconds = seconds.map(String.init) ?? "null"
        return #"{"id":\#(id),"book_id":\#(bookId),"pages":\#(pages),"audio_seconds":\#(seconds),"reading_format_id":\#(format),"isbn_10":"0306406152","isbn_13":"9780306406157","asin":"B000000001","image":{"url":"https://editions/\#(id)"},"contributions":[{"author":{"name":"Reader"}}]}"#
    }

    private func userBook(_ id: Int, bookId: Int, status: Int = 2, editionId: Int = 9) -> String {
        #"{"id":\#(id),"book_id":\#(bookId),"status_id":\#(status),"rating":4.5,"review_markdown":" ","review_raw":"Loved it","edition_id":\#(editionId),"updated_at":"2026-12-01T10:00:00+00:00","book":\#(book(bookId)),"edition":\#(edition(editionId, bookId: bookId))}"#
    }

    private func decode<T: Decodable>(_ json: String) throws -> T {
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        return try decoder.decode(T.self, from: Data(json.utf8))
    }

    @Test func catalogKeepsRereadsListsAndSelectedEditionMetadata() throws {
        let userBooks: [HardcoverTransferPayload.UserBook] = try decode("[\(userBook(42, bookId: 1))]")
        let reads: [HardcoverTransferPayload.Read] = try decode("""
            [{"id":80,"user_book_id":42,"started_at":"2025-01-01","finished_at":null,"progress_pages":null,"progress_seconds":1800,"edition_id":10,"edition":\(edition(10, bookId: 1, pages: nil, seconds: 3600, format: 2))},
             {"id":70,"user_book_id":42,"started_at":"2024-01-01","finished_at":"2024-02-01","progress_pages":400,"progress_seconds":null,"edition_id":9,"edition":\(edition(9, bookId: 1))}]
            """)
        let lists: [HardcoverTransferPayload.ListBook] = try decode("""
            [{"id":3,"list_id":2,"book_id":5,"edition_id":null,"list":{"name":"Later"},"book":\(book(5, title: "Unshelved")),"edition":null},
             {"id":2,"list_id":1,"book_id":1,"edition_id":null,"list":{"name":"Favorites"},"book":\(book(1)),"edition":null},
             {"id":4,"list_id":2,"book_id":1,"edition_id":null,"list":{"name":"Later"},"book":\(book(1)),"edition":null},
             {"id":5,"list_id":2,"book_id":1,"edition_id":null,"list":{"name":"Later"},"book":\(book(1)),"edition":null}]
            """)

        let books = HardcoverTransferCatalog.books(userBooks: userBooks, reads: reads, listBooks: lists)

        #expect(books.map(\.id) == [1, 5])
        let owned = try #require(books.first)
        #expect(owned.userBookId == 42)
        #expect(owned.reads == [
            HardcoverTransferRead(id: 70, started: "2024-01-01", finished: "2024-02-01"),
            HardcoverTransferRead(id: 80, started: "2025-01-01")
        ])
        #expect(owned.editionId == 10)
        #expect(owned.progress == 0.5)
        #expect(owned.seconds == 3600)
        #expect(owned.pages == nil)
        #expect(owned.narrator == "Reader")
        #expect(owned.author == "Author 1")
        #expect(owned.series == "Saga")
        #expect(owned.seriesNumber == 2.5)
        #expect(owned.isbn == "9780306406157")
        #expect(owned.review == "Loved it")
        #expect(owned.cover == "https://editions/10")
        #expect(owned.lists == ["Favorites", "Later"])

        let listOnly = books[1]
        #expect(listOnly.title == "Unshelved")
        #expect(listOnly.userBookId == nil)
        #expect(listOnly.status == nil)
        #expect(listOnly.lists == ["Later"])
        #expect(listOnly.cover == "https://covers/5")
    }

    @Test func transferBooksPaginatesEveryCollectionInStableOrder() async throws {
        let firstPage = (1...HardcoverTransferQuery.pageSize).map { userBook($0, bookId: 1000 + $0) }.joined(separator: ",")
        let (service, session) = client([
            me,
            #"{"data":{"me":[{"user_books":[\#(firstPage)]}]}}"#,
            #"{"data":{"me":[{"user_books":[\#(userBook(500, bookId: 1))]}]}}"#,
            #"{"data":{"user_book_reads":[]}}"#,
            #"{"data":{"list_books":[{"id":1,"list_id":1,"book_id":77,"edition_id":null,"list":{"name":"Owned"},"book":\#(book(77)),"edition":null}]}}"#
        ])
        defer { session.invalidateAndCancel() }

        let books = try await service.transferBooks()

        #expect(books.count == HardcoverTransferQuery.pageSize + 2)
        #expect(books.last?.id == 77)
        let requests = try HardcoverTransferProtocol.requests()
        #expect(requests.count == 5)
        let offsets = requests.dropFirst().compactMap { ($0["variables"] as? [String: Any])?["offset"] as? Int }
        #expect(offsets == [0, HardcoverTransferQuery.pageSize, 0, 0])
        #expect((requests[3]["variables"] as? [String: Any])?["userId"] as? Int == 7)
        #expect((requests[3]["query"] as? String)?.contains("order_by: [{user_book_id: asc}, {id: asc}]") == true)
        #expect(requests.allSatisfy { ($0["query"] as? String)?.contains("private_notes") == false })
    }

    @Test(.timeLimit(.minutes(1)))
    func accountChangeDuringPaginationStopsTransfer() async throws {
        let token = FixtureToken()
        let firstPage = (1...HardcoverTransferQuery.pageSize).map { userBook($0, bookId: $0) }.joined(separator: ",")
        let (service, session) = client([me, #"{"data":{"me":[{"user_books":[\#(firstPage)]}]}}"#], token: token, delay: 0.3)
        defer { session.invalidateAndCancel() }

        let task = Task { try await service.transferBooks() }
        var attempts = 0
        while try HardcoverTransferProtocol.requests().count < 2, attempts < 400 {
            attempts += 1
            try await Task.sleep(for: .milliseconds(5))
        }
        token.value = "other-token"
        await #expect(throws: CancellationError.self) { _ = try await task.value }
        #expect(try HardcoverTransferProtocol.requests().count == 2)
    }

    @Test func transferBookReturnsListOnlyBookOrNil() async throws {
        let (service, session) = client([
            me,
            #"{"data":{"me":[{"user_books":[]}],"user_book_reads":[],"list_books":[{"id":1,"list_id":4,"book_id":5,"edition_id":null,"list":{"name":"Wishlist"},"book":\#(book(5)),"edition":null}]}}"#,
            #"{"data":{"me":[{"user_books":[]}],"user_book_reads":[],"list_books":[]}}"#
        ])
        defer { session.invalidateAndCancel() }

        #expect(try await service.transferBook(id: 5)?.lists == ["Wishlist"])
        #expect(try await service.transferBook(id: 6) == nil)
        let requests = try HardcoverTransferProtocol.requests()
        #expect(requests.count == 3)
    }

    @Test func progressNeverTouchesCompletedReadOrOtherEdition() async throws {
        let target = { (read: String, editionId: Int) in
            #"{"data":{"me":[{"user_books":[{"id":42,"edition_id":9,"user_book_reads":[\#(read)]}]}],"editions":[{"id":\#(editionId),"book_id":1,"pages":400,"audio_seconds":null,"reading_format_id":1}]}}"#
        }
        let (service, session) = client([
            target(#"{"id":70,"started_at":"2026-01-01","finished_at":"2026-02-01","edition_id":9}"#, 9),
            target(#"{"id":71,"started_at":"2026-01-01","finished_at":null,"edition_id":9}"#, 11)
        ])
        defer { session.invalidateAndCancel() }

        await #expect(throws: HardcoverTransferError.completedRead) {
            try await service.transferProgress(id: 1, editionId: 9, progress: 0.5)
        }
        await #expect(throws: HardcoverTransferError.editionMismatch) {
            try await service.transferProgress(id: 1, editionId: 11, progress: 0.5)
        }
        #expect(try HardcoverTransferProtocol.requests().count == 2)
    }

    @Test func audioProgressUpdatesOpenReadAndKeepsStartDate() async throws {
        let (service, session) = client([
            #"{"data":{"me":[{"user_books":[{"id":42,"edition_id":null,"user_book_reads":[{"id":71,"started_at":"2026-03-01","finished_at":null,"edition_id":null}]}]}],"editions":[{"id":10,"book_id":1,"pages":300,"audio_seconds":3600,"reading_format_id":2}]}}"#,
            #"{"data":{"result":{"error":null,"user_book_read":{"id":71,"progress_pages":null,"progress_seconds":900,"edition_id":10}}}}"#
        ])
        defer { session.invalidateAndCancel() }

        try await service.transferProgress(id: 1, editionId: 10, progress: 0.25)

        let write = try #require(HardcoverTransferProtocol.requests().last)
        #expect((write["query"] as? String)?.contains("update_user_book_read(id: $id") == true)
        let object = try #require((write["variables"] as? [String: Any])?["object"] as? [String: Any])
        #expect(object["progress_seconds"] as? Int == 900)
        #expect(object["progress_pages"] == nil)
        #expect(object["started_at"] as? String == "2026-03-01")
        #expect(object["edition_id"] as? Int == 10)
        #expect(object["finished_at"] == nil)
    }

    @Test func progressInsertsFirstReadAndRejectsMismatchedConfirmation() async throws {
        let (service, session) = client([
            #"{"data":{"me":[{"user_books":[{"id":42,"edition_id":9,"user_book_reads":[]}]}],"editions":[{"id":9,"book_id":1,"pages":400,"audio_seconds":null,"reading_format_id":1}]}}"#,
            #"{"data":{"result":{"error":null,"user_book_read":{"id":90,"progress_pages":100,"progress_seconds":null,"edition_id":9}}}}"#,
            #"{"data":{"me":[{"user_books":[{"id":42,"edition_id":9,"user_book_reads":[]}]}],"editions":[{"id":9,"book_id":1,"pages":400,"audio_seconds":null,"reading_format_id":1}]}}"#,
            #"{"data":{"result":{"error":null,"user_book_read":{"id":91,"progress_pages":12,"progress_seconds":null,"edition_id":9}}}}"#
        ])
        defer { session.invalidateAndCancel() }

        try await service.transferProgress(id: 1, editionId: 9, progress: 0.25)
        await #expect(throws: HardcoverTransferError.rejected) {
            try await service.transferProgress(id: 1, editionId: 9, progress: 0.25)
        }
        let insert = try HardcoverTransferProtocol.requests()[1]
        #expect((insert["query"] as? String)?.contains("insert_user_book_read(user_book_id: $userBookId") == true)
        #expect((insert["variables"] as? [String: Any])?["userBookId"] as? Int == 42)
    }

    @Test func statusSkipsUnchangedShelfAndCreatesMissingEntry() async throws {
        let (service, session) = client([
            #"{"data":{"me":[{"user_books":[{"id":42,"status_id":3}]}]}}"#,
            #"{"data":{"me":[{"user_books":[]}]}}"#,
            #"{"data":{"result":{"error":null,"user_book":{"id":43,"status_id":1,"rating":null,"privacy_setting_id":1}}}}"#
        ])
        defer { session.invalidateAndCancel() }

        try await service.transferStatus(id: 1, status: 3)
        try await service.transferStatus(id: 2, status: 1)
        await #expect(throws: HardcoverTransferError.invalidStatus) { try await service.transferStatus(id: 2, status: 9) }

        let requests = try HardcoverTransferProtocol.requests()
        #expect(requests.count == 3)
        let object = try #require((requests[2]["variables"] as? [String: Any])?["object"] as? [String: Any])
        #expect(object["book_id"] as? Int == 2)
        #expect(object["status_id"] as? Int == 1)
        #expect(Set(object.keys) == ["book_id", "status_id", "date_added", "user_date"])
    }

    @Test func reviewIsWrittenPrivatelyAndRatingIsConfirmed() async throws {
        let (service, session) = client([
            #"{"data":{"result":{"error":null,"user_book":{"id":42,"status_id":3,"rating":null,"privacy_setting_id":3,"review_markdown":"A \"quote\"\nSecond line"}}}}"#,
            #"{"data":{"result":{"error":null,"user_book":{"id":42,"status_id":3,"rating":3.0,"privacy_setting_id":1}}}}"#,
            #"{"data":{"result":{"error":"Not permitted","user_book":null}}}"#
        ])
        defer { session.invalidateAndCancel() }

        let review = "A \"quote\"\nSecond line"
        try await service.transferReview(userBookId: 42, review: review)
        await #expect(throws: HardcoverTransferError.rejected) { try await service.transferRating(userBookId: 42, rating: 4.5) }
        await #expect(throws: HardcoverError.self) { try await service.transferRating(userBookId: 42, rating: 4.5) }
        await #expect(throws: HardcoverTransferError.invalidValue) { try await service.transferRating(userBookId: 42, rating: 6) }
        await #expect(throws: HardcoverTransferError.invalidValue) { try await service.transferReview(userBookId: 42, review: "  ") }

        let requests = try HardcoverTransferProtocol.requests()
        #expect(requests.count == 3)
        let object = try #require((requests[0]["variables"] as? [String: Any])?["object"] as? [String: Any])
        #expect(object["review_markdown"] as? String == review)
        #expect(object["privacy_setting_id"] as? Int == 3)
        #expect(object["private_notes"] == nil)
    }
}
