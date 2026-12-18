#if os(iOS)
import SwiftUI

/// Offers the profile's evening scene once per evening. Nothing changes until the reader confirms.
struct ReaderSceneSuggestionBanner: View {
    @ObservedObject var model: ClassicReaderModel

    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var offered: ReaderPreset?

    var body: some View {
        ZStack {
            if let offered {
                card(offered)
                    .transition(reduceMotion ? .opacity : .move(edge: .top).combined(with: .opacity))
            }
        }
        .task {
            guard offered == nil, let preset = model.presetStore.pendingSuggestion() else { return }
            model.presetStore.markSuggestionOffered()
            withAnimation(reduceMotion ? nil : .easeOut(duration: 0.3)) { offered = preset }
        }
    }

    private func card(_ preset: ReaderPreset) -> some View {
        let sound = preset.ambience.flatMap { AmbientAudioPresets.preset(id: $0.presetID) }
        return VStack(alignment: .leading, spacing: 10) {
            Text("Switch to \(preset.name)?")
                .font(.hearthDisplay(17, weight: .semibold))
                .foregroundStyle(hearth.text)
            Text("Your place stays where it is.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) { actions(preset, sound: sound) }
                VStack(alignment: .leading, spacing: 8) { actions(preset, sound: sound) }
            }
        }
        .padding(16)
        .frame(maxWidth: 420, alignment: .leading)
        .background {
            RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                .fill(hearth.bgElevated)
                .overlay {
                    RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                        .strokeBorder(hearth.hairline, lineWidth: 1)
                }
        }
        .padding(.horizontal, 16)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("reader-scene-suggestion")
    }

    @ViewBuilder
    private func actions(_ preset: ReaderPreset, sound: AmbientAudioPreset?) -> some View {
        button("Change look", prominent: sound == nil) { accept(preset, startingSound: false) }
        if let sound {
            button("Change look and play \(sound.title)", prominent: true) { accept(preset, startingSound: true) }
        }
        button("Not now", prominent: false) { dismiss() }
            .accessibilityIdentifier("reader-scene-suggestion-dismiss")
    }

    private func button(_ title: String, prominent: Bool, action: @escaping () -> Void) -> some View {
        Button {
            PlatformHaptics.selection()
            action()
        } label: {
            Text(title)
                .font(.hearthUI(14, weight: .semibold))
                .foregroundStyle(prominent ? hearth.ember : hearth.textSecondary)
                .padding(.horizontal, 12)
                .frame(minHeight: 44)
        }
        .buttonStyle(PressableStyle())
    }

    private func accept(_ preset: ReaderPreset, startingSound: Bool) {
        ReaderSceneApplier.apply(preset, to: model, startingSound: startingSound)
        dismiss()
    }

    private func dismiss() {
        withAnimation(reduceMotion ? nil : .easeIn(duration: 0.2)) { offered = nil }
    }
}
#endif
