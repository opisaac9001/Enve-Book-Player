#if os(iOS)
import SwiftUI

struct ReaderStudyCollectionsSheet: View {
    let item: ReaderStudyItem
    let store: ReaderStudyStore
    let onChange: () -> Void

    @Environment(\.hearth) private var hearth
    @State private var collections: [ReaderStudyCollection] = []
    @State private var newName = ""
    @State private var renaming: ReaderStudyCollection?
    @State private var renameText = ""
    @FocusState private var nameFocused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Collections")
                .padding(.horizontal, 24)
                .padding(.top, 26)
            Text("“\(item.passage.excerpt)”")
                .font(.hearthDisplay(15, weight: .regular))
                .foregroundStyle(hearth.textSecondary)
                .lineLimit(2)
                .padding(.horizontal, 24)
            HStack(spacing: 8) {
                TextField("", text: $newName, prompt: Text("New collection").font(.hearthDisplay(16, weight: .regular)))
                    .font(.hearthUI(16))
                    .foregroundStyle(hearth.text)
                    .focused($nameFocused)
                    .submitLabel(.done)
                    .onSubmit(create)
                    .padding(14)
                    .background {
                        HearthChromeBackground(shape: .rounded(Hearth.radiusCover), fill: hearth.bgElevated, stroke: hearth.hairline, tint: hearth.bgElevated)
                    }
                Button(action: create) {
                    Image(systemName: "plus.circle.fill")
                        .font(.hearthUI(24))
                        .foregroundStyle(hearth.ember)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressableStyle())
                .disabled(newName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .accessibilityLabel("Create collection and add this highlight")
            }
            .padding(.horizontal, 24)

            if collections.isEmpty {
                Text("Group highlights by theme, project or question. Collections can hold passages from any book.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textTertiary)
                    .padding(.horizontal, 24)
                Spacer()
            } else {
                List(collections) { collection in
                    row(collection)
                        .listRowBackground(Color.clear)
                        .listRowSeparatorTint(hearth.hairline)
                }
                .listStyle(.plain)
                .scrollContentBackground(.hidden)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(hearth.bg)
        .onAppear { collections = store.collections }
        .alert("Rename collection", isPresented: Binding(get: { renaming != nil }, set: { if !$0 { renaming = nil } })) {
            TextField("Name", text: $renameText)
            Button("Cancel", role: .cancel) {}
            Button("Rename") {
                if let renaming { store.rename(renaming.id, to: renameText) }
                refresh()
            }
        }
    }

    private func row(_ collection: ReaderStudyCollection) -> some View {
        let isMember = collection.contains(item.id)
        return Button {
            PlatformHaptics.selection()
            store.toggle(item.id, in: collection.id)
            refresh()
        } label: {
            HStack(spacing: 12) {
                Image(systemName: isMember ? "checkmark.circle.fill" : "circle")
                    .font(.hearthUI(18))
                    .foregroundStyle(isMember ? hearth.ember : hearth.textTertiary)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(collection.name)
                        .font(.hearthUI(16, weight: .medium))
                        .foregroundStyle(hearth.text)
                    Text(collection.passageIDs.count == 1 ? "1 highlight" : "\(collection.passageIDs.count) highlights")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textTertiary)
                }
                Spacer(minLength: 0)
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isMember ? .isSelected : [])
        .accessibilityHint(isMember ? "Removes this highlight from the collection" : "Adds this highlight to the collection")
        .contextMenu {
            Button {
                renameText = collection.name
                renaming = collection
            } label: { Label("Rename", systemImage: "pencil") }
        }
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            Button(role: .destructive) {
                store.deleteCollection(collection.id)
                refresh()
            } label: { Label("Delete collection", systemImage: "trash") }
        }
    }

    private func create() {
        guard let collection = store.createCollection(named: newName) else { return }
        store.toggle(item.id, in: collection.id)
        newName = ""
        nameFocused = false
        PlatformHaptics.impact(.light)
        refresh()
    }

    private func refresh() {
        collections = store.collections
        onChange()
    }
}
#endif
