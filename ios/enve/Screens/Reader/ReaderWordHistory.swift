import Foundation

@MainActor
struct ReaderWordHistory {
    static let limit = 12
    private static let key = "reader.wordPanel.recentLookups"

    let defaults: UserDefaults

    var words: [String] { defaults.stringArray(forKey: Self.key) ?? [] }

    @discardableResult
    func record(_ term: String) -> [String] {
        let word = term.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !word.isEmpty else { return words }
        let updated = Array(([word] + words.filter { $0.caseInsensitiveCompare(word) != .orderedSame }).prefix(Self.limit))
        defaults.set(updated, forKey: Self.key)
        return updated
    }

    func clear() {
        defaults.removeObject(forKey: Self.key)
    }
}
