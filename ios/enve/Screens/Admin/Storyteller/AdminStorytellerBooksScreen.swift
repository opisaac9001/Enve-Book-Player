#if os(iOS)
import SwiftUI

struct AdminStorytellerBooksScreen: View {
    let model: AdminStorytellerModel
    let collection: StorytellerAdminCollection?
    @Environment(\.hearth) private var hearth
    @State private var books: [StorytellerManagementBook] = []
    @State private var search = ""
    @State private var limit = 50
    @State private var adding = false
    @State private var loading = false
    @State private var saving = false
    @State private var error: String?
    @State private var editing: StorytellerManagementBook?
    @State private var pending: StorytellerManagementBook?

    private var matches: [StorytellerManagementBook] {
        let query = search.trimmingCharacters(in: .whitespacesAndNewlines)
        return books.filter { book in
            if let collection, book.collectionIDs.contains(collection.id) == adding { return false }
            return query.isEmpty || book.searchText.localizedStandardContains(query)
        }
    }

    var body: some View {
        AdminSubScreen(overline: collection?.visibility ?? "Storyteller", title: collection?.name ?? "Book metadata") {
            if let collection {
                if let description = collection.description, !description.isEmpty {
                    Text(description).font(.hearthCaption).foregroundStyle(hearth.textSecondary)
                }
                if model.permissions?.canEditCollections == true {
                    Picker("Books", selection: $adding) {
                        Text("In collection").tag(false)
                        Text("Add books").tag(true)
                    }
                    .pickerStyle(.segmented)
                    .disabled(saving)
                }
            }
            if loading {
                AdminLoadingRow("Loading books…")
            } else {
                let results = matches
                if results.isEmpty {
                    AdminEmptyText(search.isEmpty && !adding ? "No books to show." : "No matching books.")
                } else {
                    SourcesCard {
                        ForEach(results.prefix(limit)) { book in
                            bookRow(book)
                        }
                    }
                    if results.count > limit {
                        QuietButton(title: "Show more", systemImage: "chevron.down") { limit += 50 }
                    }
                }
            }
        }
        .hearthSearch(text: $search, prompt: "Search Storyteller books", enabled: !loading)
        .onChange(of: search) { limit = 50 }
        .onChange(of: adding) { limit = 50 }
        .task { await load() }
        .refreshable { await load() }
        .sheet(item: $editing) { book in
            StorytellerBookEditor(model: model, book: book) { await load() }
                .enveEnvironment()
                .hearthPresentationBackground()
        }
        .alert(adding ? "Add book?" : "Remove book?", isPresented: Binding(
            get: { pending != nil }, set: { if !$0 { pending = nil } }
        ), presenting: pending) { book in
            Button(adding ? "Add" : "Remove", role: adding ? nil : .destructive) {
                Task { await setMembership(book, included: adding) }
            }
            Button("Cancel", role: .cancel) {}
        } message: { book in
            if let collection {
                Text(adding
                    ? "Readers with access to the \(collection.visibility.lowercased()) collection “\(collection.name)” may gain access to “\(book.title)”."
                    : "Readers may lose access to “\(book.title)” through “\(collection.name)”. The book stays on the server.")
            }
        }
        .adminMessageAlert(error: $error, success: .constant(nil))
    }

    private func bookRow(_ book: StorytellerManagementBook) -> some View {
        Button {
            if collection == nil { editing = book } else { pending = book }
        } label: {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(book.title)
                        .font(.hearthUI(15, weight: .medium))
                        .foregroundStyle(hearth.text)
                    if let author = book.author {
                        Text(author).font(.hearthCaption).foregroundStyle(hearth.textSecondary)
                    }
                }
                Spacer()
                if collection == nil || model.permissions?.canEditCollections == true {
                    Image(systemName: collection == nil ? "pencil" : adding ? "plus.circle" : "minus.circle")
                        .foregroundStyle(hearth.ember)
                        .accessibilityLabel(collection == nil ? "Edit metadata" : adding ? "Add to collection" : "Remove from collection")
                }
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .disabled(saving || (collection != nil && model.permissions?.canEditCollections != true))
    }

    private func load() async {
        guard !loading, !saving else { return }
        loading = true
        defer { loading = false }
        do {
            let access = try model.catalogAccess()
            books = try await access.provider.fetchStorytellerManagementBooks()
        } catch {
            guard !Task.isCancelled else { return }
            books = []
            self.error = error.localizedDescription
        }
    }

    private func setMembership(_ book: StorytellerManagementBook, included: Bool) async {
        guard let collection, !saving else { return }
        saving = true
        defer { saving = false }
        do {
            let access = try model.catalogAccess()
            try await access.provider.setMembership(of: book, in: collection, included: included, account: access.account)
            guard let index = books.firstIndex(where: { $0.id == book.id }) else { return }
            if included { books[index].collectionIDs.insert(collection.id) }
            else { books[index].collectionIDs.remove(collection.id) }
        } catch {
            if !Task.isCancelled { self.error = error.localizedDescription }
        }
    }
}

private struct StorytellerBookEditor: View {
    let model: AdminStorytellerModel
    let book: StorytellerManagementBook
    let onSaved: () async -> Void
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var original: StorytellerBookMetadata?
    @State private var draft: StorytellerBookMetadata?
    @State private var error: String?
    @State private var saving = false

    var body: some View {
        AdminSheet(
            title: "Edit book metadata", confirmTitle: saving ? "Saving…" : "Save",
            confirmDisabled: saving || draft == original || model.permissions?.canEditMetadata != true
        ) {
            Task { await save() }
        } content: {
            if draft != nil {
                AdminEmptyText("Changes apply to everyone on this server. Use a year or YYYY-MM-DD for dates.")
                ForEach(StorytellerBookMetadata.Field.allCases, id: \.self) { field in
                    let value = Binding(get: { draft?[field] ?? "" }, set: { draft?[field] = $0 })
                    if field == .description {
                        VStack(alignment: .leading, spacing: 6) {
                            Overline(field.label)
                            TextField("Optional", text: value, axis: .vertical)
                                .lineLimit(4...12)
                                .font(.hearthUI(15))
                                .foregroundStyle(hearth.text)
                                .padding(12)
                                .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 12))
                        }
                    } else {
                        SourcesField(label: field.label, text: value, placeholder: field == .title ? "Required" : "Optional")
                    }
                }
            } else if error == nil {
                AdminLoadingRow("Loading book details…")
            }
            if let error { SourcesErrorText(message: error) }
        }
        .disabled(saving)
        .interactiveDismissDisabled(saving)
        .task {
            guard original == nil else { return }
            do {
                let access = try model.catalogAccess()
                let metadata = try await access.provider.adminBookMetadata(id: book.id)
                original = metadata
                draft = metadata
            } catch {
                if !Task.isCancelled { self.error = error.localizedDescription }
            }
        }
    }

    private func save() async {
        guard let original, let draft, draft != original, !saving else { return }
        saving = true
        defer { saving = false }
        do {
            let access = try model.catalogAccess()
            try await access.provider.saveBookMetadata(draft, original: original, account: access.account)
            dismiss()
            await onSaved()
        } catch {
            if !Task.isCancelled { self.error = error.localizedDescription }
        }
    }
}
#endif
