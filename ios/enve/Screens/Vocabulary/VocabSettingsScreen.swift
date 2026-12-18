import SwiftUI
import UniformTypeIdentifiers

struct VocabSettingsScreen: View {
    @Environment(\.hearth) private var hearth
    @Environment(\.mantelInset) private var mantelInset

    @Environment(\.profileSession) private var profileSession
    @Environment(EnveEngine.self) private var engine
    @State private var prefs = UserPreferences.default
    @State private var export: VocabularyExport?
    @State private var exporting = false
    @State private var showingPacks = false
    @State private var exportFailed = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 28) {
                HStack(alignment: .top, spacing: 14) {
                    VocabBackGlyph()
                    VStack(alignment: .leading, spacing: 6) {
                        Overline("Vocabulary")
                        Text("Study settings")
                            .font(.hearthScreenTitle)
                            .foregroundStyle(hearth.text)
                            .accessibilityAddTraits(.isHeader)
                    }
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, 24)

                vocabCard {
                    Overline("While reading")
                    Toggle(
                        isOn: Binding(
                            get: { prefs.vocabAutoLogLookups },
                            set: {
                                prefs.vocabAutoLogLookups = $0
                                vocabPersist()
                            }
                        )
                    ) {
                        Text("Keep every lookup")
                            .font(.hearthBody)
                            .foregroundStyle(hearth.text)
                    }
                    .tint(hearth.ember)
                    Text("Save words automatically when you choose Define.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                    Toggle("Offline dictionary only", isOn: $prefs.vocabOfflineOnly)
                        .tint(hearth.ember)
                        .onChange(of: prefs.vocabOfflineOnly) { vocabPersist() }
                    Text("Use downloaded dictionaries for reader lookups and flashcards. When off, missing words may be sent to dictionaryapi.dev.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }

                vocabCard {
                    Overline("Daily review")

                    HStack(spacing: 12) {
                        Text("New words per day")
                            .font(.hearthBody)
                            .foregroundStyle(hearth.text)
                        Spacer()
                        Text("\(prefs.studyDailyNewLimit)")
                            .font(.hearthUI(15, weight: .semibold).monospacedDigit())
                            .foregroundStyle(hearth.textSecondary)
                        GlyphButton(systemImage: "minus", size: 44, glyphSize: 14, label: "Fewer new words") {
                            prefs.studyDailyNewLimit = max(0, prefs.studyDailyNewLimit - 5)
                            vocabPersist()
                        }
                        GlyphButton(systemImage: "plus", size: 44, glyphSize: 14, label: "More new words") {
                            prefs.studyDailyNewLimit = min(100, prefs.studyDailyNewLimit + 5)
                            vocabPersist()
                        }
                    }
                    Text("Review up to 20 cards at a time. Due words come first.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)

                    Toggle(
                        isOn: Binding(
                            get: { prefs.studyShowSentenceFirst },
                            set: {
                                prefs.studyShowSentenceFirst = $0
                                vocabPersist()
                            }
                        )
                    ) {
                        Text("Show the sentence first")
                            .font(.hearthBody)
                            .foregroundStyle(hearth.text)
                    }
                    .tint(hearth.ember)

                    Toggle(
                        isOn: Binding(
                            get: { prefs.studyShuffleQueue },
                            set: {
                                prefs.studyShuffleQueue = $0
                                vocabPersist()
                            }
                        )
                    ) {
                        Text("Shuffle the deck")
                            .font(.hearthBody)
                            .foregroundStyle(hearth.text)
                    }
                    .tint(hearth.ember)

                    Text("Recall the missing word in its sentence. Cards without a sentence show the word instead.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
                vocabCard {
                    Overline("Bilingual reading")
                    if ReaderTranslationSupport.current == .bilingual {
                        QuietButton(title: "Language packs", systemImage: "translate") {
                            showingPacks = true
                        }
                    }
                    Text(translationGuidance)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                vocabCard {
                    Overline("Export")
                    QuietButton(title: "Export for Anki", systemImage: "square.and.arrow.up") {
                        Task {
                            let snapshot = await engine.vocabulary.snapshot()
                            export = VocabularyExport(entries: snapshot.entries, titles: snapshot.booksById.mapValues { $0.title })
                            exporting = true
                        }
                    }
                    Text("Save a text file with definitions, sentences, notes and book titles.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
            }
            .padding(.top, 8)
            .padding(.bottom, mantelInset + 16)
        }
        .scrollIndicators(.hidden)
        .background(HearthBackground())
        .toolbar(.hidden, for: .navigationBar)
        .hearthInteractiveBack()
        .onAppear { prefs = (profileSession ?? .owner).preferences.loadPreferences() }
        .sheet(isPresented: $showingPacks) {
            if #available(iOS 18.0, *), ReaderTranslationSupport.current == .bilingual {
                LanguagePacks(defaults: (profileSession ?? .owner).defaults)
                    .enveEnvironment()
            }
        }
        .fileExporter(isPresented: $exporting, document: export, contentType: .plainText, defaultFilename: "Enve Vocabulary.txt") { result in
            if case .failure = result { exportFailed = true }
            export = nil
        }
        .alert("Couldn’t export vocabulary", isPresented: $exportFailed) {
            Button("OK", role: .cancel) {}
        }
    }

    private var translationGuidance: String {
        switch ReaderTranslationSupport.current {
        case .bilingual:
            "Download languages before reading offline. Open Bilingual reading from the reader’s More menu."
        case .selectionOnly:
            "Bilingual reading and language packs require iOS 18 or later. You can still select text in a book and choose More → Translate."
        case .unavailable:
            "Bilingual reading and language packs require iOS 18 or later."
        }
    }

    private func vocabCard<Content: View>(@ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            content()
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background {
            RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous)
                .fill(hearth.bgElevated)
                .overlay {
                    RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous)
                        .strokeBorder(hearth.hairline, lineWidth: 1)
                }
        }
        .padding(.horizontal, 24)
    }

    private func vocabPersist() {
        (profileSession ?? .owner).preferences.savePreferences(prefs)
    }
}
