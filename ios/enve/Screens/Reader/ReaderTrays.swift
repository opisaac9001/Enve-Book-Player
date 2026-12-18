import Combine
@preconcurrency import ReadiumShared
import SwiftUI
import UIKit

struct ReaderContentsTray: View {
    @ObservedObject var model: ClassicReaderModel
    let ambient: Color
    let profileSession: ProfileSession

    @Environment(\.hearth) private var hearth
    @Environment(\.openURL) private var openURL
    @Environment(\.dismiss) private var dismiss
    @State private var tab: ReaderContentsTab = .toc
    @State private var query = ""
    @State private var bookmarkFilter: ReaderBookmarkFilter = .all
    @State private var annotationFilter: ReaderAnnotationFilter = .all
    @State private var annotationColorFilter: String?
    @State private var bookmarkEditor: ReaderBookmarkEditorPresentation?
    @State private var annotationEditor: ReaderAnnotationEditorPresentation?
    @State private var libraryPassage: LibraryClubPassage?
    @State private var clubAnnotation: ReaderAnnotation?
    @State private var studySheet: ReaderStudySheet?
    @State private var studyCollection: UUID?
    @State private var study = ReaderStudyState()
    @State private var showingCopy = false
    @State private var showingPresets = false

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 6) {
                ScrollView(.horizontal) {
                    HStack(spacing: 6) {
                        ForEach(ReaderContentsTab.allCases, id: \.self) { item in
                            HearthChip(title: item.title, isSelected: tab == item) {
                                PlatformHaptics.selection()
                                tab = item
                            }
                        }
                    }
                }
                .scrollIndicators(.hidden)
                .fixedSize(horizontal: false, vertical: true)
                GlyphButton(systemImage: "slider.horizontal.3", label: "Reading profiles") {
                    showingPresets = true
                }
                .accessibilityIdentifier("reader-presets-button")
                .sheet(isPresented: $showingPresets) {
                    ReaderPresetsSheet(model: model)
                        .presentationDetents([.medium, .large])
                        .enveEnvironment(session: profileSession)
                }
                if let publication = model.progressPublication, !publication.readingOrder.isEmpty {
                    GlyphButton(systemImage: "doc.on.doc", label: "Copy chapters") { showingCopy = true }
                        .sheet(isPresented: $showingCopy) {
                            ReaderCopySheet(publication: publication, entries: model.tocEntries)
                                .enveEnvironment(session: profileSession)
                        }
                }
            }
            .padding(.horizontal, 14)
            .padding(.top, 22)
            .padding(.bottom, 8)

            switch tab {
            case .toc: tocList
            case .bookmarks: bookmarksList
            case .notes: notesList
            case .notebook:
                ReaderNotebookView(model: model, profileSession: profileSession, query: query) { annotation in
                    annotationEditor = ReaderAnnotationEditorPresentation(annotation: annotation)
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("reader-contents-tray")
        .hearthSearch(text: $query, prompt: tab.searchPrompt, aboveMantel: false, enabled: tab != .toc)
        .background(hearth.bg)
        .hearthPresentationBackground()
        .sheet(item: $bookmarkEditor) { presentation in
            ReaderBookmarkEditorSheet(presentation: presentation) { title, note in
                if let bookmark = presentation.bookmark {
                    model.annotationController.updateBookmark(bookmark, title: title, note: note)
                } else {
                    model.annotationController.addBookmark(title: title.isEmpty ? nil : title, note: note)
                    PlatformHaptics.impact(.light)
                }
            }
            .presentationDetents([.medium])
            .presentationDragIndicator(.visible)
            .hearthPresentationBackground()
            .enveEnvironment()
        }
        .sheet(item: $libraryPassage) { passage in
            if model.book.stableId == passage.stableID,
               LibraryClubSource.available(in: profileSession).contains(passage.source) {
                LibraryClubSharePassage(passage: passage, session: profileSession)
                    .enveEnvironment(session: profileSession)
                    .hearthPresentationBackground()
            } else {
                Button("Close") { libraryPassage = nil }
            }
        }
        .sheet(item: $clubAnnotation) { annotation in
            if let clubs = profileSession.clubs {
                ClubSharePassage(connections: clubs, book: model.book, annotation: annotation)
                    .enveEnvironment(session: profileSession)
            }
        }
        .sheet(item: $annotationEditor) { presentation in
            ReaderAnnotationEditorSheet(
                annotation: presentation.annotation,
                onSave: { style, color, note in
                    model.annotationController.updateAnnotation(
                        presentation.annotation,
                        style: style,
                        colorHex: color,
                        note: note,
                        replaceNote: true
                    )
                    PlatformHaptics.impact(.light)
                },
                onRemove: { model.annotationController.removeAnnotation(presentation.annotation) }
            )
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            .hearthPresentationBackground()
            .enveEnvironment()
        }
    }

    @ViewBuilder
    private var tocList: some View {
        if model.tocEntries.isEmpty {
            emptyNote("This book keeps no table of contents.")
        } else {
            let lengths = model.tocEntryLengths
            if !lengths.starts.isEmpty || !lengths.pages.isEmpty {
                Text(
                    lengths.isEstimated
                        ? "Pages marked ~ are estimates; screen page counts may differ."
                        : "Print page numbers; screen page counts may differ."
                )
                .font(.hearthCaption)
                .foregroundStyle(hearth.textTertiary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 20)
                .padding(.bottom, 4)
            }
            ScrollViewReader { proxy in
                List(model.tocEntries) { entry in
                    Button {
                        Task {
                            await model.navigateToTOCEntry(entry)
                            dismiss()
                        }
                    } label: {
                        HStack(alignment: .firstTextBaseline, spacing: 12) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(entry.displayTitle)
                                    .font(.hearthDisplay(entry.depth == 0 ? 17 : 15, weight: .regular))
                                    .foregroundStyle(isCurrent(entry) ? ambient : hearth.text)
                                if model.book.source == .local, profileSession.engine.sources.webFollows.follows.contains(where: {
                                    $0.book?.bookID == model.book.id && $0.isUnread(entry.href)
                                }) {
                                    Text("New").font(.hearthCaption.weight(.semibold)).foregroundStyle(ambient)
                                }
                                if let pages = lengths.pages[entry.id] {
                                    tocLengthText(pages: pages, isEstimated: lengths.isEstimated)
                                }
                            }
                            Spacer(minLength: 0)
                            if let start = lengths.starts[entry.id] {
                                Text(start.isEstimated ? "~p. \(start.label)" : "p. \(start.label)")
                                    .font(.hearthUI(14, weight: .medium).monospacedDigit())
                                    .foregroundStyle(isCurrent(entry) ? ambient : hearth.textSecondary)
                                    .lineLimit(1)
                                    .fixedSize()
                                    .accessibilityLabel(start.isEstimated ? "Starts around page \(start.label)" : "Starts on page \(start.label)")
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .contentShape(Rectangle())
                        .padding(.leading, CGFloat(entry.depth) * 16)
                        .padding(.vertical, 4)
                    }
                    .listRowBackground(Color.clear)
                    .listRowSeparatorTint(hearth.hairline)
                    .id(entry.id)
                }
                .listStyle(.plain)
                .scrollContentBackground(.hidden)
                .onAppear {
                    if let current = model.tocEntries.first(where: { isCurrent($0) }) {
                        proxy.scrollTo(current.id, anchor: .center)
                    }
                }
            }
        }
    }

    private func tocLengthText(pages: Int, isEstimated: Bool) -> some View {
        let unit = pages == 1 ? "page" : "pages"
        return Text(isEstimated ? "~\(pages) \(unit)" : "\(pages) \(unit)")
            .font(.hearthCaption)
            .foregroundStyle(hearth.textSecondary)
            .accessibilityLabel(isEstimated ? "About \(pages) \(unit), estimated" : "\(pages) \(unit)")
    }

    private func isCurrent(_ entry: ClassicTOCEntry) -> Bool {
        if let currentId = model.currentTOCEntryId {
            return entry.id == currentId
        }
        guard let title = model.currentSectionTitle, !title.isEmpty else { return false }
        return entry.displayTitle == title
    }

    private var bookmarksList: some View {
        VStack(spacing: 0) {
            HStack {
                QuietButton(title: "Mark this page", systemImage: "bookmark") {
                    bookmarkEditor = ReaderBookmarkEditorPresentation(
                        bookmark: nil,
                        context: model.annotationSummaryText
                    )
                }
                Spacer()
                let places = model.recentPlaces.places
                if !places.isEmpty {
                    Menu {
                        ForEach(places) { place in
                            Button {
                                model.navigateTo(locatorJSON: place.locator)
                                dismiss()
                            } label: {
                                Text(place.chapter ?? model.book.title)
                                if let progress = place.progress {
                                    Text(progress, format: .percent.precision(.fractionLength(1)))
                                }
                                Text(place.visited, style: .relative)
                            }
                        }
                    } label: {
                        Label("Recent places", systemImage: "clock.arrow.circlepath")
                            .font(.hearthUI(14, weight: .medium))
                            .foregroundStyle(hearth.ember)
                            .frame(minHeight: 44)
                    }
                }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 10)

            bookmarkFilterBar

            if model.annotationController.bookmarks.isEmpty {
                emptyNote("Nothing marked yet.")
            } else if filteredBookmarks.isEmpty {
                emptyNote("No bookmarks match.")
            } else {
                List(filteredBookmarks) { bookmark in
                    Button {
                        Task {
                            await model.seekToBookmark(bookmark)
                            dismiss()
                        }
                    } label: {
                        VStack(alignment: .leading, spacing: 3) {
                            Text(bookmark.title)
                                .font(.hearthDisplay(16, weight: .regular))
                                .foregroundStyle(hearth.text)
                                .lineLimit(2)
                            Text(bookmarkCaption(bookmark))
                                .font(.hearthCaption)
                                .foregroundStyle(hearth.textSecondary)
                            if let note = bookmark.note, !note.isEmpty {
                                Text(note)
                                    .font(.hearthCaption)
                                    .foregroundStyle(hearth.textTertiary)
                                    .lineLimit(2)
                            }
                        }
                        .padding(.vertical, 3)
                    }
                    .listRowBackground(Color.clear)
                    .listRowSeparatorTint(hearth.hairline)
                    .swipeActions(edge: .leading, allowsFullSwipe: false) {
                        Button {
                            openURL(EnveNotesCaptureLink.url(book: model.book, bookmark: bookmark))
                        } label: {
                            Label("Capture in Enve Notes", systemImage: "square.and.arrow.up")
                        }
                        .tint(hearth.ember)
                        Button {
                            bookmarkEditor = ReaderBookmarkEditorPresentation(bookmark: bookmark, context: bookmarkCaption(bookmark))
                        } label: {
                            Label("Edit", systemImage: "square.and.pencil")
                        }
                        .tint(hearth.ember)
                    }
                    .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                        Button(role: .destructive) {
                            model.annotationController.removeBookmark(bookmark)
                        } label: {
                            Label("Remove", systemImage: "trash")
                        }
                    }
                }
                .listStyle(.plain)
                .scrollContentBackground(.hidden)
            }
        }
    }

    private var bookmarkFilterBar: some View {
        HStack(spacing: 8) {
            ForEach(ReaderBookmarkFilter.allCases) { filter in
                HearthChip(title: filter.title, isSelected: bookmarkFilter == filter) {
                    PlatformHaptics.selection()
                    bookmarkFilter = filter
                }
            }
            Spacer()
        }
        .padding(.horizontal, 20)
        .padding(.bottom, 8)
    }

    private var filteredBookmarks: [Bookmark] {
        model.annotationController.bookmarks
            .filter { bookmark in
                switch bookmarkFilter {
                case .all: true
                case .notes: bookmark.note?.isEmpty == false
                }
            }
            .filter { bookmark in
                matchesQuery([
                    bookmark.title,
                    bookmark.note,
                    bookmark.chapterTitle,
                    bookmark.formattedTime,
                    bookmark.formattedDate,
                ])
            }
            .sorted { $0.position < $1.position }
    }

    private func bookmarkCaption(_ bookmark: Bookmark) -> String {
        var parts: [String] = ["\(Int((bookmark.position * 100).rounded()))%"]
        if let chapter = bookmark.chapterTitle, !chapter.isEmpty {
            parts.append(chapter)
        }
        parts.append(bookmark.formattedDate)
        return parts.joined(separator: " · ")
    }

    @ViewBuilder
    private var notesList: some View {
        if model.annotationController.annotations.isEmpty {
            emptyNote("Nothing in the margins yet.")
        } else {
            VStack(spacing: 0) {
                annotationFilterBar

                ReaderStudyBar(state: study, collection: $studyCollection, dueCount: study.dueCount(reviewItems)) {
                    studySheet = .review(title: "Review highlights", items: reviewItems)
                }
                .padding(.bottom, 4)

                if filteredAnnotations.isEmpty {
                    emptyNote("No notes match.")
                } else {
                    List(filteredAnnotations) { annotation in
                        annotationRow(annotation)
                    }
                    .listStyle(.plain)
                    .scrollContentBackground(.hidden)
                }
            }
            .onAppear { study = ReaderStudyState(store: studyStore) }
            .readerStudySheets($studySheet, store: studyStore, profileSession: profileSession) { item in
                Task {
                    await model.seekToAnnotation(item.annotation)
                    dismiss()
                }
            } onChange: {
                study = ReaderStudyState(store: studyStore)
            }
        }
    }

    private var palette: ReaderMarkupPalette { ReaderMarkupPalette(defaults: profileSession.defaults) }
    private var studyStore: ReaderStudyStore { ReaderStudyStore(defaults: profileSession.defaults) }

    private func studyItem(_ annotation: ReaderAnnotation) -> ReaderStudyItem {
        ReaderStudyItem(annotation: annotation, bookStableID: model.book.stableId, bookTitle: model.book.title, author: model.book.author)
    }

    private var reviewItems: [ReaderStudyItem] {
        let reading = ReaderNotebookReadingPosition(
            progress: model.currentProgress,
            chapterTitle: model.currentSectionTitle,
            chapterOrder: model.tocEntries.map(\.displayTitle)
        )
        return filteredAnnotations
            .filter { !$0.isRemotePlaceholder && !ReaderNotebook.isAhead(ReaderNotebookEntry(content: .annotation($0)), of: reading) }
            .map(studyItem)
    }

    private func annotationRow(_ annotation: ReaderAnnotation) -> some View {
        Button {
            Task {
                await model.seekToAnnotation(annotation)
                dismiss()
            }
        } label: {
            HStack(alignment: .top, spacing: 12) {
                Image(systemName: ReaderInkMeaning.shapeSymbol(forHex: annotation.colorHex))
                    .font(.hearthUI(10))
                    .foregroundStyle(Color(legacyHexString: annotation.colorHex) ?? hearth.ember)
                    .frame(width: 10, height: 10)
                    .padding(.top, 5)
                    .accessibilityLabel(palette.label(forHex: annotation.colorHex))
                VStack(alignment: .leading, spacing: 4) {
                    Text(annotation.text)
                        .font(.hearthDisplay(15, weight: .regular))
                        .foregroundStyle(hearth.text)
                        .lineLimit(3)
                    if let note = annotation.note, !note.isEmpty {
                        Text(ReaderStudyMarkdown.attributed(note))
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                            .lineLimit(2)
                    }
                    if let resolved = model.annotationController.anchorResolution[annotation.id] {
                        Text(resolved ? "Located in this book" : "Saved · location needs repair")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                    }
                    Text(annotationCaption(annotation))
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textTertiary)
                        .lineLimit(2)
                }
            }
            .padding(.vertical, 3)
        }
        .listRowBackground(Color.clear)
        .listRowSeparatorTint(hearth.hairline)
        .swipeActions(edge: .leading, allowsFullSwipe: false) {
            Button {
                openURL(EnveNotesCaptureLink.url(book: model.book, annotation: annotation))
            } label: {
                Label("Capture in Enve Notes", systemImage: "square.and.arrow.up")
            }
            .tint(hearth.ember)
            Button {
                annotationEditor = ReaderAnnotationEditorPresentation(annotation: annotation)
            } label: {
                Label("Edit", systemImage: "square.and.pencil")
            }
            .tint(hearth.ember)
            Button {
                copy(annotation)
            } label: {
                Label("Copy", systemImage: "doc.on.doc")
            }
            .tint(hearth.statusOK)
        }
        .contextMenu {
            if !annotation.isRemotePlaceholder {
                ReaderStudyMenuItems(item: studyItem(annotation), sheet: $studySheet)
            }
            if let clubs = profileSession.clubs, !annotation.text.clubTrimmed.isEmpty {
                let source = LibraryClubSource.available(in: profileSession).first { $0.id == model.book.providerId }
                if let source, let passage = LibraryClubPassage(source: source, book: model.book, annotation: annotation) {
                    Button { libraryPassage = passage } label: { Label("Share with a Club", systemImage: "person.2") }
                }
                if !clubs.linkedCopies(for: model.book).isEmpty {
                    Button { clubAnnotation = annotation } label: {
                        Label(source == nil ? "Share with a Club" : "Share with a Standalone Club", systemImage: "person.2")
                    }
                }
            }
        }
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            Button(role: .destructive) {
                model.annotationController.removeAnnotation(annotation)
            } label: {
                Label("Remove", systemImage: "trash")
            }
        }
    }

    private var annotationFilterBar: some View {
        VStack(alignment: .leading, spacing: 8) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(ReaderAnnotationFilter.allCases) { filter in
                        HearthChip(title: filter.title, isSelected: annotationFilter == filter) {
                            PlatformHaptics.selection()
                            annotationFilter = filter
                        }
                    }
                }
                .padding(.horizontal, 20)
            }

            if annotationColorFilters.count > 1 {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 10) {
                        Button {
                            PlatformHaptics.selection()
                            annotationColorFilter = nil
                        } label: {
                            Text("All colors")
                                .font(.hearthUI(13, weight: annotationColorFilter == nil ? .semibold : .medium))
                                .foregroundStyle(annotationColorFilter == nil ? hearth.ember : hearth.textSecondary)
                                .frame(minHeight: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(PressableStyle())
                        .accessibilityAddTraits(annotationColorFilter == nil ? .isSelected : [])

                        ForEach(annotationColorFilters, id: \.self) { hex in
                            Button {
                                PlatformHaptics.selection()
                                annotationColorFilter = annotationColorFilter == hex ? nil : hex
                            } label: {
                                Image(systemName: ReaderInkMeaning.shapeSymbol(forHex: hex))
                                    .font(.hearthUI(15))
                                    .foregroundStyle(Color(legacyHexString: hex) ?? hearth.ember)
                                    .frame(width: 30, height: 30)
                                    .overlay {
                                        Circle().strokeBorder(
                                            annotationColorFilter == hex ? hearth.text : hearth.hairline,
                                            lineWidth: annotationColorFilter == hex ? 2 : 1
                                        )
                                    }
                                    .frame(width: 44, height: 44)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(PressableStyle())
                            .accessibilityLabel("Show \(palette.label(forHex: hex).lowercased()) annotations")
                            .accessibilityAddTraits(annotationColorFilter == hex ? .isSelected : [])
                        }
                    }
                    .padding(.horizontal, 20)
                }
            }
        }
        .padding(.bottom, 8)
    }

    private var filteredAnnotations: [ReaderAnnotation] {
        model.annotationController.annotations
            .filter { annotation in
                switch annotationFilter {
                case .all: true
                case .notes: annotation.note?.isEmpty == false
                case .highlights: annotation.style == .highlight
                case .underlines: annotation.style == .underline
                case .marks: annotation.style == .strikethrough || annotation.style == .squiggly
                }
            }
            .filter { annotation in
                annotationColorFilter == nil || annotation.colorHex == annotationColorFilter
            }
            .filter { annotation in
                guard let studyCollection, let members = study.collections.first(where: { $0.id == studyCollection }) else { return true }
                return members.contains(studyItem(annotation).id)
            }
            .filter { annotation in
                matchesQuery([
                    annotation.text,
                    annotation.note,
                    annotation.chapterTitle,
                    annotation.style.label,
                    annotation.formattedTimestamp,
                ] + study.collections.filter { $0.contains(studyItem(annotation).id) }.map(\.name))
            }
            .sorted { $0.position < $1.position }
    }

    private var annotationColorFilters: [String] {
        Array(Set(model.annotationController.annotations.map(\.colorHex))).sorted()
    }

    private func annotationCaption(_ annotation: ReaderAnnotation) -> String {
        var parts = [annotation.style.label, "\(Int((annotation.position * 100).rounded()))%"]
        if let chapter = annotation.chapterTitle, !chapter.isEmpty {
            parts.append(chapter)
        }
        parts.append(annotation.formattedTimestamp)
        return parts.joined(separator: " · ")
    }

    private func matchesQuery(_ values: [String?]) -> Bool {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return true }
        return values.compactMap(\.self).contains { $0.localizedCaseInsensitiveContains(trimmed) }
    }

    private func copy(_ annotation: ReaderAnnotation) {
        var parts = [annotation.text]
        if let note = annotation.note, !note.isEmpty {
            parts.append(note)
        }
        UIPasteboard.general.string = parts.joined(separator: "\n\n")
        PlatformHaptics.impact(.light)
    }

    private func emptyNote(_ text: String) -> some View {
        VStack {
            Spacer()
            Text(text)
                .font(.hearthDisplay(16, weight: .regular))
                .foregroundStyle(hearth.textSecondary)
            Spacer()
        }
        .frame(maxWidth: .infinity)
    }
}

