import Foundation
import Testing
@testable import enve

@MainActor
struct HardcoverLibraryBridgeTests {
    private typealias Bridge = HardcoverLibraryBridge

    private func book(
        status: String? = nil,
        mediaType: AppMediaType = .ebook,
        ebookProgress: Double? = nil,
        finished: Bool = false
    ) -> Book {
        var book = Book(id: "book", title: "Fixture")
        book.mediaType = mediaType
        book.serverReadStatus = status
        book.ebookProgress = ebookProgress
        book.isFinished = finished
        return book
    }

    @Test func mapsServerStatusesToHardcoverIds() {
        #expect(Bridge.status(of: book(status: "WANT_TO_READ")) == (1, false))
        #expect(Bridge.status(of: book(status: "READING")) == (2, false))
        #expect(Bridge.status(of: book(status: "READ")) == (3, false))
        #expect(Bridge.status(of: book(status: "on_hold")) == (4, false))
        #expect(Bridge.status(of: book(status: "PAUSED")) == (4, false))
        #expect(Bridge.status(of: book(status: "ABANDONED")) == (5, false))
        #expect(Bridge.status(of: book(status: "WONT_READ")) == (6, false))
    }

    @Test func explicitStatusesWithoutHardcoverEquivalentAreProtected() {
        for raw in ["UNREAD", "RE_READING", "rereading", "PARTIALLY_READ", "SKIMMED", "SOMETHING_NEW"] {
            let result = Bridge.status(of: book(status: raw, ebookProgress: 0.4))
            #expect(result.status == nil)
            #expect(result.protected)
        }
    }

    @Test func derivesStatusWhenServerHasNone() {
        #expect(Bridge.status(of: book()) == (nil, false))
        #expect(Bridge.status(of: book(ebookProgress: 0.25)) == (2, false))
        #expect(Bridge.status(of: book(finished: true)) == (3, false))
        #expect(Bridge.status(of: book(status: "UNSET", ebookProgress: 0.25)) == (2, false))
        #expect(Bridge.status(of: book(status: "READING", finished: true)) == (3, false))
    }

    @Test func keepsHalfStarRatingsOnTheFivePointScale() {
        var rated = book()
        rated.personalRating = 3.5
        #expect(Bridge.rating(of: rated) == 3.5)
        rated.personalRating = 0
        #expect(Bridge.rating(of: rated) == nil)
        rated.personalRating = 7
        #expect(Bridge.rating(of: rated) == nil)
    }

    @Test func progressIsFractionalAndAbsentWhenUnstarted() {
        #expect(Bridge.progressFraction(of: book()) == nil)
        #expect(Bridge.progressFraction(of: book(ebookProgress: 0.42)) == 0.42)
        #expect(Bridge.progressFraction(of: book(finished: true)) == 1)
        var audio = book(mediaType: .audiobook)
        audio.duration = 200
        audio.currentTime = 50
        #expect(Bridge.progressFraction(of: audio) == 0.25)
    }

    @Test func onlyForwardTransitionsAreAllowed() {
        #expect(Bridge.isForward(from: nil, to: 2, progress: nil))
        #expect(Bridge.isForward(from: 2, to: 4, progress: 0.3))
        #expect(Bridge.isForward(from: 2, to: 3, progress: 0.3))
        #expect(!Bridge.isForward(from: 3, to: 2, progress: 1))
        #expect(!Bridge.isForward(from: 3, to: 5, progress: 1))
        #expect(!Bridge.isForward(from: 2, to: 2, progress: 0.3))
        #expect(!Bridge.isForward(from: 2, to: 1, progress: 0.3))
        #expect(!Bridge.isForward(from: nil, to: 1, progress: 0.1))
        #expect(Bridge.isForward(from: nil, to: 1, progress: nil))
        #expect(!Bridge.isForward(from: nil, to: 7, progress: nil))
    }

