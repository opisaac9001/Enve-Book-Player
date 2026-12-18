import Foundation
import ReadiumZIPFoundation
import SwiftData
import Testing
import UIKit

@testable import enve

@MainActor
@Suite(.serialized)
struct WebStoryFollowTests {
    @Test func newChaptersAppendOnlyAfterTheSavedPrefix() throws {
        let saved = ["a", "b"].map { chapter($0).id }
        let additions = try WebStoryChapterReconciler.newChapters(
            saved: saved, remote: ["a", "b", "c", "d"].map(chapter), isTrusted: { _ in true }
        )
        #expect(additions.map(\.id) == ["c", "d"].map { chapter($0).id })
        #expect(try WebStoryChapterReconciler.newChapters(saved: saved, remote: ["a", "b"].map(chapter), isTrusted: { _ in true }).isEmpty)
    }

    @Test func reorderedIncompleteInsertedAndUntrustedSourcesAreRejected() {
        let saved = ["a", "b", "c"].map { chapter($0).id }
        let cases: [([String], WebStoryUpdateRejection)] = [
            (["a", "c", "b", "d"], .reorderedChapters),
            (["a", "c", "d"], .missingChapters(1)),
            (["a", "x", "b", "c"], .insertedChapters),
            (["a", "b", "c", "c"], .duplicateChapters),
            ([], .emptySource),
        ]
        for (remote, expected) in cases {
            #expect(throws: expected) {
                try WebStoryChapterReconciler.newChapters(saved: saved, remote: remote.map(chapter), isTrusted: { _ in true })
            }
        }
        #expect(throws: WebStoryUpdateRejection.untrustedChapter) {
            try WebStoryChapterReconciler.newChapters(saved: saved, remote: ["a", "b", "c", "d"].map(chapter), isTrusted: { !$0.path.contains("/chapter/d/") })
        }
    }

    @Test func partialForumTailMustMatchTheSavedTail() throws {
        let saved = (1...12).map { chapter("\($0)").id }
        let tail = (11...14).map { chapter("\($0)") }
        let additions = try WebStoryChapterReconciler.newChapters(saved: saved, remoteTail: tail, offset: 10, isTrusted: { _ in true })
        #expect(additions.map(\.id) == [chapter("13").id, chapter("14").id])
        let shifted = (10...14).map { chapter("\($0)") }
        #expect(throws: WebStoryUpdateRejection.insertedChapters) {
            try WebStoryChapterReconciler.newChapters(saved: saved, remoteTail: shifted, offset: 10, isTrusted: { _ in true })
        }
    }

    @Test func royalRoadTrustIsLimitedToTheFollowedFiction() throws {
        let source = WebStoryFollowSource.royalRoad(fictionURL: URL(string: "https://www.royalroad.com/fiction/42/story")!)
        #expect(WebStorySourceTrust.isTrusted(URL(string: "https://www.royalroad.com/fiction/42/story/chapter/101/one")!, for: source))
        #expect(WebStorySourceTrust.isTrusted(URL(string: "https://www.royalroad.com/fiction/chapter/101")!, for: source))
        for untrusted in [
            "https://www.royalroad.com/fiction/43/other/chapter/101/one",
            "http://www.royalroad.com/fiction/42/story/chapter/101/one",
            "https://royalroad.com.evil.example/fiction/42/story/chapter/101",
            "https://user:pass@www.royalroad.com/fiction/42/story/chapter/101",
            "https://www.royalroad.com:8443/fiction/42/story/chapter/101",
        ] {
            #expect(!WebStorySourceTrust.isTrusted(URL(string: untrusted)!, for: source), "Accepted \(untrusted)")
        }
        #expect(WebStorySourceTrust.royalRoadFictionID(URL(string: "https://www.royalroad.com/fiction/42/story")!) == "42")
        #expect(WebStorySourceTrust.isRoyalRoadCover(URL(string: "https://www.royalroadcdn.com/public/covers-large/42.jpg")!))
        #expect(!WebStorySourceTrust.isRoyalRoadCover(URL(string: "https://tracker.example/cover.jpg")!))
    }

    @Test func followingTheSameFeedAfterRelaunchKeepsOneReviewQueue() throws {
        let lab = try Lab()
        defer { lab.remove() }
        let url = try #require(URL(string: "https://example.org/news.xml"))
        let xml = "<rss><channel><title>News</title><item><title>One</title><link>https://example.org/one</link></item></channel></rss>"
        let feed = try WebFeedParser.parse(Data(xml.utf8), feedURL: url)
        func open() -> WebStoryFollowService {
            WebStoryFollowService(storage: lab.storage, isReaderOpen: { false }, importBook: { _ in nil }, refreshLibrary: { [] })
        }
        let first = try open().follow(feed: feed, url: url)
        let reopened = open()
        let second = try reopened.follow(feed: feed, url: url)
        #expect(second.id == first.id)
        #expect(reopened.follows.count == 1)
        #expect(reopened.totalBadgeCount == 1)
    }

    @Test func failuresBackOffToADailyCeiling() {
        let start = Date(timeIntervalSince1970: 1_000_000)
        #expect(WebStoryFollowSchedule.nextCheck(after: start, failures: 0) == start.addingTimeInterval(12 * 3600))
        #expect(WebStoryFollowSchedule.nextCheck(after: start, failures: 1) == start.addingTimeInterval(3600))
        #expect(WebStoryFollowSchedule.nextCheck(after: start, failures: 3) == start.addingTimeInterval(4 * 3600))
        #expect(WebStoryFollowSchedule.nextCheck(after: start, failures: 12) == start.addingTimeInterval(24 * 3600))
    }

    @Test func revisionKeepsTheOriginalIDBytesHrefsAndAnnotationsAcrossRescanAndRestart() async throws {
        let lab = try Lab()
        defer { lab.remove() }
        let original = try await lab.installFirstRevision(chapters: ["One", "Two"])
        let originalID = try await lab.scanIDs().first
        #expect(originalID == original.book.bookID)

        let artifacts = ReaderArtifactsStore(defaults: lab.defaults)
        let locator = #"{"href":"OEBPS/Text/chapter-2.xhtml","type":"application/xhtml+xml","locations":{"progression":0.5}}"#
        artifacts.saveBookmarks(bookId: original.book.bookID, bookmarks: [
            Bookmark(bookId: original.book.bookID, position: 0.5, title: "Halfway", locator: locator, mediaType: .ebook),
        ])
        artifacts.saveAnnotations(bookId: original.book.bookID, annotations: [
            ReaderAnnotation(bookId: original.book.bookID, locator: locator, text: "The traveler", note: "Keep this"),
        ])

        let updated = try await lab.commitRevision(appending: ["Three"], onto: original.book) { book in
            let scanned = try await lab.scanIDs()
            #expect(scanned.contains(book.bookID))
        }

        #expect(updated.bookID == original.book.bookID)
        #expect(updated.revisionSHA256 != original.book.revisionSHA256)
        #expect(updated.manifest.identifier == original.book.manifest.identifier)
        #expect(Array(updated.manifest.chapters.prefix(2)) == original.book.manifest.chapters)
        for chapter in original.book.manifest.chapters {
            #expect(try await lab.entry(chapter.href) == original.bytes[chapter.href], "Rewritten \(chapter.href)")
        }
        let spine = try await EpubArchive(url: lab.bookURL).package.spine.map(\.href)
        #expect(spine == ["OEBPS/Text/chapter-1.xhtml", "OEBPS/Text/chapter-2.xhtml", "OEBPS/Text/chapter-3.xhtml"])

        let ids = try await lab.scanIDs()
        #expect(ids == [original.book.bookID])
        let bookmark = try #require(ReaderArtifactsStore(defaults: lab.defaults).loadBookmarks(bookId: ids[0]).first)
        let annotation = try #require(ReaderArtifactsStore(defaults: lab.defaults).loadAnnotations(bookId: ids[0]).first)
        #expect(annotation.note == "Keep this")
        for stored in [bookmark.locator, annotation.locator] {
            let json = try #require(stored.flatMap { try JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any] })
            let href = try #require(json["href"] as? String)
            #expect(spine.contains(href))
            #expect(try await lab.entry(href) == original.bytes[href])
        }
    }

    @Test func rescanRetainsExactReadingLocationBookmarkAndHighlightInSwiftData() async throws {
        let lab = try Lab()
        defer { lab.remove() }
        let schema = Schema(versionedSchema: BookStoreSchemaV2.self)
        let config = ModelConfiguration("WebStory-\(UUID().uuidString)", schema: schema,
                                        isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: schema, configurations: [config])
        let store = SwiftDataBookStore(container: container)
        let original = try await lab.installFirstRevision(chapters: ["One", "Two"])
        let library = LocalLibraryService.fileSharingLibraryId
        let book = try #require(try await lab.scanBooks().first)
        let locator = #"{"href":"OEBPS/Text/chapter-2.xhtml","type":"application/xhtml+xml","locations":{"progression":0.5,"totalProgression":0.75}}"#
        await store.upsertBooks([book])
        await store.updateEbookProgress(uniqueId: book.uniqueId, ebookProgress: 0.75, epubLocator: locator,
                                        isFinished: false, lastUpdate: Date())
        let bookmark = Bookmark(bookId: book.stableId, position: 0.75, title: "Return here", locator: locator, mediaType: .ebook)
        let mark = ReaderAnnotation(bookId: book.stableId, locator: locator, text: "The traveler", note: "Keep this")
        await store.upsertBookmark(bookmark, bookStableId: book.stableId)
        await store.upsertAnnotation(mark, bookStableId: book.stableId)

        _ = try await lab.commitRevision(appending: ["Three"], onto: original.book) { _ in
            let books = try await lab.scanBooks()
            await store.replaceLibrary(books: books, libraryId: library, providerId: book.providerId)
        }

        let fresh = SwiftDataBookStore(container: container)
        let reopened = try #require(await fresh.book(byBookId: original.book.bookID))
        #expect(reopened.uniqueId == book.uniqueId)
        #expect(reopened.stableId == book.stableId)
        #expect(reopened.epubLocator == locator)
        #expect(reopened.ebookProgress == 0.75)
        let bookmarks = await fresh.bookmarks(forBookStableId: reopened.stableId)
        let marks = await fresh.annotations(forBookStableId: reopened.stableId)
        #expect(bookmarks.first?.locator == locator)
        #expect(marks.first?.locator == locator)
        #expect(marks.first?.note == "Keep this")
    }

    @Test func failedFinalizationRestoresTheBookSidecarAndMapping() async throws {
        let lab = try Lab()
        defer { lab.remove() }
        let original = try await lab.installFirstRevision(chapters: ["One"])
        _ = try await lab.scanIDs()
        let sidecar = URL(fileURLWithPath: LocalBookFile.sidecarPath(for: lab.bookURL.path))
        let sidecarBytes = try Data(contentsOf: sidecar)
        let bookBytes = try Data(contentsOf: lab.bookURL)

        await #expect(throws: WebStoryRevisionError.libraryRejectedRevision) {
            _ = try await lab.commitRevision(appending: ["Two"], onto: original.book) { _ in
                throw WebStoryRevisionError.libraryRejectedRevision
            }
        }

        #expect(try Data(contentsOf: lab.bookURL) == bookBytes)
        #expect(try Data(contentsOf: sidecar) == sidecarBytes)
        #expect(lab.revisionIDs.entries()[original.book.relativePath]?.revisions == [original.book.revisionSHA256])
        #expect(try await lab.scanIDs() == [original.book.bookID])
        #expect(try FileManager.default.contentsOfDirectory(atPath: lab.committer.stagingRoot.path).isEmpty)
    }

    @Test func nothingIsWrittenWhileAReaderIsOpen() async throws {
        let lab = try Lab()
        defer { lab.remove() }
        let original = try await lab.installFirstRevision(chapters: ["One"])
        let before = try Data(contentsOf: lab.bookURL)
        lab.readerOpen = true

        await #expect(throws: WebStoryRevisionError.readerOpen) {
            _ = try await lab.commitRevision(appending: ["Two"], onto: original.book) { _ in }
        }
        #expect(try Data(contentsOf: lab.bookURL) == before)
        #expect(lab.revisionIDs.entries()[original.book.relativePath]?.revisions == [original.book.revisionSHA256])
    }

    @Test func externallyChangedFilesAreNeverOverwritten() async throws {
        let lab = try Lab()
        defer { lab.remove() }
        let original = try await lab.installFirstRevision(chapters: ["One"])
        let builder = try await WebStoryEPUBBuilder(directory: lab.scratch, metadata: lab.metadata, identifier: original.book.manifest.identifier)
        try await builder.carry(from: lab.bookURL, manifest: original.book.manifest)
        try await builder.append(title: "Two", bodyXHTML: "<p>Two.</p>", language: "en", sourceID: "2", url: nil)
        let staged = try await builder.finish()
        let foreign = try await lab.buildEPUB(identifier: original.book.manifest.identifier, chapters: ["Imposter", "Second"])
        try FileManager.default.removeItem(at: lab.bookURL)
        try FileManager.default.copyItem(at: foreign, to: lab.bookURL)
        let foreignBytes = try Data(contentsOf: lab.bookURL)

        await #expect(throws: WebStoryRevisionError.localFileChanged) {
            _ = try await lab.committer.commit(staged, manifest: builder.manifest, onto: original.book) { _ in }
        }
        #expect(try Data(contentsOf: lab.bookURL) == foreignBytes)
    }

    @Test func foreignEPUBsCannotClaimAnExistingID() async throws {
        let lab = try Lab()
        defer { lab.remove() }
        let original = try await lab.installFirstRevision(chapters: ["One"])
        let foreign = try await lab.buildEPUB(identifier: original.book.manifest.identifier, chapters: ["Imposter"])
        try FileManager.default.removeItem(at: lab.bookURL)
        try FileManager.default.copyItem(at: foreign, to: lab.bookURL)

        let ids = try await lab.scanIDs()
        let foreignSHA = try WebStoryRevisionIDMap.sha256(of: lab.bookURL)
        #expect(ids == ["\(LocalLibraryService.fileSharingLibraryId):\(foreignSHA)"])
        #expect(!ids.contains(original.book.bookID))
    }

    @Test func revisionMappingIsScopedToItsProfile() async throws {
        let owner = try Lab()
        let other = try Lab()
        defer {
            owner.remove()
            other.remove()
        }
        let original = try await owner.installFirstRevision(chapters: ["One"])
        _ = try await owner.commitRevision(appending: ["Two"], onto: original.book) { _ in }
        try FileManager.default.copyItem(at: owner.bookURL, to: other.bookURL)

        let otherIDs = try await other.scanIDs()
        #expect(otherIDs == ["\(LocalLibraryService.fileSharingLibraryId):\(try WebStoryRevisionIDMap.sha256(of: other.bookURL))"])
        #expect(!otherIDs.contains(original.book.bookID))
        #expect(other.revisionIDs.entries().isEmpty)
    }

    @Test func invalidStagedRevisionsLeaveTheBookUntouched() async throws {
        let lab = try Lab()
        defer { lab.remove() }
        let original = try await lab.installFirstRevision(chapters: ["One"])
        let before = try Data(contentsOf: lab.bookURL)
        let staged = try await lab.buildEPUB(identifier: original.book.manifest.identifier, chapters: ["One", "Two"])
        let tampered = WebStoryEPUBManifest(
            identifier: original.book.manifest.identifier, language: "en",
            chapters: original.book.manifest.chapters + [WebStoryEPUBChapter(
                sourceID: "two", title: "Two", url: nil, path: "Text/chapter-2.xhtml", sha256: String(repeating: "0", count: 64)
            )],
            hasCover: false
        )

        await #expect(throws: WebStoryRevisionError.self) {
            _ = try await lab.committer.commit(staged, manifest: tampered, onto: original.book) { _ in }
        }
        #expect(try Data(contentsOf: lab.bookURL) == before)
    }

    @Test func carryRejectsAPreviousRevisionWhoseChapterBytesChanged() async throws {
        let lab = try Lab()
        defer { lab.remove() }
        let original = try await lab.installFirstRevision(chapters: ["One"])
        let altered = WebStoryEPUBManifest(
            identifier: original.book.manifest.identifier, language: "en",
            chapters: [WebStoryEPUBChapter(sourceID: "one", title: "One", url: nil, path: "Text/chapter-1.xhtml", sha256: String(repeating: "f", count: 64))],
            hasCover: false
        )
        let builder = try await WebStoryEPUBBuilder(directory: lab.scratch, metadata: lab.metadata, identifier: original.book.manifest.identifier)
        await #expect(throws: WebStoryRevisionError.self) {
            try await builder.carry(from: lab.bookURL, manifest: altered)
        }
    }

    @Test func coverIsNormalizedAndCarriedIntoRevisions() async throws {
        let lab = try Lab()
        defer { lab.remove() }
        let image = UIGraphicsImageRenderer(size: CGSize(width: 80, height: 120)).pngData { context in
            UIColor.orange.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 80, height: 120))
        }
        let original = try await lab.installFirstRevision(chapters: ["One"], cover: image)
        #expect(original.book.manifest.hasCover)
        let cover = try #require(try await lab.entry("OEBPS/cover.jpg"))
        #expect(cover.starts(with: [0xFF, 0xD8]))
        let updated = try await lab.commitRevision(appending: ["Two"], onto: original.book) { _ in }
        #expect(updated.manifest.hasCover)
        #expect(try await lab.entry("OEBPS/cover.jpg") == cover)
    }

    private func chapter(_ id: String) -> WebStoryChapter {
        WebStoryChapter(title: "Chapter \(id)", url: URL(string: "https://www.royalroad.com/fiction/42/story/chapter/\(id)/c")!)
    }
}

