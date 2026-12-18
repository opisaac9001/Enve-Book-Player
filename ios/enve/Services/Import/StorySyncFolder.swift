#if os(iOS)
import Foundation
import Observation

@MainActor
@Observable
final class StorySyncFolder {
    nonisolated enum FolderError: LocalizedError {
        case unavailable
        case tooLarge(String)
        case empty, revision

        var errorDescription: String? {
            switch self {
            case .unavailable: "The sync folder can’t be opened. Choose it again."
            case .tooLarge(let name): "\(name) is too large to sync."
            case .revision: "Waiting for the matching story revision in the sync folder."
            case .empty: "Nothing was written because the library export was empty."
            }
        }
    }

    private static let bookmarkKey = "storySync.folderBookmark"
    private static let statusKey = "storySync.lastStatus"
    private static let pendingKey = "storySync.pending"
    private static let dateKey = "storySync.lastDate"
    nonisolated private static let fileLimit = 96 << 20
    nonisolated private static let totalLimit = 256 << 20
    nonisolated private static let keptSnapshots = 2
    nonisolated static let maxAttempts = 3
    private static var runningProfiles: Set<ObjectIdentifier> = []

    private let session: ProfileSession
    private let defaults: UserDefaults?

    private(set) var folderName: String?
    private(set) var lastStatus: String?
    private(set) var lastDate: Date?
    private(set) var isSyncing = false
    private(set) var summary = StorySyncSummary()

    var isConnected: Bool { defaults?.data(forKey: Self.bookmarkKey) != nil }

    init(session: ProfileSession) {
        self.session = session
        defaults = try? session.storage.openPreferences()
        lastStatus = defaults?.string(forKey: Self.statusKey)
        lastDate = defaults?.object(forKey: Self.dateKey) as? Date
        folderName = try? resolveFolder().lastPathComponent
        refreshSummary()
    }

    static func enqueue(_ session: ProfileSession) {
        guard !session.isRetired, let prefs = try? session.storage.openPreferences(),
              prefs.data(forKey: bookmarkKey) != nil else { return }
        prefs.set(UUID().uuidString, forKey: pendingKey)
        NotificationCenter.default.post(name: Notification.Name(pendingKey), object: session)
    }

    var pending: Bool { defaults?.string(forKey: Self.pendingKey) != nil }

    func waitForWork() async {
        let events = NotificationCenter.default.notifications(named: Notification.Name(Self.pendingKey), object: session)
        if pending { return }
        for await _ in events.map({ _ in true }) {
            if pending || Task.isCancelled { return }
        }
    }

    func connect(_ folder: URL) throws {
        guard let defaults else { throw FolderError.unavailable }
        let scoped = folder.startAccessingSecurityScopedResource()
        defer { if scoped { folder.stopAccessingSecurityScopedResource() } }
        defaults.set(try folder.bookmarkData(), forKey: Self.bookmarkKey)
        folderName = folder.lastPathComponent
        Self.enqueue(session)
    }

    func disconnect() {
        defaults?.removeObject(forKey: Self.pendingKey)
        defaults?.removeObject(forKey: Self.bookmarkKey)
        defaults?.removeObject(forKey: Self.statusKey)
        defaults?.removeObject(forKey: Self.dateKey)
        folderName = nil
        lastStatus = nil
        lastDate = nil
    }

    func syncNow() async {
        let key = ObjectIdentifier(session)
        guard isConnected, !session.isRetired, !Self.runningProfiles.contains(key) else { return }
        Self.enqueue(session)
        let job = defaults?.string(forKey: Self.pendingKey)
        Self.runningProfiles.insert(key)
        isSyncing = true
        defer {
            Self.runningProfiles.remove(key)
            isSyncing = false
            summary.isRetrying = false
            summary.attempt = 0
            refreshSummary()
        }
        for attempt in 1...Self.maxAttempts {
            summary.attempt = attempt
            do {
                let files = try await runOnce()
                if job == defaults?.string(forKey: Self.pendingKey) { defaults?.removeObject(forKey: Self.pendingKey) }
                summary.needsRetry = pending
                refreshSummary()
                let review = summary.conflicts + summary.recoverable
                record("Synced \(files) device \(files == 1 ? "file" : "files")." + (review > 0 ? " \(review) \(review == 1 ? "item" : "items") to review." : ""))
                return
            } catch is CancellationError {
                return
            } catch {
                guard !session.isRetired else { return }
                guard attempt < Self.maxAttempts, Self.isTransient(error) else {
                    summary.needsRetry = true
                    record(error.localizedDescription)
                    return
                }
                summary.isRetrying = true
                do { try await Task.sleep(for: .seconds(2 << (attempt - 1))) } catch { return }
                guard !session.isRetired else { return }
            }
        }
    }

