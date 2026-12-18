#if os(iOS)
import Foundation

nonisolated struct InsightReport: Sendable {
    nonisolated struct Entry: Identifiable, Sendable {
        let id: String
        let title: String
        let author: String?
        let words: Int
        let diversity: Double?
        let year: Int?
        let bookCount: Int
    }

    nonisolated struct Point: Identifiable, Sendable {
        let id: Int
        let title: String
        let words: Int
    }

    let analysis: BookAnalysis
    let current: Entry
    let sections: [Point]
    let sentences: Int
    let lengths: [Point]
    let words: [InsightWord]
    let ranks: [Point]
    let books: [Entry]
    let authors: [Entry]
    let decades: [Entry]
    let otherWords: Int
    let diversitySamples: [Double]
    let histogram: BookAnalysisSentenceLengthHistogram
    let libraryWords: [InsightWord]
    let libraryRanks: [Point]
    let lemmatized: Bool

    static let indexKey = "bookInsights.analyzedIDs"

    @MainActor static func load(book: Book, file: URL, session: ProfileSession) async throws -> InsightReport {
        let service = session.bookAnalysis
        let analysis = try await service.analysis(bookKey: book.stableId, epubURL: file, languageHint: book.language)
        try Task.checkCancellation()
        var ids = Set(session.defaults.stringArray(forKey: indexKey) ?? [])
        if ids.insert(book.stableId).inserted { session.defaults.set(Array(ids), forKey: indexKey) }
        ids.remove(book.stableId)
        let library = await session.bookStore.booksByStableIds(ids)
        let corpus = InsightCorpus()
        for id in ids.sorted() {
            try Task.checkCancellation()
            guard !session.isRetired else { throw CancellationError() }
            guard analysis.languageCode != nil, let other = library[id], let url = session.downloads.existingReaderAsset(for: other),
                let result = await service.cachedAnalysis(bookKey: id, epubURL: url, languageHint: other.language),
                result.languageCode == analysis.languageCode, result.lemmatized == analysis.lemmatized
            else { continue }
            await corpus.include(other, result)
        }
        return await corpus.report(book, analysis)
    }
}

actor InsightCorpus {
    typealias Entry = InsightReport.Entry
    typealias Point = InsightReport.Point
    private var counts: [String: Int] = [:]
    private var entries: [Entry] = []

    private func entry(_ book: Book, _ result: BookAnalysis) -> Entry {
        Entry(id: book.stableId, title: book.title, author: book.author ?? book.authors?.first,
              words: result.totals.wordCount, diversity: result.mattr.value, year: book.publishedYear, bookCount: 1)
    }

    func include(_ book: Book, _ result: BookAnalysis) {
        entries.append(entry(book, result))
        for item in result.lemmas { counts[item.lemma, default: 0] += item.count }
    }

    func report(_ book: Book, _ result: BookAnalysis) -> InsightReport {
        let current = entry(book, result)
        let others = entries.reduce(0) { $0 + $1.words }
        let books = (entries + [current]).sorted(by: ranked)
        func grouped(by label: (Entry) -> String?) -> [Entry] {
            let groups = Dictionary(grouping: books) { label($0) ?? "" }
            var rows: [Entry] = []
            for (name, values) in groups where !name.isEmpty {
                let eligible = values.filter { $0.diversity != nil }
                let weight = eligible.reduce(0) { $0 + $1.words }
                let sum = eligible.reduce(0.0) { $0 + ($1.diversity ?? 0) * Double($1.words) }
                rows.append(Entry(id: name, title: name, author: nil, words: values.reduce(0) { $0 + $1.words },
                                  diversity: weight > 0 ? sum / Double(weight) : nil, year: nil, bookCount: values.count))
            }
            return rows.sorted(by: ranked)
        }
        let authors = grouped { $0.author }
        let decades = grouped { entry in
            guard let year = entry.year, year > 0 else { return nil }
            return "\(year / 10 * 10)s"
        }
        let words = result.lemmas.map { item in
            InsightWord(term: item.lemma, count: item.count, forms: item.forms.map(\.form).filter { $0 != item.lemma },
                        elsewhere: counts[item.lemma, default: 0])
        }
        var libraryWords: [InsightWord] = []
        if !entries.isEmpty {
            for word in words { counts[word.term, default: 0] += word.count }
            libraryWords = counts.map { InsightWord(term: $0.key, count: $0.value, forms: [], elsewhere: 0) }
                .sorted { $0.count == $1.count ? $0.term < $1.term : $0.count > $1.count }
        }
        func curve(_ words: [InsightWord]) -> [Point] {
            words.enumerated().compactMap { index, word -> Point? in
                guard index < 100 || index.isMultiple(of: max(1, words.count / 150)) || index == words.count - 1 else { return nil }
                return Point(id: index + 1, title: word.term, words: word.count)
            }
        }
        let buckets = result.sentenceLengths.buckets
        let lengths = stride(from: 0, to: 10, by: 2).map { i in
            Point(id: i, title: "\(i * 5 + 1)–\(i * 5 + 10)", words: buckets.dropFirst(i).prefix(2).reduce(0) { $0 + $1.count })
        } + [Point(id: 10, title: "51+", words: buckets.dropFirst(10).reduce(0) { $0 + $1.count })]
        return InsightReport(analysis: result, current: current, sections: result.chapters.filter { $0.wordCount > 0 }.map {
            Point(id: $0.index, title: $0.title, words: $0.wordCount)
        }, sentences: result.totals.sentenceCount, lengths: lengths, words: words, ranks: curve(words),
        books: books, authors: authors, decades: decades, otherWords: others,
        diversitySamples: result.mattr.samples, histogram: result.sentenceLengths,
        libraryWords: libraryWords, libraryRanks: curve(libraryWords), lemmatized: result.lemmatized)
    }

    nonisolated private func ranked(_ a: Entry, _ b: Entry) -> Bool {
        if a.diversity == b.diversity { return a.title.localizedStandardCompare(b.title) == .orderedAscending }
        return (a.diversity ?? -1) > (b.diversity ?? -1)
    }
}
#endif
