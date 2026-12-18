#if os(iOS)
import SwiftUI

struct ReaderCurlControls: View {
    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var demoRun = 0
    private let store = ReaderCurlPreferenceStore.shared

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Overline("Curl")
            if #available(iOS 18, *) {
                demo.onScrollVisibilityChange { visible in
                    if visible { demonstrateIfNeeded() }
                }
            } else {
                demo.onAppear(perform: demonstrateIfNeeded)
            }
            DisclosureGroup("Tune curl and haptics") {
                adjustments.padding(.top, 12)
            }
            .font(.hearthUI(15, weight: .medium))
            .tint(hearth.ember)
        }
    }

    private func demonstrateIfNeeded() {
        guard !reduceMotion, !store.hasSeenDemo else { return }
        store.hasSeenDemo = true
        demoRun += 1
    }

    private var adjustments: some View {
        VStack(alignment: .leading, spacing: 14) {
            slider("Speed", \.speed, in: ReaderCurlTuning.speedRange, step: 0.1, identifier: "speed") {
                String(format: "%.1f×", $0)
            }
            slider("Paper stiffness", \.stiffness, in: ReaderCurlTuning.unitRange, step: 0.05, identifier: "stiffness") {
                $0 < 0.34 ? "Soft" : $0 > 0.66 ? "Stiff" : "Medium"
            }
            slider("Drag sensitivity", \.dragSensitivity, in: ReaderCurlTuning.sensitivityRange, step: 0.05, identifier: "sensitivity") {
                "\(Int(($0 * 100).rounded()))%"
            }
            slider("Corner lift", \.cornerLift, in: ReaderCurlTuning.unitRange, step: 0.05, identifier: "lift") {
                "\(Int(($0 * 100).rounded()))%"
            }
            toggle("Haptics", \.haptics, identifier: "haptics")
            toggle("Paper texture on the reverse", \.reverseTexture, identifier: "texture")
            toggle("Finger shadow", \.fingerShadow, identifier: "finger")
            if store.tuning != .standard {
                Button("Restore curl defaults") {
                    PlatformHaptics.selection()
                    store.resetTuning()
                }
                .font(.hearthUI(14, weight: .semibold))
                .tint(hearth.ember)
                .frame(minHeight: 44)
                .accessibilityIdentifier("reader-curl-reset")
            }
        }
    }

    @ViewBuilder
    private var demo: some View {
        if reduceMotion {
            Text("Reduce Motion replaces the curl with a fade. Drag a page corner across to turn.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        } else {
            ReaderCurlDemoView(
                run: demoRun,
                paper: UIColor(hearth.bgElevated),
                ink: UIColor(hearth.text),
                tuning: store.tuning
            )
            .frame(height: 132)
            .clipShape(RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
                    .strokeBorder(hearth.hairline, lineWidth: 1)
            }
            HStack(alignment: .firstTextBaseline) {
                Text("Drag a corner across the page. Let go early to keep your place.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 12)
                Button("Replay") {
                    PlatformHaptics.selection()
                    demoRun += 1
                }
                .font(.hearthUI(13, weight: .semibold))
                .tint(hearth.ember)
                .frame(minHeight: 44)
                .accessibilityLabel("Replay curl demonstration")
                .accessibilityIdentifier("reader-curl-demo-replay")
            }
        }
    }

    private func slider(
        _ title: String,
        _ keyPath: WritableKeyPath<ReaderCurlTuning, Double>,
        in range: ClosedRange<Double>,
        step: Double,
        identifier: String,
        format: @escaping (Double) -> String
    ) -> some View {
        let value = Binding<Double>(
            get: { store.tuning[keyPath: keyPath] },
            set: { store.tuning[keyPath: keyPath] = $0 }
        )
        return VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline) {
                Text(title)
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.text)
                Spacer(minLength: 8)
                Text(format(value.wrappedValue))
                    .font(.hearthUI(14, weight: .medium).monospacedDigit())
                    .foregroundStyle(hearth.textSecondary)
            }
            .accessibilityHidden(true)
            Slider(value: value, in: range, step: step)
                .tint(hearth.ember)
                .accessibilityLabel(title)
                .accessibilityValue(format(value.wrappedValue))
                .accessibilityIdentifier("reader-curl-\(identifier)")
        }
    }

    private func toggle(_ title: String, _ keyPath: WritableKeyPath<ReaderCurlTuning, Bool>, identifier: String) -> some View {
        Toggle(isOn: Binding(
            get: { store.tuning[keyPath: keyPath] },
            set: {
                PlatformHaptics.selection()
                store.tuning[keyPath: keyPath] = $0
            }
        )) {
            Text(title)
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.text)
        }
        .tint(hearth.ember)
        .accessibilityIdentifier("reader-curl-\(identifier)")
    }
}
#endif
