import Foundation
import Testing

@testable import enve

@MainActor
struct EnveLibraryCompanionTests {
    private func audiobook(_ provider: EnveLibraryProvider, id: String = "41") -> Book {
        var book = Book(id: id, title: "Atlas", providerId: provider.connection.id, source: .enveLibrary)
        book.mediaType = .audiobook
        return book
    }

    @Test func listsValidUniqueCompanionsForThePlaybackBook() async throws {
        let fixture = EnveLibraryFixtureServer([.init(status: 200, json: """
            {"items":[
                {"bookId":7,"fileId":70,"title":"Maps","version":"2"},
                {"bookId":7,"fileId":70,"title":"Maps again","version":"3"},
                {"bookId":0,"fileId":71,"title":"Broken","version":"1"},
                {"bookId":8,"fileId":80,"title":"","version":"1"},
                {"bookId":9,"fileId":90,"title":"Glossary","version":""}
            ]}
            """)])
        defer { fixture.close() }

        let documents = try await fixture.provider.companionDocuments(for: audiobook(fixture.provider))

        #expect(documents.map(\.id) == ["7/70", "9/90"])
        #expect(documents.first?.version == "2")
        let url = try #require(fixture.requests.first?.url)
        #expect(url.path == "/api/v1/enve/companions")
        #expect(url.query == "book=41")
        #expect(fixture.requests.first?.httpMethod == "GET")
    }

    @Test func serversWithoutCompanionsReturnNoDocuments() async throws {
        let fixture = EnveLibraryFixtureServer([.init(status: 404, json: "{}")])
        defer { fixture.close() }

        #expect(try await fixture.provider.companionDocuments(for: audiobook(fixture.provider)).isEmpty)
    }

    @Test func rejectsBooksThatAreNotThisAccountsAudiobooks() async throws {
        let fixture = EnveLibraryFixtureServer([])
        defer { fixture.close() }
        var ebook = audiobook(fixture.provider)
        ebook.mediaType = .ebook

        await #expect(throws: (any Error).self) { try await fixture.provider.companionDocuments(for: ebook) }
        #expect(fixture.requests.isEmpty)
    }

    @Test func opensOnlyPDFContentFromTheAuthenticatedFileRoute() async throws {
        let fixture = EnveLibraryFixtureServer([
            .init(status: 200, json: "%PDF-1.7\n%fixture", headers: ["Content-Type": "application/pdf"]),
            .init(status: 200, json: "<html>no</html>", headers: ["Content-Type": "text/html"]),
            .init(status: 403, json: #"{"message":"Downloads are disabled for this account."}"#),
        ])
        defer { fixture.close() }
        let document = EnveLibraryProvider.CompanionDocument(bookId: 7, fileId: 70, title: "Maps", version: "2")

        let data = try await fixture.provider.companionPDF(document)
        #expect(data.starts(with: Data("%PDF-".utf8)))
        await #expect(throws: (any Error).self) { try await fixture.provider.companionPDF(document) }
        await #expect(throws: (any Error).self) { try await fixture.provider.companionPDF(document) }

        #expect(fixture.requests.map(\.url?.path) == Array(repeating: "/api/v1/books/7/files/70/content", count: 3))
        #expect(fixture.requests.allSatisfy { $0.value(forHTTPHeaderField: "Authorization") == "Bearer fixture-token" })
    }

    @Test func positionsAreIndependentPerAccountBookAndVersion() throws {
        let suite = "companion-positions-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = CompanionPDFPositionStore(defaults: defaults, limit: 2)
        var reader = ServerConnection(name: "Library", url: "https://library.invalid", type: .enveLibrary)
        reader.userId = "1"
        var other = reader
        other.userId = "2"
        let v1 = EnveLibraryProvider.CompanionDocument(bookId: 7, fileId: 70, title: "Maps", version: "1")
        let v2 = EnveLibraryProvider.CompanionDocument(bookId: 7, fileId: 70, title: "Maps", version: "2")
        let start = Date(timeIntervalSince1970: 1_800_000_000)

        store.save(.init(pageIndex: 4, scale: 1.5, updatedAt: start), connection: reader, document: v1)

        #expect(store.position(connection: reader, document: v1) == .init(pageIndex: 4, scale: 1.5, updatedAt: start))
        #expect(store.position(connection: other, document: v1) == nil)
        #expect(store.position(connection: reader, document: v2) == nil)

        store.save(.init(pageIndex: -1, scale: 1, updatedAt: start), connection: reader, document: v2)
        store.save(.init(pageIndex: 1, scale: .nan, updatedAt: start), connection: reader, document: v2)
        #expect(store.position(connection: reader, document: v2) == nil)

        store.save(.init(pageIndex: 2, scale: 1, updatedAt: start.addingTimeInterval(1)), connection: other, document: v1)
        store.save(.init(pageIndex: 3, scale: 1, updatedAt: start.addingTimeInterval(2)), connection: reader, document: v2)
        #expect(store.position(connection: reader, document: v1) == nil)
        #expect(store.position(connection: other, document: v1)?.pageIndex == 2)
        #expect(store.position(connection: reader, document: v2)?.pageIndex == 3)
    }
}
