import Foundation

struct PlayerBrowseState: Equatable {
    let bookStableId: String
    var position: TimeInterval
    let createdHold: Bool
    var practiceStart: TimeInterval? = nil

    var practiceSpan: ClosedRange<TimeInterval>? {
        guard let practiceStart, position - practiceStart >= PlayerPracticeSession.minimumSpan else { return nil }
        return practiceStart...position
    }
}

struct PlayerReturnDestination: Identifiable, Equatable {
    enum Kind: Equatable {
        case held, live
    }

    let kind: Kind
    let position: TimeInterval

    var id: Kind { kind }

    var title: String {
        switch kind {
        case .held: "Back to where I left"
        case .live: "Catch up to audio"
        }
    }
}

enum PlayerReturnPlanner {
    static let divergence: TimeInterval = 5

    /// Held and live destinations are offered together only once the narrator has moved on from the held place.
    static func destinations(held: TimeInterval?, live: TimeInterval, browsing: Bool) -> [PlayerReturnDestination] {
        var result: [PlayerReturnDestination] = []
        if let held, abs(live - held) >= divergence {
            result.append(PlayerReturnDestination(kind: .held, position: held))
        }
        if browsing {
            result.append(PlayerReturnDestination(kind: .live, position: live))
        }
        return result
    }
}
