#if os(iOS)
import Foundation

nonisolated struct StorySyncPlan: Sendable {
    var archive: StoryArchive
    var removals: [String: [StoryMark]]
    var tombstones: [StoryDeletion]
    var conflicts: [StoryConflict]
}

nonisolated enum StorySyncPlanner {
    static let deletionLimit = 20_000
    static let retention: Int64 = 120 * 24 * 60 * 60 * 1000

    static func plan(local: StoryArchive, peers: [StoryArchive], base: StoryArchive?,
                     tombstones: [StoryDeletion], now: Int64) throws -> StorySyncPlan {
        let horizon = now - retention
        let own = newest(tombstones + localDeletions(local: local, base: base, known: tombstones, now: now))
            .filter { $0.modified >= horizon }
        var result = local
        var conflicts: [StoryConflict] = []
        for peer in peers.sorted(by: { $0.device < $1.device }) where peer.device != local.device {
            let (merged, skipped) = try StoryLibraryMerge.mergeCollecting(result, peer, base: base, now: now)
            result = merged
            conflicts += skipped
        }

        var known: [String: Set<String>] = [:]
        for book in local.books + peers.flatMap(\.books) {
            known[book.id, default: []].formUnion(book.marks.map(\.id))
        }
        for book in result.books where known[book.id] != nil {
            for mark in book.marks where known[book.id]?.contains(mark.id) != true {
                let progress = mark.kind == "bookmark" && mark.title == "Previous reading position"
                conflicts.append(StoryConflict(
                    id: mark.id, book: book.id, title: book.title, kind: progress ? .progress : .note,
                    detail: progress ? "Another device read to a different place. The other position was saved as a bookmark."
                        : "This note was edited on two devices. Both versions were kept.",
                    created: now
                ))
            }
        }

        let ownKeys = Set(own.map(key))
        let synced = Dictionary((base?.books ?? []).map { ($0.id, Set($0.marks.map(\.id))) }, uniquingKeysWith: { $0.union($1) })
        let present = Dictionary(local.books.map { ($0.id, Dictionary($0.marks.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })) },
                                 uniquingKeysWith: { a, _ in a })
        let deletions = newest(own + peers.flatMap(\.deletions)).filter { $0.modified >= horizon }
        let books = Dictionary(result.books.enumerated().map { ($1.id, $0) }, uniquingKeysWith: { a, _ in a })
        var removals: [String: [StoryMark]] = [:]
        for deletion in deletions {
            guard let bookIndex = books[deletion.book],
                  let markIndex = result.books[bookIndex].marks.firstIndex(where: { $0.id == deletion.mark }) else { continue }
            let mark = result.books[bookIndex].marks[markIndex]
            // Progress is never deleted, newer edits win, and a peer may only remove marks this device already shared.
            guard mark.kind != "progress", mark.modified <= deletion.modified,
                  ownKeys.contains(key(deletion)) || synced[deletion.book]?.contains(deletion.mark) == true else { continue }
            result.books[bookIndex].marks.remove(at: markIndex)
            if let saved = present[deletion.book]?[deletion.mark] { removals[deletion.book, default: []].append(saved) }
        }
        result.deletions = Array(deletions.sorted { ($0.modified, $0.book, $0.mark) > ($1.modified, $1.book, $1.mark) }
            .prefix(deletionLimit))
            .sorted { ($0.book, $0.mark) < ($1.book, $1.mark) }
        return StorySyncPlan(archive: result, removals: removals, tombstones: own, conflicts: conflicts)
    }

    static func localDeletions(local: StoryArchive, base: StoryArchive?, known: [StoryDeletion], now: Int64) -> [StoryDeletion] {
        guard let base else { return [] }
        let recorded = Set(known.map(key))
        let current = Dictionary(local.books.map { ($0.id, Set($0.marks.map(\.id))) }, uniquingKeysWith: { $0.union($1) })
        var result: [StoryDeletion] = []
        for book in base.books {
            guard let marks = current[book.id] else { continue }
            for mark in book.marks where mark.kind != "progress" && !marks.contains(mark.id) {
                let deletion = StoryDeletion(book: book.id, mark: mark.id, modified: max(now, mark.modified))
                if !recorded.contains(key(deletion)) { result.append(deletion) }
            }
        }
        return result
    }

    private static func key(_ deletion: StoryDeletion) -> String { deletion.book + "\n" + deletion.mark }

    private static func newest(_ deletions: [StoryDeletion]) -> [StoryDeletion] {
        var latest: [String: StoryDeletion] = [:]
        for deletion in deletions where deletion.modified > latest[key(deletion)]?.modified ?? -1 {
            latest[key(deletion)] = deletion
        }
        return latest.values.sorted { ($0.book, $0.mark) < ($1.book, $1.mark) }
    }
}
#endif
