import Foundation
import Testing
@testable import enve

@MainActor
struct SmartRewindTests {
    @Test func interruptionUsesItsOwnAmountAcrossPauseDurations() throws {
        var prefs = try JSONDecoder().decode(UserPreferences.self, from: Data("{}".utf8))
        #expect(prefs.rewindSeconds(after: 1, interrupted: true) == 3)
        prefs.interruptionRewind = 7
        let restored = try JSONDecoder().decode(UserPreferences.self, from: JSONEncoder().encode(prefs))
        #expect(restored.rewindSeconds(after: 600, interrupted: true) == 7)
        #expect(restored.rewindSeconds(after: 29, interrupted: false) == 0)
        #expect(restored.rewindSeconds(after: 30, interrupted: false) == 5)
        #expect(restored.rewindSeconds(after: 300, interrupted: false) == 15)
        prefs.smartRewindEnabled = false
        #expect(prefs.rewindSeconds(after: 600, interrupted: true) == 0)
        #expect(prefs.rewindSeconds(after: 600, interrupted: false) == 0)
    }
}
