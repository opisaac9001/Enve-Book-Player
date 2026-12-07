import Foundation
import Testing

@testable import enve

@MainActor
struct BookloreReadingSessionClientTests {
    @Test func ebookSessionEncodesProgressAndPageLocations() async throws {
        var capturedRequest: URLRequest?
        let now = Date(timeIntervalSince1970: 1_000)
        let client = Self.makeClient(now: now) { request in
            capturedRequest = request
            return (Data(), Self.response(for: request, statusCode: 201))
        }
        let session = try #require(
            BookloreReadingSessionClient.ebookSession(
                for: Self.book(id: "42", mediaType: .ebook),
                bookId: 42,
                startTime: now.addingTimeInterval(-10),
                endTime: now,
                activeSeconds: 10,
                startProgress: 0.1,
                endProgress: 0.4,
                locator: "{\"page\":40}"
            )
        )

        try await client.uploadEbookSession(session)

        let request = try #require(capturedRequest)
        #expect(request.url?.path == "/api/v1/reading-sessions")
        #expect(request.httpMethod == "POST")
        let root = try Self.jsonBody(from: request)
        #expect(root["bookId"] as? Int == 42)
        #expect(root["bookType"] as? String == "EPUB")
        #expect(root["durationSeconds"] as? Int == 10)
        #expect(root["startProgress"] as? Double == 10)
        #expect(root["endProgress"] as? Double == 40)
        #expect(root["progressDelta"] as? Double == 30)
        #expect(root["startLocation"] as? String == "10")
        #expect(root["endLocation"] as? String == "40")
    }

    @Test func shortEbookSessionIsNotQueued() {
        let now = Date(timeIntervalSince1970: 1_000)

        let session = BookloreReadingSessionClient.ebookSession(
            for: Self.book(id: "42", mediaType: .ebook),
            bookId: 42,
            startTime: now.addingTimeInterval(-4),
            endTime: now,
            activeSeconds: 4,
            startProgress: 0.1,
            endProgress: 0.2,
            locator: nil
        )

        #expect(session == nil)
    }

    @Test func ebookSessionReportsActiveTimeNotTimeOpen() async throws {
        var capturedRequest: URLRequest?
        let now = Date(timeIntervalSince1970: 100_000)
        let client = Self.makeClient(now: now) { request in
            capturedRequest = request
            return (Data(), Self.response(for: request, statusCode: 201))
        }
        let session = try #require(
            BookloreReadingSessionClient.ebookSession(
                for: Self.book(id: "42", mediaType: .ebook),
                bookId: 42,
                startTime: now.addingTimeInterval(-8 * 3600),
                endTime: now,
                activeSeconds: 300,
                startProgress: 0.1,
                endProgress: 0.2,
                locator: nil
            )
        )

        try await client.uploadEbookSession(session)

        let root = try Self.jsonBody(from: try #require(capturedRequest))
        #expect(root["durationSeconds"] as? Int == 300)
    }

    @Test func delayedEbookUploadKeepsOriginalWallClockWindow() async throws {
        var capturedRequest: URLRequest?
        let uploadTime = Date(timeIntervalSince1970: 1_800_000_000)
        let client = Self.makeClient(now: uploadTime) { request in
            capturedRequest = request
            return (Data(), Self.response(for: request, statusCode: 202))
        }
        let session = try #require(
            BookloreReadingSessionClient.ebookSession(
                for: Self.book(id: "42", mediaType: .ebook),
                bookId: 42,
                startTime: Date(timeIntervalSince1970: 1_700_000_000),
                endTime: Date(timeIntervalSince1970: 1_700_003_600),
                activeSeconds: 1_200,
                startProgress: 0.2,
                endProgress: 0.5,
                locator: "{\"locations\":{\"position\":50}}"
            )
        )

        try await client.uploadEbookSession(session)

        let root = try Self.jsonBody(from: try #require(capturedRequest))
        #expect(root["startTime"] as? String == "2023-11-14T22:13:20Z")
        #expect(root["endTime"] as? String == "2023-11-14T23:13:20Z")
        #expect(root["durationSeconds"] as? Int == 1_200)
        #expect(root["endProgress"] as? Double == 50)
        #expect(root["endLocation"] as? String == "50")
    }

    @Test func rejectedEbookUploadThrowsStatus() async throws {
        let client = Self.makeClient(now: .distantPast) { request in
            (Data(), Self.response(for: request, statusCode: 503))
        }

        await #expect(throws: BookloreReadingSessionClient.HTTPStatusError(statusCode: 503)) {
            try await client.uploadEbookSession(Self.ebookSession(startTime: Date(timeIntervalSince1970: 1_000)))
        }
    }

    @Test func existingServerSessionMatchesByStartSecondAndDuration() async throws {
        var requestedPath: String?
        let client = Self.makeClient(now: .distantPast) { request in
            requestedPath = request.url?.path
            let data = Data(
                "{\"content\":[{\"bookId\":42,\"startTime\":\"1970-01-01T00:16:40.000Z\",\"endTime\":\"1970-01-01T00:17:40.000Z\",\"durationSeconds\":30}]}".utf8
            )
            return (data, Self.response(for: request, statusCode: 200))
        }

        let found = try await client.containsEbookSession(Self.ebookSession(startTime: Date(timeIntervalSince1970: 1_000.4)))
        let missing = try await client.containsEbookSession(Self.ebookSession(startTime: Date(timeIntervalSince1970: 1_001)))

        #expect(requestedPath == "/api/v1/reading-sessions/book/42")
        #expect(found)
        #expect(!missing)
    }

    @Test func receiptCheckCanFindTheSessionBeyondTheFirstHistoryPage() async throws {
        var pages: [String] = []
        let client = Self.makeClient(now: .distantPast) { request in
            let page = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?
                .queryItems?.first { $0.name == "page" }?.value ?? ""
            pages.append(page)
            let body = page == "0"
                ? #"{"content":[{"bookId":42,"startTime":"1970-01-01T01:16:40Z","endTime":"1970-01-01T01:17:40Z","durationSeconds":30}],"totalPages":2}"#
                : #"{"content":[{"bookId":42,"startTime":"1970-01-01T00:16:40Z","endTime":"1970-01-01T00:17:40Z","durationSeconds":30}],"totalPages":2}"#
            return (Data(body.utf8), Self.response(for: request, statusCode: 200))
        }

        #expect(try await client.containsEbookSession(Self.ebookSession(startTime: Date(timeIntervalSince1970: 1_000))))
        #expect(pages == ["0", "1"])
    }

    @Test func audiobookSessionEncodesListeningWindow() async throws {
        var capturedRequest: URLRequest?
        let now = Date(timeIntervalSince1970: 1_000)
        let client = Self.makeClient(now: now) { request in
            capturedRequest = request
            return (Data(), Self.response(for: request, statusCode: 200))
        }

        try await client.uploadAudiobookSession(
            for: Self.book(id: "42", mediaType: .audiobook),
            bookId: 42,
            currentTime: 40,
            duration: 100,
            timeListened: 10
        )

        let request = try #require(capturedRequest)
        let root = try Self.jsonBody(from: request)
        #expect(root["bookType"] as? String == "AUDIOBOOK")
        #expect(root["durationSeconds"] as? Int == 10)
        #expect(root["durationFormatted"] as? String == "10s")
        #expect(root["startProgress"] as? Double == 30)
        #expect(root["endProgress"] as? Double == 40)
        #expect(root["progressDelta"] as? Double == 10)
        #expect(root["startLocation"] as? String == "30000")
        #expect(root["endLocation"] as? String == "40000")
    }

    @Test func fetchedSessionsAreSortedAndLimitedAcrossBooks() async {
        var requestedSizes: [String?] = []
        let client = Self.makeClient(now: .distantPast) { request in
            requestedSizes.append(
                URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?
                    .queryItems?.first(where: { $0.name == "size" })?.value
            )
            let bookId = Int(request.url!.lastPathComponent)!
            let startTime = bookId == 1
                ? "2026-08-20T12:00:00Z"
                : "2026-08-21T12:00:00Z"
            let data = Data(
                "{\"content\":[{\"bookId\":\(bookId),\"startTime\":\"\(startTime)\"}]}".utf8
            )
            return (data, Self.response(for: request, statusCode: 200))
        }

        let sessions = await client.fetchSessions(bookIds: [1, 2], limit: 1)

        #expect(requestedSizes == ["1", "1"])
        #expect(sessions.map { $0.bookId } == [2])
    }

    private static func makeClient(
        now: Date,
        perform: @escaping BookloreReadingSessionClient.AuthorizedRequest
    ) -> BookloreReadingSessionClient {
        BookloreReadingSessionClient(
            makeRequest: { path in
                URLRequest(url: URL(string: "https://example.invalid\(path)")!)
            },
            performAuthorizedRequest: perform,
            now: { now }
        )
    }

    private static func ebookSession(startTime: Date) -> GrimmoryEbookReadingSession {
        GrimmoryEbookReadingSession(
            bookId: 42,
            bookType: "EPUB",
            startTime: startTime,
            endTime: startTime.addingTimeInterval(60),
            durationSeconds: 30,
            startProgress: 0.1,
            endProgress: 0.2,
            locator: nil
        )
    }

    private static func book(id: String, mediaType: AppMediaType) -> Book {
        Book(
            id: id,
            title: "Reading Session Fixture",
            source: .booklore,
            mediaType: mediaType,
            providerId: UUID(),
            libraryId: "tests"
        )
    }

    private static func response(for request: URLRequest, statusCode: Int) -> HTTPURLResponse {
        HTTPURLResponse(
            url: request.url!,
            statusCode: statusCode,
            httpVersion: nil,
            headerFields: nil
        )!
    }

    private static func jsonBody(from request: URLRequest) throws -> [String: Any] {
        let data = try #require(request.httpBody)
        return try #require(JSONSerialization.jsonObject(with: data) as? [String: Any])
    }
}
