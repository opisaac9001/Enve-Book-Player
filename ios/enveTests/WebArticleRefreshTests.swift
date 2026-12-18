#if os(iOS)
import Foundation
import Testing
@testable import enve

@Suite
struct WebArticleRefreshTests {
    private let url = URL(string: "https://example.com/posts/lantern")!
    private let mark = StoryMark(
        id: "b297bcab-2d71-4317-9375-1dd3f8973510", kind: "note", chapter: "c1", fraction: 0.5, percent: 0.5,
        quote: "willow bridge", before: "the ", after: ".", note: "Keep", title: "Lantern", color: "", modified: 1
    )

    private func story(_ text: String = "First paragraph.\n\nSecond paragraph.") -> PortableStory {
        PortableStory(
            id: "book:7f6b0f0e-8c64-4d0c-9c43-2f4c1f2b5a10", title: "Lantern", author: "",
            chapters: [StorySection(id: "c1", title: "Lantern", text: text, url: url.absoluteString, local: true)],
            follow: nil, marks: [mark], rules: [], modified: 10, cover: nil, source: url.absoluteString
        )
    }

    @Test func ordinaryArticleIsEligibleButFollowedAndOffSiteSourcesAreNot() {
        #expect(WebArticleRefresh.sourceURL(story()) == url)
        var followed = story()
        followed.follow = StorySubscription(kind: "feed", url: url.absoluteString, feed: nil, automatic: false, filter: "", unread: [])
        #expect(WebArticleRefresh.sourceURL(followed) == nil)
        var moved = story()
        moved.source = "https://elsewhere.example/posts/lantern"
        #expect(WebArticleRefresh.sourceURL(moved) == nil)
        var local = story()
        local.source = nil
        #expect(WebArticleRefresh.sourceURL(local) == nil)
    }

    @Test func unchangedPageOffersNothing() {
        let fetched = WebArticleRefresh.text(articleHTML: "<p>First   paragraph.</p><p>Second paragraph.</p>")
        #expect(WebArticleRefresh.plan(story(), fetched: fetched, url: url) == .unchanged)
    }

    @Test func shortenedAndRewrittenPagesAreBlocked() {
        #expect(WebArticleRefresh.plan(story(), fetched: "First paragraph.", url: url) == .shortened)
        #expect(WebArticleRefresh.plan(story(), fetched: "First paragraph.\n\nSecond paragraph, revised.\n\nThird.", url: url) == .rewritten)
        #expect(WebArticleRefresh.plan(story(), fetched: "First paragraph.\n\nSecond paragraph. Third.", url: url) == .rewritten)
        #expect(WebArticleRefresh.plan(story(), fetched: "", url: url) == .rewritten)
    }

    @Test func appendAddsOnlyNewParagraphsWithStableIDAndKeepsMarks() throws {
        let original = story()
        let fetched = "First paragraph.\n\nSecond paragraph.\n\nThird paragraph.\n\nFourth paragraph."
        guard case .append(let section) = WebArticleRefresh.plan(original, fetched: fetched, url: url) else {
            Issue.record("Expected an append"); return
        }
        #expect(section.text == "Third paragraph.\n\nFourth paragraph.")
        #expect(section.local && section.id.hasPrefix("local-"))
        #expect(UUID(uuidString: String(section.id.dropFirst(6))) != nil)
        #expect(WebArticleRefresh.plan(original, fetched: fetched, url: url) == .append(section))

        let updated = WebArticleRefresh.appending(section, to: original, now: 5)
        #expect(updated.chapters.prefix(1) == original.chapters.prefix(1))
        #expect(updated.marks == original.marks && updated.id == original.id && updated.source == original.source)
        #expect(updated.modified == 11)
        try StoryBookTransferIDs.validate(updated)
        #expect(WebArticleRefresh.plan(updated, fetched: fetched, url: url) == .unchanged)
    }

    @Test func repeatRefreshJoinsEarlierAdditions() {
        let first = "First paragraph.\n\nSecond paragraph.\n\nThird paragraph."
        guard case .append(let one) = WebArticleRefresh.plan(story(), fetched: first, url: url) else {
            Issue.record("Expected first append"); return
        }
        let once = WebArticleRefresh.appending(one, to: story(), now: 0)
        guard case .append(let two) = WebArticleRefresh.plan(once, fetched: first + "\n\nFourth paragraph.", url: url) else {
            Issue.record("Expected second append"); return
        }
        #expect(two.text == "Fourth paragraph.")
        #expect(two.id != one.id)
        #expect(WebArticleRefresh.plan(once, fetched: "First paragraph.\n\nSecond paragraph.", url: url) == .shortened)
    }
}
#endif
