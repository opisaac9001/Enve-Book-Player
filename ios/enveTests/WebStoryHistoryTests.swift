import Foundation
import Testing

@testable import enve

@MainActor
@Suite(.serialized)
struct WebStoryHistoryTests {
    @Test func historyKeepsNewestRevisionsPerChapterAndReadsThemBack() throws {
        let root = temporaryRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let history = WebStoryChapterHistory(root: root)
        let follow = UUID()
        let start = Date(timeIntervalSince1970: 1_000)
        for index in 0..<(WebStoryChapterHistory.maxRevisionsPerChapter + 2) {
            try history.record([.init(sourceID: "a", title: "A", text: "version \(index)")], for: follow, at: start.addingTimeInterval(Double(index)))
        }
        try history.record([.init(sourceID: "b", title: "B", text: "other")], for: follow, at: start.addingTimeInterval(100))

        let revisions = history.revisions(for: follow)
        #expect(revisions.filter { $0.sourceID == "a" }.count == WebStoryChapterHistory.maxRevisionsPerChapter)
        #expect(revisions.first?.sourceID == "b")
        let newestA = try #require(revisions.first { $0.sourceID == "a" })
        #expect(try history.text(of: newestA, followID: follow) == "version \(WebStoryChapterHistory.maxRevisionsPerChapter + 1)")
        let files = try FileManager.default.contentsOfDirectory(atPath: root.appendingPathComponent(follow.uuidString).path)
        #expect(files.filter { $0.hasSuffix(".txt") }.count == revisions.count)

        history.remove(follow)
        #expect(history.revisions(for: follow).isEmpty)
    }

    @Test func historyIsBoundedPerStory() throws {
        let root = temporaryRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let history = WebStoryChapterHistory(root: root)
        let follow = UUID()
        let entries = (0..<(WebStoryChapterHistory.maxRevisionsPerStory + 10)).map {
            WebStoryChapterHistory.Entry(sourceID: "c\($0)", title: "C\($0)", text: "text")
        }
        try history.record(entries, for: follow, at: Date())
        #expect(history.revisions(for: follow).count == WebStoryChapterHistory.maxRevisionsPerStory)
    }

    @Test func revisionSampleStartsNearTheFirstDifference() {
        let prefix = String(repeating: "word ", count: 60)
        let sample = WebStoryRevisionPreview.sample(old: prefix + "the old ending.", new: prefix + "a new ending.")
        #expect(sample.before.hasPrefix("…"))
        #expect(sample.before.contains("the old ending."))
        #expect(sample.after.contains("a new ending."))
        #expect(!sample.before.contains(prefix))

        let short = WebStoryRevisionPreview.sample(old: "Hello there.", new: "Hello world.")
        #expect(short.before == "Hello there.")
        #expect(short.after == "Hello world.")
    }

    @Test func backgroundPreferencesPersistPerProfile() throws {
        let root = temporaryRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let first = WebStoryBackgroundPreferencesStore(storage: storage(root, "one"))
        #expect(first.load() == WebStoryBackgroundPreferences())
        try first.save(WebStoryBackgroundPreferences(periodicChecks: true, notifications: true))
        #expect(first.load() == WebStoryBackgroundPreferences(periodicChecks: true, notifications: true))
        #expect(WebStoryBackgroundPreferencesStore(storage: storage(root, "two")).load() == WebStoryBackgroundPreferences())
    }

    @Test func transferredStoriesReloadFromTheStore() throws {
        let root = temporaryRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let profile = storage(root, "profile")
        let service = WebStoryFollowService(storage: profile, isReaderOpen: { false }, importBook: { _ in nil }, refreshLibrary: { [] })
        #expect(service.follows.isEmpty)
        #expect(!service.isUpdatingStories)
        let other = WebStoryFollowService(storage: profile, isReaderOpen: { false }, importBook: { _ in nil }, refreshLibrary: { [] })
        try other.follow(feed: WebFeed(title: "Feed", siteURL: nil, items: []), url: try #require(URL(string: "https://example.com/feed.xml")))
        #expect(service.reloadTransferredStories())
        #expect(service.follows.map(\.title) == ["Feed"])
    }

    private func temporaryRoot() -> URL {
        FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
    }

    private func storage(_ root: URL, _ name: String) -> ProfileStorageLocations {
        ProfileStorageLocations(
            profileID: name, documentsDirectory: root.appendingPathComponent("\(name)/Documents"),
            applicationSupportDirectory: root.appendingPathComponent("\(name)/Support"),
            cachesDirectory: root.appendingPathComponent("\(name)/Caches")
        )
    }
}
