#if os(iOS)
import Foundation
import Testing

@testable import enve

@MainActor
struct StoryBookTransferTests {
    private func story(id: String, chapters: [StorySection], follow: StorySubscription? = nil) -> PortableStory {
        PortableStory(id: id, title: "Story", author: "", chapters: chapters, follow: follow, marks: [], rules: [], modified: 0, cover: nil, source: nil)
    }

    private func section(_ id: String, _ text: String = "Text") -> StorySection {
        StorySection(id: id, title: "Title \(id)", text: text, url: nil, local: true)
    }

    @Test func storyIDsFollowTheContract() throws {
        let fiction = try #require(URL(string: "https://www.royalroad.com/fiction/12345/some-story"))
        #expect(StoryBookTransferIDs.storyID(for: .royalRoad(fictionURL: fiction)) == "royalroad:12345")
        let address = try #require(URL(string: "https://forums.spacebattles.com/threads/a-story.998877/"))
        let thread = try #require(WebForumThread(url: address))
        #expect(StoryBookTransferIDs.storyID(for: .forum(thread, pageSize: nil)) == "forum:forums.spacebattles.com:998877")
        let feed = try #require(URL(string: "https://example.com/feed.xml"))
        #expect(StoryBookTransferIDs.storyID(for: .feed(feed)) == "feed:https://example.com/feed.xml")
        #expect(StoryBookTransferIDs.storyID(identifier: "urn:uuid:A1B2C3D4-0000-4000-8000-000000000001") == "book:a1b2c3d4-0000-4000-8000-000000000001")
    }

    @Test func identifiersAreStableAndKeepBookUUIDs() {
        #expect(StoryBookTransferIDs.identifier(for: "book:a1b2c3d4-0000-4000-8000-000000000001") == "urn:uuid:a1b2c3d4-0000-4000-8000-000000000001")
        let derived = StoryBookTransferIDs.identifier(for: "royalroad:12345")
        #expect(derived == StoryBookTransferIDs.identifier(for: "royalroad:12345"))
        #expect(derived != StoryBookTransferIDs.identifier(for: "royalroad:12346"))
        #expect(UUID(uuidString: String(derived.dropFirst(9))) != nil)
    }

    @Test func sectionIDsMapNativeChapters() throws {
        let rr = try #require(URL(string: "https://www.royalroad.com/fiction/12345/s"))
        let remote = WebStoryEPUBChapter(sourceID: "www.royalroad.com:/chapter/1001", title: "", url: nil, path: "Text/chapter-1.xhtml", sha256: "")
        #expect(StoryBookTransferIDs.sectionID(for: remote, index: 0, source: .royalRoad(fictionURL: rr)) == "1001")
        let localID = UUID()
        let local = WebStoryEPUBChapter(sourceID: "local:\(localID.uuidString)", title: "", url: nil, path: "Text/chapter-2.xhtml", sha256: "")
        #expect(StoryBookTransferIDs.sectionID(for: local, index: 1, source: .royalRoad(fictionURL: rr)) == "local-\(localID.uuidString.lowercased())")
        let text = WebStoryEPUBChapter(sourceID: "text:2", title: "", url: nil, path: "Text/chapter-3.xhtml", sha256: "")
        #expect(StoryBookTransferIDs.sectionID(for: text, index: 2, source: nil) == "c3")

        let section = StorySection(id: "1001", title: "", text: "", url: nil, local: false)
        #expect(StoryBookTransferIDs.nativeSourceID(for: section, index: 0, source: .royalRoad(fictionURL: rr), known: [:]) == remote.sourceID)
        let added = StorySection(id: "local-\(localID.uuidString.lowercased())", title: "", text: "", url: nil, local: true)
        #expect(StoryBookTransferIDs.nativeSourceID(for: added, index: 1, source: nil, known: [:]).hasPrefix(WebStoryEPUBChapter.localSourcePrefix))
    }

    @Test func validationRejectsMalformedStories() {
        #expect(throws: StoryBookTransferError.self) { try StoryBookTransferIDs.validate(story(id: "book:NOT-A-UUID", chapters: [section("c1")])) }
        #expect(throws: StoryBookTransferError.self) { try StoryBookTransferIDs.validate(story(id: "x", chapters: [section("c1"), section("c1")])) }
        #expect(throws: StoryBookTransferError.self) { try StoryBookTransferIDs.validate(story(id: "x", chapters: [])) }
        let unsafe = StorySubscription(kind: "royalRoad", url: "javascript:alert(1)", feed: nil, automatic: true, filter: "", unread: [])
        #expect(throws: StoryBookTransferError.self) { try StoryBookTransferIDs.validate(story(id: "royalroad:1", chapters: [section("1")], follow: unsafe)) }
        let mismatched = StorySubscription(kind: "royalRoad", url: "https://www.royalroad.com/fiction/2/s", feed: nil, automatic: true, filter: "", unread: [])
        #expect(throws: StoryBookTransferError.self) { try StoryBookTransferIDs.validate(story(id: "royalroad:1", chapters: [section("1")], follow: mismatched)) }
        let valid = StorySubscription(kind: "royalRoad", url: "https://www.royalroad.com/fiction/1/s", feed: nil, automatic: true, filter: "", unread: ["1"])
        #expect(throws: Never.self) { try StoryBookTransferIDs.validate(story(id: "royalroad:1", chapters: [section("1")], follow: valid)) }
    }

    @Test func chapterTextRoundTripsThroughGeneratedXHTML() {
        let text = "First <paragraph> & more\nsame paragraph\n\nSecond paragraph"
        let xhtml = "<?xml version=\"1.0\" encoding=\"utf-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>T</title></head><body><h1>Title</h1>\(TextBookXHTML.plain(text))<p class=\"source\"><a href=\"https://example.com\">Read on Example</a></p></body></html>"
        let extracted = StoryChapterText.text(Data(xhtml.utf8))
        #expect(extracted == text)
        #expect(StoryChapterText.normalize(text) == text)
        #expect(StoryChapterText.normalize(extracted) == extracted)
    }

    @Test func builderKeepsReservedHrefsForRewrittenChapters() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let builder = try await WebStoryEPUBBuilder(
            directory: directory, metadata: WebStoryEPUBMetadata(title: "T", author: nil, sourceURL: nil, description: "")
        )
        builder.reserve(["OEBPS/Text/chapter-1.xhtml"])
        let added = try await builder.append(title: "New", bodyXHTML: "<p>a</p>", language: "en", sourceID: "text:0", url: nil)
        #expect(added.href == "OEBPS/Text/chapter-2.xhtml")
        let kept = WebStoryEPUBChapter(sourceID: "text:1", title: "Old", url: nil, path: "Text/chapter-1.xhtml", sha256: "")
        try await builder.write(kept, data: builder.chapterData(title: "Old", bodyXHTML: "<p>b</p>", language: "en"))
        let url = try await builder.finish()
        try await WebStoryRevisionValidator.validate(url, manifest: builder.manifest)
        #expect(builder.manifest.chapters.map(\.href) == ["OEBPS/Text/chapter-2.xhtml", "OEBPS/Text/chapter-1.xhtml"])
    }
}
#endif
