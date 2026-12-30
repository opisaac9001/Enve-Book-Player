import Foundation
import Testing

@testable import enve

@MainActor
struct FindNarrationSearchTests {
    private func segment(_ id: String, _ start: TimeInterval, _ end: TimeInterval, _ text: String) -> TranscriptSegment {
        TranscriptSegment(
            id: id, bookStableId: "b", chapterId: nil, trackIndex: 0,
            startTime: start, endTime: end, text: text, confidence: nil, isFinal: true
        )
    }

    @Test func queryIsCollapsedBoundedAndRequiresTwoCharacters() {
        #expect(FindNarrationSearch.normalizedQuery("  the   red \n door ") == "the red door")
        #expect(FindNarrationSearch.normalizedQuery(" a ") == nil)
        let long = String(repeating: "x", count: 500)
        #expect(FindNarrationSearch.normalizedQuery(long)?.count == FindNarrationSearch.maximumQueryLength)
    }

    @Test func transcriptSearchHidesUnheardSegmentsAndIgnoresCaseAndAccents() {
        let segments = [
            segment("1", 0, 10, "She opened the Café door."),
            segment("2", 10, 20, "The cafe was empty."),
            segment("3", 20, 30, "Another cafe ahead."),
        ]
        let heard = FindNarrationSearch.transcriptMatches(segments, query: "cafe", heardThrough: 15)
        #expect(heard.map(\.start) == [0])
        let all = FindNarrationSearch.transcriptMatches(segments, query: "CAFÉ", heardThrough: nil)
        #expect(all.map(\.start) == [0, 10, 20])
    }

    @Test func chapterFallbackRespectsHeardBound() {
        let chapters = [
            Chapter(id: "c1", start: 0, end: 600, title: "The Storm", index: 0),
            Chapter(id: "c2", start: 600, end: 1200, title: "After the Storm", index: 1),
        ]
        #expect(FindNarrationSearch.chapterMatches(chapters, query: "storm", heardThrough: 300).map(\.id) == ["chapter-c1"])
        #expect(FindNarrationSearch.chapterMatches(chapters, query: "storm", heardThrough: nil).count == 2)
    }

    @Test func mergedResultsAreUniqueAndOrderedByTime() {
        let late = FindNarrationMatch(id: "b", source: .library, text: "late", start: 50)
        let early = FindNarrationMatch(id: "a", source: .transcript, text: "early", start: 5)
        #expect(FindNarrationSearch.merged([late, early], [late]).map(\.id) == ["a", "b"])
    }

    @Test func millisecondsRejectNonFiniteAndClampNegative() {
        #expect(FindNarrationSearch.milliseconds(12.3456) == 12_345)
        #expect(FindNarrationSearch.milliseconds(-4) == 0)
        #expect(FindNarrationSearch.milliseconds(.infinity) == nil)
    }

    @Test func spokenTextPageDecodesAndMapsToSeconds() throws {
        let json = Data("""
        {"items":[{"id":9,"book":4,"title":"One","media":"audio","version":"v2","text":"Hello there","startMs":61500,"endMs":63000}],"next":12,"version":"v2"}
        """.utf8)
        let page = try EnveLibraryProvider.decoder.decode(EnveLibraryProvider.SpokenTextPage.self, from: json)
        #expect(page.next == 12)
        let matches = FindNarrationSearch.libraryMatches(page.items)
        #expect(matches.first?.start == 61.5)
        #expect(matches.first?.id == "library-9")
    }
}
