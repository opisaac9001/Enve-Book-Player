#if os(iOS)
import Foundation

enum ReaderEnvironment: String, CaseIterable, Identifiable, Codable {
    case bedtime, daylight, oled, focus, study, oneHanded, comfort, eink

    enum ToolbarPreset: Equatable {
        case oneHanded, focus, study
    }

    var id: String { rawValue }

    nonisolated var label: String {
        switch self {
        case .bedtime: "Bedtime"
        case .daylight: "Daylight"
        case .oled: "OLED"
        case .focus: "Focus"
        case .study: "Study"
        case .oneHanded: "One-Handed"
        case .comfort: "Comfort"
        case .eink: "E-Ink"
        }
    }

    var summary: String {
        switch self {
        case .bedtime: "Black page, dimmed screen and softened images."
        case .daylight: "Bright paper and slightly larger text for strong light."
        case .oled: "True black page with images blended into it."
        case .focus: "Reading ruler on and the toolbar pared back."
        case .study: "Open spacing and ragged-right text for annotating."
        case .oneHanded: "Edge taps and volume buttons turn pages; controls within reach."
        case .comfort: "Larger, airier text without justification."
        case .eink: "E-Ink palette with quiet page turns."
        }
    }

    var systemImage: String {
        switch self {
        case .bedtime: "moon.zzz"
        case .daylight: "sun.max"
        case .oled: "circle.lefthalf.filled"
        case .focus: "scope"
        case .study: "pencil.and.list.clipboard"
        case .oneHanded: "hand.point.up.left"
        case .comfort: "textformat.size"
        case .eink: "doc.plaintext"
        }
    }

    var toolbarPreset: ToolbarPreset? {
        switch self {
        case .oneHanded: .oneHanded
        case .focus: .focus
        case .study: .study
        default: nil
        }
    }

    func apply(to base: ClassicReaderAppearance) -> ClassicReaderAppearance {
        var look = base
        switch self {
        case .bedtime:
            look.themeMode = .fixed
            look.theme = .midnight
            look.brightness = min(base.brightness, 0.65)
            look.darkImageFilter = .dim
            look.pageTurnAnimation = .standard
        case .daylight:
            look.themeMode = .fixed
            look.theme = .paper
            look.brightness = 1
            look.fontSize = max(base.fontSize, 1.1)
            look.darkImageFilter = .none
        case .oled:
            look.themeMode = .fixed
            look.theme = .midnight
            look.darkImageFilter = .dim
            look.blendImageBackgrounds = true
        case .focus:
            look.readingRuler.isEnabled = true
            look.readingRuler.style = .band
            look.dialogueTint = false
        case .study:
            look.lineHeight = max(base.lineHeight, 1.6)
            look.paragraphSpacing = max(base.paragraphSpacing, 0.5)
            look.justifiedText = false
            look.hyphenation = false
        case .oneHanded:
            look.tapEdgesTurnPages = true
            look.volumeButtonsTurnPages = true
            look.scrollEnabled = false
            look.comicOneHandedZoom = true
        case .comfort:
            look.fontSize = max(base.fontSize, 1.15)
            look.lineHeight = max(base.lineHeight, 1.6)
            look.letterSpacing = max(base.letterSpacing, 0.02)
            look.wordSpacing = max(base.wordSpacing, 0.05)
            look.justifiedText = false
        case .eink:
            look.themeMode = .fixed
            look.theme = .eink
            look.brightness = 1
            look.darkImageFilter = .none
            look.pageTurnAnimation = .standard
        }
        return look
    }

    /// Every field `apply(to:)` may write; restoring touches only these.
    var fields: [ReaderEnvironmentField] {
        switch self {
        case .bedtime:
            [.init(\.themeMode), .init(\.theme), .init(\.brightness), .init(\.darkImageFilter), .init(\.pageTurnAnimation)]
        case .daylight:
            [.init(\.themeMode), .init(\.theme), .init(\.brightness), .init(\.fontSize), .init(\.darkImageFilter)]
        case .oled:
            [.init(\.themeMode), .init(\.theme), .init(\.darkImageFilter), .init(\.blendImageBackgrounds)]
        case .focus:
            [.init(\.readingRuler.isEnabled), .init(\.readingRuler.style), .init(\.dialogueTint)]
        case .study:
            [.init(\.lineHeight), .init(\.paragraphSpacing), .init(\.justifiedText), .init(\.hyphenation)]
        case .oneHanded:
            [.init(\.tapEdgesTurnPages), .init(\.volumeButtonsTurnPages), .init(\.scrollEnabled), .init(\.comicOneHandedZoom)]
        case .comfort:
            [.init(\.fontSize), .init(\.lineHeight), .init(\.letterSpacing), .init(\.wordSpacing), .init(\.justifiedText)]
        case .eink:
            [.init(\.themeMode), .init(\.theme), .init(\.brightness), .init(\.darkImageFilter), .init(\.pageTurnAnimation)]
        }
    }
}

struct ReaderEnvironmentField {
    let restore: (_ result: inout ClassicReaderAppearance, _ baseline: ClassicReaderAppearance, _ applied: ClassicReaderAppearance) -> Void

    /// A value the reader changed after the environment applied it is a manual choice and survives restoration.
    init<Value: Equatable>(_ keyPath: WritableKeyPath<ClassicReaderAppearance, Value>) {
        restore = { result, baseline, applied in
            if result[keyPath: keyPath] == applied[keyPath: keyPath] {
                result[keyPath: keyPath] = baseline[keyPath: keyPath]
            }
        }
    }
}
#endif
