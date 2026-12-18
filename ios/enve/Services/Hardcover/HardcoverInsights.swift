#if os(iOS)
import Foundation

struct HardcoverInsightsPreferences: Codable, Equatable {
    var importHistory = false
    var importRatings = false
    var importReviews = false
    var importLists = false
    var importWant = false
    var importGoals = false
    var importSeries = false
    var ownRecommendations = false
    var friendRecommendations = false
    var notifyNewlyAvailable = false
    var availableOnly = false
    var hideFinished = false

    var importsAnything: Bool {
        importHistory || importRatings || importReviews || importLists || importWant || importGoals || importSeries
            || ownRecommendations || friendRecommendations
    }
}

struct HardcoverInsightsNote: Codable, Equatable, Identifiable {
    let remoteId: Int
    var title: String
    var text: String
    /// The Hardcover review this note was last reconciled with; publishing compares it against a fresh read.
    var baseline: String?
    var editedAt: Date

    var id: Int { remoteId }
    var hasUnpublishedChanges: Bool { HardcoverInsights.reviewText(text) != HardcoverInsights.reviewText(baseline) }
}

struct HardcoverInsightsGoal: Codable, Equatable {
    let year: Int
    let target: Int
    let current: Int
    var archived = false

    var isMet: Bool { target > 0 && current >= target }
}

extension HardcoverInsightsGoal {
    enum CodingKeys: String, CodingKey { case year, target, current, archived }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        year = try container.decode(Int.self, forKey: .year)
        target = try container.decode(Int.self, forKey: .target)
        current = try container.decode(Int.self, forKey: .current)
        archived = try container.decodeIfPresent(Bool.self, forKey: .archived) ?? false
    }
}

struct HardcoverInsightsArchive: Codable {
    var preferences = HardcoverInsightsPreferences()
    var books: [HardcoverTransferBook] = []
    var available: Set<Int>?
    var newlyAvailable: Set<Int> = []
    var notes: [Int: HardcoverInsightsNote] = [:]
    var goals: [Int: HardcoverInsightsGoal] = [:]
    var friendPicks: [HardcoverFriendPick]?
    var scannedAt: Date?
}

struct HardcoverInsights {
    struct Item: Identifiable {
        let remote: HardcoverTransferBook
        let local: [Book]

        var id: Int { remote.id }
        var isAvailable: Bool { !local.isEmpty }
        var isFinished: Bool { remote.status == HardcoverReadingStatus.finished.rawValue || local.contains(where: \.isFinished) }
        var status: HardcoverReadingStatus? { remote.status.flatMap(HardcoverReadingStatus.init(rawValue:)) }
    }

    struct Read: Identifiable {
        let id: String
        let item: Item
        let started: Date?
        let finished: Date?
        let number: Int

        var isReread: Bool { number > 1 }
    }

    struct YearTotal: Identifiable {
        let year: Int
        let finished: Int
        let goal: HardcoverInsightsGoal?

        var id: Int { year }
    }

    struct Collection: Identifiable {
        let name: String
        let items: [Item]

        var id: String { name }
    }

    struct Series: Identifiable {
        let name: String
        let finished: Int
        let known: Int
        let missing: [Int]
        let next: Item?
        let nextLocal: Book?
        let nextNumber: Double?

        var id: String { name }
        var isComplete: Bool { missing.isEmpty && nextNumber == nil }
    }

    static let maximumSeriesGap = 200
    static let suggestionLimit = 20

    let items: [Item]
    let history: [Read]
    let years: [YearTotal]
    let availableNow: [Item]
    let wishList: [Item]
    let lists: [Collection]
    let inProgress: [Item]
    let setAside: [Item]
    let series: [Series]
    let favorites: [Item]
    let suggestions: [Book]
    let availableIds: Set<Int>
    /// Library books matched to Hardcover ids that the account has not read, started or dismissed.
    let friendCandidates: Set<Int>
    private let statusByLocalKey: [String: Int]
    private let localByRemote: [Int: [Book]]

