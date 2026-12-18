#if os(iOS)
import SwiftUI

struct ReaderControlsPreferenceSection: View {
    @ObservedObject var model: ClassicReaderModel

    @Environment(\.hearth) private var hearth
    @Bindable private var store = ReaderControlsPreferenceStore.shared

    private struct Sample: Identifiable {
        let id: String
        let page: ReaderControlContrast.RGB
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Reader controls")
            HStack(spacing: 8) {
                ForEach(ReaderControlScheme.allCases) { scheme in
                    HearthChip(title: scheme.label, isSelected: store.scheme == scheme) {
                        PlatformHaptics.selection()
                        store.scheme = scheme
                    }
                    .accessibilityIdentifier("reader-controls-scheme-\(scheme.rawValue)")
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Reader control colors")
            Text("Chosen separately from the app’s theme.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)

            VStack(spacing: 0) {
                ForEach(Array(samples.enumerated()), id: \.element.id) { index, sample in
                    if index > 0 {
                        Rectangle().fill(hearth.hairline).frame(height: 1).padding(.leading, 14)
                    }
                    contrastRow(sample)
                }
            }
            .background {
                RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
                    .fill(hearth.bgElevated)
                    .overlay {
                        RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
                            .strokeBorder(hearth.hairline, lineWidth: 1)
                    }
            }
        }
    }

    private var samples: [Sample] {
        let paper = model.effectiveAppearance.shellBackgroundColor
        var red: CGFloat = 0, green: CGFloat = 0, blue: CGFloat = 0, alpha: CGFloat = 0
        paper.getRed(&red, green: &green, blue: &blue, alpha: &alpha)
        return [
            Sample(id: "This page", page: .init(red: Double(red), green: Double(green), blue: Double(blue))),
            Sample(id: "Dark comic", page: .init(hex: 0x141414)),
            Sample(id: "White PDF", page: .init(hex: 0xFFFFFF)),
            Sample(id: "Pale cover", page: .init(hex: 0xEFE9DC)),
        ]
    }

    private func contrastRow(_ sample: Sample) -> some View {
        let contrast = ReaderControlContrast(scheme: store.scheme, page: sample.page)
        let verdict = switch contrast.rating {
        case .readable: "Readable"
        case .largeTextOnly: "Large text only"
        case .low: "Low contrast"
        }
        return HStack(spacing: 12) {
            RoundedRectangle(cornerRadius: 6, style: .continuous)
                .fill(Color(red: sample.page.red, green: sample.page.green, blue: sample.page.blue))
                .frame(width: 38, height: 28)
                .overlay {
                    Image(systemName: "textformat.size")
                        .font(.hearthUI(11, weight: .semibold))
                        .foregroundStyle(contrast.resolvedIsDark ? Color.white : Color.black)
                        .padding(4)
                        .background(
                            (contrast.resolvedIsDark ? Color.black.opacity(0.6) : Color.white.opacity(0.82)),
                            in: RoundedRectangle(cornerRadius: 4, style: .continuous)
                        )
                }
                .overlay {
                    RoundedRectangle(cornerRadius: 6, style: .continuous)
                        .strokeBorder(hearth.hairline, lineWidth: 1)
                }
                .accessibilityHidden(true)
            Text(sample.id)
                .font(.hearthUI(14, weight: .medium))
                .foregroundStyle(hearth.text)
            Spacer()
            Text("\(verdict) · \(String(format: "%.1f:1", contrast.ratio))")
                .font(.hearthCaption.monospacedDigit())
                .foregroundStyle(contrast.rating == .readable ? hearth.textSecondary : hearth.ember)
        }
        .padding(.horizontal, 14)
        .frame(minHeight: 44)
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(sample.id), \(contrast.resolvedIsDark ? "dark" : "light") controls")
        .accessibilityValue("\(verdict), contrast \(String(format: "%.1f", contrast.ratio)) to 1")
    }
}
#endif
