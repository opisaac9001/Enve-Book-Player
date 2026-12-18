import CoreText
import Foundation
import Testing

@testable import enve

@Suite(.serialized) @MainActor
struct ReaderScenesTests {
    private static func makeDefaults() throws -> (UserDefaults, String) {
        let suiteName = "ReaderScenesTests.\(UUID().uuidString)"
        return (try #require(UserDefaults(suiteName: suiteName)), suiteName)
    }

    private static var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .gmt
        return calendar
    }

    private static func date(day: Int, hour: Int, minute: Int = 0) throws -> Date {
        try #require(calendar.date(from: DateComponents(year: 2026, month: 12, day: day, hour: hour, minute: minute)))
    }

    @Test func presetsSavedBeforeScenesStillDecode() throws {
        let (defaults, suiteName) = try Self.makeDefaults()
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let id = UUID()
        defaults.set(Data(#"[{"id":"\#(id.uuidString)","name":"Night"}]"#.utf8), forKey: "reader.presets.v1")

        let store = ReaderPresetStore(defaults: defaults)
        #expect(store.presets.map(\.id) == [id])
        #expect(store.presets.first?.ambience == nil)
    }

    @Test func starterScenesSeedOncePreservingExistingScenesAndBaseSettings() throws {
        let (defaults, suiteName) = try Self.makeDefaults()
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let store = ReaderPresetStore(defaults: defaults)
        var base = ClassicReaderAppearance()
        base.tapEdgesTurnPages = false
        base.fontSize = 1.3
        let mine = try #require(store.save(name: "firelight", appearance: base, narration: nil))

        store.seedStarterScenes(basedOn: base)
        #expect(store.presets.map(\.name) == ["firelight", "Rainy evening", "Quiet study"])
        #expect(store.presets.first?.id == mine.id)
        let rainy = try #require(store.presets.first { $0.name == "Rainy evening" })
        #expect(rainy.appearance?.theme == .midnight)
        #expect(rainy.appearance?.tapEdgesTurnPages == false)
        #expect(rainy.appearance?.fontSize == 1.3)
        #expect(rainy.ambience?.presetID == "rainfall")

        store.delete(rainy.id)
        store.seedStarterScenes(basedOn: base)
        #expect(ReaderPresetStore(defaults: defaults).presets.count == 2)
    }

    @Test func updateRenamesClampsAndRejectsDuplicateNames() throws {
        let (defaults, suiteName) = try Self.makeDefaults()
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let store = ReaderPresetStore(defaults: defaults)
        let first = try #require(store.save(name: "One", appearance: ClassicReaderAppearance(), narration: nil))
        _ = try #require(store.save(name: "Two", appearance: ClassicReaderAppearance(), narration: nil))

        var edited = first
        edited.name = " two "
        #expect(!store.update(edited))
        edited.name = "  Harbour  "
        edited.ambience = ReaderSceneAmbience(presetID: "ocean-waves", relativeVolume: 1.8)
        #expect(store.update(edited))

        let reloaded = try #require(ReaderPresetStore(defaults: defaults).presets.first { $0.id == first.id })
        #expect(reloaded.name == "Harbour")
        #expect(reloaded.ambience == ReaderSceneAmbience(presetID: "ocean-waves", relativeVolume: 1))
    }

    @Test func saveByNameKeepsAnExistingSceneSound() throws {
        let (defaults, suiteName) = try Self.makeDefaults()
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let store = ReaderPresetStore(defaults: defaults)
        var scene = try #require(store.save(name: "Rain", appearance: ClassicReaderAppearance(), narration: nil))
        scene.ambience = ReaderSceneAmbience(presetID: "rainfall", relativeVolume: 0.4)
        #expect(store.update(scene))

        _ = store.save(name: "rain", appearance: ClassicReaderAppearance(), narration: nil)
        #expect(store.presets.first?.ambience?.presetID == "rainfall")
    }

    @Test func eveningSuggestionIsOfferedOncePerEvening() throws {
        let suggestion = ReaderSceneSuggestion(presetID: UUID(), minuteOfDay: 20 * 60)
        #expect(!suggestion.isDue(at: try Self.date(day: 10, hour: 19), calendar: Self.calendar))
        #expect(suggestion.isDue(at: try Self.date(day: 10, hour: 21), calendar: Self.calendar))
        #expect(suggestion.isDue(at: try Self.date(day: 11, hour: 1, minute: 30), calendar: Self.calendar))
        #expect(!suggestion.isDue(at: try Self.date(day: 11, hour: 2, minute: 30), calendar: Self.calendar))

        var offered = suggestion
        offered.lastOfferedAt = try Self.date(day: 10, hour: 20, minute: 5)
        #expect(!offered.isDue(at: try Self.date(day: 10, hour: 23), calendar: Self.calendar))
        #expect(offered.isDue(at: try Self.date(day: 11, hour: 20, minute: 1), calendar: Self.calendar))
    }

    @Test func storeOffersTheChosenSceneAndForgetsDeletedOnes() throws {
        let (defaults, suiteName) = try Self.makeDefaults()
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let store = ReaderPresetStore(defaults: defaults)
        let scene = try #require(store.save(name: "Evening", appearance: ClassicReaderAppearance(), narration: nil))
        store.suggestion = ReaderSceneSuggestion(presetID: scene.id, minuteOfDay: 20 * 60)
        let evening = try Self.date(day: 10, hour: 21)

        #expect(store.pendingSuggestion(at: evening, calendar: Self.calendar)?.id == scene.id)
        store.markSuggestionOffered(at: evening)
        #expect(ReaderPresetStore(defaults: defaults).pendingSuggestion(at: evening, calendar: Self.calendar) == nil)

        store.delete(scene.id)
        #expect(ReaderPresetStore(defaults: defaults).suggestion == nil)
    }

    @Test func weatherGlimpseMapsOnlyRainFireAndSeaAndExpires() {
        #expect(ReaderSceneWeather(ambientPresetID: "rainfall") == .rain)
        #expect(ReaderSceneWeather(ambientPresetID: "fireplace") == .fire)
        #expect(ReaderSceneWeather(ambientPresetID: "ocean-waves") == .sea)
        #expect(ReaderSceneWeather(ambientPresetID: "rainforest") == nil)

        let start = Date(timeIntervalSinceReferenceDate: 1_000)
        let glimpse = ReaderSceneGlimpse(weather: .rain, startedAt: start)
        #expect(glimpse.isVisible(at: start.addingTimeInterval(1)))
        #expect(!glimpse.isVisible(at: start.addingTimeInterval(ReaderSceneGlimpse.duration)))
    }

    @Test func weatherGlimpseSettingPersistsPerProfile() throws {
        let (defaults, suiteName) = try Self.makeDefaults()
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let store = ReaderPresetStore(defaults: defaults)
        #expect(store.showsWeatherGlimpse)
        store.showsWeatherGlimpse = false
        #expect(!ReaderPresetStore(defaults: defaults).showsWeatherGlimpse)
    }

    @Test func glyphCoverageReportsCharactersTheFontCannotDraw() {
        let font = CTFontCreateWithName("Courier" as CFString, 17, nil)
        #expect(ReaderSceneGlyphCoverage.missingCharacters(in: "Plain text", font: font).isEmpty)
        #expect(ReaderSceneGlyphCoverage.missingCharacters(in: "Read 読書 読", font: font) == ["読", "書"])
    }
}
