#if os(iOS)
import SwiftUI

struct AdminStorytellerCollectionsScreen: View {
    let model: AdminStorytellerModel
    @Environment(\.hearth) private var hearth
    @State private var collections: [StorytellerAdminCollection] = []
    @State private var loading = false
    @State private var error: String?
    @State private var editor: Editor?
    @State private var deletion: StorytellerAdminCollection?

    private struct Editor: Identifiable {
        let id = UUID()
        var collection: StorytellerAdminCollection?
    }

    var body: some View {
        AdminSubScreen(overline: "Storyteller", title: "Collections") {
            if model.permissions?.canCreateCollections == true {
                QuietButton(title: "New collection", systemImage: "plus") { editor = Editor() }
                    .disabled(loading)
            }
            if loading {
                AdminLoadingRow("Loading collections…")
            } else if collections.isEmpty {
                AdminEmptyText("No collections are visible to this account.")
            } else {
                SourcesCard {
                    ForEach(collections) { collection in
                        HStack {
                            AdminLinkRow(
                                systemImage: collection.isPublic ? "globe" : "lock",
                                title: collection.name,
                                caption: [collection.visibility, collection.description].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · ")
                            ) {
                                AdminStorytellerBooksScreen(model: model, collection: collection)
                            }
                            if model.permissions?.canEditCollections == true {
                                Menu {
                                    Button("Edit", systemImage: "pencil") { editor = Editor(collection: collection) }
                                    Button("Delete", systemImage: "trash", role: .destructive) { deletion = collection }
                                } label: {
                                    Image(systemName: "ellipsis.circle")
                                        .font(.hearthUI(20))
                                        .foregroundStyle(hearth.textSecondary)
                                        .frame(width: 44, height: 44)
                                }
                                .accessibilityLabel("Actions for \(collection.name)")
                            }
                        }
                    }
                }
            }
        }
        .task { await load() }
        .refreshable { await load() }
        .sheet(item: $editor) { target in
            StorytellerCollectionEditor(model: model, collection: target.collection) { await load() }
                .enveEnvironment()
                .hearthPresentationBackground()
        }
        .alert("Delete collection?", isPresented: Binding(
            get: { deletion != nil }, set: { if !$0 { deletion = nil } }
        ), presenting: deletion) { collection in
            Button("Delete", role: .destructive) { Task { await delete(collection) } }
            Button("Cancel", role: .cancel) {}
        } message: { collection in
            Text("“\(collection.name)” will be removed for everyone. Books stay on the server, but readers may lose access to them.")
        }
        .adminMessageAlert(error: $error, success: .constant(nil))
    }

    private func load() async {
        guard !loading else { return }
        loading = true
        defer { loading = false }
        do {
            let access = try model.catalogAccess()
            collections = try await access.provider.adminCollections()
        } catch {
            guard !Task.isCancelled else { return }
            collections = []
            self.error = error.localizedDescription
        }
    }

    private func delete(_ collection: StorytellerAdminCollection) async {
        guard !loading else { return }
        loading = true
        defer { loading = false }
        do {
            let access = try model.catalogAccess()
            try await access.provider.deleteCollection(collection, account: access.account)
            collections.removeAll { $0.id == collection.id }
        } catch {
            if !Task.isCancelled { self.error = error.localizedDescription }
        }
    }
}

private struct StorytellerCollectionEditor: View {
    let model: AdminStorytellerModel
    let collection: StorytellerAdminCollection?
    let onSaved: () async -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth
    @State private var name: String
    @State private var details: String
    @State private var isPublic = false
    @State private var saving = false
    @State private var error: String?

    init(model: AdminStorytellerModel, collection: StorytellerAdminCollection?, onSaved: @escaping () async -> Void) {
        self.model = model
        self.collection = collection
        self.onSaved = onSaved
        _name = State(initialValue: collection?.name ?? "")
        _details = State(initialValue: collection?.description ?? "")
    }

    private var canSave: Bool {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, !saving else { return false }
        guard let collection else { return model.permissions?.canCreateCollections == true }
        return model.permissions?.canEditCollections == true && (trimmed != collection.name || details != (collection.description ?? ""))
    }

    var body: some View {
        AdminSheet(
            title: collection == nil ? "New collection" : "Edit collection",
            confirmTitle: collection == nil ? "Create" : "Save", confirmDisabled: !canSave
        ) {
            Task { await save() }
        } content: {
            SourcesField(label: "Name", text: $name, disabled: saving)
            SourcesField(label: "Description", text: $details, placeholder: "Optional", disabled: saving)
            if let collection {
                AdminInfoRow(label: "Access", value: collection.visibility)
                AdminEmptyText("Editing the name or description keeps the current access list.")
            } else {
                Toggle("Public collection", isOn: $isPublic)
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.text)
                    .tint(hearth.ember)
                AdminEmptyText(isPublic ? "All Storyteller users can see this collection." : "Only your account will have access.")
            }
            if saving { AdminLoadingRow("Saving collection…") }
            if let error { SourcesErrorText(message: error) }
        }
        .disabled(saving)
        .interactiveDismissDisabled(saving)
    }

    private func save() async {
        guard canSave else { return }
        saving = true
        defer { saving = false }
        do {
            let access = try model.catalogAccess()
            try await access.provider.saveCollection(collection, name: name, description: details, isPublic: isPublic, account: access.account)
            dismiss()
            await onSaved()
        } catch {
            if !Task.isCancelled { self.error = error.localizedDescription }
        }
    }
}
#endif
