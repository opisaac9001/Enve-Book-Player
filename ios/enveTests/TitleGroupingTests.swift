import Foundation
import SwiftData
import Testing

@testable import enve

@MainActor
struct TitleGroupingTests {
    private let shelf = UUID()
    private let other = UUID()

    private func audio(_ id: String, title: String = "The Long Road", author: String? = "Ada North", provider: UUID? = nil) -> Book {
        Book(id: id, title: title, author: author, duration: 3_600, source: .audiobookshelf, providerId: provider ?? shelf, libraryId: "books")
    }

    private func ebook(_ id: String, title: String = "The Long Road", author: String? = "Ada North", provider: UUID? = nil) -> Book {
        Book(id: id, title: title, author: author, source: .audiobookshelf, mediaType: .ebook, providerId: provider ?? other, libraryId: "books")
    }

    @Test func anExplicitLinkAcrossServicesShowsOneCoverWithBothFormats() {
        let listen = audio("a1")
        var read = ebook("e1", title: "Long Road, The (Retail)")
        read.linkedAudiobookStableId = listen.stableId

        let groups = TitleGrouping.groups([read, listen])

        #expect(groups.count == 1)
        #expect(groups[0].representative.uniqueId == listen.uniqueId)
        #expect(groups[0].formats == [.audiobook, .ebook])
        #expect(Set(groups[0].members.map(\.uniqueId)) == [listen.uniqueId, read.uniqueId])
    }

    @Test func matchingTitlesAloneNeverGroup() {
        let listen = audio("a1")
        let read = ebook("e1")
        let anonymousA = ebook("e2", author: nil, provider: shelf)
        let anonymousB = ebook("e3", author: nil)

        #expect(TitleGrouping.groups([listen, read]).count == 2)
        #expect(TitleGrouping.groups([anonymousA, anonymousB]).count == 2)
        #expect(TitleGrouping.groups([anonymousA, ebook("e5", author: "Unknown Author")]).count == 2)
        #expect(TitleGrouping.groups([ebook("e4", author: "Someone Else", provider: shelf), read]).count == 2)
    }

    @Test func narratorResultsIncludeLinkedFormatsWithoutAddingOtherTitles() throws {
        var listen = audio("audio")
        listen.narrator = "Ada North"
        listen.currentTime = 420
        var read = ebook("text")
        read.ebookProgress = 0.4
        read.linkedAudiobookStableId = listen.stableId
        var narrated = ebook("narrated", provider: UUID())
        narrated.readAloudSourceStableId = read.stableId
        narrated.linkedAudiobookStableId = listen.stableId
        let links = [(read.stableId, read.linkedAudiobookStableId, read.readAloudSourceStableId),
                     (narrated.stableId, narrated.linkedAudiobookStableId, narrated.readAloudSourceStableId)]
        let ids = TitleGrouping.linkedIDs(for: [listen], links: links)
        #expect(ids == [listen.stableId, read.stableId, narrated.stableId])
        let groups = TitleGrouping.groups([listen], linked: LinkedEditions(books: [read, narrated, ebook("other", title: "Elsewhere")]))
        #expect(groups.count == 1)
        let title = try #require(groups.first)
        #expect(title.representative.uniqueId == listen.uniqueId)
        #expect(title.formats == [.audiobook, .ebook, .readAloud])
        #expect(title.members.first { $0.uniqueId == read.uniqueId }?.ebookProgress == 0.4)
        #expect(title.members.first { $0.uniqueId == listen.uniqueId }?.currentTime == 420)
    }

