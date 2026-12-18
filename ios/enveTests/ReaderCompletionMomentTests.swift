import Foundation
import Testing

@testable import enve

@MainActor
struct ReaderCompletionMomentTests {
    private let start = Date(timeIntervalSince1970: 1_800_000_000)

    @Test func pageTurnsThroughTheEndCelebrate() {
        var tracker = ReaderCompletionTracker()
        #expect(tracker.record(progress: 0.93, movement: .pageTurn, at: start) == false)
        #expect(tracker.record(progress: 0.96, movement: .pageTurn, at: start + 60) == false)
        #expect(tracker.record(progress: 0.995, movement: .pageTurn, at: start + 120) == true)
    }

    @Test func shortBooksCanReachTheEndInOneTurn() {
        var tracker = ReaderCompletionTracker()
        #expect(tracker.record(progress: 0.9, movement: .pageTurn, at: start) == false)
        #expect(tracker.record(progress: 1, movement: .pageTurn, at: start + 30) == true)
    }

    @Test func jumpingToTheEndDoesNotCelebrate() {
        var tracker = ReaderCompletionTracker()
        #expect(tracker.record(progress: 0.4, movement: .pageTurn, at: start) == false)
        #expect(tracker.record(progress: 1, movement: .jump, at: start + 5) == false)
        #expect(tracker.record(progress: 1, movement: .pageTurn, at: start + 6) == false)

        var nearEnd = ReaderCompletionTracker()
        #expect(nearEnd.record(progress: 0.5, movement: .jump, at: start) == false)
        #expect(nearEnd.record(progress: 0.94, movement: .jump, at: start + 1) == false)
        #expect(nearEnd.record(progress: 0.99, movement: .pageTurn, at: start + 3) == false)
    }

    @Test func readingOnAfterAJumpEventuallyCelebrates() {
        var tracker = ReaderCompletionTracker()
        #expect(tracker.record(progress: 0.96, movement: .jump, at: start) == false)
        #expect(tracker.record(progress: 0.97, movement: .pageTurn, at: start + 10) == false)
        #expect(tracker.record(progress: 0.98, movement: .pageTurn, at: start + 15) == false)
        #expect(tracker.record(progress: 0.99, movement: .pageTurn, at: start + 18) == false)
        #expect(tracker.record(progress: 1, movement: .pageTurn, at: start + 25) == true)
    }

    @Test func leavingTheFinalStretchResetsTheEvidence() {
        var tracker = ReaderCompletionTracker()
        #expect(tracker.record(progress: 0.97, movement: .jump, at: start) == false)
        #expect(tracker.record(progress: 0.5, movement: .jump, at: start + 5) == false)
        #expect(tracker.record(progress: 0.51, movement: .pageTurn, at: start + 100) == false)
        #expect(tracker.record(progress: 0.96, movement: .pageTurn, at: start + 200) == false)
        #expect(tracker.record(progress: 0.99, movement: .pageTurn, at: start + 260) == true)
        #expect(tracker.record(progress: .nan, movement: .pageTurn, at: start + 300) == false)
    }

    @Test func momentIsShownOncePerBookAndProfile() throws {
        let first = try suite(), second = try suite()
        defer { first.defaults.removePersistentDomain(forName: first.name); second.defaults.removePersistentDomain(forName: second.name) }
        let book = Book(id: "novel", title: "Novel", source: .audiobookshelf, mediaType: .ebook)
        let audio = Book(id: "spoken", title: "Spoken", source: .audiobookshelf, mediaType: .audiobook)
        let store = ReaderCompletionMomentStore(defaults: first.defaults)
        #expect(store.shouldPresent(for: book, deliberateFinish: true))
        #expect(!store.shouldPresent(for: book, deliberateFinish: false))
        #expect(!store.shouldPresent(for: audio, deliberateFinish: true))
        store.markShown(book)
        #expect(!ReaderCompletionMomentStore(defaults: first.defaults).shouldPresent(for: book, deliberateFinish: true))
        #expect(ReaderCompletionMomentStore(defaults: second.defaults).shouldPresent(for: book, deliberateFinish: true))
    }

    @Test func nextInSeriesSkipsOtherEditionsFinishedVolumesAndPrefersTheSameFormat() {
        let current = member("b2", "2", .ebook)
        let otherEdition = member("b2-audio", "2", .audiobook)
        var finished = member("b3", "3", .ebook)
        finished.isFinished = true
        let audioFour = member("b4-audio", "4", .audiobook)
        let ebookFour = member("b4", "4", .ebook)
        let earlier = member("b1", "1", .ebook)
        let series = [audioFour, finished, otherEdition, earlier, ebookFour, current]
        #expect(ReaderCompletionNext.next(after: current, in: series)?.id == "b4")
        #expect(ReaderCompletionNext.next(after: otherEdition, in: series)?.id == "b4-audio")
        #expect(ReaderCompletionNext.next(after: ebookFour, in: series) == nil)
        #expect(ReaderCompletionNext.next(after: current, in: []) == nil)
    }

    private func member(_ id: String, _ sequence: String, _ type: AppMediaType) -> Book {
        var book = Book(id: id, title: "Volume \(sequence)", source: .audiobookshelf, mediaType: type)
        book.series = "Saga"
        book.seriesSequence = sequence
        return book
    }

    private func suite() throws -> (name: String, defaults: UserDefaults) {
        let name = "ReaderCompletionMomentTests-\(UUID().uuidString)"
        return (name, try #require(UserDefaults(suiteName: name)))
    }
}
