#if os(iOS)
import SwiftUI

extension ReaderPreset {
    var sceneSummary: String {
        var parts: [String] = []
        if let appearance {
            parts.append("\(appearance.theme.label) · \(Int((appearance.fontSize * 100).rounded()))%")
        }
        if let narration {
            let engine = EbookTTSEngineChoice(rawValue: narration.engine)?.displayName ?? narration.engine
            parts.append("\(engine) · \(String(format: "%.2f×", narration.rate))")
        }
        if let ambience, let sound = AmbientAudioPresets.preset(id: ambience.presetID) {
            parts.append("\(sound.title) · \(Int((ambience.relativeVolume * 100).rounded()))%")
        }
        return parts.joined(separator: " — ")
    }
}

struct ReaderSceneEditor: View {
    @ObservedObject var model: ClassicReaderModel

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var draft: ReaderPreset
    @State private var error: String?

    private var store: ReaderPresetStore { model.presetStore }
    private var ambience: ReaderSceneAmbiencePlayer { .shared }

    init(model: ClassicReaderModel, preset: ReaderPreset) {
        self.model = model
        _draft = State(initialValue: preset)
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                HStack {
                    Overline("Edit scene")
                    Spacer()
                    Button("Save", action: save)
                        .font(.hearthUI(15, weight: .semibold))
                        .tint(hearth.ember)
                        .frame(minWidth: 44, minHeight: 44)
                        .accessibilityIdentifier("reader-scene-editor-save")
                }

                TextField("", text: $draft.name, prompt: Text("Name").font(.hearthDisplay(16, weight: .regular)))
                    .font(.hearthUI(16))
                    .foregroundStyle(hearth.text)
                    .textInputAutocapitalization(.words)
                    .submitLabel(.done)
                    .padding(14)
                    .background(fieldBackground)
                    .accessibilityIdentifier("reader-scene-editor-name")

                if let error {
                    Text(error)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.ember)
                }

                part(
                    title: "Paper, font and layout",
                    detail: draft.appearance.map { "\($0.theme.label) · \(Int(($0.fontSize * 100).rounded()))% · line \(String(format: "%.2f", $0.lineHeight))" },
                    capture: ("Use current look", { draft.appearance = model.appearance }),
                    remove: { draft.appearance = nil }
                )

                part(
                    title: "Narration voice and pace",
                    detail: draft.narration.map {
                        let engine = EbookTTSEngineChoice(rawValue: $0.engine)?.displayName ?? $0.engine
                        return "\(engine) · \(String(format: "%.2f×", $0.rate))"
                    },
                    capture: ("Use current voice", { draft.narration = model.ttsService.narrationSettings }),
                    remove: { draft.narration = nil }
                )

                soundEditor
            }
            .padding(.horizontal, 20)
            .padding(.top, 26)
            .padding(.bottom, 30)
        }
        .scrollIndicators(.hidden)
        .overlay { ReaderSceneWeatherGlimpse(glimpse: ambience.glimpse) }
        .background(hearth.bg)
        .hearthPresentationBackground()
        .accessibilityIdentifier("reader-scene-editor")
    }

    private var soundEditor: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Ambient sound")
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    HearthChip(title: "None", isSelected: draft.ambience == nil) {
                        PlatformHaptics.selection()
                        draft.ambience = nil
                    }
                    ForEach(AmbientAudioPresets.all) { sound in
                        HearthChip(title: sound.title, isSelected: draft.ambience?.presetID == sound.id) {
                            PlatformHaptics.selection()
                            draft.ambience = ReaderSceneAmbience(
                                presetID: sound.id,
                                relativeVolume: draft.ambience?.relativeVolume ?? 0.35
                            )
                            if store.showsWeatherGlimpse { ambience.showGlimpse(for: sound.id) }
                        }
                    }
                }
            }
            if let selected = draft.ambience, let sound = AmbientAudioPresets.preset(id: selected.presetID) {
                HStack(spacing: 12) {
                    Text("Relative volume")
                        .font(.hearthUI(15, weight: .medium))
                        .foregroundStyle(hearth.text)
                    Slider(
                        value: Binding(
                            get: { draft.ambience?.relativeVolume ?? 0 },
                            set: { draft.ambience?.relativeVolume = $0 }
                        ),
                        in: 0...1
                    )
                    .tint(hearth.ember)
                    .accessibilityLabel("Relative volume")
                }
                if !ambience.isActive {
                    Button {
                        PlatformHaptics.selection()
                        ambience.preview(sound, volume: selected.relativeVolume)
                    } label: {
                        Label("Preview \(sound.title)", systemImage: "ear")
                            .font(.hearthUI(14, weight: .semibold))
                            .foregroundStyle(hearth.ember)
                            .frame(minHeight: 44)
                    }
                    .buttonStyle(PressableStyle())
                }
            }
            Text("Applying a scene changes sound only when ambience is already playing.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private func part(title: String, detail: String?, capture: (String, () -> Void), remove: @escaping () -> Void) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Overline(title)
            Text(detail ?? "Not included")
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(detail == nil ? hearth.textTertiary : hearth.text)
            HStack(spacing: 16) {
                Button(capture.0) {
                    PlatformHaptics.selection()
                    capture.1()
                }
                .frame(minHeight: 44)
                if detail != nil {
                    Button("Leave out") {
                        PlatformHaptics.selection()
                        remove()
                    }
                    .frame(minHeight: 44)
                }
            }
            .font(.hearthUI(14, weight: .semibold))
            .tint(hearth.ember)
        }
    }

    private func save() {
        guard store.update(draft) else {
            error = "Choose a name that no other scene uses."
            return
        }
        PlatformHaptics.selection()
        dismiss()
    }

    private var fieldBackground: some View {
        RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
            .fill(hearth.bgElevated)
            .overlay {
                RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                    .strokeBorder(hearth.hairline, lineWidth: 1)
            }
    }
}
#endif
