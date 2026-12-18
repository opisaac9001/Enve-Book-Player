import Foundation
import Testing

@testable import enve

@MainActor
@Suite(.serialized)
struct WebStoryQueueTests {
    @Test func pastedLinksAreDeduplicatedAgainstTheListAndSavedSources() {
        var queue = WebStoryQueue()
        let saved: Set<String> = [WebStoryQueue.key(for: URL(string: "https://www.royalroad.com/fiction/42/saved")!)]
        let result = queue.add("""
            https://example.com/story/
            http://www.example.com/story#top, not-a-link
            https://royalroad.com/fiction/42
            https://www.royalroad.com/fiction/7/new-story
            ftp://example.com/file
            """, savedKeys: saved)
        #expect(result == WebStoryQueue.AddResult(added: 2, duplicates: 2, invalid: 2))
        #expect(queue.items.map(\.url.absoluteString) == ["https://example.com/story/", "https://www.royalroad.com/fiction/7/new-story"])
        #expect(queue.add("https://royalroad.com/fiction/7", savedKeys: []).duplicates == 1)
    }

    @Test func finishedLinksAreNeverQueuedAgainAfterClearing() {
        var queue = WebStoryQueue()
        queue.add("https://example.com/a https://example.com/b", savedKeys: [])
        let first = queue.items[0].id
        queue.markImporting(first)
        queue.markFinished(first, title: "A")
        #expect(queue.nextIndex == 1)
        queue.clearFinished()
        #expect(queue.items.count == 1)
        #expect(queue.add("https://example.com/a", savedKeys: []).duplicates == 1)
        #expect(queue.items.count == 1)
    }

    @Test func failuresRetryAndInterruptedImportsResumeFromTheFirstUnfinishedItem() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = WebStoryQueueStore(fileURL: root.appendingPathComponent("queue.json"))

        var queue = WebStoryQueue()
        queue.add("https://example.com/a https://example.com/b https://example.com/c", savedKeys: [])
        let ids = queue.items.map(\.id)
        queue.markFinished(ids[0], title: "A")
        queue.markFailed(ids[1], message: "Gone")
        queue.markImporting(ids[2])
        try store.save(queue)

        var restored = store.load()
        #expect(restored.items.map(\.state) == [.finished, .failed, .pending])
        #expect(restored.nextIndex == 2)
        restored.retryFailed()
        #expect(restored.nextIndex == 1)
        #expect(restored.items[1].state == .pending)
        #expect(restored.add("https://example.com/a", savedKeys: []).duplicates == 1)
    }

    @Test func queueFilesAreSeparatedByProfile() {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        let owner = WebStoryQueueStore(storage: ProfileStorageLocations(profileID: FamilyProfile.ownerID, applicationSupportDirectory: root))
        let child = WebStoryQueueStore(storage: ProfileStorageLocations(profileID: "child-1", applicationSupportDirectory: root))
        #expect(owner.fileURL != child.fileURL)
    }

    @Test func discoveryUsesOfficialRoyalRoadPagesOnly() throws {
        let search = try #require(WebStoryDiscovery.search("  mother of learning ").url)
        #expect(search.host == "www.royalroad.com")
        #expect(search.scheme == "https")
        #expect(search.path == "/fictions/search")
        #expect(URLComponents(url: search, resolvingAgainstBaseURL: false)?.queryItems == [URLQueryItem(name: "title", value: "mother of learning")])
        #expect(WebStoryDiscovery.search("   ").url == nil)
        #expect(WebStoryDiscovery.search(String(repeating: "a", count: WebStoryDiscovery.maxQueryLength + 1)).url == nil)
        #expect(WebStoryDiscovery.trending.url?.absoluteString == "https://www.royalroad.com/fictions/trending")
    }

    @Test func chosenChapterRangeIsClampedAndPartialStoriesAreNotFollowed() {
        #expect(WebStoryChapterSelection(first: 2, last: 5).range(chapterCount: 10) == 2..<6)
        #expect(WebStoryChapterSelection(first: 8, last: 3).range(chapterCount: 10) == 8..<9)
        #expect(WebStoryChapterSelection(first: -3, last: 40).range(chapterCount: 10) == 0..<10)
        #expect(WebStoryChapterSelection(first: 0, last: 0).range(chapterCount: 0) == 0..<0)

        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let model = SourcesWebImportModel(storage: ProfileStorageLocations(profileID: FamilyProfile.ownerID, documentsDirectory: root,
            applicationSupportDirectory: root, cachesDirectory: root))
        let fiction = URL(string: "https://www.royalroad.com/fiction/42/story")!
        let chapters = (1...4).map {
            WebStoryChapter(title: "Chapter \($0)", url: URL(string: "https://www.royalroad.com/fiction/42/story/chapter/\($0)/c")!)
        }
        model.accept(WebStoryPreview(
            title: "Story", author: nil, siteName: "Royal Road", sourceURL: fiction, excerpt: "", wordCount: 0,
            chapters: chapters, currentChapterIndex: 0, isStoryIndex: true, isDirectFile: false,
            followSource: .royalRoad(fictionURL: fiction)
        ))
        #expect(model.canFollow)
        model.scope = .chosen
        model.selection = WebStoryChapterSelection(first: 1, last: 2)
        #expect(model.chapters(for: .chosen) == 1..<3)
        #expect(model.importTitle == "Import 2 chapters")
        #expect(!model.canFollow)
        model.selection = WebStoryChapterSelection(first: 0, last: 3)
        #expect(model.canFollow)
    }
}
