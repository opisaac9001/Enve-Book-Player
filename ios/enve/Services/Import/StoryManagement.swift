#if os(iOS)
import Foundation
import Observation

nonisolated struct StoryStorageEntry: Identifiable, Equatable, Sendable {
    let id: String
    let title: String
    let bytes: Int64
    let chapters: Int
    let marks: Int
    let sharedChapters: Int
    let duplicateOf: String?
    let canReclaim: Bool
}

nonisolated struct StoryRecoveryPoint: Equatable, Sendable {
    let data: Data
    let summary: String
    let date: Date?
}

nonisolated struct WebArticleRefreshCheck: Equatable, Sendable {
    let story: PortableStory
    let outcome: WebArticleRefresh.Outcome
}

nonisolated enum StoryManagementError: LocalizedError {
    case unavailable, unsafeDuplicate

    var errorDescription: String? {
        switch self {
        case .unavailable: "This story is no longer in the library. Refresh and try again."
        case .unsafeDuplicate: "This copy has reading data the other copy doesn't, so it was kept."
        }
    }
}

@MainActor
@Observable
final class StoryManagement {
    private(set) var stories: [PortableStory] = []
    private(set) var storage: [StoryStorageEntry] = []
    private(set) var recovery: StoryRecoveryPoint?
    private(set) var archivedIDs: Set<String> = []
    private(set) var isLoaded = false

    private let session: ProfileSession
    @ObservationIgnored private var bookIDs: [String: String] = [:]

    init(session: ProfileSession) {
        self.session = session
    }

    private var previousURL: URL {
        session.storage.applicationSupportDirectory.appendingPathComponent("Enve/StoryTransfer/previous.json")
    }

    func load() async throws {
        let transfer = StoryTransfer(session: session)
        let data = try await transfer.export()
        let archive = try await Task.detached { try StoryArchiveCodec.decode(data) }.value
        let entries = StoryBookTransferMap(storage: session.storage).load()
        let paths = WebStoryRevisionIDMap(storage: session.storage)
        var ids: [String: String] = [:]
        var sizes: [String: Int64] = [:]
        for entry in entries where archive.books.contains(where: { $0.id == entry.storyID }) {
            ids[entry.storyID] = entry.bookID
            let file = try? paths.fileURL(forRelativePath: entry.relativePath)
            sizes[entry.storyID] = file.flatMap { (try? FileManager.default.attributesOfItem(atPath: $0.path)[.size] as? NSNumber)?.int64Value } ?? 0
        }
        bookIDs = ids
        stories = archive.books
        archivedIDs = transfer.archivedIDs()
        storage = Self.analyze(archive.books, sizes: sizes)
        recovery = try await loadRecovery()
        isLoaded = true
    }

    nonisolated static func analyze(_ books: [PortableStory], sizes: [String: Int64]) -> [StoryStorageEntry] {
        let digests = books.map(StoryVolume.contentDigest)
        let chapterSets = books.map { Set(StoryVolume.chapterDigests($0)) }
        var keepers: [String: Int] = [:]
        for (index, book) in books.enumerated() {
            guard let current = keepers[digests[index]] else { keepers[digests[index]] = index; continue }
            let other = books[current]
            // Prefer the followed copy, then the one with more reading data, so the reclaimable copy is the redundant one.
            if (book.follow == nil ? 0 : 1, book.marks.count) > (other.follow == nil ? 0 : 1, other.marks.count) { keepers[digests[index]] = index }
        }
        return books.enumerated().map { index, book in
            let keeper = keepers[digests[index]].flatMap { $0 == index ? nil : books[$0] }
            let shared = StoryVolume.chapterDigests(book).filter { digest in
                chapterSets.indices.contains { $0 != index && chapterSets[$0].contains(digest) }
            }.count
            return StoryStorageEntry(
                id: book.id, title: book.title, bytes: sizes[book.id] ?? 0, chapters: book.chapters.count,
                marks: book.marks.filter { $0.kind != "progress" }.count, sharedChapters: shared,
                duplicateOf: keeper?.title, canReclaim: keeper.map { StoryVolume.isCovered(book, by: $0) } ?? false
            )
        }
    }

    func merge(_ ids: [String], title: String, cleanup: StoryVolumeCleanup) async throws -> String {
        let sources = try ids.map { try source($0) }
        let result = StoryVolume.clean(try StoryVolume.merge(sources, title: title), cleanup)
        return try await create([result])
    }

    func split(_ id: String, starts: [Int], titles: [String], cleanup: StoryVolumeCleanup) async throws -> String {
        let parts = try StoryVolume.split(try source(id), starts: starts, titles: titles)
        return try await create(parts.map { StoryVolume.clean($0, cleanup) })
    }

    func editedCopy(_ id: String, title: String, author: String, cover: Data?, cleanup: StoryVolumeCleanup) async throws -> String {
        let original = try source(id)
        let copy = try StoryVolume.copy(original, title: title, author: author, cover: cover?.base64EncodedString() ?? original.cover)
        return try await create([StoryVolume.clean(copy, cleanup)])
    }

