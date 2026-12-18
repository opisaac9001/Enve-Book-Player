#if os(iOS)
import SwiftUI
import UniformTypeIdentifiers

private struct NotebookDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.plainText] }
    let text: String

    init(text: String) { self.text = text }

    init(configuration: ReadConfiguration) throws {
        text = String(decoding: configuration.file.regularFileContents ?? Data(), as: UTF8.self)
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: Data(text.utf8))
    }
}

struct StoryNotebookScreen: View {
    let session: ProfileSession
    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth

    private struct Entry: Identifiable {
        let id: String
        let title: String
        let chapter: String
        let quote: String
        let note: String
        let date: Date
    }

    @State private var entries: [Entry] = []
    @State private var tags: [String: String] = [:]
    @State private var search = ""
    @State private var loading = true
    @State private var editing: Entry?
    @State private var draft = ""
    @State private var document: NotebookDocument?
    @State private var error: String?
    private let tagsKey = "storyNotebookTags"

    private var results: [Entry] {
        if search.isEmpty { return entries }
        return entries.filter { entry in
            [entry.title, entry.chapter, entry.quote, entry.note, tags[entry.id] ?? ""]
                .contains { $0.localizedCaseInsensitiveContains(search) }
        }
    }

    var body: some View {
        NavigationStack {
            List {
                if loading { ProgressView("Loading notebook") }
                if let error { Label(error, systemImage: "exclamationmark.triangle").foregroundStyle(hearth.statusWarn) }
                if !loading && results.isEmpty { Text("No matching bookmarks or notes.").foregroundStyle(hearth.textSecondary) }
                ForEach(results) { entry in
                    VStack(alignment: .leading, spacing: 8) {
                        VStack(alignment: .leading, spacing: 8) {
                            Text(entry.title).font(.headline).foregroundStyle(hearth.text)
                            if !entry.chapter.isEmpty { Text(entry.chapter).font(.caption).foregroundStyle(hearth.textSecondary) }
                            if !entry.quote.isEmpty { Text(entry.quote).foregroundStyle(hearth.text).textSelection(.enabled) }
                            if !entry.note.isEmpty { Text(entry.note).foregroundStyle(hearth.textSecondary) }
                        }
                        .accessibilityElement(children: .combine)
                        Button(tags[entry.id] ?? "Add tags", systemImage: "tag") {
                            draft = tags[entry.id] ?? ""
                            editing = entry
                        }
                        .buttonStyle(.borderless)
                        .foregroundStyle(hearth.ember)
                        .frame(minHeight: 44)
                        .accessibilityHint(tags[entry.id] == nil ? "Adds tags on this device" : "Edits tags on this device")
                    }
                }
            }
            .scrollContentBackground(.hidden)
            .background(HearthBackground())
            .tint(hearth.ember)
            .navigationTitle("Notebook")
            .hearthSearch(text: $search, prompt: "Books, passages, notes or tags", aboveMantel: false)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } }
                ToolbarItem(placement: .primaryAction) {
                    Button("Export Markdown", systemImage: "square.and.arrow.up") { export() }
                        .labelStyle(.titleAndIcon)
                        .disabled(results.isEmpty)
                }
            }
            .alert("Tags on this device", isPresented: Binding(get: { editing != nil }, set: { if !$0 { editing = nil } }), presenting: editing) { entry in
                TextField("Tags", text: $draft)
                Button("Cancel", role: .cancel) {}
                Button("Save") {
                    let value = draft.trimmingCharacters(in: .whitespacesAndNewlines)
                    tags[entry.id] = value.isEmpty ? nil : value
                    session.defaults.set(tags, forKey: tagsKey)
                }
            }
            .fileExporter(isPresented: Binding(get: { document != nil }, set: { if !$0 { document = nil } }),
                          document: document, contentType: .plainText, defaultFilename: "Notebook.md") { result in
                if case .failure(let failure) = result { error = failure.localizedDescription }
            }
            .task { await load() }
        }
    }

    private func export() {
        let body = results.map { entry in
            let quote = entry.quote.isEmpty ? "" : "> " + entry.quote.replacingOccurrences(of: "\n", with: "\n> ")
            return ["## " + entry.title, entry.chapter, quote, entry.note, tags[entry.id] ?? ""]
                .filter { !$0.isEmpty }.joined(separator: "\n\n")
        }.joined(separator: "\n\n")
        document = NotebookDocument(text: "# Notebook\n\n" + body + "\n")
    }

    private func load() async {
        let store = session.bookStore
        tags = session.defaults.dictionary(forKey: tagsKey) as? [String: String] ?? [:]
        let marked = await store.bookmarkedBookStableIds()
        let ids = await store.readerArtifactBookStableIds().union(marked)
        let books = await store.booksByStableIds(ids)
        var rows: [String: Entry] = [:]
        for (id, book) in books {
            guard !Task.isCancelled, !session.isRetired else { return }
            var notes = await store.annotations(forBookStableId: id)
            var marks = await store.bookmarks(forBookStableId: id)
            notes += session.readerArtifacts.loadAnnotations(bookId: id)
            marks += session.readerArtifacts.loadBookmarks(bookId: id)
            for item in notes where !item.isRemotePlaceholder {
                let key = id + ":a:" + item.id
                if let current = rows[key], current.date >= item.updatedAt { continue }
                rows[key] = Entry(id: key, title: book.title, chapter: item.chapterTitle ?? "", quote: item.text,
                                  note: item.note ?? "", date: item.updatedAt)
            }
            for item in marks where !item.isRemotePlaceholder {
                let key = id + ":b:" + item.id
                if rows[key] != nil { continue }
                rows[key] = Entry(id: key, title: book.title, chapter: item.chapterTitle ?? "", quote: item.title,
                                  note: item.note ?? "", date: item.timestamp)
            }
        }
        entries = rows.values.sorted { $0.date > $1.date }
        loading = false
    }
}
#endif
