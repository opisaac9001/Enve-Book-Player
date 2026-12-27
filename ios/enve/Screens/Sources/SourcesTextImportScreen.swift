#if !os(tvOS)
import Observation
import SwiftUI
import UniformTypeIdentifiers

struct SourcesTextImportScreen: View {
    let onAdded: () -> Void

    @State private var model: SourcesTextImportModel
    @Environment(EnveEngine.self) private var engine
    @Environment(\.profileSession) private var session
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var isPickingFile = false
    @State private var editingChapter: SourcesTextEditingChapter?

    private static let fileTypes: [UTType] = [.plainText, .html, .json, .pdf, UTType(filenameExtension: "md") ?? .plainText]

    init(initialDraft: TextBookDraft? = nil, onAdded: @escaping () -> Void) {
        self.onAdded = onAdded
        _model = State(initialValue: SourcesTextImportModel(draft: initialDraft))
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    Text("Text or file")
                        .font(.hearthDisplay(26))
                        .foregroundStyle(hearth.text)
                        .accessibilityAddTraits(.isHeader)
                    if model.draft == nil {
                        sourceCard
                    } else {
                        draftEditor
                    }
                    if let error = model.errorMessage {
                        SourcesErrorText(message: error)
                    }
                }
                .padding(24)
            }
            .scrollDismissesKeyboard(.interactively)
            .background(HearthBackground())
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    if !model.isWorking {
                        Button(model.isFinished ? "Done" : "Cancel") { model.isFinished ? onAdded() : dismiss() }
                            .foregroundStyle(model.isFinished ? hearth.ember : hearth.textSecondary)
                    }
                }
            }
        }
        .interactiveDismissDisabled(model.isWorking)
        .fileImporter(isPresented: $isPickingFile, allowedContentTypes: Self.fileTypes) { result in
            if case .success(let url) = result { model.open(url) }
        }
        .sheet(item: $editingChapter) { editing in
            SourcesTextChapterEditor(model: model, chapterID: editing.id)
                .enveEnvironment()
        }
        .onDisappear { model.cancel() }
    }

    private var sourceCard: some View {
        SourcesCard {
            Overline("Paste")
            Picker("Format", selection: $model.format) {
                Text("Plain text").tag(TextBookFormat.plain)
                Text("Markdown").tag(TextBookFormat.markdown)
                Text("HTML").tag(TextBookFormat.html)
            }
            .pickerStyle(.segmented)
            TextEditor(text: $model.text)
                .font(.hearthBody)
                .foregroundStyle(hearth.text)
                .scrollContentBackground(.hidden)
                .frame(minHeight: 180)
                .padding(8)
                .background {
                    HearthChromeBackground(shape: .rounded(12), fill: hearth.bg, stroke: hearth.hairline, tint: hearth.bgElevated)
                }
                .accessibilityLabel("Text to import")
                .accessibilityIdentifier("text-import-editor")
            EmberButton(title: "Find chapters", systemImage: "list.bullet.rectangle", tint: nil) {
                model.previewPastedText()
            }
            .disabled(model.isWorking || model.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            .accessibilityIdentifier("text-import-preview")
            QuietButton(title: "Open TXT, Markdown, HTML, PDF or Still Reader JSON", systemImage: "doc") {
                isPickingFile = true
            }
            .disabled(model.isWorking)
            Text("To keep your Still Reader progress and bookmarks, use Story library → Restore library.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
        }
    }

    @ViewBuilder
    private var draftEditor: some View {
        if let draft = model.draft {
            SourcesCard {
                Overline("Book")
                SourcesField(label: "Title", text: draftBinding(\.title), disabled: model.isWorking)
                SourcesField(label: "Author", text: draftBinding(\.author), placeholder: "Optional", disabled: model.isWorking)
            }
            SourcesCard {
                Overline("\(draft.includedChapters.count) of \(draft.chapters.count) chapters")
                ForEach(Array(draft.chapters.enumerated()), id: \.element.id) { index, chapter in
                    chapterRow(chapter, index: index, count: draft.chapters.count)
                }
                QuietButton(title: "Add a chapter", systemImage: "plus") {
                    if let id = model.draft?.insertChapter(after: nil) { editingChapter = SourcesTextEditingChapter(id: id) }
                }
                .accessibilityIdentifier("text-import-add-chapter")
                QuietButton(title: "Start over", systemImage: "arrow.uturn.backward") { model.draft = nil }
                    .disabled(model.isWorking)
            }
            .disabled(model.isFinished || model.isWorking)
            if draft.hasImageMarkers {
                SourcesCard {
                    SourcesToggleRow(
                        title: "Save images offline",
                        subtitle: "Download up to 24 public images from their original sites. Up to 24 MB per book.",
                        isOn: Binding(get: { model.draft?.saveImages ?? false }, set: { model.draft?.saveImages = $0 })
                    )
                    .disabled(model.isFinished || model.isWorking)
                    .accessibilityIdentifier("text-import-images")
                }
            }
            destinationCard
            importArea
        }
    }

    private func chapterRow(_ chapter: TextBookChapterDraft, index: Int, count: Int) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 8) {
                TextField("Chapter title", text: chapterBinding(chapter.id))
                    .font(.hearthBody)
                    .foregroundStyle(chapter.isIncluded ? hearth.text : hearth.textTertiary)
                    .accessibilityLabel("Title of chapter \(index + 1)")
                Toggle("Include", isOn: includeBinding(chapter.id))
                    .labelsHidden()
                    .tint(hearth.ember)
                    .accessibilityLabel("Include chapter \(index + 1)")
            }
            HStack {
                Text(preview(of: chapter))
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textTertiary)
                    .lineLimit(2)
                Spacer(minLength: 8)
            }
            HStack(spacing: 14) {
                Button("Edit") { editingChapter = SourcesTextEditingChapter(id: chapter.id) }
                    .accessibilityLabel("Edit chapter \(index + 1)")
                if index > 0 {
                    Button("Merge up") { model.draft?.mergeWithPrevious(chapter.id) }
                        .accessibilityLabel("Merge chapter \(index + 1) into the previous chapter")
                }
                Spacer(minLength: 0)
                Button {
                    model.draft?.move(fromOffsets: [index], toOffset: index - 1)
                } label: {
                    Image(systemName: "arrow.up")
                }
                .disabled(index == 0)
                .accessibilityLabel("Move chapter \(index + 1) up")
                Button {
                    model.draft?.move(fromOffsets: [index], toOffset: index + 2)
                } label: {
                    Image(systemName: "arrow.down")
                }
                .disabled(index == count - 1)
                .accessibilityLabel("Move chapter \(index + 1) down")
            }
            .font(.hearthCaption)
            .foregroundStyle(hearth.ember)
            .buttonStyle(.borderless)
        }
        .padding(.vertical, 4)
    }

    private var destinationCard: some View {
        SourcesCard {
            Overline("Save to")
            Picker("Save to", selection: $model.destination) {
                Text("New book").tag(SourcesTextImportModel.Destination.newBook)
                Text("Existing book").tag(SourcesTextImportModel.Destination.existingBook)
            }
            .pickerStyle(.segmented)
            .accessibilityIdentifier("text-import-destination")
            if model.destination == .existingBook {
                if model.isLoadingTargets {
                    ProgressView().tint(hearth.ember)
                } else if model.appendTargets.isEmpty {
                    Text("No eligible books. Chapters can be added to stories you follow and text books created in Enve.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                } else {
                    ForEach(model.appendTargets) { target in
                        HearthChip(title: "\(target.title) · \(target.chapterCount) ch.", isSelected: model.appendTarget == target) {
                            model.appendTarget = target
                        }
                        .accessibilityLabel("\(target.title), \(target.chapterCount) chapters")
                    }
                    Text("New chapters are added after the last one. The current version is kept as a backup you can restore.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
        .disabled(model.isFinished || model.isWorking)
        .onChange(of: model.destination) { _, destination in
            if destination == .existingBook { model.loadTargets(using: appender) }
        }
    }

    private var appender: TextBookAppendService { model.appender(for: session ?? .owner) }

    @ViewBuilder
    private var importArea: some View {
        if model.isFinished {
            HStack(spacing: 10) {
                Image(systemName: "checkmark.circle.fill")
                    .foregroundStyle(hearth.statusOK)
                    .accessibilityHidden(true)
                Text(model.finishedMessage)
                    .font(.hearthBody)
                    .foregroundStyle(hearth.text)
            }
            .accessibilityElement(children: .combine)
            EmberButton(title: "Done", systemImage: "checkmark", tint: nil, action: onAdded)
            if model.canRestore {
                QuietButton(title: "Undo and restore the previous version", systemImage: "clock.arrow.circlepath") {
                    model.restorePrevious(using: appender)
                }
                .accessibilityIdentifier("text-import-restore")
            }
        } else if model.isWorking {
            HStack(spacing: 10) {
                ProgressView().tint(hearth.ember)
                Text("Adding to your library…")
                    .font(.hearthBody)
                    .foregroundStyle(hearth.textSecondary)
            }
            .accessibilityElement(children: .combine)
        } else {
            if model.destination == .existingBook {
                EmberButton(title: model.appendTitle, systemImage: "text.badge.plus", tint: nil) {
                    model.appendDraft(using: appender)
                }
                .disabled(model.draft?.includedChapters.isEmpty ?? true || model.appendTarget == nil)
                .accessibilityIdentifier("text-import-append")
            } else {
                EmberButton(title: "Import book", systemImage: "arrow.down.circle", tint: nil) {
                    model.importDraft(using: engine)
                }
                .disabled(model.draft?.includedChapters.isEmpty ?? true)
                .accessibilityIdentifier("text-import-confirm")
            }
        }
    }

    private func preview(of chapter: TextBookChapterDraft) -> String {
        let text = model.draft?.format == .html
            ? chapter.body.replacingOccurrences(of: "<[^>]+>", with: " ", options: .regularExpression)
            : chapter.body
        return text.split(whereSeparator: \.isWhitespace).prefix(30).joined(separator: " ")
    }

    private func draftBinding(_ keyPath: WritableKeyPath<TextBookDraft, String>) -> Binding<String> {
        Binding(get: { model.draft?[keyPath: keyPath] ?? "" }, set: { model.draft?[keyPath: keyPath] = $0 })
    }

    private func chapterBinding(_ id: UUID) -> Binding<String> {
        Binding(
            get: { model.draft?.chapters.first { $0.id == id }?.title ?? "" },
            set: { title in
                guard let index = model.draft?.chapters.firstIndex(where: { $0.id == id }) else { return }
                model.draft?.chapters[index].title = title
            }
        )
    }

    private func includeBinding(_ id: UUID) -> Binding<Bool> {
        Binding(
            get: { model.draft?.chapters.first { $0.id == id }?.isIncluded ?? false },
            set: { included in
                guard let index = model.draft?.chapters.firstIndex(where: { $0.id == id }) else { return }
                model.draft?.chapters[index].isIncluded = included
            }
        )
    }
}

@MainActor
@Observable
final class SourcesTextImportModel {
    enum Destination: Hashable {
        case newBook, existingBook
    }

    var text = ""
    var format: TextBookFormat = .plain
    var draft: TextBookDraft?
    var errorMessage: String?
    var destination: Destination = .newBook
    var appendTarget: TextBookAppendTarget?
    private(set) var appendTargets: [TextBookAppendTarget] = []
    private(set) var isLoadingTargets = false
    private(set) var isWorking = false
    private(set) var isFinished = false
    private(set) var finishedMessage = "Added to your library."
    private(set) var canRestore = false

    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var targetsTask: Task<Void, Never>?
    @ObservationIgnored private var renderer: WebStoryImportService?
    @ObservationIgnored private var appendService: TextBookAppendService?
    @ObservationIgnored private var appendedTarget: TextBookAppendTarget?

    init(draft: TextBookDraft? = nil) {
        self.draft = draft
    }

    var appendTitle: String {
        let count = draft?.includedChapters.count ?? 0
        return "Add \(count) chapter\(count == 1 ? "" : "s")"
    }

    func appender(for session: ProfileSession) -> TextBookAppendService {
        if let appendService { return appendService }
        let service = TextBookAppendService.live(session)
        appendService = service
        return service
    }

    func loadTargets(using service: TextBookAppendService) {
        targetsTask?.cancel()
        isLoadingTargets = true
        targetsTask = Task {
            let targets = await service.targets()
            guard !Task.isCancelled else { return }
            appendTargets = targets
            if let selected = appendTarget, !targets.contains(selected) { appendTarget = nil }
            if appendTarget == nil, targets.count == 1 { appendTarget = targets[0] }
            isLoadingTargets = false
        }
    }

    func appendDraft(using service: TextBookAppendService) {
        guard let draft, let target = appendTarget else { return }
        run { [self] in
            let ready = try await sanitized(draft)
            self.draft = ready
            let count = try await service.append(ready, to: target)
            appendedTarget = target
            finishedMessage = "Added \(count) chapter\(count == 1 ? "" : "s") to “\(target.title)”."
            canRestore = true
            isFinished = true
            PlatformHaptics.notification(.success)
        }
    }

    func restorePrevious(using service: TextBookAppendService) {
        guard let target = appendedTarget else { return }
        run { [self] in
            try await service.restoreLatestBackup(of: target)
            canRestore = false
            finishedMessage = "Restored the previous version of “\(target.title)”."
        }
    }

    func previewPastedText() {
        run { [self] in
            draft = try await makeDraft(text: text, format: format, suggestedTitle: Self.suggestedTitle(for: text))
        }
    }

    func open(_ url: URL) {
        run { [self] in
            let secured = url.startAccessingSecurityScopedResource()
            defer { if secured { url.stopAccessingSecurityScopedResource() } }
            if url.pathExtension.lowercased() == "pdf" {
                let title = url.deletingPathExtension().lastPathComponent
                let extraction = Task.detached(priority: .userInitiated) {
                    try PDFTextExtractor.draft(from: url, suggestedTitle: title)
                }
                draft = try await withTaskCancellationHandler {
                    try await extraction.value
                } onCancel: {
                    extraction.cancel()
                }
                return
            }
            try ImportLimits.validateFileSize(url, maxBytes: Int64(TextBookDraft.maxBytes))
            let data = try Data(contentsOf: url)
            if url.pathExtension.lowercased() == "json" {
                draft = try StillReaderStory.draft(from: data)
                return
            }
            let text = try TextBookDraft.decode(data)
            let format = TextBookFormat(fileExtension: url.pathExtension) ?? .plain
            draft = try await makeDraft(text: text, format: format, suggestedTitle: url.deletingPathExtension().lastPathComponent)
        }
    }

    func importDraft(using engine: EnveEngine) {
        guard let draft else { return }
        run { [self] in
            let ready = try await sanitized(draft)
            self.draft = ready
            let staging = try await TextBookEPUB.stage(ready)
            defer { staging.remove() }
            let books = try await engine.sources.importFiles(urls: [staging.url], mode: .groupByFolder)
            guard !books.isEmpty else { throw TextBookImportError.empty }
            isFinished = true
            PlatformHaptics.notification(.success)
        }
    }

    func cancel() {
        task?.cancel()
        targetsTask?.cancel()
        renderer?.cancel()
    }

    private func sanitized(_ draft: TextBookDraft) async throws -> TextBookDraft {
        guard draft.chapters.contains(where: { $0.needsSanitizing && $0.isIncluded }) else { return draft }
        let renderer = renderer ?? WebStoryImportService()
        self.renderer = renderer
        return try await TextBookEPUB.sanitized(draft, renderer: renderer)
    }

    private func makeDraft(text: String, format: TextBookFormat, suggestedTitle: String) async throws -> TextBookDraft {
        guard format == .html else { return try TextBookDraft(text: text, format: format, suggestedTitle: suggestedTitle) }
        let renderer = renderer ?? WebStoryImportService()
        self.renderer = renderer
        let page: WebStoryPage
        do {
            page = try await renderer.render(html: text, baseURL: nil)
        } catch WebStoryImportError.accessRequired {
            throw TextBookImportError.empty
        }
        let title = ["", "blank", "about:blank"].contains(page.title) ? suggestedTitle : page.title
        return try TextBookDraft(sanitizedXHTML: page.html, suggestedTitle: title)
    }

    private func run(_ operation: @escaping () async throws -> Void) {
        task?.cancel()
        errorMessage = nil
        isWorking = true
        task = Task {
            defer { isWorking = false }
            do {
                try await operation()
            } catch {
                if !SourcesWebImportModel.isCancellation(error) { errorMessage = error.localizedDescription }
            }
        }
    }

    private static func suggestedTitle(for text: String) -> String {
        let first = text.split(whereSeparator: \.isNewline).first.map { String($0).trimmingCharacters(in: .whitespaces) } ?? ""
        let cleaned = first.replacingOccurrences(of: #"^#+\s*"#, with: "", options: .regularExpression)
        return cleaned.isEmpty ? "Untitled" : String(cleaned.prefix(80))
    }
}
#endif
