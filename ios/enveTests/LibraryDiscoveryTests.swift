import Foundation
import Testing

@testable import enve

struct LibraryDiscoveryTests {
    @Test func downloadWithMissingLinkedCompanionIsPartial() {
        var companion = makeBook(id: "audio", title: "Companion")
        companion.mediaType = .audiobook
        let readiness = LibraryOfflineReadiness.evaluate(
            book: makeBook(id: "ebook", title: "Text"), isDownloaded: true, companion: companion, companionDownloaded: false
        )

        #expect(readiness == .partial(missing: ["Linked audiobook “Companion” isn’t downloaded"]))
        #expect(readiness.explanation != nil)
    }

    @Test func downloadWithoutCompanionOrWithDownloadedCompanionIsComplete() {
        let book = makeBook(id: "book", title: "Book")
        #expect(LibraryOfflineReadiness.evaluate(book: book, isDownloaded: true, companion: nil, companionDownloaded: false) == .complete)
        #expect(LibraryOfflineReadiness.evaluate(book: book, isDownloaded: true, companion: book, companionDownloaded: true) == .complete)
        #expect(LibraryOfflineReadiness.evaluate(book: book, isDownloaded: false, companion: nil, companionDownloaded: false) == .unavailable)
    }

    @Test func missingTracksMakeDownloadPartial() {
        let book = makeBook(id: "audio", title: "Audio")
        let readiness = LibraryOfflineReadiness.evaluate(
            book: book, isDownloaded: true, missingTracks: 2, companion: nil, companionDownloaded: false
        )
        #expect(readiness == .partial(missing: ["2 audio tracks missing or incomplete"]))
    }

    @Test func companionTrackGapsAreExplainedOnlyWhenCompanionIsDownloaded() {
        var companion = makeBook(id: "audio", title: "Companion")
        companion.mediaType = .audiobook
        let ebook = makeBook(id: "ebook", title: "Text")
        let incomplete = LibraryOfflineReadiness.evaluate(
            book: ebook, isDownloaded: true, companion: companion, companionDownloaded: true, companionMissingTracks: 1
        )
        #expect(incomplete == .partial(missing: ["Linked audiobook “Companion” has 1 audio track missing or incomplete"]))
        let absent = LibraryOfflineReadiness.evaluate(
            book: ebook, isDownloaded: true, companion: companion, companionDownloaded: false, companionMissingTracks: 3
        )
        #expect(absent == .partial(missing: ["Linked audiobook “Companion” isn’t downloaded"]))
    }

    @Test func missingTrackCountAcceptsConsolidatedSingleFile() {
        #expect(LibraryOfflineReadiness.missingTrackCount(expectedTracks: 12, foundFiles: 1) == 0)
        #expect(LibraryOfflineReadiness.missingTrackCount(expectedTracks: 12, foundFiles: 12) == 0)
        #expect(LibraryOfflineReadiness.missingTrackCount(expectedTracks: 12, foundFiles: 9) == 3)
        #expect(LibraryOfflineReadiness.missingTrackCount(expectedTracks: 12, foundFiles: 0) == 12)
        #expect(LibraryOfflineReadiness.missingTrackCount(expectedTracks: 1, foundFiles: 0) == 0)
        #expect(LibraryOfflineReadiness.missingTrackCount(expectedTracks: nil, foundFiles: 0) == 0)
    }

    @Test func personalSearchFindsBookmarkNotesWithTheirPlace() {
        let book = makeBook(id: "b", title: "Book")
        let audio = Bookmark(bookId: "b", position: 125, title: "Bookmark", note: "Lighthouse scene", mediaType: .audiobook)
        let text = Bookmark(bookId: "b", position: 0, title: "Page", note: "lighthouse again", locator: "{}", mediaType: .ebook)
        let silent = Bookmark(bookId: "b", position: 9, title: "Other", mediaType: .audiobook)
        let matches = LibraryPersonalSearchIndex.matches(
            query: "lighthouse", books: [book], annotationsByBook: [:],
            bookmarksByBook: [book.stableId: [audio, text, silent]], vocab: []
        )
        #expect(matches.map(\.kind) == [.note, .note])
        #expect(matches[0].position == 125 && matches[0].locator == nil && matches[0].opensAtMatch)
        #expect(matches[1].position == nil && matches[1].locator == "{}" && matches[1].opensAtMatch)
        #expect(matches.allSatisfy { $0.book?.stableId == book.stableId })
    }

