#if os(iOS)
import CoreText
import SwiftUI

struct ReaderTypographyControls: View {
    @ObservedObject var model: ClassicReaderModel

    @Environment(\.hearth) private var hearth
    private let fontLibrary = ReaderFontLibrary.shared

    private var settings: ReaderTypographySettings { model.appearance.studio.typography }

    var body: some View {
        VStack(alignment: .leading, spacing: 26) {
            weightSection
            DisclosureGroup("Typesetting and chapter headings") {
                VStack(alignment: .leading, spacing: 22) {
                    finishingSection
                    hyphenationSection
                    headingSection
                    dropCapSection
                }
                .padding(.top, 12)
            }
            DisclosureGroup("Paper, warmth and contrast") {
                paperSection.padding(.top, 12)
            }
        }
        .tint(hearth.ember)
    }

    private var weightSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Overline("Weight and width")
            ReaderStepperRow(
                title: "Weight",
                display: "\(model.appearance.studio.fontWeight)",
                decreaseLabel: "Lighter text",
                increaseLabel: "Heavier text",
                onDecrease: { adjustWeight(-10) },
                onIncrease: { adjustWeight(10) }
            )
            Slider(
                value: Binding(
                    get: { Double(model.appearance.studio.fontWeight) },
                    set: { model.appearance.studio.fontWeight = Int(($0 / 10).rounded()) * 10 }
                ),
                in: Double(ReaderStudioSettings.fontWeightRange.lowerBound)...Double(ReaderStudioSettings.fontWeightRange.upperBound),
                step: 10
            )
            .tint(hearth.ember)
            .accessibilityLabel("Text weight")
            .accessibilityValue("\(model.appearance.studio.fontWeight)")
            ReaderStepperRow(
                title: "Width",
                display: settings.fontStretch == 100 ? "Normal" : "\(Int(settings.fontStretch))%",
                decreaseLabel: "Narrower letterforms",
                increaseLabel: "Wider letterforms",
                onDecrease: { set(\.fontStretch, settings.fontStretch - 5, ReaderTypographySettings.fontStretchRange) },
                onIncrease: { set(\.fontStretch, settings.fontStretch + 5, ReaderTypographySettings.fontStretchRange) }
            )
            Text(variationNote)
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private func adjustWeight(_ delta: Int) {
        let range = ReaderStudioSettings.fontWeightRange
        model.appearance.studio.fontWeight = min(max(model.appearance.studio.fontWeight + delta, range.lowerBound), range.upperBound)
        PlatformHaptics.selection()
    }

    private var variationNote: String {
        let appearance = model.appearance
        guard appearance.usesCustomFont,
            let name = appearance.customFontFamilyName,
            let family = fontLibrary.installedFonts.first(where: { $0.familyName == name }),
            let descriptor = fontLibrary.previewFontDescriptor(for: family)
        else { return "Weights between the book’s faces snap to the nearest one. Variable fonts render every step." }
        let axes = ReaderTypographyVariation.axes(of: CTFontCreateWithFontDescriptor(descriptor, 17, nil))
        return axes.isEmpty
            ? "\(family.displayName) has fixed weights; in-between values snap to the nearest face."
            : "\(family.displayName) is variable: \(ReaderTypographyVariation.summary(axes))."
    }

    private var finishingSection: some View {
        VStack(alignment: .leading, spacing: 4) {
            Overline("Fine typography")
            Toggle(isOn: binding(\.opticalAlignment)) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Optical alignment")
                        .font(.hearthUI(15, weight: .medium))
                        .foregroundStyle(hearth.text)
                    Text("Hangs punctuation in the margin and refines kerning.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
            }
            .tint(hearth.ember)
            .frame(minHeight: 44)
            optionalLineRow("Widows", keyPath: \.widows, noun: "widow")
            optionalLineRow("Orphans", keyPath: \.orphans, noun: "orphan")
            ReaderStepperRow(
                title: "Dialogue spacing",
                display: settings.dialogueSpacing == 0 ? "Book" : String(format: "%.2f em", settings.dialogueSpacing),
                decreaseLabel: "Less space around dialogue",
                increaseLabel: "More space around dialogue",
                onDecrease: { set(\.dialogueSpacing, settings.dialogueSpacing - 0.25, ReaderTypographySettings.dialogueSpacingRange) },
                onIncrease: { set(\.dialogueSpacing, settings.dialogueSpacing + 0.25, ReaderTypographySettings.dialogueSpacingRange) }
            )
        }
    }

