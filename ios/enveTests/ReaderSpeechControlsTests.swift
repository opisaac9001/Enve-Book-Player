import Foundation
import Testing

@testable import enve

@Suite(.serialized) @MainActor
struct ReaderSpeechControlsTests {
    private static func makeDefaults() throws -> (UserDefaults, String) {
        let suiteName = "ReaderSpeechControlsTests.\(UUID().uuidString)"
        return (try #require(UserDefaults(suiteName: suiteName)), suiteName)
    }

    @Test func preferencesClampAndPersist() throws {
        let (defaults, suiteName) = try Self.makeDefaults()
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let tts = EbookTTSService(userDefaults: defaults)
        #expect(tts.speechPreferences == EbookTTSSpeechPreferences())

        tts.setSpeechPreferences(.init(sentencePause: 9, ellipsisPause: .nan, neuralBuffer: 40, preservesPitch: false))

        let expected = EbookTTSSpeechPreferences(sentencePause: 1.5, ellipsisPause: 0, neuralBuffer: 8, preservesPitch: false)
        #expect(tts.speechPreferences == expected)
        #expect(NeuralTTSAudioPlayer.speechPreferences == expected)
        #expect(EbookTTSService(userDefaults: defaults).speechPreferences == expected)
        tts.setSpeechPreferences(EbookTTSSpeechPreferences())
    }

    @Test func appleRateKeepsTheOriginalKeyAndOtherEnginesFallBackToIt() throws {
        let (defaults, suiteName) = try Self.makeDefaults()
        defer { defaults.removePersistentDomain(forName: suiteName) }
        defaults.set(1.5, forKey: "ebookTTS.rate")
        defaults.set(2.25, forKey: "ebookTTS.rate.kokoro")
        defaults.set(EbookTTSEngineChoice.apple.rawValue, forKey: "ebookTTS.engine")

        let tts = EbookTTSService(userDefaults: defaults)
        #expect(tts.rate == 1.5)
        tts.setRate(1.75)
        #expect(defaults.double(forKey: "ebookTTS.rate") == 1.75)
        #expect(defaults.double(forKey: "ebookTTS.rate.kokoro") == 2.25)
    }

    @Test func pausePlanMarksSentenceAndEllipsisBoundaries() {
        let text = "First line. Then… a beat. Wait... End"
        let pauses = SpeechPausePlan.pauses(in: text, sentence: 0.4, ellipsis: 1)
        let offsets = pauses.map { pause in
            String(text.dropFirst(pause.offset).prefix(4))
        }
        #expect(offsets == ["Then", "a be", "Wait", "End"])
        #expect(pauses.map(\.duration) == [0.4, 1, 0.4, 1])
        #expect(SpeechPausePlan.pauses(in: text, sentence: 0, ellipsis: 0).isEmpty)
        #expect(SpeechPausePlan.chunkEnd(after: 0, in: pauses, length: text.count) == pauses[0].offset)
        #expect(SpeechPausePlan.chunkEnd(after: pauses[3].offset, in: pauses, length: text.count) == text.count)
    }

    @Test func neuralPausesSnapToTheQuietGapAndAddSilence() {
        let sampleRate = 1_000.0
        var samples = [Float](repeating: 0.5, count: 2_000)
        for index in 1_080..<1_120 { samples[index] = 0 }
        let pause = SpeechPausePlan.Pause(offset: 10, duration: 0.25)

        let output = NeuralTTSPauseInserter.insert([pause], into: samples, characterCount: 20, sampleRate: sampleRate)

        #expect(output.count == 2_250)
        let silence = output.firstIndex(of: 0).map { output[$0...].prefix(while: { $0 == 0 }).count } ?? 0
        #expect(silence >= 250)
        #expect((1_080..<1_120).contains(output.firstIndex(of: 0) ?? -1))
        #expect(NeuralTTSPauseInserter.insert([], into: samples, characterCount: 20, sampleRate: sampleRate) == samples)
    }

    @Test func properNamesAreRankedWithExamplesAndCommonWordsExcluded() {
        let texts = [
            "The road led to Kvothe and Denna. Later Kvothe smiled at Denna.",
            "Rain fell on Tarbean. Then the rain stopped, and Kvothe laughed. Monday came for Kvothe.",
            "NASA was quiet. The Waystone stood still near Tarbean.",
        ]
        let names = ProperNameDetector.candidates(in: texts)

        #expect(names.map(\.name) == ["Kvothe", "Denna", "Tarbean"])
        #expect(names.first?.count == 4)
        #expect(names.first?.example.contains("Kvothe") == true)
        #expect(!names.contains { ["Rain", "The", "Then", "Monday", "NASA"].contains($0.name) })
    }
}
