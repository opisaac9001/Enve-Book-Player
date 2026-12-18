import Foundation
import Testing
@testable import enve

@MainActor
struct HardcoverInsightsTests {
    private func local(_ id: String, title: String, author: String = "Ann Leckie", series: String? = nil, number: Int? = nil,
                       finished: Bool = false, ebook: Bool = false) -> Book {
        var book = Book(id: id, title: title, author: author)
        book.series = series
        book.seriesNumber = number
        book.isFinished = finished
        if ebook { book.mediaType = .ebook }
        return book
    }

    private func match(_ book: Book, _ remoteId: Int?) -> HardcoverCandidate {
        HardcoverCandidate(key: book.stableId, remoteId: remoteId, alternatives: [], reason: "fixture", confident: remoteId != nil)
    }

    private func directory() -> URL {
        FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
    }

    @Test func historyCountsRereadsUnownedAndYears() {
        let owned = local("owned", title: "Ancillary Justice")
        let remote = [
            HardcoverTransferBook(id: 1, title: "Ancillary Justice", status: 3, rating: 4.5, reads: [
                HardcoverTransferRead(id: 11, started: "2024-01-02", finished: "2024-02-10"),
                HardcoverTransferRead(id: 12, started: "2025-06-01", finished: "2025-06-20T08:00:00Z"),
            ]),
            HardcoverTransferBook(id: 2, title: "Provenance", status: 3, reads: [HardcoverTransferRead(id: 21, started: nil, finished: "2025-12-31")]),
            HardcoverTransferBook(id: 3, title: "Ignored", status: 6, reads: [HardcoverTransferRead(id: 31, started: nil, finished: "2025-01-01")]),
        ]
        let insights = HardcoverInsights(remote: remote, books: [owned], matches: [match(owned, 1)],
                                         goals: [2023: HardcoverInsightsGoal(year: 2023, target: 10, current: 4)])

        #expect(insights.history.map(\.id) == ["2-21", "1-12", "1-11"])
        #expect(insights.history.first { $0.id == "1-12" }?.isReread == true)
        #expect(insights.history.first { $0.id == "2-21" }?.item.isAvailable == false)
        #expect(insights.years.map(\.year) == [2025, 2024, 2023])
        #expect(insights.years.map(\.finished) == [2, 1, 0])
        #expect(insights.years.last?.goal?.target == 10)
        #expect(insights.months(in: 2025)[5] == 1)
        #expect(insights.months(in: 2025)[11] == 1)
    }

    @Test func wantSplitsIntoAvailableAndWishListAcrossFormats() {
        let audio = local("audio", title: "Translation State")
        let ebook = local("ebook", title: "Translation State", ebook: true)
        let remote = [
            HardcoverTransferBook(id: 1, title: "Translation State", status: 1, lists: ["Space"]),
            HardcoverTransferBook(id: 2, title: "Wanted Elsewhere", status: 1, lists: ["Space", " "]),
        ]
        let insights = HardcoverInsights(remote: remote, books: [audio, ebook],
                                         matches: [match(audio, 1), match(ebook, 1)])

        #expect(insights.availableNow.map(\.id) == [1])
        #expect(insights.availableNow.first?.local.count == 2)
        #expect(insights.wishList.map(\.id) == [2])
        #expect(insights.lists.map(\.name) == ["Space"])
        #expect(insights.lists.first?.items.count == 2)
        #expect(insights.status(for: ebook) == .wantToRead)
    }

    @Test func ambiguousMatchesAreNotAvailable() {
        let book = local("book", title: "Duplicate")
        let insights = HardcoverInsights(remote: [HardcoverTransferBook(id: 1, title: "Duplicate", status: 1)],
                                         books: [book], matches: [match(book, nil)])
        #expect(insights.availableIds.isEmpty)
        #expect(insights.wishList.map(\.id) == [1])
    }

