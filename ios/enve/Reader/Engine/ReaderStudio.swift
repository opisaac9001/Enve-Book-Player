#if os(iOS)
import Foundation
import Observation
import SwiftUI
import UIKit

struct ReaderStudioTheme: Codable, Equatable, Identifiable, Hashable {
    var id = UUID()
    var name: String
    var text: Int
    var background: Int
    var accent: Int

    var isDark: Bool {
        let r = Double((background >> 16) & 0xFF), g = Double((background >> 8) & 0xFF), b = Double(background & 0xFF)
        return (0.299 * r + 0.587 * g + 0.114 * b) / 255 < 0.5
    }

    static func cssHex(_ value: Int) -> String {
        String(format: "#%06X", value & 0xFFFFFF)
    }

    static func hex(from color: SwiftUI.Color) -> Int {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        UIColor(color).getRed(&r, green: &g, blue: &b, alpha: &a)
        func channel(_ v: CGFloat) -> Int { Int((min(max(v, 0), 1) * 255).rounded()) }
        return channel(r) << 16 | channel(g) << 8 | channel(b)
    }
}

enum ReaderPageInfoStyle: String, CaseIterable, Identifiable, Codable {
    case off, chapter, percent, pageFraction, remainingPages
    var id: String { rawValue }

    var label: String {
        switch self {
        case .off: "Off"
        case .chapter: "Chapter"
        case .percent: "Percent"
        case .pageFraction: "Page"
        case .remainingPages: "Pages left"
        }
    }
}

struct ReaderPageInfoSettings: Codable, Equatable {
    static let sizeRange = 9.0...18.0

    var header: ReaderPageInfoStyle = .off
    var footer: ReaderPageInfoStyle = .off
    var color: Int?
    var size = 11.0

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        header = (try? c.decode(ReaderPageInfoStyle.self, forKey: .header)) ?? header
        footer = (try? c.decode(ReaderPageInfoStyle.self, forKey: .footer)) ?? footer
        color = try? c.decode(Int.self, forKey: .color)
        size = min(max((try? c.decode(Double.self, forKey: .size)) ?? size, Self.sizeRange.lowerBound), Self.sizeRange.upperBound)
    }

    static func text(
        for style: ReaderPageInfoStyle,
        progress: Double?,
        page: Int?,
        totalPages: Int,
        chapterTitle: String?
    ) -> String? {
        switch style {
        case .off:
            return nil
        case .chapter:
            return chapterTitle.flatMap { $0.isEmpty ? nil : $0 }
        case .percent:
            guard let progress else { return nil }
            return "\(Int((min(max(progress, 0), 1) * 100).rounded()))%"
        case .pageFraction:
            guard totalPages > 0, let page else { return nil }
            return "\(min(max(page, 1), totalPages)) / \(totalPages)"
        case .remainingPages:
            guard totalPages > 0, let page else { return nil }
            let left = max(0, totalPages - min(max(page, 1), totalPages))
            return left == 1 ? "1 page left" : "\(left) pages left"
        }
    }
}

nonisolated enum ReaderBackgroundSizing: String, CaseIterable, Identifiable, Codable, Sendable {
    case fill, fit, tile
    var id: String { rawValue }

    var label: String {
        switch self {
        case .fill: "Fill"
        case .fit: "Fit"
        case .tile: "Tile"
        }
    }
}

nonisolated struct ReaderStudioBackground: Codable, Equatable, Sendable {
    static let opacityRange = 0.05...0.6

    var fileName: String
    var sizing: ReaderBackgroundSizing = .fill
    var opacity = 0.2
}

enum ReaderDialogueEmphasis: String, CaseIterable, Identifiable, Codable {
    case none, underline, bold
    var id: String { rawValue }

    var label: String {
        switch self {
        case .none: "None"
        case .underline: "Underline"
        case .bold: "Bold"
        }
    }
}

struct ReaderFontOverrides: Codable, Equatable {
    var serif: String?
    var sans: String?
    var mono: String?

    var isEmpty: Bool { serif == nil && sans == nil && mono == nil }

