#if os(iOS)
import Foundation
@preconcurrency import ReadiumShared
import Testing

@testable import enve

@MainActor
struct DownloadedBookSearchWindowTests {
    private func window(_ sides: [ReaderSearchSide], limit: Int = 2) -> DownloadedBookSearchWindow<Int> {
        var window = DownloadedBookSearchWindow<Int>(limit: limit)
        for (index, side) in sides.enumerated() where !window.isComplete(hasAnchor: true) {
            window.add(index, side: side)
        }
        return window
    }

    @Test func keepsNearestEarlierMatchesLateInABook() {
        let result = window(Array(repeating: .read, count: 500) + [.unread])
        #expect(result.before == [498, 499])
        #expect(result.earlierCount == 498)
        #expect(result.ahead == [500])
        #expect(!result.isComplete(hasAnchor: true))
    }

    @Test func stopsOnceAheadMatchesAreFull() {
        let result = window([.read, .unread, .unread, .unread, .unread])
        #expect(result.before == [0])
        #expect(result.ahead == [1, 2])
        #expect(result.moreAhead)
        #expect(result.isComplete(hasAnchor: true))
    }

    @Test func unknownMatchesAreBoundedAndStopOnlyWithoutPlacedMatches() {
        let unplaced = window([.unknown, .unknown, .unknown, .unknown])
        #expect(unplaced.unknown == [0, 1])
        #expect(unplaced.isComplete(hasAnchor: false))
        #expect(!unplaced.isComplete(hasAnchor: true))
        let mixed = window([.read, .unknown, .unknown, .unknown, .read])
        #expect(mixed.unknown == [1, 2])
        #expect(mixed.before == [0, 4])
        #expect(!mixed.isComplete(hasAnchor: true))
    }

    @Test func anchorPrefersSavedLocatorThenProgress() throws {
        let readingOrder = [Link(href: "a.xhtml", mediaType: .xhtml), Link(href: "b.xhtml", mediaType: .xhtml)]
        let locator = Locator(href: try #require(AnyURL(string: "b.xhtml")), mediaType: .xhtml, locations: .init(progression: 0.25, totalProgression: 0.6))
        let saved = DownloadedBookSearchWindow<Int>.anchor(epubLocator: try locator.jsonString(), ebookProgress: 0.1, readingOrder: readingOrder)
        #expect(saved == ReaderSearchPlace(resourceIndex: 1, progression: 0.25, totalProgression: 0.6))
        let progress = DownloadedBookSearchWindow<Int>.anchor(epubLocator: nil, ebookProgress: 0.4, readingOrder: readingOrder)
        #expect(progress == ReaderSearchPlace(resourceIndex: nil, progression: nil, totalProgression: 0.4))
        #expect(DownloadedBookSearchWindow<Int>.anchor(epubLocator: nil, ebookProgress: nil, readingOrder: readingOrder) == nil)
    }

    @Test func memoryIsReturnedOnceAndOnlyToItsOwner() {
        let memory = DownloadedBookSearchMemory<String>()
        let first = NSObject()
        let second = NSObject()
        memory.remember("tides", for: first)
        #expect(memory.take(for: second) == nil)
        #expect(memory.take(for: first) == nil)
        memory.remember("tides", for: first)
        #expect(memory.take(for: first) == "tides")
        #expect(memory.take(for: first) == nil)
    }
}
#endif
