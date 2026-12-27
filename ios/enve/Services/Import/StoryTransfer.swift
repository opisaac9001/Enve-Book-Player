#if os(iOS)
import Foundation

@MainActor
final class StoryTransfer {
    private static var running: Set<String> = []
    private let session: ProfileSession
    private let books: StoryBookTransfer
    private let reader: StoryReaderTransfer
    let device: String

    init(session: ProfileSession) {
        self.session = session
        books = StoryBookTransfer(session: session)
        reader = StoryReaderTransfer(session: session)
        let key = "storyTransfer.device"
        device = session.defaults.string(forKey: key) ?? UUID().uuidString.lowercased()
        session.defaults.set(device, forKey: key)
    }

    nonisolated static func preview(_ data: Data) throws -> String {
        let archive = try StoryArchiveCodec.decode(data)
        let marks = archive.books.reduce(0) { $0 + $1.marks.count }
        let rules = archive.books.reduce(archive.rules.count) { $0 + $1.rules.count }
        let followed = archive.books.filter { $0.follow != nil }.count
        let details = archive.device == "still-reader" ? " Only matched subscriptions from the optional watch data can reconnect automatically." : ""
        let stories = archive.books.count == 1 ? "1 story" : "\(archive.books.count) stories"
        let locations = marks == 1 ? "1 reading location" : "\(marks) reading locations"
        let pronunciations = rules == 1 ? "1 pronunciation rule" : "\(rules) pronunciation rules"
        let subscriptions = followed == 1 ? "1 subscription" : "\(followed) subscriptions"
        return "\(stories), \(locations), \(pronunciations) and \(subscriptions).\(details)"
    }

    func export() async throws -> Data {
        try await exclusive {
            let current = try await snapshot()
            return try await Task.detached { try StoryArchiveCodec.encode(current) }.value
        }
    }

    func restore(_ data: Data) async throws -> String {
        try await exclusive {
            let local = try await snapshot()
            let (merged, total) = try await Task.detached {
                let incoming = try StoryArchiveCodec.decode(data)
                let result = try StoryLibraryMerge.merge(local, incoming)
                _ = try StoryArchiveCodec.encode(result)
                return (result, incoming.books.count)
            }.value
            guard try await snapshot() == local else { throw StoryTransferError.changed }
            let count = try await apply(local: local, merged: merged)
            if count == 1, total == 1 { return "Restored one story and merged its reading data." }
            return count == 0 ? "Your stories are up to date." : "Restored \(count) of \(total) stories. Existing reading data was merged."
        }
    }

    func replace(_ expected: PortableStory, with updated: PortableStory) async throws {
        try await exclusive {
            try ensureReaderClosed()
            let local = try await snapshot()
            guard expected.id == updated.id, local.books.first(where: { $0.id == expected.id }) == expected
            else { throw StoryTransferError.changed }
            var incoming = local
            incoming.books = [updated]
            let merged = try StoryLibraryMerge.merge(local, incoming, base: local)
            try StoryArchiveCodec.validate(merged)
            _ = try await apply(local: local, merged: merged)
            StorySyncFolder.enqueue(session)
        }
    }

    func archivedIDs() -> Set<String> {
        let shelf = StorySyncStateStore(storage: session.storage).load().shelf ?? [:]
        return Set(shelf.filter(\.value.archived).keys)
    }

    func setArchived(_ archived: Bool, id: String) async throws {
        try await exclusive {
            let store = StorySyncStateStore(storage: session.storage)
            var state = store.load()
            var shelf = state.shelf ?? [:]
            let stamp = max(Self.now(), (shelf[id]?.modified ?? 0) + 1)
            shelf[id] = StoryShelfChange(archived: archived, modified: stamp)
            state.shelf = shelf
            try store.save(state)
            session.engine.sources.webFollows.refreshArchived()
            StorySyncFolder.enqueue(session)
        }
    }

    func sync(_ snapshots: [Data]) async throws -> Data {
        try await exclusive {
            let local = try await snapshot()
            let store = StorySyncStateStore(storage: session.storage)
            var state = store.load()
            let shelf = state.shelf ?? [:]
            let tombstones = state.tombstones
            let now = Self.now()
            let (plan, data) = try await Task.detached {
                let files = try snapshots.map(StoryArchiveCodec.decode)
                let base = files.first { $0.device == local.device }
                var plan = try StorySyncPlanner.plan(local: local, peers: files.filter { $0.device != local.device },
                                                     base: base, tombstones: tombstones, now: now)
                let ids = Set(plan.archive.books.map(\.id))
                plan.archive.shelf = files.reduce(shelf) { $0.merging($1.shelf, uniquingKeysWith: StoryShelfChange.newer) }
                    .filter { ids.contains($0.key) }
                if plan.archive.books.isEmpty && plan.archive.rules.isEmpty { throw StorySyncFolder.FolderError.empty }
                return (plan, try StoryArchiveCodec.encode(plan.archive))
            }.value
            // Edits made while the folder was being read must not be overwritten by the older snapshot.
            guard try await snapshot() == local else { throw StoryTransferError.changed }
            _ = try await apply(local: local, merged: plan.archive)
            state.shelf = shelf.merging(plan.archive.shelf, uniquingKeysWith: StoryShelfChange.newer)
            state.tombstones = plan.tombstones
            state.record(conflicts: plan.conflicts)
            if !plan.removals.isEmpty {
                try removeSynced(plan.removals, titles: Dictionary(local.books.map { ($0.id, $0.title) }, uniquingKeysWith: { a, _ in a }),
                                 state: &state, store: store, now: now)
            }
            try store.save(state)
            if state.shelf != shelf { session.engine.sources.webFollows.refreshArchived() }
            return data
        }
    }