    init(remote: [HardcoverTransferBook], books: [Book], matches: [HardcoverCandidate],
         goals: [Int: HardcoverInsightsGoal] = [:]) {
        let booksByKey = Dictionary(books.map { ($0.stableId, $0) }, uniquingKeysWith: { first, _ in first })
        let remoteById = Dictionary(remote.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        var localByRemote: [Int: [Book]] = [:]
        var statusByLocalKey: [String: Int] = [:]
        for match in matches {
            guard let remoteId = match.remoteId, let book = booksByKey[match.key] else { continue }
            localByRemote[remoteId, default: []].append(book)
            if let status = remoteById[remoteId]?.status { statusByLocalKey[match.key] = status }
        }
        self.statusByLocalKey = statusByLocalKey
        self.localByRemote = localByRemote
        availableIds = Set(localByRemote.keys).intersection(remoteById.keys)
        friendCandidates = Set(localByRemote.compactMap { remoteId, locals in
            let status = remoteById[remoteId]?.status
            return status.map(Self.friendExcluded.contains) == true || locals.allSatisfy(\.isFinished) ? nil : remoteId
        })

        let items = remoteById.values
            .filter { $0.status != HardcoverReadingStatus.ignored.rawValue }
            .map { Item(remote: $0, local: localByRemote[$0.id] ?? []) }
            .sorted { Self.titleOrder($0.remote, $1.remote) }
        self.items = items

        let history = Self.history(items)
        self.history = history
        years = Self.years(history, goals: goals)

        let want = items.filter { $0.remote.status == HardcoverReadingStatus.wantToRead.rawValue }
        availableNow = want.filter(\.isAvailable)
        wishList = want.filter { !$0.isAvailable }

        var listed: [String: [Item]] = [:]
        for item in items {
            for name in Set(item.remote.lists.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }) where !name.isEmpty {
                listed[name, default: []].append(item)
            }
        }
        lists = listed.map { Collection(name: $0.key, items: $0.value) }
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }

        inProgress = items.filter { $0.remote.status == HardcoverReadingStatus.currentlyReading.rawValue }
            .sorted { ($0.remote.progress ?? 0) > ($1.remote.progress ?? 0) }
        setAside = items.filter {
            $0.remote.status == HardcoverReadingStatus.didNotFinish.rawValue || $0.remote.status == HardcoverReadingStatus.paused.rawValue
        }
        series = Self.series(items, books: books)

