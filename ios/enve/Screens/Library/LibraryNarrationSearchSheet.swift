#if os(iOS)
import SwiftUI

@MainActor @Observable
final class LibraryNarrationSearch {
    typealias Passage = EnveLibraryProvider.SpokenPassage
    typealias Phrase = EnveLibraryProvider.SpokenPhrase

    struct Source: Identifiable, Hashable {
        let id: UUID
        let name: String
    }

    struct Group: Identifiable {
        let source: Source
        var passages: [Passage] = []
        var next: Int64?
        var error: String?
        var isLoading = true
        var id: UUID { source.id }
    }

    static let passageLimit = 300

    private(set) var groups: [Group] = []
    private(set) var phrase: Phrase?
    private var searchID = UUID()
    private var tasks: [Task<Void, Never>] = []

    static func sources(in session: ProfileSession) -> [Source] {
        let connections = session.providerConnections.connections.filter {
            $0.type == .enveLibrary && $0.isConnected && !$0.isArchived
        }
        return connections.map { connection in
            let username = connection.username?.trimmingCharacters(in: .whitespaces) ?? ""
            let ambiguous = connections.contains { $0.id != connection.id && $0.name == connection.name }
            return Source(id: connection.id, name: ambiguous && !username.isEmpty ? "\(connection.name) · \(username)" : connection.name)
        }
    }

    static func message(for error: any Error) -> String {
        if case .unavailable? = error as? LibraryServiceProvider.FeatureError {
            return "This server doesn't offer narration search."
        }
        return error.localizedDescription
    }

    func search(_ phrase: Phrase, on sources: [Source], session: ProfileSession) {
        cancel()
        let id = UUID()
        searchID = id
        self.phrase = phrase
        groups = sources.map { Group(source: $0) }
        tasks = sources.map { source in
            Task { await load(source.id, after: nil, phrase: phrase, searchID: id, session: session) }
        }
    }

    // Also retries the first page after a failure.
    func loadMore(_ sourceID: UUID, session: ProfileSession) {
        guard let phrase, let index = groups.firstIndex(where: { $0.id == sourceID }), !groups[index].isLoading else { return }
        let group = groups[index]
        guard group.passages.isEmpty || group.next != nil else { return }
        groups[index].isLoading = true
        groups[index].error = nil
        let id = searchID
        tasks.append(Task { await load(sourceID, after: group.next, phrase: phrase, searchID: id, session: session) })
    }

    func cancel() {
        tasks.forEach { $0.cancel() }
        tasks = []
    }

    func playbackStart(for passage: Passage, from sourceID: UUID, session: ProfileSession) async throws -> (Book, TimeInterval) {
        guard let provider = session.providerConnections.provider(for: sourceID) as? EnveLibraryProvider else {
            throw ProviderError.unauthorized
        }
        guard let book = await session.bookStore.book(uniqueId: "\(sourceID)_\(passage.book)"),
            book.mediaType == .audiobook, (try? provider.playbackBookID(for: book)) == passage.book
        else {
            throw ProgressValidationError(message: "\u{201C}\(passage.title)\u{201D} isn't in the library on this device yet. Refresh sources, then try again.")
        }
        guard !book.hasEPUB3MediaOverlay else {
            throw ProgressValidationError(message: "\u{201C}\(passage.title)\u{201D} plays as read-aloud. Open it from the library instead.")
        }
        return (book, try await provider.spokenPassageStart(passage))
    }

    private func load(_ sourceID: UUID, after cursor: Int64?, phrase: Phrase, searchID: UUID, session: ProfileSession) async {
        let result: Result<EnveLibraryProvider.SpokenPassagePage, any Error>
        if let provider = session.providerConnections.provider(for: sourceID) as? EnveLibraryProvider {
            do {
                result = .success(try await provider.searchSpokenPassages(phrase, after: cursor))
            } catch {
                result = .failure(error)
            }
        } else {
            result = .failure(ProviderError.unauthorized)
        }
        guard !Task.isCancelled, searchID == self.searchID, !session.isRetired,
            let index = groups.firstIndex(where: { $0.id == sourceID })
        else { return }
        groups[index].isLoading = false
        switch result {
        case .success(let page):
            let known = Set(groups[index].passages.map(\.id))
            let room = Self.passageLimit - groups[index].passages.count
            groups[index].passages += page.items.filter { !known.contains($0.id) }.prefix(room)
            groups[index].next = groups[index].passages.count < Self.passageLimit ? page.next : nil
        case .failure(let error):
            groups[index].error = Self.message(for: error)
        }
    }
}

struct LibraryNarrationSearchSheet: View {
    let session: ProfileSession
    let open: (Book, TimeInterval) -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var search = LibraryNarrationSearch()
    @State private var sources: [LibraryNarrationSearch.Source] = []
    @State private var selected: Set<UUID> = []
    @State private var text = ""
    @State private var opening: String?
    @State private var openError: String?

    private var phrase: LibraryNarrationSearch.Phrase? { .init(text) }

    private var chosen: [LibraryNarrationSearch.Source] {
        sources.filter { selected.contains($0.id) }
    }