@MainActor
private final class Lab {
    let root: URL
    let storage: ProfileStorageLocations
    let defaults: UserDefaults
    let scratch: URL
    var readerOpen = false
    let metadata = WebStoryEPUBMetadata(title: "Stars & Stories", author: "Fixture Author", sourceURL: URL(string: "https://www.royalroad.com/fiction/42/story"), description: "A test story.")
    private let suiteName = "WebStoryFollowTests-\(UUID().uuidString)"

    lazy var committer = WebStoryRevisionCommitter(storage: storage) { [unowned self] in readerOpen }
    var revisionIDs: WebStoryRevisionIDMap { committer.revisionIDs }
    var bookURL: URL { storage.documentsDirectory.appendingPathComponent("Ebooks/local/Stars & Stories.epub") }

    init() throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("WebStoryFollowTests-\(UUID().uuidString)", isDirectory: true)
        storage = ProfileStorageLocations(
            profileID: FamilyProfile.ownerID,
            documentsDirectory: root.appendingPathComponent("documents", isDirectory: true),
            applicationSupportDirectory: root.appendingPathComponent("support", isDirectory: true),
            cachesDirectory: root.appendingPathComponent("caches", isDirectory: true)
        )
        defaults = UserDefaults(suiteName: suiteName)!
        scratch = root.appendingPathComponent("scratch", isDirectory: true)
        try FileManager.default.createDirectory(at: scratch, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: bookURL.deletingLastPathComponent(), withIntermediateDirectories: true)
    }

    func remove() {
        try? FileManager.default.removeItem(at: root)
        defaults.removePersistentDomain(forName: suiteName)
    }

    func buildEPUB(identifier: String, chapters: [String], cover: Data? = nil) async throws -> URL {
        let directory = scratch.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let builder = try await WebStoryEPUBBuilder(directory: directory, metadata: metadata, identifier: identifier)
        if let cover { try await builder.setCover(imageData: cover) }
        for title in chapters { try await builder.append(page: page(title)) }
        return try await builder.finish()
    }

    func installFirstRevision(chapters: [String], cover: Data? = nil) async throws -> (book: WebStoryFollowBook, bytes: [String: Data]) {
        let directory = scratch.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let builder = try await WebStoryEPUBBuilder(directory: directory, metadata: metadata)
        if let cover { try await builder.setCover(imageData: cover) }
        for title in chapters { try await builder.append(page: page(title)) }
        try FileManager.default.copyItem(at: try await builder.finish(), to: bookURL)
        let book = try committer.adopt(fileAt: bookURL, manifest: builder.manifest)
        var bytes: [String: Data] = [:]
        for chapter in book.manifest.chapters { bytes[chapter.href] = try await entry(chapter.href) }
        return (book, bytes)
    }

    func commitRevision(
        appending titles: [String],
        onto book: WebStoryFollowBook,
        finalize: (WebStoryFollowBook) async throws -> Void
    ) async throws -> WebStoryFollowBook {
        let directory = scratch.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let builder = try await WebStoryEPUBBuilder(directory: directory, metadata: metadata, identifier: book.manifest.identifier)
        try await builder.carry(from: bookURL, manifest: book.manifest)
        for title in titles { try await builder.append(page: page(title)) }
        return try await committer.commit(try await builder.finish(), manifest: builder.manifest, onto: book, finalize: finalize)
    }

    func scanIDs() async throws -> [String] {
        try await scanBooks().map(\.id).sorted()
    }

    func scanBooks() async throws -> [Book] {
        let service = LocalLibraryService(
            storage: storage,
            localLibrary: LocalLibraryStorageStore(defaults: defaults, storage: storage),
            ebooks: try LocalEbookImporter(storage: storage),
            groupingOverrides: AudiobookGroupingOverrideStore(defaults: defaults)
        )
        let library = LocalLibrary(
            id: LocalLibraryService.fileSharingLibraryId, name: "Drag & Drop Books",
            folderPath: storage.documentsDirectory.path, type: .fileSharing
        )
        return try await service.scanLibrary(library).booksFound.map { $0.toBook(libraryId: library.id) }
    }

    func entry(_ path: String) async throws -> Data? {
        let archive = try await Archive(url: bookURL, accessMode: .read)
        guard try await archive.get(path) != nil else { return nil }
        return try await EpubArchive.entryData(path, from: archive)
    }

    func page(_ title: String, text: String? = nil) -> WebStoryPage {
        WebStoryPage(
            url: URL(string: "https://www.royalroad.com/fiction/42/story/chapter/\(title.utf8.reduce(7) { ($0 &* 31 &+ Int($1)) % 1_000_003 })/c")!,
            title: title, storyTitle: metadata.title, author: metadata.author, siteName: "Royal Road", language: "en",
            excerpt: "", html: "<div xmlns=\"http://www.w3.org/1999/xhtml\"><p>\(text ?? "The traveler read “\(title)” &amp; kept going.")</p></div>",
            wordCount: 7, storyURL: nil, chapters: []
        )
    }
}