    private func optionalLineRow(_ title: String, keyPath: WritableKeyPath<ReaderTypographySettings, Int?>, noun: String) -> some View {
        let value = settings[keyPath: keyPath]
        let range = ReaderTypographySettings.widowRange
        return ReaderStepperRow(
            title: title,
            display: value.map { $0 == 1 ? "1 line" : "\($0) lines" } ?? "Book",
            decreaseLabel: "Allow shorter \(noun) lines",
            increaseLabel: "Keep more \(noun) lines together",
            onDecrease: {
                guard let value else { return }
                model.appearance.studio.typography[keyPath: keyPath] = value <= range.lowerBound ? nil : value - 1
                PlatformHaptics.selection()
            },
            onIncrease: {
                model.appearance.studio.typography[keyPath: keyPath] = min((value ?? 1) + 1, range.upperBound)
                PlatformHaptics.selection()
            }
        )
    }

    private var hyphenationSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Overline("Hyphenation")
            chips(ReaderHyphenationMode.allCases, label: "Hyphenation", selection: \.hyphenation, title: \.label)
            if settings.hyphenation == .languageAware {
                Text(languageNote)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                ReaderStepperRow(
                    title: "Minimum fragment",
                    display: "\(settings.hyphenFragment) letters",
                    decreaseLabel: "Allow shorter hyphen fragments",
                    increaseLabel: "Require longer hyphen fragments",
                    onDecrease: { setInt(\.hyphenFragment, settings.hyphenFragment - 1, ReaderTypographySettings.hyphenFragmentRange) },
                    onIncrease: { setInt(\.hyphenFragment, settings.hyphenFragment + 1, ReaderTypographySettings.hyphenFragmentRange) }
                )
                ReaderStepperRow(
                    title: "Hyphens in a row",
                    display: settings.hyphenLines == 0 ? "No limit" : "\(settings.hyphenLines)",
                    decreaseLabel: "Fewer consecutive hyphenated lines",
                    increaseLabel: "More consecutive hyphenated lines",
                    onDecrease: { setInt(\.hyphenLines, settings.hyphenLines == 1 ? 0 : settings.hyphenLines - 1, ReaderTypographySettings.hyphenLinesRange) },
                    onIncrease: { setInt(\.hyphenLines, settings.hyphenLines + 1, ReaderTypographySettings.hyphenLinesRange) }
                )
            }
        }
    }

    private var languageNote: String {
        let language = model.book.language?.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let language, !language.isEmpty else {
            return "Hyphenates paragraphs marked with a supported language; the rest keep whole words."
        }
        let name = Locale.current.localizedString(forIdentifier: language) ?? language
        return ReaderTypographyCSS.supportsHyphenation(language)
            ? "\(name) hyphenates with its own dictionary."
            : "\(name) has no hyphenation dictionary, so words stay whole."
    }

    private var headingSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Overline("Chapter headings")
            chips(ReaderChapterHeadingStyle.allCases, label: "Heading style", selection: \.headingStyle, title: \.label)
            ReaderStepperRow(
                title: "Heading size",
                display: settings.headingScale == 1 ? "Book" : "\(Int((settings.headingScale * 100).rounded()))%",
                decreaseLabel: "Smaller chapter headings",
                increaseLabel: "Larger chapter headings",
                onDecrease: { set(\.headingScale, settings.headingScale - 0.1, ReaderTypographySettings.headingScaleRange) },
                onIncrease: { set(\.headingScale, settings.headingScale + 0.1, ReaderTypographySettings.headingScaleRange) }
            )
            ReaderStepperRow(
                title: "Space above",
                display: settings.headingSpace == 0 ? "Book" : String(format: "%.1f em", settings.headingSpace),
                decreaseLabel: "Less space above chapter headings",
                increaseLabel: "More space above chapter headings",
                onDecrease: { set(\.headingSpace, settings.headingSpace - 0.5, ReaderTypographySettings.headingSpaceRange) },
                onIncrease: { set(\.headingSpace, settings.headingSpace + 0.5, ReaderTypographySettings.headingSpaceRange) }
            )
        }
    }

    private var dropCapSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Overline("Drop caps")
            chips(ReaderDropCapStyle.allCases, label: "Drop cap", selection: \.dropCap, title: \.label)
            if settings.dropCap != .off {
                ReaderStepperRow(
                    title: "Height",
                    display: "\(settings.dropCapLines) lines",
                    decreaseLabel: "Shorter drop cap",
                    increaseLabel: "Taller drop cap",
                    onDecrease: { setInt(\.dropCapLines, settings.dropCapLines - 1, ReaderTypographySettings.dropCapLinesRange) },
                    onIncrease: { setInt(\.dropCapLines, settings.dropCapLines + 1, ReaderTypographySettings.dropCapLinesRange) }
                )
                Toggle("Accent color", isOn: binding(\.dropCapAccent))
                    .font(.hearthUI(15, weight: .medium))
                    .tint(hearth.ember)
            }
        }
    }

    private var paperSection: some View {
        let allowsTinting = model.appearance.theme != .eink
        let base = (
            text: ReaderTypographyColor.hex(model.appearance.shellTextColor),
            background: ReaderTypographyColor.hex(model.appearance.shellBackgroundColor)
        )
        let colors = settings.palette(text: base.text, background: base.background, allowsTinting: allowsTinting)
        return VStack(alignment: .leading, spacing: 10) {
            Overline("Paper and warmth")
            chips(ReaderPaperTone.allCases, label: "Paper tone", selection: \.paperTone, title: \.label)
            if settings.paperTone != .plain, ReaderTypographyColor.isDark(base.background) {
                Text("Paper tones apply to light themes.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
            ReaderStepperRow(
                title: "Grain",
                display: model.appearance.studio.paperTexture ? "\(Int((settings.grain * 100).rounded()))%" : "Off",
                decreaseLabel: "Less paper grain",
                increaseLabel: "More paper grain",
                onDecrease: { adjustGrain(-0.1) },
                onIncrease: { adjustGrain(0.1) }
            )
            warmthRow("Text warmth", keyPath: \.textWarmth, subject: "text")
            warmthRow("Page warmth", keyPath: \.backgroundWarmth, subject: "page")
            if !allowsTinting {
                Text("E-ink keeps pure black and white.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
            contrastCard(colors: colors, base: base, allowsTinting: allowsTinting)
        }
    }

    private func adjustGrain(_ delta: Double) {
        var next = model.appearance
        if !next.studio.paperTexture {
            guard delta > 0 else { return }
            next.studio.paperTexture = true
            next.studio.typography.grain = 0.1
        } else {
            let grain = ReaderStudioSettings.clamp(settings.grain + delta, ReaderTypographySettings.grainRange)
            next.studio.paperTexture = grain > 0.001
            next.studio.typography.grain = max(grain, 0.1)
        }
        model.appearance = next
        PlatformHaptics.selection()
    }

    private func warmthRow(_ title: String, keyPath: WritableKeyPath<ReaderTypographySettings, Double>, subject: String) -> some View {
        let value = settings[keyPath: keyPath]
        let amount = Int((abs(value) * 100).rounded())
        return ReaderStepperRow(
            title: title,
            display: amount == 0 ? "Neutral" : value > 0 ? "Warm \(amount)" : "Cool \(amount)",
            decreaseLabel: "Cooler \(subject)",
            increaseLabel: "Warmer \(subject)",
            onDecrease: { set(keyPath, value - 0.1, ReaderTypographySettings.warmthRange) },
            onIncrease: { set(keyPath, value + 0.1, ReaderTypographySettings.warmthRange) }
        )
    }

    private func contrastCard(colors: (text: Int, background: Int), base: (text: Int, background: Int), allowsTinting: Bool) -> some View {
        let ratio = ReaderTypographyColor.contrast(colors.text, colors.background)
        let suggestion = ReaderTypographyContrast.suggestion(text: colors.text, background: colors.background, settings: settings)
        return VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 10) {
                Text("Aa")
                    .font(.hearthDisplay(20))
                    .foregroundStyle(SwiftUI.Color(hex: colors.text))
                    .frame(width: 44, height: 44)
                    .background(SwiftUI.Color(hex: colors.background), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(String(format: "Contrast %.1f:1", ratio))
                        .font(.hearthUI(15, weight: .medium).monospacedDigit())
                        .foregroundStyle(hearth.text)
                    Text(ReaderTypographyContrast.grade(ratio))
                        .font(.hearthCaption)
                        .foregroundStyle(ratio < ReaderTypographyContrast.minimumRatio ? hearth.statusError : hearth.textSecondary)
                }
            }
            .accessibilityElement(children: .combine)
            switch suggestion {
            case .none:
                EmptyView()
            case .raise:
                suggestionRow(
                    "Text may be hard to read. Ease the tints to restore contrast.",
                    action: "Raise contrast"
                ) {
                    model.appearance.studio.typography = ReaderTypographyContrast.raised(
                        settings, text: base.text, background: base.background, allowsTinting: allowsTinting
                    )
                }
            case .soften:
                suggestionRow(
                    "Bright text on a dark page can glow at night. Warmer text is gentler.",
                    action: "Soften text"
                ) {
                    model.appearance.studio.typography = ReaderTypographyContrast.softened(settings)
                }
            }
        }
        .padding(12)
        .background(hearth.bgSunken, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    private func suggestionRow(_ message: String, action: String, perform: @escaping () -> Void) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(message)
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            Button(action) {
                PlatformHaptics.selection()
                perform()
            }
            .font(.hearthUI(14, weight: .medium))
            .tint(hearth.ember)
            .frame(minHeight: 44)
        }
    }

    private func chips<Option: Identifiable & Equatable>(
        _ options: [Option],
        label: String,
        selection: WritableKeyPath<ReaderTypographySettings, Option>,
        title: KeyPath<Option, String>
    ) -> some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                ForEach(options) { option in
                    HearthChip(title: option[keyPath: title], isSelected: settings[keyPath: selection] == option) {
                        PlatformHaptics.selection()
                        model.appearance.studio.typography[keyPath: selection] = option
                    }
                }
            }
        }
        .scrollIndicators(.hidden)
        .accessibilityElement(children: .contain)
        .accessibilityLabel(label)
    }

    private func binding(_ keyPath: WritableKeyPath<ReaderTypographySettings, Bool>) -> Binding<Bool> {
        Binding(
            get: { settings[keyPath: keyPath] },
            set: { model.appearance.studio.typography[keyPath: keyPath] = $0 }
        )
    }

    private func set(_ keyPath: WritableKeyPath<ReaderTypographySettings, Double>, _ value: Double, _ range: ClosedRange<Double>) {
        let rounded = (value * 100).rounded() / 100
        model.appearance.studio.typography[keyPath: keyPath] = ReaderStudioSettings.clamp(rounded, range)
        PlatformHaptics.selection()
    }

    private func setInt(_ keyPath: WritableKeyPath<ReaderTypographySettings, Int>, _ value: Int, _ range: ClosedRange<Int>) {
        model.appearance.studio.typography[keyPath: keyPath] = min(max(value, range.lowerBound), range.upperBound)
        PlatformHaptics.selection()
    }
}
#endif
