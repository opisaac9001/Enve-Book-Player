#if !os(tvOS)
import Foundation

nonisolated enum WebStoryFollowSource: Codable, Hashable, Sendable {
    case ao3(workURL: URL)
    case royalRoad(fictionURL: URL)
    case forum(WebForumThread, pageSize: Int?)
    case feed(URL)

    var url: URL {
        switch self {
        case .ao3(let url), .royalRoad(let url), .feed(let url): url
        case .forum(let thread, _): thread.threadURL
        }
    }

    var isFeed: Bool {
        if case .feed = self { return true }
        return false
    }
}

nonisolated struct WebStoryEPUBChapter: Codable, Hashable, Sendable {
    let sourceID: String
    let title: String
    let url: URL?
    let path: String
    let sha256: String

    var href: String { "OEBPS/\(path)" }

    static let localSourcePrefix = "local:"
    var isLocal: Bool { sourceID.hasPrefix(Self.localSourcePrefix) }

    /// Matches reader hrefs that may be root-relative, OPF-relative or carry a fragment.
    static func matches(_ candidate: String, _ href: String) -> Bool {
        var value = candidate.split(separator: "#", maxSplits: 1).first.map(String.init) ?? ""
        value = value.removingPercentEncoding ?? value
        while value.hasPrefix("/") { value.removeFirst() }
        return value == href || "OEBPS/\(value)" == href
    }
}

nonisolated struct WebStoryEPUBManifest: Codable, Hashable, Sendable {
    let identifier: String
    let language: String
    let chapters: [WebStoryEPUBChapter]
    let hasCover: Bool
}

nonisolated struct WebStoryFollowBook: Codable, Hashable, Sendable {
    let bookID: String
    let relativePath: String
    var revisionSHA256: String
    var manifest: WebStoryEPUBManifest
}

nonisolated struct WebStoryFollowItem: Codable, Hashable, Identifiable, Sendable {
    let sourceID: String
    let title: String
    let url: URL
    var publishedAt: Date? = nil
    var contentHTML: String? = nil

    var id: String { sourceID }
}

nonisolated struct WebStoryFollow: Codable, Hashable, Identifiable, Sendable {
    let id: UUID
    var source: WebStoryFollowSource
    var title: String
    var author: String?
    var siteName: String
    var coverURL: URL?
    var excerpt = ""
    var book: WebStoryFollowBook?
    var ao3StandaloneChapter: URL?
    var seenSourceIDs: [String] = []
    var pending: [WebStoryFollowItem] = []
    var unreadHrefs: [String] = []
    var updatedAt: Date?
    var revisionSummary: String?
    var titleFilter: String?
    var lastPublishedAt: Date?
    var publicationGap: Double?
    var autoUpdate = true
    var lastCheckedAt: Date?
    var nextCheckAt: Date
    var failureCount = 0
    var lastFailure: String?

    static let maxSeenSourceIDs = 2000
    static let maxPendingItems = 100
    static let maxPendingContentBytes = 512 * 1024

    var newChapterCount: Int { unreadHrefs.count }
    var badgeCount: Int { unreadHrefs.count + pending.count }

    /// Keeps unread chapters in current spine order and drops hrefs the book no longer has.
    mutating func addUnread(_ hrefs: [String]) {
        let wanted = Set(unreadHrefs).union(hrefs)
        unreadHrefs = (book?.manifest.chapters ?? []).map(\.href).filter(wanted.contains)
    }

    mutating func markRead(href: String) {
        guard let normalized = book?.manifest.chapters.first(where: { WebStoryEPUBChapter.matches(href, $0.href) })?.href else { return }
        unreadHrefs.removeAll { $0 == normalized }
    }
}