@MainActor
@Suite(.serialized)
struct WebStoryDeepRevisionTests {
    @Test func editedReorderedBookReopensWithItsSavedPassageAndNotes() async throws {
        let lab = try Lab()
        defer { lab.remove() }
        let schema = Schema(versionedSchema: BookStoreSchemaV2.self)
        let config = ModelConfiguration("Edited-\(UUID().uuidString)", schema: schema, isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: schema, configurations: [config])
        let store = SwiftDataBookStore(container: container)
        let artifacts = ReaderArtifactsStore(defaults: lab.defaults)
        let (original, _) = try await lab.installFirstRevision(chapters: ["One", "Two"])
        let book = try #require(try await lab.scanBooks().first)
        let href = original.manifest.chapters[1].href
        let locator = #"{"href":"\#(href)#old","type":"application/xhtml+xml","locations":{"cssSelector":"p.old","position":8,"progression":0.01,"totalProgression":0.7},"text":{"highlight":"The traveler read"}}"#
        let bookmark = Bookmark(bookId: book.stableId, position: 0.7, title: "Stop", note: "Return", locator: locator, mediaType: .ebook)
        let mark = ReaderAnnotation(bookId: book.id, locator: locator, text: "The traveler read", note: "A clue")
        await store.upsertBooks([book])
        await store.updateEbookProgress(uniqueId: book.uniqueId, ebookProgress: 0.7, epubLocator: locator, isFinished: false, lastUpdate: Date())
        await store.upsertBookmark(bookmark, bookStableId: book.stableId)
        await store.upsertAnnotation(mark, bookStableId: book.stableId)
        artifacts.saveBookmarks(bookId: book.stableId, bookmarks: [bookmark])
        artifacts.saveAnnotations(bookId: book.id, annotations: [mark])
        let history = ReaderRecentPlaces(bookID: book.stableId, defaults: lab.defaults)
        history.record(.init(locator: locator, chapter: "Two", progress: 0.7, visited: Date()))
        func marks() throws -> WebStoryReaderMarks {
            try WebStoryReaderMarks(store: store, bookID: original.bookID, artifacts: artifacts, defaults: lab.defaults)
        }
        let remote = [("Two", "A long winter passed before the first sunrise. The traveler read “Two” and stopped." as String?),
                      ("Three", nil), ("One", nil)]
        let (staged, manifest, plan) = try await lab.deepRevision(of: original, remote: remote, anchors: try marks().anchors)
        #expect(plan.reordered)
        #expect(plan.steps.map(\.action) == [.replace, .insert, .keep])
        _ = try await lab.committer.commitDeep(staged, manifest: manifest, onto: original, backup: followRecord(book: original)) { _ in
            let books = try await lab.scanBooks()
            await store.replaceLibrary(books: books, libraryId: LocalLibraryService.fileSharingLibraryId, providerId: book.providerId)
            let data = try #require(try await lab.entry(href))
            try marks().apply(StoryLocationMap(chapters: manifest.chapters,
                                              replacements: [href: WebStoryAnchorResolver.plainText(data)], reordered: true))
        }
        let fresh = SwiftDataBookStore(container: container)
        let updated = try #require(await fresh.book(byBookId: original.bookID))
        let restored = try #require(updated.epubLocator)
        #expect(history.places.first?.locator == restored)
        #expect(history.places.first?.chapter == "Two")
        #expect(updated.ebookProgress == 0.7)
        #expect(updated.stableId == book.stableId)
        #expect(!restored.contains("cssSelector"))
        #expect(WebStoryRevisionAnchor(locatorJSON: restored).href == href)
        #expect(WebStoryRevisionAnchor(locatorJSON: restored).before?.contains("sunrise") == true)
        let bookmarks = await fresh.bookmarks(forBookStableId: updated.stableId)
        let notes = await fresh.annotations(forBookStableId: updated.stableId)
        #expect(bookmarks.first?.locator == restored)
        #expect(bookmarks.first?.note == "Return")
        #expect(notes.first?.locator == restored)
        #expect(notes.first?.note == "A clue")
        #expect(notes.first?.text == mark.text)
        #expect(artifacts.loadAnnotations(bookId: book.id).first?.locator == restored)
        #expect(artifacts.loadBookmarks(bookId: book.stableId).first?.locator == restored)
        let missing = StoryLocationMap(chapters: Array(manifest.chapters.dropFirst()), replacements: [:], reordered: true)
        #expect(throws: StoryLocationError.self) { try marks().apply(missing) }
        #expect(await fresh.book(byBookId: original.bookID)?.epubLocator == restored)
    }

