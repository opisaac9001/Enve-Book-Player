import Foundation
import NaturalLanguage

@MainActor
enum SentenceExtractor {

    private static let sharedTokenizer: NLTokenizer = NLTokenizer(unit: .sentence)

    static func enclosingSentence(before: String, word: String, after: String) -> String {
        // EPUB locators can concatenate adjacent paragraphs without whitespace.
        let boundary = #"(?<=\p{Ll}[.!?])(?=\p{Lu})"#
        let combined = (before + word + after).replacingOccurrences(of: boundary, with: " ", options: .regularExpression)
        let prefix = (before + word).replacingOccurrences(of: boundary, with: " ", options: .regularExpression)
        let trimmed = combined.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return word }

        let tokenizer = sharedTokenizer
        tokenizer.string = combined
        let targetMid = String.Index(utf16Offset: prefix.utf16.count - (word.utf16.count + 1) / 2, in: combined)

        var enclosing: Range<String.Index>? = nil
        tokenizer.enumerateTokens(in: combined.startIndex..<combined.endIndex) { range, _ in
            if range.contains(targetMid) || range.lowerBound == targetMid {
                enclosing = range
                return false
            }
            return true
        }

        guard let range = enclosing else { return trimmed }
        let sentence = String(combined[range]).trimmingCharacters(in: .whitespacesAndNewlines)
        return sentence.isEmpty ? trimmed : sentence
    }
}
