import Foundation
import Testing

@testable import enve

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct ReaderStudyTests {
    private let start = Date(timeIntervalSince1970: 1_800_000_000)

    private var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        return calendar
    }

    private func isolatedDefaults() -> UserDefaults {
        let suite = "ReaderStudyTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defaults.removePersistentDomain(forName: suite)
        return defaults
    }

    @Test func goodReviewsFollowSM2Intervals() {
        let first = ReaderStudyCard(due: start).reviewed(.good, at: start, calendar: calendar)
        #expect(first.interval == 1)
        #expect(first.repetitions == 1)
        #expect(first.due == calendar.date(byAdding: .day, value: 1, to: calendar.startOfDay(for: start)))

        let second = first.reviewed(.good, at: first.due, calendar: calendar)
        #expect(second.interval == 6)

        let third = second.reviewed(.good, at: second.due, calendar: calendar)
        #expect(third.interval == Int((6 * third.ease).rounded()))
        #expect(third.ease == 2.5)
    }

    @Test func lapseReturnsWithinSessionAndLowersEase() {
        let learned = ReaderStudyCard(due: start)
            .reviewed(.good, at: start, calendar: calendar)
            .reviewed(.good, at: start, calendar: calendar)
        let lapsed = learned.reviewed(.again, at: start, calendar: calendar)

        #expect(lapsed.repetitions == 0)
        #expect(lapsed.interval == 0)
        #expect(lapsed.lapses == 1)
        #expect(lapsed.due == start.addingTimeInterval(ReaderStudyCard.lapseDelay))
        #expect(lapsed.ease < learned.ease)
        #expect(ReaderStudyReview.intervalLabel(for: lapsed) == "10 min")
    }

    @Test func easeNeverDropsBelowFloorAndEasyStretchesInterval() {
        var card = ReaderStudyCard(due: start)
        for _ in 0..<12 { card = card.reviewed(.again, at: start, calendar: calendar) }
        #expect(card.ease == ReaderStudyCard.minimumEase)

        let good = ReaderStudyCard(due: start).reviewed(.good, at: start, calendar: calendar).reviewed(.good, at: start, calendar: calendar)
        let easy = ReaderStudyCard(due: start).reviewed(.good, at: start, calendar: calendar).reviewed(.easy, at: start, calendar: calendar)
        let hard = ReaderStudyCard(due: start).reviewed(.good, at: start, calendar: calendar).reviewed(.hard, at: start, calendar: calendar)
        #expect(easy.interval > good.interval)
        #expect(hard.interval < good.interval)
    }

    @Test func queueOrdersDueCardsThenLimitsNewOnes() {
        let cards: [String: ReaderStudyCard] = [
            "late": ReaderStudyCard(due: start.addingTimeInterval(-60)),
            "earliest": ReaderStudyCard(due: start.addingTimeInterval(-600)),
            "future": ReaderStudyCard(due: start.addingTimeInterval(86_400)),
        ]
        let queue = ReaderStudyReview.queue(
            passageIDs: ["new1", "late", "future", "new2", "earliest", "new3"],
            cards: cards,
            at: start,
            newLimit: 2
        )
        #expect(queue == ["earliest", "late", "new1", "new2"])
    }

    @Test func collectionsPersistPerDefaultsAndRejectDuplicates() throws {
        let defaults = isolatedDefaults()
        let store = ReaderStudyStore(defaults: defaults)

        let themes = store.createCollection(named: "  Themes  ", at: start)
        #expect(themes?.name == "Themes")
        #expect(store.createCollection(named: "themes") == nil)
        #expect(store.createCollection(named: "   ") == nil)

        let id = try #require(themes?.id)
        store.toggle("book/a1", in: id)
        store.toggle("other/a2", in: id)
        #expect(ReaderStudyStore(defaults: defaults).collections(containing: "other/a2").map(\.id) == [id])

        store.toggle("book/a1", in: id)
        store.rename(id, to: "Motifs")
        #expect(store.collections.first?.passageIDs == ["other/a2"])
        #expect(store.collections.first?.name == "Motifs")

        store.deleteCollection(id)
        #expect(store.collections.isEmpty)
        #expect(ReaderStudyStore(defaults: isolatedDefaults()).collections.isEmpty)
    }

    @Test func recordedReviewsPersistAndCanBeForgotten() {
        let defaults = isolatedDefaults()
        let store = ReaderStudyStore(defaults: defaults)
        store.record(.good, for: "book/a1", at: start)
        store.record(.good, for: "book/a1", at: start)

        #expect(ReaderStudyStore(defaults: defaults).cards["book/a1"]?.interval == 6)
        store.forget("book/a1")
        #expect(store.cards.isEmpty)
    }

    @Test func itemIdentityMatchesQuotationTrailPassages() {
        let long = String(repeating: "word ", count: 80)
        let annotation = ReaderAnnotation(id: "a1", bookId: "b", locator: #"{"href":"c.xhtml"}"#, text: "  \(long)")
        let item = ReaderStudyItem(annotation: annotation, bookStableID: "book", bookTitle: "Title", author: nil)

        #expect(item.id == ReaderNotebookTrails.Passage(bookStableID: "book", annotationID: "a1").id)
        #expect(item.passage.excerpt.count == ReaderStudyItem.excerptLength)
        #expect(item.passage.excerpt.hasPrefix("word"))
        #expect(item.passage.locator == annotation.locator)
    }

    @Test func linkedPassagesAcrossBooksAreSymmetric() {
        let trails = ReaderNotebookTrails(defaults: isolatedDefaults())
        let first = ReaderStudyItem(annotation: ReaderAnnotation(id: "a1", bookId: "x", text: "First"), bookStableID: "book-1", bookTitle: "One")
        let second = ReaderStudyItem(annotation: ReaderAnnotation(id: "a2", bookId: "y", text: "Second"), bookStableID: "book-2", bookTitle: "Two")

        #expect(trails.link(first.passage, to: second.passage, at: start))
        #expect(!trails.link(second.passage, to: first.passage, at: start))
        #expect(trails.links(for: second.passage).first?.other(than: second.passage)?.id == first.id)
    }

    @Test func markdownRendersInlineSyntaxAndKeepsLineBreaks() {
        #expect(ReaderStudyMarkdown.plainText("**bold** and *soft*") == "bold and soft")
        #expect(ReaderStudyMarkdown.plainText("see [the essay](https://example.com)") == "see the essay")
        #expect(ReaderStudyMarkdown.plainText("one\ntwo") == "one\ntwo")
        #expect(ReaderStudyMarkdown.attributed("[x](https://example.com)").runs.contains { $0.link != nil })
    }
}
