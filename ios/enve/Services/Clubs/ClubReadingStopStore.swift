import Foundation
import Observation

struct ClubReadingStop: Codable, Equatable {
    var fraction: Double
    var label: String
    var pausesPlayback: Bool

    func conceals(_ position: Double) -> Bool { position > fraction }

    static func reached(previous: TimeInterval, current: TimeInterval, stop: TimeInterval) -> Bool {
        // Only continuous playback crosses the stop; seeks and practice rewinds jump further or move backwards.
        previous < stop && current >= stop && current - previous <= 3
    }

    static func isAvailable(to session: ProfileSession) -> Bool {
        session.profile.role == .adult && !session.isRetired
    }
}

struct ClubReadingStopMark: Identifiable, Hashable {
    let title: String
    let fraction: Double
    var id: Double { fraction }
}

@MainActor @Observable final class ClubReadingStopStore {
    static let shared = ClubReadingStopStore()

    private let defaults: UserDefaults
    private let storageKey = "clubReadingStops.v1"
    private var stops: [String: ClubReadingStop]

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        stops = defaults.data(forKey: storageKey)
            .flatMap { try? JSONDecoder().decode([String: ClubReadingStop].self, from: $0) } ?? [:]
    }

    func stop(for bookStableId: String, profileID: String) -> ClubReadingStop? {
        stops[Self.key(bookStableId, profileID)]
    }

    func set(_ stop: ClubReadingStop?, for bookStableId: String, profileID: String) {
        stops[Self.key(bookStableId, profileID)] = stop.map {
            ClubReadingStop(fraction: min(max($0.fraction, 0), 1), label: $0.label, pausesPlayback: $0.pausesPlayback)
        }
        defaults.set(try? JSONEncoder().encode(stops), forKey: storageKey)
    }

    private static func key(_ bookStableId: String, _ profileID: String) -> String {
        "\(profileID)|\(bookStableId)"
    }
}
