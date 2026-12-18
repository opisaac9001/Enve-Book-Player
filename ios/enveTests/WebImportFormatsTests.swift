import Foundation
import Testing
@preconcurrency import WebKit

@testable import enve

@MainActor
@Suite(.serialized)
struct WebImportFormatsTests {
    @Test func plainTextChaptersAreDetectedWithoutWordFalsePositives() throws {
        let text = """
        The Long Road
        by Fixture Author

        Prologue

        It began with a map.

        Chapter 1: The Gate

        Part civil war began that winter.

        Book did well in the market.

        Chapter Two

        The river turned.

        Part IV

        A new age.
        """
        let draft = try TextBookDraft(text: text, format: .plain, suggestedTitle: "The Long Road")
        #expect(draft.chapters.map(\.title) == ["Opening", "Prologue", "Chapter 1: The Gate", "Chapter Two", "Part IV"])
        #expect(draft.chapters[0].isIncluded == false)
        #expect(draft.chapters[2].body.contains("Part civil war began that winter."))
        #expect(draft.chapters[2].body.contains("Book did well in the market."))
    }

    @Test func singleHeadingTextStaysOneChapter() throws {
        let draft = try TextBookDraft(text: "Chapter 1\n\nOnly one heading here.", format: .plain, suggestedTitle: "Notes")
        #expect(draft.chapters.count == 1)
        #expect(draft.chapters[0].title == "Notes")
    }

    @Test func markdownUsesTheTitleHeadingAndIgnoresFencedCode() throws {
        let text = """
        # The Atlas

        ## First Light

        Text with **bold**, *emphasis*, `code`, and [a link](https://example.com/a?b=1&c=2).

        ```
        # not a heading
        <script>alert(1)</script>
        ```

        ## Second Light

        > Quoted line
        - item one
        - item two

        [bad](javascript:alert(1)) <b>raw</b>
        """
        let draft = try TextBookDraft(text: text, format: .markdown, suggestedTitle: "Untitled")
        #expect(draft.title == "The Atlas")
        #expect(draft.chapters.map(\.title) == ["First Light", "Second Light"])
        let first = draft.xhtml(for: draft.chapters[0])
        #expect(first.contains("<strong>bold</strong>"))
        #expect(first.contains("<em>emphasis</em>"))
        #expect(first.contains("<code>code</code>"))
        #expect(first.contains("<a href=\"https://example.com/a?b=1&amp;c=2\">a link</a>"))
        #expect(first.contains("&lt;script&gt;"))
        let second = draft.xhtml(for: draft.chapters[1])
        #expect(second.contains("<blockquote>"))
        #expect(second.contains("<ul><li>item one</li><li>item two</li></ul>"))
        #expect(!second.contains("href=\"javascript"))
        #expect(second.contains("&lt;b&gt;raw&lt;/b&gt;"))
        for chapter in draft.chapters {
            #expect(wellFormed(draft.xhtml(for: chapter)))
        }
    }

    @Test func mergingKeepsTheMergedHeadingAsText() throws {
        var draft = try TextBookDraft(text: "Chapter 1\n\nAlpha.\n\nChapter 2\n\nBeta.", format: .plain, suggestedTitle: "Book")
        draft.mergeWithPrevious(draft.chapters[1].id)
        #expect(draft.chapters.count == 1)
        #expect(draft.chapters[0].body.contains("Chapter 2"))
        #expect(draft.chapters[0].body.contains("Beta."))
    }

    @Test func htmlSplitsAtTheDominantHeadingAndStaysWellFormed() throws {
        let xhtml = """
        <div xmlns="http://www.w3.org/1999/xhtml"><p>Short intro.</p><h2>One</h2><div class="part"><p>Alpha &amp; omega.</p><h2>Two <em>Again</em></h2><p>Beta<br/>line.</p></div></div>
        """
        let draft = try TextBookDraft(sanitizedXHTML: xhtml, suggestedTitle: "Doc")
        #expect(draft.chapters.map(\.title) == ["Opening", "One", "Two Again"])
        #expect(draft.chapters[0].isIncluded == false)
        for chapter in draft.chapters {
            #expect(wellFormed(chapter.body), "Malformed: \(chapter.body)")
        }
        #expect(draft.chapters[1].body.contains("Alpha &amp; omega."))
        #expect(draft.chapters[2].body.contains("<br/>"))
    }

