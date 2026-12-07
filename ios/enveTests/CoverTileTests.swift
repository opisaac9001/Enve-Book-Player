import CoreGraphics
import Foundation
import Testing

@testable import enve

struct CoverTileTests {
    @Test @MainActor func siloExternalCoversDoNotReceiveServerCredentials() throws {
        let connection = ServerConnection(
            name: "Fixture", url: "https://silo.example", type: .silo,
            username: "fixture", password: "fixture-password", token: "fixture-token",
            customHeaders: ["X-Private-Header": "fixture-value"]
        )
        for value in [
            "https://images.example/poster.webp?X-Amz-Signature=fixture",
            "https://silo.example:8443/poster.webp",
            "http://silo.example/poster.webp",
            "https://silo.example.other.invalid/poster.webp",
        ] {
            let url = try #require(URL(string: value))
            #expect(CachedAsyncCoverImage.authHeaders(for: connection, coverURL: url).isEmpty)
        }
    }

    @Test @MainActor func siloServerCoversRetainAuthentication() throws {
        let connection = ServerConnection(
            name: "Fixture", url: "https://silo.example", type: .silo, token: "fixture-token",
            customHeaders: ["X-Private-Header": "fixture-value"]
        )
        for value in ["https://silo.example/poster.webp", "https://SILO.example:443/poster.webp"] {
            let url = try #require(URL(string: value))
            let headers = CachedAsyncCoverImage.authHeaders(for: connection, coverURL: url)
            #expect(headers["Authorization"] == "Bearer fixture-token")
            #expect(headers["X-Private-Header"] == "fixture-value")
        }
    }

    @Test @MainActor func otherProvidersKeepTheirCoverHeaderBehavior() throws {
        let connection = ServerConnection(
            name: "Fixture", url: "https://books.example", type: .audiobookshelf, token: "fixture-token"
        )
        let url = try #require(URL(string: "https://images.example/poster.webp"))
        #expect(CachedAsyncCoverImage.authHeaders(for: connection, coverURL: url)["Authorization"] == "Bearer fixture-token")
    }

    @Test func audiobookArtworkUsesSquareRatio() {
        let book = Book(id: "audio", title: "Audio", mediaType: .audiobook)

        #expect(book.hearthCoverRatio == 1)
    }

    @Test func ebookArtworkUsesPortraitRatio() {
        let book = Book(id: "ebook", title: "Ebook", mediaType: .ebook)

        #expect(book.hearthCoverRatio == 1.5)
    }
}
