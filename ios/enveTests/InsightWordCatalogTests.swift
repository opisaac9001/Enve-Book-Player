#if os(iOS)
import Foundation
import Testing

@testable import enve

@MainActor
struct InsightWordCatalogTests {
    private let corpus = InsightWordCatalog.Corpus(total: 10_000, otherCount: 20_000)
    private let zipfs: [String: Double] = ["the": 7.7, "house": 5.4, "lantern": 3.6, "quixotic": 2.1]
    private let words = [
        InsightWord(term: "the", count: 600, forms: [], elsewhere: 1_200),
        InsightWord(term: "house", count: 30, forms: ["houses"], elsewhere: 10),
        InsightWord(term: "lantern", count: 12, forms: ["lanterns"], elsewhere: 0),
        InsightWord(term: "quixotic", count: 1, forms: [], elsewhere: 0),
        InsightWord(term: "zorblat", count: 1, forms: [], elsewhere: 3),
    ]

    private func zipf(_ term: String) -> Double? { zipfs[term] }
    private func isCommon(_ term: String) -> Bool { (zipfs[term] ?? 0) >= 6 }

    private func select(_ scope: InsightWordCatalog.Scope, hideCommon: Bool = false, search: String = "") -> [String] {
        InsightWordCatalog.select(words, scope: scope, search: search, hideCommon: hideCommon, corpus: corpus,
                                  isCommon: isCommon, zipf: zipf).map(\.term)
    }

    @Test func rarityUsesZipfThreshold() {
        #expect(InsightWordCatalog.rarity(zipf: 4) == .rare)
        #expect(InsightWordCatalog.rarity(zipf: 4.01) == .everyday)
        #expect(InsightWordCatalog.rarity(zipf: nil) == .unknown)
    }

    @Test func commonWordsAreHiddenOnlyWhenRequested() {
        #expect(select(.frequent).contains("the"))
        #expect(!select(.frequent, hideCommon: true).contains("the"))
        #expect(select(.frequent, hideCommon: true).contains("house"))
    }

    @Test func generalRarityIsDistinctFromLibrarySingletons() {
        #expect(select(.rare) == ["lantern", "quixotic"])
        #expect(select(.once) == ["quixotic"])
    }

    @Test func distinctiveRequiresHigherRateThanElsewhere() {
        #expect(select(.distinctive) == ["house", "lantern"])
        let alone = InsightWordCatalog.Corpus(total: 10_000, otherCount: 0)
        #expect(!InsightWordCatalog.isDistinctive(words[1], corpus: alone))
    }

    @Test func searchMatchesForms() {
        #expect(select(.frequent, search: "LANTERNS") == ["lantern"])
    }

    @Test func liftIsSmoothedAndMissingWithoutComparison() throws {
        let lift = try #require(InsightWordCatalog.lift(words[2], corpus: corpus))
        #expect(abs(lift - 48) < 0.0001)
        #expect(InsightWordCatalog.lift(words[2], corpus: .init(total: 10_000, otherCount: 0)) == nil)
    }

    @Test func sortsByEveryKey() {
        func sorted(_ key: InsightWordCatalog.Sort) -> [String] {
            InsightWordCatalog.sorted(words, by: key, corpus: corpus, zipf: zipf).map(\.term)
        }
        #expect(sorted(.count) == ["the", "house", "lantern", "quixotic", "zorblat"])
        #expect(sorted(.title) == ["house", "lantern", "quixotic", "the", "zorblat"])
        #expect(sorted(.frequency) == ["quixotic", "lantern", "house", "the", "zorblat"])
        #expect(sorted(.lift) == ["lantern", "house", "quixotic", "the", "zorblat"])
    }

    @Test func normalizedRateIsPerTenThousandWords() {
        #expect(InsightWordCatalog.perTenThousand(12, of: 10_000) == 12)
        #expect(InsightWordCatalog.perTenThousand(3, of: 0) == 0)
    }

    @Test func languageCodesNormalizeToTwoLetters() {
        #expect(InsightWordCatalog.normalizedLanguage("en-US") == "en")
        #expect(InsightWordCatalog.normalizedLanguage("eng") == "en")
        #expect(InsightWordCatalog.normalizedLanguage("") == nil)
    }

    @Test func statusesTrackSavedAndLearnedAcrossBooks() {
        let entries = [
            VocabEntry(bookStableId: "a", word: "Lantern", sentence: ""),
            VocabEntry(bookStableId: "b", word: "lantern", sentence: "", studyBox: 5),
            VocabEntry(bookStableId: "b", word: "house", sentence: ""),
        ]
        let statuses = InsightWordCatalog.statuses(entries, bookStableId: "a")
        #expect(statuses["lantern"] == .init(savedHere: true, savedBooks: 2, learned: true))
        #expect(statuses["house"] == .init(savedHere: false, savedBooks: 1, learned: false))
        #expect(statuses["the"] == nil)
    }

    @Test func collectionsGroupByLanguageDifficultyRarityAndBook() {
        let reviewed = Date(timeIntervalSince1970: 0)
        let entries = [
            VocabEntry(bookStableId: "a", word: "lantern", sentence: "", sourceLanguage: "en"),
            VocabEntry(bookStableId: "b", word: "house", sentence: "", sourceLanguage: "en-GB", studyBox: 1, lastReviewedAt: reviewed),
            VocabEntry(bookStableId: "c", word: "maison", sentence: "", sourceLanguage: "fr"),
            VocabEntry(bookStableId: "b", word: "quixotic", sentence: "", sourceLanguage: "en", studyBox: 5),
        ]
        let groups = InsightWordCatalog.collections(entries, languageCode: "en", bookStableId: "a", zipf: zipf)
        let byID = Dictionary(uniqueKeysWithValues: groups.map { ($0.id, $0.entries.map(\.word)) })
        #expect(Set(byID["language"] ?? []) == ["lantern", "house"])
        #expect(byID["book"] == ["lantern"])
        #expect(byID["difficult"] == ["house"])
        #expect(byID["rare"] == ["lantern"])
    }

    @Test func emptyCollectionsAreOmitted() {
        let groups = InsightWordCatalog.collections([], languageCode: nil, bookStableId: "a", zipf: zipf)
        #expect(groups.isEmpty)
    }

    @Test func curveKeepsHighlightedRank() {
        let ranked = (0..<1_000).map { InsightWord(term: "w\($0)", count: 1_000 - $0, forms: [], elsewhere: 0) }
        let points = InsightWordCatalog.curve(ranked, including: 503)
        #expect(points.contains { $0.id == 503 && $0.title == "w502" })
        #expect(points.last?.id == 1_000)
        #expect(points.count < ranked.count)
    }
}
#endif
