import Foundation
import Testing

@testable import enve

@MainActor
struct PositionHistoryStoreTests {
    private let key = PositionHistoryKey(connectionId: UUID(), bookStableId: "audiobookshelf:server:item")

    @Test func aBurstOfSeeksKeepsOnlyThePositionBeforeTheFirst() {
        let url = temporaryFile()
        defer { try? FileManager.default.removeItem(at: url.deletingLastPathComponent()) }
        let clock = PositionTestClock()
        let store = PositionHistoryStore(fileURL: url, writeDelay: .zero, now: { clock.date })

        store.recordJump(from: 1_200, reason: .seek, key: key)
        for origin in stride(from: 1_230.0, through: 1_500, by: 30) {
            clock.advance(PositionHistoryStore.jumpBurstWindow - 1)
            store.recordJump(from: origin, reason: .skip, key: key)
        }
        #expect(store.marks(for: key).map(\.position) == [1_200])

        clock.advance(PositionHistoryStore.jumpBurstWindow + 1)
        store.recordJump(from: 1_530, reason: .skip, key: key)
        #expect(store.marks(for: key).map(\.position) == [1_530, 1_200])
        #expect(store.marks(for: key).map(\.reason) == [.skip, .seek])
    }

    @Test func pausesAtTheSamePlaceAreNotRepeated() {
        let url = temporaryFile()
        defer { try? FileManager.default.removeItem(at: url.deletingLastPathComponent()) }
        let clock = PositionTestClock()
        let store = PositionHistoryStore(fileURL: url, writeDelay: .zero, now: { clock.date })

        store.recordPause(at: 50, key: key)
        clock.advance(60)
        store.recordPause(at: 51, key: key)
        clock.advance(60)
        store.recordPause(at: 90, key: key)
        store.recordPause(at: .nan, key: key)
        store.recordPause(at: -4, key: key)

        #expect(store.marks(for: key).map(\.position) == [90, 50])
        #expect(store.marks(for: key).allSatisfy { $0.reason == .pause })
    }

    @Test func earlierMarksAreNeverRewritten() {
        let url = temporaryFile()
        defer { try? FileManager.default.removeItem(at: url.deletingLastPathComponent()) }
        let clock = PositionTestClock()
        let store = PositionHistoryStore(fileURL: url, writeDelay: .zero, now: { clock.date })

        store.recordPause(at: 300, key: key)
        let original = store.marks(for: key)
        clock.advance(30)
        store.recordJump(from: 600, reason: .seek, key: key)
        clock.advance(30)
        store.recordPause(at: 900, key: key)

        #expect(Array(store.marks(for: key).suffix(1)) == original)
    }

    @Test func connectionsAndBooksStayIsolated() {
        let url = temporaryFile()
        defer { try? FileManager.default.removeItem(at: url.deletingLastPathComponent()) }
        let store = PositionHistoryStore(fileURL: url, writeDelay: .zero)
        let otherConnection = PositionHistoryKey(connectionId: UUID(), bookStableId: key.bookStableId)
        let otherBook = PositionHistoryKey(connectionId: key.connectionId, bookStableId: "audiobookshelf:server:other")

        store.recordPause(at: 10, key: key)
        store.recordPause(at: 20, key: otherConnection)
        store.recordPause(at: 30, key: otherBook)

        #expect(store.marks(for: key).map(\.position) == [10])
        #expect(store.marks(for: otherConnection).map(\.position) == [20])
        #expect(store.marks(for: otherBook).map(\.position) == [30])
    }

    @Test func keyUsesTheBooksConnectionAndStableId() {
        let connection = UUID()
        let book = Book(id: "item", title: "Book", duration: 3_600, providerId: connection, libraryId: "library")
        let key = PositionHistoryKey(book: book)
        #expect(key.connectionId == connection)
        #expect(key.bookStableId == book.stableId)
    }

    @Test func historyIsBoundedPerBookAndByAge() {
        let clock = PositionTestClock()
        var marks: [PositionHistoryMark] = []
        for index in 0..<(PositionHistoryStore.maximumMarksPerBook + 10) {
            marks.append(mark(position: Double(index * 10), at: clock.date.addingTimeInterval(Double(index))))
        }
        let other = PositionHistoryKey(connectionId: UUID(), bookStableId: "old")
        marks.append(
            PositionHistoryMark(
                id: UUID(), key: other, position: 5, reason: .pause,
                recordedAt: clock.date.addingTimeInterval(-PositionHistoryStore.retention - 1)
            )
        )

        let kept = PositionHistoryStore.retained(marks, now: clock.date.addingTimeInterval(100))
        #expect(kept.count == PositionHistoryStore.maximumMarksPerBook)
        #expect(kept.first?.position == Double((PositionHistoryStore.maximumMarksPerBook + 9) * 10))
        #expect(!kept.contains { $0.key == other })
    }