        let favorites = items.filter { ($0.remote.rating ?? 0) >= 4 }
            .sorted { ($0.remote.rating ?? 0) == ($1.remote.rating ?? 0) ? Self.titleOrder($0.remote, $1.remote) : ($0.remote.rating ?? 0) > ($1.remote.rating ?? 0) }
        self.favorites = favorites
        suggestions = Self.suggestions(favorites: favorites, books: books, statusByLocalKey: statusByLocalKey)
    }

    func months(in year: Int) -> [Int] {
        var counts = Array(repeating: 0, count: 12)
        for read in history {
            guard let finished = read.finished else { continue }
            let parts = Self.calendar.dateComponents([.year, .month], from: finished)
            if parts.year == year, let month = parts.month { counts[month - 1] += 1 }
        }
        return counts
    }

    func status(for book: Book) -> HardcoverReadingStatus? {
        statusByLocalKey[book.stableId].flatMap(HardcoverReadingStatus.init(rawValue:))
    }

    func local(for remoteId: Int) -> [Book] {
        localByRemote[remoteId] ?? []
    }

    private static let friendExcluded: Set<Int> = [
        HardcoverReadingStatus.currentlyReading.rawValue, HardcoverReadingStatus.finished.rawValue,
        HardcoverReadingStatus.didNotFinish.rawValue, HardcoverReadingStatus.ignored.rawValue,
    ]

    static func newlyAvailable(current: Set<Int>, previous: Set<Int>?) -> Set<Int> {
        guard let previous else { return [] }
        return current.subtracting(previous)
    }

    static func reviewText(_ text: String?) -> String? {
        guard let trimmed = text?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else { return nil }
        return trimmed
    }

    static func day(_ string: String?) -> Date? {
        guard let string, string.count >= 10 else { return nil }
        return try? Date(String(string.prefix(10)), strategy: dayFormat)
    }

    static let calendar: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .gmt
        return calendar
    }()

    private static let dayFormat = Date.ISO8601FormatStyle(timeZone: .gmt).year().month().day()

    private static func history(_ items: [Item]) -> [Read] {
        var reads: [Read] = []
        for item in items {
            let ordered = item.remote.reads.sorted {
                ($0.started ?? $0.finished ?? "", $0.id) < ($1.started ?? $1.finished ?? "", $1.id)
            }
            for (index, read) in ordered.enumerated() {
                reads.append(Read(id: "\(item.id)-\(read.id)", item: item, started: day(read.started),
                                  finished: day(read.finished), number: index + 1))
            }
            if ordered.isEmpty, item.remote.status == HardcoverReadingStatus.finished.rawValue {
                reads.append(Read(id: "\(item.id)-undated", item: item, started: nil, finished: nil, number: 1))
            }
        }
        return reads.sorted { lhs, rhs in
            switch (lhs.finished ?? lhs.started, rhs.finished ?? rhs.started) {
            case let (left?, right?): left == right ? lhs.id < rhs.id : left > right
            case (.some, nil): true
            case (nil, .some): false
            case (nil, nil): lhs.id < rhs.id
            }
        }
    }

    private static func years(_ history: [Read], goals: [Int: HardcoverInsightsGoal]) -> [YearTotal] {
        var totals: [Int: Int] = [:]
        for read in history {
            if let finished = read.finished { totals[calendar.component(.year, from: finished), default: 0] += 1 }
        }
        return Set(totals.keys).union(goals.keys).sorted(by: >)
            .map { YearTotal(year: $0, finished: totals[$0] ?? 0, goal: goals[$0]) }
    }

    private static func series(_ items: [Item], books: [Book]) -> [Series] {
        let grouped = Dictionary(grouping: items.filter { matchKey($0.remote.series) != nil }) { matchKey($0.remote.series)! }
        let localGrouped = Dictionary(grouping: books.filter { matchKey($0.series) != nil }) { matchKey($0.series)! }
        return grouped.compactMap { key, members -> Series? in
            guard members.contains(where: \.isFinished), let name = members.first?.remote.series else { return nil }
            let locals = localGrouped[key] ?? []
            let finishedNumbers = Set(members.filter(\.isFinished).compactMap(\.remote.seriesNumber))
                .union(locals.filter(\.isFinished).compactMap { $0.seriesNumber.map(Double.init) })
            let known = Set(members.compactMap(\.remote.seriesNumber)).union(locals.compactMap { $0.seriesNumber.map(Double.init) })
            let highest = Int(known.filter { $0 > 0 && $0 <= Double(maximumSeriesGap) && $0 == $0.rounded() }.max() ?? 0)
            let missing = (1...max(highest, 1)).filter { highest > 0 && !known.contains(Double($0)) }

            let unreadRemote = members.filter {
                !$0.isFinished && $0.remote.status != HardcoverReadingStatus.didNotFinish.rawValue
            }.compactMap(\.remote.seriesNumber)
            let unreadLocal = locals.filter { !$0.isFinished }.compactMap { $0.seriesNumber.map(Double.init) }
            let nextNumber = (unreadRemote + unreadLocal).filter { !finishedNumbers.contains($0) }.min()
            let next = nextNumber.flatMap { number in members.first { $0.remote.seriesNumber == number } }
            let nextLocal = next?.local.first ?? nextNumber.flatMap { number in
                locals.first { $0.seriesNumber.map(Double.init) == number && !$0.isFinished }
            }
            return Series(name: name, finished: members.filter(\.isFinished).count, known: known.count,
                          missing: missing, next: next, nextLocal: nextLocal, nextNumber: nextNumber)
        }
        .sorted { lhs, rhs in
            lhs.isComplete == rhs.isComplete
                ? lhs.name.localizedStandardCompare(rhs.name) == .orderedAscending
                : !lhs.isComplete
        }
    }

    private static func suggestions(favorites: [Item], books: [Book], statusByLocalKey: [String: Int]) -> [Book] {
        let authors = Set(favorites.compactMap { matchKey($0.remote.author) })
        guard !authors.isEmpty else { return [] }
        let settled: Set<Int> = [HardcoverReadingStatus.finished.rawValue, HardcoverReadingStatus.didNotFinish.rawValue,
                                 HardcoverReadingStatus.ignored.rawValue]
        var seen = Set<String>()
        var result: [Book] = []
        for book in books.sorted(by: { $0.title.localizedStandardCompare($1.title) == .orderedAscending }) {
            guard let author = matchKey(book.author), authors.contains(author), !book.isStarted, !book.isFinished,
                  !(statusByLocalKey[book.stableId].map(settled.contains) ?? false),
                  seen.insert("\(matchKey(book.title) ?? "")|\(author)").inserted else { continue }
            result.append(book)
            if result.count == suggestionLimit { break }
        }
        return result
    }

    private static func matchKey(_ value: String?) -> String? {
        guard let folded = value?.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
            .trimmingCharacters(in: .whitespacesAndNewlines), !folded.isEmpty else { return nil }
        return folded
    }

    private static func titleOrder(_ lhs: HardcoverTransferBook, _ rhs: HardcoverTransferBook) -> Bool {
        let order = lhs.title.localizedStandardCompare(rhs.title)
        return order == .orderedSame ? lhs.id < rhs.id : order == .orderedAscending
    }
}
#endif
