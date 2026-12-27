#if os(iOS)
import Foundation

nonisolated enum StoryLibraryMerge {
    static func merge(_ local: StoryArchive, _ incoming: StoryArchive, base: StoryArchive? = nil) throws -> StoryArchive {
        try merge(local, incoming, base: base, skipped: nil)
    }

    static func mergeCollecting(_ local: StoryArchive, _ incoming: StoryArchive, base: StoryArchive?,
                                now: Int64) throws -> (StoryArchive, [StoryConflict]) {
        var conflicts: [StoryConflict] = []
        var recovered: [PortableStory] = []
        var result = try merge(local, incoming, base: base) { book, _ in
            let copy = recovery(book)
            recovered.append(copy)
            conflicts.append(StoryConflict(
                id: copy.id, book: book.id, title: book.title, kind: .story,
                detail: "Your copy was kept. The other version is available as “\(copy.title)”.", created: now
            ))
        }
        for copy in recovered {
            if let index = result.books.firstIndex(where: { $0.id == copy.id }) {
                let saved = result.books[index]
                if saved.chapters == copy.chapters {
                    result.books[index] = try mergeBook(saved, copy, nil)
                }
            } else {
                result.books.append(copy)
            }
        }
        return (result, conflicts)
    }

    private static func recovery(_ story: PortableStory) -> PortableStory {
        var copy = story
        let fields = [story.id] + story.chapters.flatMap { [$0.id, $0.title, $0.text] }
        let seed = fields.map { "\($0.utf8.count):\($0)" }.joined()
        copy.id = "book:" + StoryArchiveCodec.stableID("recovery:" + seed)
        copy.title = "Recovered · " + story.title
        copy.follow = nil
        copy.source = nil
        for i in copy.marks.indices where copy.marks[i].kind != "progress" {
            copy.marks[i].id = StoryArchiveCodec.stableID("mark:\(copy.id):\(copy.marks[i].id)")
        }
        for i in copy.rules.indices {
            copy.rules[i].id = StoryArchiveCodec.stableID("rule:\(copy.id):\(copy.rules[i].id)")
        }
        return copy
    }

    private static func merge(_ local: StoryArchive, _ incoming: StoryArchive, base: StoryArchive?,
                              skipped: ((PortableStory, StoryTransferError) -> Void)?) throws -> StoryArchive {
        var result = local
        let indices = Dictionary(uniqueKeysWithValues: local.books.enumerated().map { ($1.id, $0) })
        let hasRecovery = local.books.contains { $0.title.hasPrefix("Recovered · ") }
        let previous = Dictionary(uniqueKeysWithValues: (base?.books ?? []).map { ($0.id, $0) })
        for book in incoming.books {
            try Task.checkCancellation()
            if let index = indices[book.id] {
                do {
                    let current = local.books[index]
                    if skipped != nil, current.chapters != book.chapters {
                        if previous[book.id] == nil && divergent(current, book) ||
                            hasRecovery && indices[recovery(book).id] != nil {
                            throw StoryTransferError.conflict(book.title)
                        }
                    }
                    result.books[index] = try mergeBook(current, book, previous[book.id])
                } catch let error as StoryTransferError {
                    guard let skipped else { throw error }
                    skipped(book, error)
                }
            } else {
                // A peer can send back an exact recovery copy of our own edition.
                if skipped != nil, book.title.hasPrefix("Recovered · "), incoming.shelf[book.id] == nil,
                   local.books.contains(where: { "Recovered · " + $0.title == book.title && recovery($0) == book }) {
                    continue
                }
                result.books.append(book)
            }
        }
        result.rules = mergeRules(local.rules, incoming.rules, base?.rules)
        return result
    }

    private static func divergent(_ local: PortableStory, _ other: PortableStory) -> Bool {
        let ids = Set(local.chapters.map(\.id)).intersection(other.chapters.map(\.id))
        let a = local.chapters.filter { ids.contains($0.id) }
        let b = other.chapters.filter { ids.contains($0.id) }
        return zip(a, b).contains { $0.id != $1.id || $0.text != $1.text || $0.title != $1.title }
    }

    private static func mergeRules(_ local: [StoryRule], _ other: [StoryRule], _ base: [StoryRule]?) -> [StoryRule] {
        var rules = local
        for rule in other {
            if let index = rules.firstIndex(where: { $0.id == rule.id }) {
                if base?.contains(rules[index]) == true { rules[index] = rule }
            } else if !rules.contains(where: { $0.from == rule.from && $0.matchCase == rule.matchCase }) {
                rules.append(rule)
            }
        }
        return rules
    }

    private static func mergeBook(_ local: PortableStory, _ other: PortableStory, _ base: PortableStory?) throws -> PortableStory {
        let left = Dictionary(uniqueKeysWithValues: local.chapters.map { ($0.id, $0) })
        let right = Dictionary(uniqueKeysWithValues: other.chapters.map { ($0.id, $0) })
        let old = Dictionary(uniqueKeysWithValues: (base?.chapters ?? []).map { ($0.id, $0) })
        let preferOther = other.modified > local.modified
        var result = preferOther ? other : local
        let shared = Set(left.keys).intersection(right.keys)
        guard !shared.isEmpty else { throw StoryTransferError.conflict(local.title) }
        var useOtherOrder = preferOther
        if let base {
            let common = shared.intersection(old.keys)
            let original = base.chapters.map(\.id).filter(common.contains)
            let a = local.chapters.map(\.id).filter(common.contains)
            let b = other.chapters.map(\.id).filter(common.contains)
            if a != b {
                guard a == original || b == original else { throw StoryTransferError.conflict(local.title) }
                useOtherOrder = a == original && other.modified > base.modified
            }
        }
        let ordered = useOtherOrder ? other : local
        let secondary = useOtherOrder ? local : other
        let primaryIDs = Set(ordered.chapters.map(\.id))
        var extras: [String: [StorySection]] = [:]
        var prior = ""
        for chapter in secondary.chapters {
            if primaryIDs.contains(chapter.id) { prior = chapter.id }
            else { extras[prior, default: []].append(chapter) }
        }
        var order = extras[""] ?? []
        for var chapter in ordered.chapters {
            if let a = left[chapter.id], let b = right[chapter.id], a.text != b.text {
                chapter = preferOther ? b : a
                if let base, let before = old[chapter.id] {
                    guard a.text == before.text || b.text == before.text else { throw StoryTransferError.conflict(local.title) }
                    if b.text == before.text { chapter = a }
                    if a.text == before.text && other.modified > base.modified { chapter = b }
                } else if base != nil || local.modified == other.modified {
                    throw StoryTransferError.conflict(local.title)
                }
            }
            if let base, let before = old[chapter.id], let a = left[chapter.id], let b = right[chapter.id],
               local.modified > base.modified, other.modified > base.modified, a.title != b.title {
                guard a.title == before.title || b.title == before.title else { throw StoryTransferError.conflict(local.title) }
                chapter.title = a.title == before.title ? b.title : a.title
            }
            if let a = left[chapter.id], let b = right[chapter.id], a.annotations != b.annotations {
                let rich: StorySection
                if a.annotations?.isEmpty != false { rich = b }
                else if b.annotations?.isEmpty != false { rich = a }
                else if a.annotations == old[chapter.id]?.annotations { rich = b }
                else if b.annotations == old[chapter.id]?.annotations { rich = a }
                else { rich = preferOther ? b : a }
                chapter.annotations = StoryVisualRange.relocated(rich.annotations, from: rich.text, to: chapter.text)
            }
            order.append(chapter)
            order += extras[chapter.id] ?? []
        }
        result.chapters = order
        result.cover = result.cover ?? local.cover ?? other.cover
        result.source = result.source ?? local.source ?? other.source
        result.follow = result.follow ?? local.follow ?? other.follow
        if var follow = result.follow {
            let unreadA = Set(local.follow?.unread ?? [])
            let unreadB = Set(other.follow?.unread ?? [])
            follow.unread = order.map(\.id).filter { id in
                (unreadA.contains(id) || unreadB.contains(id)) &&
                (left[id] == nil || local.follow == nil || unreadA.contains(id)) &&
                (right[id] == nil || other.follow == nil || unreadB.contains(id))
            }
            if let a = local.follow, let b = other.follow {
                follow.automatic = a.automatic == base?.follow?.automatic ? b.automatic : a.automatic
                follow.filter = a.filter == base?.follow?.filter ? b.filter : a.filter
            }
            result.follow = follow
        }
        result.rules = mergeRules(local.rules, other.rules, base?.rules)
        let destination = Dictionary(uniqueKeysWithValues: order.map { ($0.id, $0) })
        let baseline = Dictionary(uniqueKeysWithValues: (base?.marks ?? []).map { ($0.id, $0) })
        var marks = try local.marks.map { try relocate($0, left, destination, local.title) }
        var indices = Dictionary(uniqueKeysWithValues: marks.enumerated().map { ($1.id, $0) })
        func insert(_ mark: StoryMark) {
            if indices[mark.id] == nil {
                indices[mark.id] = marks.count
                marks.append(mark)
            }
        }
        for original in other.marks {
            let incoming = try relocate(original, right, destination, local.title)
            guard let index = indices[incoming.id] else { insert(incoming); continue }
            let saved = marks[index]
            guard saved != incoming else { continue }
            let previous = baseline[saved.id]
            let isProgress = saved.kind == "progress"
            let differs = isProgress ? !samePlace(saved, incoming) : saved.note != incoming.note
            let remoteWins = incoming.modified > saved.modified ||
                (incoming.modified == saved.modified && previous == saved && previous != incoming)
            if differs && (previous == nil || (previous != saved && previous != original)) {
                var copy = remoteWins ? saved : incoming
                let key = isProgress ? "\(copy.chapter):\(Int(copy.fraction * 1000000))" : copy.note
                copy.id = StoryArchiveCodec.stableID("conflict:\(local.id):\(saved.id):\(key)")
                if isProgress {
                    copy.kind = "bookmark"
                    copy.title = "Previous reading position"
                }
                insert(copy)
            }
            if remoteWins { marks[index] = incoming }
        }
        let recent = try (local.recentPlaces ?? []).map { try relocate($0, left, destination, local.title) }
        let incomingPlaces = try (other.recentPlaces ?? []).map { try relocate($0, right, destination, local.title) }
        let startOfHistory = marks.count
        for place in (recent + incomingPlaces).sorted(by: { ($0.modified, $0.id) > ($1.modified, $1.id) }) {
            if marks.count == startOfHistory + 8 { break }
            if !marks[startOfHistory...].contains(where: { $0.id == place.id || samePlace($0, place) }) {
                marks.append(place)
            }
        }
        func layoutChanged(_ chapters: [StorySection]) -> Bool {
            chapters.count != order.count || zip(chapters, order).contains { $0.id != $1.id || $0.text != $1.text }
        }
        if layoutChanged(local.chapters) || layoutChanged(other.chapters) {
            var offsets: [String: Int] = [:]
            var total = 0
            for chapter in order {
                offsets[chapter.id] = total
                total += max(1, chapter.text.utf16.count)
            }
            for i in marks.indices {
                let mark = marks[i]
                guard let start = offsets[mark.chapter], let chapter = destination[mark.chapter] else { continue }
                marks[i].percent = (Double(start) + mark.fraction * Double(max(1, chapter.text.utf16.count))) / Double(total)
            }
        }
        result.recentPlaces = marks.count == startOfHistory ? nil : Array(marks[startOfHistory...])
        result.marks = Array(marks.prefix(startOfHistory))
        return result
    }

    private static func samePlace(_ a: StoryMark, _ b: StoryMark) -> Bool {
        a.chapter == b.chapter && (abs(a.fraction - b.fraction) < 0.00001 || (!a.quote.isEmpty && a.quote == b.quote && a.before == b.before))
    }

    private static func relocate(_ mark: StoryMark, _ source: [String: StorySection],
                                 _ destination: [String: StorySection], _ title: String) throws -> StoryMark {
        guard let before = source[mark.chapter], let after = destination[mark.chapter] else { throw StoryTransferError.unsafe(title) }
        guard before.text != after.text else { return mark }
        let text = WebStoryAnchorResolver.normalize(after.text)
        guard text != WebStoryAnchorResolver.normalize(before.text) else { return mark }
        let anchor = WebStoryRevisionAnchor(href: nil, quote: mark.quote, before: mark.before, after: mark.after)
        guard let match = WebStoryAnchorResolver.resolve(anchor, in: text) else { throw StoryTransferError.unsafe(title) }
        var updated = mark
        updated.fraction = Double(text[..<match.lowerBound].utf16.count) / Double(max(1, text.utf16.count))
        updated.before = String(text[..<match.lowerBound].suffix(48))
        updated.after = String(text[match.upperBound...].prefix(48))
        updated.quote = String(text[match])
        return updated
    }
}
#endif
