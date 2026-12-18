import Foundation
import Testing
@testable import enve

@MainActor
struct ReaderWordHistoryTests {
    private func makeHistory() -> ReaderWordHistory {
        let suite = "ReaderWordHistoryTests.\(UUID().uuidString)"
        return ReaderWordHistory(defaults: UserDefaults(suiteName: suite)!)
    }

    @Test func recordsMostRecentFirstWithoutCaseDuplicates() {
        let history = makeHistory()
        history.record("Ember")
        history.record("hearth")
        #expect(history.record(" ember ") == ["ember", "hearth"])
    }

    @Test func ignoresBlankTermsAndCapsLength() {
        let history = makeHistory()
        history.record("   ")
        #expect(history.words.isEmpty)
        for index in 0..<(ReaderWordHistory.limit + 3) { history.record("word\(index)") }
        #expect(history.words.count == ReaderWordHistory.limit)
        #expect(history.words.first == "word\(ReaderWordHistory.limit + 2)")
    }

    @Test func clearRemovesEveryLookup() {
        let history = makeHistory()
        history.record("lantern")
        history.clear()
        #expect(history.words.isEmpty)
    }

    @Test func profilesKeepSeparateHistories() {
        let first = makeHistory()
        let second = makeHistory()
        first.record("kindle")
        #expect(second.words.isEmpty)
    }
}
