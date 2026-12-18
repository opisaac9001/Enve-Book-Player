#if os(iOS)
import Foundation
@preconcurrency import ReadiumShared

// Keeps the matches nearest a book's saved place while a search streams through it in book order.
struct DownloadedBookSearchWindow<Item> {
    let limit: Int
    private(set) var before: [Item] = []
    private(set) var ahead: [Item] = []
    private(set) var unknown: [Item] = []
    private(set) var earlierCount = 0
    private(set) var moreAhead = false
    private(set) var moreUnknown = false

    init(limit: Int = 4) {
        self.limit = limit
    }

    // Once ahead matches are full nothing later can be nearer the saved place.
    func isComplete(hasAnchor: Bool) -> Bool { moreAhead || (!hasAnchor && moreUnknown) }

    mutating func add(_ item: Item, side: ReaderSearchSide) {
        switch side {
        case .read:
            before.append(item)
            if before.count > limit {
                before.removeFirst()
                earlierCount += 1
            }
        case .unread:
            if ahead.count < limit { ahead.append(item) } else { moreAhead = true }
        case .unknown:
            if unknown.count < limit { unknown.append(item) } else { moreUnknown = true }
        }
    }

    static func anchor(epubLocator: String?, ebookProgress: Double?, readingOrder: [Link]) -> ReaderSearchPlace? {
        if let epubLocator, let locator = try? Locator(jsonString: epubLocator) {
            return ReaderSearchPlace(locator: locator, readingOrder: readingOrder)
        }
        guard let progress = Book.normalizedFractionProgress(ebookProgress) else { return nil }
        return ReaderSearchPlace(resourceIndex: nil, progression: nil, totalProgression: progress)
    }
}

// Holds one profile's search between dismissing the sheet for a match and reopening it.
@MainActor
final class DownloadedBookSearchMemory<Snapshot> {
    private weak var owner: AnyObject?
    private var snapshot: Snapshot?

    func remember(_ snapshot: Snapshot, for owner: AnyObject) {
        self.owner = owner
        self.snapshot = snapshot
    }

    func take(for owner: AnyObject) -> Snapshot? {
        defer {
            self.owner = nil
            snapshot = nil
        }
        return self.owner === owner ? snapshot : nil
    }
}
#endif
