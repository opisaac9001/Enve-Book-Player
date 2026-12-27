#if os(iOS)
import Foundation
@preconcurrency import ReadiumShared

enum LibrarianReadingRequest: Equatable {
    case question(String, BookIntelligenceScope)
    case catchUp(BookIntelligenceScope)
    case lookup(String, BookIntelligenceScope)

    var question: String {
        switch self {
        case .catchUp: "Catch me up."
        case .question(let text, _): text
        case .lookup(let name, _): "Who or what is \(name)?"
        }
    }

    var scope: BookIntelligenceScope {
        switch self {
        case .question(let text, let scope): LibrarianEvidence.scope(for: text, selected: scope)
        case .lookup(_, let scope), .catchUp(let scope): scope
        }
    }
}

struct LibrarianReadingContext: Identifiable {
    nonisolated struct Passage: Sendable {
        let text: String
        let locator: Locator
    }

    let id = UUID()
    let publication: Publication
    let locator: Locator
    let selectedName: String?

    func passages(for request: LibrarianReadingRequest) async throws -> [Passage] {
        let groups = try await groups(for: request)
        if request.scope == .lastTenMinutes { return Array(groups.suffix(2).flatMap { $0 }.suffix(24)) }
        return groups.flatMap { $0 }
    }

    func groups(
        for request: LibrarianReadingRequest, includeEarlier: Bool = false, session: ClosedRange<Double>? = nil
    ) async throws -> [[Passage]] {
        let order = publication.readingOrder
        let href = locator.href.removingFragment()
        guard let current = order.firstIndex(where: { AnyURL(string: $0.href)?.removingFragment() == href }) else {
            return []
        }

        let previous = request.scope == .previousChapter
        let start = request.scope == .bookSoFar || includeEarlier ? 0 : max(0, current - 1)
        var positions = [[Locator]]()
        if session != nil { positions = (try? await publication.positionsByReadingOrder().get()) ?? [] }
        var groups: [[Passage]] = []
        var onPage = false
        let indices = previous ? stride(from: current, through: 0, by: -1) : stride(from: start, through: current, by: 1)
        for index in indices {
            try Task.checkCancellation()
            let link = order[index]
            var section = try await passages(in: link)
            let length = section.reduce(0) { $0 + $1.text.count + 1 }
            if index == current {
                section = Self.bounded(section, at: locator, includesSelection: selectedName != nil)
            }
            if let session {
                guard positions.indices.contains(index),
                      let lower = positions[index].first?.locations.totalProgression else { continue }
                let next = positions.dropFirst(index + 1).first?.first?.locations.totalProgression ?? 1
                guard lower < next, session.upperBound > lower, session.lowerBound < next else { continue }
                let begin = Int(ceil(Double(length) * max(0, session.lowerBound - lower) / (next - lower)))
                let end = Int(Double(length) * min(next - lower, session.upperBound - lower) / (next - lower))
                var offset = 0
                section = section.compactMap { passage in
                    defer { offset += passage.text.count + 1 }
                    let from = max(0, begin - offset)
                    let to = min(passage.text.count, end - offset)
                    guard from < to else { return nil }
                    let text = String(passage.text.prefix(to).dropFirst(from))
                    return Passage(text: text, locator: passage.locator)
                }
            }
            let text = section.map(\.text).joined(separator: "\n")
            var offset = 0
            var chapters = [[Passage]]()
            for part in StoryChapters.sections(link.title ?? "", text) {
                var group: [Passage] = []
                for paragraph in part.text.components(separatedBy: "\n") where !paragraph.isEmpty {
                    guard let match = section[offset...].firstIndex(where: { $0.text.contains(paragraph) }) else { continue }
                    group.append(.init(text: paragraph, locator: section[match].locator))
                    offset = match + 1
                }
                if !group.isEmpty {
                    chapters.append(group)
                    if index == current { onPage = true }
                }
            }
            if previous {
                if index == current && onPage { chapters.removeLast() }
                if let prior = chapters.last(where: { group in group.contains { StoryChapters.hasNarrative($0.text) } }) {
                    return [prior]
                }
            } else {
                groups.append(contentsOf: chapters)
            }
        }
        switch request.scope {
        case .bookSoFar, .lastTenMinutes: return groups
        case .currentChapterSoFar: return onPage ? Array(groups.suffix(1)) : []
        case .previousChapter: return []
        }
    }

    func passages(in link: ReadiumShared.Link) async throws -> [Passage] {
        guard let href = AnyURL(string: link.href),
            let mediaType = link.mediaType, mediaType.isHTML,
            let resource = publication.get(link)
        else { return [] }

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
            return []
        }
        return section
    }

    nonisolated static func bounded(_ passages: [Passage], at locator: Locator, includesSelection: Bool) -> [Passage] {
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

    private nonisolated static func uniqueRange(of anchor: String, in text: String, before: String, after: String) -> Range<String.Index>? {
        let matches = matchingRanges(of: anchor, in: text, before: before, after: after)
        return matches.count == 1 ? matches.first : nil
    }

    private nonisolated static func matchingRanges(of anchor: String, in text: String, before: String, after: String) -> [Range<String.Index>] {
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

    private nonisolated static func prefix(
        _ passages: [Passage], through index: Int, match: Range<String.Index>, includesSelection: Bool
    ) -> [Passage] {
        var result = Array(passages[..<index])
        let passage = passages[index]
        let end = includesSelection ? match.upperBound : match.lowerBound
        let text = compact(String(passage.text[..<end]))
        if !text.isEmpty { result.append(Passage(text: text, locator: passage.locator)) }
        return result
    }

    private nonisolated static func compact(_ text: String) -> String {
        text.split(whereSeparator: \.isWhitespace).joined(separator: " ").precomposedStringWithCanonicalMapping
    }
}
#endif
