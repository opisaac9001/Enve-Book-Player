import SwiftUI

struct ReaderReadAloudTray: View {
    @ObservedObject var model: ClassicReaderModel

    @Environment(\.hearth) private var hearth

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 26) {
                ReaderNarrationControls(model: model)

                VStack(alignment: .leading, spacing: 14) {
                    Overline("Timing")

                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Text("Sync offset")
                                .font(.hearthUI(15, weight: .medium))
                                .foregroundStyle(hearth.text)
                            Spacer()
                            Text(String(format: "%+.1fs", model.appearance.readAloudSyncOffset))
                                .font(.hearthUI(14, weight: .medium).monospacedDigit())
                                .foregroundStyle(hearth.textSecondary)
                        }
                        Slider(
                            value: Binding(
                                get: { model.appearance.readAloudSyncOffset },
                                set: { model.appearance.readAloudSyncOffset = $0 }
                            ),
                            in: -1.0...1.0,
                            step: 0.1
                        )
                        .tint(hearth.ember)
                        Text("Fine-tunes the highlight against the audio.")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                    }

                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Text("Page-turn lead")
                                .font(.hearthUI(15, weight: .medium))
                                .foregroundStyle(hearth.text)
                            Spacer()
                            Text("\(model.appearance.readAloudPageTurnLeadMs) ms")
                                .font(.hearthUI(14, weight: .medium).monospacedDigit())
                                .foregroundStyle(hearth.textSecondary)
                        }
                        Slider(
                            value: Binding(
                                get: { Double(model.appearance.readAloudPageTurnLeadMs) },
                                set: { model.appearance.readAloudPageTurnLeadMs = Int($0) }
                            ),
                            in: 0...1500,
                            step: 100
                        )
                        .tint(hearth.ember)
                        Text("Turns the page this far before the sentence ends, so the next page is already waiting.")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                    }
                    .disabled(!model.appearance.readAloudFollowEnabled)
                    ReaderNarrationToggle(
                        title: "Skip audio on page turn",
                        caption: "When you turn the page yourself, Read Aloud moves to match.",
                        isOn: Binding(
                            get: { model.appearance.readAloudSkipOnPageTurn },
                            set: { model.appearance.readAloudSkipOnPageTurn = $0 }
                        )
                    )
                }
            }
            .padding(.horizontal, 20)
            .padding(.top, 26)
            .padding(.bottom, 30)
        }
        .scrollIndicators(.hidden)
        .frame(maxWidth: .infinity, alignment: .topLeading)
        .background(hearth.bg)
        .hearthPresentationBackground()
    }
}

struct ReaderNarrationControls: View {
    @ObservedObject var model: ClassicReaderModel
    @Environment(\.hearth) private var hearth

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Overline("Narration")
            ReaderNarrationToggle(
                title: "Follow narration",
                caption: "Scroll or turn pages automatically as the narrator reads.",
                isOn: $model.appearance.readAloudFollowEnabled
            )
            ReaderNarrationToggle(
                title: "Highlight spoken text",
                caption: "Mark the spoken passage even when you turn pages yourself.",
                isOn: $model.appearance.readAloudHighlightEnabled
            )
            if model.appearance.readAloudFollowEnabled || model.appearance.readAloudHighlightEnabled {
                HStack {
                    Text("Follow by")
                        .font(.hearthUI(15, weight: .medium))
                        .foregroundStyle(hearth.text)
                    Spacer()
                    Picker("Follow by", selection: $model.appearance.readAloudGranularityMode) {
                        ForEach(ReadAloudGranularityMode.allCases) { mode in
                            Text(mode.label).tag(mode)
                        }
                    }
                    .labelsHidden()
                    .pickerStyle(.menu)
                    .tint(hearth.ember)
                    .accessibilityIdentifier("reader-narration-unit")
                }
                Text(model.appearance.readAloudGranularityMode.description)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
            if model.appearance.readAloudHighlightEnabled {
                Picker("Highlight style", selection: $model.appearance.readAloudHighlightStyle) {
                    Text("Fill").tag(ReadAloudHighlightStyle.fill)
                    Text("Underline").tag(ReadAloudHighlightStyle.underline)
                }
                .pickerStyle(.segmented)
                HStack(spacing: 8) {
                    ForEach(ReadAloudHighlightColor.allCases) { color in
                        let selected = model.appearance.readAloudHighlightColor == color
                        Button {
                            PlatformHaptics.selection()
                            model.appearance.readAloudHighlightColor = color
                        } label: {
                            Circle()
                                .fill(color.swiftUIColor.opacity(0.65))
                                .frame(width: 34, height: 34)
                                .overlay {
                                    if selected {
                                        Image(systemName: "checkmark")
                                            .font(.hearthUI(15, weight: .bold))
                                            .foregroundStyle(hearth.text)
                                    }
                                }
                                .frame(width: 44, height: 44)
                                .contentShape(Circle())
                        }
                        .buttonStyle(PressableStyle())
                        .accessibilityLabel("\(color.label) highlight")
                        .accessibilityAddTraits(selected ? .isSelected : [])
                    }
                }
                let strength = model.appearance.readAloudHighlightStrength
                HStack {
                    Text("Strength")
                    Spacer()
                    Text(strength, format: .percent.precision(.fractionLength(0)))
                        .monospacedDigit()
                }
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.text)
                Slider(value: $model.appearance.readAloudHighlightStrength, in: 0.15...0.8, step: 0.05)
                    .tint(hearth.ember)
                    .accessibilityLabel("Highlight strength")
                    .accessibilityValue(Text(strength, format: .percent.precision(.fractionLength(0))))
            }
        }
    }
}

private struct ReaderNarrationToggle: View {
    let title: String
    let caption: String
    @Binding var isOn: Bool
    @Environment(\.hearth) private var hearth

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Toggle(isOn: $isOn) {
                Text(title)
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.text)
            }
            .tint(hearth.ember)
            Text(caption)
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
        }
    }
}