    @Test func updateListUsesSpineOrderAndPublicationIntervals() async throws {
        let lab = try Lab()
        defer { lab.remove() }
        let (original, _) = try await lab.installFirstRevision(chapters: ["One", "Two"])
        var follow = followRecord(book: original)
        let chapters = original.manifest.chapters
        follow.addUnread(chapters.reversed().map(\.href))
        #expect(follow.firstUnread == chapters[0])
        follow.markRead(href: chapters[0].path + "#text")
        #expect(follow.firstUnread == chapters[1])
        #expect(WebStoryRevisionAnchor(locatorJSON: follow.firstUnreadLocator).href == chapters[1].href)
        follow.recordPublicationDates([1200, 600, 1800, 600])
        #expect(follow.publicationGap == 600)
        follow.titleFilter = "ORDer"
        #expect(follow.matchesFilter("A new order"))
        #expect(!follow.matchesFilter("Other updates"))
    }

    @Test func editedChapterIsReplacedInPlaceWhenEveryMarkReanchors() async throws {
        let lab = try Lab()
        defer { lab.remove() }
        let (book, _) = try await lab.installFirstRevision(chapters: ["One", "Two"])
        let two = book.manifest.chapters[1]
        let highlight = WebStoryRevisionAnchor(
            locatorJSON: #"{"href":"/\#(two.href)#frag","text":{"before":"traveler read “","highlight":"Two","after":"” & kept"}}"#
        )
        let follow = followRecord(book: book)
        let (staged, manifest, plan) = try await lab.deepRevision(
            of: book, remote: [("Zero", nil), ("One", nil), ("Two", "The traveler read “Two” &amp; kept going, now revised.")], anchors: [highlight]
        )
        #expect(plan.steps.map(\.action) == [.insert, .keep, .replace])
        #expect(!plan.reordered)

        let updated = try await lab.committer.commitDeep(staged, manifest: manifest, onto: book, backup: follow) { _ in }
        #expect(updated.bookID == book.bookID)
        #expect(Set(book.manifest.chapters.map(\.href)).isSubset(of: Set(updated.manifest.chapters.map(\.href))))
        #expect(updated.manifest.chapters.map(\.sourceID).first == lab.page("Zero").chapter.id)
        #expect(String(decoding: try #require(try await lab.entry(two.href)), as: UTF8.self).contains("now revised"))
        #expect(lab.committer.hasBackup(for: follow.id))
        #expect(lab.revisionIDs.originalID(forFileAt: lab.bookURL, sha256: updated.revisionSHA256) == book.bookID)
    }

