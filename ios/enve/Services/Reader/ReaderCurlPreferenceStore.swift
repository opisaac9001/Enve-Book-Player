import Foundation
import Observation

@MainActor
@Observable
final class ReaderCurlPreferenceStore {
    static let shared = ReaderCurlPreferenceStore()

    private enum Key {
        static let speed = "reader.curl.speed"
        static let stiffness = "reader.curl.stiffness"
        static let dragSensitivity = "reader.curl.dragSensitivity"
        static let cornerLift = "reader.curl.cornerLift"
        static let haptics = "reader.curl.haptics"
        static let reverseTexture = "reader.curl.reverseTexture"
        static let fingerShadow = "reader.curl.fingerShadow"
        static let demoSeen = "reader.curl.demoSeen"
    }

    private let suppliedDefaults: UserDefaults?
    private var revision = 0

    init(defaults: UserDefaults? = nil) {
        suppliedDefaults = defaults
    }

    private var defaults: UserDefaults {
        _ = revision
        return suppliedDefaults ?? ProfileSwitchCoordinator.shared.activeSession.defaults
    }

    var tuning: ReaderCurlTuning {
        get {
            let standard = ReaderCurlTuning.standard
            return ReaderCurlTuning(
                speed: double(Key.speed) ?? standard.speed,
                stiffness: double(Key.stiffness) ?? standard.stiffness,
                dragSensitivity: double(Key.dragSensitivity) ?? standard.dragSensitivity,
                cornerLift: double(Key.cornerLift) ?? standard.cornerLift,
                haptics: bool(Key.haptics) ?? standard.haptics,
                reverseTexture: bool(Key.reverseTexture) ?? standard.reverseTexture,
                fingerShadow: bool(Key.fingerShadow) ?? standard.fingerShadow
            )
        }
        set {
            let tuning = ReaderCurlTuning(
                speed: newValue.speed, stiffness: newValue.stiffness, dragSensitivity: newValue.dragSensitivity,
                cornerLift: newValue.cornerLift, haptics: newValue.haptics,
                reverseTexture: newValue.reverseTexture, fingerShadow: newValue.fingerShadow
            )
            let store = defaults
            store.set(tuning.speed, forKey: Key.speed)
            store.set(tuning.stiffness, forKey: Key.stiffness)
            store.set(tuning.dragSensitivity, forKey: Key.dragSensitivity)
            store.set(tuning.cornerLift, forKey: Key.cornerLift)
            store.set(tuning.haptics, forKey: Key.haptics)
            store.set(tuning.reverseTexture, forKey: Key.reverseTexture)
            store.set(tuning.fingerShadow, forKey: Key.fingerShadow)
            revision += 1
        }
    }

    var hasSeenDemo: Bool {
        get { defaults.bool(forKey: Key.demoSeen) }
        set {
            defaults.set(newValue, forKey: Key.demoSeen)
            revision += 1
        }
    }

    func resetTuning() {
        let store = defaults
        for key in [Key.speed, Key.stiffness, Key.dragSensitivity, Key.cornerLift, Key.haptics, Key.reverseTexture, Key.fingerShadow] {
            store.removeObject(forKey: key)
        }
        revision += 1
    }

    private func double(_ key: String) -> Double? { defaults.object(forKey: key) as? Double }
    private func bool(_ key: String) -> Bool? { defaults.object(forKey: key) as? Bool }
}
