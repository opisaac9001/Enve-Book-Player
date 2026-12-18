#if os(iOS)
import CoreText
import SwiftUI

struct ReaderTypographyComparison: View {
    @ObservedObject var model: ClassicReaderModel

    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .body) private var textSize: CGFloat = 16
    private let fontLibrary = ReaderFontLibrary.shared
    @State private var leftID: String?
    @State private var rightID: String?

    private struct Option: Identifiable {
        let id: String
        let label: String
        let descriptor: CTFontDescriptor?
        let apply: () -> Void
    }

    var body: some View {
        let options = self.options
        let left = option(leftID, in: options) ?? options.first(where: isCurrent) ?? options.first
        let right = option(rightID, in: options) ?? options.first { $0.id != left?.id }
        VStack(alignment: .leading, spacing: 12) {
            Overline("Compare fonts")
            Text("Your current page set in two faces.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
            if let left, let right {
                let layout = dynamicTypeSize.isAccessibilitySize
                    ? AnyLayout(VStackLayout(spacing: 10))
                    : AnyLayout(HStackLayout(alignment: .top, spacing: 10))
                layout {
                    pane(left, options: options) { leftID = $0 }
                    pane(right, options: options) { rightID = $0 }
                }
            }
        }
    }

    private func pane(_ option: Option, options: [Option], select: @escaping (String) -> Void) -> some View {
        let font = option.descriptor.map {
            ReaderTypographyVariation.font($0, size: textSize, weight: model.appearance.studio.fontWeight)
        }
        return VStack(alignment: .leading, spacing: 8) {
            Menu {
                ForEach(options) { candidate in
                    Button(candidate.label) { select(candidate.id) }
                }
            } label: {
                HStack(spacing: 4) {
                    Text(option.label).lineLimit(1)
                    Image(systemName: "chevron.up.chevron.down").imageScale(.small)
                }
                .font(.hearthUI(13, weight: .semibold))
                .foregroundStyle(hearth.ember)
                .frame(minHeight: 44)
            }
            .accessibilityLabel("Font: \(option.label)")
            .accessibilityHint("Choose a font to compare")
            Text(ReaderSceneTypographyPreview.excerpt(from: model.lastKnownLocator))
                .font(font.map { Font($0) } ?? .system(size: textSize))
                .lineSpacing(max(0, (model.appearance.lineHeight - 1) * textSize))
                .foregroundStyle(hearth.text)
                .lineLimit(8)
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityHidden(true)
            Button("Use \(option.label)") {
                PlatformHaptics.selection()
                option.apply()
            }
            .font(.hearthUI(13, weight: .medium))
            .tint(hearth.ember)
            .frame(minHeight: 44)
            .disabled(isCurrent(option))
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .topLeading)
        .background(hearth.bgSunken, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .accessibilityElement(children: .contain)
    }

    private func option(_ id: String?, in options: [Option]) -> Option? {
        id.flatMap { id in options.first { $0.id == id } }
    }

    private func isCurrent(_ option: Option) -> Bool {
        let appearance = model.appearance
        return appearance.usesCustomFont
            ? option.id == "custom.\(appearance.customFontFamilyName ?? "")"
            : option.id == "builtin.\(appearance.fontFamily.rawValue)"
    }

    private var options: [Option] {
        let builtins = ReaderFontFamilyOption.allCases.map { family in
            Option(
                id: "builtin.\(family.rawValue)",
                label: family.label,
                descriptor: ReaderSceneTypographyPreview.nativeFont(for: family, size: textSize).map(CTFontCopyFontDescriptor)
            ) {
                model.appearance.usesCustomFont = false
                model.appearance.customFontFamilyName = nil
                model.appearance.fontFamily = family
            }
        }
        let custom = fontLibrary.installedFonts
            .filter { fontLibrary.hasUsableFontFamily(named: $0.familyName) }
            .map { family in
                Option(
                    id: "custom.\(family.familyName)",
                    label: family.displayName,
                    descriptor: fontLibrary.previewFontDescriptor(for: family)
                ) {
                    model.appearance.usesCustomFont = true
                    model.appearance.customFontFamilyName = family.familyName
                }
            }
        return builtins + custom
    }
}
#endif
