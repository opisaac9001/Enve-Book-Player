import Foundation
@preconcurrency import ReadiumShared

enum LibrarianReadingRequest: Equatable {
    case question(String, BookIntelligenceScope)
    case lookup(String, BookIntelligenceScope)
    case recap

    var question: String {
        switch self {
        case .question(let text, _): text
        case .lookup(let name, _): "Who or what is \(name)?"
        case .recap: "Catch me up."
        }
    }

    var scope: BookIntelligenceScope {
        switch self {
        case .question(_, let scope), .lookup(_, let scope): scope
        case .recap: .lastTenMinutes
        }
    }

    var instruction: String {
        switch self {
        case .question:
            "Answer the reader's question directly, using up to three short sentences."
        case .lookup:
            "Use two short sentences. Identify the selected subject and briefly describe the most recent relevant thing that happened."
        case .recap:
            "In at most three sentences, tell the reader who is present, what is happening, and where the action leaves off."
        }
    }
}

struct LibrarianReadingCitation: Identifiable, Codable, Equatable, Sendable {
    let id: Int
    let excerpt: String
    let locatorJSON: String
}

struct LibrarianReadingContext: Identifiable {
    struct Passage {
        let text: String
        let locator: Locator
    }

    let id = UUID()
    let publication: Publication
    let locator: Locator
    let selectedName: String?

    func passages(for request: LibrarianReadingRequest) async throws -> [Passage] {
        let order = publication.readingOrder
        let href = locator.href.removingFragment()
        guard let current = order.firstIndex(where: { AnyURL(string: $0.href)?.removingFragment() == href }) else {
            return []
        }

        let indices: ClosedRange<Int>
        switch request.scope {
        case .bookSoFar: indices = 0...current
        case .currentChapterSoFar: indices = current...current
        case .lastTenMinutes: indices = max(0, current - 1)...current
        case .previousChapter:
            guard current > 0 else { return [] }
            indices = (current - 1)...(current - 1)
        }

        var result: [Passage] = []
        for index in indices {
            try Task.checkCancellation()
            let link = order[index]
            guard let href = AnyURL(string: link.href),
                let mediaType = link.mediaType, mediaType.isHTML,
                let resource = publication.get(link)
            else { continue }

            let iterator = HTMLResourceContentIterator(
                resource: resource,
                totalProgressionRange: { nil },
                locator: Locator(href: href, mediaType: mediaType)
            )
            var section: [Passage] = []
            do {
                while let element = try await iterator.next() {
                    try Task.checkCancellation()
                    guard let element = element as? TextContentElement, let text = element.text else { continue }
                    if case .footnote = element.role { continue }
                    let clean = Self.compact(text)
                    if !clean.isEmpty { section.append(Passage(text: clean, locator: element.locator)) }
                }
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                continue
            }

            if index == current {
                section = Self.bounded(section, at: locator, includesSelection: selectedName != nil)
            }
            result.append(contentsOf: section)
        }
        return result
    }

    static func bounded(_ passages: [Passage], at locator: Locator, includesSelection: Bool) -> [Passage] {
        let anchor = compact(locator.text.highlight ?? "")
        guard !anchor.isEmpty else { return [] }
        if let selector = locator.locations.cssSelector,
            let index = passages.firstIndex(where: { $0.locator.locations.cssSelector == selector }),
            let match = uniqueRange(of: anchor, in: passages[index].text, before: "", after: "")
        {
            return prefix(passages, through: index, match: match, includesSelection: includesSelection)
        }

        let before = compact(locator.text.before ?? "")
        let after = compact(locator.text.after ?? "")
        let exactMatches = passages.enumerated().flatMap { index, passage in
            matchingRanges(of: anchor, in: passage.text, before: "", after: "").map { (index, $0) }
        }
        if exactMatches.count == 1, let (index, match) = exactMatches.first {
            return prefix(passages, through: index, match: match, includesSelection: includesSelection)
        }
        guard !before.isEmpty || !after.isEmpty else { return [] }
        let matches = passages.enumerated().flatMap { index, passage in
            matchingRanges(of: anchor, in: passage.text, before: before, after: after).map { (index, $0) }
        }
        // An unverified position contributes no text from the open section.
        guard matches.count == 1, let (index, match) = matches.first else { return [] }
        return prefix(passages, through: index, match: match, includesSelection: includesSelection)
    }

    private static func uniqueRange(of anchor: String, in text: String, before: String, after: String) -> Range<String.Index>? {
        let matches = matchingRanges(of: anchor, in: text, before: before, after: after)
        return matches.count == 1 ? matches.first : nil
    }

    private static func matchingRanges(of anchor: String, in text: String, before: String, after: String) -> [Range<String.Index>] {
        var matches: [Range<String.Index>] = []
        var start = text.startIndex
        while let match = text.range(of: anchor, range: start..<text.endIndex) {
            let leading = compact(String(text[..<match.lowerBound].suffix(before.count + 8)))
            let trailing = compact(String(text[match.upperBound...].prefix(after.count + 8)))
            if (before.isEmpty || (!leading.isEmpty && (before.hasSuffix(leading) || leading.hasSuffix(before)))),
                (after.isEmpty || (!trailing.isEmpty && (after.hasPrefix(trailing) || trailing.hasPrefix(after))))
            {
                matches.append(match)
            }
            start = text.index(after: match.lowerBound)
        }
        return matches
    }

    private static func prefix(
        _ passages: [Passage], through index: Int, match: Range<String.Index>, includesSelection: Bool
    ) -> [Passage] {
        var result = Array(passages[..<index])
        let passage = passages[index]
        let end = includesSelection ? match.upperBound : match.lowerBound
        let text = compact(String(passage.text[..<end]))
        if !text.isEmpty { result.append(Passage(text: text, locator: passage.locator)) }
        return result
    }

    private static func compact(_ text: String) -> String {
        text.split(whereSeparator: \.isWhitespace).joined(separator: " ").precomposedStringWithCanonicalMapping
    }
}
