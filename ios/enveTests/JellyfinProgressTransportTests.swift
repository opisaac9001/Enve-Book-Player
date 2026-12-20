import Foundation
import Testing

@testable import enve

private final class JellyfinProgressTransportStub: JellyfinProvider, @unchecked Sendable {
    var requests: [URLRequest] = []
    var status = 200
    var folder = false

    override func performDataTask(for request: URLRequest, retryCount: Int = 3) async throws -> (Data, URLResponse) {
        requests.append(request)
        let url = try #require(request.url)
        let data: Data
        if folder, url.path.hasSuffix("/Items/book") {
            data = Data(#"{"Id":"book","Name":"Fixture","Type":"AudioBook","IsFolder":true}"#.utf8)
        } else if folder, url.path.hasSuffix("/Items") {
            data = Data("""
            {"Items":[
                {"Id":"one","Name":"One","Type":"Audio","RunTimeTicks":300000000},
                {"Id":"two","Name":"Two","Type":"Audio","RunTimeTicks":300000000}
            ],"TotalRecordCount":2}
            """.utf8)
        } else {
            data = Data(#"{"Id":"book","Name":"Fixture","Type":"AudioBook","IsFolder":false,"RunTimeTicks":600000000,"Chapters":[{"Name":"One","StartPositionTicks":0},{"Name":"Two","StartPositionTicks":300000000}]}"#.utf8)
        }
        return (data, try #require(HTTPURLResponse(url: url, statusCode: status, httpVersion: nil, headerFields: nil)))
    }
}

@MainActor
struct JellyfinProgressTransportTests {
    @Test func audioWritesPersistedUserDataAndReportsServerFailure() async throws {
        let provider = makeProvider()
        let book = Book(id: "book", title: "Fixture", source: .jellyfin, providerId: provider.connection.id)
        try await provider.updatePlaybackProgress(book: book, sessionId: nil, currentTime: 23, isFinished: false, timeListened: 0)
        let request = try #require(provider.requests.last { $0.url?.path == "/UserItems/book/UserData" })
        #expect(request.httpMethod == "POST")
        #expect(request.url?.query == "userId=user")
        let bodyData = try #require(request.httpBody)
        let body = try #require(JSONSerialization.jsonObject(with: bodyData) as? [String: Any])
        #expect(body["PlaybackPositionTicks"] as? Int == 230_000_000)
        #expect(body["Played"] == nil)
        #expect(body["LastPlayedDate"] as? String != nil)

        try await provider.updatePlaybackProgress(book: book, sessionId: nil, currentTime: 0, isFinished: false, timeListened: 0)
        let reset = try #require(provider.requests.last { $0.url?.path == "/UserItems/book/UserData" })
        let resetData = try #require(reset.httpBody)
        let resetBody = try #require(JSONSerialization.jsonObject(with: resetData) as? [String: Any])
        #expect(resetBody["Played"] as? Bool == false)
        provider.status = 500
        await #expect(throws: (any Error).self) {
            try await provider.updatePlaybackProgress(book: book, sessionId: nil, currentTime: 0, isFinished: false, timeListened: 0)
        }
    }

    @Test func exactPositionFollowsSessionReportsWithoutChangingPlayed() async throws {
        let provider = makeProvider()
        provider.connection.url += "/jellyfin"
        let book = Book(id: "book", title: "Fixture", source: .jellyfin, providerId: provider.connection.id)
        await provider.reportPlayback(.started, book: book, sessionId: "session", position: 0)
        await provider.reportPlayback(.paused, book: book, sessionId: "session", position: 2.25)
        await provider.reportPlayback(.stopped, book: book, sessionId: "session", position: 3)
        let writes = provider.requests.filter { $0.url?.path.hasSuffix("/UserData") == true }
        #expect(provider.requests.compactMap { $0.url?.path } == [
            "/jellyfin/Sessions/Playing", "/jellyfin/Sessions/Playing/Progress",
            "/jellyfin/UserItems/book/UserData", "/jellyfin/Sessions/Playing/Stopped",
            "/jellyfin/UserItems/book/UserData",
        ])
        for (request, ticks) in zip(writes, [22_500_000, 30_000_000]) {
            let data = try #require(request.httpBody)
            let body = try #require(JSONSerialization.jsonObject(with: data) as? [String: Any])
            #expect(body["PlaybackPositionTicks"] as? Int == ticks)
            #expect(body["Played"] == nil)
        }
    }

    @Test func multiFileWritesKeepAbsoluteAndFileRelativePositions() async throws {
        let provider = makeProvider()
        provider.folder = true
        let book = Book(id: "book", title: "Fixture", source: .jellyfin, providerId: provider.connection.id)
        for (seconds, child, offset, finished) in [(37, "two", 7, false), (30, "two", 0, false), (60, "two", 30, true), (0, "one", 0, false)] {
            provider.requests = []
            try await provider.updatePlaybackProgress(book: book, sessionId: nil, currentTime: Double(seconds),
                                                      isFinished: finished, timeListened: 0)
            let writes = provider.requests.filter { $0.httpMethod == "POST" }
            #expect(writes.compactMap { $0.url?.path } == ["/UserItems/book/UserData", "/UserItems/\(child)/UserData"])
            let bodies = try writes.map { request in
                let data = try #require(request.httpBody)
                return try #require(JSONSerialization.jsonObject(with: data) as? [String: Any])
            }
            #expect(bodies.compactMap { $0["PlaybackPositionTicks"] as? Int } == [seconds * 10_000_000, offset * 10_000_000])
            #expect(bodies.first?["Played"] as? Bool == (finished || seconds == 0 ? finished : nil))
            #expect(bodies.last?["Played"] == nil)
        }
    }

    @Test func leafAudiobooksNeverQueryUnrelatedAudioChildren() async throws {
        let provider = makeProvider()
        let book = Book(id: "book", title: "Fixture", source: .jellyfin, providerId: provider.connection.id)
        let session = try await provider.startPlaybackSession(for: book)
        #expect(session.audioTracks.count == 1)
        #expect(session.audioTracks.first?.duration == 60)
        #expect(URL(string: session.audioTracks.first?.contentUrl ?? "")?.path == "/Audio/book/stream")
        let stream = try #require(URLComponents(string: session.audioTracks.first?.contentUrl ?? ""))
        #expect(stream.queryItems?.first { $0.name == "ApiKey" }?.value == "fixture")
        #expect(stream.queryItems?.contains { $0.name == "api_key" } == false)
        #expect(!provider.requests.contains { $0.url?.path == "/Users/user/Items" })
    }

    private func makeProvider() -> JellyfinProgressTransportStub {
        JellyfinProgressTransportStub(connection: ServerConnection(
            name: "Fixture", url: "https://jellyfin.example.invalid", type: .jellyfin, token: "fixture", userId: "user"
        ))
    }
}
