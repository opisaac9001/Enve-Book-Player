#if !os(tvOS)
import Foundation
import ReadiumZIPFoundation

nonisolated enum TextBookAppendError: LocalizedError, Equatable {
    case notEnveBook
    case followed
    case noBackup

    var errorDescription: String? {
        switch self {
        case .notEnveBook: "Only text books created by Enve can have chapters added."
        case .followed: "This book follows a web story. New chapters are added when the story updates."
        case .noBackup: "There's no earlier copy of this book to restore."
        }
    }
}

nonisolated struct TextBookAppendLibraryBook: Sendable {
    let id: String
    let title: String
    let author: String?
    let filePath: String
}

nonisolated struct TextBookAppendTarget: Identifiable, Hashable, Sendable {
    let bookID: String
    let title: String
    let author: String?
    let relativePath: String
    let chapterCount: Int
    var followID: UUID?

    var id: String { bookID }
}

nonisolated struct EnveTextEPUB: Sendable {
    let metadata: WebStoryEPUBMetadata
    let manifest: WebStoryEPUBManifest

    private static let fixedEntries: Set<String> = [
        "mimetype", "META-INF/container.xml", "OEBPS/style.css", "OEBPS/content.opf", "OEBPS/nav.xhtml", "OEBPS/toc.ncx",
    ]
    private static let optionalEntries: Set<String> = ["OEBPS/cover.jpg", "OEBPS/links.xhtml"]
    private static let maxEntries = 20_000

    static func read(_ url: URL, hashingChapters: Bool = true) async throws -> EnveTextEPUB {
        let archive = try await Archive(url: url, accessMode: .read)
        let entries = try await archive.entries()
        guard entries.count <= maxEntries else { throw TextBookAppendError.notEnveBook }
        var paths: Set<String> = []
        for entry in entries where entry.type != .directory {
            guard entry.type == .file, paths.insert(entry.path).inserted,
                fixedEntries.contains(entry.path) || optionalEntries.contains(entry.path)
                    || isChapterPath(entry.path) || WebStoryEPUBBuilder.isImagePath(entry.path)
            else { throw TextBookAppendError.notEnveBook }
        }
        guard paths.isSuperset(of: fixedEntries) else { throw TextBookAppendError.notEnveBook }

        let package = PackageParser()
        let opf = XMLParser(data: try await EpubArchive.entryData("OEBPS/content.opf", from: archive))
        opf.shouldResolveExternalEntities = false
        opf.delegate = package
        guard opf.parse(), package.uniqueIdentifier == "uid", let identifier = package.identifier, identifier.hasPrefix("urn:uuid:"),
            let title = package.fields["title"], let language = package.fields["language"]
        else { throw TextBookAppendError.notEnveBook }
        let spine = try package.spine.map { idref in
            guard let href = package.items[idref], isChapterPath("OEBPS/\(href)") else { throw TextBookAppendError.notEnveBook }
            return href
        }
        let resources = paths.filter { $0.hasPrefix("OEBPS/") && $0 != "OEBPS/content.opf" }
        guard !spine.isEmpty, Set(spine).count == spine.count,
            Set(package.items.values.map { "OEBPS/\($0)" }) == resources,
            Set(spine.map { "OEBPS/\($0)" }) == paths.filter(isChapterPath)
        else { throw TextBookAppendError.notEnveBook }

        let nav = NavParser()
        let navParser = XMLParser(data: try await EpubArchive.entryData("OEBPS/nav.xhtml", from: archive))
        navParser.shouldResolveExternalEntities = false
        navParser.delegate = nav
        let references = paths.contains("OEBPS/links.xhtml") ? ["links.xhtml"] : []
        guard navParser.parse(), nav.links.map(\.href) == spine + references else { throw TextBookAppendError.notEnveBook }

        var chapters: [WebStoryEPUBChapter] = []
        for (index, href) in spine.enumerated() {
            try Task.checkCancellation()
            let sha = hashingChapters ? WebStoryRevisionIDMap.sha256(of: try await EpubArchive.entryData("OEBPS/\(href)", from: archive)) : ""
            chapters.append(WebStoryEPUBChapter(sourceID: "text:\(index)", title: nav.links[index].title, url: nil, path: href, sha256: sha))
        }
        let author = package.fields["creator"]
        return EnveTextEPUB(
            metadata: WebStoryEPUBMetadata(
                title: title, author: author, sourceURL: package.fields["source"].flatMap(URL.init(string:)),
                description: package.fields["description"] ?? "", language: language
            ),
            manifest: WebStoryEPUBManifest(identifier: identifier, language: language, chapters: chapters, hasCover: paths.contains("OEBPS/cover.jpg"))
        )
    }

    static func isChapterPath(_ path: String) -> Bool {
        path.wholeMatch(of: /OEBPS\/Text\/chapter-[1-9][0-9]{0,5}\.xhtml/) != nil
    }

    private nonisolated final class PackageParser: NSObject, XMLParserDelegate {
        var uniqueIdentifier: String?
        var identifier: String?
        var fields: [String: String] = [:]
        var items: [String: String] = [:]
        var spine: [String] = []
        private var field: String?
        private var isIdentifier = false
        private var text = ""

        func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName: String?, attributes: [String: String] = [:]) {
            switch elementName {
            case "package": uniqueIdentifier = attributes["unique-identifier"]
            case "item": if let id = attributes["id"], let href = attributes["href"] { items[id] = href }
            case "itemref": if let idref = attributes["idref"] { spine.append(idref) }
            case "dc:identifier":
                isIdentifier = attributes["id"] == "uid"
                text = ""
            case "dc:title", "dc:creator", "dc:language", "dc:source", "dc:description":
                field = String(elementName.dropFirst(3))
                text = ""
            default: break
            }
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) { text += string }

        func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName: String?) {
            if elementName == "dc:identifier", isIdentifier {
                identifier = text
                isIdentifier = false
            } else if let field, elementName == "dc:\(field)" {
                if fields[field] == nil { fields[field] = text }
                self.field = nil
            }
        }
    }

    private nonisolated final class NavParser: NSObject, XMLParserDelegate {
        var links: [(href: String, title: String)] = []
        private var href: String?
        private var text = ""

        func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName: String?, attributes: [String: String] = [:]) {
            guard elementName == "a" else { return }
            href = attributes["href"]
            text = ""
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) { if href != nil { text += string } }

        func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName: String?) {
            guard elementName == "a", let href else { return }
            links.append((href, text))
            self.href = nil
        }
    }
}