    @Test func persistedLinksExpandAFilteredTitleAcrossThreeServices() async throws {
        let schema = Schema(versionedSchema: BookStoreSchemaV2.self)
        let configuration = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let store = SwiftDataBookStore(container: try ModelContainer(for: schema, configurations: [configuration]))
        let listen = audio("listen")
        let text = Book(id: "read", title: "A retail title", source: .booklore, mediaType: .ebook, providerId: other)
        var narration = Book(id: "aligned", title: "Narrated", source: .storyteller, mediaType: .ebook, providerId: UUID())
        narration.readAloudSourceStableId = text.stableId
        await store.upsertBooks([listen, text, narration, ebook("unrelated")])
        await store.upsertLink(ebookStableId: text.stableId, audiobookStableId: listen.stableId, chapterOffset: 2)
        for match in [listen, text, narration] {
            let linked = await store.visibleLinkedEditions(for: [match])
            let groups = TitleGrouping.groups([match], linked: linked)
            #expect(groups.count == 1)
            let group = try #require(groups.first)
            #expect(group.formats == [.audiobook, .ebook, .readAloud])
            #expect(group.representative.uniqueId == match.uniqueId)
            #expect(group.members.count == 3)
            #expect(group.members.first { $0.uniqueId == text.uniqueId }?.linkedAudiobookStableId == nil)
        }
        #expect(await store.book(stableId: text.stableId)?.linkedAudiobookStableId == nil)
    }

    @Test func aNarratedEPUBAndPlainTextCanBothLinkToOneAudiobook() {
        let listen = audio("audio")
        var text = ebook("text")
        var narrated = ebook("sync", provider: UUID())
        narrated.epub3Features = EPUB3Features(hasMediaOverlay: true, smilFileCount: 1)
        text.linkedAudiobookStableId = listen.stableId
        narrated.linkedAudiobookStableId = listen.stableId
        let groups = TitleGrouping.groups([listen, text, narrated])
        #expect(groups.count == 1)
        #expect(groups.first?.formats == [.audiobook, .ebook, .readAloud])
    }

    @Test func ambiguousPartnersOutsideTheFilterDoNotBecomeResults() {
        let listen = audio("audio")
        var one = ebook("one")
        var two = ebook("two")
        one.linkedAudiobookStableId = listen.stableId
        two.linkedAudiobookStableId = listen.stableId
        let titles = TitleGrouping.groups([listen], linked: LinkedEditions(books: [one, two]))
        #expect(titles.count == 1)
        #expect(titles.first?.formats == [.audiobook])
    }

    @Test func theSameEditionOnDifferentConnectionsCollapses() {
        let first = audio("a1", provider: shelf)
        let second = audio("p9", provider: other)

        let groups = TitleGrouping.groups([first, second])

        #expect(groups.count == 1)
        #expect(groups[0].members.count == 2)
    }

    @Test func aRepeatedEditionInsideOneConnectionIsAmbiguous() {
        let first = audio("a1", provider: shelf)
        let duplicate = audio("a2", provider: shelf)
        let elsewhere = audio("p9", provider: other)

        #expect(TitleGrouping.groups([first, duplicate, elsewhere]).count == 3)
    }

    @Test func anAudiobookClaimedByTwoEbooksStaysSeparate() {
        let listen = audio("a1")
        var first = ebook("e1", title: "First")
        var second = ebook("e2", title: "Second", provider: UUID())
        first.linkedAudiobookStableId = listen.stableId
        second.linkedAudiobookStableId = listen.stableId

        #expect(TitleGrouping.groups([listen, first, second]).count == 3)
    }

    @Test func aReadAlongJoinsItsSourceEbook() {
        let source = ebook("e1")
        var readAlong = ebook("e1-aligned", title: "Aligned copy", provider: UUID())
        readAlong.readAloudSourceStableId = source.stableId

        let groups = TitleGrouping.groups([readAlong, source])

        #expect(groups.count == 1)
        #expect(groups[0].formats == [.ebook, .readAloud])
    }

    @Test func userMergesGroupAndSplitsBlockEditionMatching() {
        let first = audio("a1", title: "Unrelated Title", provider: shelf)
        let second = ebook("e1", title: "Other Title")
        let merged = TitleGrouping.groups([first, second]) { _ in "w:merged" }
        #expect(merged.count == 1)

        let copyA = audio("a2", provider: shelf)
        let copyB = audio("p2", provider: other)
        let split = TitleGrouping.groups([copyA, copyB]) { $0.uniqueId == copyB.uniqueId ? "split:\($0.stableId)" : nil }
        #expect(split.count == 2)
    }

