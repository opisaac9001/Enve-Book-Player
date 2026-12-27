#if os(iOS)
import Foundation

enum StoryDialogue {
    private static let pronoun = StoryPattern(#"(?i)\b(he|she|him|her|they|them|their|his)\b"#)
    private static let preface = StoryPattern(#"(?i)^(?:(?:so|and|but|then|wait|okay|ok)[, ]+)+"#)
    private static let auxiliary = StoryPattern(#"(?i)^(?:did|does|do|is|are|was|were|can|could|would|will|has|have|had) .+"#)
    private static let brief = StoryPattern(#"(?i)^(why|how)(?: (?:was that|so|did (?:he|she|they) do that))?[.?! ]*$"#)
    private static let follow = StoryPattern(#"(?i)^(?:who|what|where|when|why|how|did|does|do|is|are|can|was|were|tell me)\b"#)
    private static let subject = StoryPattern(#"(?i)^(?:who (?:or what )?(?:is|was)|tell me about|what do we know about) (.+?)[.?! ]*$"#)
    private static let lead = StoryPattern(#"(?i)^(?:where|when|how|why|what) "#)

    static func resolve(_ request: LibrarianReadingRequest, history: [LibrarianMessage]) -> (request: LibrarianReadingRequest, clarification: String?) {
        let fresh = (request, nil as String?)
        guard case .question(let input, _) = request else { return fresh }
        let text = preface.removingMatches(input)
        guard follow.has(text), pronoun.has(text) || brief.has(text),
              history.count >= 2, let reply = history.last, reply.role == .assistant, reply.scope == request.scope,
              let citations = reply.readingCitations, !citations.isEmpty else { return fresh }
        let user = history[history.count - 2]
        guard user.role == .user, user.scope == request.scope else { return fresh }
        let evidence = citations.map(\.excerpt).joined(separator: " ")
        let previous: String
        if history.count > 2, pronoun.has(user.text) {
            previous = resolve(.question(user.text, request.scope), history: Array(history.suffix(8).dropLast(2))).request.question
        } else {
            previous = preface.removingMatches(user.text)
        }
        var names = StoryNames.scan(previous).map(\.text)
        if names.isEmpty, let name = subject.capture(previous) { names = [name] }
        var seen = Set<String>()
        let candidates = names.filter { name in
            seen.insert(name).inserted && name.split(separator: " ").contains { $0.count > 2 && containsWord(String($0), in: evidence) }
        }
        guard !candidates.isEmpty else { return fresh }
        if let word = brief.capture(text) {
            if subject.has(previous) { return (request, "What would you like to know about \(candidates.joined(separator: " and "))?") }
            let event = lead.removingMatches(previous).trimmingCharacters(in: .punctuationCharacters)
            guard auxiliary.has(event) else { return fresh }
            let prompt = word.capitalized + " " + event.prefix(1).lowercased() + event.dropFirst()
            return (.question(prompt + "?", request.scope), nil)
        }
        guard let match = pronoun.ranges(text).first else { return fresh }
        let available = candidates.filter { name in
            !containsWord(String(name.split(separator: " ").first ?? ""), in: text)
        }
        guard !available.isEmpty else { return fresh }
        let word = text[match].lowercased()
        if !["they", "them", "their"].contains(word), available.count > 1 {
            return (request, "Do you mean \(available.joined(separator: " or "))?")
        }
        let possessive = ["his", "their"].contains(word) || word == "her" && text[match.upperBound...].drop(while: \.isWhitespace).first?.isLetter == true
        let topic = available.joined(separator: " and ") + (possessive ? "’s" : "")
        return (.question(text.replacingCharacters(in: match, with: topic), request.scope), nil)
    }

    private static func containsWord(_ word: String, in text: String) -> Bool {
        StoryPattern(#"(?i)\b\#(NSRegularExpression.escapedPattern(for: word))\b"#).has(text)
    }
}
#endif
