import Foundation
import Testing

@testable import enve

@MainActor
private final class RoomServer {
    var revision = 0
    var room: HearthRoom?
    var offersRooms = true
    var beforeSave: (() -> Void)?

    func account(key: String = "server|reader") -> HearthRoomAccount {
        HearthRoomAccount(
            key: key,
            name: "Home library",
            load: { self.offersRooms ? HearthRoomEnvelope(revision: self.revision, room: self.room) : nil },
            save: { revision, room in
                self.beforeSave?()
                self.beforeSave = nil
                guard revision == self.revision else { return .conflict }
                self.revision += 1
                self.room = room
                return .saved(HearthRoomEnvelope(revision: self.revision, room: room))
            }
        )
    }
}

@MainActor
struct HearthRoomTests {
    @Test func roomUsesTheServerFieldNamesAndValues() throws {
        let room = HearthRoom.standard.clearingDecorations()
        let object = try wire(room)
        #expect(Set(object.keys) == ["shelves", "material", "ornament", "season", "furniture", "architecture", "featured", "placement"])
        #expect(object["ornament"] as? String == "none")
        #expect(object["season"] as? String == "off")
        let placement = try #require(object["placement"] as? [String: [String: String]])
        #expect(Set(placement.keys) == ["lamp", "plant", "hourglass", "trophy", "calendar", "quote", "stack", "envelope"])
        #expect(placement["lamp"] == ["row": "desk", "side": "left"])
        #expect(try decode(object) == room)
    }

    @Test func unknownValuesAndMissingPlacementsAreRejected() throws {
        var unknown = try wire(.standard)
        unknown["shelves"] = "marble"
        #expect(throws: (any Error).self) { try decode(unknown) }

        var incomplete = try wire(.standard)
        var placement = try #require(incomplete["placement"] as? [String: Any])
        placement["envelope"] = nil
        incomplete["placement"] = placement
        #expect(throws: (any Error).self) { try decode(incomplete) }
    }

    @Test func resetAndClearKeepFieldsOnlyTheWebEditorOwns() {
        var room = HearthRoom.standard
        room.shelves = .ebony
        room.furniture = .minimal
        room.architecture = .abbey
        room.featured = [12, 7, 40]
        room.placement.envelope = .init(row: .finished, side: .right)

        let reset = room.resetToStandard()
        #expect(reset.shelves == .walnut)
        #expect(reset.furniture == .minimal)
        #expect(reset.architecture == .abbey)
        #expect(reset.featured == [12, 7, 40])
        #expect(reset.placement.envelope == .init(row: .finished, side: .right))

        let cleared = room.clearingDecorations()
        #expect(cleared.visibleObjects.isEmpty)
        #expect(cleared.shelves == .ebony)
        #expect(cleared.featured == [12, 7, 40])
    }

    @Test func envelopeIsNeverDrawnAndHiddenObjectsLeaveTheirRow() {
        var room = HearthRoom.standard
        room.placement.envelope = .init(row: .desk, side: .left)
        room.placement.plant.side = .hidden
        #expect(!room.visibleObjects.contains(.envelope))
        #expect(!room.visibleObjects.contains(.plant))
        #expect(room.objects(in: .desk, side: .left) == [.lamp])
        room.ornament = .hourglass
        #expect(room.visibleObjects == [.hourglass])
    }

    @Test func appliedChoicesSurviveARestartAndStayWithTheirProfile() throws {
        let first = try fixture()
        let second = try fixture()
        defer { first.clean(); second.clean() }

        var room = HearthRoom.standard
        room.shelves = .glass
        room.material = .vintage
        room.placement.stack = .init(row: .finished, side: .left)
        var device = HearthRoomDevicePreferences()
        device.display = .replacesRows
        device.lighting = .embers
        device.privacy = true
        device.passage = .init(bookStableId: "book-1", annotationId: "note-1")
        first.store.apply(room: room, device: device)
        first.store.selectTrophy("listening.hours.10")

        let restored = HearthRoomStore(defaults: first.defaults)
        #expect(restored.room == room)
        #expect(restored.device.display == .replacesRows)
        #expect(restored.device.lighting == .embers)
        #expect(restored.device.privacy)
        #expect(restored.device.trophyID == "listening.hours.10")
        #expect(restored.device.passage == device.passage)

        let other = HearthRoomStore(defaults: second.defaults)
        #expect(other.room == .standard)
        #expect(other.device == HearthRoomDevicePreferences())
        #expect(!other.isShown)
    }

