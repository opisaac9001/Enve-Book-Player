#if os(iOS)
import Foundation
import Observation

nonisolated struct ReaderNarrationSettings: Codable, Equatable, Sendable {
    var engine: String
    var rate: Float
    var appleVoiceIdentifier: String?
    var languageIdentifier: String?
    var kokoroVoice: String
    var enhancedVoice: String
    var phononVoice: String
    var speech: EbookTTSSpeechPreferences
}

struct ReaderPreset: Codable, Equatable, Identifiable {
    let id: UUID
    var name: String
    var appearance: ClassicReaderAppearance?
    var narration: ReaderNarrationSettings?
    var ambience: ReaderSceneAmbience?
}

@MainActor
@Observable
final class ReaderPresetStore {
    static let nameLimit = 40

    private static let storageKey = "reader.presets.v1"
    private static let startersSeededKey = "reader.scenes.startersSeeded.v1"
    private static let suggestionKey = "reader.scenes.eveningSuggestion.v1"
    private static let weatherGlimpseKey = "reader.scenes.weatherGlimpse.v1"
    private let defaults: UserDefaults
    private(set) var presets: [ReaderPreset]

    var suggestion: ReaderSceneSuggestion? {
        didSet { defaults.set(suggestion.flatMap { try? JSONEncoder().encode($0) }, forKey: Self.suggestionKey) }
    }

    var showsWeatherGlimpse: Bool {
        didSet { defaults.set(showsWeatherGlimpse, forKey: Self.weatherGlimpseKey) }
    }

    init(defaults: UserDefaults) {
        self.defaults = defaults
        presets = defaults.data(forKey: Self.storageKey)
            .flatMap { try? JSONDecoder().decode([ReaderPreset].self, from: $0) } ?? []
        suggestion = defaults.data(forKey: Self.suggestionKey)
            .flatMap { try? JSONDecoder().decode(ReaderSceneSuggestion.self, from: $0) }
        showsWeatherGlimpse = defaults.object(forKey: Self.weatherGlimpseKey) as? Bool ?? true
    }

    @discardableResult
    func save(name: String, appearance: ClassicReaderAppearance?, narration: ReaderNarrationSettings?) -> ReaderPreset? {
        let trimmed = Self.trimmedName(name)
        guard !trimmed.isEmpty, appearance != nil || narration != nil else { return nil }
        if let index = presets.firstIndex(where: { $0.name.localizedCaseInsensitiveCompare(trimmed) == .orderedSame }) {
            presets[index].name = trimmed
            presets[index].appearance = appearance
            presets[index].narration = narration
            persist()
            return presets[index]
        }
        let preset = ReaderPreset(id: UUID(), name: trimmed, appearance: appearance, narration: narration)
        presets.append(preset)
        persist()
        return preset
    }

    /// Replaces a stored scene by id. Rejects empty names and names already used by another scene.
    @discardableResult
    func update(_ preset: ReaderPreset) -> Bool {
        let trimmed = Self.trimmedName(preset.name)
        guard !trimmed.isEmpty,
            let index = presets.firstIndex(where: { $0.id == preset.id }),
            !presets.contains(where: { $0.id != preset.id && $0.name.localizedCaseInsensitiveCompare(trimmed) == .orderedSame })
        else { return false }
        var updated = preset
        updated.name = trimmed
        updated.ambience = preset.ambience.map(\.clamped)
        presets[index] = updated
        persist()
        return true
    }

    func delete(_ id: ReaderPreset.ID) {
        presets.removeAll { $0.id == id }
        if suggestion?.presetID == id { suggestion = nil }
        persist()
    }

    /// Adds the editable starter scenes once per profile, built on the reader's current look so unrelated settings survive.
    func seedStarterScenes(basedOn appearance: ClassicReaderAppearance) {
        guard !defaults.bool(forKey: Self.startersSeededKey) else { return }
        defaults.set(true, forKey: Self.startersSeededKey)
        let existing = Set(presets.map { $0.name.lowercased() })
        let starters = ReaderSceneStarter.allCases
            .filter { !existing.contains($0.name.lowercased()) }
            .map { $0.preset(basedOn: appearance) }
        guard !starters.isEmpty else { return }
        presets.append(contentsOf: starters)
        persist()
    }

    func pendingSuggestion(at date: Date = .now, calendar: Calendar = .current) -> ReaderPreset? {
        guard let suggestion, suggestion.isDue(at: date, calendar: calendar) else { return nil }
        return presets.first { $0.id == suggestion.presetID }
    }

    func markSuggestionOffered(at date: Date = .now) {
        suggestion?.lastOfferedAt = date
    }

    private static func trimmedName(_ name: String) -> String {
        String(name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(nameLimit))
    }

    private func persist() {
        defaults.set(try? JSONEncoder().encode(presets), forKey: Self.storageKey)
    }
}
#endif
