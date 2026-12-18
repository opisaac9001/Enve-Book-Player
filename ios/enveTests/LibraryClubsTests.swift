import Foundation
import Testing

@testable import enve

@MainActor
struct LibraryClubsTests {
    private static let room = """
    {"id":3,"name":"Sunday","host":true,"readers":2,"restricted":false,
     "ballot":[{"id":15,"bookId":66,"title":"Frost","votes":1,"mine":true}],
     "current":{"id":14,"bookId":41,"title":"Atlas","progress":34,"offline":50,
       "finishBy":"2026-12-18T12:30:00.000Z","olderCheckpoints":[50],
       "posts":[{"id":250,"author":"Sam","body":"Ready?","checkpoint":50,"postedAt":"2026-12-03T12:00:00.000Z","mine":true},
                {"id":231,"author":"Lee","body":"Hello","checkpoint":0,"postedAt":"2026-12-03T11:00:00.000Z","mine":false}],
       "meeting":{"id":70,"startsAt":"2026-12-14T15:00:00.000Z","checkpoint":50,"going":1,"attending":false}}}
    """

    private func clubs(_ fixture: EnveLibraryFixtureServer) throws -> LibraryClubsAPI {
        let provider = fixture.provider
        provider.connection.userId = "7"
        provider.connection.url += "/shelf"
        provider.connection.isConnected = true
        let source = try #require(LibraryClubSource(provider.connection, profileID: "adult"))
        return LibraryClubsAPI(source: source, profileID: "adult") { provider }
    }

    @Test func creationAndJoinUseTheLibrarySessionAndProxyPrefix() async throws {
        let fixture = EnveLibraryFixtureServer([
            .init(status: 201, json: #"{"id":3}"#),
            .init(status: 201, json: #"{"id":8}"#),
            .init(status: 200, json: #"[{"id":3,"name":"Sunday","host":true}]"#),
            .init(status: 200, json: #"[{"id":14,"clubId":3,"bookId":41,"title":"Atlas","name":"Sunday","finishBy":null,"startsAt":null,"checkpoint":null}]"#),
        ])
        defer { fixture.close() }
        let api = try clubs(fixture)
        #expect(try await api.enter(.create("Sunday")) == 3)
        #expect(try await api.enter(.join(String(repeating: "A", count: 32))) == 8)
        let memberships = try await api.memberships()
        #expect(memberships.first?.host == true)
        let agenda = try await api.agenda()
        #expect(agenda.first?.clubId == 3)
        #expect(fixture.requests.map(\.url?.path) == [
            "/shelf/api/v1/clubs", "/shelf/api/v1/clubs/join", "/shelf/api/v1/clubs", "/shelf/api/v1/clubs/agenda",
        ])
        #expect(fixture.requests.map(\.httpMethod) == ["POST", "POST", "GET", "GET"])
        #expect(fixture.requests.allSatisfy {
            !$0.httpShouldHandleCookies && $0.value(forHTTPHeaderField: "Authorization") == "Bearer fixture-token"
        })
        #expect(try fixture.jsonBody(0) as? [String: String] == ["name": "Sunday"])
        #expect(try fixture.jsonBody(1) as? [String: String] == ["code": String(repeating: "a", count: 32)])
    }

    @Test func accountChangesNeverReuseARoom() async throws {
        let fixture = EnveLibraryFixtureServer([.init(status: 200, json: Self.room)])
        defer { fixture.close() }
        let api = try clubs(fixture)
        let original = fixture.provider.connection
        #expect(LibraryClubSource(original, profileID: "other") != api.source)
        fixture.provider.connection.token = "rotated"
        let room = try await api.room(3)
        #expect(room.id == 3)
        fixture.provider.connection.userId = "8"
        await #expect(throws: ProviderError.self) { try await api.memberships() }
        fixture.provider.connection = original
        fixture.provider.connection.url += "/elsewhere"
        await #expect(throws: ProviderError.self) { try await api.memberships() }
        fixture.provider.connection = original
        fixture.provider.connection.isArchived = true
        await #expect(throws: ProviderError.self) { try await api.memberships() }
        fixture.provider.connection = original
        fixture.provider.connection.isConnected = false
        await #expect(throws: ProviderError.self) { try await api.memberships() }
        fixture.provider.connection = original
        fixture.provider.connection.type = .bookOrbit
        await #expect(throws: ProviderError.self) { try await api.memberships() }
        #expect(fixture.requests.count == 1)
    }

