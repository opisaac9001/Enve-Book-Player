#if !os(tvOS)
import Foundation

nonisolated struct WebStoryChapterRevision: Codable, Hashable, Identifiable, Sendable {
    let id: UUID
    let sourceID: String
    let title: String
    let savedAt: Date
}

nonisolated struct WebStoryChapterHistory: Sendable {
    struct Entry: Sendable {
        let sourceID: String
        let title: String
        let text: String
    }

    static let maxRevisionsPerChapter = 5
    static let maxRevisionsPerStory = 100
    static let maxTextLength = 500_000

    let root: URL

    init(root: URL) {
        self.root = root
    }

    init(storage: ProfileStorageLocations) {
        root = storage.applicationSupportDirectory.appendingPathComponent("Enve/WebStoryHistory", isDirectory: true)
    }

    func revisions(for followID: UUID) -> [WebStoryChapterRevision] {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        guard let data = try? Data(contentsOf: indexURL(followID)),
              let revisions = try? decoder.decode([WebStoryChapterRevision].self, from: data)
        else { return [] }
        return revisions.sorted { $0.savedAt > $1.savedAt }
    }

    func text(of revision: WebStoryChapterRevision, followID: UUID) throws -> String {
        try String(contentsOf: textURL(revision.id, followID: followID), encoding: .utf8)
    }

    func record(_ entries: [Entry], for followID: UUID, at date: Date) throws {
        guard !entries.isEmpty else { return }
        let directory = directory(followID)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var revisions = revisions(for: followID)
        for entry in entries {
            let revision = WebStoryChapterRevision(id: UUID(), sourceID: entry.sourceID, title: entry.title, savedAt: date)
            try Data(entry.text.prefix(Self.maxTextLength).utf8)
                .write(to: textURL(revision.id, followID: followID), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            revisions.insert(revision, at: 0)
        }

        var perChapter: [String: Int] = [:]
        let kept = revisions.filter { revision in
            let count = perChapter[revision.sourceID, default: 0] + 1
            perChapter[revision.sourceID] = count
            return count <= Self.maxRevisionsPerChapter
        }.prefix(Self.maxRevisionsPerStory)
        let keptIDs = Set(kept.map(\.id))
        for revision in revisions where !keptIDs.contains(revision.id) {
            try? FileManager.default.removeItem(at: textURL(revision.id, followID: followID))
        }

        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        try encoder.encode(Array(kept))
            .write(to: indexURL(followID), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    func remove(_ followID: UUID) {
        try? FileManager.default.removeItem(at: directory(followID))
    }

    private func directory(_ followID: UUID) -> URL {
        root.appendingPathComponent(followID.uuidString, isDirectory: true)
    }

    private func indexURL(_ followID: UUID) -> URL {
        directory(followID).appendingPathComponent("index.json")
    }

    private func textURL(_ id: UUID, followID: UUID) -> URL {
        directory(followID).appendingPathComponent("\(id.uuidString).txt")
    }
}
#endif
