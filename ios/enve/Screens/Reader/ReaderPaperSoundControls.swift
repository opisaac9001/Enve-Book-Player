#if os(iOS)
import AVFoundation
import Combine
import SwiftUI

struct ReaderPaperSoundControls: View {
    @Environment(\.hearth) private var hearth
    @Environment(\.scenePhase) private var scenePhase
    @Bindable private var store = ReaderPaperSoundStore.shared
    @State private var availability = ReaderPaperSoundPlayer.Availability.available

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Overline("Paper sounds")
            row("Page turns", isOn: $store.pageTurnEnabled, volume: $store.pageTurnVolume, riffle: false)
                .accessibilityIdentifier("reader-paper-sound-turn")
            row("Riffling the page strip", isOn: $store.riffleEnabled, volume: $store.riffleVolume, riffle: true)
                .accessibilityIdentifier("reader-paper-sound-riffle")
            if (store.pageTurnEnabled || store.riffleEnabled), let note = unavailableNote {
                Label(note, systemImage: "speaker.slash")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.ember)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("reader-paper-sound-unavailable")
            }
            Text("Quick turns sound lighter and fast riffles brisker. Follows the Ring/Silent switch.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .onAppear { availability = ReaderPaperSoundPlayer.shared.availability }
        .onChange(of: scenePhase) { availability = ReaderPaperSoundPlayer.shared.availability }
        .onReceive(NotificationCenter.default.publisher(for: AVAudioSession.silenceSecondaryAudioHintNotification)) { _ in
            availability = ReaderPaperSoundPlayer.shared.availability
        }
        .onReceive(NotificationCenter.default.publisher(for: AVAudioSession.routeChangeNotification)) { _ in
            availability = ReaderPaperSoundPlayer.shared.availability
        }
    }

    private var unavailableNote: String? {
        switch availability {
        case .available: nil
        case .sessionIgnoresSilentSwitch: "Muted while narration or other Enve audio holds the speaker."
        case .otherAudioPlaying: "Quiet while another app plays audio."
        }
    }

    private func row(_ title: String, isOn: Binding<Bool>, volume: Binding<Double>, riffle: Bool) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Toggle(isOn: Binding(
                get: { isOn.wrappedValue },
                set: { value in
                    PlatformHaptics.selection()
                    isOn.wrappedValue = value
                    if value { ReaderPaperSoundPlayer.shared.preview(riffle: riffle) }
                }
            )) {
                Text(title)
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.text)
            }
            .tint(hearth.ember)
            if isOn.wrappedValue {
                HStack(spacing: 12) {
                    Image(systemName: "speaker.fill").font(.hearthUI(13)).foregroundStyle(hearth.textSecondary)
                    Slider(value: volume, in: 0...1, onEditingChanged: { editing in
                        if !editing { ReaderPaperSoundPlayer.shared.preview(riffle: riffle) }
                    })
                    .tint(hearth.ember)
                    .accessibilityLabel("\(title) volume")
                    .accessibilityValue("\(Int((volume.wrappedValue * 100).rounded())) percent")
                    Image(systemName: "speaker.wave.3.fill").font(.hearthUI(13)).foregroundStyle(hearth.textSecondary)
                }
            }
        }
    }
}
#endif
