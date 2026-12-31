import Foundation

enum QuietIdleContent: String, CaseIterable, Identifiable {
    case art, calendar, passage

    var id: String { rawValue }

    var title: String {
        switch self {
        case .art: "Cover art"
        case .calendar: "Calendar"
        case .passage: "A passage"
        }
    }
}

enum QuietIdleDelay: Int, CaseIterable, Identifiable {
    case fifteenSeconds = 15
    case thirtySeconds = 30
    case oneMinute = 60
    case twoMinutes = 120

    var id: Int { rawValue }

    var title: String {
        switch self {
        case .fifteenSeconds: "15 seconds"
        case .thirtySeconds: "30 seconds"
        case .oneMinute: "1 minute"
        case .twoMinutes: "2 minutes"
        }
    }
}

struct QuietIdlePassage: Equatable {
    static let maximumLength = 600

    let text: String
    let attribution: String?

    init?(text: String, attribution: String? = nil) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        self.text = String(trimmed.prefix(Self.maximumLength))
        let source = attribution?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        self.attribution = source.isEmpty ? nil : source
    }
}

struct QuietDisplayPreferences: Equatable {
    var showsHighlights = false
    // nil until the reader turns the idle screen on; nothing is shown without that choice.
    var idleContent: QuietIdleContent?
    var idleDelay: QuietIdleDelay = .thirtySeconds
    var idlePassage: QuietIdlePassage?
}

struct QuietDisplayStore {
    let defaults: UserDefaults

    private enum Key {
        static let showsHighlights = "quietDisplay.showsHighlights"
        static let idleContent = "quietDisplay.idleContent"
        static let idleDelay = "quietDisplay.idleDelay"
        static let idlePassage = "quietDisplay.idlePassage"
        static let idlePassageAttribution = "quietDisplay.idlePassageAttribution"
    }

    func load() -> QuietDisplayPreferences {
        QuietDisplayPreferences(
            showsHighlights: defaults.bool(forKey: Key.showsHighlights),
            idleContent: defaults.string(forKey: Key.idleContent).flatMap(QuietIdleContent.init(rawValue:)),
            idleDelay: QuietIdleDelay(rawValue: defaults.integer(forKey: Key.idleDelay)) ?? .thirtySeconds,
            idlePassage: defaults.string(forKey: Key.idlePassage).flatMap {
                QuietIdlePassage(text: $0, attribution: defaults.string(forKey: Key.idlePassageAttribution))
            }
        )
    }

    func save(_ preferences: QuietDisplayPreferences) {
        defaults.set(preferences.showsHighlights, forKey: Key.showsHighlights)
        setOrRemove(preferences.idleContent?.rawValue, forKey: Key.idleContent)
        defaults.set(preferences.idleDelay.rawValue, forKey: Key.idleDelay)
        setOrRemove(preferences.idlePassage?.text, forKey: Key.idlePassage)
        setOrRemove(preferences.idlePassage?.attribution, forKey: Key.idlePassageAttribution)
    }

    @discardableResult
    func update(_ change: (inout QuietDisplayPreferences) -> Void) -> QuietDisplayPreferences {
        var preferences = load()
        change(&preferences)
        save(preferences)
        return preferences
    }

    private func setOrRemove(_ value: String?, forKey key: String) {
        if let value {
            defaults.set(value, forKey: key)
        } else {
            defaults.removeObject(forKey: key)
        }
    }
}

struct QuietIdleConditions: Equatable {
    var isSceneActive: Bool
    var isProtectedDataAvailable: Bool
    var isProfileAvailable: Bool
    var isAssistiveNavigationRunning: Bool
}

enum QuietIdlePolicy {
    static func allowsIdleScreen(_ preferences: QuietDisplayPreferences, _ conditions: QuietIdleConditions) -> Bool {
        preferences.idleContent != nil
            && conditions.isSceneActive
            && conditions.isProtectedDataAvailable
            && conditions.isProfileAvailable
    }

    // An unprompted cover would pull VoiceOver or Switch Control focus away, so those readers open it themselves.
    static func armsAutomatically(_ preferences: QuietDisplayPreferences, _ conditions: QuietIdleConditions) -> Bool {
        allowsIdleScreen(preferences, conditions) && !conditions.isAssistiveNavigationRunning
    }

    static func resolvedContent(_ preferences: QuietDisplayPreferences, hasArt: Bool) -> QuietIdleContent? {
        switch preferences.idleContent {
        case nil: nil
        case .art: hasArt ? .art : .calendar
        case .passage: preferences.idlePassage == nil ? .calendar : .passage
        case .calendar: .calendar
        }
    }
}
