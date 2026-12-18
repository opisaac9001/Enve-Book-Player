#if !os(tvOS)
import Foundation

struct WebStoryRevisionPreview: Identifiable {
    struct Change: Identifiable, Hashable {
        enum Kind: Hashable {
            case unchanged, edited, protected, added, moved
        }

        let sourceID: String
        let title: String
        let kind: Kind
        let position: Int
        let previousPosition: Int?
        let before: String?
        let after: String?

        var id: String { sourceID }
    }

    let id = UUID()
    let followID: UUID
    let baseRevision: String
    let baseChapters: [WebStoryEPUBChapter]
    let plan: WebStoryDeepRevisionPlan
    let summary: String
    let changes: [Change]
    let remote: [WebStoryChapter]
    let pages: [String: WebStoryPage]

    var hasChanges: Bool { plan.hasChanges }

    init(followID: UUID, book: WebStoryFollowBook, plan: WebStoryDeepRevisionPlan, remote: [WebStoryChapter],
         pages: [String: WebStoryPage], oldData: [String: Data], newData: [String: Data]) {
        self.followID = followID
        baseRevision = book.revisionSHA256
        baseChapters = book.manifest.chapters
        self.plan = plan
        self.remote = remote
        self.pages = pages
        let titles = Dictionary(book.manifest.chapters.map { ($0.sourceID, $0.title) }, uniquingKeysWith: { first, _ in first })
        summary = plan.summary(titles: titles)
        let savedPositions = Dictionary(book.manifest.chapters.enumerated().map { ($1.sourceID, $0) }, uniquingKeysWith: { first, _ in first })
        let retained = plan.steps.map(\.sourceID).filter { savedPositions[$0] != nil }
        let retainedRank = Dictionary(retained.enumerated().map { ($1, $0) }, uniquingKeysWith: { first, _ in first })
        let savedRank = Dictionary(book.manifest.chapters.map(\.sourceID).filter { retainedRank[$0] != nil }.enumerated().map { ($1, $0) },
                                   uniquingKeysWith: { first, _ in first })
        changes = plan.steps.enumerated().map { position, step in
            let previous = savedPositions[step.sourceID]
            let title = pages[step.sourceID]?.title ?? titles[step.sourceID] ?? "Chapter \(position + 1)"
            var kind: Change.Kind
            switch step.action {
            case .keep: kind = .unchanged
            case .replace: kind = .edited
            case .protect: kind = .protected
            case .insert: kind = .added
            }
            if kind == .unchanged, retainedRank[step.sourceID] != savedRank[step.sourceID] { kind = .moved }
            var before: String?, after: String?
            if step.action == .replace || step.action == .protect, let old = oldData[step.sourceID], let new = newData[step.sourceID] {
                let sample = Self.sample(old: WebStoryAnchorResolver.plainText(old), new: WebStoryAnchorResolver.plainText(new))
                before = sample.before
                after = sample.after
            } else if step.action == .insert, let new = newData[step.sourceID] {
                after = String(WebStoryAnchorResolver.plainText(new).prefix(Self.sampleLength))
            }
            return Change(sourceID: step.sourceID, title: title, kind: kind, position: position + 1,
                          previousPosition: previous.map { $0 + 1 }, before: before, after: after)
        }
    }

    nonisolated static let sampleLength = 220

    nonisolated static func sample(old: String, new: String) -> (before: String, after: String) {
        let oldChars = Array(old), newChars = Array(new)
        var start = 0
        while start < oldChars.count, start < newChars.count, oldChars[start] == newChars[start] { start += 1 }
        var lead = max(0, start - 40)
        while lead > 0, !oldChars[lead - 1].isWhitespace { lead -= 1 }
        func excerpt(_ chars: [Character]) -> String {
            guard lead < chars.count else { return "" }
            let text = String(chars[lead..<min(chars.count, lead + sampleLength)])
            return (lead > 0 ? "…" : "") + text + (lead + sampleLength < chars.count ? "…" : "")
        }
        return (excerpt(oldChars), excerpt(newChars))
    }
}

nonisolated enum WebStoryRevisionPreviewError: LocalizedError, Equatable {
    case stale

    var errorDescription: String? {
        "The story or its notes changed since this preview. Check for edits again before applying."
    }
}
#endif