    @Test func decodingFallsBackFromUTF8() throws {
        #expect(try TextBookDraft.decode(Data([0xEF, 0xBB, 0xBF]) + Data("Café".utf8)) == "Café")
        #expect(try TextBookDraft.decode(Data([0x43, 0x61, 0x66, 0xE9])) == "Café")
    }

    @Test func editedDraftBecomesAValidEPUB() async throws {
        var draft = try TextBookDraft(text: "Chapter 1\n\nAlpha \u{0001}line.\n\nChapter 2\n\nBeta & <gamma>.", format: .plain, suggestedTitle: "Book")
        draft.title = "Edited Title"
        draft.chapters[1].title = "Renamed"
        let staging = try await TextBookEPUB.stage(draft)
        defer { staging.remove() }
        let manifest = try #require(staging.manifest)
        #expect(manifest.chapters.map(\.title) == ["Chapter 1", "Renamed"])
        try await WebStoryRevisionValidator.validate(staging.url, manifest: manifest)
        #expect(staging.url.lastPathComponent == "Edited Title.epub")
    }

    @Test func rssItemsKeepIdentityAndDropUnsafeLinks() throws {
        let rss = """
        <?xml version="1.0"?>
        <rss version="2.0" xmlns:content="http://purl.org/rss/1.0/modules/content/"><channel><title>Fixture Feed</title><link>https://example.com/</link>
        <item><title>First &amp; best</title><link>/posts/1</link><guid isPermaLink="false">post-1</guid><pubDate>Tue, 10 Dec 2026 10:00:00 +0000</pubDate><content:encoded><![CDATA[<p>Hello <b>world</b></p>]]></content:encoded></item>
        <item><title>Duplicate</title><link>https://example.com/posts/1-copy</link><guid>post-1</guid></item>
        <item><title>Unsafe</title><link>javascript:alert(1)</link><guid>post-2</guid></item>
        <item><title>No guid</title><link>https://example.com/posts/3</link></item>
        </channel></rss>
        """
        let feed = try WebFeedParser.parse(Data(rss.utf8), feedURL: URL(string: "https://example.com/feed.xml")!)
        #expect(feed.title == "Fixture Feed")
        #expect(feed.items.map(\.sourceID) == ["post-1", "https://example.com/posts/3"])
        #expect(feed.items[0].url.absoluteString == "https://example.com/posts/1")
        #expect(feed.items[0].title == "First & best")
        #expect(feed.items[0].contentHTML == "<p>Hello <b>world</b></p>")
        #expect(feed.items[0].publishedAt != nil)
    }

    @Test func atomEntriesUseTheAlternateLink() throws {
        let atom = """
        <?xml version="1.0" encoding="utf-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom"><title>Atom Fixture</title><link rel="self" href="https://example.org/atom"/><link href="https://example.org/"/>
        <entry><title>Entry</title><id>tag:example.org,2026:1</id><link rel="replies" href="https://example.org/1#comments"/><link rel="alternate" href="https://example.org/1"/><updated>2026-12-10T10:00:00Z</updated><content type="html">&lt;p&gt;Body&lt;/p&gt;</content></entry>
        </feed>
        """
        let feed = try WebFeedParser.parse(Data(atom.utf8), feedURL: URL(string: "https://example.org/atom")!)
        #expect(feed.title == "Atom Fixture")
        #expect(feed.siteURL?.absoluteString == "https://example.org/")
        #expect(feed.items.first?.sourceID == "tag:example.org,2026:1")
        #expect(feed.items.first?.url.absoluteString == "https://example.org/1")
        #expect(feed.items.first?.contentHTML == "<p>Body</p>")
    }

