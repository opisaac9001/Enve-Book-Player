#if os(iOS)
import Foundation

nonisolated struct StoryGuideSection: Sendable, Hashable {
    let chapter: String
    let text: String
}

nonisolated struct StoryEntry: Sendable, Identifiable {
    struct Connection: Sendable {
        let name: String
        var relationship: String?
        var evidence: StoryGuideSection?
        var meeting: StoryGuideSection?
        var action: String?
        var event: StoryGuideSection?

        var passages: [StoryGuideSection] { [meeting, evidence, event].compactMap { $0 } }
    }

    let name: String
    var id: String { name }
    var kind = "Terms"
    var aliases: [String] = []
    var portrait: StoryGuideSection?
    var timeline: [StoryGuideSection] = []
    var connections: [Connection] = []
    var recent = false
}

nonisolated enum StoryEncyclopedia {
    private static let places = Set("City River Island Bay House Forest Mountain Castle Keep Tower Sea Valley Lake Village".split(separator: " "))
    private static let groups = Set("Guild Order Council Clan Company Legion Brotherhood Army Society Alliance".split(separator: " "))
    private static let aliases = StoryPattern(#"(\p{Lu}[\p{L}\p{M}’'-]+(?: +\p{Lu}[\p{L}\p{M}’'-]+){0,2}),? +(?:also known as|known as|nicknamed|called herself|called himself) +[“"]?(\p{Lu}[\p{L}\p{M}’'-]+(?: +\p{Lu}[\p{L}\p{M}’'-]+){0,2})"#)
    private static let person = StoryPattern(#"^(?:said|replied|asked|whispered|laughed|answered|walked|shouted|smiled|waved|nodded|turned|spoke|cried|looked)\b"#, ignoringCase: true)
    private static let identity = StoryPattern(#"^(?:, +(?:a|an|the|who|known|also) | +(?:is|was|became|serves as) +(?:a|an|the) )"#, ignoringCase: true)
    private static let place = StoryPattern(#"\b(?:in|at|near|toward|outside|inside|from|across|entered|visited) +(?:the +)?$"#, ignoringCase: true)
    private static let breaks = StoryPattern(#"(?<=[.!?])\s+(?=[“"‘\p{Lu}])"#)
    private static let honorific = StoryPattern(#"\b(?:Mr|Mrs|Ms|Dr|Prof|Rev|Col|St)\.$"#)
    private static let speech = StoryPattern(#"\b(?:said|asked|cried|answered|replied|whispered|returned|exclaimed|remarked|called|continued|shouted|told) +$"#)
    private static let clue = StoryPattern(#"^(?:was|had|went|felt|took|replied|thought|seemed|came|stood|looked|found|began|knew|saw|wished|tried|sat|turned|went|gave|spoke)\b"#)

    private final class Notes {
        var entry: StoryEntry
        var people = 0
        var places = 0
        var count = 0
        var last = -1
        var best = 0
        var chapters: [Int: (Int, StoryGuideSection)] = [:]
        var links: [String: StoryEntry.Connection] = [:]

        init(_ name: String) { entry = StoryEntry(name: name) }

        func record(_ evidence: StoryGuideSection, at index: Int, score: Int) {
            if score > best {
                best = score
                entry.portrait = evidence
            }
            if score > (chapters[index]?.0 ?? 0) { chapters[index] = (score, evidence) }
        }

        func connect(_ other: String, at index: Int, evidence: StoryGuideSection, scene: StoryScene) {
            people += 1
            record(evidence, at: index, score: scene.role == nil ? 2 : 3)
            var link = links[other] ?? .init(name: other)
            if let role = scene.role {
                link.relationship = role
                link.evidence = evidence
            } else if let action = scene.action {
                if link.action == nil || (link.action == "Together" && action == "In conversation") ||
                    action.hasPrefix(entry.name + " ") || action.hasPrefix(other + " ") {
                    link.action = action
                    link.event = evidence
                }
            } else if link.meeting == nil { link.meeting = evidence }
            links[other] = link
        }

        func finish(total: Int, kept: Set<String>) -> StoryEntry? {
            let suffix = entry.name.split(separator: " ").last ?? ""
            guard entry.portrait != nil, !links.isEmpty || (people > 0 && count > 0) ||
                    places > 0 || count >= 3 || groups.contains(suffix) else { return nil }
            if groups.contains(suffix) { entry.kind = "Groups" }
            else if places > people && links.isEmpty { entry.kind = "Places" }
            else if people > 0 || !links.isEmpty { entry.kind = "People" }
            entry.recent = last >= total - 2
            entry.timeline = chapters.sorted { $0.key < $1.key }.map { $0.value.1 }
            entry.connections = Array(links.values.filter { kept.contains($0.name) }.sorted {
                let a = $0.passages.count, b = $1.passages.count
                return a == b ? $0.name < $1.name : a > b
            }.prefix(24))
            return entry
        }
    }

    static func sentences(_ text: String) throws -> [StoryLine] {
        var lines: [StoryLine] = []
        for (paragraph, source) in text.components(separatedBy: "\n").enumerated() {
            try Task.checkCancellation()
            func append(_ fragment: Substring) {
                let value = String(fragment.trimmingCharacters(in: .whitespacesAndNewlines).prefix(720))
                if value.count > 2 { lines.append(.init(text: value, names: StoryNames.scan(value), paragraph: paragraph)) }
            }
            var from = source.startIndex
            for range in breaks.ranges(source) {
                let part = source[from..<range.lowerBound]
                if honorific.has(String(part.suffix(10))) { continue }
                append(part)
                from = range.upperBound
            }
            append(source[from...])
        }
        return lines
    }

    @concurrent
    static func build(_ sections: [StoryGuideSection]) async throws -> [StoryEntry] {
        let chapters = try sections.map { try sentences($0.text) }
        var labels = StoryNames.resolve(chapters.flatMap { $0.flatMap(\.names) })
        var notes: [String: Notes] = [:]
        for line in chapters.joined() {
            for range in aliases.ranges(line.text) {
                let text = String(line.text[range])
                if let name = aliases.capture(text), let key = labels[name], let alias = aliases.capture(text, 2), labels[alias] != nil {
                    labels[alias] = key
                }
            }
        }
        for (index, chapter) in chapters.enumerated() {
            for line in chapter {
                try Task.checkCancellation()
                let text = line.text
                let evidence = StoryGuideSection(chapter: sections[index].chapter, text: text)
                for mention in line.names {
                    let key = labels[mention.text] ?? mention.text
                    let info = notes[key] ?? Notes(key)
                    notes[key] = info
                    if mention.text != key && !info.entry.aliases.contains(mention.text) { info.entry.aliases.append(mention.text) }
                    let left = String(text[..<mention.range.lowerBound].suffix(36))
                    let context = String(text[mention.range.upperBound...].prefix(50))
                    let right = String(context.drop(while: { " ,”\"".contains($0) }))
                    let speaks = person.has(right) || speech.has(left)
                    let location = place.has(left) || places.contains(key.split(separator: " ").last ?? "")
                    if mention.titled || speaks || (clue.has(right) && !location) { info.people += 1 }
                    if location { info.places += 1 }
                    if left.contains(where: \.isLetter) || mention.titled || key.contains(" ") { info.count += 1 }
                    let score: Int
                    if identity.has(context) && !text.contains("“") { score = 5 }
                    else if StoryScenes.smallTalk.has(text) { score = 0 }
                    else if (40...250).contains(text.count) && !text.contains("“") { score = 2 }
                    else { score = 1 }
                    info.last = index
                    info.record(evidence, at: index, score: score)
                }
            }
        }
        let people = Set(notes.filter { $0.value.people >= 2 && $0.value.people > $0.value.places }.keys)
        var shared: [[String]: [(Int, StoryScene)]] = [:]
        func connect(_ index: Int, _ scene: StoryScene) {
            let evidence = StoryGuideSection(chapter: sections[index].chapter, text: scene.text)
            notes[scene.first]?.connect(scene.second, at: index, evidence: evidence, scene: scene)
            notes[scene.second]?.connect(scene.first, at: index, evidence: evidence, scene: scene)
        }
        for (index, lines) in chapters.enumerated() {
            for i in lines.indices {
                try Task.checkCancellation()
                for scene in StoryScenes.find(lines, i, labels: labels, people: people) {
                    if scene.action == "Shared scene" {
                        shared[[scene.first, scene.second].sorted(), default: []].append((index, scene))
                    } else { connect(index, scene) }
                }
            }
        }
        for (pair, passages) in shared where passages.count >= 2 && notes[pair[0]]?.links[pair[1]] == nil {
            if let best = passages.max(by: { StoryScenes.relevance($0.1) < StoryScenes.relevance($1.1) }) {
                connect(best.0, best.1)
            }
        }
        let kept = Set(notes.keys)
        return notes.values.sorted {
            if $0.last != $1.last { return $0.last > $1.last }
            if $0.count != $1.count { return $0.count > $1.count }
            return $0.entry.name < $1.entry.name
        }.compactMap { $0.finish(total: sections.count, kept: kept) }
    }
}
#endif
