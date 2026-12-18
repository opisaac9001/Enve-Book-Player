#if os(iOS)
import Foundation

nonisolated struct LibraryInsightsBook: Identifiable, Sendable, Equatable {
    let id: String
    let title: String
    let author: String?
    let series: String?
    let seriesPosition: Double?
    let year: Int?
    let languageCode: String?
    let words: Int
    let sentences: Int
    let chapters: Int
    let meanSentenceWords: Double
    let diversity: Double?
    let rareShare: Double?
    let dialogueShare: Double
    let difficulty: Double
    let isFinished: Bool

    var languageKey: String { languageCode ?? "" }
    var meanChapterWords: Double { Double(words) / Double(max(1, chapters)) }
}

extension LibraryInsightsBook {
    nonisolated init(book: Book, analysis: BookAnalysis) {
        func clean(_ value: String?) -> String? {
            let trimmed = value?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            return trimmed.isEmpty ? nil : trimmed
        }
        self.init(
            id: book.stableId,
            title: book.title,
            author: clean(book.author) ?? clean(book.authors?.first),
            series: clean(book.series),
            seriesPosition: clean(book.seriesSequence ?? book.seriesNumber.map(String.init)).flatMap(Double.init),
            year: book.publishedYear.flatMap { $0 > 0 ? $0 : nil },
            languageCode: analysis.languageCode,
            words: analysis.totals.wordCount,
            sentences: analysis.totals.sentenceCount,
            chapters: analysis.chapters.filter { $0.wordCount > 0 }.count,
            meanSentenceWords: analysis.sentenceLengths.meanWords,
            diversity: analysis.mattr.value,
            rareShare: analysis.rareShare,
            dialogueShare: analysis.dialogueShare,
            difficulty: analysis.difficultyScore,
            isFinished: book.isFinished
        )
    }
}

nonisolated enum LibraryInsightsMetric: String, CaseIterable, Identifiable, Sendable {
    case difficulty, sentenceLength, diversity, rarity, dialogue, chapterLength, wordCount

    var id: String { rawValue }

    var title: String {
        switch self {
        case .difficulty: "Reading difficulty"
        case .sentenceLength: "Sentence complexity"
        case .diversity: "Vocabulary diversity"
        case .rarity: "Rare words"
        case .dialogue: "Dialogue density"
        case .chapterLength: "Chapter length"
        case .wordCount: "Word count"
        }
    }

    var symbol: String {
        switch self {
        case .difficulty: "gauge.with.dots.needle.67percent"
        case .sentenceLength: "text.alignleft"
        case .diversity: "textformat.abc"
        case .rarity: "sparkle.magnifyingglass"
        case .dialogue: "quote.bubble"
        case .chapterLength: "book.pages"
        case .wordCount: "number"
        }
    }

    func value(of book: LibraryInsightsBook) -> Double? {
        switch self {
        case .difficulty: book.difficulty
        case .sentenceLength: book.sentences > 0 ? book.meanSentenceWords : nil
        case .diversity: book.diversity
        case .rarity: book.rareShare
        case .dialogue: book.dialogueShare
        case .chapterLength: book.meanChapterWords
        case .wordCount: Double(book.words)
        }
    }

    func format(_ value: Double) -> String {
        switch self {
        case .difficulty: value.formatted(.number.precision(.fractionLength(0)))
        case .sentenceLength: "\(value.formatted(.number.precision(.fractionLength(1)))) words"
        case .diversity, .rarity, .dialogue: value.formatted(.percent.precision(.fractionLength(1)))
        case .chapterLength, .wordCount: "\(Int(value.rounded()).formatted()) words"
        }
    }

    /// Group value: ratios are weighted by words, sentence length by sentences, lengths are per book or per chapter.
    func aggregate(_ books: [LibraryInsightsBook]) -> Double? {
        switch self {
        case .wordCount:
            guard !books.isEmpty else { return nil }
            return Double(books.reduce(0) { $0 + $1.words }) / Double(books.count)
        case .chapterLength:
            let chapters = books.reduce(0) { $0 + $1.chapters }
            guard !books.isEmpty else { return nil }
            return Double(books.reduce(0) { $0 + $1.words }) / Double(max(1, chapters))
        case .sentenceLength:
            let sentences = books.reduce(0) { $0 + $1.sentences }
            guard sentences > 0 else { return nil }
            return books.reduce(0.0) { $0 + $1.meanSentenceWords * Double($1.sentences) } / Double(sentences)
        case .difficulty, .diversity, .rarity, .dialogue:
            var weight = 0.0
            var sum = 0.0
            for book in books {
                guard let value = value(of: book) else { continue }
                let w = Double(max(1, book.words))
                weight += w
                sum += value * w
            }
            return weight > 0 ? sum / weight : nil
        }
    }
}

nonisolated enum LibraryInsightsGrouping: String, CaseIterable, Identifiable, Sendable {
    case books, authors, series, decades

    var id: String { rawValue }

    var title: String {
        switch self {
        case .books: "Books"
        case .authors: "Authors"
        case .series: "Series"
        case .decades: "Decades"
        }
    }

    func key(for book: LibraryInsightsBook) -> String? {
        switch self {
        case .books: book.id
        case .authors: book.author
        case .series: book.series
        case .decades: book.year.map { "\($0 / 10 * 10)s" }
        }
    }
}

nonisolated struct LibraryInsightsRow: Identifiable, Sendable, Equatable {
    let id: String
    let title: String
    let subtitle: String?
    let bookIDs: [String]
    let value: Double
}