    @Test func seriesReportsMissingVolumesAndNextUnread() throws {
        let third = local("third", title: "Book Three", series: "Radch", number: 3)
        let remote = [
            HardcoverTransferBook(id: 1, title: "Book One", series: "Radch", seriesNumber: 1, status: 3),
            HardcoverTransferBook(id: 4, title: "Book Four", series: "radch", seriesNumber: 4, status: 1),
        ]
        let insights = HardcoverInsights(remote: remote, books: [third], matches: [])
        let series = try #require(insights.series.first)

        #expect(series.missing == [2])
        #expect(series.nextNumber == 3)
        #expect(series.nextLocal?.stableId == third.stableId)
        #expect(!series.isComplete)
    }

    @Test func completedSeriesHasNoNextOrGaps() {
        let remote = (1...2).map { HardcoverTransferBook(id: $0, title: "Part \($0)", series: "Duo", seriesNumber: Double($0), status: 3) }
        #expect(HardcoverInsights(remote: remote, books: [], matches: []).series.first?.isComplete == true)
    }

    @Test func suggestionsComeFromHighlyRatedAuthorsAndSkipSettledBooks() {
        let fresh = local("fresh", title: "Unread Novel")
        let finished = local("done", title: "Read Novel", finished: true)
        let dnf = local("dnf", title: "Dropped Novel")
        let other = local("other", title: "Other Author", author: "Someone Else")
        let remote = [
            HardcoverTransferBook(id: 1, title: "Favorite", author: "ANN LECKIE", status: 3, rating: 5),
            HardcoverTransferBook(id: 2, title: "Dropped Novel", author: "Ann Leckie", status: 5),
        ]
        let insights = HardcoverInsights(remote: remote, books: [fresh, finished, dnf, other], matches: [match(dnf, 2)])
        #expect(insights.suggestions.map(\.stableId) == [fresh.stableId])
    }

    @Test func firstScanAnnouncesNothing() {
        #expect(HardcoverInsights.newlyAvailable(current: [1, 2], previous: nil).isEmpty)
        #expect(HardcoverInsights.newlyAvailable(current: [1, 2], previous: [1]) == [2])
    }

    @Test func ingestKeepsOnlyChosenCategoriesAndPersists() throws {
        let folder = directory()
        let store = HardcoverInsightsStore(directory: folder, account: "a", currentAccount: { "a" })
        var preferences = HardcoverInsightsPreferences()
        preferences.importWant = true
        try store.setPreferences(preferences)
        let book = HardcoverTransferBook(id: 1, title: "Private", status: 1, rating: 4, review: "secret",
                                         reads: [HardcoverTransferRead(id: 1, started: "2025-01-01", finished: nil)], lists: ["Mine"])

        #expect(try store.ingest(remote: [book], available: [1]).isEmpty)
        let saved = try #require(store.archive.books.first)
        #expect(saved.review == nil && saved.rating == nil && saved.reads.isEmpty && saved.lists.isEmpty)
        #expect(store.notes.isEmpty)
        #expect(try store.ingest(remote: [book], available: [1]).isEmpty)

        let reopened = HardcoverInsightsStore(directory: folder, account: "a", currentAccount: { "a" })
        #expect(reopened.archive.available == [1])
        #expect(reopened.preferences.importWant)
        #expect(HardcoverInsightsStore(directory: folder, account: "b", currentAccount: { "b" }).archive.books.isEmpty)
    }

    @Test func ingestRejectsAnotherAccount() {
        let store = HardcoverInsightsStore(directory: directory(), account: "a", currentAccount: { "b" })
        #expect(throws: HardcoverInsightsError.self) { try store.ingest(remote: [], available: []) }
    }

    @Test func reviewsBecomePrivateNotesWithoutOverwritingLocalEdits() throws {
        let store = HardcoverInsightsStore(directory: directory(), account: "a", currentAccount: { "a" })
        var preferences = HardcoverInsightsPreferences()
        preferences.importReviews = true
        try store.setPreferences(preferences)
        try store.ingest(remote: [HardcoverTransferBook(id: 1, title: "Book", userBookId: 9, review: "First take")], available: [])
        #expect(store.notes.first?.text == "First take")
        #expect(store.notes.first?.hasUnpublishedChanges == false)

        try store.saveNote(remoteId: 1, title: "Book", text: "My private rewrite")
        try store.ingest(remote: [HardcoverTransferBook(id: 1, title: "Book", userBookId: 9, review: "Edited on web")], available: [])
        let note = try #require(store.notes.first)
        #expect(note.text == "My private rewrite")
        #expect(note.baseline == "First take")
        #expect(note.hasUnpublishedChanges)

        try store.adoptRemoteReview(remoteId: 1, review: "Edited on web")
        #expect(store.notes.first?.hasUnpublishedChanges == false)
    }

