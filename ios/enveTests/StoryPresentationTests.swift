#if os(iOS)
import Foundation
import Testing
@testable import enve

struct StoryPresentationTests {
    let single = ##"{"id":"book","kind":"story","title":"Fox","text":"🦊FarWest","position":7,"bookmarks":[{"index":6,"note":"There"}],"chapters":[{"title":"Far","start":0},{"title":"West","start":5}],"annotations":[null,{"start":1,"end":3,"style":"underline"},{"start":2,"end":7,"style":"bold"},{"start":5,"end":9,"href":"https://example.org/book"},{"start":9,"end":9,"href":"https://example.org/map","image":true,"alt":"Map & atlas"},{"start":0,"end":4,"href":"javascript:alert(1)"}]}"##

    @Test func importSingleAndLibrary() throws {
        let raw = Data(#"{"format":"still-reader-backup","version":1,"library":[\#(single)]}"#.utf8)
        for data in [raw, Data(single.utf8)] {
            let draft = try StillReaderStory.draft(from: data)
            #expect(draft.format == .html)
            #expect(draft.chapters.count == 2)
            #expect(draft.chapters[0].body.contains("bold"))
            #expect(draft.chapters[1].body.contains("Map &amp; atlas"))
            #expect(!draft.chapters[0].body.contains("javascript"))
            #expect(!draft.chapters[0].body.contains("underline"))
        }
        let library = try StoryArchiveCodec.decode(raw)
        let book = try #require(library.books.first)
        #expect(book.marks.first(where: { $0.note == "There" })?.chapter == "c2")
        #expect(book.chapters[1].annotations?.first?.end == 4)
        #expect(book.chapters[1].annotations?.count == 3)
        #expect(try StoryArchiveCodec.decode(StoryArchiveCodec.encode(library)) == library)
        var plain = library
        plain.books[0].chapters[1].annotations = nil
        plain.books[0].modified += 1
        #expect(try StoryLibraryMerge.merge(plain, library).books[0].chapters == book.chapters)
    }

    @Test func markupPreservesPositionAndImageAnchors() throws {
        let draft = try StillReaderStory.draft(from: Data(single.utf8))
        let html = "<html><body><h1>West</h1>\(draft.chapters[1].body)</body></html>"
        #expect(!html.contains(">Map &amp; atlas<"))
        #expect(WebStoryLinks.chapter(Data(html.utf8)).last?.label == "Map & atlas")
        let content = StoryChapterText.content(Data(html.utf8))
        #expect(content.text == "West")
        let image = try #require(content.annotations?.first(where: { $0.image == true }))
        #expect(image.alt == "Map & atlas")
        #expect(image.start == 4 && image.end == 4)
        #expect(content.annotations?.first(where: { $0.style == "bold" })?.end == 2)
        #expect(content.annotations?.contains(where: { $0.href == "https://example.org/book" }) == true)
    }

    @Test func movedTextAndUntrustedRanges() {
        let span = StoryVisualRange(start: 6, end: 10, style: "bold")
        let relocated = StoryVisualRange.relocated([span], from: "Next\n\nWest", to: "West")
        #expect(relocated == [.init(start: 0, end: 4, style: "bold")])
        let ranges = Array(repeating: span, count: 50) + [
            .init(start: 0, end: Int.max, style: "italic"),
            .init(start: 0, end: 0, href: "https://u:p@example.com/map", image: true),
        ]
        #expect(StoryVisualRange.chapters(ranges, text: "Next\n\nWest", starts: [0])[0].count == 16)
    }
}
#endif
