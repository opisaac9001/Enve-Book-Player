import Foundation
import Testing

@testable import enve

struct KeepNextOfflinePolicyTests {
    @Test func companionDownloadsAreOptInAndPersistWithoutChangingTheSeriesCount() throws {
        var prefs = try JSONDecoder().decode(UserPreferences.self, from: Data(#"{"keepNextItemsOfflineCount":3}"#.utf8))
        #expect(!prefs.keepNextOfflineEbookCompanions)
        prefs.keepNextOfflineEbookCompanions = true
        let restored = try JSONDecoder().decode(UserPreferences.self, from: JSONEncoder().encode(prefs))
        #expect(restored.keepNextOfflineEbookCompanions)
        #expect(restored.keepNextItemsOfflineCount == 3)
    }

    @Test func explicitLinksOverrideCatalogLinksAndAmbiguousEditionsAreSkipped() {
        let provider = UUID()
        let audio = book("audio", providerID: provider, sequence: "1")
        let editions = ["first", "second"].map { id -> Book in
            var edition = book(id, providerID: provider, sequence: "1")
            edition.mediaType = .ebook
            edition.linkedAudiobookStableId = audio.stableId
            return edition
        }
        #expect(KeepNextOfflinePolicy.companion(for: audio, ebooks: editions, manual: [:]) == nil)
        let selected = [editions[1].stableId: audio.stableId]
        #expect(KeepNextOfflinePolicy.companion(for: audio, ebooks: editions, manual: selected)?.id == "second")
        let moved = [editions[0].stableId: "another audio"]
        #expect(KeepNextOfflinePolicy.companion(for: audio, ebooks: editions, manual: moved)?.id == "second")
    }

    @Test func linkedEbookFillsAnExistingAudioSlotAndDoesNotExpandTheWindow() {
        let provider = UUID()
        let audio = book("two", providerID: provider, sequence: "2")
        let next = book("three", providerID: provider, sequence: "3")
        var ebook = book("two", providerID: UUID(), sequence: "2")
        ebook.mediaType = .ebook
        let missing = KeepNextOfflinePolicy.downloadsNeeded(
            from: [audio, next], targetCount: 1, companions: [audio.stableId: ebook],
            isKeptOffline: { $0.stableId == audio.stableId }
        )
        #expect(missing.map(\.stableId) == [ebook.stableId])
    }

    @Test func seriesCandidatesFollowFractionalSequenceAndSkipFinishedBooks() {
        let providerID = UUID()
        let books = [
            book("three", providerID: providerID, sequence: "3"),
            book("one", providerID: providerID, sequence: "1"),
            book("two-and-a-half", providerID: providerID, sequence: "2.5"),
            book("two", providerID: providerID, sequence: "2"),
            book("four", providerID: providerID, sequence: "4", isFinished: true),
        ]

        let candidates = KeepNextOfflinePolicy.seriesCandidates(current: books[3], books: books)

        #expect(candidates.map(\.id) == ["two-and-a-half", "three"])
    }

    @Test func offlineAndAutoplayChooseTheSameUnfinishedVolumesWithoutACachedCurrentBook() {
        let provider = UUID()
        let current = book("current", providerID: provider, sequence: "2")
        var read = book("read", providerID: provider, sequence: "2.1")
        read.serverReadStatus = "read"
        var otherLibrary = book("other library", providerID: provider, sequence: "2.15")
        otherLibrary.libraryId = "other"
        var otherSeries = book("other series", providerID: provider, sequence: "2.16")
        otherSeries.series = "Another series"
        let next = book("next", providerID: provider, sequence: " 2.25 ")
        let books = [
            read, otherLibrary, otherSeries, next, next,
            book("other server", providerID: UUID(), sequence: "2.05"),
            book("also current", providerID: provider, sequence: "2.0"),
            book("other edition", providerID: provider, sequence: "2.250"),
            book("later", providerID: provider, sequence: "2.5"),
            book("unknown", providerID: provider, sequence: nil),
            book("invalid", providerID: provider, sequence: "Infinity"),
        ]
        let upcoming = KeepNextOfflinePolicy.seriesCandidates(current: current, books: books)
        #expect(upcoming.map(\.id) == ["next", "later"])
        #expect(SeriesAutoAdvancePolicy.nextBook(after: current, in: books)?.stableId == next.stableId)
    }

    @Test func unnumberedSeriesKeepNaturalOrderForDownloadsOnly() {
        let provider = UUID()
        let books = ["Volume 10", "Volume 2", "Volume 1", "Volume 3"].map {
            book($0, providerID: provider, sequence: nil)
        }
        let upcoming = KeepNextOfflinePolicy.seriesCandidates(current: books[1], books: books)
        #expect(upcoming.map(\.id) == ["Volume 3", "Volume 10"])
        #expect(SeriesAutoAdvancePolicy.nextBook(after: books[1], in: books) == nil)
    }

    @Test func podcastCandidatesRespectTheDisplayedEpisodeOrder() {
        let providerID = UUID()
        let oldest = episode("oldest", providerID: providerID, date: Date(timeIntervalSince1970: 1))
        let middle = episode("middle", providerID: providerID, date: Date(timeIntervalSince1970: 2))
        let newest = episode("newest", providerID: providerID, date: Date(timeIntervalSince1970: 3))

        #expect(
            KeepNextOfflinePolicy.podcastCandidates(
                current: newest,
                episodes: [oldest, newest, middle],
                newestFirst: true
            ).map(\.id) == ["middle", "oldest"]
        )
        #expect(
            KeepNextOfflinePolicy.podcastCandidates(
                current: oldest,
                episodes: [oldest, newest, middle],
                newestFirst: false
            ).map(\.id) == ["middle", "newest"]
        )
    }

    @Test func onlyDownloadsEnoughItemsToFillTheOfflineWindow() {
        let providerID = UUID()
        let candidates = ["two", "three", "four", "five"].map {
            book($0, providerID: providerID, sequence: nil)
        }

        let needed = KeepNextOfflinePolicy.downloadsNeeded(
            from: candidates,
            targetCount: 3,
            isKeptOffline: { $0.id == "two" }
        )

        #expect(needed.map(\.id) == ["three", "four"])

        let laterDownloadDoesNotShrinkTheWindow = KeepNextOfflinePolicy.downloadsNeeded(
            from: candidates,
            targetCount: 3,
            isKeptOffline: { $0.id == "five" }
        )

        #expect(laterDownloadDoesNotShrinkTheWindow.map(\.id) == ["two", "three", "four"])
    }

    private func book(
        _ id: String,
        providerID: UUID,
        sequence: String?,
        isFinished: Bool = false
    ) -> Book {
        var book = Book(
            id: id,
            title: id,
            seriesInfo: SeriesInfo(name: "The Series", sequence: sequence),
            duration: 600,
            isFinished: isFinished,
            libraryId: "library",
            providerId: providerID
        )
        book.seriesSequence = sequence
        return book
    }

    private func episode(_ id: String, providerID: UUID, date: Date) -> Book {
        Book(
            id: id,
            title: id,
            duration: 600,
            isPodcastEpisode: true,
            episodeId: id,
            podcastLibraryItemId: "show",
            dateAdded: date,
            libraryId: "podcasts",
            providerId: providerID
        )
    }
}
