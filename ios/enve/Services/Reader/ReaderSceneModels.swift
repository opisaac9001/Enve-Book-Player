#if os(iOS)
import Foundation

nonisolated struct ReaderSceneAmbience: Codable, Equatable, Sendable {
    var presetID: String
    var relativeVolume: Double

    var clamped: ReaderSceneAmbience {
        ReaderSceneAmbience(presetID: presetID, relativeVolume: min(max(relativeVolume, 0), 1))
    }
}

nonisolated struct ReaderSceneSuggestion: Codable, Equatable, Sendable {
    static let window: TimeInterval = 6 * 60 * 60

    var presetID: UUID
    var minuteOfDay: Int
    var lastOfferedAt: Date?

    func windowStart(containing date: Date, calendar: Calendar) -> Date? {
        guard let today = calendar.date(byAdding: .minute, value: minuteOfDay, to: calendar.startOfDay(for: date)) else {
            return nil
        }
        return date >= today ? today : calendar.date(byAdding: .day, value: -1, to: today)
    }

    /// Offered once per evening, within a few hours of the chosen time.
    func isDue(at date: Date, calendar: Calendar) -> Bool {
        guard let start = windowStart(containing: date, calendar: calendar),
            date.timeIntervalSince(start) < Self.window
        else { return false }
        return lastOfferedAt.map { $0 < start } ?? true
    }
}

nonisolated enum ReaderSceneWeather: Equatable, Sendable {
    case rain, fire, sea

    init?(ambientPresetID: String) {
        switch ambientPresetID {
        case "rainfall": self = .rain
        case "fireplace": self = .fire
        case "ocean-waves": self = .sea
        default: return nil
        }
    }
}

nonisolated struct ReaderSceneGlimpse: Equatable, Sendable {
    static let duration: TimeInterval = 2.6

    let id = UUID()
    let weather: ReaderSceneWeather
    let startedAt: Date

    func isVisible(at date: Date) -> Bool {
        let elapsed = date.timeIntervalSince(startedAt)
        return elapsed >= 0 && elapsed < Self.duration
    }
}

enum ReaderSceneStarter: CaseIterable {
    case rainyEvening, firelight, quietStudy

    var name: String {
        switch self {
        case .rainyEvening: "Rainy evening"
        case .firelight: "Firelight"
        case .quietStudy: "Quiet study"
        }
    }

    func preset(basedOn base: ClassicReaderAppearance) -> ReaderPreset {
        var appearance = base
        appearance.themeMode = .fixed
        appearance.studio.customTheme = nil
        let ambience: ReaderSceneAmbience?
        switch self {
        case .rainyEvening:
            appearance.theme = .midnight
            appearance.fontFamily = .serif
            appearance.usesCustomFont = false
            appearance.lineHeight = 1.55
            appearance.brightness = min(base.brightness, 0.85)
            ambience = ReaderSceneAmbience(presetID: "rainfall", relativeVolume: 0.3)
        case .firelight:
            appearance.theme = .sepia
            appearance.fontFamily = .serif
            appearance.usesCustomFont = false
            appearance.lineHeight = 1.5
            ambience = ReaderSceneAmbience(presetID: "fireplace", relativeVolume: 0.35)
        case .quietStudy:
            appearance.theme = .paper
            appearance.fontFamily = .sansSerif
            appearance.usesCustomFont = false
            appearance.lineHeight = 1.45
            appearance.brightness = 1
            ambience = nil
        }
        return ReaderPreset(id: UUID(), name: name, appearance: appearance, narration: nil, ambience: ambience)
    }
}
#endif
