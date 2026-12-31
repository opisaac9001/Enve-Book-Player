import Foundation

@MainActor
@Observable
final class HearthRoomStore {
    struct Conflict: Equatable {
        let theirs: HearthRoom
        let revision: Int
    }

    enum SyncStatus: Equatable {
        case local, synced, pending, unsupported, failed
    }

    private struct Link: Codable {
        var accountKey: String
        var revision: Int
    }

    private struct Stored: Codable {
        var room: HearthRoom
        var device: HearthRoomDevicePreferences
        var link: Link?
        var isDirty: Bool
    }

    private static let key = "hearthRoom.state.v1"

    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private var link: Link?
    @ObservationIgnored private var isDirty: Bool
    @ObservationIgnored private var isSynchronizing = false

    private(set) var room: HearthRoom
    private(set) var device: HearthRoomDevicePreferences
    private(set) var conflict: Conflict?
    private(set) var status: SyncStatus

    init(defaults: UserDefaults) {
        self.defaults = defaults
        let stored = defaults.data(forKey: Self.key).flatMap { try? JSONDecoder().decode(Stored.self, from: $0) }
        let room = stored?.room ?? .standard
        // A stored copy that breaks the contract would be rejected by every later save.
        self.room = room.isWithinContract ? room : .standard
        device = stored?.device ?? HearthRoomDevicePreferences()
        link = stored?.link
        isDirty = stored?.isDirty ?? false
        status = stored?.device.syncConnectionID == nil ? .local : (stored?.isDirty == true ? .pending : .synced)
    }

    var isShown: Bool { device.display != .off }

    func apply(room newRoom: HearthRoom, device newDevice: HearthRoomDevicePreferences) {
        precondition(newRoom.isWithinContract)
        if newRoom != room {
            room = newRoom
            isDirty = true
        }
        if newDevice.syncConnectionID != device.syncConnectionID {
            link = nil
            conflict = nil
        }
        device = newDevice
        status = newDevice.syncConnectionID == nil ? .local : (isDirty || link == nil ? .pending : .synced)
        persist()
    }

    func cycleLighting() {
        device.lighting = device.lighting.next
        persist()
    }

    func selectTrophy(_ id: String?) {
        guard device.trophyID != id else { return }
        device.trophyID = id
        persist()
    }

    func framePassage(_ passage: HearthRoomDevicePreferences.PassageReference?) {
        guard device.passage != passage else { return }
        device.passage = passage
        persist()
    }

    func synchronize(with account: HearthRoomAccount) async {
        guard !isSynchronizing, conflict == nil else { return }
        let connection = device.syncConnectionID
        isSynchronizing = true
        defer { isSynchronizing = false }
        do {
            let copy = try await account.load()
            guard connection == device.syncConnectionID else { return }
            guard let remote = copy else {
                status = .unsupported
                return
            }
            try await reconcile(remote, with: account)
        } catch {
            guard connection == device.syncConnectionID else { return }
            status = .failed
        }
    }

    func keepLocalCopy(with account: HearthRoomAccount) async {
        guard let pending = conflict, !isSynchronizing else { return }
        let connection = device.syncConnectionID
        isSynchronizing = true
        defer { isSynchronizing = false }
        room = room.adoptingWebOnlyFields(from: pending.theirs)
        isDirty = true
        conflict = nil
        status = .pending
        persist()
        do {
            try await push(base: pending.revision, to: account)
        } catch {
            guard connection == device.syncConnectionID else { return }
            status = .failed
        }
    }

    func useAccountCopy(from account: HearthRoomAccount) {
        guard let pending = conflict else { return }
        conflict = nil
        adopt(pending.theirs, revision: pending.revision, from: account)
    }

    private func reconcile(_ remote: HearthRoomEnvelope, with account: HearthRoomAccount) async throws {
        guard let theirs = remote.room else {
            try await push(base: remote.revision, to: account)
            return
        }
        if theirs == room || !isDirty {
            adopt(theirs, revision: remote.revision, from: account)
            return
        }
        if let link, link.accountKey == account.key, link.revision == remote.revision {
            try await push(base: remote.revision, to: account)
        } else {
            conflict = Conflict(theirs: theirs, revision: remote.revision)
            status = .pending
        }
    }

    private func push(base revision: Int, to account: HearthRoomAccount) async throws {
        let sent = room
        let connection = device.syncConnectionID
        let result = try await account.save(revision, sent)
        guard connection == device.syncConnectionID else { return }
        switch result {
        case .saved(let saved):
            link = Link(accountKey: account.key, revision: saved.revision)
            if room == sent {
                room = saved.room ?? sent
                isDirty = false
                status = .synced
            } else {
                status = .pending
            }
            persist()
        case .conflict:
            let copy = try await account.load()
            guard connection == device.syncConnectionID else { return }
            guard let latest = copy, let theirs = latest.room else {
                status = .failed
                return
            }
            if theirs == room {
                adopt(theirs, revision: latest.revision, from: account)
            } else {
                conflict = Conflict(theirs: theirs, revision: latest.revision)
                status = .pending
            }
        }
    }

    private func adopt(_ theirs: HearthRoom, revision: Int, from account: HearthRoomAccount) {
        room = theirs
        link = Link(accountKey: account.key, revision: revision)
        isDirty = false
        status = .synced
        persist()
    }

    private func persist() {
        let stored = Stored(room: room, device: device, link: link, isDirty: isDirty)
        guard let data = try? JSONEncoder().encode(stored) else { return }
        defaults.set(data, forKey: Self.key)
    }
}

extension ProfileSession {
    var hearthRoomConnections: [ServerConnection] {
        guard serverSyncEnabled, !isRetired else { return [] }
        return providerConnections.connections.filter { $0.type == .enveLibrary && !$0.isArchived }
    }

    func hearthRoomAccount(for connectionID: UUID?) -> HearthRoomAccount? {
        guard let connectionID,
            let connection = hearthRoomConnections.first(where: { $0.id == connectionID }),
            let provider = providerConnections.provider(for: connectionID) as? EnveLibraryProvider
        else { return nil }
        return HearthRoomAccount(
            key: connectionID.uuidString + "|" + (connection.userId ?? ""),
            name: connection.name,
            load: {
                do {
                    return try await provider.roomSettings()
                } catch EnveLibraryProvider.FeatureError.unavailable {
                    return nil
                }
            },
            save: { try await provider.saveRoomSettings(revision: $0, room: $1) }
        )
    }
}
