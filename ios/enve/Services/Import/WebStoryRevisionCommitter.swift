#if !os(tvOS)
import Foundation

@MainActor
struct WebStoryRevisionCommitter {
    let revisionIDs: WebStoryRevisionIDMap
    let stagingRoot: URL
    let backupRoot: URL
    let isReaderOpen: () -> Bool

    init(storage: ProfileStorageLocations, isReaderOpen: @escaping () -> Bool) {
        revisionIDs = WebStoryRevisionIDMap(storage: storage)
        stagingRoot = storage.applicationSupportDirectory.appendingPathComponent("Enve/WebStoryStaging", isDirectory: true)
        backupRoot = storage.applicationSupportDirectory.appendingPathComponent("Enve/WebStoryBackups", isDirectory: true)
        self.isReaderOpen = isReaderOpen
    }

    func adopt(fileAt url: URL, manifest: WebStoryEPUBManifest) throws -> WebStoryFollowBook {
        guard let relativePath = revisionIDs.relativePath(of: url) else { throw WebStoryRevisionError.invalidLocalFile }
        let sha = try WebStoryRevisionIDMap.sha256(of: url)
        let bookID = revisionIDs.originalID(forFileAt: url, sha256: sha) ?? "\(LocalLibraryService.fileSharingLibraryId):\(sha)"
        try revisionIDs.record(relativePath: relativePath, originalID: bookID, revisions: [sha])
        return WebStoryFollowBook(bookID: bookID, relativePath: relativePath, revisionSHA256: sha, manifest: manifest)
    }

    func commit(
        _ staged: URL,
        manifest: WebStoryEPUBManifest,
        onto book: WebStoryFollowBook,
        backup: WebStoryFollow? = nil,
        finalize: (WebStoryFollowBook) async throws -> Void
    ) async throws -> WebStoryFollowBook {
        let saved = book.manifest.chapters
        guard manifest.identifier == book.manifest.identifier, manifest.chapters.count > saved.count,
            Array(manifest.chapters.prefix(saved.count)) == saved
        else { throw WebStoryRevisionError.invalidRevision("prefix") }
        return try await swap(staged, manifest: manifest, onto: book, backup: backup, finalize: finalize)
    }

    func commitDeep(
        _ staged: URL,
        manifest: WebStoryEPUBManifest,
        onto book: WebStoryFollowBook,
        backup follow: WebStoryFollow,
        finalize: (WebStoryFollowBook) async throws -> Void
    ) async throws -> WebStoryFollowBook {
        let newByHref = Dictionary(manifest.chapters.map { ($0.href, $0.sourceID) }, uniquingKeysWith: { first, _ in first })
        guard manifest.identifier == book.manifest.identifier, newByHref.count == manifest.chapters.count,
            Set(manifest.chapters.map(\.sourceID)).count == manifest.chapters.count,
            book.manifest.chapters.allSatisfy({ newByHref[$0.href] == $0.sourceID })
        else { throw WebStoryRevisionError.invalidRevision("identity") }
        return try await swap(staged, manifest: manifest, onto: book, backup: follow, finalize: finalize)
    }

    func backupDirectory(for id: UUID) -> URL {
        backupRoot.appendingPathComponent(id.uuidString, isDirectory: true)
    }

    func hasBackup(for id: UUID) -> Bool {
        let directory = backupDirectory(for: id)
        return FileManager.default.fileExists(atPath: directory.appendingPathComponent(Self.backupEPUB).path)
            && FileManager.default.fileExists(atPath: directory.appendingPathComponent(Self.backupFollow).path)
    }

    func backedUpFollow(for id: UUID) throws -> WebStoryFollow {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        return try decoder.decode(WebStoryFollow.self, from: Data(contentsOf: backupDirectory(for: id).appendingPathComponent(Self.backupFollow)))
    }

    func restore(
        _ id: UUID,
        current book: WebStoryFollowBook,
        finalize: (WebStoryFollowBook) async throws -> Void
    ) async throws -> WebStoryFollow {
        let directory = backupDirectory(for: id)
        let previous = try backedUpFollow(for: id)
        guard let restored = previous.book, restored.bookID == book.bookID, restored.relativePath == book.relativePath,
            try WebStoryRevisionIDMap.sha256(of: directory.appendingPathComponent(Self.backupEPUB)) == restored.revisionSHA256
        else { throw WebStoryRevisionError.invalidRevision("backup") }
        let staged = stagingRoot.appendingPathComponent("restore-\(UUID().uuidString).epub")
        try FileManager.default.createDirectory(at: stagingRoot, withIntermediateDirectories: true)
        try FileManager.default.copyItem(at: directory.appendingPathComponent(Self.backupEPUB), to: staged)
        defer { try? FileManager.default.removeItem(at: staged) }
        _ = try await swap(staged, manifest: restored.manifest, onto: book, backup: nil, finalize: finalize)
        try? FileManager.default.removeItem(at: directory)
        return previous
    }

    private static let backupEPUB = "previous.epub"
    private static let backupFollow = "follow.json"

