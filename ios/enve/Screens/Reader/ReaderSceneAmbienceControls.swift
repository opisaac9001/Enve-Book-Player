#if os(iOS)
import Combine
import SwiftUI

enum ReaderSceneApplier {
    /// Applies a scene's look and voice. Returns false when its narrator still needs downloading. Never starts narration.
    @discardableResult
    static func apply(_ preset: ReaderPreset, to model: ClassicReaderModel, startingSound: Bool) -> Bool {
        let narratorReady = model.applyReaderPreset(preset)
        let ambience = ReaderSceneAmbiencePlayer.shared
        if startingSound { ambience.followSpeech(model.ttsService.$isPlaying.eraseToAnyPublisher()) }
        ambience.switchScene(to: preset.ambience, startingSound: startingSound)
        return narratorReady
    }
}

struct ReaderSceneAmbienceControls: View {
    @ObservedObject var model: ClassicReaderModel
    let showsGlimpse: Bool

    @Environment(\.hearth) private var hearth
    @AppStorage("reader.ambience.selectedID") private var selectedID: String?
    @AppStorage("reader.ambience.volume") private var volume = 0.35

    private var ambience: ReaderSceneAmbiencePlayer { .shared }

    var body: some View {
        let current = currentPreset
        VStack(alignment: .leading, spacing: 12) {
            Overline("Ambience")
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(AmbientAudioPresets.all) { preset in
                        HearthChip(title: preset.title, isSelected: current?.id == preset.id) {
                            PlatformHaptics.selection()
                            select(preset)
                        }
                        .accessibilityIdentifier("reader-ambience-\(preset.id)")
                    }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Ambient sound")

            if let current {
                HStack(spacing: 10) {
                    if ambience.mode == .playing {
                        actionButton("Stop", systemImage: "stop.fill", identifier: "reader-ambience-stop") {
                            ambience.stop()
                        }
                    } else {
                        if ambience.mode != .preview {
                            actionButton("Preview", systemImage: "ear", identifier: "reader-ambience-preview") {
                                begin(current, preview: true)
                            }
                        }
                        actionButton("Play", systemImage: "play.fill", identifier: "reader-ambience-play") {
                            begin(current, preview: false)
                        }
                    }
                    Spacer()
                }
            }

            ReaderStreamAmbienceSection(selectedID: $selectedID, volume: ambience.isActive ? ambience.relativeVolume : volume) {
                ambience.followSpeech(model.ttsService.$isPlaying.eraseToAnyPublisher())
            }

            if current != nil || ambience.isActive {
                HStack(spacing: 12) {
                    Image(systemName: "speaker.fill").font(.hearthUI(12)).foregroundStyle(hearth.textSecondary)
                    Slider(
                        value: Binding(
                            get: { ambience.isActive ? ambience.relativeVolume : volume },
                            set: { value in
                                volume = value
                                if ambience.isActive { ambience.setVolume(value) }
                            }
                        ),
                        in: 0...1
                    )
                    .tint(hearth.ember)
                    .accessibilityLabel("Ambience volume")
                    Image(systemName: "speaker.wave.3.fill").font(.hearthUI(12)).foregroundStyle(hearth.textSecondary)
                }

                if ambience.mode == .playing {
                    sleepTimer
                }
            }

            status
        }
    }

    private var currentPreset: AmbientAudioPreset? {
        if ambience.streamID != nil || ambience.localSoundID != nil { return nil }
        return (ambience.presetID ?? selectedID).flatMap(AmbientAudioPresets.preset(id:))
    }

    private var sleepTimer: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                HearthChip(title: "No timer", isSelected: ambience.sleepDeadline == nil) {
                    PlatformHaptics.selection()
                    ambience.setSleepTimer(minutes: nil)
                }
                ForEach(ReaderSceneAmbiencePlayer.sleepTimerChoices, id: \.self) { minutes in
                    HearthChip(title: "\(minutes) min", isSelected: false) {
                        PlatformHaptics.selection()
                        ambience.setSleepTimer(minutes: minutes)
                    }
                    .accessibilityLabel("Stop ambience in \(minutes) minutes")
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Ambience sleep timer")
            if let deadline = ambience.sleepDeadline {
                Text("Fades out at \(Text(deadline, style: .time))")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
        }
    }

    @ViewBuilder
    private var status: some View {
        if let error = ambience.errorMessage {
            Text(error)
                .font(.hearthCaption)
                .foregroundStyle(hearth.ember)
                .accessibilityIdentifier("reader-ambience-error")
        } else if ambience.mode == .preview {
            Text("Previewing for a few seconds.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
        } else if ambience.isDucked && ambience.mode == .playing {
            Text("Lowered while narration plays.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
        } else if !ambience.isActive {
            Text("Plays quietly while you read. Changing sounds crossfades and never starts narration. Unplugging headphones stops it.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
        }
    }

    private func actionButton(_ title: String, systemImage: String, identifier: String, action: @escaping () -> Void) -> some View {
        Button {
            PlatformHaptics.selection()
            action()
        } label: {
            Label(title, systemImage: systemImage)
                .font(.hearthUI(14, weight: .semibold))
                .foregroundStyle(hearth.ember)
                .padding(.horizontal, 14)
                .frame(minHeight: 44)
                .background(hearth.bgElevated, in: Capsule())
                .overlay { Capsule().strokeBorder(hearth.hairline, lineWidth: 1) }
        }
        .buttonStyle(PressableStyle())
        .accessibilityIdentifier(identifier)
    }

    private func select(_ preset: AmbientAudioPreset) {
        selectedID = preset.id
        ambience.clearError()
        if showsGlimpse { ambience.showGlimpse(for: preset.id) }
        switch ambience.mode {
        case .playing: begin(preset, preview: false)
        case .preview: begin(preset, preview: true)
        case nil: break
        }
    }

    private func begin(_ preset: AmbientAudioPreset, preview: Bool) {
        ambience.followSpeech(model.ttsService.$isPlaying.eraseToAnyPublisher())
        let level = ambience.isActive ? ambience.relativeVolume : volume
        if preview {
            ambience.preview(preset, volume: level)
        } else {
            ambience.play(preset, volume: level)
        }
    }
}
#endif