    func epub(_ id: String) async throws -> Data {
        let story = try source(id)
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("StoryManagement-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let language = Locale.current.language.languageCode?.identifier ?? "en"
        let builder = try await WebStoryEPUBBuilder(
            directory: directory,
            metadata: WebStoryEPUBMetadata(
                title: story.title, author: story.author.isEmpty ? nil : story.author,
                sourceURL: story.source.flatMap(StoryBookTransferIDs.webURL), description: "", language: language
            ),
            identifier: StoryBookTransferIDs.identifier(for: story.id)
        )
        for chapter in story.chapters {
            try Task.checkCancellation()
            try await builder.append(
                title: chapter.title, bodyXHTML: TextBookXHTML.plain(chapter.text), language: language,
                sourceID: WebStoryEPUBChapter.localSourcePrefix + UUID().uuidString,
                url: chapter.url.flatMap(StoryBookTransferIDs.webURL)
            )
        }
        if let cover = story.cover.flatMap({ Data(base64Encoded: $0) }) { try await builder.setCover(imageData: cover) }
        let file = try await builder.finish()
        return try await Task.detached { try Data(contentsOf: file) }.value
    }

    func setArchived(_ archived: Bool, id: String) async throws -> String {
        let story = try source(id)
        try await StoryTransfer(session: session).setArchived(archived, id: id)
        if archived { archivedIDs.insert(id) } else { archivedIDs.remove(id) }
        return archived
            ? "Archived “\(story.title)”. Its book and reading data are kept."
            : "Moved “\(story.title)” back to active stories."
    }

    func refreshSource(_ id: String) -> URL? {
        guard let story = stories.first(where: { $0.id == id }) else { return nil }
        return WebArticleRefresh.sourceURL(story)
    }

    func checkArticle(_ id: String, using service: WebStoryImportService) async throws -> WebArticleRefreshCheck {
        let story = try source(id)
        guard let url = WebArticleRefresh.sourceURL(story) else { throw StoryManagementError.unavailable }
        let preview = try await service.preview(url: url)
        guard !preview.isDirectFile, !preview.isStoryIndex, preview.followSource == nil, preview.chapters.count == 1 else {
            return WebArticleRefreshCheck(story: story, outcome: .rewritten)
        }
        let page = try await service.chapterPage(preview.chapters[0], isFirst: true)
        let fetched = await Task.detached { WebArticleRefresh.text(articleHTML: page.html) }.value
        return WebArticleRefreshCheck(story: story, outcome: WebArticleRefresh.plan(story, fetched: fetched, url: page.url))
    }

    func applyArticle(_ check: WebArticleRefreshCheck) async throws -> String {
        guard case .append(let section) = check.outcome else { throw StoryManagementError.unavailable }
        let now = Int64((Date().timeIntervalSince1970 * 1000).rounded())
        try await StoryTransfer(session: session).replace(check.story, with: WebArticleRefresh.appending(section, to: check.story, now: now))
        try await load()
        return "Added “\(section.title)” to “\(check.story.title)”. Earlier text and reading data were kept."
    }

    func restoreRecovery() async throws -> String {
        guard let recovery else { throw StoryManagementError.unavailable }
        let result = try await StoryTransfer(session: session).restore(recovery.data)
        try await load()
        return result
    }

    func reclaim(_ id: String) async throws {
        guard let entry = storage.first(where: { $0.id == id }), entry.canReclaim else { throw StoryManagementError.unsafeDuplicate }
        guard !session.sync.isEbookReaderOpen else { throw WebStoryRevisionError.readerOpen }
        // Re-read the library so the coverage check runs against the current reading data, not the loaded snapshot.
        try await load()
        guard storage.first(where: { $0.id == id })?.canReclaim == true else { throw StoryManagementError.unsafeDuplicate }
        guard let bookID = bookIDs[id], let book = await session.bookStore.book(byBookId: bookID), book.source == .local else {
            throw StoryManagementError.unavailable
        }
        session.engine.library.permanentlyDelete(book)
        stories.removeAll { $0.id == id }
        storage = Self.analyze(stories, sizes: Dictionary(uniqueKeysWithValues: storage.map { ($0.id, $0.bytes) }))
    }

    private func create(_ results: [StoryVolumeResult]) async throws -> String {
        let archive = StoryArchive(format: "enve-stories", version: 1, device: "story-management", books: results.map(\.story), rules: [])
        let data = try await Task.detached { try StoryArchiveCodec.encode(archive) }.value
        _ = try await StoryTransfer(session: session).restore(data)
        try await load()
        let protected = results.flatMap(\.protectedChapters)
        let created = results.count == 1 ? "Created “\(results[0].story.title)”." : "Created \(results.count) new books."
        guard !protected.isEmpty else { return created + " The originals were kept." }
        return created + " Cleanup skipped \(protected.count) chapter\(protected.count == 1 ? "" : "s") with saved passages that would move. The originals were kept."
    }

    private func source(_ id: String) throws -> PortableStory {
        guard let story = stories.first(where: { $0.id == id }) else { throw StoryManagementError.unavailable }
        return story
    }

    private func loadRecovery() async throws -> StoryRecoveryPoint? {
        let url = previousURL
        guard FileManager.default.fileExists(atPath: url.path) else { return nil }
        return try await Task.detached {
            let date = try? url.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate
            let data = try Data(contentsOf: url)
            return StoryRecoveryPoint(data: data, summary: try StoryTransfer.preview(data), date: date)
        }.value
    }
}
#endif