    @Test func snapshotReportsCapabilitiesAndOnlyReliableTimestamps() {
        var reading = book(status: "READING", ebookProgress: 0.5)
        reading.hardcoverBookId = 42
        reading.hardcoverSlug = "fixture"
        let capabilities = Bridge.Capabilities(statuses: [2, 3, 5], rating: true, progress: true)
        let at = Date(timeIntervalSince1970: 1_800_000_000)

        let snapshot = Bridge.snapshot(reading, capabilities: capabilities, progressUpdatedAt: at)
        #expect(snapshot.status == 2)
        #expect(snapshot.progress == 0.5)
        #expect(snapshot.hardcoverBookId == 42)
        #expect(snapshot.hardcoverSlug == "fixture")
        #expect(snapshot.updatedAt == at.ISO8601Format())
        #expect(snapshot.canStatus && snapshot.canRate && snapshot.canProgress)
        #expect(!snapshot.protectedStatus)

        let unstarted = Bridge.snapshot(book(), capabilities: capabilities, progressUpdatedAt: at)
        #expect(unstarted.updatedAt == nil)
        #expect(Bridge.snapshot(reading, capabilities: capabilities, progressUpdatedAt: nil).updatedAt == nil)
    }

    @Test func protectedAndFinishedBooksCannotTakeStatusOrProgress() {
        let all = Bridge.Capabilities(statuses: [1, 2, 3, 4, 5], rating: true, progress: true)
        let rereading = Bridge.snapshot(book(status: "RE_READING", ebookProgress: 0.2), capabilities: all, progressUpdatedAt: nil)
        #expect(rereading.protectedStatus)
        #expect(!rereading.canStatus)
        #expect(!rereading.canProgress)
        #expect(rereading.canRate)

        let finished = Bridge.snapshot(book(finished: true), capabilities: all, progressUpdatedAt: nil)
        #expect(!finished.canStatus)
        #expect(!finished.canProgress)
    }

    @Test func withoutOwnerSessionNothingIsWritable() async {
        let bridge = HardcoverLibraryBridge(session: { nil })
        let reading = book(status: "READING", ebookProgress: 0.5)
        let snapshot = bridge.snapshot(reading)
        #expect(!snapshot.canStatus && !snapshot.canRate && !snapshot.canProgress)
        #expect(await bridge.books().isEmpty)
        #expect(bridge.supportedStatuses(for: reading).isEmpty)
        await #expect(throws: HardcoverLibraryBridgeError.unavailable) {
            try await bridge.apply(book: reading, expected: snapshot, field: "progress", value: 0.6)
        }
    }

    @Test func grimmoryMetadataCarriesHardcoverIdentifiers() throws {
        let json = Data("""
        {"id": 7, "title": "Fixture", "readStatus": "READING", "personalRating": 7,
         "metadata": {"title": "Fixture", "hardcoverId": " the-fixture ", "hardcoverBookId": "1234"},
         "primaryFile": {"id": 70, "bookType": "EPUB", "fileName": "fixture.epub"}}
        """.utf8)
        let legacy = try JSONDecoder().decode(BookloreLegacyBook.self, from: json)
        let mapped = BookloreCatalogMapper.book(
            from: legacy,
            context: .init(providerId: UUID(), libraryId: "1", source: .booklore, serverURL: "http://grimmory.invalid")
        )
        #expect(mapped.hardcoverBookId == 1234)
        #expect(mapped.hardcoverSlug == "the-fixture")
        #expect(Bridge.rating(of: mapped) == 3.5)
        #expect(Bridge.status(of: mapped) == (2, false))
    }

    @Test func hardcoverIdentifiersSurviveCoding() throws {
        var original = book()
        original.hardcoverBookId = 99
        original.hardcoverSlug = "slug"
        let decoded = try JSONDecoder().decode(Book.self, from: JSONEncoder().encode(original))
        #expect(decoded.hardcoverBookId == 99)
        #expect(decoded.hardcoverSlug == "slug")
    }
}
