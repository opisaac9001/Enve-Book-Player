import Foundation
import Testing

@testable import enve

@MainActor
struct EnveLibrarySpokenSearchTests {
    private typealias Passage = EnveLibraryProvider.SpokenPassage

    private let page = """
    {"items":[{"id":7,"book":41,"title":"Atlas","media":"a2","version":"r2",
    "text":"the river & the road","startMs":1500,"endMs":4200}],"next":7}
    """

    @Test func searchSendsOnlyTheExplicitPhraseAndCursor() async throws {
        let fixture = EnveLibraryFixtureServer([.init(status: 200, json: page), .init(status: 200, json: #"{"items":[],"next":null}"#)])
        defer { fixture.close() }
        let phrase = try #require(EnveLibraryProvider.SpokenPhrase("  the river & the road?  "))

        let first = try await fixture.provider.searchSpokenPassages(phrase)
        let second = try await fixture.provider.searchSpokenPassages(phrase, after: first.next)

        #expect(first.items.map(\.id) == [7])
        #expect(first.items.first?.title == "Atlas")
        #expect(second.items.isEmpty && second.next == nil)
        let queries = fixture.requests.map { URLComponents(url: $0.url!, resolvingAgainstBaseURL: false)! }
        #expect(queries.map(\.path) == ["/api/v1/enve/spoken", "/api/v1/enve/spoken"])
        #expect(queries[0].queryItems == [URLQueryItem(name: "q", value: "the river & the road?")])
        #expect(queries[1].queryItems == [
            URLQueryItem(name: "q", value: "the river & the road?"), URLQueryItem(name: "after", value: "7"),
        ])
        #expect(fixture.requests.allSatisfy { $0.httpMethod == "GET" && $0.url?.query?.contains("book") == false })
    }

    @Test(arguments: [
        #"{"items":[],"next":7}"#,
        #"{"items":[{"id":1,"book":41,"title":"A","media":"a1","version":"r","text":"t","startMs":-1,"endMs":2}],"next":null}"#,
        #"{"items":[{"id":1,"book":41,"title":"A","media":"a1","version":"r","text":"t","startMs":5,"endMs":2}],"next":null}"#,
        #"{"items":[{"id":1,"book":0,"title":"A","media":"a1","version":"r","text":"t","startMs":0,"endMs":2}],"next":null}"#,
        #"{"items":[{"id":1,"book":41,"title":"A","media":"","version":"r","text":"t","startMs":0,"endMs":2}],"next":null}"#,
    ])
    func searchRejectsMalformedPages(json: String) async throws {
        let fixture = EnveLibraryFixtureServer([.init(status: 200, json: json)])
        defer { fixture.close() }
        let phrase = try #require(EnveLibraryProvider.SpokenPhrase("river"))
        await #expect(throws: (any Error).self) {
            _ = try await fixture.provider.searchSpokenPassages(phrase, after: 7)
        }
    }

    @Test func serversWithoutSpokenSearchReportUnavailable() async throws {
        let fixture = EnveLibraryFixtureServer([.init(status: 404, json: "{}")])
        defer { fixture.close() }
        let phrase = try #require(EnveLibraryProvider.SpokenPhrase("river"))
        await #expect(throws: LibraryServiceProvider.FeatureError.unavailable) {
            _ = try await fixture.provider.searchSpokenPassages(phrase)
        }
        #expect(LibraryNarrationSearch.message(for: LibraryServiceProvider.FeatureError.unavailable) == "This server doesn't offer narration search.")
    }

    @Test func phrasesAreTrimmedAndBounded() {
        #expect(EnveLibraryProvider.SpokenPhrase("   ") == nil)
        #expect(EnveLibraryProvider.SpokenPhrase(String(repeating: "a", count: 201)) == nil)
        #expect(EnveLibraryProvider.SpokenPhrase(String(repeating: "a", count: 200))?.text.count == 200)
    }

    @Test func passageStartsMapThroughTheIndexedManifest() throws {
        let manifest = try JSONDecoder().decode(LibraryServiceProvider.AudiobookManifestDTO.self, from: Data("""
        {"revision":"r2","chapters":[],"totalDurationMs":90000,"assets":[
            {"assetId":"a2","sequence":2,"format":"mp3","durationMs":30000},
            {"assetId":"a1","sequence":1,"format":"mp3","durationMs":60000}
        ]}
        """.utf8))
        func passage(media: String = "r2", version: String = "v1", startMs: Int64 = 61500) -> Passage {
            Passage(id: 1, book: 41, title: "Atlas", media: media, version: version, text: "t", startMs: startMs, endMs: startMs + 10)
        }

        #expect(EnveLibraryProvider.playbackSeconds(for: passage(), in: manifest) == 61.5)
        #expect(EnveLibraryProvider.playbackSeconds(for: passage(startMs: 0), in: manifest) == 0)
        #expect(EnveLibraryProvider.playbackSeconds(for: passage(version: "v2"), in: manifest) == 61.5)
        #expect(EnveLibraryProvider.playbackSeconds(for: passage(media: "a3"), in: manifest) == nil)
        #expect(EnveLibraryProvider.playbackSeconds(for: passage(startMs: 90000), in: manifest) == nil)
    }

    @Test func passageStartsNeedMeasuredDuration() throws {
        let manifest = try JSONDecoder().decode(LibraryServiceProvider.AudiobookManifestDTO.self, from: Data("""
        {"revision":"r2","chapters":[],"totalDurationMs":0,"assets":[
            {"assetId":"a1","sequence":1,"format":"mp3"},
            {"assetId":"a2","sequence":2,"format":"mp3","durationMs":30000}
        ]}
        """.utf8))
        let passage = Passage(id: 1, book: 41, title: "Atlas", media: "r2", version: "v1", text: "t", startMs: 10, endMs: 20)
        #expect(EnveLibraryProvider.playbackSeconds(for: passage, in: manifest) == nil)
    }
}
