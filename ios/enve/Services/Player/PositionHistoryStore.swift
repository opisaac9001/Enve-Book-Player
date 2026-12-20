import Foundation
import Logging

nonisolated struct PositionHistoryKey: Hashable, Codable, Sendable {
    let connectionId: UUID
    let bookStableId: String

    init(connectionId: UUID, bookStableId: String) {
        self.connectionId = connectionId
        self.bookStableId = bookStableId
    }

    @MainActor init(book: Book) {
        self.init(connectionId: book.providerId, bookStableId: book.stableId)
    }
}

nonisolated enum PositionHistoryReason: String, Codable, Sendable {
    case seek, skip, pause
}

nonisolated struct PositionHistoryMark: Codable, Identifiable, Equatable, Sendable {
    let id: UUID
    let key: PositionHistoryKey
    let position: TimeInterval
    let reason: PositionHistoryReason
    let recordedAt: Date
}

nonisolated struct ServerListeningSession: Equatable, Identifiable, Sendable {
    let id: String
    let startPosition: TimeInterval
    let endPosition: TimeInterval
    let startedAt: Date
    let updatedAt: Date
    let deviceName: String?
}

nonisolated enum PositionHistoryRow: Equatable, Identifiable, Sendable {
    case local(PositionHistoryMark)
    case server(ServerListeningSession)

    var id: String {
        switch self {
        case .local(let mark): "local:\(mark.id.uuidString)"
        case .server(let session): "server:\(session.id)"
        }
    }

    var date: Date {
        switch self {
        case .local(let mark): mark.recordedAt
        case .server(let session): session.updatedAt
        }
    }

    static func merged(local: [PositionHistoryMark], server: [ServerListeningSession]) -> [PositionHistoryRow] {
        var seen = Set<String>()
        let unique = server.filter { seen.insert($0.id).inserted }
        return (local.map(Self.local) + unique.map(Self.server)).sorted { $0.date > $1.date }
    }
}

@MainActor
@Observable
final class PositionHistoryStore {
    nonisolated static let maximumMarksPerBook = 50
    nonisolated static let maximumMarks = 1_000
    nonisolated static let retention: TimeInterval = 90 * 24 * 60 * 60
    nonisolated static let jumpBurstWindow: TimeInterval = 8
    nonisolated static let minimumSeparation: TimeInterval = 2

    private(set) var marks: [PositionHistoryMark]

    @ObservationIgnored private var lastJumpAt: [PositionHistoryKey: Date] = [:]
    @ObservationIgnored private let fileURL: URL
    @ObservationIgnored private let now: () -> Date
    @ObservationIgnored private let writeDelay: Duration
    @ObservationIgnored private var writeTask: Task<Void, Never>?
    @ObservationIgnored private var lastWrite: Task<Void, Never>?

    init(fileURL: URL, writeDelay: Duration = .seconds(1), now: @escaping () -> Date = Date.init) {
        self.fileURL = fileURL
        self.writeDelay = writeDelay
        self.now = now
        marks = Self.retained(Self.load(from: fileURL), now: now())
    }

    convenience init(storage: ProfileStorageLocations) {
        self.init(fileURL: storage.applicationSupportDirectory.appendingPathComponent("Enve/position-history.json"))
    }

    func marks(for key: PositionHistoryKey) -> [PositionHistoryMark] {
        marks.filter { $0.key == key }
    }

    func recordJump(from position: TimeInterval, reason: PositionHistoryReason, key: PositionHistoryKey) {
        let date = now()
        defer { lastJumpAt[key] = date }
        if let last = lastJumpAt[key], date.timeIntervalSince(last) < Self.jumpBurstWindow { return }
        append(position, reason: reason, key: key, at: date)
    }

    func recordPause(at position: TimeInterval, key: PositionHistoryKey) {
        append(position, reason: .pause, key: key, at: now())
    }

    func flush() async {
        if let writeTask {
            writeTask.cancel()
            await writeTask.value
        }
        await lastWrite?.value
    }

    private func append(_ position: TimeInterval, reason: PositionHistoryReason, key: PositionHistoryKey, at date: Date) {
        guard position.isFinite, position >= 0 else { return }
        if let latest = marks.first(where: { $0.key == key }), abs(latest.position - position) < Self.minimumSeparation {
            return
        }
        let mark = PositionHistoryMark(id: UUID(), key: key, position: position, reason: reason, recordedAt: date)
        marks = Self.retained([mark] + marks, now: date)
        scheduleWrite()
    }

    static func retained(_ marks: [PositionHistoryMark], now: Date) -> [PositionHistoryMark] {
        let cutoff = now.addingTimeInterval(-retention)
        var perBook: [PositionHistoryKey: Int] = [:]
        var kept: [PositionHistoryMark] = []
        for mark in marks.sorted(by: { $0.recordedAt > $1.recordedAt }) where mark.recordedAt >= cutoff {
            let count = perBook[mark.key, default: 0]
            guard count < maximumMarksPerBook else { continue }
            perBook[mark.key] = count + 1
            kept.append(mark)
            if kept.count == maximumMarks { break }
        }
        return kept
    }

    private func scheduleWrite() {
        guard writeTask == nil else { return }
        let delay = writeDelay
        writeTask = Task { [weak self] in
            try? await Task.sleep(for: delay)
            await self?.write()
        }
    }

    private func write() async {
        writeTask = nil
        let snapshot = marks
        let url = fileURL
        let previous = lastWrite
        let task = Task.detached(priority: .utility) {
            await previous?.value
            PositionHistoryStore.persist(snapshot, to: url)
        }
        lastWrite = task
        await task.value
    }

    private nonisolated static func persist(_ marks: [PositionHistoryMark], to url: URL) {
        do {
            try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try JSONEncoder().encode(marks).write(to: url, options: .atomic)
        } catch {
            AppLogger.player.error("Couldn’t save position history: \(type(of: error))")
        }
    }

    private nonisolated static func load(from url: URL) -> [PositionHistoryMark] {
        guard let data = try? Data(contentsOf: url) else { return [] }
        return (try? JSONDecoder().decode([PositionHistoryMark].self, from: data)) ?? []
    }
}
