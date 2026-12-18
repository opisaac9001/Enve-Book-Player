#if os(iOS)
import NaturalLanguage
import SwiftUI
import Translation

@available(iOS 18.0, *)
struct BilingualReader: View {
    private let sourceLanguage: String?
    private let defaults: UserDefaults
    private let turn: (@MainActor (Bool) async -> BilingualPage?)?
    private let close: () -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var page: BilingualPage
    @State private var catalog = BilingualLanguageCatalog()
    @AppStorage private var sourceIdentifier: String?
    @State private var detectedSource: Locale.Language?
    @State private var target: Locale.Language?
    @State private var phase: Phase = .idle
    @State private var translations: [Int: String] = [:]
    @State private var configuration: TranslationSession.Configuration?
    @State private var sessionWantsDownload = false
    @State private var generation = 0
    @AppStorage private var showTranslations: Bool
    @State private var peeked: Set<Int> = []
    @State private var isTurning = false
    @State private var showPacks = false

    private static let topAnchor = "bilingual.top"

    init(
        initial: BilingualPage,
        bookID: String,
        sourceLanguage: String?,
        defaults: UserDefaults,
        turn: (@MainActor (Bool) async -> BilingualPage?)?,
        close: @escaping () -> Void
    ) {
        self.sourceLanguage = sourceLanguage
        self.defaults = defaults
        self.turn = turn
        self.close = close
        _page = State(initialValue: initial)
        _sourceIdentifier = AppStorage("bilingual.sourceLanguage.\(bookID)", store: defaults)
        _showTranslations = AppStorage(wrappedValue: true, "bilingual.showTranslations", store: defaults)
        _target = State(initialValue: BilingualLanguages.storedTarget(in: defaults))
    }

    private enum Phase: Equatable {
        case idle
        case checking
        case needsDownload
        case downloading
        case translating
        case translated
        case samePair
        case unsupported
        case unavailable
        case failed(String)
    }

    var body: some View {
        ZStack {
            hearth.bg.ignoresSafeArea()
            VStack(spacing: 0) {
                topBar
                pairBar
                statusArea
                content
                if turn != nil {
                    navigationBar
                }
            }
        }
        .hearthPresentationBackground()
        .translationTask(configuration) { session in
            await run(session)
        }
        .task {
            await catalog.load()
            target = BilingualLanguages.match(target, in: catalog.supported) ?? target
            detectSource()
            if target == nil || target?.languageCode == resolvedSource?.languageCode {
                target = BilingualLanguages.suggestedTarget(for: resolvedSource, in: catalog.supported)
            }
            await refreshPair(force: true)
        }
        .onChange(of: scenePhase) {
            guard scenePhase == .active else { return }
            Task {
                await catalog.load()
                await refreshPair()
            }
        }
        .sheet(isPresented: $showPacks, onDismiss: {
            if let saved = BilingualLanguages.match(BilingualLanguages.storedTarget(in: defaults), in: catalog.supported),
               saved != target, saved.languageCode != resolvedSource?.languageCode {
                target = saved
                pairChanged()
            } else {
                Task { await refreshPair() }
            }
        }) {
            LanguagePacks(defaults: defaults, source: resolvedSource, target: target)
                .enveEnvironment()
        }
    }

    private var topBar: some View {
        HStack {
            GlyphButton(systemImage: "xmark", label: "Close") { close() }
            Spacer()
            Overline("Bilingual reading")
            Spacer()
            GlyphButton(systemImage: "character.book.closed", label: "Language packs") { showPacks = true }
        }
        .padding(.horizontal, 20)
        .padding(.top, 8)
    }

    private var pairBar: some View {
        HStack(spacing: 10) {
            LanguagePairControl(
                supported: catalog.supported,
                source: sourceSelection,
                target: targetSelection,
                detected: autoSource,
                swapDisabled: resolvedSource == nil || target == nil,
                onSwap: swapLanguages
            )
            Spacer(minLength: 0)
            GlyphButton(
                systemImage: showTranslations ? "eye" : "eye.slash",
                size: 44,
                glyphSize: 16,
                label: showTranslations ? "Hide translations" : "Show translations"
            ) {
                if reduceMotion {
                    showTranslations.toggle()
                } else {
                    withAnimation(.smooth(duration: 0.25)) { showTranslations.toggle() }
                }
                peeked = []
            }
        }
        .padding(.horizontal, 20)
        .padding(.bottom, 4)
    }

