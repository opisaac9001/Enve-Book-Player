import SwiftUI
import UIKit

struct ReaderDefineSheet: View {
    let term: String
    let vocabEntry: VocabEntry?
    let initiallySaved: Bool
    var offlineOnly = false
    var librarianAllowed = false
    let onSaveWord: (VocabEntry) -> Void
    var onSaveCard: ((VocabEntry, String?, Bool) async throws -> Void)?

    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var reopened: String?
    @State private var phase: ReaderDefinePhase = .loading
    @State private var savedWord = false
    @State private var dictionaryExpanded = true
    @State private var likelyMeaning: String?
    @State private var savedGloss: String?
    @State private var explainPhase: ReaderExplainPhase = .idle
    @State private var explainTask: Task<Void, Never>?
    @State private var consentServer: URL?
    @State private var saving = false
    @State private var saveFailed = false
    @State private var systemDictionaryVisible = false
    @State private var localDictionaryHit = false

    private var activeTerm: String { reopened ?? term }
    private var activeEntry: VocabEntry? { reopened == nil ? vocabEntry : nil }

    var body: some View {
        Group {
            if let entry = activeEntry, onSaveCard != nil, hasSentenceContext {
                contextualLookup(entry)
            } else {
                dictionaryLookup
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(hearth.bg)
        .hearthPresentationBackground()
        .sheet(isPresented: $systemDictionaryVisible) {
            ReaderSystemDictionaryView(term: activeTerm)
                .enveEnvironment()
        }
        .onAppear { savedWord = initiallySaved }
        .onDisappear { explainTask?.cancel() }
        .task(id: activeTerm) { await resolve() }
        .alert(
            "Use your AI server?",
            isPresented: Binding(
                get: { consentServer != nil },
                set: { if !$0 { consentServer = nil } }
            ),
            presenting: consentServer
        ) { server in
            Button("Send") { startExplanation(approvedServer: server) }
            Button("Cancel", role: .cancel) {}
        } message: { server in
            Text("Enve will send “\(activeTerm)” and its sentence to \(server.absoluteString) for this explanation.")
        }
    }

    private var dictionaryLookup: some View {
        VStack(spacing: 0) {
            if reopened != nil {
                returnButton
                    .padding(.horizontal, 24)
                    .padding(.top, 14)
            }
            switch phase {
            case .loading:
                Spacer()
                ProgressView()
                    .tint(hearth.ember)
                Spacer()
            case .definition(let text):
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        Text(activeTerm)
                            .font(.hearthDisplay(26, weight: .semibold))
                            .foregroundStyle(hearth.text)
                            .accessibilityAddTraits(.isHeader)
                        Text(text)
                            .font(.hearthDisplay(16, weight: .regular))
                            .foregroundStyle(hearth.text)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 24)
                    .padding(.top, 26)
                    .padding(.bottom, 20)
                }
                .scrollIndicators(.hidden)
            case .systemDictionary:
                ReaderSystemDictionaryView(term: activeTerm)
                    .id(activeTerm)
                    .ignoresSafeArea(edges: .bottom)
            case .unavailable:
                Spacer()
                VStack(spacing: 12) {
                    Image(systemName: "character.book.closed")
                        .font(.hearthUI(30))
                        .foregroundStyle(hearth.textSecondary)
                    Text("No definition found for “\(activeTerm)”.")
                        .font(.hearthDisplay(16, weight: .regular))
                        .foregroundStyle(hearth.textSecondary)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 36)
                }
                Spacer()
            }

            if let activeEntry, phase != .loading {
                VStack(alignment: .leading, spacing: 4) {
                    if hasSentenceContext {
                        Text(activeEntry.sentence)
                            .font(.hearthDisplay(16, weight: .regular))
                            .foregroundStyle(hearth.textSecondary)
                            .lineLimit(3)
                    }
                    WordListeningControls(word: activeTerm, sentence: activeEntry.sentence, language: activeEntry.sourceLanguage)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 24)
                .padding(.top, 10)
                HStack {
                    if savedWord {
                        Text("Kept in your vocabulary.")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                    } else {
                        QuietButton(title: "Save word", systemImage: "text.book.closed") {
                            var saved = activeEntry
                            if case .definition(let text) = phase { saved.definitionSnapshot = text }
                            onSaveWord(saved)
                            savedWord = true
                            PlatformHaptics.impact(.light)
                        }
                    }
                    Spacer()
                }
                .padding(.horizontal, 24)
                .padding(.vertical, 14)
            }
            if phase != .loading {
                wordDetails
                    .padding(.horizontal, 24)
                    .padding(.bottom, 14)
            }
        }
    }

    private var returnButton: some View {
        Button { reopen(nil) } label: {
            Label("Back to “\(term)”", systemImage: "arrow.uturn.backward")
                .font(.hearthUI(13, weight: .medium))
                .foregroundStyle(hearth.ember)
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .accessibilityHint("Returns to the word you selected in the book")
    }

    private var wordDetails: some View {
        ReaderWordLookupDetails(
            term: activeTerm,
            language: vocabEntry?.sourceLanguage,
            usedLocalDictionary: localDictionaryHit,
            onReopen: { reopen($0) }
        )
    }

    private func contextualLookup(_ entry: VocabEntry) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text(activeTerm)
                    .font(.hearthDisplay(26, weight: .semibold))
                    .accessibilityAddTraits(.isHeader)
                Text(entry.sentence)
                    .font(.hearthDisplay(17, weight: .regular))
                    .foregroundStyle(hearth.textSecondary)
                meaningSection
                if saveFailed {
                    Text("Couldn’t save the meaning. Try again.")
                        .font(.hearthCaption)
                }
                switch phase {
                case .loading:
                    ProgressView("Looking up…")
                case .definition(let text):
                    DisclosureGroup("Dictionary meanings", isExpanded: $dictionaryExpanded) {
                        Text(text)
                            .textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.top, 6)
                    }
                    .tint(hearth.ember)
                case .systemDictionary:
                    QuietButton(title: "Open system dictionary", systemImage: "character.book.closed") {
                        systemDictionaryVisible = true
                    }
                case .unavailable:
                    Text("No dictionary entry found.")
                        .foregroundStyle(hearth.textSecondary)
                }
                WordListeningControls(word: activeTerm, sentence: entry.sentence, language: entry.sourceLanguage)
                if savedWord && savedGloss == nil {
                    Text("Kept in your vocabulary.")
                        .font(.hearthCaption)
                } else if !savedWord && likelyMeaning == nil && !showingExplanation && phase != .loading {
                    QuietButton(title: "Save word", systemImage: "text.book.closed") {
                        let text: String? = if case .definition(let value) = phase { value } else { nil }
                        saveGloss(text, isMeaning: false)
                    }
                    .disabled(saving)
                }
                wordDetails
            }
            .font(.hearthBody)
            .foregroundStyle(hearth.text)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(24)
        }
    }

    private var hasSentenceContext: Bool {
        guard let activeEntry else { return false }
        return ContextualDefinition.excerpt(term: activeTerm, sentence: activeEntry.sentence) != nil
    }

    private var showingExplanation: Bool {
        if case .explained = explainPhase { return true }
        return false
    }

    private var canExplain: Bool {
        librarianAllowed && (!offlineOnly || BookIntelligenceSettingsStore.shared.activeBackend.keepsDataOnDevice) && hasSentenceContext
    }

    @ViewBuilder
    private var meaningSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            if let likelyMeaning, !showingExplanation {
                glossBlock(title: "Likely meaning", gloss: likelyMeaning)
            }
            if canExplain {
                switch explainPhase {
                case .idle:
                    QuietButton(title: "Explain in context", systemImage: "sparkles") { requestExplanation() }
                case .loading:
                    HStack(spacing: 8) {
                        ProgressView()
                            .tint(hearth.ember)
                        Text("Asking the Librarian…")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                    }
                    .accessibilityElement(children: .combine)
                case .explained(let text):
                    glossBlock(title: "In this sentence", gloss: text)
                case .failed(let message):
                    VStack(alignment: .leading, spacing: 6) {
                        Text(message)
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                        QuietButton(title: "Try again", systemImage: "arrow.clockwise") { requestExplanation() }
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func glossBlock(title: String, gloss: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title)
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
            Text(gloss)
                .font(.hearthDisplay(16, weight: .regular))
                .foregroundStyle(hearth.text)
                .fixedSize(horizontal: false, vertical: true)
            if savedGloss == gloss {
                Text("Meaning saved.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            } else {
                QuietButton(title: "Save meaning", systemImage: "text.book.closed") { saveGloss(gloss, isMeaning: true) }
                    .disabled(saving)
            }
        }
    }

    // Recent terms resolve in this sheet; returning to the selected word restores its saved state.
    private func reopen(_ recent: String?) {
        let target = recent.flatMap { $0.caseInsensitiveCompare(term) == .orderedSame ? nil : $0 }
        guard target != reopened else { return }
        explainTask?.cancel()
        explainPhase = .idle
        savedGloss = nil
        saveFailed = false
        withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.2)) {
            reopened = target
            savedWord = target == nil && initiallySaved
        }
        PlatformHaptics.selection()
    }

    private func requestExplanation() {
        let settings = BookIntelligenceSettingsStore.shared
        let backend = settings.activeBackend
        if offlineOnly && !backend.keepsDataOnDevice { return }
        if let message = backend.availabilityMessage() {
            explainPhase = .failed(message)
        } else if backend.keepsDataOnDevice {
            startExplanation(approvedServer: nil)
        } else if let server = settings.librarianServerBaseURL {
            consentServer = server
        }
    }

    private func startExplanation(approvedServer: URL?) {
        guard let sentence = activeEntry?.sentence else { return }
        let word = activeTerm
        explainPhase = .loading
        explainTask?.cancel()
        explainTask = Task {
            do {
                let text = try await VocabExplanationService.explain(
                    word: word, sentence: sentence, approvedServer: approvedServer
                )
                guard !Task.isCancelled else { return }
                explainPhase = .explained(text)
            } catch is CancellationError {
            } catch {
                guard !Task.isCancelled else { return }
                explainPhase = .failed(error.localizedDescription)
            }
        }
    }

    private func saveGloss(_ gloss: String?, isMeaning: Bool) {
        guard let activeEntry, let onSaveCard, !saving else { return }
        saving = true
        saveFailed = false
        Task {
            defer { saving = false }
            do {
                try await onSaveCard(activeEntry, gloss, savedWord)
                savedWord = true
                if isMeaning { savedGloss = gloss }
                PlatformHaptics.impact(.light)
            } catch {
                saveFailed = true
            }
        }
    }

    private func resolve() async {
        phase = .loading
        likelyMeaning = nil
        let trimmed = activeTerm.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            phase = .unavailable
            return
        }

        localDictionaryHit = false
        if let text = await DefinitionLookupService.shared.offlineDefinition(for: trimmed) {
            localDictionaryHit = true
            phase = .definition(text)
        } else if UIReferenceLibraryViewController.dictionaryHasDefinition(forTerm: trimmed) {
            phase = .systemDictionary
        } else if !offlineOnly, let definition = await DefinitionLookupService.shared.readerDefinition(for: trimmed, language: vocabEntry?.sourceLanguage) {
            phase = .definition(definition)
        } else {
            phase = .unavailable
        }

        guard onSaveCard != nil, let activeEntry, hasSentenceContext else { return }
        let dictionaryText: String? = if case .definition(let text) = phase { text } else { nil }
        likelyMeaning = ContextualDefinition.suggest(term: trimmed, sentence: activeEntry.sentence, definition: dictionaryText)
        dictionaryExpanded = likelyMeaning == nil
    }
}

