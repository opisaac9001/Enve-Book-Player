#if os(iOS)
import Foundation

enum JournalHighlightSource: String, CaseIterable, Identifiable, Sendable {
    case hearthQuotes, personal, onThisDay

    var id: String { rawValue }

    var title: String {
        switch self {
        case .hearthQuotes: "Enve quotes"
        case .personal: "My highlights"
        case .onThisDay: "On this day"
        }
    }
}

struct JournalHighlightCandidate: Equatable, Sendable {
    let passageID: String
    let bookStableID: String
    let createdAt: Date
}

struct JournalHighlight: Identifiable {
    let book: Book
    let annotation: ReaderAnnotation
    let source: JournalHighlightSource

    var id: String { annotation.id }

    var exactLocator: String? {
        guard let locator = annotation.locator, !locator.isEmpty else { return nil }
        return EpubLocationBridge.compactReturnLocator(from: locator)
    }
}

@MainActor
struct JournalHighlightStore {
    private static let sourceKey = "journal.highlight.source"
    private static let dismissedKey = "journal.highlight.dismissedDay"
    private static let picksKey = "journal.highlight.picks"
    private static let excludedPassagesKey = "journal.highlight.excludedPassages"
    private static let excludedBooksKey = "journal.highlight.excludedBooks"

    let defaults: UserDefaults
    let profileID: String

    var source: JournalHighlightSource {
        defaults.string(forKey: Self.sourceKey).flatMap(JournalHighlightSource.init(rawValue:)) ?? .hearthQuotes
    }

    func setSource(_ source: JournalHighlightSource) {
        if source == .hearthQuotes {
            defaults.removeObject(forKey: Self.sourceKey)
        } else {
            defaults.set(source.rawValue, forKey: Self.sourceKey)
        }
    }

    var excludedPassages: Set<String> { Set(defaults.stringArray(forKey: Self.excludedPassagesKey) ?? []) }
    var excludedBooks: Set<String> { Set(defaults.stringArray(forKey: Self.excludedBooksKey) ?? []) }

    func setPassage(_ passageID: String, excluded: Bool) {
        update(Self.excludedPassagesKey, excludedPassages, member: passageID, included: excluded)
    }

    func setBook(_ bookStableID: String, excluded: Bool) {
        update(Self.excludedBooksKey, excludedBooks, member: bookStableID, included: excluded)
    }

    func isDismissed(_ source: JournalHighlightSource, on date: Date = .now, calendar: Calendar = .current) -> Bool {
        dismissedDays[source.rawValue] == ReadingGoalStore.dayKey(for: date, calendar: calendar)
    }

    func setDismissed(_ dismissed: Bool, source: JournalHighlightSource, on date: Date = .now, calendar: Calendar = .current) {
        var days = dismissedDays
        days[source.rawValue] = dismissed ? ReadingGoalStore.dayKey(for: date, calendar: calendar) : nil
        defaults.set(days, forKey: Self.dismissedKey)
    }

    func pick(
        from candidates: [JournalHighlightCandidate], source: JournalHighlightSource,
        on date: Date = .now, calendar: Calendar = .current
    ) -> JournalHighlightCandidate? {
        let dayKey = ReadingGoalStore.dayKey(for: date, calendar: calendar)
        let eligible = Self.eligible(
            candidates, source: source, on: date, calendar: calendar,
            excludedPassages: excludedPassages, excludedBooks: excludedBooks
        )
        var picks = defaults.dictionary(forKey: Self.picksKey) as? [String: [String: String]] ?? [:]
        if let saved = picks[source.rawValue], saved["day"] == dayKey,
           let kept = eligible.first(where: { $0.passageID == saved["passage"] }) {
            return kept
        }
        let chosen = Self.choose(eligible, profileID: profileID, dayKey: dayKey, source: source)
        picks[source.rawValue] = chosen.map { ["day": dayKey, "passage": $0.passageID] }
        defaults.set(picks, forKey: Self.picksKey)
        return chosen
    }

