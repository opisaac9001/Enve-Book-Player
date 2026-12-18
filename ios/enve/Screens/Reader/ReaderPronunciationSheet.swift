#if !os(tvOS)
import AVFoundation
import SwiftUI

struct ReaderPronunciationSheet: View {
    let dictionary: ReaderPronunciations
    var voiceIdentifier: String?
    var findNames: (@MainActor () async -> [ProperNameCandidate])?
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var forBook = true
    @State private var spelling = ""
    @State private var replacement = ""
    @State private var matchCase = false
    @State private var editing: UUID?
    @State private var preview = AVSpeechSynthesizer()
    @State private var names: [ProperNameCandidate]?
    @State private var isFindingNames = false

    private var rules: [ReaderPronunciations.Rule] { forBook ? dictionary.local : dictionary.shared }
    private var word: String { spelling.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var spoken: String { replacement.trimmingCharacters(in: .whitespacesAndNewlines) }

    private var suggestions: [ProperNameCandidate] {
        let known = Set((dictionary.local + dictionary.shared).map { $0.spelling.lowercased() })
        return (names ?? []).filter { !known.contains($0.name.lowercased()) }
    }

    private var draft: ReaderPronunciations.Rule {
        .init(id: editing ?? UUID(), spelling: word, replacement: spoken, matchCase: matchCase)
    }

    var body: some View {
        let issue = dictionary.validationIssue(draft, forBook: forBook)
        NavigationStack {
            Form {
                Section {
                    Toggle("Use pronunciations in this book", isOn: Binding(
                        get: { dictionary.enabled }, set: { dictionary.setEnabled($0) }
                    ))
                    Picker("Apply to", selection: $forBook) {
                        Text("This book").tag(true)
                        Text("All books").tag(false)
                    }
                    .pickerStyle(.segmented)
                    .onChange(of: forBook) { reset() }
                    TextField("As written", text: $spelling)
                    TextField("Say as", text: $replacement)
                    Toggle("Match case", isOn: $matchCase)
                    if let issue { Text(issue).font(.footnote).foregroundStyle(hearth.textSecondary) }
                    HStack {
                        if editing != nil {
                            Button("Cancel") { reset() }
                        }
                        Button("Preview") { speak(spoken) }
                        .disabled(spoken.isEmpty || spoken.utf16.count > ReaderPronunciations.textLimit)
                        Spacer()
                        Button(editing == nil ? "Add rule" : "Save changes") {
                            dictionary.save(draft, forBook: forBook)
                            reset()
                        }
                        .disabled(word.isEmpty || spoken.isEmpty || issue != nil)
                    }
                    .buttonStyle(.borderless)
                } footer: {
                    Text("Book rules take priority. Switches only affect this book. Preview uses the system voice. Changes apply from the next passage.")
                }
                .listRowBackground(hearth.bgElevated)
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)

                if let findNames {
                    nameSuggestions(findNames)
                }

                Section("Pronunciations") {
                    ForEach(rules) { rule in
                        HStack {
                            Button {
                                spelling = rule.spelling
                                replacement = rule.replacement
                                matchCase = rule.matchCase
                                editing = rule.id
                            } label: {
                                VStack(alignment: .leading) {
                                    Text(rule.spelling).foregroundStyle(hearth.text)
                                    Text(rule.replacement).foregroundStyle(hearth.textSecondary)
                                }
                            }
                            .buttonStyle(.plain)
                            Spacer()
                            Toggle("Enable pronunciation for \(rule.spelling)", isOn: Binding(
                                get: { !dictionary.disabled.contains(rule.id) },
                                set: { dictionary.setRule(rule.id, enabled: $0) }
                            )).labelsHidden()
                        }
                        .swipeActions {
                            Button("Delete", role: .destructive) {
                                dictionary.remove(rule.id, forBook: forBook)
                                if editing == rule.id { reset() }
                            }
                        }
                    }
                }
                .listRowBackground(hearth.bgElevated)
            }
            .scrollContentBackground(.hidden)
            .background(hearth.bg)
            .tint(hearth.ember)
            .navigationTitle("Pronunciations")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() } }
            .onDisappear { preview.stopSpeaking(at: .immediate) }
        }
    }

    private func nameSuggestions(_ findNames: @escaping @MainActor () async -> [ProperNameCandidate]) -> some View {
        Section {
            if names == nil {
                Button {
                    isFindingNames = true
                    Task {
                        names = await findNames()
                        isFindingNames = false
                    }
                } label: {
                    HStack {
                        Label("Find names in this book", systemImage: "text.magnifyingglass")
                        if isFindingNames {
                            Spacer()
                            ProgressView().tint(hearth.ember)
                        }
                    }
                }
                .disabled(isFindingNames)
                .accessibilityIdentifier("pronunciation-find-names")
            } else if suggestions.isEmpty {
                Text("No unlisted names found.").foregroundStyle(hearth.textSecondary)
            }
            ForEach(suggestions) { name in
                HStack(alignment: .top) {
                    Button {
                        spelling = name.name
                        replacement = name.name
                        matchCase = true
                        editing = nil
                    } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("\(name.name) · \(name.count)×").foregroundStyle(hearth.text)
                            Text(name.example)
                                .font(.footnote)
                                .foregroundStyle(hearth.textSecondary)
                                .lineLimit(2)
                        }
                    }
                    .buttonStyle(.plain)
                    .accessibilityHint("Edits a pronunciation for this name")
                    Spacer()
                    Button { speak(name.name) } label: { Image(systemName: "speaker.wave.2") }
                        .buttonStyle(.borderless)
                        .accessibilityLabel("Preview \(name.name)")
                }
            }
        } header: {
            Text("Suggested names")
        } footer: {
            Text("Found on this device from words that stay capitalized mid-sentence. Tap a name to set how it is said.")
        }
        .listRowBackground(hearth.bgElevated)
    }

    private func speak(_ text: String) {
        preview.stopSpeaking(at: .immediate)
        let utterance = AVSpeechUtterance(string: text)
        if let voiceIdentifier { utterance.voice = AVSpeechSynthesisVoice(identifier: voiceIdentifier) }
        preview.speak(utterance)
    }

    private func reset() {
        spelling = ""
        replacement = ""
        matchCase = false
        editing = nil
    }
}
#endif