private struct ReaderWordLookupDetails: View {
    let term: String
    let language: String?
    let usedLocalDictionary: Bool
    let onReopen: (String) -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.profileSession) private var profileSession
    @ObservedObject private var dictionaries = InstalledDictionariesStore.shared
    @State private var recent: [String] = []
    @State private var translationText: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Label(dictionarySummary, systemImage: "character.book.closed")
                if let languageName {
                    Label("Book language: \(languageName)", systemImage: "globe")
                }
            }
            .font(.hearthCaption)
            .foregroundStyle(hearth.textSecondary)
            .accessibilityElement(children: .combine)

            if ReaderTranslationSupport.current != .unavailable {
                QuietButton(title: "Translate", systemImage: "translate") { translationText = term }
            }

            if !recent.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Text("Recent lookups")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                            .accessibilityAddTraits(.isHeader)
                        Spacer()
                        Button("Clear") {
                            history?.clear()
                            recent = []
                        }
                        .font(.hearthCaption)
                        .tint(hearth.ember)
                        .frame(minHeight: 44)
                        .accessibilityLabel("Clear recent lookups")
                    }
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(recent, id: \.self) { word in
                                HearthChip(title: word, isSelected: false) { onReopen(word) }
                                    .accessibilityHint("Looks up \(word) here")
                            }
                        }
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .modifier(ReaderTranslationPresenter(text: $translationText))
        .task(id: term) {
            guard let history else { return }
            let current = term.trimmingCharacters(in: .whitespacesAndNewlines)
            recent = history.record(term).filter { $0.caseInsensitiveCompare(current) != .orderedSame }
        }
    }

    private var history: ReaderWordHistory? {
        profileSession.map { ReaderWordHistory(defaults: $0.defaults) }
    }

    private var dictionarySummary: String {
        let names = dictionaries.dictionaries.map(\.displayName)
        if names.isEmpty { return "No local dictionary installed" }
        let list = ListFormatter.localizedString(byJoining: names)
        return usedLocalDictionary ? "From \(list)" : "Local: \(list)"
    }

    private var languageName: String? {
        guard let language, !language.isEmpty else { return nil }
        let code = Locale.Language(identifier: language).languageCode?.identifier ?? language
        return Locale.current.localizedString(forLanguageCode: code)
    }
}

private enum ReaderDefinePhase: Equatable {
    case loading
    case definition(String)
    case systemDictionary
    case unavailable
}

private enum ReaderExplainPhase: Equatable {
    case idle
    case loading
    case explained(String)
    case failed(String)
}

private struct ReaderSystemDictionaryView: UIViewControllerRepresentable {
    let term: String

    func makeUIViewController(context: Context) -> UIReferenceLibraryViewController {
        UIReferenceLibraryViewController(term: term)
    }

    func updateUIViewController(_ uiViewController: UIReferenceLibraryViewController, context: Context) {}
}
