#if os(iOS)
import Foundation

nonisolated enum InsightWordCatalog {
    nonisolated enum Scope: String, Sendable, CaseIterable {
        case frequent = "Frequent", rare = "Rare", once = "Once", distinctive = "Distinctive", library = "Library"
    }

    nonisolated enum Sort: String, Sendable, CaseIterable {
        case count = "Count", title = "Title", frequency = "General frequency", lift = "Lift"
    }

    nonisolated enum Rarity: Sendable, Equatable {
        case rare, everyday, unknown

        var label: String {
            switch self {
            case .rare: "Rare in general use"
            case .everyday: "Everyday word"
            case .unknown: "Not in the frequency list"
            }
        }
    }

    nonisolated struct Corpus: Sendable {
        let total: Int
        let otherCount: Int
    }

    nonisolated struct Status: Sendable, Equatable {
        var savedHere = false
        var savedBooks = 0
        var learned = false

        var saved: Bool { savedBooks > 0 }
    }

    nonisolated struct Collection: Identifiable, Sendable {
        let id: String
        let title: String
        let detail: String
        let systemImage: String
        let entries: [VocabEntry]
    }

    static let rareZipf = 4.0

    static func rarity(zipf: Double?) -> Rarity {
        guard let zipf else { return .unknown }
        return zipf <= rareZipf ? .rare : .everyday
    }

    static func perTenThousand(_ count: Int, of total: Int) -> Double {
        total > 0 ? Double(count) * 10_000 / Double(total) : 0
    }

    /// Ratio of this book's rate to the other analyzed books' rate, with half-count smoothing so absent words stay finite.
    static func lift(_ word: InsightWord, corpus: Corpus) -> Double? {
        guard corpus.otherCount > 0, corpus.total > 0 else { return nil }
        let here = Double(word.count) / Double(corpus.total)
        let elsewhere = (Double(word.elsewhere) + 0.5) / Double(corpus.otherCount)
        return here / elsewhere
    }

    static func isDistinctive(_ word: InsightWord, corpus: Corpus) -> Bool {
        corpus.otherCount > 0 && word.count >= 3
            && Double(word.count) / Double(corpus.total) > 2 * Double(word.elsewhere) / Double(corpus.otherCount)
    }

    static func select(
        _ words: [InsightWord],
        scope: Scope,
        search: String,
        hideCommon: Bool,
        corpus: Corpus,
        isCommon: (String) -> Bool,
        zipf: (String) -> Double?
    ) -> [InsightWord] {
        words.filter { word in
            guard search.isEmpty || word.term.localizedCaseInsensitiveContains(search)
                || word.forms.contains(where: { $0.localizedCaseInsensitiveContains(search) }) else { return false }
            if hideCommon, isCommon(word.term) { return false }
            switch scope {
            case .frequent, .library: return true
            case .rare: return rarity(zipf: zipf(word.term)) == .rare
            case .once: return word.count == 1 && word.elsewhere == 0
            case .distinctive: return isDistinctive(word, corpus: corpus)
            }
        }
    }

    static func sorted(_ words: [InsightWord], by sort: Sort, corpus: Corpus, zipf: (String) -> Double?) -> [InsightWord] {
        func byCount(_ a: InsightWord, _ b: InsightWord) -> Bool {
            a.count == b.count ? a.term < b.term : a.count > b.count
        }
        switch sort {
        case .count:
            return words.sorted(by: byCount)
        case .title:
            return words.sorted { $0.term.localizedStandardCompare($1.term) == .orderedAscending }
        case .frequency:
            let keyed = words.map { ($0, zipf($0.term) ?? .infinity) }
            return keyed.sorted { $0.1 == $1.1 ? byCount($0.0, $1.0) : $0.1 < $1.1 }.map(\.0)
        case .lift:
            let keyed = words.map { ($0, lift($0, corpus: corpus) ?? -1) }
            return keyed.sorted { $0.1 == $1.1 ? byCount($0.0, $1.0) : $0.1 > $1.1 }.map(\.0)
        }
    }

    static func normalizedLanguage(_ code: String?) -> String? {
        guard let code, !code.isEmpty else { return nil }
        let language = Locale.Language(identifier: code)
        return (language.languageCode?.identifier(.alpha2) ?? language.languageCode?.identifier ?? code).lowercased()
    }

    @MainActor static func statuses(_ entries: [VocabEntry], bookStableId: String) -> [String: Status] {
        var result: [String: Status] = [:]
        var books: [String: Set<String>] = [:]
        for entry in entries {
            let key = entry.word.lowercased()
            books[key, default: []].insert(entry.bookStableId)
            var status = result[key] ?? Status()
            if entry.bookStableId == bookStableId { status.savedHere = true }
            if entry.isMastered { status.learned = true }
            status.savedBooks = books[key]?.count ?? 0
            result[key] = status
        }
        return result
    }

    @MainActor static func collections(
        _ entries: [VocabEntry],
        languageCode: String?,
        bookStableId: String,
        zipf: (String) -> Double?
    ) -> [Collection] {
        let language = normalizedLanguage(languageCode)
        let active = entries.filter { !$0.isMastered }
        let pool = language.map { code in
            active.filter { $0.bookStableId == bookStableId || normalizedLanguage($0.sourceLanguage) == code }
        } ?? active
        var result: [Collection] = []
        if let language {
            let name = Locale.current.localizedString(forLanguageCode: language) ?? language
            result.append(Collection(id: "language", title: "\(name) vocabulary",
                                     detail: "Saved words in \(name) from any book", systemImage: "globe", entries: pool))
        }
        result.append(Collection(id: "book", title: "From this book", detail: "Words saved while reading this book",
                                 systemImage: "book", entries: pool.filter { $0.bookStableId == bookStableId }))
        result.append(Collection(id: "difficult", title: "Difficult words", detail: "Reviewed but still in the first boxes",
                                 systemImage: "exclamationmark.triangle",
                                 entries: pool.filter { $0.lastReviewedAt != nil && $0.studyBox <= 1 }))
        result.append(Collection(id: "rare", title: "Rare words", detail: "Uncommon in everyday \(language == nil ? "language" : "use")",
                                 systemImage: "sparkles",
                                 entries: pool.filter { rarity(zipf: zipf($0.word.lowercased())) == .rare }))
        return result.filter { !$0.entries.isEmpty }
    }

    static func curve(_ ranked: [InsightWord], including rank: Int?) -> [InsightReport.Point] {
        let step = max(1, ranked.count / 150)
        return ranked.enumerated().compactMap { index, word in
            guard index < 100 || index.isMultiple(of: step) || index == ranked.count - 1 || index + 1 == rank else { return nil }
            return InsightReport.Point(id: index + 1, title: word.term, words: word.count)
        }
    }
}
#endif