    static func eligible(
        _ candidates: [JournalHighlightCandidate], source: JournalHighlightSource, on date: Date, calendar: Calendar,
        excludedPassages: Set<String>, excludedBooks: Set<String>
    ) -> [JournalHighlightCandidate] {
        guard source != .hearthQuotes else { return [] }
        var local = Calendar(identifier: .gregorian)
        local.timeZone = calendar.timeZone
        let today = local.dateComponents([.year, .month, .day], from: date)
        return candidates.filter { candidate in
            guard !excludedPassages.contains(candidate.passageID), !excludedBooks.contains(candidate.bookStableID) else { return false }
            guard source == .onThisDay else { return true }
            let saved = local.dateComponents([.year, .month, .day], from: candidate.createdAt)
            return saved.month == today.month && saved.day == today.day && saved.year! < today.year!
        }
    }

    static func choose(
        _ eligible: [JournalHighlightCandidate], profileID: String, dayKey: String, source: JournalHighlightSource
    ) -> JournalHighlightCandidate? {
        guard !eligible.isEmpty else { return nil }
        let ordered = eligible.sorted { $0.passageID < $1.passageID }
        // FNV-1a rather than Hasher, whose per-launch seed would change the pick between launches on the same day.
        var hash: UInt64 = 0xcbf2_9ce4_8422_2325
        for byte in "\(profileID)|\(dayKey)|\(source.rawValue)".utf8 {
            hash = (hash ^ UInt64(byte)) &* 0x0000_0100_0000_01b3
        }
        return ordered[Int(hash % UInt64(ordered.count))]
    }

    private var dismissedDays: [String: String] {
        defaults.dictionary(forKey: Self.dismissedKey) as? [String: String] ?? [:]
    }

    private func update(_ key: String, _ current: Set<String>, member: String, included: Bool) {
        var next = current
        if included { next.insert(member) } else { next.remove(member) }
        if next.isEmpty {
            defaults.removeObject(forKey: key)
        } else {
            defaults.set(next.sorted(), forKey: key)
        }
    }
}

@MainActor
enum JournalHighlightResolver {
    static func store(for session: ProfileSession) -> JournalHighlightStore {
        JournalHighlightStore(defaults: session.defaults, profileID: session.profile.id)
    }

    static func source(for session: ProfileSession) -> JournalHighlightSource {
        session.preferences.readingEnabled ? store(for: session).source : .hearthQuotes
    }

    static func today(
        source: JournalHighlightSource, session: ProfileSession, now: Date = .now, calendar: Calendar = .current
    ) async -> JournalHighlight? {
        guard source != .hearthQuotes, session.preferences.readingEnabled else { return nil }
        let quotes = await session.engine.journal.marginaliaEntries().flatMap { entry in
            entry.annotations.filter { !$0.isRemotePlaceholder }.map { JournalQuote(book: entry.book, annotation: $0) }
        }
        let candidates = quotes.map {
            JournalHighlightCandidate(passageID: $0.annotation.id, bookStableID: $0.book.stableId, createdAt: $0.annotation.createdAt)
        }
        guard let pick = store(for: session).pick(from: candidates, source: source, on: now, calendar: calendar),
              let quote = quotes.first(where: { $0.annotation.id == pick.passageID })
        else { return nil }
        return JournalHighlight(book: quote.book, annotation: quote.annotation, source: source)
    }

    static func current(_ highlight: JournalHighlight, session: ProfileSession) async -> JournalHighlight? {
        let exclusions = store(for: session)
        guard !exclusions.excludedBooks.contains(highlight.book.stableId),
              !exclusions.excludedPassages.contains(highlight.annotation.id)
        else { return nil }
        return await verified(highlight, session: session)
    }

    static func verified(_ highlight: JournalHighlight, session: ProfileSession) async -> JournalHighlight? {
        guard !session.isRetired, session.preferences.readingEnabled,
              let book = await session.bookStore.book(stableId: highlight.book.stableId), book.mediaType == .ebook
        else { return nil }
        var saved = session.readerArtifacts.loadAnnotations(bookId: book.stableId)
        if book.stableId != book.id { saved += session.readerArtifacts.loadAnnotations(bookId: book.id) }
        guard let annotation = saved.first(where: { $0.id == highlight.annotation.id }), !annotation.isRemotePlaceholder,
              !annotation.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        else { return nil }
        return JournalHighlight(book: book, annotation: annotation, source: highlight.source)
    }
}
#endif
