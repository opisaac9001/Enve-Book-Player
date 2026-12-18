#if !os(tvOS)
import Foundation
import Observation

@MainActor
@Observable
final class ReaderPronunciations {
    struct Rule: Codable, Identifiable, Equatable {
        var id = UUID()
        var spelling: String
        var replacement: String
        var matchCase = false
    }

    static let ruleLimit = 250
    static let textLimit = 120
    static let sharedKey = "reader.pronunciations.shared"

    static func bookRulesKey(_ bookID: String) -> String { "reader.pronunciations.book." + bookID }

    private let defaults: UserDefaults
    private let bookKey: String
    private(set) var enabled: Bool
    private(set) var disabled: Set<UUID>
    private(set) var local: [Rule] = []
    private(set) var shared: [Rule] = []
    private(set) var matcher = PronunciationMatcher(rules: [])

    init(bookID: String, defaults: UserDefaults) {
        self.defaults = defaults
        bookKey = Self.bookRulesKey(bookID)
        enabled = defaults.object(forKey: bookKey + ".enabled") as? Bool ?? true
        disabled = Set((defaults.stringArray(forKey: bookKey + ".disabled") ?? []).compactMap(UUID.init(uuidString:)))
        local = read(bookKey)
        shared = read(Self.sharedKey)
        refresh()
    }

    private func read(_ key: String) -> [Rule] {
        guard let data = defaults.data(forKey: key) else { return [] }
        return (try? JSONDecoder().decode([Rule].self, from: data)) ?? []
    }

    func setEnabled(_ value: Bool) {
        enabled = value
        defaults.set(value, forKey: bookKey + ".enabled")
        refresh()
    }

    func setRule(_ id: UUID, enabled: Bool) {
        if enabled { disabled.remove(id) } else { disabled.insert(id) }
        defaults.set(disabled.map(\.uuidString), forKey: bookKey + ".disabled")
        refresh()
    }

    private func refresh() {
        let rules = [local, shared].flatMap { list in
            list.filter { !disabled.contains($0.id) }.sorted { $0.matchCase && !$1.matchCase }
        }
        matcher = PronunciationMatcher(rules: enabled ? rules : [])
    }

    func validationIssue(_ rule: Rule, forBook: Bool) -> String? {
        let rules = forBook ? local : shared
        if rule.spelling.utf16.count > Self.textLimit || rule.replacement.utf16.count > Self.textLimit {
            return "Use at most 120 characters per field."
        }
        if rules.count >= Self.ruleLimit && !rules.contains(where: { $0.id == rule.id }) {
            return "This list can hold 250 rules."
        }
        if rules.contains(where: {
            $0.id != rule.id && $0.matchCase == rule.matchCase &&
            (rule.matchCase ? $0.spelling == rule.spelling : $0.spelling.caseInsensitiveCompare(rule.spelling) == .orderedSame)
        }) {
            return "This spelling already exists. Tap the rule to edit it."
        }
        return nil
    }

    func save(_ rule: Rule, forBook: Bool) {
        guard validationIssue(rule, forBook: forBook) == nil else { return }
        var rules = forBook ? local : shared
        rules.removeAll { $0.id == rule.id }
        rules.insert(rule, at: 0)
        update(rules, forBook: forBook)
    }

    func remove(_ id: UUID, forBook: Bool) {
        if disabled.contains(id) { setRule(id, enabled: true) }
        update((forBook ? local : shared).filter { $0.id != id }, forBook: forBook)
    }

    private func update(_ rules: [Rule], forBook: Bool) {
        defaults.set(try? JSONEncoder().encode(rules), forKey: forBook ? bookKey : Self.sharedKey)
        if forBook { local = rules } else { shared = rules }
        refresh()
    }
}

struct PronunciationMatcher {
    struct Edit {
        let source: NSRange
        let spoken: NSRange
    }

    private let rules: [ReaderPronunciations.Rule]
    private let expression: NSRegularExpression?

    init(rules: [ReaderPronunciations.Rule]) {
        self.rules = rules.filter { !$0.spelling.isEmpty && !$0.replacement.isEmpty }
            .sorted { $0.spelling.count > $1.spelling.count }
        let alternatives = self.rules.map { rule in
            let literal = NSRegularExpression.escapedPattern(for: rule.spelling)
            return rule.matchCase ? "(\(literal))" : "((?i:\(literal)))"
        }
        let word = #"[\p{L}\p{M}\p{N}_]"#
        expression = alternatives.isEmpty ? nil : try? NSRegularExpression(
            pattern: "(?<!\(word))(?:\(alternatives.joined(separator: "|")))(?!\(word))"
        )
    }

    func apply(to text: String) -> (text: String, edits: [Edit]) {
        guard let expression else { return (text, []) }
        let original = text as NSString
        var edits: [Edit] = []
        var result = ""
        var cursor = 0
        for match in expression.matches(in: text, range: NSRange(location: 0, length: original.length)) {
            guard let index = rules.indices.first(where: { match.range(at: $0 + 1).location != NSNotFound }) else { continue }
            result += original.substring(with: NSRange(location: cursor, length: match.range.location - cursor))
            let replacement = rules[index].replacement
            edits.append(Edit(source: match.range, spoken: NSRange(location: result.utf16.count, length: replacement.utf16.count)))
            result += replacement
            cursor = NSMaxRange(match.range)
        }
        result += original.substring(from: cursor)
        return (result, edits)
    }
}
#endif