nonisolated struct LibraryInsightsLanguage: Identifiable, Sendable, Equatable {
    let id: String
    let bookCount: Int

    var name: String {
        id.isEmpty ? "Unknown language" : Locale.current.localizedString(forIdentifier: id) ?? id
    }
}

nonisolated struct LibraryInsightsTrait: Identifiable, Sendable, Equatable {
    let metric: LibraryInsightsMetric
    let value: Double
    /// Share of the language's books scoring at or below this value.
    let percentile: Double

    var id: String { metric.id }
}

nonisolated struct LibraryInsightsFingerprint: Identifiable, Sendable, Equatable {
    let author: String
    let bookIDs: [String]
    let words: Int
    let traits: [LibraryInsightsTrait]

    var id: String { author }
}

nonisolated struct LibraryInsightsSeries: Identifiable, Sendable, Equatable {
    let name: String
    /// Reading order: series position, then publication year, then title.
    let books: [LibraryInsightsBook]

    var id: String { name }
}

nonisolated enum LibraryInsightsSummary {
    static let fingerprintMetrics: [LibraryInsightsMetric] = [.difficulty, .sentenceLength, .diversity, .rarity, .dialogue, .chapterLength]

    static func languages(_ books: [LibraryInsightsBook]) -> [LibraryInsightsLanguage] {
        Dictionary(grouping: books, by: \.languageKey)
            .map { LibraryInsightsLanguage(id: $0.key, bookCount: $0.value.count) }
            .sorted { $0.bookCount == $1.bookCount ? $0.name < $1.name : $0.bookCount > $1.bookCount }
    }

    static func ranking(
        _ books: [LibraryInsightsBook],
        grouping: LibraryInsightsGrouping,
        metric: LibraryInsightsMetric,
        ascending: Bool = false
    ) -> [LibraryInsightsRow] {
        let rows: [LibraryInsightsRow]
        if grouping == .books {
            rows = books.compactMap { book in
                metric.value(of: book).map {
                    LibraryInsightsRow(id: book.id, title: book.title, subtitle: book.author, bookIDs: [book.id], value: $0)
                }
            }
        } else {
            rows = Dictionary(grouping: books) { grouping.key(for: $0) ?? "" }.compactMap { key, members in
                guard !key.isEmpty, let value = metric.aggregate(members) else { return nil }
                let subtitle = members.count == 1 ? "1 book" : "\(members.count) books"
                return LibraryInsightsRow(id: key, title: key, subtitle: subtitle, bookIDs: members.map(\.id), value: value)
            }
        }
        return rows.sorted { a, b in
            if a.value == b.value { return a.title.localizedStandardCompare(b.title) == .orderedAscending }
            return ascending ? a.value < b.value : a.value > b.value
        }
    }

    static func percentile(_ value: Double, among values: [Double]) -> Double {
        guard !values.isEmpty else { return 0 }
        return Double(values.filter { $0 <= value }.count) / Double(values.count)
    }

    static func fingerprints(_ books: [LibraryInsightsBook]) -> [LibraryInsightsFingerprint] {
        let distributions = Dictionary(uniqueKeysWithValues: fingerprintMetrics.map { metric in
            (metric, books.compactMap(metric.value(of:)))
        })
        return Dictionary(grouping: books.filter { $0.author != nil }) { $0.author ?? "" }
            .map { author, members in
                let traits = fingerprintMetrics.compactMap { metric -> LibraryInsightsTrait? in
                    guard let value = metric.aggregate(members) else { return nil }
                    return LibraryInsightsTrait(metric: metric, value: value, percentile: percentile(value, among: distributions[metric] ?? []))
                }
                return LibraryInsightsFingerprint(author: author, bookIDs: members.map(\.id), words: members.reduce(0) { $0 + $1.words }, traits: traits)
            }
            .sorted { a, b in
                if a.bookIDs.count != b.bookIDs.count { return a.bookIDs.count > b.bookIDs.count }
                return a.author.localizedStandardCompare(b.author) == .orderedAscending
            }
    }

    static func series(_ books: [LibraryInsightsBook]) -> [LibraryInsightsSeries] {
        Dictionary(grouping: books.filter { $0.series != nil }) { $0.series ?? "" }
            .filter { $0.value.count > 1 }
            .map { name, members in
                LibraryInsightsSeries(name: name, books: members.sorted { a, b in
                    if a.seriesPosition != b.seriesPosition {
                        return (a.seriesPosition ?? .infinity) < (b.seriesPosition ?? .infinity)
                    }
                    if a.year != b.year { return (a.year ?? .max) < (b.year ?? .max) }
                    return a.title.localizedStandardCompare(b.title) == .orderedAscending
                })
            }
            .sorted { a, b in
                if a.books.count != b.books.count { return a.books.count > b.books.count }
                return a.name.localizedStandardCompare(b.name) == .orderedAscending
            }
    }

    /// Word-weighted difficulty of finished books; nil until the reader finishes an analyzed book.
    static func finishedDifficulty(_ books: [LibraryInsightsBook]) -> Double? {
        LibraryInsightsMetric.difficulty.aggregate(books.filter(\.isFinished))
    }

    static func recommendations(_ books: [LibraryInsightsBook], target: Double, limit: Int) -> [LibraryInsightsBook] {
        Array(books.filter { !$0.isFinished }.sorted { a, b in
            let da = abs(a.difficulty - target)
            let db = abs(b.difficulty - target)
            if da != db { return da < db }
            return a.title.localizedStandardCompare(b.title) == .orderedAscending
        }.prefix(limit))
    }
}
#endif