nonisolated struct TextBookAppendBackups: Sendable {
    static let kept = 3
    let root: URL

    init(storage: ProfileStorageLocations) {
        root = storage.applicationSupportDirectory.appendingPathComponent("Enve/TextAppendBackups", isDirectory: true)
    }

    func list(relativePath: String) -> [URL] {
        let files = (try? FileManager.default.contentsOfDirectory(at: directory(for: relativePath), includingPropertiesForKeys: nil)) ?? []
        return files.filter { $0.pathExtension == "epub" }.sorted { $0.lastPathComponent > $1.lastPathComponent }
    }

    func save(_ file: URL, relativePath: String) throws -> URL {
        let directory = directory(for: relativePath)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let stamp = Int(Date().timeIntervalSince1970 * 1000)
        let backup = directory.appendingPathComponent(String(format: "%015d-%@.epub", stamp, String(UUID().uuidString.prefix(8))))
        try FileManager.default.copyItem(at: file, to: backup)
        for stale in list(relativePath: relativePath).dropFirst(Self.kept) { try? FileManager.default.removeItem(at: stale) }
        return backup
    }

    private func directory(for relativePath: String) -> URL {
        root.appendingPathComponent(relativePath, isDirectory: true)
    }
}

@MainActor
final class TextBookAppendService {
    private let committer: WebStoryRevisionCommitter
    private let follows: WebStoryFollowStore
    private let refreshLibrary: () async throws -> Set<String>
    private let libraryBooks: () -> [TextBookAppendLibraryBook]
    private let updates: WebStoryFollowService?
    private let queue = PerBookSerialQueue()
    let backups: TextBookAppendBackups

