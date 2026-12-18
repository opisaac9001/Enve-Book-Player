import Foundation
import Testing

@testable import enve

@Suite(.serialized) @MainActor
struct ReaderPresetsAndSleepTimerTests {
    private static func makeDefaults() throws -> (UserDefaults, String) {
        let suiteName = "ReaderPresetsAndSleepTimerTests.\(UUID().uuidString)"
        return (try #require(UserDefaults(suiteName: suiteName)), suiteName)
    }

    @Test func paragraphTimerArmedBeforeStartFinishesTheFirstParagraph() {
        var timer = EbookTTSSleepTimer(mode: .endOfParagraph, currentHref: nil, currentParagraphKey: nil)
        let pause14 = timer.shouldPause(beforeParagraph: "a|One", in: "a")
        #expect(!pause14)
        let pause15 = timer.shouldPause(beforeParagraph: "a|One", in: "a")
        #expect(!pause15)
        let pause16 = timer.shouldPause(beforeParagraph: "a|Two", in: "a")
        #expect(pause16)
    }

    @Test func paragraphTimerArmedMidParagraphStopsAtTheNextOne() {
        var timer = EbookTTSSleepTimer(mode: .endOfParagraph, currentHref: "a", currentParagraphKey: "a|One")
        let pause21 = timer.shouldPause(beforeParagraph: "a|One", in: "a")
        #expect(!pause21)
        let pause22 = timer.shouldPause(beforeParagraph: "a|Two", in: "a")
        #expect(pause22)
    }

    @Test func chapterTimerCountsReadingOrderChanges() {
        var timer = EbookTTSSleepTimer(mode: .chapters(2), currentHref: "a", currentParagraphKey: "a|One")
        let pause27 = timer.shouldPause(beforeParagraph: "a|Two", in: "a")
        #expect(!pause27)
        let pause28 = timer.shouldPause(beforeParagraph: "b|Three", in: "b")
        #expect(!pause28)
        #expect(timer.chaptersLeft == 1)
        let pause30 = timer.shouldPause(beforeParagraph: "b|Four", in: "b")
        #expect(!pause30)
        let pause31 = timer.shouldPause(beforeParagraph: "c|Five", in: "c")
        #expect(pause31)
    }

    @Test func chapterTimerArmedBeforeStartAdoptsTheFirstChapter() {
        var timer = EbookTTSSleepTimer(mode: .chapters(1), currentHref: nil, currentParagraphKey: nil)
        let pause36 = timer.shouldPause(beforeParagraph: "b|One", in: "b")
        #expect(!pause36)
        let pause37 = timer.shouldPause(beforeParagraph: "b|Two", in: "b")
        #expect(!pause37)
        let pause38 = timer.shouldPause(beforeParagraph: "c|Three", in: "c")
        #expect(pause38)
    }

    @Test func serviceArmsAndClearsTheSleepTimer() throws {
        let (defaults, suiteName) = try Self.makeDefaults()
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let tts = EbookTTSService(userDefaults: defaults)
        tts.setSleepTimer(.chapters(3))
        #expect(tts.sleepTimer?.chaptersLeft == 3)
        tts.stop()
        #expect(tts.sleepTimer == nil)
    }

    @Test func presetsPersistPerDefaultsAndReplaceByName() throws {
        let (defaults, suiteName) = try Self.makeDefaults()
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let (other, otherSuite) = try Self.makeDefaults()
        defer { other.removePersistentDomain(forName: otherSuite) }

        let store = ReaderPresetStore(defaults: defaults)
        var appearance = ClassicReaderAppearance()
        appearance.fontSize = 1.4
        #expect(store.save(name: "  ", appearance: appearance, narration: nil) == nil)
        #expect(store.save(name: "Night", appearance: nil, narration: nil) == nil)
        let first = try #require(store.save(name: "Night", appearance: appearance, narration: nil))

        appearance.fontSize = 1.2
        let replaced = try #require(store.save(name: "night", appearance: appearance, narration: nil))
        #expect(replaced.id == first.id)

        let reloaded = ReaderPresetStore(defaults: defaults)
        #expect(reloaded.presets.count == 1)
        #expect(reloaded.presets.first?.appearance?.fontSize == 1.2)
        #expect(ReaderPresetStore(defaults: other).presets.isEmpty)

        reloaded.delete(first.id)
        #expect(ReaderPresetStore(defaults: defaults).presets.isEmpty)
    }

    @Test func narrationSettingsRoundTripThroughTheService() throws {
        let (defaults, suiteName) = try Self.makeDefaults()
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let tts = EbookTTSService(userDefaults: defaults)
        var settings = tts.narrationSettings
        settings.engine = EbookTTSEngineChoice.apple.rawValue
        settings.rate = 1.75
        settings.kokoroVoice = KokoroTTSVoice.bella.rawValue
        settings.speech.sentencePause = 0.5

        #expect(tts.applyNarrationSettings(settings))
        #expect(tts.rate == 1.75)
        #expect(tts.kokoroVoice == .bella)
        #expect(tts.speechPreferences.sentencePause == 0.5)

        let restored = EbookTTSService(userDefaults: defaults)
        #expect(restored.rate == 1.75)
        #expect(restored.kokoroVoice == .bella)
        tts.setSpeechPreferences(EbookTTSSpeechPreferences())
    }
}
