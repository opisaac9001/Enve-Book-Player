#if os(iOS)
import Foundation
import Testing

@testable import enve

struct ReaderSearchPositionTests {
    private struct Hit {
        let name: String
        let place: ReaderSearchPlace?
    }

    private static func place(_ index: Int?, _ progression: Double?, total: Double? = nil) -> ReaderSearchPlace {
        ReaderSearchPlace(resourceIndex: index, progression: progression, totalProgression: total)
    }

    private static let anchor = place(2, 0.5, total: 0.4)

    @Test func earlierAndLaterResourcesDecideRegardlessOfProgression() {
        #expect(ReaderSearchPlacement.side(of: Self.place(1, 0.9), relativeTo: Self.anchor) == .read)
        #expect(ReaderSearchPlacement.side(of: Self.place(3, 0.0), relativeTo: Self.anchor) == .unread)
    }

    @Test func sameResourceBoundaryCountsAsRead() {
        #expect(ReaderSearchPlacement.side(of: Self.place(2, 0.5), relativeTo: Self.anchor) == .read)
        #expect(ReaderSearchPlacement.side(of: Self.place(2, 0.5001), relativeTo: Self.anchor) == .unread)
        #expect(ReaderSearchPlacement.side(of: Self.place(2, 0.1), relativeTo: Self.anchor) == .read)
    }

    @Test func sameResourceWithoutProgressionFallsBackToTotalProgression() {
        #expect(ReaderSearchPlacement.side(of: Self.place(2, nil, total: 0.41), relativeTo: Self.anchor) == .unread)
        #expect(ReaderSearchPlacement.side(of: Self.place(2, nil, total: 0.4), relativeTo: Self.anchor) == .read)
    }

    @Test func missingPositionsAreUnknown() {
        #expect(ReaderSearchPlacement.side(of: nil, relativeTo: Self.anchor) == .unknown)
        #expect(ReaderSearchPlacement.side(of: Self.place(1, 0.2), relativeTo: nil) == .unknown)
        #expect(ReaderSearchPlacement.side(of: Self.place(2, nil), relativeTo: Self.anchor) == .unknown)
        #expect(ReaderSearchPlacement.side(of: Self.place(nil, nil), relativeTo: Self.anchor) == .unknown)
        #expect(ReaderSearchPlacement.side(of: Self.place(nil, nil, total: 0.1), relativeTo: Self.anchor) == .read)
    }

    private static let hits = [
        Hit(name: "a", place: place(0, 0.3)),
        Hit(name: "b", place: place(2, 0.5)),
        Hit(name: "unknown", place: nil),
        Hit(name: "c", place: place(2, 0.7)),
        Hit(name: "d", place: place(4, 0.1)),
    ]

    private static func names(_ listing: ReaderSearchListing<Hit>) -> [String] {
        listing.rows.map { row in
            switch row {
            case .yourPlace: "|"
            case let .hit(hit, _): hit.name
            }
        }
    }

    @Test func dividerPrecedesFirstUnreadHitAndKeepsBookOrder() {
        let listing = ReaderSearchPlacement.listing(Self.hits, anchor: Self.anchor, place: \.place, hideUnread: false)
        #expect(Self.names(listing) == ["a", "b", "unknown", "|", "c", "d"])
        #expect(listing.hiddenCount == 0)
    }

    @Test func hideUnreadDropsFutureAndUnknownHits() {
        let listing = ReaderSearchPlacement.listing(Self.hits, anchor: Self.anchor, place: \.place, hideUnread: true)
        #expect(Self.names(listing) == ["a", "b", "|"])
        #expect(listing.hiddenCount == 3)
    }

    @Test func dividerLeadsWhenEveryHitIsAhead() {
        let ahead = [Hit(name: "c", place: Self.place(3, 0.1))]
        let listing = ReaderSearchPlacement.listing(ahead, anchor: Self.anchor, place: \.place, hideUnread: false)
        #expect(Self.names(listing) == ["|", "c"])
        let hidden = ReaderSearchPlacement.listing(ahead, anchor: Self.anchor, place: \.place, hideUnread: true)
        #expect(hidden.rows.isEmpty)
        #expect(hidden.hiddenCount == 1)
    }

    @Test func withoutAnchorListsWholeBookUnchanged() {
        let listing = ReaderSearchPlacement.listing(Self.hits, anchor: nil, place: \.place, hideUnread: true)
        #expect(Self.names(listing) == ["a", "b", "unknown", "c", "d"])
        #expect(listing.hiddenCount == 0)
    }
}
#endif
