import CryptoKit
import Foundation

nonisolated struct BookAnalysisFingerprint: Codable, Sendable, Equatable {
    let schemaVersion: Int
    let fileSize: Int64
    let modifiedAt: TimeInterval
    let languageHint: String?

    init(epubURL: URL, languageHint: String?) throws {
        let attributes = try FileManager.default.attributesOfItem(atPath: epubURL.path)
        schemaVersion = BookAnalysis.currentSchemaVersion
        fileSize = (attributes[.size] as? NSNumber)?.int64Value ?? 0
        modifiedAt = (attributes[.modificationDate] as? Date)?.timeIntervalSince1970 ?? 0
        self.languageHint = languageHint
    }
}

nonisolated struct BookAnalysisCache: Sendable {
    private nonisolated struct Record: Codable {
        let fingerprint: BookAnalysisFingerprint
        let analysis: BookAnalysis
    }

    let directory: URL

    init(storage: ProfileStorageLocations) {
        directory = storage.cachesDirectory.appendingPathComponent("Enve/BookAnalysis", isDirectory: true)
    }

    func load(bookKey: String, fingerprint: BookAnalysisFingerprint) -> BookAnalysis? {
        let url = fileURL(bookKey: bookKey)
        guard let data = try? Data(contentsOf: url) else { return nil }
        guard let record = try? JSONDecoder().decode(Record.self, from: data) else {
            try? FileManager.default.removeItem(at: url)
            return nil
        }
        guard record.fingerprint == fingerprint, record.analysis.schemaVersion == BookAnalysis.currentSchemaVersion,
              record.analysis.guides.count == record.analysis.chapters.count,
              record.analysis.chapters.enumerated().allSatisfy({ $0.offset == $0.element.index })
        else { return nil }
        return record.analysis
    }

    func save(_ analysis: BookAnalysis, bookKey: String, fingerprint: BookAnalysisFingerprint) throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let data = try JSONEncoder().encode(Record(fingerprint: fingerprint, analysis: analysis))
        try data.write(to: fileURL(bookKey: bookKey), options: .atomic)
    }

    func remove(bookKey: String) {
        try? FileManager.default.removeItem(at: fileURL(bookKey: bookKey))
    }

    func removeAll() {
        try? FileManager.default.removeItem(at: directory)
    }

    func fileURL(bookKey: String) -> URL {
        let digest = SHA256.hash(data: Data(bookKey.utf8)).map { String(format: "%02x", $0) }.joined()
        return directory.appendingPathComponent("\(digest).json")
    }
}
