import Foundation
import Testing

@testable import enve

@MainActor
struct EnveLibraryHistoryTests {
    @Test(arguments: [true, false])
    func onlyNativeHistoryLabelsTheClientAndSessionKind(native: Bool) async throws {
        let detail = """
        {"id":41,"libraryId":2,"title":"Atlas","files":[
            {"id":410,"role":"primary","format":"mp3","durationSeconds":80},
            {"id":412,"role":"content","format":"epub"}
        ]}
        """
        let fixture = LibraryFixtureServer<LibraryServiceProvider>([
            .init(status: 200, json: detail), .init(status: 204, json: ""),
            .init(status: 200, json: detail), .init(status: 204, json: ""),
        ], native: native)
        defer { fixture.close() }
        let provider = fixture.provider
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        for audio in [true, false] {
            var book = Book(id: audio ? "41" : "41_ebook_412", title: "Atlas",
                            providerId: provider.connection.id, source: native ? .enveLibrary : .bookOrbit)
            book.mediaType = audio ? .audiobook : .ebook
            let history = HistorySession(
                id: UUID().uuidString, bookId: book.uniqueId, mediaType: book.mediaType.rawValue,
                startTime: start, endTime: start.addingTimeInterval(20), durationSeconds: 20,
                startProgress: 0, endProgress: 0.25, progressDelta: 0.25,
                startLocation: nil, endLocation: nil, pagesRead: nil, source: .local
            )
            try await provider.uploadHistorySession(history, for: book)
        }
        #expect(fixture.requests.map(\.url?.path) == [
            "/api/v1/books/41", "/api/v1/books/files/410/sessions",
            "/api/v1/books/41", "/api/v1/books/files/412/sessions",
        ])
        for (index, kind) in [(1, "listen"), (3, "read")] {
            let body = try fixture.jsonBody(index)
            #expect(body["source"] as? String == (native ? "ios" : nil))
            #expect(body["sessionType"] as? String == (native ? kind : nil))
        }
    }
}