    @Test func theRepresentativeIsTheStartedCopyAndMembersKeepTheirOwnState() {
        let listen = audio("a1")
        var read = ebook("e1")
        read.linkedAudiobookStableId = listen.stableId
        read.ebookProgress = 0.4
        read.lastUpdate = Date()
        let later = audio("z9", title: "Another Book")

        let groups = TitleGrouping.groups([later, listen, read])

        #expect(groups.map(\.representative.uniqueId) == [later.uniqueId, read.uniqueId])
        let members = groups[1].members
        #expect(members.first { $0.uniqueId == listen.uniqueId }?.currentTime == 0)
        #expect(members.first { $0.uniqueId == read.uniqueId }?.ebookProgress == 0.4)
        #expect(members.first { $0.uniqueId == read.uniqueId }?.linkedAudiobookStableId == listen.stableId)
    }
}

@MainActor
struct SeriesNextDownloadPolicyTests {
    private let library = UUID()

    private func book(_ id: String, sequence: String?, provider: UUID? = nil, mediaType: AppMediaType = .audiobook, isFinished: Bool = false) -> Book {
        var book = Book(id: id, title: "Title \(id)", duration: 600, source: .audiobookshelf, mediaType: mediaType,
                        isFinished: isFinished, providerId: provider ?? library, libraryId: "books")
        book.series = "Fixture Run"
        book.seriesSequence = sequence
        return book
    }

    private func nextBook(after current: Book, in series: [Book], canDownload: (Book) -> Bool) -> Book? {
        SeriesNextDownloadPolicy.nextBook(after: current, in: TitleGrouping.groups(series), canDownload: canDownload)?.book
    }

    @Test func picksTheNextAudiobookWithoutSkippingFinishedOnes() {
        let current = book("one", sequence: "1")
        let series = [book("three", sequence: "3"), current, book("two", sequence: "2", isFinished: true),
                      book("ebook", sequence: "2", mediaType: .ebook)]

        #expect(nextBook(after: current, in: series) { _ in true }?.id == "two")
    }

    @Test func prefersTheSameLibraryWhenTheNextBookIsOnSeveralServers() {
        let current = book("one", sequence: "1")
        let mine = book("two", sequence: "2")
        let elsewhere = book("two-elsewhere", sequence: "2", provider: UUID())

        #expect(nextBook(after: current, in: [elsewhere, current, mine]) { _ in true }?.id == "two")
    }

    @Test func cannotSkipAnEbookOnlyVolumeOrLoseItsLinkedAudio() {
        let current = book("one", sequence: "1")
        var text = book("text", sequence: "1½", mediaType: .ebook)
        let audio = book("audio", sequence: nil)
        let later = book("two", sequence: "2")
        #expect(nextBook(after: current, in: [text, later]) { _ in true } == nil)
        text.linkedAudiobookStableId = audio.stableId
        let groups = TitleGrouping.groups([text, later], linked: LinkedEditions(books: [audio]))
        let selection = SeriesNextDownloadPolicy.nextBook(after: current, in: groups) { _ in true }
        #expect(selection?.book.uniqueId == audio.uniqueId)
        #expect(selection?.label == "Book 1½ · Title audio")
    }

    @Test func ambiguousOrUndownloadableNextBooksOfferNothing() {
        let current = book("one", sequence: "1")
        let twins = [book("two-a", sequence: "2"), book("two-b", sequence: "2")]
        #expect(nextBook(after: current, in: [current] + twins) { _ in true } == nil)

        let next = book("two", sequence: "2")
        let afterThat = book("three", sequence: "3")
        #expect(nextBook(after: current, in: [current, next, afterThat]) { $0.id != "two" } == nil)
    }

    @Test func requiresASequenceAndLabelsWithTheNumber() {
        #expect(nextBook(after: book("one", sequence: nil), in: [book("two", sequence: "2")]) { _ in true } == nil)
        let current = book("one", sequence: "1")
        let next = book("two", sequence: "2")
        let selection = SeriesNextDownloadPolicy.nextBook(after: current, in: TitleGrouping.groups([next])) { _ in true }
        #expect(selection?.label == "Book 2 · Title two")
    }
}