private enum ReaderContentsTab: CaseIterable {
    case toc, bookmarks, notes, notebook

    var title: String {
        switch self {
        case .toc: "Contents"
        case .bookmarks: "Bookmarks"
        case .notes: "Notes"
        case .notebook: "Notebook"
        }
    }

    var searchPrompt: String {
        switch self {
        case .bookmarks: "Search bookmarks…"
        case .notebook: "Search notebook…"
        case .toc, .notes: "Search notes…"
        }
    }
}

private enum ReaderBookmarkFilter: CaseIterable, Identifiable {
    case all, notes

    var id: Self { self }
    var title: String {
        switch self {
        case .all: "All"
        case .notes: "With notes"
        }
    }
}

private enum ReaderAnnotationFilter: CaseIterable, Identifiable {
    case all, notes, highlights, underlines, marks

    var id: Self { self }
    var title: String {
        switch self {
        case .all: "All"
        case .notes: "With notes"
        case .highlights: "Highlights"
        case .underlines: "Underlines"
        case .marks: "Marks"
        }
    }
}

private struct ReaderBookmarkEditorPresentation: Identifiable {
    let id = UUID()
    let bookmark: Bookmark?
    let context: String
}

private struct ReaderAnnotationEditorPresentation: Identifiable {
    let id = UUID()
    let annotation: ReaderAnnotation
}

