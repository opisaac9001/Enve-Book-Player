#if os(iOS)
import AVFoundation
import SwiftUI

struct WordListeningControls: View {
    let word: String
    let sentence: String
    let language: String?

    @Environment(\.hearth) private var hearth
    @State private var speaker = AVSpeechSynthesizer()
    @State private var translation: String?

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 18) { actions }
            VStack(alignment: .leading, spacing: 4) { actions }
        }
        .font(.hearthUI(14, weight: .medium))
        .foregroundStyle(hearth.ember)
        .buttonStyle(.plain)
        .onDisappear { speaker.stopSpeaking(at: .immediate) }
        .onChange(of: word) { speaker.stopSpeaking(at: .immediate) }
        .modifier(ReaderTranslationPresenter(text: $translation))
    }

    @ViewBuilder private var actions: some View {
        Button { speak(word) } label: {
            Label("Word", systemImage: "speaker.wave.2").frame(minHeight: 44)
        }
        .accessibilityLabel("Pronounce word")
        if !sentence.isEmpty && sentence != word {
            Button { speak(sentence) } label: {
                Label("Sentence", systemImage: "waveform").frame(minHeight: 44)
            }
            .accessibilityLabel("Read sentence aloud")
        }
        if ReaderTranslationSupport.current != .unavailable {
            Button { translation = sentence.isEmpty ? word : sentence } label: {
                Label("Translate", systemImage: "translate").frame(minHeight: 44)
            }
        }
    }

    private func speak(_ text: String) {
        speaker.stopSpeaking(at: .immediate)
        let utterance = AVSpeechUtterance(string: text)
        if let language { utterance.voice = AVSpeechSynthesisVoice(language: language) }
        speaker.speak(utterance)
    }
}
#endif
