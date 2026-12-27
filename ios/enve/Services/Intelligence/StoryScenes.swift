#if os(iOS)
import Foundation

nonisolated struct StoryLine {
    let text: String
    let names: [StoryName]
    let paragraph: Int
}

nonisolated struct StoryScene {
    let first: String
    let second: String
    let text: String
    var role: String?
    var action: String?
}

nonisolated enum StoryScenes {
    private static let possessive = StoryPattern(#"^['’]s (?:elder |older |younger |best |dearest |only |little )?(mother|father|brother|sister|daughter|son|wife|husband|friend|mentor|uncle|aunt|cousin|rival|teacher|partner|apprentice|enemy|guardian|ally|companion|fiancé|fiancée|niece|nephew|secretary|assistant|employer)\b(?![’'])"#)
    private static let namedRole = StoryPattern(#"^(?:['’]s |,? ?(?:met|found|joined|visited|called|followed|and|with|to) (?:his|her|their) )(?:elder |older |younger |best |dearest |only |little )?(mother|father|brother|sister|daughter|son|wife|husband|friend|mentor|uncle|aunt|cousin|rival|teacher|partner|apprentice|enemy|guardian|ally|companion|fiancé|fiancée|niece|nephew|secretary|assistant|employer),?$"#)
    private static let action = StoryPattern(#"^(?:had |has )?(rescued|saved|betrayed|protected|defended|married|adopted|trained|mentored|taught|arrested|captured|freed|killed|wounded|attacked|defeated|accused|blackmailed|forgave|abandoned|trusted|warned|confided in|begged|persuaded|refused|invited|embraced|accompanied|proposed to|apologized to|quarrelled with|danced with|wrote to|engaged to|fell in love with|comforted|congratulated|followed|sacrificed herself for|sacrificed himself for)$"#)
    private static let met = StoryPattern(#"^(?:had )?(?:first )?(?:met|ran into|crossed paths with|was introduced to|became acquainted with)$"#)
    private static let joint = StoryPattern(#"^ (?:had )?(?:first )?(?:met|crossed paths)\b"#)
    private static let setting = StoryPattern(#"\b(?:Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday|morning|afternoon|evening|night|noon|midnight|yesterday|during|while|when|at|inside|outside|near|in the|on the|on a|for the first time|first met|was \p{L}+ing|were \p{L}+ing|had gone|had come|went to|stopped by|came to)\b"#, ignoringCase: true)
    private static let venue = StoryPattern(#"\b(?:at|in|into|inside|outside|to|near|through|from) (?:the |a |an )?[^,.;:!?\n]{0,52}\b(?:laboratory|hospital|shop|school|station|market|inn|hotel|bridge|garden|store|library|park|hall|lake|river|court|church|street|office|restaurant|theatre|ball|party)\b"#, ignoringCase: true)
    private static let activity = StoryPattern(#"\b(?:holding|carrying|working|trying|examining|bending|running|discover(?:y|ed)|reading|experiment|studying|looking for|searching|waiting|buying|selling)\b"#, ignoringCase: true)
    private static let continuation = StoryPattern(#"^(?:He|She|They|It|Both|That|There|While|At the time|The two)\b"#)
    private static let uncertain = StoryPattern(#"\b(?:if|perhaps|maybe|rumou?red|allegedly|dreamed|wished|pretended|might|could|would|unless)\b|\?"#, ignoringCase: true)
    static let smallTalk = StoryPattern(#"\b(?:hello|hi|greeted|waved|nodded|smiled|smile|goodbye|good morning|good evening)\b"#, ignoringCase: true)
    private static let pronoun = StoryPattern(#"^(He|She) (?:had )?([a-z ]{3,26}) $"#)
    private static let motion = StoryPattern(#"\b(?:was|went|stood|arrived|came|walked|hurried|rushed|ran|rode|stepped|entered|found|took)\b"#)
    private static let encounter = StoryPattern(#"\b(?:at each other|to each other|each other’s eyes|face to face|one another)\b"#)
    private static let sharedAction = StoryPattern(#"^ (?:had |were |both |had both |were both )?(?:watched|promoted|refused|travelled|traveled|investigated|discovered|agreed|decided|fled|escaped|fought|arrived|quarrelled|attended|rescued)\b"#)
    private static let interaction = StoryPattern(#"\b(?:each other|one another|together|looked at|turned to|went with|walked|danced|met|offered|gave|led|took|refused|invited|left|told|brought|called on|kissed|advised|spoke to|joined|parted from|followed|helped|confessed|watched|exchanged|sent|carried|reached|sat|stood|recognized|handed|love|friend|sister|brother|mother|father|daughter|marriage|wedding|married)\b"#)
    private static let statedRole = StoryPattern(#"^(?:is|was|became|will (?:soon )?be) (?:the |a |an )?(mother|father|brother|sister|daughter|son|wife|husband|friend|mentor|uncle|aunt|cousin|rival|teacher|partner|apprentice|enemy|guardian|ally|companion|fiancé|fiancée|niece|nephew|secretary|assistant|employer) of$"#)
    private static let speech = StoryPattern(#"[,”"] (?:said|replied|cried|whispered|answered|declared|promised|begged) $"#)
    private static let subject = StoryPattern(#"\b(?:friends?|friendship|marry|marriage|love|sisters?|brothers?|rescue|promise|danger|death|wedding|confession|award|leave|win|won|passed)\b"#, ignoringCase: true)
    private static let addressing = StoryPattern(#"[“"](?:I|you|we|it|what|how|where|why|will|do|can|would|could|please|oh|have|are|did|let|don|tell)\b"#, ignoringCase: true)
    private static let attribution = StoryPattern(#"\b(?:thought|believed|suspected|imagined|claimed|convinced|persuaded|denied|heard|hoped|wondered|feared)\b"#, ignoringCase: true)
    private static let possession = StoryPattern(#"^[’']s (?:[a-z-]+ ){0,2}(?:purse|letter|key|money|ring|sword|passport|watch|diary|wallet|photograph)\b"#)
    private static let paired = StoryPattern(#"\b(?:each other|one another|together|arm in arm|dancing|parted|hand in hand)\b"#)
    private static let dialogue = StoryPattern(#"^[,!][”"] (?:said|asked|cried|whispered|replied|pleaded|answered|exclaimed|begged)$"#)
    private static let introduction = StoryPattern(#"\b(?:introducing (?:us|them|the two)|introduced (?:us|them|the two)|let me introduce|meet my)\b"#, ignoringCase: true)

    static func relevance(_ scene: StoryScene) -> Int {
        (subject.has(scene.text) ? 5 : 0) + (paired.has(scene.text) ? 4 : 0) +
            (venue.has(scene.text) ? 2 : 0) + (setting.has(scene.text) ? 1 : 0)
    }

    private static func context(_ lines: [StoryLine], _ i: Int, introduction: Bool) -> String {
        let line = lines[i]
        if introduction {
            let prior = lines[max(0, i - 12)..<i].map(\.text).filter { $0.count <= 320 }
            let place = venue.has(line.text) ? nil : prior.last(where: venue.has)
            let work = prior.last { activity.has($0) && !uncertain.has($0) }
            var parts: [String] = []
            for passage in prior where (passage == place || passage == work) && !parts.contains(passage) {
                parts.append(passage)
            }
            return (parts + [line.text]).joined(separator: " … ")
        }
        func nearby(_ index: Int) -> String? {
            guard lines.indices.contains(index) else { return nil }
            let text = lines[index].text
            guard text.count <= 300, !smallTalk.has(text), setting.has(text) else { return nil }
            return continuation.has(text) || line.names.contains { text.hasPrefix($0.text + " ") } ? text : nil
        }
        let before = nearby(i - 1)
        return [before == nil ? nil : nearby(i - 2), before, line.text, nearby(i + 1)].compactMap { $0 }.joined(separator: " ")
    }

    static func find(_ lines: [StoryLine], _ i: Int, labels: [String: String], people: Set<String>) -> [StoryScene] {
        let line = lines[i], text = line.text, names = line.names
        guard let first = names.first else { return [] }
        func resolve(_ name: StoryName) -> String { labels[name.text] ?? name.text }
        let tentative = uncertain.has(text) || attribution.has(text)
        let previous = i > 0 ? lines[i - 1] : nil
        let next = i + 1 < lines.count && lines[i + 1].paragraph == line.paragraph && lines[i + 1].text.count <= 220 ? lines[i + 1].text : nil
        func withContext() -> String {
            var parts: [String] = []
            if let previous, previous.paragraph == line.paragraph, previous.text.count <= 200,
               encounter.has(text) || setting.has(previous.text) { parts.append(previous.text) }
            parts.append(text)
            if let next, continuation.has(next) || next.hasPrefix("Neither ") { parts.append(next) }
            return parts.joined(separator: " ")
        }
        if names.count == 1 {
            guard let previous, previous.names.count == 1, let last = previous.names.first else { return [] }
            let a = resolve(last), b = resolve(first)
            guard a != b else { return [] }
            let start = String(text[..<first.range.lowerBound])
            let tail = text[first.range.upperBound...]
            let source = previous.text + " " + text
            if !tentative, last.range.lowerBound == previous.text.startIndex, motion.has(previous.text),
               !previous.text.contains("“"), !uncertain.has(previous.text), let verb = pronoun.capture(start, 2),
               !tail.hasPrefix("’s"), !tail.hasPrefix("'s") {
                if met.has(verb), setting.has(source) { return [.init(first: a, second: b, text: source)] }
                if action.has(verb) { return [.init(first: a, second: b, text: source, action: "Key event")] }
            }
            if text.hasPrefix("“"), start.hasSuffix(", "), tail.count == 1,
               speech.has(String(previous.text[..<last.range.lowerBound])), subject.has(text), !smallTalk.has(text),
               people.contains(a), people.contains(b) {
                return [.init(first: a, second: b, text: source, action: "In conversation")]
            }
            return []
        }
        var result: [StoryScene] = []
        for (left, right) in zip(names, names.dropFirst()) {
            let a = resolve(left), b = resolve(right)
            guard a != b else { continue }
            let bridge = text[left.range.upperBound..<right.range.lowerBound].trimmingCharacters(in: .whitespaces)
            let tail = String(text[right.range.upperBound...])
            let intro = left.range == first.range && bridge == "," && introduction.has(text)
            let mutual = bridge == "and" && encounter.has(tail) && venue.has(text) &&
                lines[max(0, i - 12)..<i].contains { $0.text.lowercased().contains("introduc") || $0.text.contains("caller") }
            let known = names.count == 2 && people.contains(a) && people.contains(b) && !smallTalk.has(text)
            func add(_ passage: String, role: String? = nil, action: String? = nil) {
                result.append(.init(first: a, second: b, text: passage, role: role, action: action))
            }
            if known, dialogue.has(bridge), text[..<left.range.lowerBound].count <= 6, (48...290).contains(tail.count),
               addressing.has(tail), subject.has(tail) || tail.count > 90 {
                add(text + (next.flatMap { $0.hasSuffix("”") ? " " + $0 : nil } ?? ""), action: "In conversation")
            } else if tentative {
                continue
            } else if let direct = possessive.capture(tail), ["is", "was", "became", ","].contains(bridge) {
                add(text, role: "\(a) · \(direct) of \(b)")
            } else if let role = namedRole.capture(bridge) {
                add(text, role: "\(b) · \(role) of \(a)")
            } else if intro || mutual || met.has(bridge) || (bridge == "and" && joint.has(tail)) {
                let evidence = context(lines, i, introduction: intro || mutual)
                if intro || mutual || setting.has(evidence) { add(evidence) }
            } else if known, ["held", "took", "had", "carried", "found", "stole", "returned"].contains(bridge), possession.has(tail) {
                add(text, action: "Key event")
            } else if tail.hasPrefix("’s") || tail.hasPrefix("'s") {
                continue
            } else if known, statedRole.has(bridge) {
                add(text, action: bridge.hasPrefix("will ") ? "Plans" : "Key event")
            } else if let deed = action.capture(bridge) {
                add(text, action: "\(a) \(deed) \(b)")
            } else if known, bridge == "and", sharedAction.has(tail), (70...300).contains(text.count) {
                add(withContext(), action: "Together")
            } else if known, interaction.has(text), (65...385).contains(text.count), !bridge.hasPrefix("’s"),
                      (interaction.has(bridge) && bridge.count < 60) || (paired.has(text) && bridge.count < 40) || bridge == "and" || bridge == "with" {
                let passage = withContext()
                if !encounter.has(text) || passage != text || text.count >= 100 { add(passage, action: "Shared scene") }
            }
        }
        return result
    }
}
#endif