    @Test func htmlIsNotAFeed() {
        #expect(throws: WebFeedError.self) {
            try WebFeedParser.parse(Data("<html><body><p>Hi</p></body></html>".utf8), feedURL: URL(string: "https://example.com")!)
        }
    }

    @Test func forumThreadsAreLimitedToSupportedReaderRoutes() throws {
        let thread = try #require(WebForumThread(url: URL(string: "https://forums.spacebattles.com/threads/test-story.123/threadmarks?threadmark_category=13")!))
        #expect(thread.threadID == "123")
        #expect(thread.category == 13)
        #expect(thread.readerURL(page: 2).absoluteString == "https://forums.spacebattles.com/threads/test-story.123/reader/page-2?threadmark_category=13")
        #expect(thread.readerPage(of: thread.readerURL(page: 2)) == 2)
        #expect(thread.readerPage(of: URL(string: "https://forums.spacebattles.com/threads/other.999/reader/page-2?threadmark_category=13")!) == nil)
        #expect(thread.readerPage(of: URL(string: "https://forums.spacebattles.com/threads/test-story.123/reader/page-2")!) == nil)
        for rejected in [
            "http://forums.spacebattles.com/threads/test-story.123/",
            "https://forums.example.com/threads/test-story.123/",
            "https://user:pw@forums.sufficientvelocity.com/threads/test-story.123/",
            "https://forums.sufficientvelocity.com/members/someone.1/",
        ] {
            #expect(WebForumThread(url: URL(string: rejected)!) == nil, "Accepted \(rejected)")
        }
    }

    @Test func readerPageExtractionKeepsSpoilersAndDropsHiddenAndNestedPosts() async throws {
        let base = URL(string: "https://forums.spacebattles.com/threads/test-story.123/reader/")!
        let page = try await readerPage("""
        <html lang="en"><head><title>Test Story | SpaceBattles</title></head><body>
        <h1 class="p-title-value">Test Story</h1>
        <div class="p-description"><a class="username">Fixture Author</a></div>
        <div class="threadmarkListingHeader">Threadmarks (3 threadmarks)</div>
        <nav class="pageNav"><ul class="pageNav-main"><li class="pageNav-page pageNav-page--current"><a href="/threads/test-story.123/reader/">1</a></li><li class="pageNav-page"><a href="/threads/test-story.123/reader/page-2">2</a></li></ul>
        <a class="pageNav-jump pageNav-jump--next" href="/threads/test-story.123/reader/page-2">Next</a></nav>
        <article class="message message--post" data-content="post-1001"><span class="threadmarkLabel">Chapter 1</span>
          <div class="message-body"><div class="bbWrapper">The first threadmark has enough visible prose to be imported as a chapter.
            <div class="bbCodeSpoiler"><button class="bbCodeSpoiler-button">Spoiler: Map</button><div class="bbCodeSpoiler-content" style="display:none">SPOILER TEXT stays readable.</div></div>
            <span style="display:none">HIDDEN TRAP</span>
            <article class="message message--post" data-content="post-9999"><div class="message-body"><div class="bbWrapper">NESTED POST</div></div></article>
          </div></div></article>
        <article class="message message--post" data-content="post-1002"><span class="threadmarkLabel">Chapter 2</span>
          <div class="message-body"><div class="bbWrapper">The second threadmark also carries enough visible prose for import.</div></div></article>
        </body></html>
        """, at: base)

        #expect(page.page == 1)
        #expect(page.pageCount == 2)
        #expect(page.threadmarkCount == 3)
        #expect(page.posts.map(\.id) == ["1001", "1002"])
        #expect(page.posts.map(\.title) == ["Chapter 1", "Chapter 2"])
        #expect(page.posts[0].html.contains("SPOILER TEXT stays readable."))
        #expect(!page.posts[0].html.contains("HIDDEN TRAP"))
        #expect(!page.posts[0].html.contains("Spoiler: Map"))
        #expect(wellFormed(page.posts[0].html))

        var walk = WebForumThreadmarkWalk(thread: try #require(WebForumThread(url: base)))
        #expect(try walk.accept(page, requested: 1) == 2)
        let last = WebForumReaderPage(
            url: URL(string: "https://forums.spacebattles.com/threads/test-story.123/reader/page-2")!, threadTitle: "Test Story",
            author: nil, language: "en", page: 2, pageCount: 2, threadmarkCount: 3, nextURL: nil,
            posts: [WebForumPost(id: "1003", title: "Chapter 3", html: "<div/>", wordCount: 1)]
        )
        #expect(try walk.accept(last, requested: 2) == nil)
        #expect(walk.chapters().map(\.url.absoluteString) == (1001...1003).map { "https://forums.spacebattles.com/posts/\($0)/" })
    }

    @Test func threadmarkWalksRejectShiftsGapsAndRedirects() throws {
        let thread = try #require(WebForumThread(url: URL(string: "https://forums.sufficientvelocity.com/threads/story.77/")!))
        func page(_ number: Int, of count: Int, posts: [String], threadmarks: Int? = nil, url: URL? = nil, next: Bool? = nil) -> WebForumReaderPage {
            WebForumReaderPage(
                url: url ?? thread.readerURL(page: number), threadTitle: "Story", author: nil, language: "en", page: number,
                pageCount: count, threadmarkCount: threadmarks,
                nextURL: (next ?? (number < count)) ? thread.readerURL(page: number + 1) : nil,
                posts: posts.map { WebForumPost(id: $0, title: "T\($0)", html: "", wordCount: 0) }
            )
        }
        var redirected = WebForumThreadmarkWalk(thread: thread)
        #expect(throws: WebForumThreadmarkError.unexpectedPage) {
            try redirected.accept(page(1, of: 2, posts: ["1", "2"], url: URL(string: "https://forums.sufficientvelocity.com/threads/other.78/reader/")!), requested: 1)
        }
        var shifting = WebForumThreadmarkWalk(thread: thread)
        _ = try shifting.accept(page(1, of: 2, posts: ["1", "2"]), requested: 1)
        #expect(throws: WebForumThreadmarkError.inconsistentPagination) {
            try shifting.accept(page(2, of: 3, posts: ["3", "4"]), requested: 2)
        }
        var repeating = WebForumThreadmarkWalk(thread: thread)
        _ = try repeating.accept(page(1, of: 2, posts: ["1", "2"]), requested: 1)
        #expect(throws: WebForumThreadmarkError.duplicatePost) {
            try repeating.accept(page(2, of: 2, posts: ["2"]), requested: 2)
        }
        var short = WebForumThreadmarkWalk(thread: thread)
        _ = try short.accept(page(1, of: 2, posts: ["1", "2"], threadmarks: 5), requested: 1)
        #expect(throws: WebForumThreadmarkError.incompleteThreadmarks) {
            try short.accept(page(2, of: 2, posts: ["3"], threadmarks: 5), requested: 2)
        }
        var update = WebForumThreadmarkWalk(thread: thread, startPage: 3, pageSize: 10)
        #expect(update.skippedCount == 20)
        #expect(try update.accept(page(3, of: 3, posts: ["21", "22"], threadmarks: 22), requested: 3) == nil)
        #expect(WebForumThreadmarkWalk.firstUpdatePage(savedCount: 21, pageSize: 10) == 3)
        #expect(WebForumThreadmarkWalk.firstUpdatePage(savedCount: 20, pageSize: 10) == 2)
    }

    @Test func renderedMarkupNeverRunsItsOwnScripts() async throws {
        let loader = WebStoryPageLoader()
        let page = try await loader.render(html: """
        <article><p>This paragraph has enough text to count as readable prose for the importer.</p>
        <script>document.body.innerHTML = '<article><p>HACKED HACKED HACKED HACKED HACKED HACKED HACKED</p></article>';</script></article>
        """, baseURL: URL(string: "https://example.com/post/1"))
        #expect(page.html.contains("enough text to count"))
        #expect(!page.html.contains("HACKED"))
    }

    private func wellFormed(_ body: String) -> Bool {
        XMLParser(data: Data("<div xmlns=\"http://www.w3.org/1999/xhtml\">\(body)</div>".utf8)).parse()
    }

    private func readerPage(_ html: String, at url: URL) async throws -> WebForumReaderPage {
        let loader = WebStoryPageLoader()
        let navigation = FixtureNavigation()
        loader.webView.navigationDelegate = navigation
        try await navigation.load(html, baseURL: url, webView: loader.webView)
        loader.webView.navigationDelegate = loader
        return try JSONDecoder().decode(WebForumReaderPage.self, from: try await loader.evaluate(WebForumThreadmarkWalk.script))
    }
}

@MainActor
private final class FixtureNavigation: NSObject, WKNavigationDelegate {
    private var continuation: CheckedContinuation<Void, any Error>?

    func load(_ html: String, baseURL: URL, webView: WKWebView) async throws {
        try await withCheckedThrowingContinuation { continuation in
            self.continuation = continuation
            webView.loadHTMLString(html, baseURL: baseURL)
        }
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        continuation?.resume()
        continuation = nil
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: any Error) {
        continuation?.resume(throwing: error)
        continuation = nil
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: any Error) {
        self.webView(webView, didFail: navigation, withError: error)
    }
}