    var body: some View {
        NavigationStack {
            List {
                serversSection
                ForEach(search.groups) { groupSection($0) }
            }
            .scrollContentBackground(.hidden)
            .background(hearth.bg)
            .tint(hearth.ember)
            .navigationTitle("Search narration")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() } }
            .hearthSearch(text: $text, prompt: "A phrase you heard", aboveMantel: false, initiallyExpanded: true) { submit() }
            .onAppear {
                sources = LibraryNarrationSearch.sources(in: session)
                selected = Set(sources.map(\.id))
            }
            .onDisappear { search.cancel() }
            .alert(
                "Couldn't open this passage",
                isPresented: Binding(get: { openError != nil }, set: { if !$0 { openError = nil } })
            ) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(openError ?? "")
            }
        }
    }

    private var serversSection: some View {
        Section {
            if sources.isEmpty {
                Text("Connect an Enve Library server to search its narration.")
                    .foregroundStyle(hearth.textSecondary)
            }
            ForEach(sources) { source in
                Toggle(source.name, isOn: Binding(
                    get: { selected.contains(source.id) },
                    set: { if $0 { selected.insert(source.id) } else { selected.remove(source.id) } }
                ))
            }
            if !sources.isEmpty {
                Button(action: submit) {
                    Label(searchTitle, systemImage: "waveform")
                        .font(.hearthUI(15, weight: .semibold))
                        .lineLimit(2)
                }
                .disabled(phrase == nil || chosen.isEmpty)
                .accessibilityIdentifier("library-narration-search-submit")
            }
        } header: {
            Text("Servers")
        } footer: {
            Text(footerText)
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
        }
        .listRowBackground(hearth.bgElevated)
    }

    private var searchTitle: String {
        chosen.isEmpty ? "Choose a server" : "Search \(chosen.map(\.name).joined(separator: ", "))"
    }

    private var footerText: String {
        let privacy = "Nothing is sent until you search. Your phrase goes only to the servers chosen above, and each one searches only books your account there can open."
        guard phrase == nil, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return privacy }
        return "Use \(LibraryNarrationSearch.Phrase.maximumLength) characters or fewer. \(privacy)"
    }

    private func submit() {
        guard let phrase, !chosen.isEmpty, !session.isRetired else { return }
        PlatformHaptics.selection()
        search.search(phrase, on: chosen, session: session)
    }

    private func groupSection(_ group: LibraryNarrationSearch.Group) -> some View {
        Section {
            if group.passages.isEmpty && group.isLoading {
                HStack {
                    ProgressView()
                    Text("Searching narration")
                        .foregroundStyle(hearth.textSecondary)
                }
                .accessibilityElement(children: .combine)
            } else if group.passages.isEmpty && group.error == nil && group.next == nil {
                Text("No narration matches \u{201C}\(search.phrase?.text ?? "")\u{201D}.")
                    .foregroundStyle(hearth.textSecondary)
            }
            ForEach(group.passages) { passageRow($0, source: group.source) }
            if let error = group.error {
                VStack(alignment: .leading, spacing: 8) {
                    Text(error)
                        .font(.hearthUI(14))
                        .foregroundStyle(hearth.textSecondary)
                    Button("Try again") { search.loadMore(group.id, session: session) }
                }
            } else if group.next != nil {
                if group.isLoading {
                    ProgressView()
                        .frame(maxWidth: .infinity)
                        .accessibilityLabel("Loading more passages")
                } else {
                    Button("Load more") { search.loadMore(group.id, session: session) }
                }
            }
        } header: {
            Text(group.source.name)
        }
        .listRowBackground(hearth.bgElevated)
    }

    private func passageRow(_ passage: LibraryNarrationSearch.Passage, source: LibraryNarrationSearch.Source) -> some View {
        let key = "\(source.id.uuidString)-\(passage.id)"
        return Button {
            play(passage, from: source, key: key)
        } label: {
            VStack(alignment: .leading, spacing: 6) {
                Overline(passage.title)
                Text(passage.text)
                    .font(.hearthDisplay(16, weight: .regular))
                    .foregroundStyle(hearth.text)
                    .lineLimit(4)
                HStack(spacing: 8) {
                    Label(HearthFormat.clock(TimeInterval(passage.startMs) / 1000), systemImage: "headphones")
                    if opening == key { ProgressView() }
                }
                .font(.hearthCaption)
                .monospacedDigit()
                .foregroundStyle(hearth.textTertiary)
            }
        }
        .disabled(opening != nil)
        .accessibilityHint("Plays from this passage")
    }

    private func play(_ passage: LibraryNarrationSearch.Passage, from source: LibraryNarrationSearch.Source, key: String) {
        opening = key
        Task {
            defer { opening = nil }
            do {
                let (book, start) = try await search.playbackStart(for: passage, from: source.id, session: session)
                guard !session.isRetired else { return }
                open(book, start)
                dismiss()
            } catch is CancellationError {
            } catch {
                openError = LibraryNarrationSearch.message(for: error)
            }
        }
    }
}
#endif