    @Test func aDraftThatIsNeverAppliedChangesNothing() throws {
        let f = try fixture()
        defer { f.clean() }
        var draft = f.store.room
        draft.shelves = .oak
        draft = draft.clearingDecorations()
        var device = f.store.device
        device.display = .alongside
        device = device.resetToStandard()

        #expect(f.store.room == .standard)
        #expect(f.store.device == HearthRoomDevicePreferences())
        #expect(HearthRoomStore(defaults: f.defaults).room == .standard)
        #expect(f.defaults.data(forKey: "hearthRoom.state.v1") == nil)
    }

    @Test func firstSyncSendsTheRoomAndACleanDeviceAdoptsTheAccountCopy() async throws {
        let f = try fixture()
        let other = try fixture()
        defer { f.clean(); other.clean() }
        let server = RoomServer()

        var room = HearthRoom.standard
        room.material = .paper
        f.store.apply(room: room, device: synced())
        #expect(f.store.status == .pending)
        await f.store.synchronize(with: server.account())
        #expect(server.room == room)
        #expect(server.revision == 1)
        #expect(f.store.status == .synced)

        other.store.apply(room: .standard, device: synced())
        await other.store.synchronize(with: server.account())
        #expect(other.store.room == room)
        #expect(other.store.conflict == nil)
        #expect(other.store.status == .synced)
    }

    @Test func aStaleAccountRevisionOffersBothCopies() async throws {
        let f = try fixture()
        defer { f.clean() }
        let server = RoomServer()
        f.store.apply(room: .standard, device: synced())
        await f.store.synchronize(with: server.account())

        var mine = HearthRoom.standard
        mine.shelves = .oak
        f.store.apply(room: mine, device: f.store.device)
        var theirs = HearthRoom.standard
        theirs.material = .leather
        theirs.featured = [4, 9]
        server.room = theirs
        server.revision = 2

        await f.store.synchronize(with: server.account())
        #expect(f.store.conflict == .init(theirs: theirs, revision: 2))
        #expect(f.store.room == mine)
        #expect(server.room == theirs)
        #expect(HearthRoomStore(defaults: f.defaults).room == mine)

        await f.store.keepLocalCopy(with: server.account())
        #expect(f.store.conflict == nil)
        #expect(f.store.status == .synced)
        #expect(server.revision == 3)
        #expect(server.room == mine.adoptingWebOnlyFields(from: theirs))
        #expect(f.store.room.featured == [4, 9])
    }

    @Test func aRejectedSaveOffersBothCopiesAndTheAccountCopyCanBeTaken() async throws {
        let f = try fixture()
        defer { f.clean() }
        let server = RoomServer()
        f.store.apply(room: .standard, device: synced())
        await f.store.synchronize(with: server.account())

        var mine = HearthRoom.standard
        mine.season = .winter
        f.store.apply(room: mine, device: f.store.device)
        var theirs = HearthRoom.standard
        theirs.shelves = .ebony
        server.beforeSave = {
            server.room = theirs
            server.revision = 2
        }

        await f.store.synchronize(with: server.account())
        #expect(f.store.conflict == .init(theirs: theirs, revision: 2))
        #expect(f.store.room == mine)

        f.store.useAccountCopy(from: server.account())
        #expect(f.store.room == theirs)
        #expect(f.store.conflict == nil)
        #expect(f.store.status == .synced)
        #expect(server.room == theirs)
        #expect(HearthRoomStore(defaults: f.defaults).room == theirs)
    }

    @Test func aServerWithoutRoomSettingsLeavesTheRoomLocal() async throws {
        let f = try fixture()
        defer { f.clean() }
        let server = RoomServer()
        server.offersRooms = false
        var room = HearthRoom.standard
        room.shelves = .glass
        f.store.apply(room: room, device: synced())
        await f.store.synchronize(with: server.account())
        #expect(f.store.status == .unsupported)
        #expect(f.store.room == room)
        #expect(server.room == nil)
    }

    @Test func focusTimerPausesResumesAndSurvivesARestart() throws {
        let f = try fixture()
        defer { f.clean() }
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        let timer = HearthFocusTimer(defaults: f.defaults, now: start)
        #expect(timer.phase == .idle)

        timer.start(minutes: 25, now: start)
        timer.pause(now: start.addingTimeInterval(600))
        #expect(timer.phase == .paused(remaining: 900))
        #expect(timer.remaining(at: start.addingTimeInterval(5000)) == 900)
        timer.resume(now: start.addingTimeInterval(1200))
        #expect(timer.phase == .running(endsAt: start.addingTimeInterval(2100)))

        let restored = HearthFocusTimer(defaults: f.defaults, now: start.addingTimeInterval(1500))
        #expect(restored.phase == .running(endsAt: start.addingTimeInterval(2100)))
        #expect(restored.remaining(at: start.addingTimeInterval(1500)) == 600)

        let later = HearthFocusTimer(defaults: f.defaults, now: start.addingTimeInterval(5000))
        #expect(later.phase == .idle)
        #expect(later.lastSitting?.focusedSeconds == 1500)
        #expect(later.lastSitting?.creditedSeconds == nil)
    }

