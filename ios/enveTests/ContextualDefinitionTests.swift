import Testing
@testable import enve

@MainActor
struct ContextualDefinitionTests {
    private let river = "The sloping edge of a river."
    private let finance = "A business where customers borrow money."

    @Test func distinguishesSensesOfTheSameWord() {
        let html = "<i>noun</i><br><ol><li>\(finance)</li><li>\(river)</li></ol>"
        let gloss = DefinitionLookupService.dictionaryText(fromHTML: html)
        #expect(ContextualDefinition.suggest(term: "bank", sentence: "We moored the boat by the river bank.", definition: gloss) == river)
        #expect(ContextualDefinition.suggest(term: "bank", sentence: "They went to the bank to borrow money.", definition: gloss) == finance)
        #expect(ContextualDefinition.suggest(term: "bank", sentence: "She saw the bank.", definition: gloss) == nil)
    }

    @Test func keepsTheSelectionWhenBoundingLongSentences() {
        let sentence = String(repeating: "along the water ", count: 100) + "the river bank was steep."
        let excerpt = ContextualDefinition.excerpt(term: "bank", sentence: sentence)
        #expect(excerpt?.count == 600)
        #expect(excerpt?.hasSuffix("the river bank was steep.") == true)
        #expect(ContextualDefinition.excerpt(term: "bank", sentence: "“BANK!”") == nil)
        #expect(ContextualDefinition.excerpt(term: "port", sentence: "A quiet river bank") == nil)
    }

    @Test func separatesJoinedParagraphsAroundTheSelection() {
        #expect(SentenceExtractor.enclosingSentence(before: "We arrived.The river ", word: "bank", after: " was muddy.Upstream, a boat waited.") == "The river bank was muddy.")
    }

    @Test func declinesTiesAndMissingContext() {
        let gloss = "\(finance)\n\(river)"
        for sentence in ["bank", "Past the bank were a river and a business.", "The river flows east."] {
            #expect(ContextualDefinition.suggest(term: "bank", sentence: sentence, definition: gloss) == nil)
        }
        #expect(ContextualDefinition.suggest(term: "bank", sentence: "The river bank", definition: "\(river)\n\(river)") == nil)
        #expect(ContextualDefinition.suggest(term: "bank", sentence: "The river bank", definition: nil) == nil)
    }
}
