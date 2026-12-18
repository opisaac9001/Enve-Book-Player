#if os(iOS)
import SwiftUI

struct StoryIndexScreen: View {
    let session: ProfileSession
    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var stories: [PortableStory] = []
    @State private var selected = ""
    @State private var revealAll = false
    @State private var terms: [StoryIndexTerm] = []
    @State private var search = ""
    @State private var kind = StoryIndexTerm.Kind.name
    @State private var error: String?
    @State private var loading = true
    @State private var speaking: StoryIndexTerm?
    @State private var replacement = ""
    @State private var confirmation: String?

    var body: some View {
        NavigationStack {
            List {
                if !stories.isEmpty {
                    Section {
                        Picker("Story", selection: $selected) {
                            ForEach(stories, id: \.id) { Text($0.title).tag($0.id) }
                        }
                        .onChange(of: selected) { _, _ in revealAll = false; confirmation = nil; terms = [] }
                        Toggle("Include unread text", isOn: $revealAll)
                            .onChange(of: revealAll) { _, _ in terms = [] }
                    } footer: {
                        Text("Only passages before your saved place are included by default. Names and places are inferred from context.")
                    }
                    let category = Picker("Category", selection: $kind) {
                        ForEach(StoryIndexTerm.Kind.allCases, id: \.self) { Text($0.rawValue).tag($0) }
                    }
                    if dynamicTypeSize.isAccessibilitySize {
                        category.pickerStyle(.menu)
                    } else {
                        category.pickerStyle(.segmented).listRowBackground(Color.clear)
                    }
                }
                if loading { ProgressView("Building index") }
                if let error { Label(error, systemImage: "exclamationmark.triangle").foregroundStyle(hearth.statusWarn) }
                if let confirmation { Label(confirmation, systemImage: "checkmark.circle") }
                if !loading && error == nil {
                    let matches = terms.filter { $0.kind == kind && (search.isEmpty || $0.word.localizedCaseInsensitiveContains(search)) }
                    if matches.isEmpty {
                        Text(stories.isEmpty ? "Import a story to build its index." : "No recurring matches here. Read further or include unread text.")
                    }
                    ForEach(matches) { term in
                        DisclosureGroup {
                            ForEach(term.references.indices, id: \.self) { i in
                                let reference = term.references[i]
                                VStack(alignment: .leading, spacing: 6) {
                                    Text((i == 0 ? "First appearance · " : "") + reference.chapter)
                                        .font(.hearthCaption)
                                        .foregroundStyle(hearth.textSecondary)
                                    Text(reference.excerpt).font(.hearthBody)
                                }
                                .textSelection(.enabled)
                                .accessibilityElement(children: .combine)
                            }
                            Button("Set pronunciation", systemImage: "waveform") { replacement = ""; speaking = term }
                        } label: {
                            HStack {
                                Text(term.word)
                                Spacer()
                                Text(term.count.formatted()).foregroundStyle(hearth.textSecondary)
                            }
                            .accessibilityElement(children: .ignore)
                            .accessibilityLabel(term.word)
                            .accessibilityValue(term.count == 1 ? "1 mention" : "\(term.count.formatted()) mentions")
                        }
                    }
                }
            }
            .scrollContentBackground(.hidden)
            .background(HearthBackground())
            .tint(hearth.ember)
            .navigationTitle("Story index")
            .hearthSearch(text: $search, prompt: "Find a name, place or term", aboveMantel: false)
            .toolbar { Button("Done") { dismiss() } }
            .onChange(of: confirmation) { _, text in
                if let text { AccessibilityNotification.Announcement(text).post() }
            }
            .onChange(of: error) { _, text in
                if let text { AccessibilityNotification.Announcement(text).post() }
            }
            .alert("Set pronunciation", isPresented: Binding(get: { speaking != nil }, set: { if !$0 { speaking = nil } }), presenting: speaking) { term in
                TextField("Spoken form", text: $replacement)
                Button("Save for this story") { save(term.word) }.disabled(replacement.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                Button("Cancel", role: .cancel) {}
            } message: { term in Text("How should Enve say “\(term.word)”?") }
            .task {
                do {
                    let bytes = try await StoryTransfer(session: session).export()
                    stories = try await Task.detached { try StoryArchiveCodec.decode(bytes).books }.value
                    if let first = stories.first { selected = first.id } else { loading = false }
                } catch { self.error = error.localizedDescription; loading = false }
            }
            .task(id: [selected, String(revealAll)]) {
                guard let story = stories.first(where: { $0.id == selected }) else { return }
                let full = revealAll
                loading = true
                error = nil
                let task = Task.detached(priority: .userInitiated) { try StoryIndex.terms(in: story, revealAll: full) }
                do {
                    let result = try await withTaskCancellationHandler { try await task.value } onCancel: { task.cancel() }
                    try Task.checkCancellation()
                    terms = result
                } catch is CancellationError { return } catch { self.error = error.localizedDescription }
                loading = false
            }
        }
    }

    private func save(_ word: String) {
        do {
            guard let entry = StoryBookTransferMap(storage: session.storage).load().first(where: { $0.storyID == selected }) else {
                throw StoryReaderTransferError.missingBook
            }
            let reader = StoryReaderTransfer(session: session)
            let old = try reader.rules(bookID: entry.bookID).first { $0.from == word }
            let rule = StoryRule(id: old?.id ?? UUID().uuidString.lowercased(), from: word,
                                 to: replacement.trimmingCharacters(in: .whitespacesAndNewlines), matchCase: true, enabled: true)
            try reader.saveRules([rule], bookID: entry.bookID)
            confirmation = "Saved the pronunciation for “\(word)”."
            error = nil
        } catch { self.error = error.localizedDescription }
    }
}
#endif