    @Test func chapterFitUsesRemainingTimeAndPlaybackRate() {
        var book = makeBook(id: "fit", title: "Fit", chapters: [
            Chapter(id: "a", start: 0, end: 600, title: "A", index: 0),
            Chapter(id: "b", start: 600, end: 1_800, title: "B", index: 1),
            Chapter(id: "c", start: 1_800, end: 3_600, title: "C", index: 2),
        ])
        book.currentTime = 300

        let normal = LibraryChapterFit.choices(book: book, rate: 1, breakDuration: 1_200, isAvailable: true)
        #expect(normal?.map(\.id) == ["a"])
        let fast = LibraryChapterFit.choices(book: book, rate: 2, breakDuration: 1_200, isAvailable: true)
        #expect(fast?.map(\.id) == ["a", "b"])
        #expect(fast?.last?.elapsedAtEnd == 750)
    }

    @Test func chapterFitIsSuppressedWithoutReliableTimingOrAvailability() {
        let timed = makeBook(id: "t", title: "T", chapters: [Chapter(id: "a", start: 0, end: 600, title: "A", index: 0)])
        #expect(LibraryChapterFit.choices(book: timed, rate: 1, breakDuration: 1_200, isAvailable: false) == nil)
        let untimed = makeBook(id: "u", title: "U", chapters: [Chapter(id: "a", start: 0, end: 0, title: "A", index: 0)])
        #expect(LibraryChapterFit.choices(book: untimed, rate: 1, breakDuration: 1_200, isAvailable: true) == nil)
        var ebook = timed
        ebook.mediaType = .ebook
        #expect(LibraryChapterFit.choices(book: ebook, rate: 1, breakDuration: 1_200, isAvailable: true) == nil)
    }

    @Test func quickActionsHideServerActionsWhenConnectionIsOffline() {
        let book = makeBook(id: "remote", title: "Remote", source: .audiobookshelf)
        let offline = LibraryQuickActionPlan.make(book: book, isDownloaded: true, isConnectionReachable: false)
        #expect(offline.canUseOffline)
        #expect(!offline.offersServerActions)
        #expect(offline.serverNotice != nil)
        let online = LibraryQuickActionPlan.make(book: book, isDownloaded: false, isConnectionReachable: true)
        #expect(!online.canUseOffline && online.offersServerActions && online.serverNotice == nil)
        let local = LibraryQuickActionPlan.make(book: makeBook(id: "l", title: "L"), isDownloaded: false, isConnectionReachable: false)
        #expect(local.canUseOffline && !local.offersServerActions && local.serverNotice == nil)
    }

    @Test func personalSearchMatchesTitlesAndAuthors() {
        var book = makeBook(id: "p", title: "The Quiet Harbor")
        book.author = "Mara Lind"
        let byTitle = LibraryPersonalSearchIndex.matches(query: "harbor", books: [book], annotationsByBook: [:], vocab: [])
        #expect(byTitle.map(\.kind) == [.title])
        #expect(LibraryPersonalSearchIndex.matches(query: "lind", books: [book], annotationsByBook: [:], vocab: []).count == 1)
        #expect(LibraryPersonalSearchIndex.matches(query: "  ", books: [book], annotationsByBook: [:], vocab: []).isEmpty)
    }

    private func makeBook(id: String, title: String, chapters: [Chapter]? = nil, source: Book.BookSource = .local) -> Book {
        Book(id: id, title: title, chapters: chapters, source: source, providerId: UUID(), libraryId: "tests")
    }
}
