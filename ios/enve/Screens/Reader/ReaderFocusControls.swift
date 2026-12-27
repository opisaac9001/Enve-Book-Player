#if os(iOS)
import SwiftUI

struct ReaderFocusControls: View {
    @ObservedObject var model: ClassicReaderModel

    @Environment(\.hearth) private var hearth

    var body: some View {
        rulerControls
        switch model.state {
        case .readyEPUB, .readyFoliate:
            dialogueControls
            imageControls
        default: EmptyView()
        }
    }

    private var ruler: ReaderRulerSettings { model.appearance.readingRuler }

    private var rulerControls: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Reading ruler")
            toggle(
                "Show reading ruler",
                isOn: Binding(
                    get: { ruler.isEnabled },
                    set: { model.appearance.readingRuler.isEnabled = $0 }
                )
            )
            .accessibilityIdentifier("reader-ruler-toggle")
            if ruler.isEnabled {
                HStack(spacing: 8) {
                    ForEach(ReaderRulerStyle.allCases) { style in
                        HearthChip(title: style.label, isSelected: ruler.style == style) {
                            PlatformHaptics.selection()
                            model.appearance.readingRuler.style = style
                        }
                    }
                }
                .accessibilityElement(children: .contain)
                .accessibilityLabel("Ruler style")
                VStack(alignment: .leading, spacing: 4) {
                    ReaderStepperRow(
                        title: "Position",
                        display: "\(Int((ruler.position * 100).rounded()))%",
                        decreaseLabel: "Move the ruler up",
                        increaseLabel: "Move the ruler down",
                        onDecrease: { adjustRuler(\.position, by: -0.05, in: ReaderRulerSettings.positionRange) },
                        onIncrease: { adjustRuler(\.position, by: 0.05, in: ReaderRulerSettings.positionRange) }
                    )
                    switch ruler.style {
                    case .band:
                        ReaderStepperRow(
                            title: "Lines",
                            display: "\(ruler.lines)",
                            decreaseLabel: "Fewer lines in the band",
                            increaseLabel: "More lines in the band",
                            onDecrease: { adjustLines(-1) },
                            onIncrease: { adjustLines(1) }
                        )
                    case .line:
                        ReaderStepperRow(
                            title: "Thickness",
                            display: "\(Int(ruler.thickness)) pt",
                            decreaseLabel: "Thinner line",
                            increaseLabel: "Thicker line",
                            onDecrease: { adjustRuler(\.thickness, by: -1, in: ReaderRulerSettings.thicknessRange) },
                            onIncrease: { adjustRuler(\.thickness, by: 1, in: ReaderRulerSettings.thicknessRange) }
                        )
                    }
                    ReaderStepperRow(
                        title: ruler.style == .band ? "Dimming" : "Opacity",
                        display: "\(Int((ruler.opacity * 100).rounded()))%",
                        decreaseLabel: ruler.style == .band ? "Less dimming" : "More transparent line",
                        increaseLabel: ruler.style == .band ? "More dimming" : "More opaque line",
                        onDecrease: { adjustRuler(\.opacity, by: -0.1, in: ReaderRulerSettings.opacityRange) },
                        onIncrease: { adjustRuler(\.opacity, by: 0.1, in: ReaderRulerSettings.opacityRange) }
                    )
                }
                tintPicker(
                    label: ruler.style == .band ? "Band tint" : "Line color",
                    selection: ruler.tint
                ) { model.appearance.readingRuler.tint = $0 }
                Text("The ruler stays in place while you read. Taps and selections pass through it.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private var dialogueControls: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Dialogue")
            toggle(
                "Tint dialogue",
                isOn: Binding(
                    get: { model.appearance.dialogueTint },
                    set: { model.appearance.dialogueTint = $0 }
                )
            )
            .accessibilityIdentifier("reader-dialogue-tint")
            if model.appearance.dialogueTint {
                tintPicker(label: "Dialogue color", selection: model.appearance.dialogueTintColor) {
                    model.appearance.dialogueTintColor = $0
                }
            }
            Text("Shades text inside quotation marks without changing the book or your highlights.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private var imageControls: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Images")
            Text("In Midnight")
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.text)
            HStack(spacing: 8) {
                ForEach(ReaderDarkImageFilter.allCases) { filter in
                    HearthChip(title: filter.label, isSelected: model.appearance.darkImageFilter == filter) {
                        PlatformHaptics.selection()
                        model.appearance.darkImageFilter = filter
                    }
                    .accessibilityIdentifier("reader-dark-images-\(filter.rawValue)")
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Images in Midnight")
            toggle(
                "Blend white backgrounds",
                isOn: Binding(
                    get: { model.appearance.blendImageBackgrounds },
                    set: { model.appearance.blendImageBackgrounds = $0 }
                )
            )
            Text("Lets the page color show through white image backgrounds. In Midnight this needs Invert.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private func tintPicker(
        label: String,
        selection: ReaderFocusTint,
        onSelect: @escaping (ReaderFocusTint) -> Void
    ) -> some View {
        HStack(spacing: 12) {
            Text(label)
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.text)
            Spacer()
            ForEach(ReaderFocusTint.allCases) { tint in
                Button {
                    PlatformHaptics.selection()
                    onSelect(tint)
                } label: {
                    Circle()
                        .fill(tint.color)
                        .frame(width: 24, height: 24)
                        .overlay {
                            Circle()
                                .strokeBorder(selection == tint ? hearth.ember : hearth.hairline, lineWidth: selection == tint ? 2 : 1)
                                .padding(selection == tint ? -4 : 0)
                        }
                        .frame(width: 32, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle())
                .accessibilityLabel(tint.label)
                .accessibilityAddTraits(selection == tint ? .isSelected : [])
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel(label)
    }

    private func toggle(_ title: String, isOn: Binding<Bool>) -> some View {
        Toggle(isOn: isOn) {
            Text(title)
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.text)
        }
        .tint(hearth.ember)
    }

    private func adjustRuler(
        _ keyPath: WritableKeyPath<ReaderRulerSettings, Double>,
        by delta: Double,
        in range: ClosedRange<Double>
    ) {
        let next = ((model.appearance.readingRuler[keyPath: keyPath] + delta) * 100).rounded() / 100
        model.appearance.readingRuler[keyPath: keyPath] = min(range.upperBound, max(range.lowerBound, next))
        PlatformHaptics.selection()
    }

    private func adjustLines(_ delta: Int) {
        let range = ReaderRulerSettings.lineRange
        model.appearance.readingRuler.lines = min(range.upperBound, max(range.lowerBound, ruler.lines + delta))
        PlatformHaptics.selection()
    }
}
#endif
