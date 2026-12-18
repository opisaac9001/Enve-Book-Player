import Foundation

enum ReaderInkMeaning: String, CaseIterable, Identifiable, Sendable {
    case keyPassage
    case character
    case research
    case question

    var id: Self { self }

    var hex: String {
        switch self {
        case .keyPassage: "#FFF59D"
        case .character: "#A5D6A7"
        case .research: "#90CAF9"
        case .question: "#F8BBD0"
        }
    }

    var title: String {
        switch self {
        case .keyPassage: "Key passage"
        case .character: "Character"
        case .research: "Research"
        case .question: "Question"
        }
    }

    var colorName: String {
        switch self {
        case .keyPassage: "Yellow"
        case .character: "Green"
        case .research: "Blue"
        case .question: "Pink"
        }
    }

    var shapeSymbol: String {
        switch self {
        case .keyPassage: "circle.fill"
        case .character: "square.fill"
        case .research: "diamond.fill"
        case .question: "triangle.fill"
        }
    }

    // Colors outside the palette stay plain: older and imported notes keep their hex without gaining a meaning.
    init?(hex: String) {
        guard let match = Self.allCases.first(where: { $0.hex.caseInsensitiveCompare(hex) == .orderedSame }) else { return nil }
        self = match
    }

    static func label(forHex hex: String) -> String {
        ReaderInkMeaning(hex: hex).map { "\($0.title), \($0.colorName.lowercased())" } ?? "Custom color"
    }

    static func shapeSymbol(forHex hex: String) -> String {
        ReaderInkMeaning(hex: hex)?.shapeSymbol ?? "circle.fill"
    }
}
