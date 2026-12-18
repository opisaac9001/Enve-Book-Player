#if os(iOS)
import Foundation

nonisolated struct WebStoryArchiveLookup: Sendable {
    let state: StorySyncStateStore
    let map: StoryBookTransferMap

    init(storage: ProfileStorageLocations) {
        state = StorySyncStateStore(storage: storage)
        map = StoryBookTransferMap(storage: storage)
    }

    func archivedFollowIDs(_ follows: [WebStoryFollow]) -> Set<UUID> {
        Self.archivedFollowIDs(follows, shelf: state.load().shelf ?? [:], entries: map.load())
    }

    static func archivedFollowIDs(
        _ follows: [WebStoryFollow], shelf: [String: StoryShelfChange], entries: [StoryBookTransferMap.Entry]
    ) -> Set<UUID> {
        let archived = Set(shelf.filter(\.value.archived).keys)
        guard !archived.isEmpty else { return [] }
        return Set(follows.filter { storyID(for: $0, entries: entries).map(archived.contains) ?? false }.map(\.id))
    }

    // Mirrors the identity precedence StoryBookTransfer uses when exporting a story.
    static func storyID(for follow: WebStoryFollow, entries: [StoryBookTransferMap.Entry]) -> String? {
        if let book = follow.book,
           let entry = entries.first(where: { $0.bookID == book.bookID && $0.relativePath == book.relativePath }) {
            return entry.storyID
        }
        return StoryBookTransferIDs.storyID(for: follow.source)
            ?? follow.book.flatMap { StoryBookTransferIDs.storyID(identifier: $0.manifest.identifier) }
    }
}
#endif