    private var statusArea: some View {
        VStack(alignment: .leading, spacing: 6) {
            statusStrip
        }
        .padding(.horizontal, 24)
        .padding(.vertical, 4)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder
    private var statusStrip: some View {
        switch phase {
        case .idle:
            if target == nil {
                inlineNote("Choose a language to translate into.")
            } else if resolvedSource == nil, !page.sentences.isEmpty {
                inlineNote("Pick the source language to begin.")
            }
        case .translated:
            EmptyView()
        case .checking:
            progressRow("Checking languages…")
        case .translating:
            progressRow("Translating…")
        case .downloading:
            progressRow("Downloading language pack…")
        case .needsDownload:
            HStack(spacing: 12) {
                Text("Download \(pairNames) for offline use.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
                EmberButton(title: "Download", systemImage: "arrow.down.circle") { requestDownload() }
            }
        case .samePair:
            inlineNote("Pick two different languages to compare.")
        case .unsupported:
            inlineNote("Translation between \(pairNames) is unavailable on this device.")
        case .unavailable:
            inlineNote("Translation isn’t available on this device.")
        case .failed(let message):
            HStack(spacing: 12) {
                Text(message)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.statusError)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
                QuietButton(title: "Try again") { Task { await refreshPair(force: true) } }
            }
        }
    }

    private func inlineNote(_ text: String) -> some View {
        Text(text)
            .font(.hearthCaption)
            .foregroundStyle(hearth.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func progressRow(_ text: String) -> some View {
        HStack(spacing: 10) {
            ProgressView()
                .controlSize(.small)
                .tint(hearth.ember)
            Text(text)
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
        }
        .accessibilityElement(children: .combine)
    }

    private var content: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 22) {
                    Color.clear.frame(height: 1).id(Self.topAnchor)
                    if page.sentences.isEmpty {
                        emptyPage
                    } else {
                        ForEach(Array(page.sentences.enumerated()), id: \.offset) { index, sentence in
                            sentenceRow(index: index, sentence: sentence)
                        }
                    }
                }
                .padding(.horizontal, 24)
                .padding(.top, 12)
                .padding(.bottom, 24)
                .animation(reduceMotion ? nil : .smooth(duration: 0.25), value: showTranslations)
            }
            .scrollIndicators(.hidden)
            .onChange(of: page.id) {
                if reduceMotion {
                    proxy.scrollTo(Self.topAnchor, anchor: .top)
                } else {
                    withAnimation { proxy.scrollTo(Self.topAnchor, anchor: .top) }
                }
            }
        }
    }

    private var emptyPage: some View {
        VStack(spacing: 10) {
            Image(systemName: "doc.plaintext")
                .font(.hearthUI(34))
                .foregroundStyle(hearth.textTertiary)
                .accessibilityHidden(true)
            Text("No readable text on this page.")
                .font(.hearthBody)
                .foregroundStyle(hearth.textSecondary)
            if turn != nil {
                Text("Use the arrows to keep going.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textTertiary)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.top, 90)
    }

    private func sentenceRow(index: Int, sentence: String) -> some View {
        let translation = translations[index]
        let revealed = showTranslations || peeked.contains(index)
        let peekable = !showTranslations && translation != nil
        return Group {
            if sizeClass == .regular {
                HStack(alignment: .top, spacing: 24) {
                    sourceText(sentence)
                    translationColumn(translation, revealed: revealed)
                }
            } else {
                VStack(alignment: .leading, spacing: 6) {
                    sourceText(sentence)
                    translationColumn(translation, revealed: revealed)
                }
            }
        }
        .contentShape(Rectangle())
        .onTapGesture {
            guard peekable else { return }
            if reduceMotion {
                togglePeek(index)
            } else {
                withAnimation(.smooth(duration: 0.2)) { togglePeek(index) }
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityHint(peekable ? (revealed ? "Double tap to hide the translation." : "Double tap to show the translation.") : "")
    }

    private func togglePeek(_ index: Int) {
        if peeked.contains(index) {
            peeked.remove(index)
        } else {
            peeked.insert(index)
        }
    }

    private func sourceText(_ text: String) -> some View {
        let direction = BilingualLanguages.layoutDirection(of: resolvedSource)
        return Text(text)
            .font(.hearthDisplay(17, weight: .regular))
            .foregroundStyle(hearth.text)
            .lineSpacing(5)
            .multilineTextAlignment(.leading)
            .frame(maxWidth: .infinity, alignment: .leading)
            .environment(\.layoutDirection, direction)
            .textSelection(.enabled)
    }

    @ViewBuilder
    private func translationColumn(_ translation: String?, revealed: Bool) -> some View {
        let direction = BilingualLanguages.layoutDirection(of: target)
        if let translation {
            if revealed {
                Text(translation)
                    .font(.hearthUI(15))
                    .foregroundStyle(hearth.textSecondary)
                    .lineSpacing(4)
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .environment(\.layoutDirection, direction)
                    .textSelection(.enabled)
            } else {
                RoundedRectangle(cornerRadius: 3)
                    .fill(hearth.hairline)
                    .frame(width: 64, height: 6)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.vertical, 5)
                    .accessibilityLabel("Translation hidden")
            }
        } else if sizeClass == .regular {
            Color.clear
                .frame(maxWidth: .infinity, minHeight: 1)
        }
    }

    private var navigationBar: some View {
        HStack {
            GlyphButton(systemImage: "chevron.left", label: "Previous page") { turnPage(false) }
                .disabled(isTurning)
                .opacity(isTurning ? 0.4 : 1)
            Spacer()
            if isTurning {
                ProgressView().tint(hearth.ember)
            }
            Spacer()
            GlyphButton(systemImage: "chevron.right", label: "Next page") { turnPage(true) }
                .disabled(isTurning)
                .opacity(isTurning ? 0.4 : 1)
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 6)
    }

    private var metadataSource: Locale.Language? {
        guard let sourceLanguage, !sourceLanguage.isEmpty else { return nil }
        let raw = Locale.Language(identifier: sourceLanguage)
        return BilingualLanguages.match(raw, in: catalog.supported)
    }

    private var autoSource: Locale.Language? { metadataSource ?? detectedSource }

    private var sourceOverride: Locale.Language? {
        guard let sourceIdentifier else { return nil }
        let language = Locale.Language(identifier: sourceIdentifier)
        return BilingualLanguages.match(language, in: catalog.supported) ?? language
    }

    private var resolvedSource: Locale.Language? { sourceOverride ?? autoSource }

    private var pairNames: String {
        let source = resolvedSource.map(BilingualLanguages.name(of:)) ?? "the source language"
        let target = target.map(BilingualLanguages.name(of:)) ?? "the target language"
        return "\(source) and \(target)"
    }

    private var sourceSelection: Binding<Locale.Language?> {
        Binding(
            get: { sourceOverride },
            set: { newValue in
                sourceIdentifier = newValue?.maximalIdentifier
                pairChanged()
            }
        )
    }

    private var targetSelection: Binding<Locale.Language?> {
        Binding(
            get: { target },
            set: { newValue in
                target = newValue
                BilingualLanguages.storeTarget(newValue, in: defaults)
                pairChanged()
            }
        )
    }

    private func swapLanguages() {
        guard let source = resolvedSource, let oldTarget = target else { return }
        sourceIdentifier = oldTarget.maximalIdentifier
        target = source
        BilingualLanguages.storeTarget(source, in: defaults)
        pairChanged()
    }

    private func detectSource() {
        guard sourceOverride == nil, metadataSource == nil else { return }
        let sample = page.sentences.prefix(12).joined(separator: " ")
        guard !sample.isEmpty else {
            detectedSource = nil
            return
        }
        let recognizer = NLLanguageRecognizer()
        recognizer.processString(String(sample.prefix(600)))
        let detected = recognizer.dominantLanguage.map { Locale.Language(identifier: $0.rawValue) }
        detectedSource = BilingualLanguages.match(detected, in: catalog.supported) ?? detected
    }

    private func pairChanged() {
        generation += 1
        configuration = nil
        sessionWantsDownload = false
        translations = [:]
        peeked = []
        phase = .idle
        Task { await refreshPair(force: true) }
    }

    private func refreshPair(force: Bool = false) async {
        guard catalog.loaded else { return }
        guard !catalog.supported.isEmpty else {
            phase = .unavailable
            return
        }
        guard !page.sentences.isEmpty else {
            phase = .idle
            return
        }
        guard let source = resolvedSource, let target else {
            phase = .idle
            return
        }
        if source.languageCode == target.languageCode {
            phase = .samePair
            return
        }
        if !force, phase == .downloading || phase == .translating { return }
        let request = generation
        let alreadyTranslated = !force && phase == .translated
        phase = .checking
        let status = await catalog.status(from: source, to: target)
        guard request == generation, source == resolvedSource, target == self.target, !Task.isCancelled else { return }
        switch status {
        case .installed:
            if alreadyTranslated { phase = .translated } else { startTranslation() }
        case .supported:
            phase = .needsDownload
        case .unsupported:
            phase = .unsupported
        @unknown default:
            phase = .unsupported
        }
    }

    private func startTranslation() {
        generation += 1
        translations = [:]
        peeked = []
        sessionWantsDownload = false
        phase = .translating
        updateConfiguration()
    }

    private func requestDownload() {
        generation += 1
        sessionWantsDownload = true
        phase = .downloading
        updateConfiguration()
    }

    private func updateConfiguration() {
        if configuration?.source == resolvedSource, configuration?.target == target {
            configuration?.invalidate()
        } else {
            configuration = TranslationSession.Configuration(source: resolvedSource, target: target)
        }
    }

    private func run(_ session: sending TranslationSession) async {
        guard session.sourceLanguage?.languageCode == resolvedSource?.languageCode,
              session.targetLanguage?.languageCode == target?.languageCode, !Task.isCancelled else { return }
        let gen = generation
        let sentences = page.sentences
        do {
            if sessionWantsDownload {
                try await session.prepareTranslation()
                guard gen == generation else { return }
                sessionWantsDownload = false
                guard !sentences.isEmpty else {
                    phase = .idle
                    return
                }
                phase = .translating
            }
            guard phase == .translating, gen == generation, !sentences.isEmpty else { return }
            let resolved = try await Self.translate(sentences, using: session)
            guard gen == generation else { return }
            translations = resolved
            phase = .translated
        } catch is CancellationError {
            guard gen == generation else { return }
            sessionWantsDownload = false
            phase = phase == .downloading ? .needsDownload : .failed("Translation was interrupted.")
        } catch {
            guard gen == generation else { return }
            sessionWantsDownload = false
            phase = .failed("Couldn’t translate this page. Check your language packs and try again.")
        }
    }

    @concurrent
    private static func translate(_ sentences: [String], using session: sending TranslationSession) async throws -> [Int: String] {
        let requests = sentences.enumerated().map { index, sentence in
            TranslationSession.Request(sourceText: sentence, clientIdentifier: String(index))
        }
        let responses = try await session.translations(from: requests)
        var resolved: [Int: String] = [:]
        for response in responses {
            guard let identifier = response.clientIdentifier, let index = Int(identifier) else { continue }
            resolved[index] = response.targetText
        }
        return resolved
    }

    private func turnPage(_ forward: Bool) {
        guard let turn, !isTurning else { return }
        isTurning = true
        Task {
            let next = await turn(forward)
            isTurning = false
            guard let next, next != page else { return }
            PlatformHaptics.impact(.light)
            apply(next)
        }
    }

    private func apply(_ next: BilingualPage) {
        generation += 1
        configuration = nil
        sessionWantsDownload = false
        page = next
        translations = [:]
        peeked = []
        phase = .idle
        detectSource()
        Task { await refreshPair(force: true) }
    }
}
#endif
