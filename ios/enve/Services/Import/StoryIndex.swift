#if os(iOS)
import Foundation

nonisolated struct StoryIndexTerm: Identifiable, Equatable, Sendable {
    enum Kind: String, CaseIterable, Sendable {
        case name = "Names", place = "Places", term = "Terms"
    }

    let id: String
    let word: String
    var kind: Kind
    var count: Int
    var references: [Reference]

    struct Reference: Equatable, Sendable {
        let chapter: String
        let excerpt: String
    }
}

nonisolated enum StoryIndex {
    private static let words = try! NSRegularExpression(pattern: #"[\p{L}][\p{L}\p{M}'’\-]{2,49}"#)
    private static let ignored = Set("the and from with all for have was that this they but had said you them his her she not what when how has him then one there their could would were will like your are did into out now just only been which about more than down chapter some other after before where first while through".split(separator: " ").map(String.init))

    static func terms(in book: PortableStory, revealAll: Bool) throws -> [StoryIndexTerm] {
        let progress = book.marks.first { $0.kind == "progress" }
        guard revealAll || book.chapters.contains(where: { $0.id == progress?.chapter }) else { return [] }
        var terms: [String: StoryIndexTerm] = [:]
        for chapter in book.chapters {
            try Task.checkCancellation()
            let body = chapter.text as NSString
            var limit = body.length
            let current = !revealAll && progress?.chapter == chapter.id
            if current, let progress {
                limit = Int(Double(body.length) * progress.fraction)
                if limit < body.length { limit = body.rangeOfComposedCharacterSequence(at: limit).location }
            }
            let text = body.substring(to: limit) as NSString
            words.enumerateMatches(in: text as String, range: NSRange(location: 0, length: text.length)) { match, _, stop in
                if Task.isCancelled { stop.pointee = true; return }
                guard let range = match?.range else { return }
                let token = text.substring(with: range)
                let key = token.lowercased()
                guard !ignored.contains(key), key.count >= 5 || token.first?.isUppercase == true else { return }
                if var term = terms[key] {
                    term.count += 1
                    if term.references.count < 5, term.references.last?.chapter != chapter.title {
                        term.references.append(reference(text, range, chapter.title))
                    }
                    terms[key] = term
                } else if terms.count < 50_000 {
                    let lead = text.substring(with: NSRange(location: max(0, range.location - 16), length: min(16, range.location)))
                    let last = lead.lowercased().split(whereSeparator: \.isWhitespace).last
                    let place = ["at", "in", "toward", "near", "from", "across", "outside", "inside"].contains(String(last ?? ""))
                    let kind: StoryIndexTerm.Kind = token.first?.isUppercase == true ? (place ? .place : .name) : .term
                    terms[key] = StoryIndexTerm(id: key, word: token, kind: kind, count: 1, references: [reference(text, range, chapter.title)])
                }
            }
            if current { break }
        }
        try Task.checkCancellation()
        return terms.values.filter { $0.count > 1 }.sorted {
            $0.count == $1.count ? $0.id < $1.id : $0.count > $1.count
        }
    }

    private static func reference(_ body: NSString, _ range: NSRange, _ title: String) -> StoryIndexTerm.Reference {
        let start = max(0, range.location - 65)
        let end = min(body.length, NSMaxRange(range) + 85)
        let safe = body.rangeOfComposedCharacterSequences(for: NSRange(location: start, length: end - start))
        let text = body.substring(with: safe).split(whereSeparator: \.isWhitespace).joined(separator: " ")
        return .init(chapter: title, excerpt: text)
    }
}
#endif
