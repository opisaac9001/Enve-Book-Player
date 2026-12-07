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
{"Name":"Sphere","Id":"sphere-untagged-copy","Type":"MusicAlbum"},
{"Name":"Sphere","Id":"sphere-untagged","Type":"MusicAlbum"}
],"TotalRecordCount":10}
"""#

nonisolated private final class EmbyDuplicateTitleProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        guard let url = request.url else { return }
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        let limit = query.first { $0.name == "Limit" }?.value
        let offset = query.first { $0.name == "StartIndex" }?.value.flatMap(Int.init)
        guard limit == "100", let offset, [0, 100, 200].contains(offset) else {
            client?.urlProtocol(self, didFailWithError: URLError(.badServerResponse))
            return
        }
        let data: Data
        if query.first(where: { $0.name == "ParentId" })?.value == "paged" {
            let items = (offset..<min(offset + 100, 203)).map {
                ["Id": "item-\($0)", "Name": "Same Title", "Type": "MusicAlbum"]
            }
            do {
                data = try JSONSerialization.data(withJSONObject: ["Items": items, "TotalRecordCount": 203])
            } catch {
                client?.urlProtocol(self, didFailWithError: error)
                return
            }
        } else {
            data = Data(embyDuplicateTitlePage.utf8)
        }
        let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: data)
        client?.urlProtocolDidFinishLoading(self)
    }
}

@MainActor
struct EmbyCatalogDeduplicationTests {
    @Test(arguments: ["library", "paged"])
    func preservesDistinctServerItemsAcrossBothImportPaths(libraryId: String) async throws {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [EmbyDuplicateTitleProtocol.self]
        let session = URLSession(configuration: configuration)
        defer { session.invalidateAndCancel() }
        let provider = EmbyProvider(
            connection: ServerConnection(name: "Fixture", url: "https://emby.example.invalid", type: .emby, token: "fixture", userId: "user"),
            session: session
        )
        let expected = libraryId == "paged" ? (0..<203).map { "item-\($0)" } : [
            "annihilation-vandermeer", "annihilation-larson", "annihilation-vandermeer-copy", "annihilation-ebook",
            "congo-untagged", "congo-crichton", "congo-bates", "sphere-untagged", "sphere-untagged-copy",
        ]

        let books = try await provider.fetchBooks(libraryId: libraryId)
        #expect(books.map(\.id) == expected)

        let source = try await provider.makeCatalogBatchSource(
            libraryId: libraryId,
            resumeAfter: nil,
            expectedSnapshotIdentifier: nil
        )
        var importedIDs: [String] = []
        while let batch = try await source.next() {
            importedIDs.append(contentsOf: batch.books.map(\.id))
        }
        #expect(importedIDs == expected)
    }
}