    init(
        storage: ProfileStorageLocations,
        updates: WebStoryFollowService? = nil,
        isReaderOpen: @escaping () -> Bool,
        refreshLibrary: @escaping () async throws -> Set<String>,
        libraryBooks: @escaping () -> [TextBookAppendLibraryBook]
    ) {
        committer = WebStoryRevisionCommitter(storage: storage, isReaderOpen: isReaderOpen)
        follows = WebStoryFollowStore(storage: storage)
        backups = TextBookAppendBackups(storage: storage)
        self.updates = updates
        self.refreshLibrary = refreshLibrary
        self.libraryBooks = libraryBooks
    }

    static func live(_ session: ProfileSession) -> TextBookAppendService {
        TextBookAppendService(
            storage: session.storage,
            updates: session.engine.sources.webFollows,
            isReaderOpen: { [weak session] in
                guard let session, !session.isRetired else { return true }
                return session.sync.isEbookReaderOpen
            },
            refreshLibrary: { [weak session] in
                guard let session, !session.isRetired else { throw CancellationError() }
                _ = try await session.engine.sources.scanDragDropLibrary()
                guard !session.isRetired else { throw CancellationError() }
                return Set(session.engine.sources.dragDropBooks().map(\.id))
            },
            libraryBooks: { [weak session] in
                guard let session, !session.isRetired else { return [] }
                return session.localLibrary.loadBooks(libraryId: LocalLibraryService.fileSharingLibraryId).map {
                    TextBookAppendLibraryBook(id: $0.id, title: $0.displayTitle, author: $0.displayAuthor, filePath: $0.filePath)
                }
            }
        )
    }