    static let serifChoices = ["Georgia", "Iowan Old Style", "Palatino", "Charter", "Baskerville", "Times New Roman"]
    static let sansChoices = ["Helvetica Neue", "Avenir Next", "Gill Sans", "Verdana", "Trebuchet MS"]
    static let monoChoices = ["Menlo", "Courier New", "American Typewriter"]

    func sanitized() -> ReaderFontOverrides {
        ReaderFontOverrides(
            serif: serif.flatMap { Self.serifChoices.contains($0) ? $0 : nil },
            sans: sans.flatMap { Self.sansChoices.contains($0) ? $0 : nil },
            mono: mono.flatMap { Self.monoChoices.contains($0) ? $0 : nil }
        )
    }
}

struct ReaderStudioSettings: Codable, Equatable {
    static let fontWeightRange = 300...800
    static let highlightOpacityRange = 0.1...0.9
    static let maxWidthRange = 0.0...60.0
    static let gapRange = 0.0...80.0
    static let sideMarginRange = 0.0...4.0
    static let customCSSLimit = 4000

    var customTheme: ReaderStudioTheme?
    var lightCustomTheme: ReaderStudioTheme?
    var darkCustomTheme: ReaderStudioTheme?
    var fontWeight = 400
    var fontOverrides = ReaderFontOverrides()
    var highlightOpacity = 0.4
    var dialogueTextColor: Int?
    var dialogueEmphasis: ReaderDialogueEmphasis = .none
    var maxWidth = 0.0
    var columnGap = 0.0
    var leftMargin = 0.0
    var rightMargin = 0.0
    var customCSS = ""
    var background: ReaderStudioBackground?
    var paperTexture = false
    var pageInfo = ReaderPageInfoSettings()
    var typography = ReaderTypographySettings()

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        customTheme = try? c.decode(ReaderStudioTheme.self, forKey: .customTheme)
        lightCustomTheme = try? c.decode(ReaderStudioTheme.self, forKey: .lightCustomTheme)
        darkCustomTheme = try? c.decode(ReaderStudioTheme.self, forKey: .darkCustomTheme)
        fontWeight = min(max((try? c.decode(Int.self, forKey: .fontWeight)) ?? fontWeight, Self.fontWeightRange.lowerBound), Self.fontWeightRange.upperBound)
        fontOverrides = ((try? c.decode(ReaderFontOverrides.self, forKey: .fontOverrides)) ?? fontOverrides).sanitized()
        highlightOpacity = Self.clamp((try? c.decode(Double.self, forKey: .highlightOpacity)) ?? highlightOpacity, Self.highlightOpacityRange)
        dialogueTextColor = try? c.decode(Int.self, forKey: .dialogueTextColor)
        dialogueEmphasis = (try? c.decode(ReaderDialogueEmphasis.self, forKey: .dialogueEmphasis)) ?? dialogueEmphasis
        maxWidth = Self.clamp((try? c.decode(Double.self, forKey: .maxWidth)) ?? maxWidth, Self.maxWidthRange)
        columnGap = Self.clamp((try? c.decode(Double.self, forKey: .columnGap)) ?? columnGap, Self.gapRange)
        leftMargin = Self.clamp((try? c.decode(Double.self, forKey: .leftMargin)) ?? leftMargin, Self.sideMarginRange)
        rightMargin = Self.clamp((try? c.decode(Double.self, forKey: .rightMargin)) ?? rightMargin, Self.sideMarginRange)
        customCSS = ReaderStudioCSS.sanitize((try? c.decode(String.self, forKey: .customCSS)) ?? "") ?? ""
        paperTexture = (try? c.decode(Bool.self, forKey: .paperTexture)) ?? false
        if var photo = try? c.decode(ReaderStudioBackground.self, forKey: .background),
           photo.fileName.hasSuffix(".jpg"), !photo.fileName.contains("/") {
            photo.opacity = Self.clamp(photo.opacity, ReaderStudioBackground.opacityRange)
            background = photo
        }
        pageInfo = (try? c.decode(ReaderPageInfoSettings.self, forKey: .pageInfo)) ?? pageInfo
        typography = (try? c.decode(ReaderTypographySettings.self, forKey: .typography)) ?? typography
    }

    static func clamp(_ value: Double, _ range: ClosedRange<Double>) -> Double {
        min(max(value, range.lowerBound), range.upperBound)
    }
}

