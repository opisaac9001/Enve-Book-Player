#if !os(tvOS)
import Foundation

nonisolated struct WebStoryRevisionAnchor: Hashable, Sendable {
    let href: String?
    let quote: String?
    let before: String?
    let after: String?

    init(href: String?, quote: String?, before: String? = nil, after: String? = nil) {
        self.href = href
        self.quote = quote
        self.before = before
        self.after = after
    }

    init(locatorJSON: String?, fallbackQuote: String? = nil) {
        let object = locatorJSON.flatMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any] }
        let text = object?["text"] as? [String: Any]
        href = object?["href"] as? String
        quote = (text?["highlight"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? fallbackQuote.flatMap { $0.isEmpty ? nil : $0 }
        before = text?["before"] as? String
        after = text?["after"] as? String
    }
}

nonisolated enum WebStoryAnchorResolver {
    static let contextLength = 32

    static func plainText(_ xhtml: Data) -> String {
        var text = String(decoding: xhtml, as: UTF8.self)
        if let body = text.range(of: "<body") { text = String(text[body.lowerBound...]) }
        text = text.replacing(/<[^>]*>/, with: " ")
        for (entity, value) in ["&lt;": "<", "&gt;": ">", "&quot;": "\"", "&apos;": "'", "&#39;": "'", "&nbsp;": " ", "&amp;": "&"] {
            text = text.replacingOccurrences(of: entity, with: value)
        }
        return normalize(text)
    }

    static func normalize(_ text: String) -> String {
        text.split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }

    static func canReanchor(_ anchor: WebStoryRevisionAnchor, in text: String) -> Bool {
        resolve(anchor, in: text) != nil
    }

    static func resolve(_ anchor: WebStoryRevisionAnchor, in text: String) -> Range<String.Index>? {
        guard let quote = anchor.quote.map(normalize), !quote.isEmpty else { return nil }
        let before = String(normalize(anchor.before ?? "").suffix(contextLength))
        let after = String(normalize(anchor.after ?? "").prefix(contextLength))
        var candidate: Range<String.Index>?
        var contextual: Range<String.Index>?
        var remaining = text.startIndex..<text.endIndex
        var matches = 0
        while let range = text.range(of: quote, options: .literal, range: remaining) {
            candidate = range
            matches += 1
            let left = text[..<range.lowerBound].suffix(contextLength + 1)
            let right = text[range.upperBound...].prefix(contextLength + 1)
            if (before.isEmpty || normalize(String(left)).hasSuffix(before)) &&
                (after.isEmpty || normalize(String(right)).hasPrefix(after)) {
                guard contextual == nil else { return nil }
                contextual = range
            }
            remaining = text.index(after: range.lowerBound)..<text.endIndex
        }
        return matches == 1 ? candidate : contextual
    }

}

nonisolated struct WebStoryDeepRevisionPlan: Equatable, Sendable {
    enum Action: Equatable, Sendable {
        case keep
        case replace
        case protect
        case insert
    }

    struct Step: Equatable, Sendable {
        let sourceID: String
        let action: Action
    }

    let steps: [Step]
    let reordered: Bool
    let truncated: Set<String>

    func sourceIDs(_ action: Action) -> [String] {
        steps.filter { $0.action == action }.map(\.sourceID)
    }

    var hasChanges: Bool { reordered || steps.contains { $0.action == .replace || $0.action == .insert } }

    func summary(titles: [String: String]) -> String {
        var parts: [String] = []
        let replaced = sourceIDs(.replace).count, inserted = sourceIDs(.insert).count
        if replaced > 0 { parts.append("Updated \(replaced) edited chapter\(replaced == 1 ? "" : "s").") }
        if inserted > 0 { parts.append("Added \(inserted) chapter\(inserted == 1 ? "" : "s").") }
        if reordered { parts.append("Applied the author's chapter order.") }
        let shorter = sourceIDs(.protect).filter(truncated.contains).compactMap { titles[$0] }
        if !shorter.isEmpty {
            parts.append("Kept the saved text for \(shorter.joined(separator: ", ")). The download looked incomplete.")
        }
        let protected = sourceIDs(.protect).filter { !truncated.contains($0) }.compactMap { titles[$0] }
        if !protected.isEmpty {
            parts.append("Kept your saved text for \(protected.joined(separator: ", ")) because your place or notes couldn't be matched to the new version.")
        }
        return parts.isEmpty ? "Up to date." : parts.joined(separator: " ")
    }
}

