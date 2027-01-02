#if os(iOS)
import Foundation
@preconcurrency import ReadiumNavigator
@preconcurrency import ReadiumShared
import Testing
@testable import enve

@MainActor
struct ReaderNarrationFocusTests {
    @Test func oldToggleAndIndependentChoicesSurviveReopening() throws {
        let suite = UUID().uuidString
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let old = Data(#"{"readAloudHighlightEnabled":false,"readAloudHighlightStrength":2}"#.utf8)
        var appearance = try JSONDecoder().decode(ClassicReaderAppearance.self, from: old)
        #expect(!appearance.readAloudFollowEnabled)
        #expect(appearance.readAloudHighlightStrength == 0.8)
        appearance.readAloudFollowEnabled = true
        appearance.readAloudHighlightStyle = .underline
        appearance.readAloudGranularityMode = .paragraph
        appearance.readAloudHighlightStrength = 0.6
        appearance.readAloudHighlightColor = .purple
        let store = ReaderAppearanceOverrideStore(defaults: { defaults })
        store.save(appearance, forBook: "one")
        var custom = appearance
        custom.readAloudHighlightEnabled = true
        custom.readAloudFollowEnabled = false
        store.useForBook(custom, bookID: "two")
        let reopened = ReaderAppearanceOverrideStore(defaults: { defaults })
        let one = reopened.appearanceToOpen(bookID: "one", fallback: .init())
        let two = reopened.appearanceToOpen(bookID: "two", fallback: .init())
        #expect(ReaderNarrationFocus(one) == ReaderNarrationFocus(appearance))
        #expect(ReaderNarrationFocus(two) == ReaderNarrationFocus(custom))
    }

    @Test func timedWordHighlightsRespectTheSelectedUnit() throws {
        let word = try Locator(jsonString: ##"{"href":"one.xhtml","type":"application/xhtml+xml","locations":{"fragments":["word"]}}"##)
        let sentence = word.copy(locations: { $0.fragments = ["sentence"] })
        let paragraph = word.copy(locations: { $0.fragments = ["paragraph"] })
        for mode in ReadAloudGranularityMode.allCases {
            var appearance = ClassicReaderAppearance()
            appearance.readAloudHighlightEnabled = true
            appearance.readAloudGranularityMode = mode
            let focus = ReaderNarrationFocus(appearance)
            let result = focus.overlayDecorations(active: word, sentence: [sentence], paragraph: paragraph)
            let expected: [Locator] = switch mode {
            case .auto, .sentenceAndWord: [sentence, word]
            case .wordOnly: [word]
            case .sentenceOnly: [sentence]
            case .paragraph: [paragraph]
            }
            #expect(result.map(\.locator) == expected)
            #expect(focus.overlayDecorations(active: sentence, sentence: [], paragraph: nil).map(\.locator) == [sentence])
        }
    }

    @Test func paragraphsKeepTheActiveLineOnScreen() {
        let short = ReaderNarrationViewport(
            visible: true, viewport: .init(top: 20, bottom: 420), active: .init(top: 350, bottom: 370),
            paragraph: .init(top: 270, bottom: 470), selector: nil
        )
        #expect(short.scrollDelta(byParagraph: false) == 0)
        #expect(short.scrollDelta(byParagraph: true) == 150)
        let tall = ReaderNarrationViewport(
            visible: false, viewport: .init(top: 20, bottom: 420), active: .init(top: 470, bottom: 490),
            paragraph: .init(top: -300, bottom: 950), selector: nil
        )
        #expect(tall.scrollDelta(byParagraph: true) == 260)
        let continuous = ReaderNarrationViewport(
            visible: true, viewport: .init(top: 0, bottom: 400), active: .init(top: 0, bottom: 1200),
            paragraph: nil, selector: nil
        )
        #expect(continuous.scrollDelta(byParagraph: true, progress: 0.1) == 0)
        #expect(continuous.scrollDelta(byParagraph: true, progress: 0.75) == 700)
    }

    @Test func spokenSentenceUsesTheCurrentOccurrence() throws {
        let json = ##"{"href":"one.xhtml","type":"application/xhtml+xml","locations":{"cssSelector":"#para"}}"##
        let base = try Locator(jsonString: json)
        let paragraph = base.copy(text: { $0.highlight = "We saw blue. We saw green." })
        let spoken = base.copy(text: { $0 = .init(after: " green.", before: "Earlier. We saw blue. We ", highlight: "saw") })
        var appearance = ClassicReaderAppearance()
        appearance.readAloudGranularityMode = .sentenceOnly
        let sentence = ReaderNarrationFocus(appearance).speechLocator(spoken, paragraph: paragraph)
        #expect(sentence.text.highlight == "We saw green.")
        #expect(sentence.locations.cssSelector == "#para")
        appearance.readAloudGranularityMode = .paragraph
        #expect(ReaderNarrationFocus(appearance).speechLocator(spoken, paragraph: paragraph) == paragraph)
        appearance.readAloudGranularityMode = .wordOnly
        #expect(ReaderNarrationFocus(appearance).speechLocator(spoken, paragraph: paragraph) == spoken)
    }

    @Test func narrationSpansResolveToTheirEnclosingParagraph() async throws {
        let loader = WebStoryPageLoader()
        let html = """
            <article><p id="passage">The first words in the passage.
            <span id="sent-2">The second sentence has <em>two</em> parts.</span></p></article>
            """
        _ = try await loader.render(html: html, baseURL: nil)
        let script = try #require(ReaderNarrationViewport.script(["quote": "The second", "end": "parts."]))
        let data = try await loader.evaluate("return " + script)
        let range = try JSONDecoder().decode(ReaderNarrationViewport.self, from: data)
        #expect(range.quote == "The second sentence has two parts.")
        for target in [["id": "sent-2"], ["selector": "#passage", "quote": "has two parts."]] {
            let script = try #require(ReaderNarrationViewport.script(target))
            let data = try await loader.evaluate("return " + script)
            let result = try JSONDecoder().decode(ReaderNarrationViewport.self, from: data)
            #expect(result.selector == "#passage")
            #expect(result.active.height > 0)
        }
    }
}
#endif
