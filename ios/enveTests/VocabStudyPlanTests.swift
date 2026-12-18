import Foundation
import SwiftData
import Testing

@testable import enve

@MainActor
struct VocabStudyPlanTests {
    @Test func practiceOnlyCountsFinishedCardsForThisProfileAndDay() throws {
        let name = UUID().uuidString
        let defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let store = VocabPracticeStore(defaults: defaults)
        let session = VocabStudySession(mode: .practice)
        session.start(with: [VocabEntry(bookStableId: "a", word: "art", sentence: "Art & life.")])
        session.practiceNext(store: store)
        #expect(store.count() == 0)
        session.isRevealed = true
        session.practiceNext(store: store)
        session.practiceNext(store: store)
        #expect(VocabPracticeStore(defaults: defaults).count() == 1)
        #expect(store.count(on: Date.now.addingTimeInterval(48 * 3600)) == 0)
        #expect(session.graded.isEmpty)
    }

    @Test func keepsContextAndHistoryWhenUpgradingVocabulary() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let url = root.appendingPathComponent("BookStore.sqlite")
        do {
            let schema = Schema(versionedSchema: BookStoreSchemaV2.self)
            let config = ModelConfiguration("BookStore", schema: schema, url: url, cloudKitDatabase: .none)
            let container = try ModelContainer(for: schema, configurations: [config])
            let record = BookStoreSchemaV2.VocabEntryRecord()
            record.id = "original"
            record.word = "art"
            record.sentence = "Art is part of life."
            record.studyBox = 3
            record.reviewStreak = 2
            container.mainContext.insert(record)
            try container.mainContext.save()
        }
        let schema = Schema(versionedSchema: BookStoreSchemaV3.self)
        let config = ModelConfiguration("BookStore", schema: schema, url: url, cloudKitDatabase: .none)
        let container = try ModelContainer(for: schema, migrationPlan: BookStoreMigrationPlan.self, configurations: [config])
        let rows = try container.mainContext.fetch(FetchDescriptor<VocabEntryRecord>())
        let row = try #require(rows.first)
        #expect(row.id == "original" && row.studyBox == 3 && row.reviewStreak == 2)
        #expect(row.sentence == "Art is part of life.")
        #expect(row.firstReviewedAt == nil)
        let store = SwiftDataBookStore(container: container)
        let cards = await store.allVocabEntries()
        var card = try #require(cards.first)
        card.studyBox = 4
        card.lastReviewedAt = Date()
        try await store.saveVocabReview(card, previousReview: nil)
        try await store.updateVocabDefinition(id: card.id, definition: "My definition", onlyIfMissing: false)
        try await store.updateVocabDefinition(id: card.id, definition: "Late dictionary result", onlyIfMissing: true)
        let refreshed = await store.allVocabEntries()
        #expect(refreshed.first?.studyBox == 4)
        #expect(refreshed.first?.definitionSnapshot == "My definition")
    }

    @Test func ankiExportCombinesRepeatedWordsAndPreservesFieldBoundaries() throws {
        let card = VocabEntry(bookStableId: "a", word: "art", sentence: "Art & life.", definitionSnapshot: "<form>\tof\nexpression")
        let second = VocabEntry(bookStableId: "b", word: "Art", sentence: "Her work.")
        let file = VocabularyExport(entries: [card, second], titles: ["a": "One", "b": "Two"])
        let text = try #require(String(data: file.data, encoding: .utf8))
        #expect(text.hasSuffix("art\t&lt;form&gt; of<br>expression<br>Art &amp; life.<br>One<hr>Her work.<br>Two\n"))
    }

    @Test func exportsSeparateNotesForHomographsAcrossLanguages() throws {
        let cards = ["EN", "fr"].map { VocabEntry(bookStableId: "book", word: "art", sentence: "", sourceLanguage: $0) }
        let file = VocabularyExport(entries: cards, titles: [:])
        let text = try #require(String(data: file.data, encoding: .utf8))
        #expect(text.contains("art [en]\t") && text.contains("art [fr]\t"))
    }

    @Test func repeatedSessionsRespectTheDailyLimit() {
        let now = Date()
        let new = VocabEntry(bookStableId: "a", word: "art", sentence: "Art is part of life.")
        let sentence = SentenceExtractor.enclosingSentence(before: "We saw art. The ", word: "art", after: " was hers.")
        #expect(sentence == "The art was hers.")
        #expect(new.maskedSentence == "____ is part of life.")
        let reviewed = VocabEntry(bookStableId: "a", word: "one", sentence: "", studyBox: 1,
                                  nextReviewAt: now.addingTimeInterval(86400), firstReviewedAt: now, lastReviewedAt: now)
        let plan = VocabStudyPlan(entries: [new, reviewed], dailyNewLimit: 1, now: now)
        #expect(plan.reviewedToday == 1)
        #expect(plan.queue(shuffle: false).isEmpty)
        let tomorrow = VocabStudyPlan(entries: [new, reviewed], dailyNewLimit: 1, now: now.addingTimeInterval(90000))
        #expect(tomorrow.queue(shuffle: false) == [reviewed, new])
    }
}