    @Test func marksSurviveReloadAndProfilesKeepSeparateFiles() async {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let owner = locations(FamilyProfile.ownerID, root: root)
        let child = locations(UUID().uuidString, root: root)

        let ownerStore = PositionHistoryStore(storage: owner)
        let childStore = PositionHistoryStore(storage: child)
        ownerStore.recordJump(from: 4_321.5, reason: .seek, key: key)
        childStore.recordPause(at: 12, key: key)
        await ownerStore.flush()
        await childStore.flush()

        #expect(PositionHistoryStore(storage: owner).marks == ownerStore.marks)
        #expect(PositionHistoryStore(storage: child).marks.map(\.position) == [12])
    }

    @Test func audiobookshelfItemSessionsAreValidatedAtTheBoundary() throws {
        let json = """
            {"total": 5, "numPages": 1, "page": 0, "itemsPerPage": 50, "sessions": [
              {"id": "a", "libraryItemId": "li-1", "startTime": 120.5, "currentTime": 3725.25,
               "startedAt": 1800000000000, "updatedAt": 1800000600000,
               "deviceInfo": {"deviceName": "  ", "model": "Pixel 7a", "clientName": "Abs Android"}},
              {"id": "b", "libraryItemId": "li-2", "startTime": 1, "currentTime": 2, "updatedAt": 1800000000000},
              {"id": "c", "libraryItemId": "li-1", "startTime": 10, "currentTime": -1, "updatedAt": 1800000000000},
              {"id": "d", "libraryItemId": "li-1", "currentTime": 42, "updatedAt": 1800000300000},
              {"id": "e", "libraryItemId": "li-1", "startTime": 1, "currentTime": 2}
            ]}
            """
        let sessions = try AudiobookshelfProvider.itemListeningSessions(
            from: Data(json.utf8), libraryItemId: "li-1", episodeId: nil
        )

        #expect(sessions.map(\.id) == ["a", "d"])
        #expect(sessions[0].startPosition == 120.5)
        #expect(sessions[0].endPosition == 3_725.25)
        #expect(sessions[0].startedAt == Date(timeIntervalSince1970: 1_800_000_000))
        #expect(sessions[0].updatedAt == Date(timeIntervalSince1970: 1_800_000_600))
        #expect(sessions[0].deviceName == "Pixel 7a")
        #expect(sessions[1].startPosition == 42)
        #expect(sessions[1].startedAt == sessions[1].updatedAt)
        #expect(sessions[1].deviceName == nil)
    }

    @Test func podcastSessionsMatchTheEpisode() throws {
        let json = """
            {"sessions": [
              {"id": "a", "libraryItemId": "show", "episodeId": "ep-1", "currentTime": 30, "updatedAt": 1800000000000},
              {"id": "b", "libraryItemId": "show", "episodeId": "ep-2", "currentTime": 60, "updatedAt": 1800000000000}
            ]}
            """
        let sessions = try AudiobookshelfProvider.itemListeningSessions(
            from: Data(json.utf8), libraryItemId: "show", episodeId: "ep-2"
        )
        #expect(sessions.map(\.id) == ["b"])
    }

    @Test func mergedRowsAreNewestFirstWithoutDuplicateSessions() {
        let base = Date(timeIntervalSince1970: 1_800_000_000)
        let local = mark(position: 100, at: base.addingTimeInterval(60))
        let older = ServerListeningSession(
            id: "s1", startPosition: 0, endPosition: 50, startedAt: base, updatedAt: base, deviceName: nil
        )
        let newer = ServerListeningSession(
            id: "s2", startPosition: 50, endPosition: 90, startedAt: base, updatedAt: base.addingTimeInterval(120),
            deviceName: "iPad"
        )

        let rows = PositionHistoryRow.merged(local: [local], server: [older, newer, older])
        #expect(rows == [.server(newer), .local(local), .server(older)])
    }

    private func mark(position: TimeInterval, at date: Date) -> PositionHistoryMark {
        PositionHistoryMark(id: UUID(), key: key, position: position, reason: .seek, recordedAt: date)
    }

    private func temporaryFile() -> URL {
        FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
            .appendingPathComponent("position-history.json")
    }

    private func locations(_ id: String, root: URL) -> ProfileStorageLocations {
        ProfileStorageLocations(
            profileID: id,
            documentsDirectory: root.appendingPathComponent("Documents"),
            applicationSupportDirectory: root.appendingPathComponent("ApplicationSupport"),
            cachesDirectory: root.appendingPathComponent("Caches")
        )
    }
}

@MainActor
private final class PositionTestClock {
    var date = Date(timeIntervalSince1970: 1_800_000_000)

    func advance(_ seconds: TimeInterval) {
        date = date.addingTimeInterval(seconds)
    }
}
