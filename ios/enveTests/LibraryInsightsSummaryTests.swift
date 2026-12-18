import Foundation
import Testing

@testable import enve

@MainActor
struct LibraryInsightsSummaryTests {
    private func book(
        _ id: String,
        author: String? = "Author",
        series: String? = nil,
        position: Double? = nil,
        year: Int? = nil,
        language: String? = "en",
        words: Int = 1_000,
        sentences: Int = 100,
        chapters: Int = 10,
        meanSentence: Double = 10,
        diversity: Double? = 0.5,
        rare: Double? = 0.1,
        dialogue: Double = 0.2,
        difficulty: Double = 50,
        finished: Bool = false
    ) -> LibraryInsightsBook {
        LibraryInsightsBook(
            id: id, title: id.uppercased(), author: author, series: series, seriesPosition: position, year: year,
            languageCode: language, words: words, sentences: sentences, chapters: chapters, meanSentenceWords: meanSentence,
            diversity: diversity, rareShare: rare, dialogueShare: dialogue, difficulty: difficulty, isFinished: finished
        )
    }

    @Test func ranksBooksByMetricInEitherDirectionSkippingMissingValues() {
        let books = [book("a", difficulty: 20), book("b", difficulty: 80), book("c", rare: nil, difficulty: 50)]

        #expect(LibraryInsightsSummary.ranking(books, grouping: .books, metric: .difficulty).map(\.id) == ["b", "c", "a"])
        #expect(LibraryInsightsSummary.ranking(books, grouping: .books, metric: .difficulty, ascending: true).map(\.id) == ["a", "c", "b"])
        #expect(LibraryInsightsSummary.ranking(books, grouping: .books, metric: .rarity).map(\.id) == ["a", "b"])
    }

    @Test func groupsWeightRatiosByWordsAndSentencesBySentenceCount() {
        let books = [
            book("a", author: "Ann", words: 3_000, sentences: 300, chapters: 3, meanSentence: 10, difficulty: 40),
            book("b", author: "Ann", words: 1_000, sentences: 50, chapters: 1, meanSentence: 20, difficulty: 80),
            book("c", author: nil, difficulty: 99),
        ]
        let authors = LibraryInsightsSummary.ranking(books, grouping: .authors, metric: .difficulty)

        #expect(authors.count == 1)
        #expect(authors[0].bookIDs.sorted() == ["a", "b"])
        #expect(authors[0].value == 50)
        #expect(LibraryInsightsMetric.sentenceLength.aggregate(Array(books.prefix(2))) == 4_000.0 / 350.0)
        #expect(LibraryInsightsMetric.chapterLength.aggregate(Array(books.prefix(2))) == 1_000)
        #expect(LibraryInsightsMetric.wordCount.aggregate(Array(books.prefix(2))) == 2_000)
    }

    @Test func groupsByDecadeAndSeries() {
        let books = [book("a", series: "Saga", year: 1994), book("b", series: "Saga", year: 2001), book("c", year: nil)]

        #expect(Set(LibraryInsightsSummary.ranking(books, grouping: .decades, metric: .wordCount).map(\.title)) == ["1990s", "2000s"])
        #expect(LibraryInsightsSummary.ranking(books, grouping: .series, metric: .wordCount).map(\.title) == ["Saga"])
    }

    @Test func ordersSeriesByPositionThenYearAndDropsSingletons() {
        let books = [
            book("third", series: "Saga", position: nil, year: 1990),
            book("second", series: "Saga", position: 2),
            book("first", series: "Saga", position: 1, year: 2020),
            book("alone", series: "Solo", position: 1),
        ]
        let series = LibraryInsightsSummary.series(books)

        #expect(series.map(\.name) == ["Saga"])
        #expect(series[0].books.map(\.id) == ["first", "second", "third"])
    }

    @Test func fingerprintsPlaceAuthorsWithinTheLibraryDistribution() {
        let books = [
            book("a", author: "Low", difficulty: 10),
            book("b", author: "High", difficulty: 90),
            book("c", author: "High", difficulty: 70),
            book("d", author: nil, difficulty: 30),
        ]
        let prints = LibraryInsightsSummary.fingerprints(books)

        #expect(prints.map(\.author) == ["High", "Low"])
        let high = prints[0].traits.first { $0.metric == .difficulty }
        #expect(high?.value == 80)
        #expect(high?.percentile == 0.75)
        #expect(prints[1].traits.first { $0.metric == .difficulty }?.percentile == 0.25)
        #expect(LibraryInsightsSummary.percentile(5, among: []) == 0)
    }

    @Test func recommendsUnfinishedBooksNearestThePreferredDifficulty() {
        let books = [
            book("easy", difficulty: 20),
            book("near", difficulty: 58),
            book("done", difficulty: 60, finished: true),
            book("hard", difficulty: 95),
        ]

        #expect(LibraryInsightsSummary.recommendations(books, target: 60, limit: 2).map(\.id) == ["near", "hard"])
        #expect(LibraryInsightsSummary.finishedDifficulty(books) == 60)
        #expect(LibraryInsightsSummary.finishedDifficulty(books.filter { !$0.isFinished }) == nil)
    }

    @Test func listsLanguagesByBookCount() {
        let books = [book("a", language: "fr"), book("b", language: "en"), book("c", language: "en"), book("d", language: nil)]
        let languages = LibraryInsightsSummary.languages(books)

        #expect(languages.first?.id == "en")
        #expect(languages.first?.bookCount == 2)
        #expect(languages.contains { $0.id.isEmpty && $0.name == "Unknown language" })
    }

    @Test func buildsSummaryFromBookMetadataAndAnalysis() {
        var statistics = BookAnalysisStatistics(languageHint: "en", metadataLanguage: nil)
        statistics.beginChapter(title: "One", href: "one.xhtml")
        statistics.consume(.init(text: "The cat sat. The dog ran far away.", isHeading: false))
        statistics.beginChapter(title: "Empty", href: "empty.xhtml")
        let analysis = statistics.finish(analyzedAt: .now)
        let source = Book(id: "x", title: "Title", author: "  ", mediaType: .ebook, series: " Saga ", seriesNumber: 3, publishedYear: 0)
        let summary = LibraryInsightsBook(book: source, analysis: analysis)

        #expect(summary.id == source.stableId)
        #expect(summary.author == nil)
        #expect(summary.series == "Saga")
        #expect(summary.seriesPosition == 3)
        #expect(summary.year == nil)
        #expect(summary.words == analysis.totals.wordCount)
        #expect(summary.chapters == 1)
        #expect(summary.difficulty == analysis.difficultyScore)
        #expect(summary.languageKey == "en")
    }
}