private struct ReaderBookmarkEditorSheet: View {
    let presentation: ReaderBookmarkEditorPresentation
    let onSave: (String, String?) -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var title: String
    @State private var note: String
    @FocusState private var titleFocused: Bool

    init(presentation: ReaderBookmarkEditorPresentation, onSave: @escaping (String, String?) -> Void) {
        self.presentation = presentation
        self.onSave = onSave
        _title = State(initialValue: presentation.bookmark?.title ?? "")
        _note = State(initialValue: presentation.bookmark?.note ?? "")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Overline(presentation.bookmark == nil ? "New bookmark" : "Edit bookmark")

            if !presentation.context.isEmpty {
                Text(presentation.context)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .lineLimit(2)
            }

            VStack(spacing: 10) {
                TextField("", text: $title, prompt: Text("Title").font(.hearthDisplay(16, weight: .regular)))
                    .font(.hearthUI(16))
                    .foregroundStyle(hearth.text)
                    .focused($titleFocused)
                    .textInputAutocapitalization(.sentences)
                    .padding(14)
                    .background(editorFieldBackground)

                TextField("", text: $note, prompt: Text("Note").font(.hearthDisplay(16, weight: .regular)), axis: .vertical)
                    .font(.hearthUI(16))
                    .foregroundStyle(hearth.text)
                    .lineLimit(3...6)
                    .padding(14)
                    .background(editorFieldBackground)
            }

            HStack {
                Spacer()
                EmberButton(title: presentation.bookmark == nil ? "Save Bookmark" : "Update Bookmark") {
                    let trimmedNote = note.trimmingCharacters(in: .whitespacesAndNewlines)
                    onSave(
                        title.trimmingCharacters(in: .whitespacesAndNewlines),
                        trimmedNote.isEmpty ? nil : trimmedNote
                    )
                    dismiss()
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 24)
        .padding(.top, 26)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(hearth.bg)
        .onAppear { titleFocused = presentation.bookmark == nil }
    }

    private var editorFieldBackground: some View {
        RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
            .fill(hearth.bgElevated)
            .overlay {
                RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                    .strokeBorder(hearth.hairline, lineWidth: 1)
            }
    }
}

struct ReaderAnnotationEditorSheet: View {
    let annotation: ReaderAnnotation
    let onSave: (ReaderAnnotationStyle, String, String?) -> Void
    let onRemove: () -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var style: ReaderAnnotationStyle
    @State private var colorHex: String
    @State private var note: String
    @State private var previewsNote = false
    @FocusState private var noteFocused: Bool

