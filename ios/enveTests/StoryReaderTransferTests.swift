#if os(iOS)
import Foundation
import SwiftData
import Testing

@testable import enve

@MainActor
@Suite(.serialized)
struct StoryReaderTransferTests {
    let paths = ["OEBPS/chapter-1.xhtml": "1001", "OEBPS/chapter-2.xhtml": "1002"]

    struct Fixture {
        let storage: StoryReaderStorage
        let store: SwiftDataBookStore
        let book: Book
        let suite: String
    }

    func fixture() async throws -> Fixture {
        let schema = Schema(versionedSchema: BookStoreSchemaV2.self)
        let config = ModelConfiguration("Transfer-\(UUID().uuidString)", schema: schema, isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let store = SwiftDataBookStore(container: try ModelContainer(for: schema, configurations: [config]))
        let suite = "StoryReaderTransferTests.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        let book = Book(id: "story-\(UUID().uuidString)", title: "Story", backendId: "local", source: .local)
        await store.upsertBooks([book])
        return Fixture(storage: StoryReaderStorage(store: store, artifacts: ReaderArtifactsStore(defaults: defaults), defaults: defaults),
                       store: store, book: book, suite: suite)
    }

    func locator(_ href: String, _ progression: Double, _ total: Double, highlight: String? = nil) -> String {
        let text = highlight.map { #","text":{"after":" went on.","before":"Then ","highlight":"\#($0)"}"# } ?? ""
        return #"{"href":"\#(href)#p4","locations":{"cfi":"/4/2","progression":\#(progression),"totalProgression":\#(total)}\#(text),"type":"application/xhtml+xml"}"#
    }

    @Test func exportsEveryMarkWithPortableChaptersAndStableIDs() async throws {
        let lab = try await fixture()
        defer { UserDefaults().removePersistentDomain(forName: lab.suite) }
        let saved = Date(timeIntervalSince1970: 1_700_000_000.25)
        await lab.store.updateEbookProgress(uniqueId: lab.book.uniqueId, ebookProgress: 0.6,
                                            epubLocator: locator("chapter-2.xhtml", 0.2, 0.6), isFinished: false, lastUpdate: Date().addingTimeInterval(60))
        let bookmarkID = UUID()
        await lab.store.upsertBookmark(Bookmark(id: bookmarkID.uuidString, bookId: lab.book.stableId, position: 0.25, title: "Stop",
                                                note: "Return", timestamp: saved,
                                                locator: locator("/OEBPS/chapter-1.xhtml", 0.5, 0.25), mediaType: .ebook),
                                       bookStableId: lab.book.stableId)
        let note = ReaderAnnotation(id: "kavita-42", bookId: lab.book.id, locator: locator("chapter-1.xhtml", 0.75, 0.375, highlight: "the lamp"),
                                    position: 0.375, text: "the lamp", note: "Clue", colorHex: "#FF0000", chapterTitle: "One",
                                    updatedAt: saved)
        lab.storage.artifacts.saveAnnotations(bookId: lab.book.id, annotations: [note])

        let marks = try lab.storage.marks(bookID: lab.book.id, paths: paths)
        try #require(marks.count == 3)
        #expect(marks.map(\.kind) == ["progress", "bookmark", "note"])
        #expect(marks.map(\.chapter) == ["1002", "1001", "1001"])
        #expect(marks[0].id == "progress" && marks[0].percent == 0.6 && marks[0].fraction == 0.2)
        #expect(marks[1].id == bookmarkID.uuidString.lowercased())
        #expect(marks[1].modified == 1_700_000_000_250 && marks[1].title == "Stop" && marks[1].note == "Return")
        let exported = marks[2]
        #expect(UUID(uuidString: exported.id) != nil && exported.id == exported.id.lowercased())
        #expect(exported.id == StoryReaderStorage.canonicalID("kavita-42"))
        #expect((exported.quote, exported.before, exported.after) == ("the lamp", "Then ", " went on."))
        #expect((exported.color, exported.title, exported.note) == ("#FF0000", "One", "Clue"))
        #expect(try lab.storage.marks(bookID: lab.book.id, paths: paths) == marks)
    }

    @Test func applyUpsertsByAliasKeepsUnlistedMarksAndWritesCaches() async throws {
        let lab = try await fixture()
        defer { UserDefaults().removePersistentDomain(forName: lab.suite) }
        let kept = Bookmark(bookId: lab.book.stableId, position: 0.1, title: "Keep", locator: locator("chapter-1.xhtml", 0.2, 0.1), mediaType: .ebook)
        let edited = ReaderAnnotation(bookId: lab.book.stableId, locator: locator("chapter-1.xhtml", 0.5, 0.25, highlight: "old words"),
                                      text: "old words", style: .underline)
        await lab.store.upsertBookmark(kept, bookStableId: lab.book.stableId)
        await lab.store.upsertAnnotation(edited, bookStableId: lab.book.stableId)
        lab.storage.artifacts.saveBookmarks(bookId: lab.book.stableId, bookmarks: [kept])
        lab.storage.artifacts.saveAnnotations(bookId: lab.book.stableId, annotations: [edited])

        let added = UUID().uuidString.lowercased()
        let incoming = [
            StoryMark(id: "progress", kind: "progress", chapter: "1002", fraction: 0.5, percent: 0.75, quote: "", before: "",
                      after: "", note: "", title: "Two", color: "", modified: 1_800_000_000_000),
            StoryMark(id: edited.id.lowercased(), kind: "note", chapter: "1002", fraction: 0.1, percent: 0.55, quote: "new words",
                      before: "a ", after: " b", note: "Moved", title: "Two", color: "#00FF00", modified: 1_800_000_000_000),
            StoryMark(id: added, kind: "highlight", chapter: "1001", fraction: 0.9, percent: 0.45, quote: "fresh <b>&",
                      before: "", after: "", note: "", title: "", color: "", modified: 0),
        ]
        try lab.storage.apply(incoming, bookID: lab.book.id, paths: paths)

        let notes = await lab.store.annotations(forBookStableId: lab.book.stableId)
        #expect(notes.count == 2)
        let moved = try #require(notes.first { $0.id == edited.id })
        #expect(moved.note == "Moved" && moved.text == "new words" && moved.colorHex == "#00FF00" && moved.style == .underline)
        #expect(WebStoryRevisionAnchor(locatorJSON: moved.locator).href == "OEBPS/chapter-2.xhtml")
        #expect(notes.contains { $0.id == added && $0.text == "fresh <b>&" && $0.colorHex == "#FFF59D" })
        #expect(await lab.store.bookmarks(forBookStableId: lab.book.stableId).map(\.id) == [kept.id])
        let cached = lab.storage.artifacts.loadAnnotations(bookId: lab.book.stableId)
        #expect(Set(cached.map(\.id)) == [edited.id, added])
        #expect(cached.first { $0.id == edited.id }?.note == "Moved")
        let reopened = try #require(await lab.store.book(byBookId: lab.book.id))
        #expect(reopened.ebookProgress == 0.75)
        #expect(WebStoryRevisionAnchor(locatorJSON: reopened.epubLocator).href == "OEBPS/chapter-2.xhtml")

        let roundTrip = try lab.storage.marks(bookID: lab.book.id, paths: paths)
        #expect(Set(roundTrip.map(\.id)) == ["progress", StoryReaderStorage.canonicalID(kept.id), edited.id.lowercased(), added])
        #expect(roundTrip.first { $0.id == added }?.fraction == 0.9)
    }

    @Test func unknownChaptersFailWithoutWriting() async throws {
        let lab = try await fixture()
        defer { UserDefaults().removePersistentDomain(forName: lab.suite) }
        await lab.store.upsertBookmark(Bookmark(bookId: lab.book.stableId, position: 0.5, title: "Lost",
                                                locator: locator("chapter-9.xhtml", 0.5, 0.5), mediaType: .ebook),
                                       bookStableId: lab.book.stableId)
        #expect(throws: StoryReaderTransferError.unknownChapter("Lost")) {
            try lab.storage.marks(bookID: lab.book.id, paths: paths)
        }
        let good = StoryMark(id: UUID().uuidString.lowercased(), kind: "highlight", chapter: "1001", fraction: 0, percent: 0,
                             quote: "x", before: "", after: "", note: "", title: "", color: "", modified: 0)
        var bad = good
        bad.id = UUID().uuidString.lowercased()
        bad.chapter = "9999"
        #expect(throws: StoryReaderTransferError.unknownChapter("9999")) {
            try lab.storage.apply([good, bad], bookID: lab.book.id, paths: paths)
        }
        var malformed = good
        malformed.id = "not-a-uuid"
        #expect(throws: StoryReaderTransferError.invalidMark("not-a-uuid")) {
            try lab.storage.apply([malformed], bookID: lab.book.id, paths: paths)
        }
        #expect(await lab.store.annotations(forBookStableId: lab.book.stableId).isEmpty)
        #expect(lab.storage.artifacts.loadAnnotations(bookId: lab.book.stableId).isEmpty)
    }

    @Test func pronunciationRulesRoundTripPerBookAndGlobally() async throws {
        let lab = try await fixture()
        defer { UserDefaults().removePersistentDomain(forName: lab.suite) }
        let dictionary = ReaderPronunciations(bookID: lab.book.stableId, defaults: lab.storage.defaults)
        let existing = ReaderPronunciations.Rule(spelling: "Hermione", replacement: "her my oh nee")
        dictionary.save(existing, forBook: true)

        let id = existing.id.uuidString.lowercased()
        let added = UUID().uuidString.lowercased()
        try lab.storage.saveRules([
            StoryRule(id: id, from: "Hermione", to: "her-MY-oh-nee", matchCase: false, enabled: false),
            StoryRule(id: added, from: "Tolkien", to: "TOLL-keen", matchCase: true, enabled: true),
        ], bookID: lab.book.id)
        try lab.storage.saveRules([StoryRule(id: added, from: "Eowyn", to: "AY-oh-win", matchCase: false, enabled: true)], bookID: nil)

        let rules = try lab.storage.rules(bookID: lab.book.id)
        #expect(rules.map(\.id) == [id, added])
        #expect(rules[0].to == "her-MY-oh-nee" && !rules[0].enabled && rules[1].enabled)
        #expect(try lab.storage.rules(bookID: nil).map(\.from) == ["Eowyn"])
        let reloaded = ReaderPronunciations(bookID: lab.book.stableId, defaults: lab.storage.defaults)
        #expect(reloaded.disabled.contains(existing.id))
        #expect(reloaded.shared.map(\.spelling) == ["Eowyn"])
        #expect(throws: StoryReaderTransferError.invalidRule("")) {
            try lab.storage.saveRules([StoryRule(id: added, from: "", to: "x", matchCase: false, enabled: true)], bookID: nil)
        }
    }
}
#endif
