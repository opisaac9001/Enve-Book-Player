#if os(iOS)
import Foundation
import Testing

@testable import enve

@MainActor
struct JournalHighlightTests {
    @Test func hearthQuotesStayTheDefaultAndPreferencesAreIsolatedByProfile() throws {
        let adult = try fixture(profile: "adult")
        let child = try fixture(profile: "child")
        defer { adult.clean(); child.clean() }
        #expect(adult.store.source == .hearthQuotes)
        #expect(adult.store.pick(from: candidates, source: .hearthQuotes, on: today, calendar: calendar()) == nil)
        adult.store.setSource(.personal)
        adult.store.setBook("book-a", excluded: true)
        #expect(JournalHighlightStore(defaults: adult.defaults, profileID: "adult").source == .personal)
        #expect(child.store.source == .hearthQuotes)
        #expect(child.store.excludedBooks.isEmpty)
        adult.store.setSource(.hearthQuotes)
        #expect(adult.store.source == .hearthQuotes)
    }

    @Test func oneProfileKeepsOnePassageForTheWholeLocalDay() throws {
        let f = try fixture(profile: "adult")
        defer { f.clean() }
        let cal = calendar()
        let first = try #require(f.store.pick(from: candidates, source: .personal, on: today, calendar: cal))
        // 07:59 UTC is still the same Pacific day; the candidate order must not matter either.
        let later = f.store.pick(from: candidates.reversed(), source: .personal, on: date("2026-11-15T07:59:00Z"), calendar: cal)
        #expect(later == first)
        #expect(JournalHighlightStore(defaults: f.defaults, profileID: "adult").pick(from: candidates, source: .personal, on: today, calendar: cal) == first)
        #expect(JournalHighlightStore.choose(candidates, profileID: "adult", dayKey: "2026-11-14", source: .personal) == first)
    }

    @Test func picksVaryAcrossDaysWithoutLeavingTheCandidates() {
        let keys = (1...28).map { String(format: "2026-11-%02d", $0) }
        let picks = keys.compactMap { JournalHighlightStore.choose(candidates, profileID: "adult", dayKey: $0, source: .personal) }
        #expect(picks.count == keys.count)
        #expect(picks.allSatisfy { candidates.contains($0) })
        #expect(Set(picks.map(\.passageID)).count > 1)
    }

    @Test func deletedAndExcludedPassagesAreReplacedTheSameDay() throws {
        let f = try fixture(profile: "adult")
        defer { f.clean() }
        let cal = calendar()
        let first = try #require(f.store.pick(from: candidates, source: .personal, on: today, calendar: cal))

        let afterDeletion = candidates.filter { $0 != first }
        let second = try #require(f.store.pick(from: afterDeletion, source: .personal, on: today, calendar: cal))
        #expect(second != first)
        #expect(f.store.pick(from: afterDeletion, source: .personal, on: today, calendar: cal) == second)

        f.store.setPassage(second.passageID, excluded: true)
        let third = try #require(f.store.pick(from: afterDeletion, source: .personal, on: today, calendar: cal))
        #expect(third != second)

        f.store.setBook(third.bookStableID, excluded: true)
        let fourth = f.store.pick(from: afterDeletion, source: .personal, on: today, calendar: cal)
        #expect(fourth?.bookStableID != third.bookStableID)

        f.store.setPassage(second.passageID, excluded: false)
        #expect(!f.store.excludedPassages.contains(second.passageID))
        #expect(f.store.pick(from: [], source: .personal, on: today, calendar: cal) == nil)
    }

    @Test func onThisDayOnlyUsesEarlierYearsOnTheSameLocalDate() {
        let cal = calendar()
        let saved = [
            JournalHighlightCandidate(passageID: "last-year", bookStableID: "book-a", createdAt: date("2025-11-14T20:00:00Z")),
            // 03:00 UTC on the 15th is still the evening of the 14th in Pacific time.
            JournalHighlightCandidate(passageID: "evening", bookStableID: "book-a", createdAt: date("2024-11-15T03:00:00Z")),
            JournalHighlightCandidate(passageID: "today", bookStableID: "book-a", createdAt: date("2026-11-14T18:00:00Z")),
            JournalHighlightCandidate(passageID: "other-day", bookStableID: "book-a", createdAt: date("2025-11-13T20:00:00Z")),
            JournalHighlightCandidate(passageID: "excluded-book", bookStableID: "book-b", createdAt: date("2023-11-14T20:00:00Z")),
        ]
        let eligible = JournalHighlightStore.eligible(
            saved, source: .onThisDay, on: today, calendar: cal, excludedPassages: [], excludedBooks: ["book-b"]
        )
        #expect(eligible.map(\.passageID) == ["last-year", "evening"])
        #expect(JournalHighlightStore.eligible(saved, source: .onThisDay, on: date("2026-11-16T20:00:00Z"), calendar: cal,
            excludedPassages: [], excludedBooks: []).isEmpty)
    }

    @Test func dismissalLastsOneLocalDayAndOneSource() throws {
        let f = try fixture(profile: "adult")
        defer { f.clean() }
        let cal = calendar()
        f.store.setDismissed(true, source: .personal, on: today, calendar: cal)
        #expect(f.store.isDismissed(.personal, on: today, calendar: cal))
        #expect(!f.store.isDismissed(.onThisDay, on: today, calendar: cal))
        #expect(!f.store.isDismissed(.personal, on: date("2026-11-15T20:00:00Z"), calendar: cal))
        f.store.setDismissed(false, source: .personal, on: today, calendar: cal)
        #expect(!f.store.isDismissed(.personal, on: today, calendar: cal))
    }

    private var today: Date { date("2026-11-14T20:00:00Z") }

    private var candidates: [JournalHighlightCandidate] {
        (1...6).map {
            JournalHighlightCandidate(
                passageID: "passage-\($0)", bookStableID: $0.isMultiple(of: 2) ? "book-a" : "book-b",
                createdAt: date("2025-0\($0)-10T12:00:00Z")
            )
        }
    }

    private struct Fixture {
        let name: String
        let defaults: UserDefaults
        let store: JournalHighlightStore
        func clean() { defaults.removePersistentDomain(forName: name) }
    }

    private func fixture(profile: String) throws -> Fixture {
        let name = "JournalHighlightTests-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: name))
        return Fixture(name: name, defaults: defaults, store: JournalHighlightStore(defaults: defaults, profileID: profile))
    }

    private func date(_ string: String) -> Date { ISO8601DateFormatter().date(from: string)! }

    private func calendar() -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "America/Los_Angeles")!
        return calendar
    }
}
#endif
