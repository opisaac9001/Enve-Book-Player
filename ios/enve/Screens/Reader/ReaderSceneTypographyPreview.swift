#if os(iOS)
import CoreText
import Foundation
import ReadiumShared
import SwiftUI
import UIKit

nonisolated enum ReaderSceneGlyphCoverage {
    /// Characters the font cannot draw itself; the reader would substitute another face for them.
    static func missingCharacters(in text: String, font: CTFont) -> [Character] {
        var seen = Set<Character>()
        var missing: [Character] = []
        for character in text where !character.isWhitespace && seen.insert(character).inserted {
            guard !character.unicodeScalars.contains(where: { $0.properties.isEmojiPresentation }) else { continue }
            let units = Array(String(character).utf16)
            var glyphs = [CGGlyph](repeating: 0, count: units.count)
            if !CTFontGetGlyphsForCharacters(font, units, &glyphs, units.count) {
                missing.append(character)
            }
        }
        return missing
    }
}

struct ReaderSceneTypographyPreview: View {
    @ObservedObject var model: ClassicReaderModel

    @Environment(\.hearth) private var hearth
    private let fontLibrary = ReaderFontLibrary.shared

    private static let fallbackParagraph = "The lamp threw a small circle on the desk, and the rest of the room went quiet around it."

    private struct Candidate: Identifiable {
        let id: String
        let label: String
        let font: CTFont?
        let isSelected: Bool
        let select: () -> Void
    }

    var body: some View {
        let size = pointSize
        let text = paragraph
        VStack(alignment: .leading, spacing: 12) {
            Overline("Typeface")
            Text(contextLine)
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
            VStack(spacing: 0) {
                ForEach(Array(candidates(size: size).enumerated()), id: \.element.id) { index, candidate in
                    if index > 0 {
                        Rectangle().fill(hearth.hairline).frame(height: 1).padding(.leading, 16)
                    }
                    row(candidate, text: text, size: size)
                }
            }
            .background {
                RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                    .fill(hearth.bgElevated)
                    .overlay {
                        RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                            .strokeBorder(hearth.hairline, lineWidth: 1)
                    }
            }
        }
    }

    private func row(_ candidate: Candidate, text: String, size: CGFloat) -> some View {
        let missing = candidate.font.map { ReaderSceneGlyphCoverage.missingCharacters(in: text, font: $0) } ?? []
        return Button {
            PlatformHaptics.selection()
            candidate.select()
        } label: {
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Text(candidate.label)
                        .font(.hearthUI(13, weight: .semibold))
                        .foregroundStyle(hearth.textSecondary)
                    Spacer()
                    if candidate.isSelected {
                        Image(systemName: "checkmark")
                            .font(.hearthUI(13, weight: .semibold))
                            .foregroundStyle(hearth.ember)
                    }
                }
                Text(attributed(text))
                    .font(candidate.font.map { Font($0) } ?? approximateFont(for: candidate.id, size: size))
                    .foregroundStyle(hearth.text)
                    .lineLimit(4)
                    .multilineTextAlignment(.leading)
                    .environment(\.layoutDirection, isRightToLeft ? .rightToLeft : .leftToRight)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if !missing.isEmpty {
                    Label(missingNote(missing), systemImage: "exclamationmark.triangle")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.ember)
                } else if candidate.font == nil {
                    Text("Approximate preview; the reader uses its bundled face.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textTertiary)
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(candidate.label)
        .accessibilityValue(missing.isEmpty ? "" : missingNote(missing))
        .accessibilityAddTraits(candidate.isSelected ? [.isButton, .isSelected] : .isButton)
    }

    private func candidates(size: CGFloat) -> [Candidate] {
        let appearance = model.appearance
        let builtins = ReaderFontFamilyOption.allCases.map { option in
            Candidate(
                id: "builtin.\(option.rawValue)",
                label: option.label,
                font: Self.nativeFont(for: option, size: size),
                isSelected: !appearance.usesCustomFont && appearance.fontFamily == option
            ) {
                model.appearance.usesCustomFont = false
                model.appearance.customFontFamilyName = nil
                model.appearance.fontFamily = option
            }
        }
        let custom = fontLibrary.installedFonts
            .filter { fontLibrary.hasUsableFontFamily(named: $0.familyName) }
            .map { family in
                Candidate(
                    id: "custom.\(family.familyName)",
                    label: family.displayName,
                    font: fontLibrary.previewFontDescriptor(for: family).map { CTFontCreateWithFontDescriptor($0, size, nil) },
                    isSelected: appearance.usesCustomFont && appearance.customFontFamilyName == family.familyName
                ) {
                    model.appearance.usesCustomFont = true
                    model.appearance.customFontFamilyName = family.familyName
                }
            }
        return builtins + custom
    }

    // WebKit resolves the generic serif and sans-serif families to these faces; the other two ship as web fonts.
    static func nativeFont(for option: ReaderFontFamilyOption, size: CGFloat) -> CTFont? {
        switch option {
        case .serif: CTFontCreateWithName("Times New Roman" as CFString, size, nil)
        case .sansSerif: UIFont.systemFont(ofSize: size) as CTFont
        case .openDyslexic, .duospace: nil
        }
    }

    private func approximateFont(for id: String, size: CGFloat) -> Font {
        id == "builtin.\(ReaderFontFamilyOption.duospace.rawValue)"
            ? .system(size: size, design: .monospaced)
            : .system(size: size, design: .rounded)
    }

    private var pointSize: CGFloat {
        CGFloat(min(max(17 * model.appearance.fontSize, 11), 44))
    }

    private var language: String? {
        guard let language = model.book.language?.trimmingCharacters(in: .whitespacesAndNewlines), !language.isEmpty else {
            return nil
        }
        return language
    }

    private var isRightToLeft: Bool {
        language.map { Locale.Language(identifier: $0).characterDirection == .rightToLeft } ?? false
    }

    private var paragraph: String {
        Self.excerpt(from: model.lastKnownLocator)
    }

    static func excerpt(from locator: Locator?) -> String {
        let text = locator.map { [$0.text.highlight, $0.text.after].compactMap { $0 }.joined() } ?? ""
        let candidate = text
            .split(whereSeparator: \.isNewline)
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .first { $0.count >= 24 }
        return candidate.map { String($0.prefix(240)) } ?? fallbackParagraph
    }

    private var contextLine: String {
        let languageName = language.flatMap { Locale.current.localizedString(forIdentifier: $0) }
        let size = "\(Int((model.appearance.fontSize * 100).rounded()))% (\(Int(pointSize.rounded())) pt)"
        return [model.lastKnownLocator == nil ? "Sample text" : "Your current page", languageName ?? "Language not set", size]
            .joined(separator: " · ")
    }

    private func attributed(_ text: String) -> AttributedString {
        var attributed = AttributedString(text)
        if let language { attributed.languageIdentifier = language }
        return attributed
    }

    private func missingNote(_ missing: [Character]) -> String {
        let shown = missing.prefix(6).map(String.init).joined(separator: " ")
        let extra = missing.count > 6 ? " and \(missing.count - 6) more" : ""
        return "Missing \(shown)\(extra); another font fills in."
    }
}
#endif
