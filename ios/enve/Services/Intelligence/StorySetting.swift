#if os(iOS)
import Foundation
import NaturalLanguage

nonisolated struct StorySetting {
    let name: String
    let passages: [LibrarianEvidence.Hit]
    let recurring: Bool

    private static let question = StoryPattern(#"(?i)\b(?:where (?:does|did|do|is|was|are|were) (?:this |the |our )?(?:book|novel|story|plot|scene|chapter|events?|action|it) (?:mainly |mostly |actually )?(?:take place|happen|occur|set|based|unfold)|where (?:does |did |is |was )?this (?:take place|happen|set)|where (?:is|was) (?:this |the )?(?:book|novel|story|chapter|scene) (?:taking place|happening)|(?:what(?:['’]s| is| was)|describe|tell me (?:about )?) (?:the |this (?:book|story)['’]s )?(?:main |geographic )?setting|(?:what|which) (?:city|town|country|place|world) (?:does|is|was) (?:this|the|it))\b"#)
    static func matches(_ text: String) -> Bool { question.has(text) }

    static let unknown = "I can’t pin down where the story takes place from what you’ve read so far."

    static func evidence(_ places: [StorySetting], limit: Int) -> [LibrarianEvidence.Hit] {
        var seen = Set<String>()
        return Array(places.prefix(3).flatMap { $0.passages.prefix(2) }
            .filter { seen.insert($0.text).inserted }.prefix(limit)).sorted { $0.source < $1.source }
    }

    private static let lead = StoryPattern(#"(?i)^(?:so far,? )?(?:the |this )?(?:book|story|novel|action|scene|chapter) (?:takes place|is set|occurs|happens|unfolds) (?:mainly |mostly )?(?:in|at|on|around) "#)

    static func supports(_ answer: String, places: [StorySetting], citing passages: [String]) -> Bool {
        guard places.prefix(2).contains(where: { place in
            answer.contains(place.name) && passages.contains { $0.contains(place.name) }
        }) else {
            return false
        }
        return LibrarianEvidence.supported(lead.removingMatches(answer), by: passages)
    }

    static func answer(_ places: [StorySetting], citing passages: [String]) -> String {
        guard let first = places.first, passages.contains(where: { $0.contains(first.name) }) else { return unknown }
        if let second = places.dropFirst().first, first.recurring, second.recurring,
           passages.contains(where: { $0.contains(second.name) }) {
            return "So far, two of the main settings are \(first.name) and \(second.name)."
        }
        return first.recurring ? "So far, the story centers on \(first.name)." : "One place the story takes us is \(first.name)."
    }

    private static let generic = Set("North South East West Time Christmas Easter Thanksgiving New Year God Heaven Summer Winter Autumn Spring Sir Lord Hall".split(separator: " ").map(String.init))
    private static let venue = StoryPattern(#"\b(?:Academy|University|College|School|Island|Isles|City|Kingdom|Village|County|Valley|Castle|Palace|Forest|Street|Square|Station|Harbor|Bay|Manor|Park|Gardens|Hospital|Inn|Farm|Mountains|River|Lake|Sea|Desert|Ocean)\b"#)
    private static let location = StoryPattern(#"(?i)\b(?:in|at|on|inside|outside|around|near|through|across|within|entered|reached|here in|part of|valley of|streets of|area of|neighborhood of|travelled to|went to|moved to|arrived in|lived in|settled in|returned to|back in|came to|town of|city of|village of|island of|land of|kingdom of) (?:the )?$"#)
    private static let rooted = StoryPattern(#"(?i)\b(?:lived?|living|grew up|resided|located|based|staying|settled|worked|studied|set|takes place|took place|arrived|home|school|farm|streets|town|city|village|island|campus|valley|kingdom) (?:here |there |just |out )?(?:in|at|near|on|of) (?:the )?$"#)
    private static let surroundings = StoryPattern(#"(?i)\b(?:buildings|grounds|campus|streets|houses|residents|students|surroundings|walls|roofs|town|village|city|island|valley|river|shores) (?:at|in|of|around) (?:the )?$"#)
    private static let remote = StoryPattern(#"(?i)\b(?:they say|reports? (?:of|from)|rumou?rs?|heard (?:of|that|about)|happening in|news from|spent the last|had been|he’s been|she’s been|used to|years ago|months ago|once lived|back home|away in)\b"#)
    private static let home = StoryPattern(#"(?i)\b(?:lived?|living|grew up|home|town|village|city|school|campus|academy|island|farm|country|house|residents|inhabitants|students|buildings|streets|valley|kingdom)\b"#)
    private static let person = StoryPattern(#"^(?:['’]s\b|,? (?:said|asked|replied|exclaimed|cried|answered|nodded|smiled|thought|laughed|looked|told|felt|knew|wanted|decided)\b)"#)
    private static let reject = StoryPattern(#"(?i)\b(?:would like to|dreamed of|wish I|someday|plan to|hope to|if I|as if|rather than|published|publisher|copyright|edition|illustrated by)\b"#)

    private struct Candidate {
        var mentions = 0
        var locations = 0
        var people = 0
        var personalNames = 0
        var direct = 0
        var geographic = 0
        var examples: [(score: Int, hit: LibrarianEvidence.Hit)] = []
    }

    @concurrent
    static func ranked(_ passages: [String]) async throws -> [StorySetting] {
        try places(in: passages)
    }

    static func places(in passages: [String]) throws -> [StorySetting] {
        let tagger = NLTagger(tagSchemes: [.nameType])
        var candidates = [String: Candidate]()
        for (index, passage) in passages.enumerated() {
            try Task.checkCancellation()
            var geography = Set<String>()
            var people = Set<String>()
            tagger.string = passage
            tagger.enumerateTags(in: passage.startIndex..<passage.endIndex, unit: .word, scheme: .nameType,
                                 options: [.omitWhitespace, .omitPunctuation, .joinNames]) { tag, range in
                if tag == .placeName { geography.insert(String(passage[range])) }
                if tag == .personalName { people.insert(String(passage[range])) }
                return true
            }
            for line in try StoryEncyclopedia.sentences(passage) {
                guard line.text.count >= 18, !reject.has(line.text) else { continue }
                for name in line.names where !name.titled {
                    let key = name.text
                    guard key.count >= 3, !generic.contains(key), key.contains(" ") || !venue.has(key) else { continue }
                    let after = String(line.text[name.range.upperBound...].prefix(30))
                    let before = String(line.text[..<name.range.lowerBound].suffix(52))
                    let mapped = geography.contains(key)
                    let named = venue.has(key) && key.contains(" ")
                    let located = location.has(before)
                    let direct = rooted.has(before) || surroundings.has(before)
                    let actor = person.has(after)
                    candidates[key, default: Candidate()].mentions += 1
                    if people.contains(key) { candidates[key]?.personalNames += 1 }
                    if actor { candidates[key]?.people += 1 }
                    if direct { candidates[key]?.direct += 1 }
                    if mapped { candidates[key]?.geographic += 1 }
                    guard !actor, named || located || (mapped && home.has(line.text)) else { continue }
                    if before.hasSuffix("looked at ") || before.hasSuffix("looking at ") { continue }
                    if located || direct { candidates[key]?.locations += 1 }
                    var score = (located ? 5 : 0) + (named ? 3 : 0) + (home.has(line.text) ? 4 : 0)
                    if mapped { score += 2 }
                    if remote.has(line.text) { score -= 7 }
                    if direct { score += 8 }
                    if line.text.hasPrefix("“") || line.text.hasSuffix("?") { score -= 2 }
                    if line.text.count > 350 { score -= 2 }
                    let hit = LibrarianEvidence.Hit(source: index, text: line.text)
                    candidates[key]?.examples.append((score, hit))
                }
            }
        }
        let venues = candidates.keys.filter { venue.has($0) && $0.contains(" ") }
        let aliases = Dictionary(grouping: venues, by: { String($0.prefix { $0 != " " }) })
        for (short, names) in aliases where names.count == 1 {
            let full = names[0]
            guard let extra = candidates[short], extra.locations > extra.people,
                  let venue = candidates[full], venue.mentions > 1 || venue.direct > 0 else { continue }
            candidates[full]?.mentions += extra.mentions
            candidates[full]?.locations += extra.locations
            candidates[full]?.examples += extra.examples
            candidates.removeValue(forKey: short)
        }
        var ranked = [(score: Int, place: StorySetting)]()
        for (name, entry) in candidates {
            let named = venue.has(name) && name.contains(" ")
            guard entry.locations > 0 || (named && entry.mentions > 1),
                  entry.locations + entry.direct + entry.geographic > entry.people || named,
                  entry.personalNames <= entry.locations + entry.geographic || named || entry.direct > 0,
                  entry.direct > 0 || named || entry.mentions >= 2 && (entry.geographic > 0 || entry.locations >= 2),
                  let best = entry.examples.map(\.score).max(), best >= 7 || best >= 4 && (entry.locations >= 3 || named && entry.mentions >= 3) else { continue }
            let frequency = min(15, entry.locations) * 3 + min(25, entry.mentions) + (named ? 5 : 0)
            let score = best + min(4, entry.geographic) + frequency - entry.people * 2
            var seen = Set<Int>()
            let evidence = entry.examples.sorted {
                $0.score == $1.score ? $0.hit.source < $1.hit.source : $0.score > $1.score
            }.map(\.hit).filter { seen.insert($0.source).inserted }
            let recurring = entry.mentions >= 3 && evidence.count >= 2
            ranked.append((score, StorySetting(name: name, passages: Array(evidence.prefix(3)), recurring: recurring)))
        }
        guard let best = ranked.map(\.score).max() else { return [] }
        return ranked.filter { $0.score * 3 >= best }.sorted { $0.score == $1.score ? $0.place.name < $1.place.name : $0.score > $1.score }.map(\.place)
    }
}
#endif