    @Test func ambiguousOrMissingMarksProtectTheSavedChapterText() throws {
        let saved = [savedChapter("a", text: "alpha beta"), savedChapter("b", text: "gamma delta epsilon")]
        let old = Dictionary(uniqueKeysWithValues: saved.map { ($0.chapter.sourceID, $0.data) })
        let new = ["a": xhtml("alpha beta alpha beta"), "b": xhtml("gamma delta epsilon zeta")]
        let ambiguous = WebStoryRevisionAnchor(href: "OEBPS/Text/a.xhtml", quote: "alpha")
        let positionOnly = WebStoryRevisionAnchor(href: "/OEBPS/Text/b.xhtml#p3", quote: nil)
        let plan = try WebStoryDeepRevisionPlanner.plan(
            saved: saved.map(\.chapter), remote: ["b", "a"], oldData: old, newData: new, anchors: [ambiguous, positionOnly]
        )
        #expect(plan.steps == [.init(sourceID: "b", action: .protect), .init(sourceID: "a", action: .protect)])
        #expect(plan.reordered && plan.hasChanges)
        #expect(plan.summary(titles: ["a": "A", "b": "B"]).contains("Kept your saved text for B, A"))

        let unknown = try WebStoryDeepRevisionPlanner.plan(saved: saved.map(\.chapter), remote: ["a", "b"], oldData: old, newData: new, anchors: nil)
        #expect(unknown.sourceIDs(.protect) == ["a", "b"])
        let unmarked = try WebStoryDeepRevisionPlanner.plan(saved: saved.map(\.chapter), remote: ["a", "b"], oldData: old, newData: new, anchors: [])
        #expect(unmarked.sourceIDs(.replace) == ["a", "b"])
    }