nonisolated enum WebStoryDeepRevisionPlanner {
    static let maxChapters = WebStoryFollow.maxSeenSourceIDs
    static let minimumRetainedTextRatio = 0.4

    static func plan(
        saved: [WebStoryEPUBChapter],
        remote: [String],
        oldData: [String: Data],
        newData: [String: Data],
        anchors: [WebStoryRevisionAnchor]?
    ) throws -> WebStoryDeepRevisionPlan {
        guard !remote.isEmpty else { throw WebStoryUpdateRejection.emptySource }
        guard Set(remote).count == remote.count else { throw WebStoryUpdateRejection.duplicateChapters }
        guard remote.count <= maxChapters, remote.allSatisfy({ !$0.hasPrefix(WebStoryEPUBChapter.localSourcePrefix) }) else {
            throw WebStoryUpdateRejection.tooManyNewChapters
        }
        let remoteSet = Set(remote)
        let syndicated = saved.filter { !$0.isLocal }
        let missing = syndicated.filter { !remoteSet.contains($0.sourceID) }.count
        guard missing == 0 else { throw WebStoryUpdateRejection.missingChapters(missing) }
        guard remote.count - syndicated.count <= WebStoryChapterReconciler.maxNewChapters else {
            throw WebStoryUpdateRejection.tooManyNewChapters
        }

        let savedByID = Dictionary(uniqueKeysWithValues: saved.map { ($0.sourceID, $0) })
        var steps: [WebStoryDeepRevisionPlan.Step] = []
        var truncated = Set<String>()
        for id in remote {
            guard let chapter = savedByID[id] else {
                guard let data = newData[id], !WebStoryAnchorResolver.plainText(data).isEmpty else {
                    throw WebStoryUpdateRejection.truncatedChapter
                }
                steps.append(.init(sourceID: id, action: .insert))
                continue
            }
            guard let data = newData[id], let old = oldData[id] else { throw WebStoryUpdateRejection.truncatedChapter }
            guard WebStoryRevisionIDMap.sha256(of: data) != chapter.sha256 else {
                steps.append(.init(sourceID: id, action: .keep))
                continue
            }
            let newText = WebStoryAnchorResolver.plainText(data)
            let oldText = WebStoryAnchorResolver.plainText(old)
            guard Double(newText.count) >= Double(oldText.count) * minimumRetainedTextRatio, !newText.isEmpty else {
                truncated.insert(id)
                steps.append(.init(sourceID: id, action: .protect))
                continue
            }
            let safe = anchors.map { anchors in
                anchors.filter { $0.href.map { WebStoryEPUBChapter.matches($0, chapter.href) } ?? false }
                    .allSatisfy { WebStoryAnchorResolver.canReanchor($0, in: newText) }
                    && !anchors.contains { $0.href == nil }
            } ?? false
            steps.append(.init(sourceID: id, action: safe ? .replace : .protect))
        }

        // Local chapters stay directly after the syndicated chapter they followed.
        for (index, chapter) in saved.enumerated() where chapter.isLocal {
            let previous = saved[..<index].last { prior in steps.contains { $0.sourceID == prior.sourceID } }
            let position = previous.flatMap { prior in steps.firstIndex { $0.sourceID == prior.sourceID } }.map { $0 + 1 } ?? 0
            steps.insert(.init(sourceID: chapter.sourceID, action: .keep), at: position)
        }

        let savedOrder = saved.map(\.sourceID)
        let retainedOrder = steps.map(\.sourceID).filter { savedByID[$0] != nil }
        return WebStoryDeepRevisionPlan(steps: steps, reordered: retainedOrder != savedOrder, truncated: truncated)
    }
}
#endif
