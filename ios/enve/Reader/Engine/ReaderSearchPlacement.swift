import Foundation
@preconcurrency import ReadiumShared

struct ReaderSearchPlace: Equatable, Sendable {
    let resourceIndex: Int?
    let progression: Double?
    let totalProgression: Double?
    var sideOfAnchor: ReaderSearchSide?

    init(resourceIndex: Int?, progression: Double?, totalProgression: Double?) {
        self.resourceIndex = resourceIndex
        self.progression = progression
        self.totalProgression = totalProgression
    }

    init(locator: Locator, readingOrder: [Link]) {
        self.init(
            resourceIndex: readingOrder.firstIndexWithHREF(locator.href),
            progression: locator.locations.progression,
            totalProgression: locator.locations.totalProgression
        )
    }
}

enum ReaderSearchSide: Equatable, Sendable {
    case read
    case unread
    case unknown
}

enum ReaderSearchRow<Item> {
    case hit(Item, ReaderSearchSide)
    case yourPlace
}

struct ReaderSearchListing<Item> {
    let rows: [ReaderSearchRow<Item>]
    let hiddenCount: Int
}

enum ReaderSearchPlacement {
    // A hit at exactly the reading position counts as read: it is on the page the reader left.
    static func side(of hit: ReaderSearchPlace?, relativeTo anchor: ReaderSearchPlace?) -> ReaderSearchSide {
        guard let hit, let anchor else { return .unknown }
        if let side = hit.sideOfAnchor { return side }
        if let hitIndex = hit.resourceIndex, let anchorIndex = anchor.resourceIndex {
            if hitIndex != anchorIndex { return hitIndex < anchorIndex ? .read : .unread }
            if let hitProgress = hit.progression, let anchorProgress = anchor.progression {
                return hitProgress <= anchorProgress ? .read : .unread
            }
        }
        if let hitTotal = hit.totalProgression, let anchorTotal = anchor.totalProgression {
            return hitTotal <= anchorTotal ? .read : .unread
        }
        return .unknown
    }

    static func listing<Item>(
        _ items: [Item],
        anchor: ReaderSearchPlace?,
        place: (Item) -> ReaderSearchPlace?,
        hideUnread: Bool
    ) -> ReaderSearchListing<Item> {
        guard anchor != nil else {
            return ReaderSearchListing(rows: items.map { .hit($0, .unknown) }, hiddenCount: 0)
        }
        var rows: [ReaderSearchRow<Item>] = []
        var hiddenCount = 0
        var placedDivider = false
        for item in items {
            let side = side(of: place(item), relativeTo: anchor)
            if hideUnread && side != .read {
                hiddenCount += 1
                continue
            }
            if side == .unread && !placedDivider {
                rows.append(.yourPlace)
                placedDivider = true
            }
            rows.append(.hit(item, side))
        }
        if !placedDivider && !rows.isEmpty {
            rows.append(.yourPlace)
        }
        return ReaderSearchListing(rows: rows, hiddenCount: hiddenCount)
    }
}
