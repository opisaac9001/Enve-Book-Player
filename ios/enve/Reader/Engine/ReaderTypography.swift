#if os(iOS)
import Foundation
import UIKit

nonisolated enum ReaderHyphenationMode: String, CaseIterable, Identifiable, Codable, Sendable {
    case book, off, languageAware
    var id: String { rawValue }

    var label: String {
        switch self {
        case .book: "Book"
        case .off: "Off"
        case .languageAware: "By language"
        }
    }
}

nonisolated enum ReaderChapterHeadingStyle: String, CaseIterable, Identifiable, Codable, Sendable {
    case book, centered, left, smallCaps, ornament
    var id: String { rawValue }

    var label: String {
        switch self {
        case .book: "Book"
        case .centered: "Centered"
        case .left: "Left"
        case .smallCaps: "Small caps"
        case .ornament: "Ornament"
        }
    }
}

nonisolated enum ReaderDropCapStyle: String, CaseIterable, Identifiable, Codable, Sendable {
    case off, dropped, raised
    var id: String { rawValue }

    var label: String {
        switch self {
        case .off: "Off"
        case .dropped: "Dropped"
        case .raised: "Raised"
        }
    }
}

nonisolated enum ReaderPaperTone: String, CaseIterable, Identifiable, Codable, Sendable {
    case plain, cream, aged
    var id: String { rawValue }

    var label: String {
        switch self {
        case .plain: "Theme"
        case .cream: "Cream"
        case .aged: "Aged"
        }
    }

    var hex: Int? {
        switch self {
        case .plain: nil
        case .cream: 0xF5EEDC
        case .aged: 0xE8DABB
        }
    }
}

nonisolated struct ReaderTypographySettings: Codable, Equatable, Sendable {
    static let widowRange = 1...4
    static let dialogueSpacingRange = 0.0...1.5
    static let fontStretchRange = 75.0...125.0
    static let hyphenFragmentRange = 2...4
    static let hyphenLinesRange = 0...4
    static let headingScaleRange = 0.8...1.6
    static let headingSpaceRange = 0.0...6.0
    static let dropCapLinesRange = 2...4
    static let grainRange = 0.0...1.0
    static let warmthRange = -1.0...1.0

    var opticalAlignment = false
    var widows: Int?
    var orphans: Int?
    var dialogueSpacing = 0.0
    var fontStretch = 100.0
    var hyphenation: ReaderHyphenationMode = .book
    var hyphenFragment = 2
    var hyphenLines = 2
    var headingStyle: ReaderChapterHeadingStyle = .book
    var headingScale = 1.0
    var headingSpace = 0.0
    var dropCap: ReaderDropCapStyle = .off
    var dropCapLines = 3
    var dropCapAccent = false
    var grain = 0.5
    var paperTone: ReaderPaperTone = .plain
    var textWarmth = 0.0
    var backgroundWarmth = 0.0

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        func double(_ key: CodingKeys, _ fallback: Double, _ range: ClosedRange<Double>) -> Double {
            min(max((try? c.decode(Double.self, forKey: key)) ?? fallback, range.lowerBound), range.upperBound)
        }
        func int(_ key: CodingKeys, _ fallback: Int, _ range: ClosedRange<Int>) -> Int {
            min(max((try? c.decode(Int.self, forKey: key)) ?? fallback, range.lowerBound), range.upperBound)
        }
        opticalAlignment = (try? c.decode(Bool.self, forKey: .opticalAlignment)) ?? false
        widows = (try? c.decode(Int.self, forKey: .widows)).map { min(max($0, Self.widowRange.lowerBound), Self.widowRange.upperBound) }
        orphans = (try? c.decode(Int.self, forKey: .orphans)).map { min(max($0, Self.widowRange.lowerBound), Self.widowRange.upperBound) }
        dialogueSpacing = double(.dialogueSpacing, 0, Self.dialogueSpacingRange)
        fontStretch = double(.fontStretch, 100, Self.fontStretchRange)
        hyphenation = (try? c.decode(ReaderHyphenationMode.self, forKey: .hyphenation)) ?? .book
        hyphenFragment = int(.hyphenFragment, 2, Self.hyphenFragmentRange)
        hyphenLines = int(.hyphenLines, 2, Self.hyphenLinesRange)
        headingStyle = (try? c.decode(ReaderChapterHeadingStyle.self, forKey: .headingStyle)) ?? .book
        headingScale = double(.headingScale, 1, Self.headingScaleRange)
        headingSpace = double(.headingSpace, 0, Self.headingSpaceRange)
        dropCap = (try? c.decode(ReaderDropCapStyle.self, forKey: .dropCap)) ?? .off
        dropCapLines = int(.dropCapLines, 3, Self.dropCapLinesRange)
        dropCapAccent = (try? c.decode(Bool.self, forKey: .dropCapAccent)) ?? false
        grain = double(.grain, 0.5, Self.grainRange)
        paperTone = (try? c.decode(ReaderPaperTone.self, forKey: .paperTone)) ?? .plain
        textWarmth = double(.textWarmth, 0, Self.warmthRange)
        backgroundWarmth = double(.backgroundWarmth, 0, Self.warmthRange)
    }

    func palette(text: Int, background: Int, allowsTinting: Bool) -> (text: Int, background: Int) {
        guard allowsTinting else { return (text, background) }
        var page = background
        if let tone = paperTone.hex, !ReaderTypographyColor.isDark(background) { page = tone }
        return (
            ReaderTypographyColor.warmed(text, by: textWarmth),
            ReaderTypographyColor.warmed(page, by: backgroundWarmth)
        )
    }
}

