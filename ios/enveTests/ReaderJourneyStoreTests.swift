import Foundation
import Testing
@testable import enve

@MainActor
struct ReaderJourneyStoreTests {
    private func withDefaults(_ body: (UserDefaults) throws -> Void) throws {
        let suite = UUID().uuidString
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        try body(defaults)
    }

    private func stop(_ locator: String, _ progress: Double, _ chapter: String? = "One") -> ReaderJourneyStore.Stop {
        .init(locator: locator, progress: progress, chapter: chapter)
    }

    @Test func heldPlacesPersistPerBookWithUndo() throws {
        try withDefaults { defaults in
            let store = ReaderJourneyStore(bookID: "a", defaults: defaults)
            for i in 0..<8 {
                store.hold(.init(locator: "\(i)", progress: Double(i) / 10), chapter: "C\(i)")
            }
            store.hold(.init(locator: "3", progress: 0.3), chapter: "C3")
            #expect(store.held.map(\.locator) == ["3", "7", "6", "5", "4", "2"])
            #expect(store.latestHeldPlace?.locator == "3")

            let second = try #require(store.held.dropFirst().first)
            let released = try #require(store.release(second.id))
            #expect(!store.held.contains { $0.locator == "7" })
            store.undoRelease(released.entry, at: released.index)

            let reopened = ReaderJourneyStore(bookID: "a", defaults: defaults)
            #expect(reopened.held.map(\.locator) == ["3", "7", "6", "5", "4", "2"])
            #expect(ReaderJourneyStore(bookID: "b", defaults: defaults).held.isEmpty)
        }
    }

    @Test func backAndForwardStacksBehaveLikeABrowser() throws {
        try withDefaults { defaults in
            let store = ReaderJourneyStore(bookID: "a", defaults: defaults)
            store.recordDeparture(from: stop("p1", 0.1))
            store.recordDeparture(from: stop("p2", 0.2))
            store.recordDeparture(from: stop("p2", 0.2))
            #expect(store.back.map(\.locator) == ["p1", "p2"])

            #expect(store.goBack(from: stop("p3", 0.3))?.locator == "p2")
            #expect(store.forward.map(\.locator) == ["p3"])
            #expect(store.goForward(from: stop("p2", 0.2))?.locator == "p3")
            #expect(store.back.map(\.locator) == ["p1", "p2"])

            _ = store.goBack(from: stop("p3", 0.3))
            store.recordDeparture(from: stop("p2", 0.2))
            #expect(store.forward.isEmpty)

            let reopened = ReaderJourneyStore(bookID: "a", defaults: defaults)
            #expect(reopened.back.map(\.locator) == store.back.map(\.locator))
            #expect(reopened.timeline.count == store.timeline.count)
        }
    }

    @Test func scrubRecoveryOnlyWhenTheReaderMoved() throws {
        try withDefaults { defaults in
            let store = ReaderJourneyStore(bookID: "a", defaults: defaults)
            store.beginScrub(from: stop("origin", 0.4))
            #expect(store.endScrub(at: stop("origin", 0.4)) == nil)
            #expect(store.scrubRecovery == nil)

            store.beginScrub(from: stop("origin", 0.4))
            store.beginScrub(from: stop("mid", 0.5))
            let recovery = try #require(store.endScrub(at: stop("far", 0.8)))
            #expect(recovery.locator == "origin")
            #expect(recovery.kind == .scrub)
            #expect(store.back.last?.locator == "origin")
            store.dismissScrubRecovery()
            #expect(store.scrubRecovery == nil)
        }
    }

    @Test func recapUsesOnlySeenPassagesAtOrBeforeTheCurrentPosition() throws {
        try withDefaults { defaults in
            let store = ReaderJourneyStore(bookID: "a", defaults: defaults)
            store.noteSeen(text: "Too short.", chapter: "One", progress: 0.01)
            store.noteSeen(text: "Ada  found the  map in the attic. It was old.", chapter: "One", progress: 0.02)
            store.noteSeen(text: "Ada found the map in the attic. It was old.", chapter: "One", progress: 0.03)
            store.noteSeen(text: "The river had risen overnight and the bridge was gone.", chapter: "One", progress: 0.05)
            store.noteSeen(text: "Ada learns the map was forged by her brother all along.", chapter: "One", progress: 0.09)
            store.noteSeen(text: "Untitled pages never feed a recap because they lack a chapter.", chapter: nil, progress: 0.04)

            #expect(store.recap(chapter: "One", upTo: 0.06) == [
                "Ada found the map in the attic.",
                "The river had risen overnight and the bridge was gone.",
            ])
            #expect(ReaderJourneyStore(bookID: "a", defaults: defaults).recap(chapter: "One", upTo: 0.1).count == 3)
            #expect(store.recap(chapter: "Two", upTo: 1).isEmpty)
            #expect(store.recappableChapters == ["One"])
        }
    }

    @Test func recapSpacesLinesAcrossTheChapterAndMarksClippedText() {
        let passages = (0..<10).map {
            ReaderJourneyStore.Passage(text: "Line \($0) runs on without an ending", chapter: "C", progress: Double($0) / 100)
        }
        let lines = ReaderJourneyStore.recap(passages: passages, chapter: "C", upTo: 1, limit: 3)
        #expect(lines == [
            "Line 0 runs on without an ending…",
            "Line 3 runs on without an ending…",
            "Line 6 runs on without an ending…",
        ])
    }
}
