import SwiftUI

struct FolderControls: View {
    let kind: RemoteCatalogFacet
    @Binding var options: FolderOptions
    @AppStorage private var saved: Data
    @State private var showing = false
    @Environment(\.hearth) private var hearth

    init(kind: RemoteCatalogFacet, options: Binding<FolderOptions>) {
        self.kind = kind
        _options = options
        _saved = AppStorage(wrappedValue: Data(), "library.folders." + kind.rawValue)
    }

    var body: some View {
        Button { showing = true } label: {
            Label(options.rules.first?.field.title ?? "Filter & Sort", systemImage: "slider.horizontal.3")
                .font(.hearthUI(15, weight: .semibold))
                .foregroundStyle(hearth.ember)
            if options.status != .all { Text(options.status.title).font(.hearthCaption) }
        }
        .frame(minHeight: 44)
        .accessibilityLabel("Filter & Sort")
        .onChange(of: saved, initial: true) { _, data in
            options = (try? JSONDecoder().decode(FolderOptions.self, from: data)) ?? FolderOptions()
        }
        .onChange(of: options) { _, next in
            if let data = try? JSONEncoder().encode(next) { saved = data }
        }
        .sheet(isPresented: $showing) {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    HStack {
                        Text("Filter & Sort").font(.hearthDisplay(26))
                        Spacer()
                        Button("Done") { showing = false }
                    }
                    Text("Saved for \(kind.rawValue) folders in this profile.")
                        .font(.hearthCaption).foregroundStyle(hearth.textSecondary)
                    Overline("Sort priority")
                    if options.rules.isEmpty {
                        Text(kind == .series ? "Series reading order" : "Default folder order").font(.hearthBody)
                    }
                    ForEach(Array(options.rules.enumerated()), id: \.element.field) { index, rule in
                        LibrarySortPriorityRow(
                            index: index, title: rule.field.title, selectedDirection: rule.direction,
                            canMoveUp: index > 0, canMoveDown: index + 1 < options.rules.count,
                            onDirection: { options.rules[index].direction = $0 },
                            onMoveUp: { options.rules.swapAt(index, index - 1) },
                            onMoveDown: { options.rules.swapAt(index, index + 1) },
                            onRemove: { options.rules.remove(at: index) }
                        )
                    }
                    Overline("Add sort")
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 142))]) {
                        ForEach(FolderOptions.Field.all.filter { field in !options.rules.contains { $0.field == field } }, id: \.self) { field in
                            LibraryControlPill(title: field.title, systemImage: "plus", isSelected: false) {
                                options.rules.append(.init(field: field, direction: field.direction))
                            }
                        }
                    }
                    Overline("Status")
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 132))]) {
                        ForEach(LibraryStatusFilter.allCases, id: \.self) { status in
                            LibraryControlPill(title: status.title, isSelected: options.status == status) { options.status = status }
                        }
                    }
                    Button("Reset folder settings") { options = FolderOptions() }
                }
                .padding(24)
            }
            .foregroundStyle(hearth.text)
            .tint(hearth.ember)
            .background(HearthBackground())
        }
    }
}
