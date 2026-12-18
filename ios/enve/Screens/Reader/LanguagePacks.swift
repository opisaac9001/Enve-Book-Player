#if os(iOS)
import SwiftUI
import Translation

@available(iOS 18.0, *)
struct LanguagePacks: View {
    private let defaults: UserDefaults

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase

    @State private var catalog = BilingualLanguageCatalog()
    @State private var source: Locale.Language?
    @State private var target: Locale.Language?
    @State private var state: PackState = .checking
    @State private var configuration: TranslationSession.Configuration?

    @State private var availability: [Locale.Language: LanguageAvailability.Status] = [:]

    init(defaults: UserDefaults, source: Locale.Language? = nil, target: Locale.Language? = nil) {
        self.defaults = defaults
        _source = State(initialValue: source)
        _target = State(initialValue: target ?? BilingualLanguages.storedTarget(in: defaults))
    }

    private enum PackState: Equatable {
        case idle
        case checking
        case installed
        case needsDownload
        case downloading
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
                ScrollViewReader { proxy in
                    ScrollView {
                        VStack(alignment: .leading, spacing: 20) {
                            pairCard.id("pair")
                            if let source, availability.values.contains(where: { $0 == .installed || $0 == .supported }) {
                                supportedCard(from: source, proxy: proxy)
                            }
                        }
                        .padding(.top, 10)
                        .padding(.bottom, 28)
                    }
                    .scrollIndicators(.hidden)
                }
            }
        }
        .hearthPresentationBackground()
        .presentationDetents([.large])
        .translationTask(configuration) { session in
            await runDownload(session)
        }
        .task {
            await catalog.load()
            canonicalize()
            await recheck()
        }
        .task(id: catalog.loaded ? source : nil) {
            availability.removeAll()
            await checkTargets()
        }
        .onChange(of: scenePhase) {
            guard scenePhase == .active else { return }
            Task {
                await catalog.load()
                await recheck()
                await checkTargets()
            }
        }
    }

    private var topBar: some View {
        HStack {
            Color.clear.frame(width: 44, height: 44)
            Spacer()
            Overline("Language Packs")
            Spacer()
            Button("Done") { dismiss() }
                .font(.hearthUI(15, weight: .semibold))
                .foregroundStyle(hearth.ember)
                .frame(minWidth: 44, minHeight: 44)
        }
        .padding(.horizontal, 20)
        .padding(.top, 8)
    }

    private var pairCard: some View {
        card {
            Overline("Translation Pair")
            LanguagePairControl(
                supported: catalog.supported,
                source: sourceBinding,
                target: targetBinding,
                detected: nil,
                swapDisabled: source == nil || target == nil,
                onSwap: swapPair
            )
            .disabled(state == .downloading)
            statusRow
            Text("Downloaded languages work offline. Remove them in iOS Settings.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    @ViewBuilder
    private var statusRow: some View {
        switch state {
        case .idle:
            caption("Choose a source and target language.")
        case .checking:
            progressRow("Checking availability…")
        case .installed:
            HStack(spacing: 8) {
                Image(systemName: "checkmark.circle.fill")
                    .foregroundStyle(hearth.statusOK)
                    .accessibilityHidden(true)
                Text("Installed and ready for offline translation.")
                    .font(.hearthBody)
                    .foregroundStyle(hearth.text)
            }
            .accessibilityElement(children: .combine)
        case .needsDownload:
            HStack(spacing: 12) {
                Text("Not downloaded yet.")
                    .font(.hearthBody)
                    .foregroundStyle(hearth.textSecondary)
                Spacer(minLength: 0)
                EmberButton(title: "Download", systemImage: "arrow.down.circle") { requestDownload() }
            }
        case .downloading:
            progressRow("Downloading…")
        case .samePair:
            caption("Pick two different languages.")
        case .unsupported:
            caption("This language pair is unavailable on this device.")
        case .unavailable:
            caption("Translation isn’t available on this device.")
        case .failed(let message):
            VStack(alignment: .leading, spacing: 8) {
                Text(message)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.statusError)
                    .fixedSize(horizontal: false, vertical: true)
                QuietButton(title: "Try again") { requestDownload() }
            }
        }
    }

    private func supportedCard(from source: Locale.Language, proxy: ScrollViewProxy) -> some View {
        card {
            Overline("From \(BilingualLanguages.name(of: source))")
            ForEach(catalog.supported, id: \.maximalIdentifier) { language in
                if availability[language] == .installed || availability[language] == .supported {
                    Button {
                        targetBinding.wrappedValue = language
                        proxy.scrollTo("pair", anchor: .top)
                    } label: {
                        HStack(spacing: 12) {
                            Text(BilingualLanguages.name(of: language))
                                .font(.hearthBody)
                                .foregroundStyle(hearth.text)
                            Spacer()
                            if availability[language] == .installed {
                                Image(systemName: "checkmark.circle.fill")
                                    .foregroundStyle(hearth.statusOK)
                                    .accessibilityLabel("Downloaded")
                            }
                            if language == target {
                                Image(systemName: "checkmark")
                                    .foregroundStyle(hearth.ember)
                                    .accessibilityLabel("Selected")
                            }
                        }
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .disabled(state == .downloading)
                }
            }
        }
    }

    private func checkTargets() async {
        guard catalog.loaded, let source else { return }
        for language in catalog.supported where language.languageCode != source.languageCode {
            let status = await catalog.status(from: source, to: language)
            guard source == self.source, !Task.isCancelled else { return }
            availability[language] = status
        }
    }

    private func caption(_ text: String) -> some View {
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

    private func card<Content: View>(@ViewBuilder content: () -> Content) -> some View {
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

    private var sourceBinding: Binding<Locale.Language?> {
        Binding(
            get: { source },
            set: { newValue in
                source = newValue
                Task { await recheck() }
            }
        )
    }

    private var targetBinding: Binding<Locale.Language?> {
        Binding(
            get: { target },
            set: { newValue in
                target = newValue
                BilingualLanguages.storeTarget(newValue, in: defaults)
                Task { await recheck() }
            }
        )
    }

    private func swapPair() {
        let oldSource = source
        source = target
        target = oldSource
        BilingualLanguages.storeTarget(target, in: defaults)
        Task { await recheck() }
    }

    private func canonicalize() {
        target = BilingualLanguages.match(target, in: catalog.supported) ?? target
        if source == nil {
            source = BilingualLanguages.match(Locale.current.language, in: catalog.supported)
                ?? catalog.supported.first { $0 != target }
        } else {
            source = BilingualLanguages.match(source, in: catalog.supported) ?? source
        }
        if target == nil || target?.languageCode == source?.languageCode {
            target = BilingualLanguages.suggestedTarget(for: source, in: catalog.supported)
        }
    }

    private func recheck() async {
        guard catalog.loaded else { return }
        guard state != .downloading else { return }
        guard !catalog.supported.isEmpty else {
            state = .unavailable
            return
        }
        guard let source, let target else {
            state = .idle
            return
        }
        guard source.languageCode != target.languageCode else {
            state = .samePair
            return
        }
        state = .checking
        let checked = (source, target)
        let status = await catalog.status(from: source, to: target)
        guard self.source == checked.0, self.target == checked.1 else { return }
        availability[target] = status
        switch status {
        case .installed:
            state = .installed
        case .supported:
            state = .needsDownload
        case .unsupported:
            state = .unsupported
        @unknown default:
            state = .unsupported
        }
    }

    private func requestDownload() {
        guard let source, let target else { return }
        state = .downloading
        if configuration?.source == source, configuration?.target == target {
            configuration?.invalidate()
        } else {
            configuration = TranslationSession.Configuration(source: source, target: target)
        }
    }

    private func runDownload(_ session: sending TranslationSession) async {
        guard state == .downloading else { return }
        do {
            try await session.prepareTranslation()
            state = .checking
            configuration = nil
            await recheck()
            await checkTargets()
        } catch is CancellationError {
            if state == .downloading { state = .needsDownload }
        } catch {
            if state == .downloading { state = .failed("Couldn’t download these languages. Check your connection and try again.") }
        }
    }
}
#endif
