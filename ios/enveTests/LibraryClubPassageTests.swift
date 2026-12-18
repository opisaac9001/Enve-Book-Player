import Foundation
import Testing

@testable import enve

@MainActor
struct LibraryClubPassageTests {
    private let target = LibraryClub.Agenda(
        id: 21, clubId: 4, bookId: 15, title: "Tower", name: "Sunday",
        finishBy: nil, startsAt: nil, checkpoint: nil
    )

    private func room(pick: Int = 21, progress: Int = 70) -> BookOrbitFixtureProtocol.Reply {
        .init(status: 200, json: """
        {"id":4,"name":"Sunday","readers":2,"host":false,"restricted":false,"ballot":[],
         "current":{"id":\(pick),"bookId":15,"title":"Tower","progress":\(progress),"offline":25,
                    "posts":[],"olderCheckpoints":[]}}
        """)
    }

    private func source(_ server: EnveLibraryFixtureServer) throws -> LibraryClubsAPI {
        let provider = server.provider
        provider.connection.isConnected = true
        let source = try #require(LibraryClubSource(provider.connection, profileID: "reader"))
        return LibraryClubsAPI(source: source, profileID: "reader") { provider }
    }

    private func passage(_ api: LibraryClubsAPI) throws -> LibraryClubPassage {
        var book = Book(id: "15_ebook_115", title: "Tower", providerId: api.source.id, source: .enveLibrary)
        book.mediaType = .ebook
        let note = ReaderAnnotation(bookId: book.stableId, text: "The window", note: "Private thought")
        return try #require(LibraryClubPassage(source: api.source, book: book, annotation: note))
    }

    @Test func excerptRequiresAnExactBookAndLibraryAndNeverCopiesNotes() throws {
        let server = EnveLibraryFixtureServer([])
        defer { server.close() }
        let api = try source(server)
        var book = Book(id: "15_ebook_115", title: "Tower", providerId: api.source.id, source: .enveLibrary)
        book.mediaType = .ebook
        let other = ReaderAnnotation(bookId: "15_ebook_116", text: "Wrong file")
        #expect(LibraryClubPassage(source: api.source, book: book, annotation: other) == nil)
        let note = ReaderAnnotation(bookId: book.id, text: "The window", note: "Private thought")
        #expect(LibraryClubPassage(source: api.source, book: book, annotation: note)?.text == "The window")
        let another = Book(id: book.id, title: "Tower", mediaType: .ebook, providerId: UUID(), source: .enveLibrary)
        #expect(LibraryClubPassage(source: api.source, book: another, annotation: note) == nil)
        #expect(LibraryClubPassage.message(excerpt: "  ", comment: "Only a comment") == nil)
        #expect(LibraryClubPassage.message(excerpt: String(repeating: "a", count: 601), comment: "") == nil)
        #expect(LibraryClubPassage.message(excerpt: "Quote", comment: String(repeating: "a", count: 2000)) == nil)
    }

    @Test func rechecksTheDiscussionBeforePostingOnlyTheReviewedText() async throws {
        let server = EnveLibraryFixtureServer([room(), room(), .init(status: 204, json: "")])
        defer { server.close() }
        let api = try source(server)
        let passage = try passage(api)
        let points = try await passage.checkpoints(for: target, using: api)
        #expect(points == [0, 25, 50])
        #expect(server.requests.map(\.httpMethod) == ["GET"])
        let body = try #require(LibraryClubPassage.message(excerpt: passage.text, comment: " How? "))
        try await passage.share(with: target, checkpoint: 50, body: body, using: api)
        #expect(server.requests.map(\.url?.path) == ["/api/v1/clubs/4", "/api/v1/clubs/4", "/api/v1/clubs/4/discuss"])
        let posted = try server.jsonBody(2)
        #expect(posted["body"] as? String == "“The window”\n\nHow?")
        #expect(posted["pickId"] as? Int == 21)
        #expect(posted["checkpoint"] as? Int == 50)
        #expect(posted.keys.sorted() == ["body", "checkpoint", "pickId"])
    }

    @Test func changedPickOrRewindCannotReceiveAnOldDraft() async throws {
        let server = EnveLibraryFixtureServer([room(pick: 22), room(progress: 10)])
        defer { server.close() }
        let api = try source(server)
        let passage = try passage(api)
        for _ in 0..<2 {
            await #expect(throws: LibraryClubPassage.ShareError.self) {
                try await passage.share(with: target, checkpoint: 50, body: "Excerpt", using: api)
            }
        }
        #expect(server.requests.map(\.httpMethod) == ["GET", "GET"])
    }
}