enum ReaderStudioCSS {
    private static let forbidden = [
        "url(", "@import", "@namespace", "@font-face", "expression(", "javascript:", "behavior:",
        "-moz-binding", "image-set(", "</", "<!--", "\\",
    ]

    static func sanitize(_ css: String) -> String? {
        let trimmed = css.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count <= ReaderStudioSettings.customCSSLimit else { return nil }
        let folded = trimmed.lowercased().filter { !$0.isWhitespace }
        guard !forbidden.contains(where: folded.contains),
            !trimmed.unicodeScalars.contains(where: { $0.value < 0x20 && $0 != "\n" && $0 != "\t" }),
            trimmed.filter({ $0 == "{" }).count == trimmed.filter({ $0 == "}" }).count
        else { return nil }
        return trimmed
    }

    static func make(for appearance: ClassicReaderAppearance) -> String {
        let studio = appearance.studio
        var css = ""
        if let theme = appearance.activeCustomTheme {
            css += "html, body { color: \(ReaderStudioTheme.cssHex(theme.text)) !important; background-color: \(ReaderStudioTheme.cssHex(theme.background)) !important; }"
            css += "a { color: \(ReaderStudioTheme.cssHex(theme.accent)) !important; }"
        }
        if studio.fontWeight != 400 {
            css += "body { font-weight: \(studio.fontWeight) !important; }"
        }
        if studio.maxWidth > 0 {
            css += "body { max-width: \(format(studio.maxWidth))em !important; margin-left: auto !important; margin-right: auto !important; }"
        }
        if studio.leftMargin > 0 || studio.rightMargin > 0 {
            css += "body { padding-left: \(format(studio.leftMargin))em !important; padding-right: \(format(studio.rightMargin))em !important; }"
        }
        if studio.columnGap > 0 {
            css += ":root { --RS__colGap: \(Int(studio.columnGap))px !important; column-gap: \(Int(studio.columnGap))px !important; }"
        }
        let overrides = studio.fontOverrides.sanitized()
        for (cls, family) in [("serif", overrides.serif), ("sans", overrides.sans), ("mono", overrides.mono)] {
            guard let family else { continue }
            css += ".enve-studio-\(cls) { font-family: \"\(family)\" !important; }"
        }
        // ::highlight() only accepts color, decoration and shadow, so bold is drawn as a text shadow.
        var dialogue = ""
        if let color = studio.dialogueTextColor {
            dialogue += "color: \(ReaderStudioTheme.cssHex(color));"
        }
        switch studio.dialogueEmphasis {
        case .none: break
        case .underline: dialogue += "text-decoration: underline;"
        case .bold: dialogue += "text-shadow: -0.35px 0 currentColor, 0.35px 0 currentColor;"
        }
        if !dialogue.isEmpty {
            css += "::highlight(enve-dialogue) { \(dialogue) }"
        }
        if studio.highlightOpacity != 0.4 {
            css += "::selection { background-color: rgba(245,146,26,\(format(studio.highlightOpacity))); }"
        }
        let typography = studio.typography
        css += ReaderTypographyCSS.make(
            typography,
            text: ReaderTypographyColor.hex(appearance.shellTextColor),
            background: ReaderTypographyColor.hex(appearance.shellBackgroundColor),
            allowsTinting: appearance.theme != .eink,
            accent: typography.dropCap != .off && typography.dropCapAccent ? ReaderStudioTheme.hex(from: appearance.accentColor) : nil
        )
        if let custom = sanitize(studio.customCSS), !custom.isEmpty {
            css += custom
        }
        return css
    }

    private static func format(_ value: Double) -> String {
        String(format: "%.2f", value)
    }
}

struct ReaderStudioProfile: Codable, Equatable, Identifiable {
    var id = UUID()
    var name: String
    var appearance: ClassicReaderAppearance
}

@MainActor @Observable
final class ReaderStudioLibrary {

    private static let themesKey = "enve.readerStudio.themes"
    private static let profilesKey = "enve.readerStudio.profiles"

