#if !os(tvOS)
import SwiftUI

struct ReaderSpeechTuningSection: View {
    @ObservedObject var tts: EbookTTSService
    @Environment(\.hearth) private var hearth

    private var preferences: Binding<EbookTTSSpeechPreferences> {
        Binding(get: { tts.speechPreferences }, set: { tts.setSpeechPreferences($0) })
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            pauseSlider(
                "Pause between sentences",
                value: preferences.sentencePause,
                range: EbookTTSSpeechPreferences.sentencePauseRange,
                identifier: "reader-tts-sentence-pause"
            )
            pauseSlider(
                "Pause at ellipses",
                value: preferences.ellipsisPause,
                range: EbookTTSSpeechPreferences.ellipsisPauseRange,
                identifier: "reader-tts-ellipsis-pause"
            )
            ReaderSpeechCuesSection(tts: tts)
            if tts.engineChoice != .apple {
                Stepper(value: preferences.neuralBuffer, in: EbookTTSSpeechPreferences.bufferRange) {
                    row("Prepare ahead", value: "\(tts.speechPreferences.neuralBuffer) paragraphs")
                }
                .accessibilityIdentifier("reader-tts-buffer")
            }
            if [.pocket, .phonon].contains(tts.engineChoice) {
                Toggle(isOn: preferences.preservesPitch) {
                    Text("Keep natural pitch")
                        .font(.hearthUI(15, weight: .medium))
                        .foregroundStyle(hearth.text)
                }
                .tint(hearth.ember)
                .accessibilityIdentifier("reader-tts-preserve-pitch")
            }
        }
    }

    private func pauseSlider(
        _ title: String,
        value: Binding<Double>,
        range: ClosedRange<Double>,
        identifier: String
    ) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            row(title, value: value.wrappedValue == 0 ? "Off" : String(format: "%.1f s", value.wrappedValue))
            Slider(value: value, in: range, step: 0.1)
                .tint(hearth.ember)
                .accessibilityLabel(title)
                .accessibilityIdentifier(identifier)
        }
    }

    private func row(_ title: String, value: String) -> some View {
        HStack {
            Text(title)
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.text)
            Spacer()
            Text(value)
                .font(.hearthUI(14, weight: .medium).monospacedDigit())
                .foregroundStyle(hearth.textSecondary)
        }
    }
}
#endif
