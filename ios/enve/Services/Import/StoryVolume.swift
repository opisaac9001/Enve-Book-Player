#if os(iOS)
import Foundation

nonisolated struct StoryVolumeCleanup: Equatable, Sendable {
    var recurringLines = false
    var navigation = false
    var authorNotes = false

    var isEmpty: Bool { !recurringLines && !navigation && !authorNotes }
}

nonisolated struct StoryVolumeResult: Equatable, Sendable {
    var story: PortableStory
    var protectedChapters: [String] = []
}

nonisolated enum StoryVolume {
    static func newID() -> String { "book:" + UUID().uuidString.lowercased() }

    static func now() -> Int64 { Int64((Date().timeIntervalSince1970 * 1000).rounded()) }

    static func merge(_ sources: [PortableStory], title: String, author: String? = nil, id: String = newID(), modified: Int64 = now()) throws -> PortableStory {
        guard sources.count >= 2, !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw StoryTransferError.invalid }
        var chapters: [StorySection] = []
        var marks: [StoryMark] = []
        var positions: [(index: Int, mark: StoryMark)] = []
        for source in sources {
            let (rekeyed, map) = rekeyChapters(source, into: id)
            chapters += rekeyed
            for mark in source.marks + (source.recentPlaces ?? []) {
                guard let chapter = map[mark.chapter] else { throw StoryTransferError.unsafe(source.title) }
                var copy = mark
                copy.chapter = chapter
                if mark.kind == "progress" {
                    positions.append((marks.count, copy))
                    copy.id = StoryArchiveCodec.stableID("position:\(id):\(source.id)")
                    copy.kind = "bookmark"
                    copy.title = "Reading position · \(source.title)"
                } else {
                    copy.id = StoryArchiveCodec.stableID("mark:\(id):\(source.id):\(mark.id)")
                }
                marks.append(copy)
            }
        }
        // The newest position stays the reading position; every other position is kept as a bookmark.
        if let latest = positions.max(by: { $0.mark.modified < $1.mark.modified }) {
            marks[latest.index] = latest.mark
        }
        let first = sources[0]
        var story = PortableStory(
            id: id, title: title, author: author ?? first.author, chapters: chapters, follow: nil, marks: marks,
            rules: mergedRules(sources.map(\.rules), into: id), modified: modified,
            cover: sources.lazy.compactMap(\.cover).first, source: first.source
        )
        positionMarks(&story)
        try validate(story)
        return story
    }

    static func split(_ source: PortableStory, starts: [Int], titles: [String]? = nil, modified: Int64 = now()) throws -> [PortableStory] {
        let bounds = ([0] + starts.filter { $0 > 0 && $0 < source.chapters.count }).sorted()
        guard Set(bounds).count == bounds.count, bounds.count >= 2 else { throw StoryTransferError.invalid }
        let ranges = zip(bounds, bounds.dropFirst() + [source.chapters.count]).map { $0..<$1 }
        return try ranges.enumerated().map { index, range in
            let id = newID()
            let named = titles.flatMap { $0.indices.contains(index) ? $0[index].trimmingCharacters(in: .whitespacesAndNewlines) : nil } ?? ""
            let title = named.isEmpty ? "\(source.title) · Volume \(index + 1)" : named
            var part = source
            part.chapters = Array(source.chapters[range])
            let ids = Set(part.chapters.map(\.id))
            part.marks = source.marks.filter { ids.contains($0.chapter) }
            part.recentPlaces = source.recentPlaces?.filter { ids.contains($0.chapter) }
            return try copy(part, title: title, author: source.author, cover: source.cover, id: id, modified: modified)
        }
    }

    static func copy(_ source: PortableStory, title: String, author: String, cover: String?, id: String = newID(), modified: Int64 = now()) throws -> PortableStory {
        guard !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw StoryTransferError.invalid }
        let (chapters, map) = rekeyChapters(source, into: id)
        let marks = try (source.marks + (source.recentPlaces ?? [])).map { mark in
            guard let chapter = map[mark.chapter] else { throw StoryTransferError.unsafe(source.title) }
            var copy = mark
            copy.chapter = chapter
            if mark.kind != "progress" { copy.id = StoryArchiveCodec.stableID("mark:\(id):\(source.id):\(mark.id)") }
            return copy
        }
        var story = PortableStory(
            id: id, title: title, author: author, chapters: chapters, follow: nil, marks: marks,
            rules: mergedRules([source.rules], into: id), modified: modified, cover: cover, source: source.source
        )
        positionMarks(&story)
        try validate(story)
        return story
    }

    static func clean(_ story: PortableStory, _ options: StoryVolumeCleanup) -> StoryVolumeResult {
        guard !options.isEmpty else { return StoryVolumeResult(story: story) }
        let recurring = options.recurringLines ? recurringParagraphs(story.chapters) : []
        var result = story
        result.marks += story.recentPlaces ?? []
        var protected: [String] = []
        for index in result.chapters.indices {
            let chapter = result.chapters[index]
            let paragraphs = Self.paragraphs(chapter.text)
            let kept = paragraphs.filter { paragraph in
                let line = paragraph.trimmingCharacters(in: .whitespacesAndNewlines)
                if recurring.contains(line) { return false }
                if options.navigation, isNavigation(line) { return false }
                if options.authorNotes, isAuthorNote(line) { return false }
                return true
            }
            guard kept.count != paragraphs.count, !kept.isEmpty else { continue }
            let text = kept.joined(separator: "\n\n")
            var moved: [Int: StoryMark] = [:]
            var safe = true
            for (i, mark) in result.marks.enumerated() where mark.chapter == chapter.id {
                guard let relocated = relocate(mark, in: text) else { safe = false; break }
                moved[i] = relocated
            }
            guard safe else { protected.append(chapter.title); continue }
            result.chapters[index].annotations = StoryVisualRange.relocated(chapter.annotations, from: chapter.text, to: text)
            result.chapters[index].text = text
            for (i, mark) in moved { result.marks[i] = mark }
        }
        positionMarks(&result)
        return StoryVolumeResult(story: result, protectedChapters: protected)
    }

    private static func positionMarks(_ story: inout PortableStory) {
        let located = recomputePercents(story.marks, chapters: story.chapters)
        let history = located.filter { $0.kind == "recent" }.sorted { ($0.modified, $0.id) > ($1.modified, $1.id) }
        story.recentPlaces = history.isEmpty ? nil : Array(history.prefix(8))
        story.marks = located.filter { $0.kind != "recent" }
    }

    static func contentDigest(_ story: PortableStory) -> String {
        WebStoryRevisionIDMap.sha256(of: Data(story.chapters.map { "\($0.title)\u{1}\(normalized($0.text))" }.joined(separator: "\u{2}").utf8))
    }

    static func chapterDigests(_ story: PortableStory) -> [String] {
        story.chapters.map { WebStoryRevisionIDMap.sha256(of: Data(normalized($0.text).utf8)) }
    }

    static func isCovered(_ duplicate: PortableStory, by keeper: PortableStory) -> Bool {
        guard duplicate.id != keeper.id, duplicate.follow == nil, duplicate.cover == nil || duplicate.cover == keeper.cover,
              contentDigest(duplicate) == contentDigest(keeper),
              zip(duplicate.chapters, keeper.chapters).allSatisfy({ $0.annotations == nil || $0.annotations == $1.annotations }) else { return false }
        let position = Dictionary(uniqueKeysWithValues: keeper.chapters.enumerated().map { ($1.id, $0) })
        let local = Dictionary(uniqueKeysWithValues: duplicate.chapters.enumerated().map { ($1.id, $0) })
        func key(_ mark: StoryMark, _ chapters: [String: Int]) -> [String] {
            [mark.kind, String(chapters[mark.chapter] ?? -1), String(mark.fraction), mark.quote, mark.before,
             mark.after, mark.note, mark.title, mark.color]
        }
        let kept = Set(keeper.marks.filter { $0.kind != "progress" }.map { key($0, position) })
        guard duplicate.marks.filter({ $0.kind != "progress" }).allSatisfy({ kept.contains(key($0, local)) }) else { return false }
        if let progress = duplicate.marks.first(where: { $0.kind == "progress" }) {
            guard let saved = keeper.marks.first(where: { $0.kind == "progress" }), key(saved, position) == key(progress, local) else { return false }
        }
        let rules = Set(keeper.rules.map { "\($0.from)|\($0.to)|\($0.matchCase)|\($0.enabled)" })
        return duplicate.rules.allSatisfy { rules.contains("\($0.from)|\($0.to)|\($0.matchCase)|\($0.enabled)") }
    }

    private static func rekeyChapters(_ source: PortableStory, into id: String) -> ([StorySection], [String: String]) {
        var map: [String: String] = [:]
        let chapters = source.chapters.map { chapter -> StorySection in
            var copy = chapter
            copy.id = "local-" + StoryArchiveCodec.stableID("chapter:\(id):\(source.id):\(chapter.id)")
            copy.local = true
            map[chapter.id] = copy.id
            return copy
        }
        return (chapters, map)
    }

    private static func mergedRules(_ groups: [[StoryRule]], into id: String) -> [StoryRule] {
        var rules: [StoryRule] = []
        for rule in groups.joined() where !rules.contains(where: { $0.from == rule.from && $0.matchCase == rule.matchCase }) {
            var copy = rule
            copy.id = StoryArchiveCodec.stableID("rule:\(id):\(rule.id)")
            rules.append(copy)
        }
        return rules
    }

    static func recomputePercents(_ marks: [StoryMark], chapters: [StorySection]) -> [StoryMark] {
        var offsets: [String: (start: Int, length: Int)] = [:]
        var total = 0
        for chapter in chapters {
            let length = max(1, chapter.text.utf16.count)
            offsets[chapter.id] = (total, length)
            total += length
        }
        return marks.map { mark in
            guard let offset = offsets[mark.chapter] else { return mark }
            var copy = mark
            copy.percent = min(1, max(0, (Double(offset.start) + mark.fraction * Double(offset.length)) / Double(max(1, total))))
            return copy
        }
    }

    private static func relocate(_ mark: StoryMark, in text: String) -> StoryMark? {
        let normal = WebStoryAnchorResolver.normalize(text)
        let anchor = WebStoryRevisionAnchor(href: nil, quote: mark.quote, before: mark.before, after: mark.after)
        guard let match = WebStoryAnchorResolver.resolve(anchor, in: normal) else { return nil }
        var updated = mark
        updated.fraction = Double(normal[..<match.lowerBound].utf16.count) / Double(max(1, normal.utf16.count))
        updated.before = String(normal[..<match.lowerBound].suffix(48))
        updated.after = String(normal[match.upperBound...].prefix(48))
        updated.quote = String(normal[match])
        return updated
    }

    private static func paragraphs(_ text: String) -> [String] {
        text.components(separatedBy: "\n\n").filter { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    }

    private static func normalized(_ text: String) -> String {
        WebStoryAnchorResolver.normalize(text)
    }

    private static func recurringParagraphs(_ chapters: [StorySection]) -> Set<String> {
        guard chapters.count >= 3 else { return [] }
        var counts: [String: Int] = [:]
        for chapter in chapters {
            let lines = paragraphs(chapter.text).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            let edges = Set(lines.prefix(2) + lines.suffix(2)).filter { $0.count <= 200 }
            for line in edges { counts[line, default: 0] += 1 }
        }
        let threshold = max(3, Int((Double(chapters.count) * 0.4).rounded(.up)))
        return Set(counts.filter { $0.value >= threshold }.keys)
    }

    private static func isNavigation(_ line: String) -> Bool {
        guard line.count <= 120 else { return false }
        let pattern = /(?:[\s|·•\/<>«»\-–—]*(?:previous|prev|next|back|index|home|first|last|table of contents|contents|chapter list|toc)(?:\s+(?:chapter|page|post))?[\s|·•\/<>«»\-–—]*)+/
        return line.wholeMatch(of: pattern.ignoresCase()) != nil
    }

    private static func isAuthorNote(_ line: String) -> Bool {
        let pattern = /(?:a\/n|an:|t\/n|tl ?note|author['’]?s? notes?|translator['’]?s? notes?)(?![a-z])/
        return line.prefixMatch(of: pattern.ignoresCase()) != nil
    }

    private static func validate(_ story: PortableStory) throws {
        try StoryBookTransferIDs.validate(story)
        try StoryArchiveCodec.validate(StoryArchive(format: "enve-stories", version: 1, device: "story-volume", books: [story], rules: []))
    }
}
#endif
