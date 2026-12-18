#if os(iOS)
import Foundation

struct ReaderMarkupTool: Codable, Equatable, Sendable {
    var style: ReaderAnnotationStyle
    var colorHex: String

    static let standard = ReaderMarkupTool(style: .highlight, colorHex: ReaderInkMeaning.keyPassage.hex)
}

@MainActor
struct ReaderMarkupPreferences {
    private static let toolKey = "reader.markup.lastTool"
    private static let autoHighlightKey = "reader.markup.autoHighlightSettledSelection"
    private static let vocabularyKey = "reader.markup.captureSelectedVocabulary"

    let defaults: UserDefaults

    var tool: ReaderMarkupTool {
        get {
            defaults.data(forKey: Self.toolKey).flatMap { try? JSONDecoder().decode(ReaderMarkupTool.self, from: $0) }
                ?? ReaderMarkupTool(style: .highlight, colorHex: defaults.string(forKey: "reader.highlightColor") ?? ReaderMarkupTool.standard.colorHex)
        }
        nonmutating set {
            defaults.set(try? JSONEncoder().encode(newValue), forKey: Self.toolKey)
        }
    }

    var autoHighlightsSettledSelection: Bool {
        get { defaults.bool(forKey: Self.autoHighlightKey) }
        nonmutating set { defaults.set(newValue, forKey: Self.autoHighlightKey) }
    }

    var capturesSelectedVocabulary: Bool {
        get { defaults.bool(forKey: Self.vocabularyKey) }
        nonmutating set { defaults.set(newValue, forKey: Self.vocabularyKey) }
    }
}
#endif
