import Foundation
import Testing

@testable import enve

@MainActor
@Suite(.serialized)
struct WebStoryArchiveTests {
    private let feedURL = URL(string: "https://example.org/news.xml")!

    @Test func lookupPrefersTransferMapThenSourceThenIdentifier() {
        let mapped = follow(source: .feed(feedURL), book: book(id: "b1", path: "a.epub", identifier: "urn:x"))
        let bySource = follow(source: .feed(URL(string: "https://example.org/other.xml")!))
        let uuid = UUID()
        let byIdentifier = follow(
            source: .royalRoad(fictionURL: URL(string: "https://example.org/not-royal-road")!),
            book: book(id: "b3", path: "c.epub", identifier: "urn:uuid:\(uuid.uuidString)")
        )
        let entries = [StoryBookTransferMap.Entry(
            storyID: "custom", bookID: "b1", relativePath: "a.epub", sections: [:], sourceIDs: [:], digest: "", modified: 0
        )]
        #expect(WebStoryArchiveLookup.storyID(for: mapped, entries: entries) == "custom")
        #expect(WebStoryArchiveLookup.storyID(for: bySource, entries: entries) == "feed:https://example.org/other.xml")
        #expect(WebStoryArchiveLookup.storyID(for: byIdentifier, entries: entries) == "book:\(uuid.uuidString.lowercased())")

        let shelf = [
            "custom": StoryShelfChange(archived: true, modified: 2),
            "feed:\(feedURL.absoluteString)": StoryShelfChange(archived: true, modified: 2),
            "feed:https://example.org/other.xml": StoryShelfChange(archived: false, modified: 3),
        ]
        #expect(WebStoryArchiveLookup.archivedFollowIDs([mapped, bySource, byIdentifier], shelf: shelf, entries: entries) == [mapped.id])
    }

    @Test func archivedStoriesPauseAutomaticChecksAndResumeWhenUnarchived() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("WebStoryArchiveTests-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let storage = ProfileStorageLocations(
            profileID: FamilyProfile.ownerID,
            documentsDirectory: root.appendingPathComponent("documents", isDirectory: true),
            applicationSupportDirectory: root.appendingPathComponent("support", isDirectory: true),
            cachesDirectory: root.appendingPathComponent("caches", isDirectory: true)
        )
        let due = Date(timeIntervalSince1970: 1_000)
        var story = follow(source: .feed(feedURL), nextCheckAt: due)
        story.unreadHrefs = ["OEBPS/one.xhtml"]
        try WebStoryFollowStore(storage: storage).save([story])
        let state = StorySyncStateStore(storage: storage)
        func setArchived(_ archived: Bool, modified: Int64) throws {
            var current = state.load()
            current.shelf = ["feed:\(feedURL.absoluteString)": StoryShelfChange(archived: archived, modified: modified)]
            try state.save(current)
        }
        try setArchived(true, modified: 1)

        let service = WebStoryFollowService(
            storage: storage, isReaderOpen: { false }, importBook: { _ in nil }, refreshLibrary: { [] },
            now: { Date(timeIntervalSince1970: 2_000) }
        )
        #expect(service.archivedIDs == [story.id])
        #expect(service.nextAutomaticCheck == nil)
        #expect(service.checkDueFollows() == nil)
        #expect(service.follows.first?.autoUpdate == true)
        #expect(service.follows.first?.unreadHrefs == story.unreadHrefs)

        try setArchived(false, modified: 2)
        #expect(service.reloadTransferredStories())
        #expect(service.archivedIDs.isEmpty)
        #expect(service.nextAutomaticCheck == due)
        #expect(service.follows.first?.unreadHrefs == story.unreadHrefs)
    }

    private func follow(source: WebStoryFollowSource, book: WebStoryFollowBook? = nil, nextCheckAt: Date = .distantFuture) -> WebStoryFollow {
        WebStoryFollow(id: UUID(), source: source, title: "Story", siteName: "example.org", book: book, nextCheckAt: nextCheckAt)
    }

    private func book(id: String, path: String, identifier: String) -> WebStoryFollowBook {
        WebStoryFollowBook(
            bookID: id, relativePath: path, revisionSHA256: "x",
            manifest: WebStoryEPUBManifest(identifier: identifier, language: "en", chapters: [], hasCover: false)
        )
    }
}
