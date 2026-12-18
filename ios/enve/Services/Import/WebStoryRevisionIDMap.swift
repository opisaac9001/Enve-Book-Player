#if !os(tvOS)
import CryptoKit
import Foundation

nonisolated struct WebStoryRevisionIDMap: Sendable {
    nonisolated struct Entry: Codable, Equatable, Sendable {
        let originalID: String
        var revisions: [String]
    }

    let fileURL: URL
    let ebooksRoot: URL

    init(storage: ProfileStorageLocations) {
        fileURL = storage.applicationSupportDirectory.appendingPathComponent("Enve/WebStoryRevisionIDs.json")
        ebooksRoot = storage.documentsDirectory.appendingPathComponent("Ebooks/local", isDirectory: true)
    }

    func entries() -> [String: Entry] {
        guard let data = try? Data(contentsOf: fileURL),
            let entries = try? JSONDecoder().decode([String: Entry].self, from: data)
        else { return [:] }
        return entries
    }

    // A foreign EPUB at the same path must never inherit the original annotations.
    func originalID(forFileAt url: URL, sha256: String) -> String? {
        guard let relativePath = relativePath(of: url),
            let entry = entries()[relativePath],
            entry.revisions.contains(sha256)
        else { return nil }
        return entry.originalID
    }

    func record(relativePath: String, originalID: String, revisions: [String]) throws {
        guard Self.isCanonicalFileName(relativePath), !revisions.isEmpty else { throw WebStoryRevisionError.invalidLocalFile }
        var all = entries()
        all[relativePath] = Entry(originalID: originalID, revisions: revisions)
        try write(all)
    }

    func remove(relativePath: String) throws {
        var all = entries()
        guard all.removeValue(forKey: relativePath) != nil else { return }
        try write(all)
    }

    func relativePath(of url: URL) -> String? {
        let file = url.standardizedFileURL.resolvingSymlinksInPath()
        let root = ebooksRoot.standardizedFileURL.resolvingSymlinksInPath()
        guard file.deletingLastPathComponent().path == root.path else { return nil }
        let name = file.lastPathComponent
        return Self.isCanonicalFileName(name) ? name : nil
    }

    func fileURL(forRelativePath relativePath: String) throws -> URL {
        guard Self.isCanonicalFileName(relativePath) else { throw WebStoryRevisionError.invalidLocalFile }
        return ebooksRoot.appendingPathComponent(relativePath, isDirectory: false)
    }

    static func isCanonicalFileName(_ name: String) -> Bool {
        !name.isEmpty && name.count <= 255 && !name.hasPrefix(".") && !name.contains("/")
            && !name.contains("\\") && !name.contains("\0") && (name as NSString).pathExtension.lowercased() == "epub"
    }

    static func sha256(of url: URL) throws -> String {
        try ImportLimits.validateImportedMediaFile(url)
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        var hasher = SHA256()
        while let chunk = try handle.read(upToCount: 1024 * 1024), !chunk.isEmpty {
            try Task.checkCancellation()
            hasher.update(data: chunk)
        }
        return hasher.finalize().map { String(format: "%02x", $0) }.joined()
    }

    static func sha256(of data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    private func write(_ entries: [String: Entry]) throws {
        try FileManager.default.createDirectory(at: fileURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        try encoder.encode(entries).write(to: fileURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}

nonisolated enum WebStoryRevisionError: LocalizedError, Equatable {
    case readerOpen
    case invalidLocalFile
    case localFileChanged
    case invalidRevision(String)
    case libraryRejectedRevision

    var errorDescription: String? {
        switch self {
        case .readerOpen: "Close the book to finish updating it."
        case .invalidLocalFile: "The saved book file can't be updated in place."
        case .localFileChanged: "The saved book was changed outside Enve, so it wasn't updated."
        case .invalidRevision: "The updated book didn't pass validation, so the saved copy was kept."
        case .libraryRejectedRevision: "Your library couldn't load the updated book, so the saved copy was restored."
        }
    }
}
#endif
