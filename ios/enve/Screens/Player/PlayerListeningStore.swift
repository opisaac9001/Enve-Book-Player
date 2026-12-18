import Foundation
import Observation

struct PlayerSleepStart: Codable, Equatable {
    let position: TimeInterval
    let date: Date
}

@MainActor @Observable final class PlayerListeningStore {
    static let shared = PlayerListeningStore()

    private struct Record: Codable, Equatable {
        var heldPosition: TimeInterval?
        var sleepStarts: [PlayerSleepStart] = []

        var isEmpty: Bool { heldPosition == nil && sleepStarts.isEmpty }
    }

    static let sleepStartLimit = 8

    private let defaults: UserDefaults
    private let recordsKey = "playerListening.v1"
    private let hiddenKindsKey = "playerLandmarkHiddenKinds.v1"
    private var records: [String: Record]
    private var hiddenKinds: [String: Set<PlayerLandmark.Kind>]

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        records = defaults.data(forKey: recordsKey)
            .flatMap { try? JSONDecoder().decode([String: Record].self, from: $0) } ?? [:]
        hiddenKinds = defaults.data(forKey: hiddenKindsKey)
            .flatMap { try? JSONDecoder().decode([String: Set<PlayerLandmark.Kind>].self, from: $0) } ?? [:]
    }

    func heldPosition(for bookStableId: String, profileID: String) -> TimeInterval? {
        records[Self.key(bookStableId, profileID)]?.heldPosition
    }

    func setHeldPosition(_ position: TimeInterval?, for bookStableId: String, profileID: String) {
        update(bookStableId, profileID) { $0.heldPosition = position.map { max(0, $0) } }
    }

    func sleepStarts(for bookStableId: String, profileID: String) -> [PlayerSleepStart] {
        records[Self.key(bookStableId, profileID)]?.sleepStarts ?? []
    }

    func recordSleepStart(at position: TimeInterval, date: Date = Date(), for bookStableId: String, profileID: String) {
        update(bookStableId, profileID) { record in
            record.sleepStarts.removeAll { abs($0.position - position) < 5 }
            record.sleepStarts.append(PlayerSleepStart(position: max(0, position), date: date))
            record.sleepStarts = Array(record.sleepStarts.suffix(Self.sleepStartLimit))
        }
    }

    func hiddenLandmarkKinds(profileID: String) -> Set<PlayerLandmark.Kind> {
        hiddenKinds[profileID] ?? []
    }

    func setLandmarkKind(_ kind: PlayerLandmark.Kind, visible: Bool, profileID: String) {
        var hidden = hiddenKinds[profileID] ?? []
        if visible { hidden.remove(kind) } else { hidden.insert(kind) }
        hiddenKinds[profileID] = hidden.isEmpty ? nil : hidden
        defaults.set(try? JSONEncoder().encode(hiddenKinds), forKey: hiddenKindsKey)
    }

    private func update(_ bookStableId: String, _ profileID: String, _ transform: (inout Record) -> Void) {
        let key = Self.key(bookStableId, profileID)
        var record = records[key] ?? Record()
        transform(&record)
        guard record != records[key] ?? Record() else { return }
        records[key] = record.isEmpty ? nil : record
        defaults.set(try? JSONEncoder().encode(records), forKey: recordsKey)
    }

    private static func key(_ bookStableId: String, _ profileID: String) -> String {
        "\(profileID)|\(bookStableId)"
    }
}
