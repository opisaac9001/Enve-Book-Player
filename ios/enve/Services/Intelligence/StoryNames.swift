#if os(iOS)
import Foundation

nonisolated struct StoryPattern {
    private let regex: NSRegularExpression

    init(_ pattern: String, ignoringCase: Bool = false) {
        regex = try! NSRegularExpression(pattern: pattern, options: ignoringCase ? .caseInsensitive : [])
    }

    func has(_ text: String) -> Bool {
        regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)) != nil
    }

    func capture(_ text: String, _ group: Int = 1) -> String? {
        guard let match = regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)),
              let range = Range(match.range(at: group), in: text) else { return nil }
        return String(text[range])
    }

    func ranges(_ text: String) -> [Range<String.Index>] {
        regex.matches(in: text, range: NSRange(text.startIndex..., in: text)).compactMap { Range($0.range, in: text) }
    }

    func removingMatches(_ text: String) -> String {
        regex.stringByReplacingMatches(in: text, range: NSRange(text.startIndex..., in: text), withTemplate: "")
    }
}

nonisolated struct StoryName {
    let text: String
    let range: Range<String.Index>
    let titled: Bool
}

nonisolated enum StoryNames {
    private static let token = StoryPattern(#"(?<![\p{L}’'-])(?:(?:Mr|Mrs|Dr|Ms|Prof|Rev|Miss|Sir|Lady|Captain|Colonel|Inspector|Doctor)\.? +)?\p{Lu}[\p{Ll}\p{M}-]+(?:\p{Lu}\p{Ll}+)*(?: +\p{Lu}[\p{Ll}\p{M}-]+(?:\p{Lu}\p{Ll}+)*){0,2}"#)
    private static let prefix = StoryPattern(#"^(Mr|Mrs|Dr|Ms|Prof|Rev|Miss|Sir|Lady|Captain|Colonel|Inspector|Doctor)\.? +"#)
    private static let ignored = Set("""
        Mr Mrs Miss Ms Dr Prof Rev Sir Lady Doctor Captain Colonel Inspector Madam Madame Lord Dear My Your His Her Our Their I You He She We They It Its
        Who Whose What Which Where Why When How That There Here These Those This The Then Now And But Yet Or If So As After Before While During At In Inside Outside Near On To From For With Of One
        No Yes Oh Ah Well Why An All Very Come Good Poor Young Old Little Every Each Both Once Only Just Such By As Another Not Even Never Upon Under Over Out Into Up Down
        Monday Tuesday Wednesday Thursday Friday Saturday Sunday Nor Nay Neither Having Dearest Console Ladyship Though Whenever Presently Meanwhile Finally Since Until Brother Elder Lieutenant Professor Aunt Uncle Besides Nonsense Today Everybody Nobody Beyond Next None Really However
        Chapter Book Part Let Indeed Perhaps Nothing Something Everything Surely Do Did Does Have Has Had Can Could Would Should Was Is Am Are Be Must Might Shall
        God Heaven Thank Goodness Please Pray Look See Tell Think Now First Last Most Great Misses Without About Still Rather Soon Some Any Such Being Quite Too
        """.split(whereSeparator: \.isWhitespace).map(String.init))
    private static let months = Set("January February March April May June July August September October November December".split(separator: " ").map(String.init))

    static func scan(_ text: String) -> [StoryName] {
        token.ranges(text).compactMap { range in
            let raw = String(text[range])
            let title = prefix.capture(raw, 0) ?? ""
            var words = raw.dropFirst(title.count).split(separator: " ").drop(while: { ignored.contains(String($0)) })
            if words.count > 1, let first = words.first, months.contains(String(first)) { words = words.dropFirst() }
            guard let first = words.first else { return nil }
            let start = text.index(range.lowerBound, offsetBy: raw.distance(from: raw.startIndex, to: first.startIndex) - title.count)
            return StoryName(text: title + words.joined(separator: " "), range: start..<range.upperBound, titled: !title.isEmpty)
        }
    }

    static func resolve(_ names: [StoryName]) -> [String: String] {
        var counts: [String: Int] = [:]
        for name in names { counts[name.text, default: 0] += 1 }
        var titles: [String: Set<String>] = [:]
        var forms: [String: String] = [:]
        for form in counts.keys {
            let bare = prefix.removingMatches(form)
            forms[form] = bare
            if let title = prefix.capture(form) { titles[bare, default: []].insert(title) }
        }
        var first: [String: [String]] = [:], last: [String: [String]] = [:]
        for name in Set(forms.values) {
            let words = name.components(separatedBy: " ")
            guard words.count == 2, words.allSatisfy({ $0.count >= 2 && !ignored.contains($0) }),
                  counts[name, default: 0] > 1 || forms[words[1]] == nil || titles[words[0]] == nil else { continue }
            first[words[0], default: []].append(name)
            last[words[1], default: []].append(name)
        }
        let distinct: Set<String> = ["Miss", "Mrs", "Ms", "Lady", "Sir"]
        var result = forms
        for (form, bare) in forms where !bare.contains(" ") {
            let family = last[bare] ?? []
            let title = prefix.capture(form)
            let common = (titles[bare] ?? []).subtracting(distinct)
            let target = title ?? (common.count == 1 ? common.first : nil)
            let matches = family.filter { titles[$0]?.contains(target ?? "") == true }
            if matches.count == 1 { result[form] = matches[0] }
            else if distinct.contains(title ?? ""), first[bare] == nil { result[form] = form }
            else if let given = first[bare] { result[form] = given.count == 1 ? given[0] : bare }
            else if family.count == 1, distinct.isDisjoint(with: titles[bare] ?? []) { result[form] = family[0] }
        }
        return result
    }
}
#endif
