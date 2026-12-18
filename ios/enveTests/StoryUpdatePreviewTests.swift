import Foundation
import Testing

@testable import enve

@MainActor
struct StoryUpdatePreviewTests {
    @Test func previewUsesFirstUnreadChapterInSpineOrder() {
        var follow = makeFollow(titles: ["One", "Two", "Three"])
        follow.addUnread(["OEBPS/c3.xhtml", "OEBPS/c2.xhtml"])

        let preview = StoryUpdatePreview(follow)
        #expect(preview?.newChapterCount == 2)
        #expect(preview?.nextTitle == "Two")
        #expect(preview?.countLabel == "2 new chapters")
    }

    @Test func noPreviewWithoutUnreadLocalChapters() {
        var follow = makeFollow(titles: ["One"])
        #expect(StoryUpdatePreview(follow) == nil)

        follow.pending = [WebStoryFollowItem(sourceID: "p", title: "Post", url: URL(string: "https://example.org/p")!)]
        #expect(StoryUpdatePreview(follow) == nil)
    }

    @Test func blankChapterTitleKeepsCountOnly() {
        var follow = makeFollow(titles: ["One", "  "])
        follow.addUnread(["OEBPS/c2.xhtml"])

        let preview = StoryUpdatePreview(follow)
        #expect(preview?.countLabel == "1 new chapter")
        #expect(preview?.nextTitle == nil)
    }

    private func makeFollow(titles: [String]) -> WebStoryFollow {
        let chapters = titles.enumerated().map { index, title in
            WebStoryEPUBChapter(sourceID: "s\(index + 1)", title: title, url: nil, path: "c\(index + 1).xhtml", sha256: "")
        }
        let manifest = WebStoryEPUBManifest(identifier: "id", language: "en", chapters: chapters, hasCover: false)
        return WebStoryFollow(
            id: UUID(), source: .feed(URL(string: "https://example.org/feed.xml")!), title: "Harbor", siteName: "example.org",
            book: WebStoryFollowBook(bookID: "book", relativePath: "book.epub", revisionSHA256: "", manifest: manifest),
            nextCheckAt: .distantFuture
        )
    }
}