    @Test func discussionUsesPrivateProgressAndHidesPostsAfterARewind() async throws {
        let fixture = EnveLibraryFixtureServer([
            .init(status: 200, json: Self.room),
            .init(status: 200, json: #"{"posts":[{"id":2,"author":"Lee","body":"Earlier","checkpoint":50,"postedAt":"2026-12-02T11:00:00Z","mine":false}],"next":null}"#),
            .init(status: 200, json: Self.room.replacingOccurrences(of: #""offline":50"#, with: #""offline":0"#)),
            .init(status: 403, json: "{}"),
        ])
        defer { fixture.close() }
        let api = try clubs(fixture)
        let model = LibraryClubRoomModel(api: api, club: LibraryClub(id: 3, name: "Sunday", host: true))
        await model.refresh()
        #expect(model.read?.unlocked == [0, 25, 50])
        #expect(model.read?.meeting?.going == 1)
        #expect(model.room?.ballot.first?.mine == true)
        model.select(100)
        #expect(model.checkpoint == 0)
        model.select(50)
        #expect(model.thread?.next == 250)
        await model.olderPosts()
        #expect(model.thread?.posts.map(\.body) == ["Earlier"])
        let page = try #require(fixture.requests.last?.url)
        #expect(page.path == "/shelf/api/v1/clubs/3/reads/14/posts")
        #expect(page.query == "checkpoint=50&before=250")
        await model.refresh()
        #expect(model.checkpoint == 0)
        #expect(model.thread?.posts.map(\.body) == ["Hello"])
        #expect(model.read?.thread(at: 50).posts.isEmpty == true)
        await model.refresh()
        #expect(model.room == nil && model.thread == nil)
    }

    @Test func mixedBookAndActionBodiesUseSeparateBookPickAndMeetingIDs() async throws {
        let fixture = EnveLibraryFixtureServer(Array(repeating: .init(status: 204, json: ""), count: 8))
        defer { fixture.close() }
        let api = try clubs(fixture)
        let book = Book(id: "41_ebook_412", title: "Atlas", providerId: api.source.id, source: .enveLibrary)
        #expect(api.source.bookID(for: book) == 41)
        let otherBook = Book(id: "41", title: "Other", providerId: UUID(), source: .enveLibrary)
        #expect(api.source.bookID(for: otherBook) == nil)
        try await api.update(3, .nominate(41))
        try await api.update(3, .vote(14))
        try await api.update(3, .start(14, finishBy: nil))
        try await api.update(3, .plan(14, startsAt: Date(timeIntervalSince1970: 0), checkpoint: 25))
        try await api.update(3, .attend(14, meeting: 70, attending: true))
        try await api.update(3, .discuss(14, checkpoint: 25, body: "Chapter two"))
        try await api.update(3, .remove(14, message: 231))
        try await api.update(3, .leave)
        #expect(fixture.requests.map(\.url?.lastPathComponent) == [
            "nominate", "vote", "start", "meeting", "attend", "discuss", "remove-post", "leave",
        ])
        #expect(try fixture.jsonBody(0) as? [String: Int] == ["bookId": 41])
        #expect(try fixture.jsonBody(1) as? [String: Int] == ["pickId": 14])
        #expect(try fixture.jsonBody(2) as? [String: Int] == ["pickId": 14])
        #expect(try fixture.jsonBody(3)["startsAt"] as? String == "1970-01-01T00:00:00Z")
        #expect(try fixture.jsonBody(4)["meetingId"] as? Int == 70)
        #expect(try fixture.jsonBody(4)["attending"] as? Bool == true)
        #expect(try fixture.jsonBody(5)["body"] as? String == "Chapter two")
        #expect(try fixture.jsonBody(6) as? [String: Int] == ["pickId": 14, "messageId": 231])
        #expect(try fixture.jsonBody(7).isEmpty)
    }
}