    func refreshSummary() {
        let state = StorySyncStateStore(storage: session.storage).load()
        var next = StorySyncSummary(state)
        next.attempt = summary.attempt
        next.isRetrying = summary.isRetrying
        next.needsRetry = pending
        lastStatus = defaults?.string(forKey: Self.statusKey)
        lastDate = defaults?.object(forKey: Self.dateKey) as? Date
        summary = next
    }

    private func runOnce() async throws -> Int {
        let transfer = StoryTransfer(session: session)
        let folder = try resolveFolder()
        let device = transfer.device.lowercased()
        let (snapshots, full, stamp) = try await Self.readSnapshots(in: folder, device: device)
        try Task.checkCancellation()
        let merged = try await transfer.sync(snapshots)
        guard !session.isRetired else { throw CancellationError() }
        guard !merged.isEmpty else { throw FolderError.empty }
        try Task.checkCancellation()
        guard try resolveFolder() == folder else { throw FolderError.unavailable }
        try await Self.publish(merged, full: full, after: stamp, device: device, in: folder)
        return snapshots.count
    }

    nonisolated static func isTransient(_ error: any Error) -> Bool {
        switch error {
        case let error as StoryTransferError:
            if case .busy = error { return true }
            if case .changed = error { return true }
            return false
        case let error as StoryBookTransferError:
            return error == .busy
        case let error as WebStoryRevisionError:
            return error == .readerOpen
        case let error as CocoaError:
            return [.fileLocking, .fileReadUnknown, .fileWriteUnknown, .fileReadNoSuchFile].contains(error.code)
        default:
            let error = error as NSError
            if error.domain == NSURLErrorDomain { return true }
            return error.domain == NSPOSIXErrorDomain && [EAGAIN, EBUSY, ETIMEDOUT, EINTR].map(Int.init).contains(error.code)
        }
    }

    func refreshStatus() {
        guard !isSyncing, pending != summary.needsRetry || defaults?.object(forKey: Self.dateKey) as? Date != lastDate else { return }
        refreshSummary()
    }

    private func record(_ status: String) {
        let now = Date()
        lastStatus = status
        lastDate = now
        defaults?.set(status, forKey: Self.statusKey)
        defaults?.set(now, forKey: Self.dateKey)
    }

    private func resolveFolder() throws -> URL {
        guard let defaults, let bookmark = defaults.data(forKey: Self.bookmarkKey) else { throw FolderError.unavailable }
        var stale = false
        let url = try URL(resolvingBookmarkData: bookmark, bookmarkDataIsStale: &stale)
        if stale {
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            if let refreshed = try? url.bookmarkData() { defaults.set(refreshed, forKey: Self.bookmarkKey) }
        }
        return url
    }

    nonisolated private struct Snapshot: Sendable {
        let url: URL
        let device: String
        let stamp: Int64
        let checkpoint: Bool
    }

    nonisolated private static func snapshot(_ url: URL) -> Snapshot? {
        let name = url.lastPathComponent
        let checkpoint = name.hasPrefix("enve-state-")
        let prefix = checkpoint ? "enve-state-" : "enve-stories-"
        guard name.hasPrefix(prefix), name.hasSuffix(".json") else { return nil }
        let core = name.dropFirst(prefix.count).dropLast(".json".count)
        guard core.count >= 36 else { return nil }
        let device = String(core.prefix(36))
        guard UUID(uuidString: device) != nil, device == device.lowercased() else { return nil }
        let rest = core.dropFirst(36)
        if rest.isEmpty && !checkpoint { return Snapshot(url: url, device: device, stamp: 0, checkpoint: false) }
        guard rest.first == "-", let stamp = Int64(rest.dropFirst()), (0...253402300799999).contains(stamp) else { return nil }
        return Snapshot(url: url, device: device, stamp: stamp, checkpoint: checkpoint)
    }

