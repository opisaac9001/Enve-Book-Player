#if os(iOS)
import CryptoKit
import Foundation

nonisolated struct StoryShelfChange: Codable, Equatable, Sendable {
    let archived: Bool
    let modified: Int64

    static func newer(_ a: Self, _ b: Self) -> Self {
        if a.modified == b.modified { return a.archived ? a : b }
        return a.modified > b.modified ? a : b
    }
}

nonisolated struct StoryCheckpoint: Codable, Sendable {
    private struct State: Codable, Sendable {
        let marks: [StoryMark]
        let recentPlaces: [StoryMark]?
        let rules: [StoryRule]
        let follow: StorySubscription?
        let modified: Int64

        func applying(to book: PortableStory) -> PortableStory {
            var copy = book
            copy.marks = marks
            copy.recentPlaces = recentPlaces
            copy.rules = rules
            copy.follow = follow
            copy.modified = modified
            return copy
        }
    }

    private let format: String
    private let version: Int
    private let device: String
    private let base: String
    private let books: [String: State]
    private let rules: [StoryRule]
    private let deletions: [StoryDeletion]
    private let shelf: [String: StoryShelfChange]

    private static func digest(_ data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    static func make(_ current: Data, against full: Data) throws -> Data? {
        let previous = try StoryArchiveCodec.decode(full)
        let next = try StoryArchiveCodec.decode(current)
        guard previous.device == next.device, previous.books.count == next.books.count else { return nil }
        let originals = Dictionary(uniqueKeysWithValues: previous.books.map { ($0.id, $0) })
        var changes: [String: State] = [:]
        for book in next.books {
            let state = State(marks: book.marks, recentPlaces: book.recentPlaces, rules: book.rules, follow: book.follow, modified: book.modified)
            guard let original = originals[book.id], state.applying(to: original) == book else { return nil }
            changes[book.id] = state
        }
        let checkpoint = Self(format: "enve-story-checkpoint", version: 1, device: next.device,
                              base: digest(full), books: changes, rules: next.rules, deletions: next.deletions, shelf: next.shelf)
        let data = try JSONEncoder().encode(checkpoint)
        return data.count <= StoryArchiveCodec.limit ? data : nil
    }

    static func restore(_ data: Data, against full: Data) throws -> Data {
        let state = try JSONDecoder().decode(Self.self, from: data)
        guard state.format == "enve-story-checkpoint", state.version == 1,
              state.base == digest(full) else { throw StorySyncFolder.FolderError.revision }
        var archive = try StoryArchiveCodec.decode(full)
        guard archive.device == state.device, archive.books.count == state.books.count else { throw StoryTransferError.invalid }
        archive.books = try archive.books.map { book in
            guard let update = state.books[book.id] else { throw StoryTransferError.invalid }
            return update.applying(to: book)
        }
        archive.rules = state.rules
        archive.deletions = state.deletions
        archive.shelf = state.shelf
        return try StoryArchiveCodec.encode(archive)
    }
}
#endif
