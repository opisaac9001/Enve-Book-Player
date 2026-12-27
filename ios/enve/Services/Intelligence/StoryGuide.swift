#if os(iOS)
import Foundation
import ReadiumShared

extension LibrarianReadingContext {
    func storyGuide(chapters: [ClassicTOCEntry]) async throws -> StoryGuide? {
        let order = publication.readingOrder
        let resource = locator.href.removingFragment()
        let matches = order.indices.filter { AnyURL(string: order[$0].href)?.removingFragment() == resource }
        guard case .relative = resource, matches.count == 1, let current = matches.first, let selectedName,
            var result = StoryGuide(term: selectedName)
        else { return nil }

        for index in 0...current {
            try Task.checkCancellation()
            let link = order[index]
            guard let href = AnyURL(string: link.href), case .relative = href else { continue }
            let title = chapters.first { $0.href == link.href }?.displayTitle ?? link.title ?? "Section \(index + 1)"
            let section = try await passages(in: link)
            result = try await result.scanning(section, chapter: title, until: index == current ? locator : nil)
        }
        return result
    }
}

nonisolated struct StoryGuide: Sendable {
    struct Mention: Sendable {
        let chapter: String
        let excerpt: String
        let locator: Locator
    }

    private(set) var sections: [StoryGuideSection] = []
    private let pattern: NSRegularExpression
    private var characterClues = 0
    private var placeClues = 0
    private(set) var previousSectionsOnly = false
    private(set) var count = 0
    private(set) var mentions: [Mention] = []

    var kind: String {
        if characterClues > placeClues { return "Likely character" }
        if placeClues > characterClues { return "Likely place" }
        return "Term"
    }

    init?(term: String) {
        let compact = term.split(whereSeparator: \.isWhitespace).joined(separator: " ").precomposedStringWithCanonicalMapping
        guard !compact.isEmpty, compact.count <= 120 else { return nil }
        let literal = NSRegularExpression.escapedPattern(for: compact)
        guard let pattern = try? NSRegularExpression(
            pattern: #"(?<![\p{L}\p{M}\p{N}])"# + literal + #"(?![\p{L}\p{M}\p{N}])"#,
            options: .caseInsensitive
        ) else { return nil }
        self.pattern = pattern
    }

    @concurrent
    func scanning(
        _ section: [LibrarianReadingContext.Passage], chapter: String, until selection: Locator?
    ) async throws -> StoryGuide {
        let visible = selection.map { LibrarianReadingContext.bounded(section, at: $0, includesSelection: false) } ?? section
        var result = self
        let source = visible.map(\.text).joined(separator: "\n")
        let parts = StoryChapters.sections(chapter, source)
        StoryChapters.append(parts, title: chapter, text: source, to: &result.sections)
        result.previousSectionsOnly = selection != nil && visible.isEmpty
        var index = visible.startIndex
        for part in parts {
            for text in part.text.components(separatedBy: "\n") where !text.isEmpty {
                try Task.checkCancellation()
                guard let match = visible[index...].firstIndex(where: { $0.text.contains(text) }) else { continue }
                let passage = visible[match]
                index = passage.text == text ? match + 1 : match
                var example: Mention?
                pattern.enumerateMatches(in: text, range: NSRange(text.startIndex..., in: text)) { match, _, stop in
                    if Task.isCancelled { stop.pointee = true; return }
                    guard let match, let range = Range(match.range, in: text) else { return }
                    result.count += 1
                    let before = text[..<range.lowerBound].suffix(100)
                    let after = text[range.upperBound...].prefix(160)
                    if text[range].first?.isUppercase == true {
                        let left = before.split(whereSeparator: { !$0.isLetter }).last?.lowercased() ?? ""
                        let right = after.split(whereSeparator: { !$0.isLetter }).first?.lowercased() ?? ""
                        let speech = ["said", "asked", "replied", "whispered", "shouted", "answered"]
                        if speech.contains(left) || speech.contains(right) || ["mr", "mrs", "ms", "dr", "captain", "lady", "sir"].contains(left) {
                            result.characterClues += 1
                        } else if ["in", "at", "near", "inside", "across", "outside", "toward"].contains(left) {
                            result.placeClues += 1
                        }
                    }
                    if example == nil {
                        let excerpt = (before.startIndex > text.startIndex ? "…" : "") + String(before) + String(text[range])
                            + String(after) + (after.endIndex < text.endIndex ? "…" : "")
                        let locator = passage.locator.copy(text: {
                            $0 = .init(after: String(after), before: String(before), highlight: String(text[range]))
                        })
                        example = Mention(chapter: part.chapter, excerpt: excerpt, locator: locator)
                    }
                }
                if let example {
                    if result.mentions.count == 6 { result.mentions.remove(at: 1) }
                    result.mentions.append(example)
                }
            }
        }
        try Task.checkCancellation()
        return result
    }
}
#endif