    func restoreRemoved(_ id: String) async throws {
        try await exclusive {
            let store = StorySyncStateStore(storage: session.storage)
            var state = store.load()
            guard let index = state.removed.firstIndex(where: { $0.id == id }) else { return }
            try ensureReaderClosed()
            let item = state.removed[index]
            guard let entry = StoryBookTransferMap(storage: session.storage).load().first(where: { $0.storyID == item.book }) else {
                throw StoryReaderTransferError.missingBook
            }
            var mark = item.mark
            // A fresh timestamp makes the restored mark newer than every deletion still being relayed.
            mark.modified = max(Self.now(), mark.modified + 1)
            try reader.apply([mark], bookID: entry.bookID, paths: entry.sections)
            state.removed.remove(at: index)
            state.tombstones.removeAll { $0.book == item.book && $0.mark == mark.id }
            try store.save(state)
        }
    }

    func dismissConflict(_ id: String) async throws {
        try await exclusive {
            let store = StorySyncStateStore(storage: session.storage)
            var state = store.load()
            state.dismiss(id)
            try store.save(state)
        }
    }

    private func removeSynced(_ removals: [String: [StoryMark]], titles: [String: String],
                              state: inout StorySyncState, store: StorySyncStateStore, now: Int64) throws {
        try ensureReaderClosed()
        let entries = StoryBookTransferMap(storage: session.storage).load()
        let targets = removals.compactMap { book, marks in
            entries.first { $0.storyID == book }.map { (book, $0.bookID, marks) }
        }
        // Saved for recovery before anything is deleted.
        state.record(removals: Dictionary(targets.map { ($0.0, $0.2) }, uniquingKeysWith: +), titles: titles, now: now)
        try store.save(state)
        for (_, bookID, marks) in targets.sorted(by: { $0.0 < $1.0 }) {
            guard !session.isRetired else { throw CancellationError() }
            try reader.remove(Set(marks.map(\.id)), bookID: bookID)
        }
    }

    private func ensureReaderClosed() throws {
        guard !session.isRetired, !session.sync.isEbookReaderOpen else { throw WebStoryRevisionError.readerOpen }
    }

    private static func now() -> Int64 { Int64((Date().timeIntervalSince1970 * 1000).rounded()) }

    private func snapshot() async throws -> StoryArchive {
        let stories = try await books.books()
        let result = StoryArchive(format: "enve-stories", version: 1, device: device, books: stories, rules: try reader.rules(bookID: nil))
        try StoryArchiveCodec.validate(result)
        return result
    }

    private func apply(local: StoryArchive, merged: StoryArchive) async throws -> Int {
        let original = Dictionary(uniqueKeysWithValues: local.books.map { ($0.id, $0) })
        let changes = merged.books.filter { original[$0.id] != $0 }
        guard !changes.isEmpty || merged.rules != local.rules else { return 0 }
        for story in changes { try StoryBookTransferIDs.validate(story) }
        if !local.books.isEmpty || !local.rules.isEmpty {
            let directory = session.storage.applicationSupportDirectory.appendingPathComponent("Enve/StoryTransfer", isDirectory: true)
            try await Task.detached {
                try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                try StoryArchiveCodec.encode(local).write(to: directory.appendingPathComponent("previous.json"), options: .atomic)
            }.value
        }
        for story in changes {
            try Task.checkCancellation()
            guard !session.isRetired else { throw CancellationError() }
            try await books.apply(story)
        }
        guard !session.isRetired else { throw CancellationError() }
        if merged.rules != local.rules { try reader.saveRules(merged.rules, bookID: nil) }
        return changes.count
    }

    private func exclusive<T>(_ action: () async throws -> T) async throws -> T {
        let key = session.storage.profileID
        guard !session.isRetired else { throw CancellationError() }
        guard Self.running.insert(key).inserted else { throw StoryTransferError.busy }
        defer { Self.running.remove(key) }
        let value = try await action()
        try Task.checkCancellation()
        guard !session.isRetired else { throw CancellationError() }
        return value
    }
}
#endif