    nonisolated private static func listing(_ folder: URL) throws -> [Snapshot] {
        try FileManager.default
            .contentsOfDirectory(at: folder, includingPropertiesForKeys: [.fileSizeKey], options: .skipsHiddenFiles)
            .compactMap(snapshot)
    }

    nonisolated private static func readSnapshots(in folder: URL, device: String) async throws -> ([Data], Data?, Int64) {
        try await Task.detached(priority: .utility) {
            let scoped = folder.startAccessingSecurityScopedResource()
            defer { if scoped { folder.stopAccessingSecurityScopedResource() } }
            let groups = Dictionary(grouping: try listing(folder), by: \.device)
            var total = 0
            var own: Data?
            var snapshots: [Data] = []
            func read(_ item: Snapshot) throws -> Data {
                try Task.checkCancellation()
                let data = try coordinatedRead(item.url)
                total += data.count
                guard data.count <= fileLimit, total <= totalLimit else { throw FolderError.tooLarge(item.url.lastPathComponent) }
                return data
            }
            for (id, group) in groups {
                guard let book = group.filter({ !$0.checkpoint }).max(by: { $0.stamp < $1.stamp }) else {
                    throw FolderError.revision
                }
                let full = try read(book)
                guard try StoryArchiveCodec.decode(full).device == id else { throw StoryTransferError.invalid }
                if id == device { own = full }
                if let state = group.filter({ $0.checkpoint && $0.stamp > book.stamp }).max(by: { $0.stamp < $1.stamp }) {
                    snapshots.append(try StoryCheckpoint.restore(read(state), against: full))
                } else {
                    snapshots.append(full)
                }
            }
            return (snapshots, own, groups[device]?.map(\.stamp).max() ?? 0)
        }.value
    }

    nonisolated private static func coordinatedRead(_ url: URL) throws -> Data {
        var coordinationError: NSError?
        var result: Result<Data, Error> = .failure(FolderError.unavailable)
        NSFileCoordinator().coordinate(readingItemAt: url, options: .withoutChanges, error: &coordinationError) { url in
            result = Result {
                let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
                guard size <= fileLimit else { throw FolderError.tooLarge(url.lastPathComponent) }
                return try Data(contentsOf: url)
            }
        }
        if let coordinationError { throw coordinationError }
        return try result.get()
    }

    nonisolated private static func publish(_ archive: Data, full: Data?, after previous: Int64, device: String, in folder: URL) async throws {
        try await Task.detached(priority: .utility) {
            let scoped = folder.startAccessingSecurityScopedResource()
            defer { if scoped { folder.stopAccessingSecurityScopedResource() } }
            let checkpoint = try full.flatMap { try StoryCheckpoint.make(archive, against: $0) }
            let data = checkpoint ?? archive
            let prefix = checkpoint == nil ? "enve-stories" : "enve-state"
            let stamp = max(previous + 1, Int64(Date().timeIntervalSince1970 * 1000))
            let destination = folder.appendingPathComponent("\(prefix)-\(device)-\(stamp).json")
            var coordinationError: NSError?
            var result: Result<Void, Error> = .success(())
            NSFileCoordinator().coordinate(writingItemAt: destination, options: .forReplacing, error: &coordinationError) { url in
                result = Result {
                    try data.write(to: url, options: .atomic)
                    guard try Data(contentsOf: url) == data else { throw FolderError.unavailable }
                }
            }
            if let coordinationError { throw coordinationError }
            try result.get()

            let previousFiles = try listing(folder).filter { $0.device == device && $0.stamp < stamp }
            let stale = previousFiles.filter(\.checkpoint) + previousFiles.filter { !$0.checkpoint }
                .sorted { $0.stamp > $1.stamp }
                .dropFirst(checkpoint == nil ? keptSnapshots - 1 : keptSnapshots)
            for item in stale {
                NSFileCoordinator().coordinate(writingItemAt: item.url, options: .forDeleting, error: nil) { url in
                    try? FileManager.default.removeItem(at: url)
                }
            }
        }.value
    }
}
#endif
