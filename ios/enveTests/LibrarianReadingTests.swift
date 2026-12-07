import Foundation
import ReadiumShared
import Testing

@testable import enve

@MainActor
struct LibrarianReadingTests {
    @Test func clipsTheOpenSectionAtTheVisibleText() throws {
        let passages = try [
            passage("Jono watches from the wall."),
            passage("Ama lifts the clasp. The next page begins here. The clasp holds a royal seal."),
            passage("Ama burns the letter.")
        ]
        let anchor = try locator(text: .init(highlight: "The next page begins here."))
        let bounded = LibrarianReadingContext.bounded(passages, at: anchor, includesSelection: false)

        #expect(bounded.map(\.text) == ["Jono watches from the wall.", "Ama lifts the clasp."])
        let evidence = EnveLibrarianService.readingEvidence(bounded, for: .recap, budget: 1_000)
        #expect(evidence.map(\.excerpt) == bounded.map(\.text))
        #expect(!evidence.contains { $0.locatorJSON.contains("royal seal") })
    }

    @Test func excludesTextAfterTheSelectedNameAndRejectsAmbiguousPositions() throws {
        let passages = try [
            passage("Ama opens the gate."),
            passage("Near the ruins Jono waits for Ama, who later learns that he betrayed her.")
        ]
        let ambiguous = try locator(text: .init(highlight: "Ama"))
        #expect(LibrarianReadingContext.bounded(passages, at: ambiguous, includesSelection: true).isEmpty)

        let selection = try locator(text: .init(before: "Jono waits for ", highlight: "Ama"))
        let bounded = LibrarianReadingContext.bounded(passages, at: selection, includesSelection: true)
        #expect(bounded.map(\.text) == ["Ama opens the gate.", "Near the ruins Jono waits for Ama"])
    }

    @Test func citesOnlyPassagesActuallySentToTheModel() throws {
        let first = LibrarianReadingCitation(id: 1, excerpt: "Ama opens the gate.", locatorJSON: "one")
        let second = LibrarianReadingCitation(id: 2, excerpt: "Jono waits.", locatorJSON: "two")
        let evidence = [first, second]
        let answer = try EnveLibrarianService.validatedReadingAnswer(
            #"{"answer":"Jono waits outside.","sources":[2]}"#, evidence: evidence
        )
        #expect(answer.citations == [second])

        #expect(throws: EnveLibrarianError.self) {
            try EnveLibrarianService.validatedReadingAnswer(
                #"{"answer":"The royal seal is hidden.","sources":[1,3]}"#, evidence: evidence
            )
        }
        #expect(throws: EnveLibrarianError.self) {
            try EnveLibrarianService.validatedReadingAnswer(
                #"{"answer":"There is a twist.","sources":[]}"#, evidence: evidence
            )
        }
    }

    @Test func acceptsHostedAndSelfHostedEndpoints() {
        #expect(normalizedLibrarianServerURL("192.168.1.10:11434")?.absoluteString == "http://192.168.1.10:11434/v1")
        #expect(normalizedLibrarianServerURL("api.openai.com")?.absoluteString == "https://api.openai.com/v1")
        #expect(normalizedLibrarianServerURL("https://api.openai.com/v1/chat/completions")?.absoluteString == "https://api.openai.com/v1")
        #expect(normalizedLibrarianServerURL("https://example.com/v1beta/openai/")?.absoluteString == "https://example.com/v1beta/openai")
        #expect(normalizedLibrarianServerURL("file:///tmp/") == nil)
        #expect(normalizedLibrarianServerURL("https://me:password@example.com/v1") == nil)
    }

    private func passage(_ text: String) throws -> LibrarianReadingContext.Passage {
        LibrarianReadingContext.Passage(text: text, locator: try locator(text: .init(highlight: text)))
    }

    private func locator(text: Locator.Text) throws -> Locator {
        let href = try #require(AnyURL(string: "chapter.xhtml"))
        return Locator(href: href, mediaType: .xhtml, text: text)
    }
}
