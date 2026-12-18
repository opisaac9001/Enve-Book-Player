#if !os(tvOS)
import Foundation

nonisolated struct ProperNameCandidate: Identifiable, Equatable, Sendable {
    var id: String { name }
    let name: String
    let count: Int
    let example: String
}

/// Finds words that stay capitalized mid-sentence and rarely appear in lowercase.
nonisolated enum ProperNameDetector {
    static let characterBudget = 800_000

    private static let token = try! NSRegularExpression(pattern: #"\p{Lu}[\p{L}\p{M}]*(?:['’\-][\p{L}\p{M}]+)*|\p{Ll}[\p{L}\p{M}]*"#)
    private static let sentenceOpeners = CharacterSet(charactersIn: ".!?…:;\"“”‘'«»—–-([")
    private static let ignored: Set<String> = [
        "Mr", "Mrs", "Ms", "Dr", "Sir", "Lady", "Lord", "Miss", "God", "Chapter",
        "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday",
        "January", "February", "March", "April", "May", "June", "July", "August",
        "September", "October", "November", "December", "English", "OK",
    ]

    static func candidates(in texts: [String], minimumCount: Int = 2, limit: Int = 60) -> [ProperNameCandidate] {
        var capitalized: [String: Int] = [:]
        var total: [String: Int] = [:]
        var lowercase: [String: Int] = [:]
        var examples: [String: String] = [:]

        for text in texts {
            let string = text as NSString
            for match in token.matches(in: text, range: NSRange(location: 0, length: string.length)) {
                let word = string.substring(with: match.range)
                guard let first = word.unicodeScalars.first else { continue }
                guard CharacterSet.uppercaseLetters.contains(first) else {
                    lowercase[word, default: 0] += 1
                    continue
                }
                guard word.count >= 3, word.uppercased() != word, !ignored.contains(word) else { continue }
                total[word, default: 0] += 1
                guard !startsSentence(string, at: match.range.location) else { continue }
                capitalized[word, default: 0] += 1
                if examples[word] == nil { examples[word] = example(in: string, around: match.range) }
            }
        }

        return capitalized.compactMap { word, count -> ProperNameCandidate? in
            guard count >= minimumCount, let example = examples[word],
                (lowercase[word.lowercased()] ?? 0) * 10 <= count
            else { return nil }
            return ProperNameCandidate(name: word, count: total[word] ?? count, example: example)
        }
        .sorted { $0.count != $1.count ? $0.count > $1.count : $0.name < $1.name }
        .prefix(limit)
        .map { $0 }
    }

    private static func startsSentence(_ text: NSString, at location: Int) -> Bool {
        var index = location - 1
        while index >= 0 {
            guard let scalar = Unicode.Scalar(text.character(at: index)) else { return false }
            if CharacterSet.whitespacesAndNewlines.contains(scalar) {
                index -= 1
                continue
            }
            return sentenceOpeners.contains(scalar)
        }
        return true
    }

    private static func example(in text: NSString, around range: NSRange) -> String {
        let radius = 70
        let start = max(0, range.location - radius)
        let end = min(text.length, NSMaxRange(range) + radius)
        let snippet = text.substring(with: text.rangeOfComposedCharacterSequences(for: NSRange(location: start, length: end - start)))
        let trimmed = snippet.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        return (start > 0 ? "…" : "") + trimmed + (end < text.length ? "…" : "")
    }
}
#endif
