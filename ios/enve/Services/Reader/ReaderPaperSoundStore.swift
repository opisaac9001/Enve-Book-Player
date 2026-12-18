import Foundation
import Observation

@MainActor
@Observable
final class ReaderPaperSoundStore {
    static let shared = ReaderPaperSoundStore()

    private enum Key {
        static let pageTurnEnabled = "reader.paperSound.pageTurn.enabled"
        static let pageTurnVolume = "reader.paperSound.pageTurn.volume"
        static let riffleEnabled = "reader.paperSound.riffle.enabled"
        static let riffleVolume = "reader.paperSound.riffle.volume"
    }

    private static let defaultVolume = 0.5
    private var revision = 0

    private var defaults: UserDefaults {
        _ = revision
        return ProfileSwitchCoordinator.shared.activeSession.defaults
    }

    var pageTurnEnabled: Bool {
        get { defaults.bool(forKey: Key.pageTurnEnabled) }
        set { write(newValue, Key.pageTurnEnabled) }
    }

    var pageTurnVolume: Double {
        get { defaults.object(forKey: Key.pageTurnVolume) as? Double ?? Self.defaultVolume }
        set { write(min(1, max(0, newValue)), Key.pageTurnVolume) }
    }

    var riffleEnabled: Bool {
        get { defaults.bool(forKey: Key.riffleEnabled) }
        set { write(newValue, Key.riffleEnabled) }
    }

    var riffleVolume: Double {
        get { defaults.object(forKey: Key.riffleVolume) as? Double ?? Self.defaultVolume }
        set { write(min(1, max(0, newValue)), Key.riffleVolume) }
    }

    private func write(_ value: Any, _ key: String) {
        defaults.set(value, forKey: key)
        revision += 1
    }
}
