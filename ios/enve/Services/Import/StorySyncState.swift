#if os(iOS)
import Foundation

nonisolated struct StorySyncState: Codable, Equatable, Sendable {
    nonisolated struct Removed: Codable, Equatable, Identifiable, Sendable {
        var id: String
        var book: String
        var title: String
        var mark: StoryMark
        var removed: Int64
    }

    static let removedLimit = 500
    static let conflictLimit = 200

    var shelf: [String: StoryShelfChange]?
    var tombstones: [StoryDeletion] = []
    var removed: [Removed] = []
    var conflicts: [StoryConflict] = []
    var dismissed: [String] = []

    mutating func record(removals: [String: [StoryMark]], titles: [String: String], now: Int64) {
        let added = removals.sorted { $0.key < $1.key }.flatMap { book, marks in
            marks.map { Removed(id: StoryArchiveCodec.stableID("removed:\(book):\($0.id):\($0.modified)"), book: book,
                                title: titles[book] ?? "", mark: $0, removed: now) }
        }
        let ids = Set(added.map(\.id))
        removed = Array((added + removed.filter { !ids.contains($0.id) }).prefix(Self.removedLimit))
    }

    mutating func record(conflicts found: [StoryConflict]) {
        let hidden = Set(dismissed)
        let existing = Set(conflicts.map(\.id))
        conflicts = Array((found.filter { !hidden.contains($0.id) && !existing.contains($0.id) } + conflicts).prefix(Self.conflictLimit))
    }

    mutating func dismiss(_ id: String) {
        conflicts.removeAll { $0.id == id }
        dismissed = Array(([id] + dismissed.filter { $0 != id }).prefix(Self.conflictLimit * 2))
    }
}

nonisolated struct StorySyncSummary: Equatable, Sendable {
    var pendingDeletions = 0
    var conflicts = 0
    var recoverable = 0
    var attempt = 0
    var isRetrying = false
    var needsRetry = false

    init() {}

    init(_ state: StorySyncState) {
        pendingDeletions = state.tombstones.count
        conflicts = state.conflicts.count
        recoverable = state.removed.count
    }
}

nonisolated struct StorySyncStateStore: Sendable {
    let fileURL: URL

    init(storage: ProfileStorageLocations) {
        fileURL = storage.applicationSupportDirectory.appendingPathComponent("Enve/StoryTransfer/sync-state.json")
    }

    func load() -> StorySyncState {
        guard let data = try? Data(contentsOf: fileURL) else { return StorySyncState() }
        return (try? JSONDecoder().decode(StorySyncState.self, from: data)) ?? StorySyncState()
    }

    func save(_ state: StorySyncState) throws {
        try FileManager.default.createDirectory(at: fileURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        try encoder.encode(state).write(to: fileURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}
#endif
