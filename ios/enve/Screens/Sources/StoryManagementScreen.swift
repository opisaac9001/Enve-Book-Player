#if os(iOS)
import SwiftUI
import UIKit
import UniformTypeIdentifiers

struct StoryManagementScreen: View {
    let session: ProfileSession

    @State private var model: StoryManagement?

    var body: some View {
        Group {
            if let model {
                StoryManagementForm(model: model)
            } else {
                HearthBackground()
            }
        }
        .onAppear {
            guard model == nil else { return }
            model = StoryManagement(session: session)
        }
    }
}

private struct StoryManagementForm: View {
    let model: StoryManagement

    private enum ActiveSheet: Identifiable {
        case merge, split(String), edit(String)

        var id: String {
            switch self {
            case .merge: "merge"
            case .split(let id): "split:\(id)"
            case .edit(let id): "edit:\(id)"
            }
        }
    }

    private enum Scope: Hashable {
        case active, archived
    }

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var scope = Scope.active
    @State private var selection: [String] = []
    @State private var cleanup = StoryVolumeCleanup()
    @State private var sheet: ActiveSheet?
    @State private var epubDocument: StoryEPUBDocument?
    @State private var epubName = "Story"
    @State private var pendingReclaim: StoryStorageEntry?
    @State private var isConfirmingRecovery = false
    @State private var articleService: WebStoryImportService?
    @State private var pendingArticle: WebArticleRefreshCheck?
    @State private var isWorking = false
    @State private var message: String?
    @State private var errorMessage: String?

    private var selectedStories: [PortableStory] {
        selection.compactMap { id in visibleStories.first { $0.id == id } }
    }

    private var visibleStories: [PortableStory] {
        model.stories.filter { model.archivedIDs.contains($0.id) == (scope == .archived) }
    }

