import Foundation
import Testing

@testable import enve

@MainActor
struct LibraryFormatGroupingTests {
    @Test func pairedFormatsUseTheAudiobookAtTheFirstMembersPosition() {
        let (audio, ebook) = pair()
        let other = Book(id: "other", title: "Another book")
        let grouping = LibraryFormatGrouping([ebook, other, audio])

        #expect(grouping.books.map(\.uniqueId) == [audio.uniqueId, other.uniqueId])
        #expect(grouping.membersByRepresentative[audio.uniqueId]?.map(\.uniqueId) == [audio.uniqueId, ebook.uniqueId])
        #expect(grouping.representativeByMember[ebook.uniqueId] == audio.uniqueId)
        #expect(audio.stableId != ebook.stableId)
        #expect(audio.downloadKey != ebook.downloadKey)
        #expect(WorkIdentity.workKey(for: audio) != WorkIdentity.workKey(for: ebook))
        #expect(grouping.membersByRepresentative[audio.uniqueId]?.first?.currentTime == 60)
        #expect(grouping.membersByRepresentative[audio.uniqueId]?.last?.ebookProgress == 0.23)
    }

    @Test func filteringOrAnIncompletePageRetainsTheAvailableFormat() {
        let (audio, ebook) = pair()

        #expect(LibraryFormatGrouping([audio]).books.map(\.uniqueId) == [audio.uniqueId])
        #expect(LibraryFormatGrouping([ebook]).books.map(\.uniqueId) == [ebook.uniqueId])
        #expect(LibraryFormatGrouping([ebook]).membersByRepresentative.isEmpty)
        #expect(LibraryFormatGrouping([ebook, audio]).books.map(\.uniqueId) == [audio.uniqueId])
        #expect(LibraryFormatGrouping([]).books.isEmpty)
    }

    @Test func aPageOfCounterpartsRetainsTheExistingVisiblePagingTarget() {
        let pairs = (0..<200).map { _ in pair() }
        let firstPage = pairs.map { $0.0 }
        let nextPage = pairs.map { $0.1 }
        let grouping = LibraryFormatGrouping(firstPage + nextPage)

        #expect(grouping.books.map(\.uniqueId) == firstPage.map(\.uniqueId))
        #expect(grouping.books.last?.uniqueId == firstPage.last?.uniqueId)
        #expect((firstPage + nextPage).last?.uniqueId != grouping.books.last?.uniqueId)
    }

    @Test func matchingMetadataDoesNotCreateALink() {
        var (audio, ebook) = pair()
        ebook.title = audio.title
        ebook.author = audio.author
        audio.linkedAudiobookStableId = nil
        ebook.linkedAudiobookStableId = nil

        #expect(LibraryFormatGrouping([audio, ebook]).books.count == 2)
    }

    @Test func oneWayAndStaleLinksRemainSeparate() {
        var (audio, ebook) = pair()
        audio.linkedAudiobookStableId = nil
        #expect(LibraryFormatGrouping([audio, ebook]).books.count == 2)
        audio.linkedAudiobookStableId = "missing"
        #expect(LibraryFormatGrouping([audio, ebook]).books.count == 2)
        audio.linkedAudiobookStableId = ebook.stableId
        ebook.linkedAudiobookStableId = "missing"
        #expect(LibraryFormatGrouping([audio, ebook]).books.count == 2)
    }

    @Test(arguments: [true, false])
    func bothFormatsMustDeclareAnAlternate(audioMissing: Bool) {
        var (audio, ebook) = pair()
        if audioMissing { audio.hasAlternateFormat = false } else { ebook.hasAlternateFormat = false }
        #expect(LibraryFormatGrouping([audio, ebook]).books.count == 2)
    }

    @Test(arguments: ["provider", "library", "source"])
    func reciprocalLinksCannotCrossScopes(scope: String) {
        var (audio, ebook) = pair(ebookSource: scope == "source" ? .audiobookshelf : .bookOrbit)
        switch scope {
        case "provider": ebook.providerId = UUID()
        case "library": ebook.libraryId = "other"
        default: break
        }
        audio.linkedAudiobookStableId = ebook.stableId
        ebook.linkedAudiobookStableId = audio.stableId

        #expect(LibraryFormatGrouping([audio, ebook]).books.count == 2)
    }

    @Test func largeLoadedCatalogStillGroupsPairs() {
        let (audio, ebook) = pair()
        let otherBooks = (0..<5_001).map { Book(id: "book-\($0)", title: "Book \($0)") }
        let candidates = [ebook] + otherBooks + [audio]
        let grouping = LibraryFormatGrouping(candidates)

        #expect(grouping.books.count == 5_002)
        #expect(grouping.books.first?.uniqueId == audio.uniqueId)
        #expect(candidates.count == 5_003)
    }

    @Test func librarySelectionIncludesBothFilesAndCountsOneCard() async throws {
        let fixture = try OfflineAvailabilityFixture()
        let (audio, ebook) = pair(providerId: fixture.providerID)
        await fixture.session.bookStore.upsertBooks([audio, ebook])
        let model = LibraryModel(profileSession: fixture.session)
        await model.bootstrap()

        #expect(model.books.count == 2)
        #expect(model.displayBooks.map(\.uniqueId) == [audio.uniqueId])
        #expect(model.resultSummary == "1 book")
        #expect(model.consolidatedWork(for: audio) == nil)
        model.toggleSelected(audio)
        #expect(model.selectedIds == [audio.uniqueId])
        #expect(model.selectedCards.map(\.uniqueId) == [audio.uniqueId])
        #expect(Set(model.selectedBooks.map(\.uniqueId)) == [audio.uniqueId, ebook.uniqueId])
        #expect(model.isLoadedSelectionComplete)
        model.toggleSelectionScope()
        #expect(model.selectedBooks.isEmpty)
        await fixture.close()
    }

    @Test(arguments: [LibraryMediaFilter.audiobooks, .ebooks])
    func mediaFiltersKeepOnlyTheirMatchingSelection(media: LibraryMediaFilter) async throws {
        let fixture = try OfflineAvailabilityFixture()
        let (audio, ebook) = pair(providerId: fixture.providerID)
        await fixture.session.bookStore.upsertBooks([audio, ebook])
        fixture.defaults.set(media.rawValue, forKey: "imagine.library.media")
        let model = LibraryModel(profileSession: fixture.session)
        await model.bootstrap()
        let expected = media == .audiobooks ? audio : ebook

        #expect(model.displayBooks.map(\.uniqueId) == [expected.uniqueId])
        model.toggleSelectionScope()
        #expect(model.selectedBooks.map(\.uniqueId) == [expected.uniqueId])
        #expect(model.selectedCards.map(\.uniqueId) == [expected.uniqueId])
        await fixture.close()
    }

    private func pair(providerId: UUID = UUID(), ebookSource: Book.BookSource = .bookOrbit) -> (Book, Book) {
        var audio = Book(id: "41", title: "Audio edition", author: "Audio author", duration: 120,
                         source: .bookOrbit, hasAlternateFormat: true, currentTime: 60,
                         providerId: providerId, libraryId: "1")
        var ebook = Book(id: "41_ebook_412", title: "Different ebook metadata", author: "Ebook author",
                         source: ebookSource, mediaType: .ebook, ebookProgress: 0.23,
                         hasAlternateFormat: true, providerId: providerId, libraryId: "1")
        audio.linkedAudiobookStableId = ebook.stableId
        ebook.linkedAudiobookStableId = audio.stableId
        return (audio, ebook)
    }
}
