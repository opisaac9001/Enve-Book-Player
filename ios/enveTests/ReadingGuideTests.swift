#if os(iOS)
import Foundation
import Testing
@testable import enve

struct ReadingGuideTests {
    @Test func referenceTablesAreBundledAndLanguageSpecific() async {
        for (code, word) in [("en", "the"), ("fr", "de"), ("es", "el"), ("de", "die"), ("sv", "är"), ("fi", "ja")] {
            let lexicon = await InsightLexicon.load(languageCode: code)
            #expect(lexicon.supported)
            #expect(lexicon.isCommon(word))
            #expect((lexicon.zipf(word) ?? 0) > 6)
            #expect(lexicon.zipf("zzxqxxarbitrary") == nil)
        }
        let other = await InsightLexicon.load(languageCode: "ja")
        #expect(!other.supported)
    }

    @Test func separatesUnknownTermsFromQuotedSpeech() throws {
        var stats = BookAnalysisStatistics(languageHint: "en", metadataLanguage: nil)
        stats.beginChapter(title: "One", href: "one.xhtml")
        stats.consume(.init(text: "He said “a quiet word” and flibbertyzzxyz.", isHeading: false))
        stats.beginChapter(title: "Two", href: "two.xhtml")
        stats.consume(.init(text: "A story.", isHeading: false))
        let result = stats.finish(analyzedAt: .now)
        #expect(result.guides.count == result.chapters.count)
        #expect(result.dialogueShare == 3.0 / 9)
        let unknown = try #require(result.unknownShare)
        #expect(unknown > 0)
        #expect((result.rareShare ?? 0) >= unknown)
        #expect(!result.guides[0].terms.contains("flibbertyzzxyz"))
        #expect((0...100).contains(result.difficultyScore))
    }

    @Test func planningRespectsPartialChaptersAndExactBoundary() {
        let short = ReadingPlan(estimates: [10, 20, 10], progress: 0.5, budget: 9)
        #expect(short.start == 1 && short.end == nil && short.nextBreak == 10)
        let complete = ReadingPlan(estimates: [10, 20, 10], progress: 0.25, budget: 30)
        #expect(complete.start == 1 && complete.end == 2 && complete.minutes == 30)
        #expect(ReadingPlan(estimates: [10], progress: 1, budget: 5).start == 1)
        #expect(ChapterReadingGuide.minutes(words: 2500, pace: 250, difficulty: 50) == 10)
    }

    @Test func rejectsCorruptDictionaryBeforeUnpacking() throws {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: file) }
        try Data("not an archive".utf8).write(to: file)
        #expect(throws: URLError.self) { try ReadingDictionaryPack.available[0].unpack(file) }
    }
}
#endif
