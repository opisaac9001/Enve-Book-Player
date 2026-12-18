#if os(iOS)
import SwiftUI

struct ReaderPresetsSheet: View {
    @ObservedObject var model: ClassicReaderModel

    @Environment(\.hearth) private var hearth
    @State private var name = ""
    @State private var includesAppearance = true
    @State private var includesNarration = true
    @State private var includesAmbience = true
    @State private var status: String?
    @State private var editing: ReaderPreset?
    @FocusState private var nameFocused: Bool

    private var store: ReaderPresetStore { model.presetStore }
    private var ambience: ReaderSceneAmbiencePlayer { .shared }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                Overline("Reading scenes")

                if let status {
                    Text(status)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .accessibilityIdentifier("reader-presets-status")
                }

                if store.presets.isEmpty {
                    Text("Save how this book looks, sounds and feels, then apply it to any book in this profile.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                } else {
                    VStack(spacing: 10) {
                        ForEach(store.presets) { preset in presetRow(preset) }
                    }
                }

                ReaderSceneAmbienceControls(model: model, showsGlimpse: store.showsWeatherGlimpse)

                saveSection

                suggestionSection

                VStack(alignment: .leading, spacing: 6) {
                    toggle("Weather glimpse", isOn: Binding(
                        get: { store.showsWeatherGlimpse },
                        set: { store.showsWeatherGlimpse = $0 }
                    ))
                    .accessibilityIdentifier("reader-scenes-glimpse")
                    Text("A brief wash of rain, embers or waves in the margins when you pick a sound.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .padding(.horizontal, 20)
            .padding(.top, 26)
            .padding(.bottom, 30)
        }
        .scrollIndicators(.hidden)
        .overlay { ReaderSceneWeatherGlimpse(glimpse: ambience.glimpse) }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .background(hearth.bg)
        .hearthPresentationBackground()
        .onAppear { store.seedStarterScenes(basedOn: model.appearance) }
        .sheet(item: $editing) { preset in
            ReaderSceneEditor(model: model, preset: preset)
        }
        .accessibilityIdentifier("reader-presets-sheet")
    }

    private var saveSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Save current settings")
            TextField("", text: $name, prompt: Text("Name").font(.hearthDisplay(16, weight: .regular)))
                .font(.hearthUI(16))
                .foregroundStyle(hearth.text)
                .focused($nameFocused)
                .textInputAutocapitalization(.words)
                .submitLabel(.done)
                .onSubmit(save)
                .padding(14)
                .background(fieldBackground)
                .accessibilityIdentifier("reader-presets-name")
            toggle("Appearance", isOn: $includesAppearance)
            toggle("Narration voice and pace", isOn: $includesNarration)
            if let playing = playingAmbience, let sound = AmbientAudioPresets.preset(id: playing.presetID) {
                toggle("\(sound.title) at its current volume", isOn: $includesAmbience)
            }
            HStack {
                Spacer()
                EmberButton(title: "Save Scene", action: save)
                    .disabled(!canSave)
                    .opacity(canSave ? 1 : 0.4)
                    .accessibilityIdentifier("reader-presets-save")
            }
        }
    }

    @ViewBuilder
    private var suggestionSection: some View {
        if !store.presets.isEmpty {
            VStack(alignment: .leading, spacing: 12) {
                Overline("Evening suggestion")
                toggle("Suggest a scene in the evening", isOn: Binding(
                    get: { store.suggestion != nil },
                    set: { enabled in
                        store.suggestion = enabled
                            ? ReaderSceneSuggestion(presetID: defaultSuggestedScene, minuteOfDay: 20 * 60)
                            : nil
                    }
                ))
                .accessibilityIdentifier("reader-scenes-suggestion")
                if let suggestion = store.suggestion {
                    Picker("Scene", selection: Binding(
                        get: { suggestion.presetID },
                        set: { store.suggestion?.presetID = $0 }
                    )) {
                        ForEach(store.presets) { Text($0.name).tag($0.id) }
                    }
                    .tint(hearth.ember)
                    DatePicker(
                        "Time",
                        selection: Binding(
                            get: { time(fromMinuteOfDay: suggestion.minuteOfDay) },
                            set: { store.suggestion?.minuteOfDay = minuteOfDay(from: $0) }
                        ),
                        displayedComponents: .hourAndMinute
                    )
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.text)
                    .tint(hearth.ember)
                    Text("Offered once each evening when you open a book. Your place, look and sound stay as they are until you confirm.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }

    private var defaultSuggestedScene: UUID {
        let rainy = ReaderSceneStarter.rainyEvening.name
        return (store.presets.first { $0.name == rainy } ?? store.presets[0]).id
    }

    private var playingAmbience: ReaderSceneAmbience? {
        guard ambience.mode == .playing, let presetID = ambience.presetID else { return nil }
        return ReaderSceneAmbience(presetID: presetID, relativeVolume: ambience.relativeVolume)
    }

    private var canSave: Bool {
        !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && (includesAppearance || includesNarration)
    }

    private func save() {
        guard canSave, var preset = model.saveReaderPreset(
            named: name, appearance: includesAppearance, narration: includesNarration
        ) else { return }
        if let playing = playingAmbience {
            preset.ambience = includesAmbience ? playing : nil
            store.update(preset)
        }
        PlatformHaptics.selection()
        status = "Saved \(preset.name)."
        name = ""
        nameFocused = false
    }

    private func apply(_ preset: ReaderPreset, startingSound: Bool) {
        PlatformHaptics.selection()
        let wasPlaying = ambience.mode == .playing
        let narratorReady = ReaderSceneApplier.apply(preset, to: model, startingSound: startingSound)
        if let sound = preset.ambience, startingSound || wasPlaying, store.showsWeatherGlimpse {
            ambience.showGlimpse(for: sound.presetID)
        }
        var message = "Applied \(preset.name)."
        if !narratorReady { message += " Download its narrator in Voices to hear it." }
        if let sound = preset.ambience.flatMap({ AmbientAudioPresets.preset(id: $0.presetID) }), !startingSound, !wasPlaying {
            message += " Use its play button to hear \(sound.title)."
        }
        status = message
    }

    private func presetRow(_ preset: ReaderPreset) -> some View {
        HStack(spacing: 8) {
            Button {
                apply(preset, startingSound: false)
            } label: {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(preset.name)
                            .font(.hearthUI(15, weight: .medium))
                            .foregroundStyle(hearth.text)
                        Text(preset.sceneSummary)
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                    }
                    Spacer()
                    Text("Apply")
                        .font(.hearthUI(13, weight: .semibold))
                        .foregroundStyle(hearth.ember)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .accessibilityLabel("Apply \(preset.name)")
            .accessibilityValue(preset.sceneSummary)

            if let sound = preset.ambience.flatMap({ AmbientAudioPresets.preset(id: $0.presetID) }) {
                GlyphButton(systemImage: "play.fill", size: 36, glyphSize: 12, label: "Apply \(preset.name) and play \(sound.title)") {
                    apply(preset, startingSound: true)
                }
            }
            GlyphButton(systemImage: "slider.horizontal.3", size: 36, glyphSize: 13, label: "Edit \(preset.name)") {
                editing = preset
            }
            GlyphButton(systemImage: "trash", size: 36, glyphSize: 13, label: "Delete \(preset.name)") {
                store.delete(preset.id)
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .background(fieldBackground)
    }

    private func time(fromMinuteOfDay minutes: Int) -> Date {
        Calendar.current.date(byAdding: .minute, value: minutes, to: Calendar.current.startOfDay(for: Date())) ?? Date()
    }

    private func minuteOfDay(from date: Date) -> Int {
        let parts = Calendar.current.dateComponents([.hour, .minute], from: date)
        return (parts.hour ?? 0) * 60 + (parts.minute ?? 0)
    }

    private func toggle(_ title: String, isOn: Binding<Bool>) -> some View {
        Toggle(isOn: isOn) {
            Text(title)
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.text)
        }
        .tint(hearth.ember)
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