nonisolated extension WebStoryFollow {
    private enum CodingKeys: String, CodingKey {
        case id, source, title, author, siteName, coverURL, excerpt, book, seenSourceIDs, pending, unreadHrefs, updatedAt
        case revisionSummary, titleFilter, lastPublishedAt, publicationGap, autoUpdate, lastCheckedAt, nextCheckAt, failureCount, lastFailure, newChapterCount
    }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(UUID.self, forKey: .id)
        source = try c.decode(WebStoryFollowSource.self, forKey: .source)
        title = try c.decode(String.self, forKey: .title)
        author = try c.decodeIfPresent(String.self, forKey: .author)
        siteName = try c.decode(String.self, forKey: .siteName)
        coverURL = try c.decodeIfPresent(URL.self, forKey: .coverURL)
        excerpt = try c.decodeIfPresent(String.self, forKey: .excerpt) ?? ""
        book = try c.decodeIfPresent(WebStoryFollowBook.self, forKey: .book)
        seenSourceIDs = try c.decodeIfPresent([String].self, forKey: .seenSourceIDs) ?? []
        pending = try c.decodeIfPresent([WebStoryFollowItem].self, forKey: .pending) ?? []
        updatedAt = try c.decodeIfPresent(Date.self, forKey: .updatedAt)
        titleFilter = try c.decodeIfPresent(String.self, forKey: .titleFilter)
        lastPublishedAt = try c.decodeIfPresent(Date.self, forKey: .lastPublishedAt)
        publicationGap = try c.decodeIfPresent(Double.self, forKey: .publicationGap)
        revisionSummary = try c.decodeIfPresent(String.self, forKey: .revisionSummary)
        autoUpdate = try c.decodeIfPresent(Bool.self, forKey: .autoUpdate) ?? true
        lastCheckedAt = try c.decodeIfPresent(Date.self, forKey: .lastCheckedAt)
        nextCheckAt = try c.decode(Date.self, forKey: .nextCheckAt)
        failureCount = try c.decodeIfPresent(Int.self, forKey: .failureCount) ?? 0
        lastFailure = try c.decodeIfPresent(String.self, forKey: .lastFailure)
        if let hrefs = try c.decodeIfPresent([String].self, forKey: .unreadHrefs) {
            unreadHrefs = hrefs
        } else {
            // Legacy follows stored only a count; the newest chapters are the ones it counted.
            let count = try c.decodeIfPresent(Int.self, forKey: .newChapterCount) ?? 0
            unreadHrefs = Array((book?.manifest.chapters ?? []).suffix(max(0, count)).map(\.href))
        }
    }

    func encode(to encoder: any Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(id, forKey: .id)
        try c.encode(source, forKey: .source)
        try c.encode(title, forKey: .title)
        try c.encodeIfPresent(author, forKey: .author)
        try c.encode(siteName, forKey: .siteName)
        try c.encodeIfPresent(coverURL, forKey: .coverURL)
        try c.encode(excerpt, forKey: .excerpt)
        try c.encodeIfPresent(book, forKey: .book)
        try c.encode(seenSourceIDs, forKey: .seenSourceIDs)
        try c.encode(pending, forKey: .pending)
        try c.encode(unreadHrefs, forKey: .unreadHrefs)
        try c.encodeIfPresent(updatedAt, forKey: .updatedAt)
        try c.encodeIfPresent(titleFilter, forKey: .titleFilter)
        try c.encodeIfPresent(lastPublishedAt, forKey: .lastPublishedAt)
        try c.encodeIfPresent(publicationGap, forKey: .publicationGap)
        try c.encodeIfPresent(revisionSummary, forKey: .revisionSummary)
        try c.encode(autoUpdate, forKey: .autoUpdate)
        try c.encodeIfPresent(lastCheckedAt, forKey: .lastCheckedAt)
        try c.encode(nextCheckAt, forKey: .nextCheckAt)
        try c.encode(failureCount, forKey: .failureCount)
        try c.encodeIfPresent(lastFailure, forKey: .lastFailure)
    }
}

nonisolated enum WebStoryFollowSchedule {
    static let unknownInterval: TimeInterval = 12 * 3600
    static let minimumInterval: TimeInterval = 3 * 3600
    static let maximumInterval: TimeInterval = 30 * 86400
    static let readerOpenRetry: TimeInterval = 15 * 60

    static func nextCheck(after date: Date, failures: Int, lastPublishedAt: Date? = nil, publicationGap: Double? = nil) -> Date {
        guard failures <= 0 else {
            return date.addingTimeInterval(min(24 * 3600, 3600 * pow(2, Double(min(failures - 1, 5)))))
        }
        return date.addingTimeInterval(interval(at: date, lastPublishedAt: lastPublishedAt, publicationGap: publicationGap))
    }

    static func nextCheck(for follow: WebStoryFollow, after date: Date) -> Date {
        nextCheck(after: date, failures: follow.failureCount, lastPublishedAt: follow.lastPublishedAt, publicationGap: follow.publicationGap)
    }

    /// A quarter of the longer of the usual gap and the current silence, so quiet stories back off.
    static func interval(at date: Date, lastPublishedAt: Date?, publicationGap: Double?) -> TimeInterval {
        guard let lastPublishedAt, lastPublishedAt <= date else { return unknownInterval }
        let gap = publicationGap.flatMap { $0.isFinite && $0 > 0 ? $0 : nil } ?? 0
        let span = max(gap, date.timeIntervalSince(lastPublishedAt))
        return min(maximumInterval, max(minimumInterval, span / 4))
    }

    static func isDue(_ follow: WebStoryFollow, at date: Date) -> Bool {
        follow.autoUpdate && follow.nextCheckAt <= date
    }
}

nonisolated struct WebStoryFollowStore: Sendable {
    let fileURL: URL

    init(storage: ProfileStorageLocations) {
        fileURL = storage.applicationSupportDirectory.appendingPathComponent("Enve/WebStoryFollows.json")
    }

    func load() -> [WebStoryFollow] {
        guard let data = try? Data(contentsOf: fileURL) else { return [] }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        return (try? decoder.decode([WebStoryFollow].self, from: data)) ?? []
    }

    func save(_ follows: [WebStoryFollow]) throws {
        try FileManager.default.createDirectory(at: fileURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        try encoder.encode(follows).write(to: fileURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}
#endif