    @Test func stoppingEarlyKeepsOnlyTheTimeActuallySpent() throws {
        let f = try fixture()
        defer { f.clean() }
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        let timer = HearthFocusTimer(defaults: f.defaults, now: start)
        timer.start(minutes: 60, now: start)
        timer.stop(now: start.addingTimeInterval(300))
        #expect(timer.phase == .idle)
        #expect(timer.lastSitting?.focusedSeconds == 300)

        timer.credit(sessions: [])
        #expect(timer.lastSitting?.creditedSeconds == 0)
        #expect(HearthFocusTimer(defaults: f.defaults, now: start.addingTimeInterval(400)).lastSitting?.creditedSeconds == 0)
    }

    @Test func focusCreditCountsOnlyRecordedSessionsInsideTheSitting() {
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        let spans = [DateInterval(start: start, duration: 1500)]
        let sessions = [
            session("read", "ebook", start, from: 0, to: 600, seconds: 600),
            session("listen", "audiobook", start, from: 300, to: 900, seconds: 600),
            session("idle", "ebook", start, from: 1000, to: 1500, seconds: 120),
            session("before", "audiobook", start, from: -900, to: -60, seconds: 840),
            session("empty", "ebook", start, from: 100, to: 400, seconds: 0),
        ]
        #expect(HearthFocusTimer.creditedSeconds(spans: spans, sessions: sessions) == 1020)
        #expect(HearthFocusTimer.creditedSeconds(spans: spans, sessions: []) == 0)
        #expect(HearthFocusTimer.creditedSeconds(spans: [], sessions: sessions) == 0)

        let spanning = [session("long", "audiobook", start, from: -600, to: 3000, seconds: 3600)]
        #expect(HearthFocusTimer.creditedSeconds(spans: spans, sessions: spanning) == 1500)
    }

    @Test func onlyReachedMilestonesAreOffered() {
        var tally = EnveAchievementTally()
        tally.audiobookSeconds = 12 * 3600
        let earned = HearthRoomMilestones.earned(
            tally: tally,
            completedSeries: [HearthRoomCompletedSeries(name: "The Long Road", bookCount: 3)],
            goal: nil
        )
        let ids = Set(earned.map(\.id))
        #expect(ids.contains("listening.hours.1"))
        #expect(ids.contains("listening.hours.10"))
        #expect(!ids.contains("listening.hours.50"))
        #expect(ids.contains("series.The Long Road"))
        #expect(!earned.contains { $0.kind == .goal })
        #expect(HearthRoomMilestones.earned(tally: EnveAchievementTally(), completedSeries: [], goal: nil).isEmpty)
    }

    private func synced() -> HearthRoomDevicePreferences {
        var device = HearthRoomDevicePreferences()
        device.display = .alongside
        device.syncConnectionID = UUID()
        return device
    }

    private func wire(_ room: HearthRoom) throws -> [String: Any] {
        let data = try JSONEncoder().encode(room)
        return try #require(try JSONSerialization.jsonObject(with: data) as? [String: Any])
    }

    @discardableResult
    private func decode(_ object: [String: Any]) throws -> HearthRoom {
        try JSONDecoder().decode(HearthRoom.self, from: JSONSerialization.data(withJSONObject: object))
    }

    private func session(
        _ id: String, _ mediaType: String, _ start: Date, from: TimeInterval, to: TimeInterval, seconds: Int
    ) -> HistorySession {
        HistorySession(
            id: id, bookId: "book", mediaType: mediaType,
            startTime: start.addingTimeInterval(from), endTime: start.addingTimeInterval(to),
            durationSeconds: seconds, startProgress: nil, endProgress: nil, progressDelta: nil,
            startLocation: nil, endLocation: nil, pagesRead: nil, source: .local
        )
    }

    private func fixture() throws -> (store: HearthRoomStore, defaults: UserDefaults, clean: () -> Void) {
        let suite = "HearthRoomTests.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        return (HearthRoomStore(defaults: defaults), defaults, { defaults.removePersistentDomain(forName: suite) })
    }
}