    @Test func truncatedChapterKeepsItsFileWhileOtherChangesProceed() throws {
        let saved = [savedChapter("a", text: String(repeating: "word ", count: 50)), savedChapter("b", text: "short")]
        let old = Dictionary(uniqueKeysWithValues: saved.map { ($0.chapter.sourceID, $0.data) })
        let plan = try WebStoryDeepRevisionPlanner.plan(
            saved: saved.map(\.chapter), remote: ["b", "c", "a"], oldData: old,
            newData: ["a": xhtml("word"), "b": xhtml("Updated paragraph"), "c": xhtml("New chapter")], anchors: []
        )
        #expect(plan.truncated == ["a"])
        #expect(plan.steps.map(\.action) == [.replace, .insert, .protect])
        #expect(plan.summary(titles: ["a": "First"]).contains("First"))
    }

    @Test func unsafeRevisionsAreRefused() {
        let saved = [savedChapter("a", text: String(repeating: "word ", count: 50)), savedChapter("b", text: "short")]
        let old = Dictionary(uniqueKeysWithValues: saved.map { ($0.chapter.sourceID, $0.data) })
        let cases: [([String], [String: Data], WebStoryUpdateRejection)] = [
            (["a"], ["a": old["a"]!], .missingChapters(1)),
            (["a", "b", "a"], old, .duplicateChapters),
            ([], old, .emptySource),
            (["a", "b", "c"], old.merging(["c": xhtml(" ")]) { $1 }, .truncatedChapter),
        ]
        for (remote, new, expected) in cases {
            #expect(throws: expected) {
                try WebStoryDeepRevisionPlanner.plan(saved: saved.map(\.chapter), remote: remote, oldData: old, newData: new, anchors: [])
            }
        }
    }

    @Test func localChaptersStayAfterTheChapterTheyFollowed() throws {
        let saved = [savedChapter("a", text: "one"), savedChapter("local:x", text: "mine"), savedChapter("b", text: "two")]
        let old = Dictionary(uniqueKeysWithValues: saved.map { ($0.chapter.sourceID, $0.data) })
        let plan = try WebStoryDeepRevisionPlanner.plan(
            saved: saved.map(\.chapter), remote: ["b", "a"], oldData: old, newData: old, anchors: []
        )
        #expect(plan.steps.map(\.sourceID) == ["b", "a", "local:x"])
    }

    @Test func restoreSwapsTheBackupBackAndRemovesIt() async throws {
        let lab = try Lab()
        defer { lab.remove() }
        let (book, bytes) = try await lab.installFirstRevision(chapters: ["One", "Two"])
        let follow = followRecord(book: book)
        let (staged, manifest, _) = try await lab.deepRevision(of: book, remote: [("Two", nil), ("One", "Rewritten one with enough text to pass.")], anchors: [])
        let updated = try await lab.committer.commitDeep(staged, manifest: manifest, onto: book, backup: follow) { _ in }
        #expect(updated.manifest.chapters.map(\.href) == book.manifest.chapters.reversed().map(\.href))

        let restored = try await lab.committer.restore(follow.id, current: updated) { _ in }
        #expect(restored.book == book)
        for chapter in book.manifest.chapters { #expect(try await lab.entry(chapter.href) == bytes[chapter.href]) }
        #expect(try WebStoryRevisionIDMap.sha256(of: lab.bookURL) == book.revisionSHA256)
        #expect(!lab.committer.hasBackup(for: follow.id))
    }

    @Test func deepCommitRefusesLostHrefsAndKeepsTheBookWhenFinalizeFails() async throws {
        let lab = try Lab()
        defer { lab.remove() }
        let (book, _) = try await lab.installFirstRevision(chapters: ["One", "Two"])
        let follow = followRecord(book: book)
        let directory = lab.scratch.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let builder = try await WebStoryEPUBBuilder(directory: directory, metadata: lab.metadata, identifier: book.manifest.identifier)
        try await builder.append(page: lab.page("One"))
        try await builder.append(page: lab.page("Three"))
        let staged = try await builder.finish()
        await #expect(throws: WebStoryRevisionError.invalidRevision("identity")) {
            _ = try await lab.committer.commitDeep(staged, manifest: builder.manifest, onto: book, backup: follow) { _ in }
        }

        let (valid, manifest, _) = try await lab.deepRevision(of: book, remote: [("Zero", nil), ("One", nil), ("Two", nil)], anchors: [])
        await #expect(throws: WebStoryRevisionError.libraryRejectedRevision) {
            _ = try await lab.committer.commitDeep(valid, manifest: manifest, onto: book, backup: follow) { _ in
                throw WebStoryRevisionError.libraryRejectedRevision
            }
        }
        #expect(try WebStoryRevisionIDMap.sha256(of: lab.bookURL) == book.revisionSHA256)
    }

    @Test func localTextChaptersAppendAsEscapedParagraphs() async throws {
        let lab = try Lab()
        defer { lab.remove() }
        let (book, _) = try await lab.installFirstRevision(chapters: ["One"])
        let follow = followRecord(book: book)
        try WebStoryFollowStore(storage: lab.storage).save([follow])
        let service = WebStoryFollowService(
            storage: lab.storage, isReaderOpen: { false }, importBook: { _ in nil }, refreshLibrary: { [book.bookID] }
        )
        let append = TextBookAppendService(
            storage: lab.storage, updates: service, isReaderOpen: { false }, refreshLibrary: { [book.bookID] },
            libraryBooks: { [TextBookAppendLibraryBook(id: book.bookID, title: "River", author: nil, filePath: lab.bookURL.path)] }
        )
        let draft = try TextBookDraft(text: "First & line\nsame paragraph\n\nSecond", format: .plain, suggestedTitle: "Notes <draft>")
        let targets = await append.targets()
        let target = try #require(targets.first)
        #expect(target.followID == follow.id)
        try await append.append(draft, to: target)
        let updated = try #require(service.follows.first?.book)
        let chapter = try #require(updated.manifest.chapters.last)
        #expect(chapter.isLocal)
        #expect(service.hasBackup(follow.id))
        let xhtml = String(decoding: try #require(try await lab.entry(chapter.href)), as: UTF8.self)
        #expect(xhtml.contains("<p>First &amp; line<br/>same paragraph</p><p>Second</p>"))
        try await append.restoreLatestBackup(of: target)
        #expect(service.follows.first?.book == book)
        #expect(!service.hasBackup(follow.id))
    }

    @Test func unreadHrefsMigrateFromLegacyCountsAndFollowSpineOrder() throws {
        let chapters = ["a", "b", "c"].map { savedChapter($0, text: $0).chapter }
        let book = WebStoryFollowBook(
            bookID: "id", relativePath: "s.epub", revisionSHA256: "x",
            manifest: WebStoryEPUBManifest(identifier: "urn:x", language: "en", chapters: chapters, hasCover: false)
        )
        var follow = followRecord(book: book)
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        var json = try #require(JSONSerialization.jsonObject(with: encoder.encode(follow)) as? [String: Any])
        json["unreadHrefs"] = nil
        json["newChapterCount"] = 2
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        let legacy = try decoder.decode(WebStoryFollow.self, from: JSONSerialization.data(withJSONObject: json))
        #expect(legacy.unreadHrefs == ["OEBPS/Text/b.xhtml", "OEBPS/Text/c.xhtml"])
        #expect(legacy.newChapterCount == 2)

        follow.addUnread(["OEBPS/Text/c.xhtml", "OEBPS/Text/a.xhtml", "OEBPS/Text/gone.xhtml"])
        #expect(follow.unreadHrefs == ["OEBPS/Text/a.xhtml", "OEBPS/Text/c.xhtml"])
        follow.markRead(href: "/OEBPS/Text/c.xhtml#part")
        follow.markRead(href: "Text/a.xhtml")
        #expect(follow.unreadHrefs.isEmpty)
        let roundTrip = try decoder.decode(WebStoryFollow.self, from: encoder.encode(follow))
        #expect(roundTrip == follow)
    }

    @Test func anchorsReadReadiumLocatorsAndRequireAUniqueMatch() {
        let anchor = WebStoryRevisionAnchor(locatorJSON: #"{"href":"Text/a.xhtml","text":{"highlight":"red fox","before":"the quick ","after":" jumps"}}"#)
        #expect(anchor.href == "Text/a.xhtml" && anchor.quote == "red fox")
        #expect(WebStoryAnchorResolver.canReanchor(anchor, in: "the quick red fox jumps but a slow red fox sleeps"))
        #expect(!WebStoryAnchorResolver.canReanchor(WebStoryRevisionAnchor(href: nil, quote: "red fox"), in: "red fox red fox"))
        #expect(!WebStoryAnchorResolver.canReanchor(anchor, in: "a blue fox"))
        #expect(WebStoryRevisionAnchor(locatorJSON: nil, fallbackQuote: "note").quote == "note")
    }

    private func followRecord(book: WebStoryFollowBook) -> WebStoryFollow {
        WebStoryFollow(
            id: UUID(), source: .royalRoad(fictionURL: URL(string: "https://www.royalroad.com/fiction/42/story")!),
            title: "Stars", siteName: "Royal Road", book: book, nextCheckAt: Date(timeIntervalSince1970: 0)
        )
    }

    private func xhtml(_ text: String) -> Data {
        Data("<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>\(text)</p></body></html>".utf8)
    }

    private func savedChapter(_ id: String, text: String) -> (chapter: WebStoryEPUBChapter, data: Data) {
        let data = xhtml(text)
        return (WebStoryEPUBChapter(sourceID: id, title: id.uppercased(), url: nil, path: "Text/\(id).xhtml", sha256: WebStoryRevisionIDMap.sha256(of: data)), data)
    }
}

extension Lab {
    func deepRevision(
        of book: WebStoryFollowBook,
        remote: [(title: String, text: String?)],
        anchors: [WebStoryRevisionAnchor]?
    ) async throws -> (URL, WebStoryEPUBManifest, WebStoryDeepRevisionPlan) {
        let directory = scratch.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let builder = try await WebStoryEPUBBuilder(directory: directory, metadata: metadata, identifier: book.manifest.identifier)
        let old = try await builder.carryResources(from: bookURL, manifest: book.manifest)
        let pages = Dictionary(uniqueKeysWithValues: remote.map { item in
            let page = page(item.title, text: item.text)
            return (page.chapter.id, page)
        })
        let order = remote.map { page($0.title).chapter.id }
        let plan = try WebStoryDeepRevisionPlanner.plan(
            saved: book.manifest.chapters, remote: order, oldData: old, newData: pages.mapValues(builder.chapterData(for:)), anchors: anchors
        )
        let saved = Dictionary(uniqueKeysWithValues: book.manifest.chapters.map { ($0.sourceID, $0) })
        for step in plan.steps {
            let page = pages[step.sourceID]!
            switch step.action {
            case .keep, .protect: try await builder.write(saved[step.sourceID]!, data: old[step.sourceID]!)
            case .replace:
                let chapter = saved[step.sourceID]!
                try await builder.write(
                    WebStoryEPUBChapter(sourceID: chapter.sourceID, title: page.title, url: page.url, path: chapter.path, sha256: ""),
                    data: builder.chapterData(for: page)
                )
            case .insert: try await builder.append(page: page)
            }
        }
        return (try await builder.finish(), builder.manifest, plan)
    }
}