    @Environment(\.profileSession) private var session
    private var palette: ReaderMarkupPalette { ReaderMarkupPalette(defaults: session?.defaults ?? .standard) }
    private var inks: [String] { palette.inks.map(\.hex) }

    init(
        annotation: ReaderAnnotation,
        onSave: @escaping (ReaderAnnotationStyle, String, String?) -> Void,
        onRemove: @escaping () -> Void
    ) {
        self.annotation = annotation
        self.onSave = onSave
        self.onRemove = onRemove
        _style = State(initialValue: annotation.style)
        _colorHex = State(initialValue: annotation.colorHex)
        _note = State(initialValue: annotation.note ?? "")
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                Overline("Edit note")

                Text(annotation.text)
                    .font(.hearthDisplay(16, weight: .regular))
                    .foregroundStyle(hearth.text)
                    .lineLimit(4)
                    .padding(.leading, 12)
                    .overlay(alignment: .leading) {
                        RoundedRectangle(cornerRadius: 1)
                            .fill(Color(legacyHexString: colorHex) ?? hearth.ember)
                            .frame(width: 2)
                    }

                VStack(alignment: .leading, spacing: 10) {
                    Overline("Style")
                    HStack(spacing: 8) {
                        ForEach(ReaderAnnotationStyle.allCases) { option in
                            HearthChip(title: option.label, isSelected: style == option) {
                                PlatformHaptics.selection()
                                style = option
                            }
                        }
                    }
                }

                VStack(alignment: .leading, spacing: 10) {
                    Overline("Meaning")
                    HStack(spacing: 6) {
                        ForEach(colorOptions, id: \.self) { hex in
                            Button {
                                PlatformHaptics.selection()
                                colorHex = hex
                            } label: {
                                Image(systemName: ReaderInkMeaning.shapeSymbol(forHex: hex))
                                    .font(.hearthUI(17))
                                    .foregroundStyle(Color(legacyHexString: hex) ?? hearth.ember)
                                    .frame(width: 34, height: 34)
                                    .overlay {
                                        Circle().strokeBorder(
                                            colorHex == hex ? hearth.text : hearth.hairline,
                                            lineWidth: colorHex == hex ? 2 : 1
                                        )
                                    }
                                    .frame(width: 44, height: 44)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(PressableStyle())
                            .accessibilityLabel(palette.label(forHex: hex))
                            .accessibilityAddTraits(colorHex == hex ? .isSelected : [])
                        }
                    }
                    Text(palette.label(forHex: colorHex))
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                }

                VStack(alignment: .leading, spacing: 8) {
                    HStack(spacing: 8) {
                        HearthChip(title: "Write", isSelected: !previewsNote) {
                            previewsNote = false
                            noteFocused = true
                        }
                        HearthChip(title: "Preview", isSelected: previewsNote) {
                            noteFocused = false
                            previewsNote = true
                        }
                        .disabled(note.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                    Group {
                        if previewsNote {
                            Text(ReaderStudyMarkdown.attributed(note))
                                .font(.hearthUI(16))
                                .foregroundStyle(hearth.text)
                                .tint(hearth.ember)
                                .textSelection(.enabled)
                                .frame(maxWidth: .infinity, minHeight: 96, alignment: .topLeading)
                                .accessibilityLabel("Note preview")
                                .accessibilityValue(ReaderStudyMarkdown.plainText(note))
                        } else {
                            TextField("", text: $note, prompt: Text("Note").font(.hearthDisplay(16, weight: .regular)), axis: .vertical)
                                .font(.hearthUI(16))
                                .foregroundStyle(hearth.text)
                                .focused($noteFocused)
                                .lineLimit(4...8)
                        }
                    }
                    .padding(14)
                    .background {
                        RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                            .fill(hearth.bgElevated)
                            .overlay {
                                RoundedRectangle(cornerRadius: Hearth.radiusCover, style: .continuous)
                                    .strokeBorder(hearth.hairline, lineWidth: 1)
                            }
                    }
                    Text(verbatim: "Markdown: **bold**, *italic*, `code`, [link](https://…)")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textTertiary)
                }

                HStack {
                    Button(role: .destructive) {
                        onRemove()
                        dismiss()
                    } label: {
                        Label("Remove", systemImage: "trash")
                            .font(.hearthUI(14, weight: .semibold))
                            .foregroundStyle(hearth.statusError)
                    }
                    .buttonStyle(PressableStyle())
                    Spacer()
                    EmberButton(title: "Update Note") {
                        let trimmed = note.trimmingCharacters(in: .whitespacesAndNewlines)
                        onSave(style, colorHex, trimmed.isEmpty ? nil : trimmed)
                        dismiss()
                    }
                }
            }
            .padding(.horizontal, 24)
            .padding(.top, 26)
            .padding(.bottom, 28)
        }
        .background(hearth.bg)
        .onAppear { noteFocused = annotation.note?.isEmpty == false }
    }

