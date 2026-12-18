import Foundation
import Testing

@testable import enve

@MainActor
struct ReaderNotebookTests {
    private func isolatedDefaults() -> UserDefaults {
        let suite = "ReaderNotebookTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defaults.removePersistentDomain(forName: suite)
        return defaults
    }

    private func annotation(_ id: String, at position: Double, color: String = "#FFF59D", chapter: String? = nil, locator: String? = "{}") -> ReaderAnnotation {
        ReaderAnnotation(id: id, bookId: "book", locator: locator, position: position, text: "Passage \(id)", colorHex: color, chapterTitle: chapter)
    }

    @Test func inkMeaningsResolveCaseInsensitivelyAndKeepPlainColors() {
        #expect(ReaderInkMeaning(hex: "#f8bbd0") == .question)
        #expect(ReaderInkMeaning(hex: "#A5D6A7") == .character)
        #expect(ReaderInkMeaning(hex: "#facc15") == nil)
        #expect(ReaderInkMeaning.label(forHex: "#facc15") == "Custom color")
        #expect(Set(ReaderInkMeaning.allCases.map(\.shapeSymbol)).count == ReaderInkMeaning.allCases.count)
    }

    @Test func entriesMergeInReadingOrderAndSkipAudioBookmarks() {
        let words = [VocabEntry(id: "w", bookStableId: "book", word: "quay", sentence: "At the quay.", position: 0.5)]
        let bookmarks = [
            Bookmark(id: "b", bookId: "book", position: 0.2, title: "Start", mediaType: .ebook),
            Bookmark(id: "audio", bookId: "book", position: 300, title: "Audio", mediaType: .audiobook),
        ]
        let entries = ReaderNotebook.entries(
            bookmarks: bookmarks,
            annotations: [annotation("late", at: 0.9), annotation("early", at: 0.1)],
            words: words
        )
        #expect(entries.map(\.id) == ["annotation-early", "bookmark-b", "word-w", "annotation-late"])
    }

    @Test func entriesPastTheReadingPositionAreAhead() {
        let reading = ReaderNotebookReadingPosition(progress: 0.4, chapterTitle: "Two", chapterOrder: ["One", "Two", "Three"])
        #expect(ReaderNotebook.isAhead(ReaderNotebookEntry(content: .annotation(annotation("a", at: 0.6))), of: reading))
        #expect(!ReaderNotebook.isAhead(ReaderNotebookEntry(content: .annotation(annotation("b", at: 0.4))), of: reading))

        let unresolvedLater = annotation("c", at: 0, chapter: "Three", locator: nil)
        let unresolvedEarlier = annotation("d", at: 0, chapter: "One", locator: nil)
        #expect(ReaderNotebook.isAhead(ReaderNotebookEntry(content: .annotation(unresolvedLater)), of: reading))
        #expect(!ReaderNotebook.isAhead(ReaderNotebookEntry(content: .annotation(unresolvedEarlier)), of: reading))

        let unknown = ReaderNotebookReadingPosition(progress: nil, chapterTitle: nil, chapterOrder: [])
        #expect(!ReaderNotebook.isAhead(ReaderNotebookEntry(content: .annotation(annotation("e", at: 0.9))), of: unknown))
    }

    @Test func studyPacketGroupsByChapterWithReturnLinksAndTrails() throws {
        let first = annotation("a", at: 0.1, color: "#F8BBD0", chapter: "One")
        let second = annotation("b", at: 0.2, chapter: "Two")
        let link = ReaderNotebookTrails.Link(
            id: UUID(),
            first: .init(bookStableID: "book", annotationID: "a"),
            second: .init(bookStableID: "other", annotationID: "x", bookTitle: "Other Book", excerpt: "Echo"),
            created: Date()
        )
        let packet = ReaderNotebook.studyPacket(
            bookTitle: "Title",
            author: "Author",
            bookStableID: "book",
            entries: ReaderNotebook.entries(bookmarks: [], annotations: [second, first], words: []),
            trails: [link],
            location: { "p. \(Int($0 * 100))" }
        )
        let one = try #require(packet.range(of: "## One"))
        let two = try #require(packet.range(of: "## Two"))
        #expect(one.lowerBound < two.lowerBound)
        #expect(packet.contains("**Question** · [p. 10](enve-book://reader?bookID=book"))
        #expect(packet.contains("Linked to “Echo” in *Other Book*"))
        #expect(packet.contains("enve-book://reader?bookID=other"))
    }

    @Test func trailsArePerDefaultsAndRejectDuplicates() {
        let defaults = isolatedDefaults()
        let trails = ReaderNotebookTrails(defaults: defaults)
        let a = ReaderNotebookTrails.Passage(bookStableID: "book", annotationID: "a")
        let b = ReaderNotebookTrails.Passage(bookStableID: "other", annotationID: "b")

        #expect(!trails.link(a, to: a))
        #expect(trails.link(a, to: b))
        #expect(!trails.link(b, to: a))
        #expect(trails.links(for: b).first?.other(than: b)?.matches(a) == true)
        #expect(ReaderNotebookTrails(defaults: isolatedDefaults()).links.isEmpty)

        trails.pin(a)
        #expect(ReaderNotebookTrails(defaults: defaults).pinned?.matches(a) == true)
        trails.clearPin()
        #expect(trails.pinned == nil)

        trails.remove(trails.links[0])
        #expect(trails.links.isEmpty)
    }
}
