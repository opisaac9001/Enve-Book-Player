import Foundation

@MainActor
struct ReaderInkRecents {
    static let limit = 4
    private static let key = "reader.selectionPalette.recentInks"

    let defaults: UserDefaults

    var colors: [String] { defaults.stringArray(forKey: Self.key) ?? [] }

    @discardableResult
    func record(_ hex: String) -> [String] {
        let color = hex.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !color.isEmpty else { return colors }
        let updated = Array(([color] + colors.filter { $0.caseInsensitiveCompare(color) != .orderedSame }).prefix(Self.limit))
        defaults.set(updated, forKey: Self.key)
        return updated
    }

    static func palette(
        recent: [String],
        selected: String,
        base: [String] = ReaderInkMeaning.allCases.map(\.hex),
        slots: Int
    ) -> [String] {
        var seen = Set<String>()
        let ordered = ([selected] + recent + base).filter { seen.insert($0.uppercased()).inserted }
        return Array(ordered.prefix(max(1, slots)))
    }

    static func slots(width: CGFloat, actionCount: Int, target: CGFloat, spacing: CGFloat) -> Int {
        let fixed = CGFloat(actionCount + 1) * (target + spacing) + 1 + spacing
        return min(limit, max(1, Int((width - fixed) / (target + spacing))))
    }
}
