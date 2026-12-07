import Foundation
import Testing

@testable import enve

nonisolated private let embyDuplicateTitlePage = #"""
{"Items":[
{"Name":"Annihilation","Id":"annihilation-vandermeer","Type":"MusicAlbum","AlbumArtist":"Jeff VanderMeer"},
{"Name":"Annihilation","Id":"annihilation-larson","Type":"MusicAlbum","AlbumArtists":[{"Name":"B.V. Larson","Id":"a1"}]},
{"Name":" annihilation ","Id":"annihilation-vandermeer-copy","Type":"MusicAlbum","AlbumArtist":"jeff vandermeer "},
{"Name":"Annihilation","Id":"annihilation-ebook","Type":"Book","AlbumArtist":"Jeff VanderMeer"},
{"Name":"Congo","Id":"congo-untagged","Type":"MusicAlbum"},
{"Name":"Congo","Id":"congo-crichton","Type":"MusicAlbum","AlbumArtist":"","ArtistItems":[{"Name":"Michael Crichton","Id":"a2"}]},
{"Name":"Congo","Id":"congo-bates","Type":"MusicAlbum","Artists":["Jeremy Bates"]},
{"Name":"Sphere","Id":"sphere-untagged","Type":"MusicAlbum"},
{"Name":"Sphere","Id":"sphere-untagged-copy","Type":"MusicAlbum"}
],"TotalRecordCount":9}
"""#

nonisolated private final class EmbyDuplicateTitleProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        guard let url = request.url else { return }
        let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(embyDuplicateTitlePage.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}

@MainActor
struct EmbyCatalogDeduplicationTests {
    @Test func sameTitleBooksByDifferentAuthorsSurviveBothImportPaths() async throws {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [EmbyDuplicateTitleProtocol.self]
        let session = URLSession(configuration: configuration)
        defer { session.invalidateAndCancel() }
        let provider = EmbyProvider(
            connection: ServerConnection(name: "Fixture", url: "https://emby.example.invalid", type: .emby, token: "fixture", userId: "user"),
            session: session
        )
        let expected = [
            "annihilation-vandermeer", "annihilation-larson", "annihilation-ebook",
            "congo-crichton", "congo-bates", "sphere-untagged",
        ]

        let books = try await provider.fetchBooks(libraryId: "library")
        #expect(books.map(\.id) == expected)

        let source = try await provider.makeCatalogBatchSource(
            libraryId: "library",
            resumeAfter: nil,
            expectedSnapshotIdentifier: nil
        )
        let batch = try #require(try await source.next())
        #expect(batch.books.map(\.id) == expected)
    }
}