    func targets() async -> [TextBookAppendTarget] {
        let followed = followedPaths()
        var targets: [TextBookAppendTarget] = []
        for book in libraryBooks() {
            let name = URL(fileURLWithPath: book.filePath).lastPathComponent
            if let follow = updates?.follows.first(where: { $0.book?.bookID == book.id }),
               let linked = follow.book, linked.relativePath == name {
                targets.append(TextBookAppendTarget(
                    bookID: book.id, title: book.title, author: book.author, relativePath: name,
                    chapterCount: linked.manifest.chapters.count, followID: follow.id
                ))
                continue
            }
            guard !followed.contains(name), let file = try? committer.revisionIDs.fileURL(forRelativePath: name),
                FileManager.default.fileExists(atPath: file.path),
                let epub = try? await EnveTextEPUB.read(file, hashingChapters: false)
            else { continue }
            targets.append(TextBookAppendTarget(
                bookID: book.id, title: book.title, author: book.author, relativePath: name, chapterCount: epub.manifest.chapters.count
            ))
        }
        return targets.sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }
    }

    @discardableResult
    func append(_ draft: TextBookDraft, to target: TextBookAppendTarget) async throws -> Int {
        let chapters = draft.includedChapters
        guard !chapters.isEmpty else { throw TextBookImportError.empty }
        guard !chapters.contains(where: \.needsSanitizing) else { throw TextBookImportError.unsanitized }
        guard !committer.isReaderOpen() else { throw WebStoryRevisionError.readerOpen }
        if let id = target.followID, let updates {
            try await updates.appendLocalChapters(draft, to: id)
            return chapters.count
        }
        try await serialized(bookID: target.bookID) { [self] in
            let file = try verifiedFile(for: target)
            let epub = try await EnveTextEPUB.read(file)
            let book = try committer.adopt(fileAt: file, manifest: epub.manifest)
            guard book.bookID == target.bookID else { throw WebStoryRevisionError.localFileChanged }

            let directory = FileManager.default.temporaryDirectory.appendingPathComponent("TextAppend-\(UUID().uuidString)", isDirectory: true)
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: directory) }
            let builder = try await WebStoryEPUBBuilder(
                directory: directory, metadata: epub.metadata, identifier: epub.manifest.identifier, saveImages: draft.saveImages
            )
            try await builder.carry(from: file, manifest: epub.manifest)
            for chapter in chapters {
                try Task.checkCancellation()
                let title = chapter.title.trimmingCharacters(in: .whitespacesAndNewlines)
                try await builder.append(
                    title: title.isEmpty ? "Chapter \(builder.chapters.count + 1)" : title, bodyXHTML: draft.xhtml(for: chapter),
                    language: epub.manifest.language, sourceID: "manual:\(UUID().uuidString)", url: nil
                )
            }
            let staged = try await builder.finish()
            let backup = try backups.save(file, relativePath: target.relativePath)
            do {
                _ = try await committer.commit(staged, manifest: builder.manifest, onto: book) { [self] updated in
                    guard try await refreshLibrary().contains(updated.bookID) else { throw WebStoryRevisionError.libraryRejectedRevision }
                }
            } catch {
                try? FileManager.default.removeItem(at: backup)
                if !committer.isReaderOpen() { _ = try? await refreshLibrary() }
                throw error
            }
        }
        return chapters.count
    }

    func restoreLatestBackup(of target: TextBookAppendTarget) async throws {
        guard !committer.isReaderOpen() else { throw WebStoryRevisionError.readerOpen }
        if let id = target.followID, let updates {
            guard await updates.restoreBackup(id) else { throw StoryLocationError.missing }
            return
        }
        try await serialized(bookID: target.bookID) { [self] in
            guard let backup = backups.list(relativePath: target.relativePath).first else { throw TextBookAppendError.noBackup }
            let file = try verifiedFile(for: target)
            let savedBook = try await EnveTextEPUB.read(backup)
            try updates?.validateTextRestore(bookID: target.bookID, chapters: savedBook.manifest.chapters)
            let currentSHA = try WebStoryRevisionIDMap.sha256(of: file)
            let backupSHA = try WebStoryRevisionIDMap.sha256(of: backup)
            let ids = committer.revisionIDs

            let workspace = committer.stagingRoot.appendingPathComponent(UUID().uuidString, isDirectory: true)
            try FileManager.default.createDirectory(at: workspace, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: workspace) }
            let replacement = workspace.appendingPathComponent("restore.epub")
            let previous = workspace.appendingPathComponent("previous.epub")
            try FileManager.default.copyItem(at: backup, to: replacement)
            try FileManager.default.copyItem(at: file, to: previous)

            try ids.record(relativePath: target.relativePath, originalID: target.bookID, revisions: [currentSHA, backupSHA])
            do {
                guard !committer.isReaderOpen() else { throw WebStoryRevisionError.readerOpen }
                _ = try FileManager.default.replaceItemAt(file, withItemAt: replacement)
                try? FileManager.default.removeItem(atPath: LocalBookFile.sidecarPath(for: file.path))
                try ids.record(relativePath: target.relativePath, originalID: target.bookID, revisions: [backupSHA])
                guard try await refreshLibrary().contains(target.bookID) else { throw WebStoryRevisionError.libraryRejectedRevision }
            } catch {
                if (try? WebStoryRevisionIDMap.sha256(of: file)) != currentSHA {
                    _ = try? FileManager.default.replaceItemAt(file, withItemAt: previous)
                }
                try? ids.record(relativePath: target.relativePath, originalID: target.bookID, revisions: [currentSHA])
                if !committer.isReaderOpen() { _ = try? await refreshLibrary() }
                throw error
            }
            try? FileManager.default.removeItem(at: backup)
        }
    }

    private func verifiedFile(for target: TextBookAppendTarget) throws -> URL {
        guard !followedPaths().contains(target.relativePath) else { throw TextBookAppendError.followed }
        let file = try committer.revisionIDs.fileURL(forRelativePath: target.relativePath)
        guard FileManager.default.fileExists(atPath: file.path) else { throw WebStoryRevisionError.invalidLocalFile }
        let sha = try WebStoryRevisionIDMap.sha256(of: file)
        let id = committer.revisionIDs.originalID(forFileAt: file, sha256: sha) ?? "\(LocalLibraryService.fileSharingLibraryId):\(sha)"
        guard id == target.bookID else { throw WebStoryRevisionError.localFileChanged }
        return file
    }

    private func followedPaths() -> Set<String> {
        Set(follows.load().compactMap { $0.book?.relativePath })
    }

    private func serialized(bookID: String, _ operation: @escaping () async throws -> Void) async throws {
        var failure: (any Error)?
        await queue.enqueue(bookId: bookID, cancelWithCaller: true) {
            do { try await operation() } catch { failure = error }
        }
        if let failure { throw failure }
    }
}
#endif
