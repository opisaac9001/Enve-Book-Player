#if os(iOS)
import Foundation
import Testing

@testable import enve

@Suite(.serialized) @MainActor
struct SpeechCuesTests {
    private let cues = SpeechCues(boxes: .speak, opening: "Begin", closing: "End", breaks: .speak, line: "Break")

    @Test func defaultsOffBoundedPhrasesAndPersistence() throws {
        let suite = "SpeechCuesTests.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let service = EbookTTSService(userDefaults: defaults)
        #expect(!service.speechCues.active)
        service.setSpeechPreferences(.init(sentencePause: 0.75))
        var value = cues
        value.opening = String(repeating: "a", count: 79) + "🍊"
        value.closing = "   "
        value.line = "\r\n"
        value.boxPause = -900
        value.linePause = 9000
        service.setSpeechCues(value)
        let loaded = EbookTTSService(userDefaults: defaults)
        #expect(loaded.speechCues.opening == String(repeating: "a", count: 79))
        #expect(loaded.speechCues.closing.isEmpty)
        #expect(loaded.speechCues.line == "Line break")
        #expect(loaded.speechCues.boxPause == 250)
        #expect(loaded.speechCues.linePause == 5000)
        #expect(loaded.speechPreferences.sentencePause == 0.75)
        service.setSpeechPreferences(.init())
    }

    @Test func repeatedLinesAreResolvedByReadiumProgression() throws {
        let html = #"<html><body><p>Same<br/><br/><span data-enve-style="quote">Same<br/>Final</span></p></body></html>"#
        let markup = SpeechMarkup()
        markup.index(SpeechMarkup.parse(Data(html.utf8)))
        #expect(markup.match("Same", progression: nil) == nil)
        let plain = try #require(markup.match("Same", progression: 0))
        let quote = try #require(markup.match("Same", progression: 1.0 / 3))
        let final = try #require(markup.match("Final", progression: 2.0 / 3))
        #expect(plain.box == nil)
        #expect(quote.box != nil)
        #expect(quote.box == final.box)
        #expect(!quote.single)
        #expect(!quote.closes)
        #expect(final.single)
        #expect(final.closes)
    }

    @Test func terminalNestedBlockquoteClosesOnlyOnce() throws {
        let html = "<html><body><blockquote><p>First</p><blockquote><p>Second</p></blockquote></blockquote></body></html>"
        let lines = SpeechMarkup.parse(Data(html.utf8))
        try #require(lines.count == 2)
        #expect(lines[0].box != nil)
        #expect(lines[0].box == lines[1].box)
        #expect(!lines[0].closes)
        #expect(lines[1].closes)
    }

    @Test func boxCuesTakePrecedenceAndScopeSeparatesBreaks() {
        let plain = SpeechCues.Passage(href: "chapter", selector: "p")
        let quote = SpeechCues.Passage(href: "chapter", selector: "p", box: "box")
        var terminal = quote
        terminal.closes = true
        terminal.single = true
        #expect(cues.before(plain, after: nil).isEmpty)
        #expect(cues.before(quote, after: plain) == [.speak("Begin")])
        #expect(cues.before(terminal, after: quote) == [.speak("Break")])
        #expect(cues.after(terminal) == .speak("End"))
        #expect(cues.before(plain, after: terminal).isEmpty)
        var pauses = cues
        pauses.breaks = .pause
        pauses.scope = .paragraph
        #expect(pauses.before(terminal, after: quote).isEmpty)
        terminal.single = false
        #expect(pauses.before(terminal, after: quote) == [.pause(1500)])
    }

    @Test func pronunciationAndVisibleOffsetSurviveSpeechPreparation() async throws {
        let matcher = PronunciationMatcher(rules: [.init(spelling: "Dr", replacement: "Doctor")])
        let slice = SpokenTextSlice(original: "🌿 Dr Ada", startOffset: 2, matcher: matcher)
        let reader = SpeechCueReader()
        reader.settings = cues
        var spoken: [String] = []
        var highlighted: [String] = []
        let result = await reader.play(slice.original, slice: slice, onSpeakRange: {
            highlighted.append(String(slice.original[$0]))
        }) { part, report in
            spoken.append(part.spoken)
            if let range = part.spoken.range(of: "Doctor") { report(part.originalRange(for: range)) }
            return .success(())
        }
        try result.get()
        #expect(spoken == ["Doctor Ada"])
        #expect(highlighted == ["Dr"])
    }
}
#endif
