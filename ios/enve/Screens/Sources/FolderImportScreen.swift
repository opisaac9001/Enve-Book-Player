import SwiftUI

struct FolderImportSelection: Identifiable {
    let id = UUID()
    let url: URL
}

struct FolderImportScreen: View {
    let folderURL: URL
    let onFinished: (Int) -> Void

    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private enum Phase {
        case scanning, preview, importing, review, saving
    }

    @State private var phase = Phase.scanning
    @State private var access: FolderImportAccess?
    @State private var profileID: String?
    @State private var plan: FolderImportPlan?
    @State private var includeDuplicates = false
    @State private var importedShelves: [(name: String, books: [Book])] = []
    @State private var renamedTitles: [String] = []
    @State private var error: String?

    private var selectedItems: [FolderImportPlan.Item] {
        (plan?.items ?? []).filter { includeDuplicates || !$0.isDuplicate }
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    VStack(alignment: .leading, spacing: 4) {
                        Overline("Folder to shelves")
                        Text(plan?.rootName ?? folderURL.lastPathComponent)
                            .font(.hearthDisplay(26))
                            .foregroundStyle(hearth.text)
                    }
                    content
                    if let error { SourcesErrorText(message: error) }
                }
                .padding(24)
                .animation(reduceMotion ? nil : .easeInOut(duration: 0.2), value: phase)
            }
            .scrollIndicators(.hidden)
            .background(HearthBackground())
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(phase == .review ? "Skip shelves" : "Cancel") { finish() }
                        .foregroundStyle(hearth.textSecondary)
                        .disabled(phase == .importing || phase == .saving)
                }
            }
            .interactiveDismissDisabled(phase != .preview && phase != .scanning)
        }
        .task { await scan() }
        .onDisappear { access?.end() }
    }

    @ViewBuilder
    private var content: some View {
        switch phase {
        case .scanning:
            progress("Looking through the folder…")
        case .importing:
            progress("Bringing your books in…")
        case .saving:
            progress("Saving shelves…")
        case .preview:
            if let plan { preview(plan) }
        case .review:
            review
        }
    }

    private func progress(_ text: String) -> some View {
        HStack(spacing: 8) {
            ProgressView().tint(hearth.ember)
            Text(text)
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
        }
        .accessibilityElement(children: .combine)
    }

    @ViewBuilder
    private func preview(_ plan: FolderImportPlan) -> some View {
        Text("\(selectedItems.count) book\(selectedItems.count == 1 ? "" : "s") on \(plan.shelves.count) shelf\(plan.shelves.count == 1 ? "" : "s")")
            .font(.hearthBody)
            .foregroundStyle(hearth.textSecondary)

        ForEach(plan.shelves) { shelf in
            SourcesCard {
                Label(shelf.name, systemImage: "books.vertical")
                    .font(.hearthBody.weight(.semibold))
                    .foregroundStyle(hearth.text)
                ForEach(shelf.items) { item in
                    row(
                        item.title,
                        glyph: item.kind == .audiobook ? "headphones" : "book",
                        note: note(for: item),
                        dimmed: item.isDuplicate && !includeDuplicates
                    )
                }
            }
        }

        if !plan.duplicates.isEmpty {
            Toggle("Import duplicates anyway", isOn: $includeDuplicates)
                .font(.hearthBody)
                .foregroundStyle(hearth.text)
                .tint(hearth.ember)
        }

        if !plan.skipped.isEmpty {
            SourcesCard {
                Overline("Skipped files")
                ForEach(plan.skipped) { file in
                    row(file.relativePath, glyph: "doc.badge.ellipsis", note: reason(file.reason), dimmed: true)
                }
            }
        }

        Button {
            Task { await runImport() }
        } label: {
            Text("Import \(selectedItems.count) book\(selectedItems.count == 1 ? "" : "s")")
                .font(.hearthBody.weight(.semibold))
                .frame(maxWidth: .infinity)
                .padding(.vertical, 14)
                .foregroundStyle(hearth.text)
                .background(hearth.ember.opacity(0.22), in: Capsule())
        }
        .buttonStyle(PressableStyle())
        .disabled(selectedItems.isEmpty)
    }

    @ViewBuilder
    private var review: some View {
        let total = importedShelves.reduce(0) { $0 + $1.books.count }
        Text("\(total) book\(total == 1 ? "" : "s") brought in. Save them to these shelves?")
            .font(.hearthBody)
            .foregroundStyle(hearth.textSecondary)

        SourcesCard {
            ForEach(importedShelves, id: \.name) { shelf in
                row(shelf.name, glyph: "books.vertical", note: "\(shelf.books.count) book\(shelf.books.count == 1 ? "" : "s")", dimmed: false)
            }
        }

        if !renamedTitles.isEmpty {
            SourcesCard {
                Overline("Titles changed by metadata")
                ForEach(renamedTitles, id: \.self) { title in
                    row(title, glyph: "character.cursor.ibeam", note: nil, dimmed: false)
                }
            }
        }

        Button {
            Task { await saveShelves() }
        } label: {
            Text("Save shelves")
                .font(.hearthBody.weight(.semibold))
                .frame(maxWidth: .infinity)
                .padding(.vertical, 14)
                .foregroundStyle(hearth.text)
                .background(hearth.ember.opacity(0.22), in: Capsule())
        }
        .buttonStyle(PressableStyle())
        .disabled(total == 0)
    }

    private func row(_ title: String, glyph: String, note: String?, dimmed: Bool) -> some View {
        HStack(spacing: 12) {
            Image(systemName: glyph)
                .font(.hearthUI(14))
                .foregroundStyle(dimmed ? hearth.textTertiary : hearth.ember)
                .frame(width: 24)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.hearthBody)
                    .foregroundStyle(dimmed ? hearth.textSecondary : hearth.text)
                if let note {
                    Text(note)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }
            }
            Spacer(minLength: 0)
        }
        .accessibilityElement(children: .combine)
    }

    private func note(for item: FolderImportPlan.Item) -> String? {
        var parts: [String] = []
        if item.discs > 1 {
            parts.append("\(item.discs) discs, \(item.relativeFiles.count) files combined")
        }
        if item.isDuplicate {
            parts.append(includeDuplicates ? "Duplicate, importing anyway" : "Duplicate, skipped")
        }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private func reason(_ reason: FolderImportPlan.Skipped.Reason) -> String {
        switch reason {
        case .unsupported: "Not an audiobook or ebook"
        case .notDownloaded: "Not downloaded from iCloud"
        case .archive: "Archives are imported one at a time"
        }
    }

    private var isSameProfile: Bool {
        profileID == ProfileSwitchCoordinator.shared.activeProfile.id
    }

    private func scan() async {
        guard access == nil else { return }
        let access = FolderImportAccess(root: folderURL)
        self.access = access
        profileID = ProfileSwitchCoordinator.shared.activeProfile.id
        let root = access.root
        let files = await Task.detached { FolderImportPlan.enumerateFiles(in: root) }.value
        plan = FolderImportPlan.make(
            rootName: folderURL.lastPathComponent,
            relativeFiles: files,
            existingTitles: engine.sources.dragDropBooks().map(\.title),
            isAudio: { AudiobookFormat.from(fileExtension: $0) != nil },
            isEbook: { EbookFormat.from(fileExtension: $0) != nil }
        )
        phase = .preview
    }

    private func runImport() async {
        guard let plan, let access else { return }
        guard isSameProfile else {
            error = "The profile changed. Choose the folder again."
            return
        }
        let included = Set(selectedItems.map(\.id))
        phase = .importing
        error = nil

        var shelves: [(name: String, books: [Book])] = []
        var importedTitles: [String] = []
        for shelf in plan.shelves {
            guard isSameProfile, !Task.isCancelled else {
                error = "Import stopped before the next shelf."
                break
            }
            let items = shelf.items.filter { included.contains($0.id) }
            var books: [Book] = []
            do {
                let urls = items.filter { !$0.spansFolders }.flatMap(\.relativeFiles).map(access.url(for:))
                if !urls.isEmpty {
                    books += try await engine.sources.importFiles(urls: urls, mode: .groupByFolder)
                }
                for item in items where item.spansFolders {
                    guard isSameProfile, !Task.isCancelled else { break }
                    books += try await importCombined(item, access: access)
                }
            } catch {
                self.error = error.localizedDescription
            }
            if !books.isEmpty { shelves.append((shelf.name, books)) }
            importedTitles += books.map(\.title)
        }
        access.end()

        let planned = Set(plan.items.map { FolderImportPlan.normalizedTitle($0.title) })
        renamedTitles = importedTitles.filter { !planned.contains(FolderImportPlan.normalizedTitle($0)) }
        importedShelves = shelves
        phase = .review
        if !shelves.isEmpty { PlatformHaptics.notification(.success) }
    }

    private func importCombined(_ item: FolderImportPlan.Item, access: FolderImportAccess) async throws -> [Book] {
        let files = item.relativeFiles.map(access.url(for:))
        let title = item.title
        let folder = try await Task.detached { try FolderImportPlan.stageCombinedFolder(files, title: title) }.value
        defer { try? FileManager.default.removeItem(at: folder.deletingLastPathComponent()) }
        return try await engine.sources.importFiles(urls: [folder], mode: .groupByFolder)
    }

    private func saveShelves() async {
        guard isSameProfile else {
            error = "The profile changed. Your books were imported but the shelves were not saved."
            return
        }
        phase = .saving
        let existing = await engine.library.collectionsOverview().mine
        for shelf in importedShelves {
            guard isSameProfile, !Task.isCancelled else {
                phase = .review
                error = "The remaining shelves were not saved."
                return
            }
            if let collection = existing.first(where: { $0.name.localizedCaseInsensitiveCompare(shelf.name) == .orderedSame }) {
                engine.library.addBooks(shelf.books, to: collection)
            } else {
                _ = engine.library.createCollection(named: shelf.name, books: shelf.books)
            }
        }
        finish()
    }

    private func finish() {
        access?.end()
        onFinished(importedShelves.reduce(0) { $0 + $1.books.count })
        dismiss()
    }
}