    private var archivedCount: Int {
        model.stories.filter { model.archivedIDs.contains($0.id) }.count
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    header
                    if model.isLoaded {
                        storiesCard
                        actionsCard
                        articleRefreshCard
                        cleanupCard
                        storageCard
                        recoveryCard
                    } else {
                        ProgressView().tint(hearth.ember).frame(maxWidth: .infinity)
                            .accessibilityLabel("Loading stories")
                    }
                    if let message {
                        Text(message)
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("story-management-message")
                    }
                    if let errorMessage {
                        SourcesErrorText(message: errorMessage)
                    }
                }
                .padding(24)
            }
            .scrollIndicators(.hidden)
            .accessibilityIdentifier("story-management-screen")
            .background(HearthBackground())
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Done") { dismiss() }
                        .foregroundStyle(hearth.ember)
                }
            }
        }
        .disabled(isWorking)
        .onChange(of: scope) { selection = [] }
        .onChange(of: message) { _, text in
            if let text { AccessibilityNotification.Announcement(text).post() }
        }
        .onChange(of: errorMessage) { _, text in
            if let text { AccessibilityNotification.Announcement(text).post() }
        }
        .task { if !model.isLoaded { perform { try await model.load() } } }
        .sheet(item: $sheet) { sheet in
            switch sheet {
            case .merge:
                StoryVolumeMergeSheet(stories: selectedStories) { title in
                    perform { message = try await model.merge(selection, title: title, cleanup: cleanup); selection = [] }
                }
            case .split(let id):
                if let story = model.stories.first(where: { $0.id == id }) {
                    StoryVolumeSplitSheet(story: story) { starts in
                        perform { message = try await model.split(id, starts: starts, titles: [], cleanup: cleanup); selection = [] }
                    }
                }
            case .edit(let id):
                if let story = model.stories.first(where: { $0.id == id }) {
                    StoryManagementEditSheet(story: story) { title, author, cover in
                        perform { message = try await model.editedCopy(id, title: title, author: author, cover: cover, cleanup: cleanup); selection = [] }
                    }
                }
            }
        }
        .fileExporter(
            isPresented: Binding(get: { epubDocument != nil }, set: { if !$0 { epubDocument = nil } }),
            document: epubDocument,
            contentType: .epub,
            defaultFilename: epubName
        ) { result in
            switch result {
            case .success: message = "EPUB exported."
            case .failure(let error): errorMessage = error.localizedDescription
            }
        }
        .confirmationDialog(
            "Remove duplicate?",
            isPresented: Binding(get: { pendingReclaim != nil }, set: { if !$0 { pendingReclaim = nil } }),
            titleVisibility: .visible,
            presenting: pendingReclaim
        ) { entry in
            Button("Remove “\(entry.title)”", role: .destructive) {
                perform {
                    try await model.reclaim(entry.id)
                    selection.removeAll { $0 == entry.id }
                    message = "Removed the duplicate copy. “\(entry.duplicateOf ?? entry.title)” keeps the same chapters, annotations and reading position."
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: { entry in
            Text("Every chapter, annotation, rule and reading position in this copy also exists in “\(entry.duplicateOf ?? "")”. This deletes the copy’s file from this device.")
        }
        .confirmationDialog(
            "Add new text?",
            isPresented: Binding(get: { pendingArticle != nil }, set: { if !$0 { pendingArticle = nil } }),
            titleVisibility: .visible,
            presenting: pendingArticle
        ) { check in
            Button("Add as new chapter") { perform { message = try await model.applyArticle(check) } }
            Button("Cancel", role: .cancel) {}
        } message: { check in
            Text("The page now continues past the saved text of “\(check.story.title)”. Only the new paragraphs are added as a separate chapter. Existing text, progress and notes are unchanged.")
        }
        .alert("Restore previous library?", isPresented: $isConfirmingRecovery, presenting: model.recovery) { _ in
            Button("Restore") { perform { message = try await model.restoreRecovery() } }
            Button("Cancel", role: .cancel) {}
        } message: { point in
            Text("\(point.summary)\n\nStories and reading data from this snapshot are merged into your library. Nothing is deleted.")
        }
    }

    private var header: some View {
        VStack(alignment: .leading, spacing: 14) {
            Overline("Web stories")
            Text("Manage stories")
                .font(.hearthDisplay(26))
                .foregroundStyle(hearth.text)
                .accessibilityAddTraits(.isHeader)
            Text("Combine, split or relabel imported stories as new books. Originals, annotations and reading positions are never changed.")
                .font(.hearthBody)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private var storiesCard: some View {
        SourcesCard {
            Overline("Stories")
            Picker("Show", selection: $scope) {
                Text("Active (\(model.stories.count - archivedCount))").tag(Scope.active)
                Text("Archived (\(archivedCount))").tag(Scope.archived)
            }
            .pickerStyle(.segmented)
            .accessibilityIdentifier("story-management-scope")
            Text("Archiving hides a story from this list and can be undone any time. Its book and reading data are kept.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            if visibleStories.isEmpty {
                Text(scope == .active ? "Stories you import from the web or from text appear here." : "Stories you archive appear here.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            ForEach(visibleStories, id: \.id) { story in
                let index = selection.firstIndex(of: story.id)
                HStack(spacing: 8) {
                    Button {
                        if let index { selection.remove(at: index) } else { selection.append(story.id) }
                    } label: {
                        HStack(spacing: 12) {
                            Image(systemName: index.map { "\($0 + 1).circle.fill" } ?? "circle")
                                .font(.hearthUI(20, weight: .regular))
                                .foregroundStyle(index == nil ? hearth.textSecondary : hearth.ember)
                                .accessibilityHidden(true)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(story.title)
                                    .font(.hearthBody)
                                    .foregroundStyle(hearth.text)
                                    .fixedSize(horizontal: false, vertical: true)
                                Text("\(story.chapters.count) chapters\(story.author.isEmpty ? "" : " · \(story.author)")")
                                    .font(.hearthCaption)
                                    .foregroundStyle(hearth.textSecondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                            Spacer(minLength: 0)
                        }
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(index == nil ? [] : .isSelected)
                    .accessibilityHint(index.map { "Selected as part \($0 + 1). Double tap to deselect" } ?? "Selects this story")
                    archiveButton(story)
                }
            }
        }
    }

    private func archiveButton(_ story: PortableStory) -> some View {
        let archive = scope == .active
        return Button {
            perform {
                message = try await model.setArchived(archive, id: story.id)
                selection.removeAll { $0 == story.id }
            }
        } label: {
            Image(systemName: archive ? "archivebox" : "tray.and.arrow.up")
                .font(.hearthUI(18, weight: .regular))
                .foregroundStyle(hearth.ember)
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(archive ? "Archive \(story.title)" : "Unarchive \(story.title)")
        .accessibilityHint(archive ? "Hides this story. Its book and reading data are kept" : "Moves this story back to active stories")
        .accessibilityIdentifier(archive ? "story-management-archive" : "story-management-unarchive")
    }

    private var actionsCard: some View {
        SourcesCard {
            Overline("New book from selection")
            let single = selectedStories.count == 1 ? selectedStories.first : nil
            QuietButton(title: "Merge in selected order", systemImage: "square.stack.3d.up") { sheet = .merge }
                .disabled(selectedStories.count < 2)
                .accessibilityIdentifier("story-management-merge")
            QuietButton(title: "Split into volumes", systemImage: "scissors") { single.map { sheet = .split($0.id) } }
                .disabled(single.map { $0.chapters.count < 2 } ?? true)
                .accessibilityIdentifier("story-management-split")
            QuietButton(title: "Edited copy", systemImage: "pencil") { single.map { sheet = .edit($0.id) } }
                .disabled(single == nil)
                .accessibilityIdentifier("story-management-edit")
            QuietButton(title: "Export EPUB", systemImage: "book.closed") {
                guard let single else { return }
                perform {
                    let data = try await model.epub(single.id)
                    epubName = single.title
                    epubDocument = StoryEPUBDocument(data: data)
                }
            }
            .disabled(single == nil)
            .accessibilityIdentifier("story-management-epub")
        }
    }

    @ViewBuilder
    private var articleRefreshCard: some View {
        if selectedStories.count == 1, let story = selectedStories.first, let source = model.refreshSource(story.id) {
            SourcesCard {
                Overline("Web article")
                Text("Saved from \(source.host ?? source.absoluteString)")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                QuietButton(title: "Check for additions", systemImage: "arrow.clockwise") { checkArticle(story.id) }
                    .accessibilityHint("Loads the original page and offers only text added after your saved copy")
                    .accessibilityIdentifier("story-management-article-refresh")
            }
        }
    }

    private func checkArticle(_ id: String) {
        perform {
            let service = articleService ?? WebStoryImportService()
            articleService = service
            let check = try await model.checkArticle(id, using: service)
            switch check.outcome {
            case .unchanged: message = "“\(check.story.title)” is up to date."
            case .append: pendingArticle = check
            case .shortened: errorMessage = "The page is now shorter than your saved copy. Nothing was changed."
            case .rewritten: errorMessage = "The page changed in a way that can't be added safely. Your saved copy was kept."
            }
        }
    }

    private var cleanupCard: some View {
        SourcesCard {
            Overline("Cleanup for new books")
            Toggle("Repeated headers and footers", isOn: $cleanup.recurringLines)
            Toggle("Chapter navigation links", isOn: $cleanup.navigation)
            Toggle("Author and translator notes", isOn: $cleanup.authorNotes)
            Text("Applies only to new books. Chapters with saved passages that would lose their place are left unchanged.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .tint(hearth.ember)
        .font(.hearthBody)
        .foregroundStyle(hearth.text)
    }

    private var storageCard: some View {
        SourcesCard {
            Overline("Storage")
            let total = model.storage.reduce(Int64(0)) { $0 + $1.bytes }
            Text("\(model.storage.count) stories use \(total.formatted(.byteCount(style: .file))).")
                .font(.hearthBody)
                .foregroundStyle(hearth.text)
            ForEach(model.storage.sorted { $0.bytes > $1.bytes }) { entry in
                VStack(alignment: .leading, spacing: 4) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(entry.title)
                            .font(.hearthBody)
                            .foregroundStyle(hearth.text)
                            .fixedSize(horizontal: false, vertical: true)
                        Text(details(entry))
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .accessibilityElement(children: .combine)
                    if entry.canReclaim {
                        QuietButton(title: "Remove duplicate", systemImage: "trash") { pendingReclaim = entry }
                            .accessibilityLabel("Remove duplicate \(entry.title)")
                            .accessibilityHint("Asks before deleting this copy")
                    }
                }
            }
        }
    }

    private func details(_ entry: StoryStorageEntry) -> String {
        var parts = ["\(entry.bytes.formatted(.byteCount(style: .file)))", "\(entry.chapters) chapters", "\(entry.marks) saved passages"]
        if let original = entry.duplicateOf {
            parts.append(entry.canReclaim ? "Same text as “\(original)”" : "Same text as “\(original)” with its own reading data")
        } else if entry.sharedChapters > 0 {
            parts.append("\(entry.sharedChapters) chapters also in other stories")
        }
        return parts.joined(separator: " · ")
    }

    private var recoveryCard: some View {
        SourcesCard {
            Overline("Recovery")
            if let point = model.recovery {
                Text(point.summary)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                if let date = point.date {
                    Text("Saved \(date.formatted(.relative(presentation: .named))). Replaced each time stories are restored, synced or created here.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                QuietButton(title: "Restore previous library", systemImage: "clock.arrow.circlepath") { isConfirmingRecovery = true }
                    .accessibilityIdentifier("story-management-recover")
            } else {
                Text("No earlier library snapshot is saved on this device.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
        }
    }

    private func perform(_ work: @escaping @MainActor () async throws -> Void) {
        errorMessage = nil
        message = nil
        isWorking = true
        Task {
            defer { isWorking = false }
            do { try await work() } catch is CancellationError {} catch { errorMessage = error.localizedDescription }
        }
    }
}

private struct StoryVolumeMergeSheet: View {
    let stories: [PortableStory]
    let create: (String) -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var title = ""

    var body: some View {
        NavigationStack {
            Form {
                Section("Title") {
                    TextField("Title", text: $title)
                        .accessibilityIdentifier("story-volume-merge-title")
                }
                Section("Order") {
                    ForEach(Array(stories.enumerated()), id: \.element.id) { index, story in
                        Text("\(index + 1). \(story.title)")
                    }
                }
            }
            .scrollContentBackground(.hidden)
            .background(HearthBackground())
            .navigationTitle("Merge stories")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Create") {
                        create(title.trimmingCharacters(in: .whitespacesAndNewlines))
                        dismiss()
                    }
                    .disabled(title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
            .tint(hearth.ember)
            .onAppear { if title.isEmpty { title = stories.first.map { "\($0.title) · Collected" } ?? "" } }
        }
    }
}

private struct StoryVolumeSplitSheet: View {
    let story: PortableStory
    let create: ([Int]) -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var starts: Set<Int> = []

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    ForEach(Array(story.chapters.enumerated()), id: \.element.id) { index, chapter in
                        if index == 0 {
                            Text(chapter.title).foregroundStyle(hearth.textSecondary)
                        } else {
                            Toggle(chapter.title, isOn: Binding(
                                get: { starts.contains(index) },
                                set: { if $0 { starts.insert(index) } else { starts.remove(index) } }
                            ))
                        }
                    }
                } footer: {
                    Text("Turn on each chapter that starts a new volume. \(starts.count + 1) volumes will be created.")
                }
            }
            .scrollContentBackground(.hidden)
            .background(HearthBackground())
            .navigationTitle("Split into volumes")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Create") {
                        create(starts.sorted())
                        dismiss()
                    }
                    .disabled(starts.isEmpty)
                }
            }
            .tint(hearth.ember)
        }
    }
}

private struct StoryManagementEditSheet: View {
    let story: PortableStory
    let create: (String, String, Data?) -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var title = ""
    @State private var author = ""
    @State private var cover: Data?
    @State private var isPickingCover = false
    @State private var coverError: String?

    var body: some View {
        NavigationStack {
            Form {
                Section("Details") {
                    TextField("Title", text: $title)
                    TextField("Author", text: $author)
                }
                Section {
                    if let cover, let image = UIImage(data: cover) {
                        Image(uiImage: image)
                            .resizable()
                            .scaledToFit()
                            .frame(maxHeight: 160)
                            .accessibilityLabel("New cover")
                    }
                    Button(cover == nil ? "Choose cover image" : "Choose another image") { isPickingCover = true }
                    if let coverError { Text(coverError).foregroundStyle(hearth.textSecondary) }
                } header: {
                    Text("Cover")
                } footer: {
                    Text("A new book is created with these details. “\(story.title)” stays as it is.")
                }
            }
            .scrollContentBackground(.hidden)
            .background(HearthBackground())
            .navigationTitle("Edited copy")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Create") {
                        create(title.trimmingCharacters(in: .whitespacesAndNewlines), author.trimmingCharacters(in: .whitespacesAndNewlines), cover)
                        dismiss()
                    }
                    .disabled(title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
            .tint(hearth.ember)
            .onAppear {
                guard title.isEmpty else { return }
                title = "\(story.title) (Edited)"
                author = story.author
            }
            .fileImporter(isPresented: $isPickingCover, allowedContentTypes: [.image]) { result in
                guard case .success(let url) = result else { return }
                let scoped = url.startAccessingSecurityScopedResource()
                defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                guard let data = try? Data(contentsOf: url), data.count <= WebStoryEPUBBuilder.maxCoverBytes, UIImage(data: data) != nil else {
                    coverError = "Choose a JPEG, PNG or HEIC image under 8 MB."
                    return
                }
                coverError = nil
                cover = data
            }
        }
    }
}

nonisolated private struct StoryEPUBDocument: FileDocument {
    static let readableContentTypes: [UTType] = [.epub]

    let data: Data

    init(data: Data) { self.data = data }

    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }
        self.data = data
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}
#endif
