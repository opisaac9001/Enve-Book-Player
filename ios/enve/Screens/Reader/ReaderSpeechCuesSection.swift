#if os(iOS)
import SwiftUI

struct ReaderSpeechCuesSection: View {
    @ObservedObject var tts: EbookTTSService
    @Environment(\.hearth) private var hearth
    @State private var editing = false
    @State private var draft = SpeechCues()

    var body: some View {
        Button {
            draft = tts.speechCues
            editing = true
        } label: {
            HStack {
                Text("Speech cues").font(.hearthUI(15, weight: .medium)).foregroundStyle(hearth.text)
                Spacer()
                Text(tts.speechCues.active ? "Edit" : "Off")
                    .font(.hearthUI(14, weight: .medium))
                Image(systemName: "chevron.right").font(.caption)
            }
            .foregroundStyle(hearth.ember)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .accessibilityIdentifier("reader-tts-cues")
        .sheet(isPresented: $editing) {
            NavigationStack {
                Form {
                    Section {
                        mode("Text boxes", selection: $draft.boxes)
                        if draft.boxes == .speak {
                            field("At the start", value: $draft.opening)
                            field("At the end", value: $draft.closing)
                        } else if draft.boxes == .pause {
                            duration("Text box pause", value: $draft.boxPause)
                        }
                    } header: {
                        Text("Text boxes")
                    } footer: {
                        if draft.boxes == .speak { Text("Leave either phrase blank to skip it.") }
                    }
                    Section {
                        mode("Line breaks", selection: $draft.breaks)
                        if draft.breaks != .off {
                            Picker("Apply to", selection: $draft.scope) {
                                ForEach(SpeechCues.Scope.allCases, id: \.self) { Text($0.rawValue).tag($0) }
                            }
                            if draft.breaks == .speak {
                                field("Phrase", value: $draft.line)
                            } else {
                                duration("Line break pause", value: $draft.linePause)
                            }
                        }
                    } header: {
                        Text("Line breaks")
                    } footer: {
                        Text("Speech cues only affect read back. Your book stays unchanged.")
                    }
                }
                .scrollContentBackground(.hidden)
                .background(hearth.bg)
                .navigationTitle("Speech cues")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { editing = false }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Save") {
                            tts.setSpeechCues(draft)
                            editing = false
                        }
                    }
                }
            }
            .tint(hearth.ember)
        }
    }

    private func mode(_ label: String, selection: Binding<SpeechCues.Mode>) -> some View {
        Picker(label, selection: selection) {
            ForEach(SpeechCues.Mode.allCases, id: \.self) { Text($0.rawValue).tag($0) }
        }
        .pickerStyle(.segmented)
    }

    private func field(_ label: String, value: Binding<String>) -> some View {
        LabeledContent(label) {
            TextField("Phrase", text: Binding(
                get: { value.wrappedValue },
                set: { if $0.utf16.count <= 80 { value.wrappedValue = $0 } }
            ))
            .multilineTextAlignment(.trailing)
            .accessibilityLabel(label)
        }
    }

    private func duration(_ label: String, value: Binding<Int>) -> some View {
        Stepper(value: value, in: 250...5000, step: 250) {
            Text("\(Double(value.wrappedValue) / 1000, format: .number) seconds")
        }
        .accessibilityLabel(label)
        .accessibilityValue("\(Double(value.wrappedValue) / 1000, format: .number) seconds")
    }
}
#endif