    private let defaults: UserDefaults
    private(set) var themes: [ReaderStudioTheme]
    private(set) var profiles: [ReaderStudioProfile]

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        themes = defaults.data(forKey: Self.themesKey)
            .flatMap { try? JSONDecoder().decode([ReaderStudioTheme].self, from: $0) } ?? []
        profiles = defaults.data(forKey: Self.profilesKey)
            .flatMap { try? JSONDecoder().decode([ReaderStudioProfile].self, from: $0) } ?? []
    }

    func upsert(_ theme: ReaderStudioTheme) {
        if let index = themes.firstIndex(where: { $0.id == theme.id }) {
            themes[index] = theme
        } else {
            themes.append(theme)
        }
        save(themes, key: Self.themesKey)
    }

    func deleteTheme(_ id: UUID) {
        themes.removeAll { $0.id == id }
        save(themes, key: Self.themesKey)
    }

    func saveProfile(named name: String, appearance: ClassicReaderAppearance) {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        if let index = profiles.firstIndex(where: { $0.name == trimmed }) {
            profiles[index].appearance = appearance
        } else {
            profiles.append(ReaderStudioProfile(name: trimmed, appearance: appearance))
        }
        save(profiles, key: Self.profilesKey)
    }

    func deleteProfile(_ id: UUID) {
        profiles.removeAll { $0.id == id }
        save(profiles, key: Self.profilesKey)
    }

    // Session-only flags are kept so restoring a profile never replays onboarding or a reminder intro.
    static func restoring(_ profile: ReaderStudioProfile, over current: ClassicReaderAppearance) -> ClassicReaderAppearance {
        var next = profile.appearance
        next.restReminderIntroShown = current.restReminderIntroShown
        next.readAloudSyncOffset = current.readAloudSyncOffset
        return next
    }

    // Fonts live in the font library and themes/profiles in this store, so a reset only
    // clears the appearance itself; the active custom font choice is retained.
    static func reset(_ current: ClassicReaderAppearance) -> ClassicReaderAppearance {
        var next = ClassicReaderAppearance()
        next.usesCustomFont = current.usesCustomFont
        next.customFontFamilyName = current.customFontFamilyName
        next.restReminderIntroShown = current.restReminderIntroShown
        next.readAloudSyncOffset = current.readAloudSyncOffset
        return next
    }

    private func save<T: Encodable>(_ value: T, key: String) {
        guard let data = try? JSONEncoder().encode(value) else { return }
        defaults.set(data, forKey: key)
    }
}

nonisolated enum ReaderStudioBackgroundStore {
    static let maxPixelDimension: CGFloat = 1600

    static var directory: URL {
        URL.applicationSupportDirectory.appending(path: "ReaderStudio", directoryHint: .isDirectory)
    }

    static func url(for background: ReaderStudioBackground) -> URL {
        directory.appendingPathComponent((background.fileName as NSString).lastPathComponent)
    }

    static func save(imageData: Data, replacing previous: ReaderStudioBackground?) throws -> ReaderStudioBackground? {
        guard let image = UIImage(data: imageData), let data = compressed(image) else { return nil }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let fileName = UUID().uuidString + ".jpg"
        try data.write(to: directory.appending(path: fileName), options: [.atomic, .completeFileProtection])
        var next = ReaderStudioBackground(fileName: fileName)
        if let previous {
            next.sizing = previous.sizing
            next.opacity = previous.opacity
        }
        return next
    }

    static func remove(_ background: ReaderStudioBackground) {
        try? FileManager.default.removeItem(at: url(for: background))
    }

    static func compressed(_ image: UIImage) -> Data? {
        let longest = max(image.size.width, image.size.height)
        let scale = longest > maxPixelDimension ? maxPixelDimension / longest : 1
        let size = CGSize(width: (image.size.width * scale).rounded(), height: (image.size.height * scale).rounded())
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let resized = UIGraphicsImageRenderer(size: size, format: format).image { _ in
            image.draw(in: CGRect(origin: .zero, size: size))
        }
        return resized.jpegData(compressionQuality: 0.72)
    }
}
#endif
