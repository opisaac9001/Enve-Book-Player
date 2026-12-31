import Foundation
import Testing
@testable import enve

struct BookshelfSeriesTests {
    @Test func groupingPreservesFirstPositionAndScope() throws {
        let provider = UUID()
        var issues = (1...128).map {
            Book(id: String($0), title: "Issue \($0)", source: .komga, mediaType: .ebook,
                 series: "Saga", seriesNumber: $0, providerId: provider, libraryId: "comics")
        }
        issues[100].ebookProgress = 0.3
        issues[0].isFinished = true
        var other = issues[0]
        other.providerId = UUID()
        var separate = issues[1]
        separate.libraryId = "other"
        let grouped = BookshelfSeries.group([other] + Array(issues.reversed()) + [separate])
        #expect(grouped.shelf.map(\.id) == ["1", "128", "2"])
        #expect(grouped.boxes.count == 1)
        let box = try #require(grouped.boxes[issues[127].uniqueId])
        #expect(box.volumes.map(\.id) == issues.map(\.id))
        #expect(box.next?.id == "101")
        #expect(box.finished == 1)
    }
}