    @Test func friendCandidatesSkipSettledAndFinishedBooks() {
        let wanted = local("wanted", title: "Wanted")
        let unshelved = local("unshelved", title: "Not On Hardcover")
        let reading = local("reading", title: "Reading")
        let doneLocally = local("done", title: "Done", finished: true)
        let remote = [
            HardcoverTransferBook(id: 1, title: "Wanted", status: 1),
            HardcoverTransferBook(id: 3, title: "Reading", status: 2),
        ]
        let insights = HardcoverInsights(remote: remote, books: [wanted, unshelved, reading, doneLocally],
                                         matches: [match(wanted, 1), match(unshelved, 2), match(reading, 3), match(doneLocally, 4)])

        #expect(insights.friendCandidates == [1, 2])
        #expect(insights.local(for: 2).map(\.stableId) == [unshelved.stableId])
        #expect(insights.availableIds == [1, 3])
    }

    @Test func goalsAndFriendPicksFollowTheirPreferences() throws {
        let store = HardcoverInsightsStore(directory: directory(), account: "a", currentAccount: { "a" })
        let goal = HardcoverInsightsGoal(year: 2024, target: 12, current: 12, archived: true)
        let pick = HardcoverFriendPick(bookId: 7, friends: ["robin"], count: 1, average: 4.5)
        try store.recordGoals([2024: goal])
        try store.recordFriendPicks([pick])
        #expect(store.archive.goals.isEmpty && store.archive.friendPicks == nil)

        var preferences = HardcoverInsightsPreferences()
        preferences.importGoals = true
        preferences.friendRecommendations = true
        try store.setPreferences(preferences)
        try store.recordGoals([2024: goal])
        try store.recordFriendPicks([pick])
        #expect(store.archive.goals[2024]?.isMet == true)
        #expect(store.archive.friendPicks == [pick])

        preferences.friendRecommendations = false
        try store.setPreferences(preferences)
        #expect(store.archive.friendPicks == nil)
        #expect(store.archive.goals[2024]?.archived == true)
    }

    @Test func socialResultsRejectAnotherProfileOrAccount() throws {
        let store = HardcoverInsightsStore(directory: directory(), account: "a", currentAccount: { nil })
        var preferences = HardcoverInsightsPreferences()
        preferences.importGoals = true
        preferences.friendRecommendations = true
        try store.setPreferences(preferences)
        #expect(throws: HardcoverInsightsError.self) { try store.recordGoals([:]) }
        #expect(throws: HardcoverInsightsError.self) { try store.recordFriendPicks([]) }
        #expect(store.archive.friendPicks == nil)
    }

    @Test func goalsSavedBeforeArchiveFlagStillDecode() throws {
        let data = Data(#"{"year":2023,"target":10,"current":4}"#.utf8)
        let goal = try JSONDecoder().decode(HardcoverInsightsGoal.self, from: data)
        #expect(goal == HardcoverInsightsGoal(year: 2023, target: 10, current: 4))
        #expect(!goal.archived)
    }

    @Test func disablingReviewsKeepsOnlyUnpublishedNotes() throws {
        let store = HardcoverInsightsStore(directory: directory(), account: "a", currentAccount: { "a" })
        var preferences = HardcoverInsightsPreferences()
        preferences.importReviews = true
        try store.setPreferences(preferences)
        try store.ingest(remote: [
            HardcoverTransferBook(id: 1, title: "Synced", review: "Same"),
            HardcoverTransferBook(id: 2, title: "Edited", review: "Old"),
        ], available: [])
        try store.saveNote(remoteId: 2, title: "Edited", text: "Mine")
        preferences.importReviews = false
        try store.setPreferences(preferences)
        #expect(store.notes.map(\.remoteId) == [2])
        #expect(store.archive.books.allSatisfy { $0.review == nil })
    }
}