    private func writeBackup(of target: URL, follow: WebStoryFollow) throws {
        let directory = backupDirectory(for: follow.id)
        let pending = backupRoot.appendingPathComponent(".\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: pending, withIntermediateDirectories: true)
        do {
            try FileManager.default.copyItem(at: target, to: pending.appendingPathComponent(Self.backupEPUB))
            let sidecar = URL(fileURLWithPath: LocalBookFile.sidecarPath(for: target.path))
            if FileManager.default.fileExists(atPath: sidecar.path) {
                try FileManager.default.copyItem(at: sidecar, to: pending.appendingPathComponent("previous.sidecar.json"))
            }
            let encoder = JSONEncoder()
            encoder.dateEncodingStrategy = .iso8601
            try encoder.encode(follow).write(to: pending.appendingPathComponent(Self.backupFollow), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            if FileManager.default.fileExists(atPath: directory.path) {
                _ = try FileManager.default.replaceItemAt(directory, withItemAt: pending)
            } else {
                try FileManager.default.moveItem(at: pending, to: directory)
            }
        } catch {
            try? FileManager.default.removeItem(at: pending)
            throw error
        }
    }

    private func swap(
        _ staged: URL,
        manifest: WebStoryEPUBManifest,
        onto book: WebStoryFollowBook,
        backup follow: WebStoryFollow?,
        finalize: (WebStoryFollowBook) async throws -> Void
    ) async throws -> WebStoryFollowBook {
        guard !isReaderOpen() else { throw WebStoryRevisionError.readerOpen }
        let target = try revisionIDs.fileURL(forRelativePath: book.relativePath)
        guard FileManager.default.fileExists(atPath: target.path) else { throw WebStoryRevisionError.invalidLocalFile }
        let currentSHA = try WebStoryRevisionIDMap.sha256(of: target)
        guard currentSHA == book.revisionSHA256 else { throw WebStoryRevisionError.localFileChanged }
        try await WebStoryRevisionValidator.validate(staged, manifest: manifest)
        if let follow { try writeBackup(of: target, follow: follow) }
        let newSHA = try WebStoryRevisionIDMap.sha256(of: staged)

        let workspace = stagingRoot.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: workspace, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: workspace) }
        let replacement = workspace.appendingPathComponent("revision.epub")
        let previous = workspace.appendingPathComponent("previous.epub")
        try FileManager.default.copyItem(at: staged, to: replacement)
        try FileManager.default.copyItem(at: target, to: previous)
        let sidecar = URL(fileURLWithPath: LocalBookFile.sidecarPath(for: target.path))
        let previousSidecar = workspace.appendingPathComponent("previous.sidecar.json")
        let hadSidecar = FileManager.default.fileExists(atPath: sidecar.path)

        // Both digests resolve to the original ID while the swap is in flight, so a crash can't orphan annotations.
        try Task.checkCancellation()
        guard try WebStoryRevisionIDMap.sha256(of: target) == currentSHA else { throw WebStoryRevisionError.localFileChanged }
        try revisionIDs.record(relativePath: book.relativePath, originalID: book.bookID, revisions: [currentSHA, newSHA])
        do {
            guard !isReaderOpen() else { throw WebStoryRevisionError.readerOpen }
            _ = try FileManager.default.replaceItemAt(target, withItemAt: replacement)
        } catch {
            try? revisionIDs.record(relativePath: book.relativePath, originalID: book.bookID, revisions: [currentSHA])
            throw error
        }

        var updated = book
        updated.revisionSHA256 = newSHA
        updated.manifest = manifest
        do {
            // The next scan regenerates the sidecar for the new revision.
            if hadSidecar { try FileManager.default.moveItem(at: sidecar, to: previousSidecar) }
            guard try WebStoryRevisionIDMap.sha256(of: target) == newSHA else { throw WebStoryRevisionError.invalidRevision("swap") }
            try revisionIDs.record(relativePath: book.relativePath, originalID: book.bookID, revisions: [newSHA])
            try await finalize(updated)
            return updated
        } catch {
            _ = try? FileManager.default.replaceItemAt(target, withItemAt: previous)
            if hadSidecar {
                try? FileManager.default.removeItem(at: sidecar)
                try? FileManager.default.moveItem(at: previousSidecar, to: sidecar)
            }
            try? revisionIDs.record(relativePath: book.relativePath, originalID: book.bookID, revisions: [currentSHA])
            throw error
        }
    }
}

nonisolated enum WebStoryRevisionValidator {
    static func validate(_ url: URL, manifest: WebStoryEPUBManifest) async throws {
        let handle = try FileHandle(forReadingFrom: url)
        let header = try handle.read(upToCount: 38) ?? Data()
        try handle.close()
        guard header.count == 38, header.prefix(4) == Data([0x50, 0x4B, 0x03, 0x04]),
            header[8] == 0, header[9] == 0, header.subdata(in: 30..<38) == Data("mimetype".utf8)
        else { throw WebStoryRevisionError.invalidRevision("mimetype") }

        let epub = try await EpubArchive(url: url)
        guard epub.package.spine.map(\.href) == manifest.chapters.map(\.href) else {
            throw WebStoryRevisionError.invalidRevision("spine")
        }
        let opf = try await EpubArchive.entryData("OEBPS/content.opf", from: epub.archive)
        guard XMLParser(data: opf).parse(),
            String(decoding: opf, as: UTF8.self).contains("<dc:identifier id=\"uid\">\(WebStoryXML.escape(manifest.identifier))</dc:identifier>")
        else { throw WebStoryRevisionError.invalidRevision("identifier") }
        for chapter in manifest.chapters {
            try Task.checkCancellation()
            let data = try await EpubArchive.entryData(chapter.href, from: epub.archive)
            guard WebStoryRevisionIDMap.sha256(of: data) == chapter.sha256, XMLParser(data: data).parse() else {
                throw WebStoryRevisionError.invalidRevision(chapter.href)
            }
        }
    }
}
#endif
