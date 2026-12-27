import Foundation
import Testing

@testable import enve

@MainActor
@Suite(.serialized)
struct AO3SourceTests {
    private let base = "https://archiveofourown.org/works/321"

    @Test func routesOnlyRecognizedWorkAndChapterLinks() throws {
        let route = try #require(AO3Source(url: URL(string: "https://ao3.org/works/321/chapters/42?ref=ignored#workskin")!))
        #expect(route.workID == "321")
        #expect(route.chapterID == "42")
        #expect(route.workURL.absoluteString == base + "?view_full_work=true")
        #expect(route.indexURL.absoluteString == base + "/navigate")
        #expect(AO3Source(url: URL(string: base + "/comments")!) == nil)
        #expect(AO3Source(url: URL(string: "https://archiveofourown.org.example/works/321")!) == nil)
        #expect(route.chapterURL(URL(string: "https://archiveofourown.org/works/9/chapters/42")!) == nil)
        #expect(route.chapterURL(URL(string: "https://other.example/works/321/chapters/42")!) == nil)
    }

    @Test func fullWorkPreservesLinkedChapterAndOnlyNarrativeMarkup() async throws {
        let source = try #require(AO3Source(url: URL(string: base + "/chapters/42")!))
        let data = try await extract(work(section(1, 28) + section(2, 42)), at: source.workURL)
        let content = try source.content(data)
        #expect(content.preview.currentChapterIndex == 1)
        #expect(!content.preview.isStoryIndex)
        #expect(content.preview.author == "Sam")
        #expect(content.preview.followSource == .ao3(workURL: source.workURL))
        #expect(content.preview.chapters.map(\.id) == [base + "/chapters/28", base + "/chapters/42"])
        let text = try #require(content.pages[base + "/chapters/42"]?.html)
        #expect(text.contains("<em>Morning</em>"))
        #expect(!text.contains("Notes"))
        #expect(!text.contains("Heading"))
    }

    @Test func indexAndSingleChapterMustAgree() async throws {
        let source = try #require(AO3Source(url: URL(string: base)!))
        let list = """
        <ol class="index chapter">
          <li><a href="/works/321/chapters/28">1. Part 1</a></li>
          <li><a href="/works/321/chapters/42">2. Part 2</a></li>
        </ol>
        """
        let index = try source.index(await extract(list, at: source.indexURL))
        let page = try await extract(work(section(2, 42)), at: index[1].url)
        let single = try source.content(page, index: index, single: 1)
        #expect(single.preview.chapters.map(\.id) == [index[1].id])
        let mismatch = try await extract(work(section(2, 77)), at: index[1].url)
        #expect(throws: AO3Source.Failure.self) { try source.content(mismatch, index: index, single: 1) }
        let duplicate = try await extract(list.replacingOccurrences(of: "/42", with: "/28"), at: source.indexURL)
        #expect(throws: AO3Source.Failure.self) { try source.index(duplicate) }
    }

    @Test func oneShotAndAccessBoundary() async throws {
        let source = try #require(AO3Source(url: URL(string: base)!))
        let html = work("<div class='userstuff'><p>A brief poem.</p></div>", count: 1)
        let data = try await extract(html, at: source.workURL)
        let content = try source.content(data)
        #expect(content.preview.chapters.first?.id == source.workURL.absoluteString)
        let gate = try await extract("<div id='main'><div class='caution'>Confirm age</div></div>" + html, at: source.workURL)
        #expect(throws: AO3Source.Failure.self) { try source.content(gate) }
        let truncated = try await extract(work(section(1, 28)), at: source.workURL)
        #expect(throws: AO3Source.Failure.self) { try source.content(truncated) }
    }

    private func extract(_ html: String, at url: URL) async throws -> Data {
        let loader = WebStoryPageLoader()
        let markup = html + "<article>Outside the work. This fixture also contains a readable article on the same page.</article>"
        _ = try await loader.render(html: markup, baseURL: url)
        return try await loader.evaluate(AO3Source.script)
    }

    private func work(_ body: String, count: Int = 2) -> String {
        """
        <dl><dd class="chapters">\(count)/?</dd></dl>
        <div id="workskin"><div class="preface"><h2 class="title">A Day</h2><h3 class="byline">Sam</h3></div>
        <div id="chapters">\(body)</div></div>
        """
    }

    private func section(_ number: Int, _ id: Int) -> String {
        """
        <div class="chapter" id="chapter-\(number)">
          <div class="preface"><h3 class="title"><a href="/works/321/chapters/\(id)">Chapter \(number)</a>: Part \(number)</h3>
          <blockquote class="userstuff">Notes</blockquote></div>
          <div class="userstuff"><h3 class="landmark">Heading</h3><p><em>Morning</em> has arrived.</p></div>
        </div>
        """
    }
}