    private var colorOptions: [String] {
        if inks.contains(annotation.colorHex) {
            return inks
        }
        return [annotation.colorHex] + inks
    }
}

struct ReaderSearchTray: View {
    @ObservedObject var model: ClassicReaderModel
    var initialQuery: String? = nil

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""
    @State private var selectedResult = false
    @State private var hideUnread = false

    private var service: EbookSearchService { model.searchService }

    var body: some View {
        VStack(spacing: 0) {
            if service.isSearching && service.results.isEmpty {
                Spacer()
                ProgressView()
                    .tint(hearth.ember)
                Spacer()
            } else if service.results.isEmpty {
                Spacer()
                if !service.query.isEmpty {
                    Text("Nothing found for “\(service.query)”.")
                        .font(.hearthDisplay(16, weight: .regular))
                        .foregroundStyle(hearth.textSecondary)
                        .padding(.horizontal, 32)
                        .multilineTextAlignment(.center)
                }
                Spacer()
            } else {
                if service.anchor != nil {
                    Toggle("Hide unread", isOn: $hideUnread)
                        .font(.hearthUI(14, weight: .medium))
                        .foregroundStyle(hearth.textSecondary)
                        .tint(hearth.ember)
                        .accessibilityHint("Hides results after your current place and results whose place is unknown")
                        .padding(.horizontal, 24)
                        .padding(.bottom, 6)
                }
                let listing = ReaderSearchPlacement.listing(
                    service.results,
                    anchor: service.anchor,
                    place: \.place,
                    hideUnread: hideUnread
                )
                ScrollViewReader { proxy in
                    List {
                        ForEach(Array(listing.rows.enumerated()), id: \.offset) { _, row in
                            switch row {
                            case .yourPlace:
                                yourPlaceDivider
                                    .id(Self.yourPlaceID)
                            case let .hit(result, side):
                                resultRow(result, side: side)
                            }
                        }
                        if listing.hiddenCount > 0 {
                            Text(listing.hiddenCount == 1 ? "1 result ahead hidden" : "\(listing.hiddenCount) results ahead hidden")
                                .font(.hearthUI(13))
                                .foregroundStyle(hearth.textTertiary)
                                .listRowBackground(Color.clear)
                                .listRowSeparator(.hidden)
                        }
                    }
                    .listStyle(.plain)
                    .scrollContentBackground(.hidden)
                    .onChange(of: service.isSearching) { _, searching in
                        guard !searching, service.anchor != nil else { return }
                        proxy.scrollTo(Self.yourPlaceID, anchor: .center)
                    }
                    .onAppear {
                        guard service.anchor != nil else { return }
                        proxy.scrollTo(Self.yourPlaceID, anchor: .center)
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .background(hearth.bg)
        .hearthPresentationBackground()
        .hearthSearch(text: $query, prompt: "Find in this book…", aboveMantel: false, initiallyExpanded: true)
        .onAppear { query = initialQuery ?? service.query }
        .task(id: query) {
            try? await Task.sleep(for: .milliseconds(250))
            guard !Task.isCancelled else { return }
            model.search(query: query)
        }
        .onDisappear {
            if !selectedResult {
                model.clearSearchDecoration()
            }
        }
    }

    private static let yourPlaceID = "reader-search-your-place"

    private var yourPlaceDivider: some View {
        HStack(spacing: 10) {
            Rectangle().fill(hearth.ember).frame(height: 1)
            Text("Your place")
                .font(.hearthUI(12, weight: .semibold))
                .foregroundStyle(hearth.ember)
                .fixedSize()
            Rectangle().fill(hearth.ember).frame(height: 1)
        }
        .padding(.vertical, 2)
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Your place. Results above are behind you; results below are ahead.")
        .accessibilityAddTraits(.isHeader)
    }

    private func resultRow(_ result: EbookSearchResult, side: ReaderSearchSide) -> some View {
        Button {
            selectedResult = true
            model.navigateTo(searchResult: result)
            dismiss()
        } label: {
            VStack(alignment: .leading, spacing: 4) {
                if let chapter = result.chapterTitle, !chapter.isEmpty {
                    Overline(chapter)
                }
                (Text(result.contextBefore)
                    + Text(result.text).bold().foregroundStyle(hearth.ember)
                    + Text(result.contextAfter))
                    .font(.hearthDisplay(15, weight: .regular))
                    .foregroundStyle(hearth.text)
                    .lineLimit(3)
            }
            .padding(.vertical, 3)
        }
        .accessibilityValue(side == .read ? "Before your place" : side == .unread ? "Ahead of your place" : "")
        .listRowBackground(Color.clear)
        .listRowSeparatorTint(hearth.hairline)
    }
}
