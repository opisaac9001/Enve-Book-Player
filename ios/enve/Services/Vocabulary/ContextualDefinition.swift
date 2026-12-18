import Foundation

nonisolated enum ContextualDefinition {
    private static let commonWords = Set("""
        a an and are as at be been being but by can could did do does for from had has have he her
        here him his how into its just may more most not noun one only other our out over own she some
        something such than that the their them then there these they this those through under upon
        used verb was were what when where which while who will with would you your countable
        uncountable transitive intransitive usually especially also particular very dans des les une
        aux sur pour est avec elle ils der die das dem den ein eine mit und ist sich auf von del las
        los una por con para como que sus ella
        """.split(whereSeparator: \.isWhitespace).map(String.init))

    static func excerpt(term: String, sentence: String) -> String? {
        let word = term.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        let text = sentence.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        guard !word.isEmpty, word.count <= 80, word.contains(where: { $0.isLetter || $0.isNumber }),
              let range = text.range(of: word, options: .caseInsensitive),
              (text[..<range.lowerBound] + text[range.upperBound...]).contains(where: { $0.isLetter || $0.isNumber })
        else { return nil }
        guard text.count > 600 else { return text }
        let position = text.distance(from: text.startIndex, to: range.lowerBound)
        let offset = min(max(0, position - (600 - word.count) / 2), text.count - 600)
        return String(text.dropFirst(offset).prefix(600))
    }

    static func suggest(term: String, sentence: String, definition: String?) -> String? {
        guard let definition, let excerpt = excerpt(term: term, sentence: sentence) else { return nil }
        let clues = words(in: excerpt).subtracting(words(in: term)).subtracting(commonWords)
        guard !clues.isEmpty else { return nil }

        var seen = Set<String>()
        let senses = definition.split(whereSeparator: \.isNewline)
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { $0.contains(where: \.isWhitespace) && $0.count <= 600 && seen.insert($0).inserted }
        guard senses.count > 1 else { return nil }

        var best: String?
        var bestScore = 0
        for sense in senses {
            let score = words(in: sense).intersection(clues).count
            if score > bestScore {
                best = sense
                bestScore = score
            } else if score == bestScore {
                best = nil
            }
        }
        return best
    }

    private static func words(in text: String) -> Set<String> {
        Set(text.precomposedStringWithCanonicalMapping.lowercased()
            .split(whereSeparator: { !$0.isLetter })
            .filter { $0.count >= 3 }
            .map(String.init))
    }
}