nonisolated enum ReaderTypographyColor {
    static func hex(_ color: UIColor) -> Int {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        color.getRed(&r, green: &g, blue: &b, alpha: &a)
        func channel(_ v: CGFloat) -> Int { Int((min(max(v, 0), 1) * 255).rounded()) }
        return channel(r) << 16 | channel(g) << 8 | channel(b)
    }

    static func isDark(_ hex: Int) -> Bool {
        let r = Double((hex >> 16) & 0xFF), g = Double((hex >> 8) & 0xFF), b = Double(hex & 0xFF)
        return (0.299 * r + 0.587 * g + 0.114 * b) / 255 < 0.5
    }

    static func luminance(_ hex: Int) -> Double {
        func linear(_ shift: Int) -> Double {
            let v = Double((hex >> shift) & 0xFF) / 255
            return v <= 0.03928 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
    }

    static func contrast(_ a: Int, _ b: Int) -> Double {
        let la = luminance(a), lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    static func mix(_ a: Int, _ b: Int, _ t: Double) -> Int {
        let t = min(max(t, 0), 1)
        func channel(_ shift: Int) -> Int {
            let x = Double((a >> shift) & 0xFF), y = Double((b >> shift) & 0xFF)
            return Int((x + (y - x) * t).rounded()) << shift
        }
        return channel(16) | channel(8) | channel(0)
    }

    // Light and dark colours blend toward different targets so warmth reads the same on any theme.
    static func warmed(_ hex: Int, by amount: Double) -> Int {
        guard amount != 0 else { return hex }
        let dark = isDark(hex)
        let target = amount > 0 ? (dark ? 0x4A2C10 : 0xFFD49A) : (dark ? 0x10223F : 0xD4E2FF)
        return mix(hex, target, abs(amount) * 0.35)
    }
}

nonisolated enum ReaderTypographyContrast {
    enum Suggestion: Equatable {
        case none, raise, soften
    }

    static let minimumRatio = 4.5
    static let glareRatio = 16.0

    static func suggestion(text: Int, background: Int, settings: ReaderTypographySettings) -> Suggestion {
        let ratio = ReaderTypographyColor.contrast(text, background)
        if ratio < minimumRatio { return .raise }
        if ReaderTypographyColor.isDark(background), ratio > glareRatio, settings.textWarmth < 0.3 { return .soften }
        return .none
    }

    static func raised(_ settings: ReaderTypographySettings, text: Int, background: Int, allowsTinting: Bool) -> ReaderTypographySettings {
        var next = settings
        for _ in 0..<8 {
            let colors = next.palette(text: text, background: background, allowsTinting: allowsTinting)
            guard ReaderTypographyColor.contrast(colors.text, colors.background) < minimumRatio else { break }
            if next.textWarmth == 0, next.backgroundWarmth == 0 {
                guard next.paperTone != .plain else { break }
                next.paperTone = .plain
                continue
            }
            next.textWarmth = abs(next.textWarmth) < 0.1 ? 0 : next.textWarmth / 2
            next.backgroundWarmth = abs(next.backgroundWarmth) < 0.1 ? 0 : next.backgroundWarmth / 2
        }
        return next
    }

    static func softened(_ settings: ReaderTypographySettings) -> ReaderTypographySettings {
        var next = settings
        next.textWarmth = max(next.textWarmth, 0.4)
        return next
    }

    static func grade(_ ratio: Double) -> String {
        ratio >= 7 ? "AAA" : ratio >= 4.5 ? "AA" : "Below AA"
    }
}

nonisolated enum ReaderTypographyCSS {
    static let dialogueParagraphClass = "enve-dialogue-para"

    // Languages WebKit ships hyphenation dictionaries for on iOS; others keep manual breaks only.
    static let hyphenationLanguages = [
        "en", "de", "fr", "es", "it", "pt", "nl", "da", "sv", "nb", "nn", "no", "fi",
        "ca", "pl", "cs", "sk", "hu", "ro", "hr", "ru", "uk", "el",
    ]

    static func supportsHyphenation(_ language: String?) -> Bool {
        guard let code = language?.split(whereSeparator: { $0 == "-" || $0 == "_" }).first?.lowercased() else { return false }
        return hyphenationLanguages.contains(code)
    }

    static func make(
        _ settings: ReaderTypographySettings,
        text: Int,
        background: Int,
        allowsTinting: Bool,
        accent: Int?
    ) -> String {
        var css = ""
        if settings.opticalAlignment {
            css += "body { font-kerning: normal; font-variant-ligatures: common-ligatures; text-rendering: optimizeLegibility; }"
            css += "p, li, blockquote, dd { hanging-punctuation: first allow-end last; }"
        }
        if let widows = settings.widows {
            css += "p, li, blockquote { widows: \(widows) !important; }"
        }
        if let orphans = settings.orphans {
            css += "p, li, blockquote { orphans: \(orphans) !important; }"
        }
        if settings.dialogueSpacing > 0 {
            let space = format(settings.dialogueSpacing)
            css += "p.\(dialogueParagraphClass) { margin-top: \(space)em !important; margin-bottom: \(space)em !important; }"
        }
        if settings.fontStretch != 100 {
            css += "body { font-stretch: \(Int(settings.fontStretch.rounded()))% !important; }"
        }
        css += hyphenationCSS(settings)
        css += headingCSS(settings)
        css += dropCapCSS(settings, accent: accent)
        let colors = settings.palette(text: text, background: background, allowsTinting: allowsTinting)
        if colors.text != text || colors.background != background {
            let fg = cssHex(colors.text), bg = cssHex(colors.background)
            css += ":root { --USER__textColor: \(fg) !important; --USER__backgroundColor: \(bg) !important; }"
            css += "html, body { color: \(fg) !important; background-color: \(bg) !important; }"
        }
        return css
    }

    private static func hyphenationCSS(_ settings: ReaderTypographySettings) -> String {
        let blocks = "body, p, li, blockquote, dd"
        switch settings.hyphenation {
        case .book:
            return ""
        case .off:
            return "\(blocks) { -webkit-hyphens: manual !important; hyphens: manual !important; }"
        case .languageAware:
            let selectors = hyphenationLanguages.map { ":is(p, li, blockquote, dd):lang(\($0))" }.joined(separator: ", ")
            let lines = settings.hyphenLines == 0 ? "no-limit" : "\(settings.hyphenLines)"
            return "\(blocks) { -webkit-hyphens: manual !important; hyphens: manual !important; }"
                + "\(selectors) { -webkit-hyphens: auto !important; hyphens: auto !important;"
                + " -webkit-hyphenate-limit-before: \(settings.hyphenFragment); -webkit-hyphenate-limit-after: \(settings.hyphenFragment);"
                + " -webkit-hyphenate-limit-lines: \(lines); }"
        }
    }

    private static func headingCSS(_ settings: ReaderTypographySettings) -> String {
        var rule = ""
        switch settings.headingStyle {
        case .book: break
        case .centered: rule += "text-align: center !important;"
        case .left: rule += "text-align: left !important;"
        case .smallCaps: rule += "text-align: center !important; font-variant: small-caps !important; letter-spacing: 0.08em !important; font-weight: normal !important;"
        case .ornament: rule += "text-align: center !important;"
        }
        if settings.headingSpace > 0 {
            rule += "margin-top: \(format(settings.headingSpace))em !important;"
        }
        var css = rule.isEmpty ? "" : "h1, h2 { \(rule) }"
        if settings.headingScale != 1 {
            css += "h1 { font-size: \(format(1.8 * settings.headingScale))em !important; }"
            css += "h2 { font-size: \(format(1.4 * settings.headingScale))em !important; }"
        }
        if settings.headingStyle == .ornament {
            css += "h1::after, h2::after { content: \"⁂\"; display: block; margin-top: 0.6em; font-size: 0.6em; letter-spacing: 0; opacity: 0.6; }"
        }
        return css
    }

    private static func dropCapCSS(_ settings: ReaderTypographySettings, accent: Int?) -> String {
        guard settings.dropCap != .off else { return "" }
        let size = settings.dropCapLines
        let value = settings.dropCap == .raised ? "\(size) 1" : "\(size)"
        let color = settings.dropCapAccent ? accent.map { " color: \(cssHex($0));" } ?? "" : ""
        return ":is(h1, h2, h3) ~ p:first-of-type::first-letter { -webkit-initial-letter: \(value); initial-letter: \(value); font-weight: 600; margin-right: 0.06em;\(color) }"
    }

    // Applied from ReaderReadingFocusScript.applyToDocument; CSS cannot select a paragraph by its first character.
    static let dialogueParagraphTagger = #"""
        (function(document, cfg) {
            if (!document.body) return;
            var CLS = 'enve-dialogue-para';
            var on = typeof cfg.studio === 'string' && cfg.studio.indexOf(CLS) >= 0;
            if (!on) {
                var tagged = document.body.querySelectorAll('p.' + CLS);
                for (var t = 0; t < tagged.length; t++) tagged[t].classList.remove(CLS);
                return;
            }
            var paras = document.body.getElementsByTagName('p');
            for (var i = 0; i < paras.length && i < 20000; i++) {
                var text = (paras[i].textContent || '').replace(/^\s+/, '');
                paras[i].classList.toggle(CLS, /^[“"«„「『‘—―]/.test(text));
            }
        })(document, cfg);
        """#

    static func cssHex(_ value: Int) -> String {
        String(format: "#%06X", value & 0xFFFFFF)
    }

    private static func format(_ value: Double) -> String {
        String(format: "%.2f", value)
    }
}
#endif
