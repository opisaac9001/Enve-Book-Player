import Foundation
import Logging
@preconcurrency import ReadiumNavigator
@preconcurrency import ReadiumShared
import UIKit

@MainActor
final class ReaderAnnotationController {
    struct Context {
        let selection: ReaderSelectionSnapshot?
        let engineKind: ReaderEngineKind
        let progress: Double?
        let chapterTitle: String?
    }

    static let annotationDecorationGroup = "reader-annotations"
    static let noteIndicatorDecorationGroup = "reader-note-indicators"

    private(set) var anchorResolution: [String: Bool] = [:]

    func updateAnchorResolution(_ resolution: [String: Bool]) {
        guard anchorResolution != resolution else { return }
        onChange?()
        anchorResolution = resolution
    }

    var onChange: (() -> Void)?
    var onDecorationRefresh: (() -> Void)?
    var locationProvider: (() -> ReaderArtifactLocation?)?
    var enrichMarkLocation: ((ReaderArtifactLocation) async -> ReaderArtifactLocation)?
    var markRecovery: ReaderMarkRecovery?
    private var recoveredMarks: [String: Locator] = [:]
    var contextProvider: (() -> Context?)?
    var clearSelection: (() -> Void)?
    var markupPreferences: (() -> ReaderMarkupPreferences)?

    var editingAnnotation: ReaderAnnotation? {
        willSet { onChange?() }
    }

    /// While armed, every finished text drag is marked with the last tool instead of opening the annotate bar.
    var isPenArmed = false {
        willSet { onChange?() }
        didSet { if !isPenArmed { settler.cancel() } }
    }

    var canUndo: Bool { history.canUndo }
    var canRedo: Bool { history.canRedo }

    private var history = ReaderMarkupHistory()
    private let settler: ReaderMarkupSelectionSettler
    private var settledMark: (annotationID: String, locatorJSON: String)?

    var bookmarks: [Bookmark] { store.bookmarks }
    var annotations: [ReaderAnnotation] { store.annotations }

    let decorationTemplates: [Decoration.Style.Id: HTMLDecorationTemplate] = ReaderAnnotationController.makeDecorationTemplates()

    private let book: Book
    private let store: any ReaderArtifactsStoring
    private let sync: any ReaderNotebookSyncing
    private let persistVocab: (VocabEntry) async -> Void
    private let fillDefinition: (String, String) async -> Void
    private let defineWord: (String, String?) async -> String?

    private var bookDiagnosticID: String { DiagnosticLogSanitizer.identifier(for: book.stableId) }

    init(
        book: Book,
        store: any ReaderArtifactsStoring,
        sync: any ReaderNotebookSyncing,
        persistVocab: @escaping (VocabEntry) async -> Void,
        fillDefinition: @escaping (String, String) async -> Void,
        defineWord: @escaping (String, String?) async -> String? = {
            await DefinitionLookupService.shared.definition(for: $0, language: $1)
        },
        settler: ReaderMarkupSelectionSettler = ReaderMarkupSelectionSettler()
    ) {
        self.book = book
        self.store = store
        self.sync = sync
        self.persistVocab = persistVocab
        self.fillDefinition = fillDefinition
        self.defineWord = defineWord
        self.settler = settler
        self.store.onChange = { [weak self] in self?.onChange?() }
        settler.onSettled = { [weak self] selection, trigger in
            self?.markSettledSelection(selection, trigger: trigger)
        }
    }

    func loadBookmarks() {
        store.loadBookmarks()
    }

    private func withLocation(_ save: @escaping (ReaderArtifactLocation) -> Void) {
        guard let location = locationProvider?() else { return }
        if let enrichMarkLocation {
            Task { save(await enrichMarkLocation(location)) }
        } else {
            save(location)
        }
    }

    func addBookmark(title: String? = nil, note: String? = nil) {
        withLocation { [self] location in
            let bookmark = store.addBookmark(location: location, title: title, note: note)
            AppLogger.general.debug("Added ebook bookmark bookDiagnosticID=\(bookDiagnosticID)")
            dispatch { await $0.bookmarkAdded(bookmark) }
        }
    }

    func updateBookmark(_ bookmark: Bookmark, title: String, note: String?) {
        guard let updated = store.updateBookmark(bookmark, title: title, note: note) else { return }
        dispatch { await $0.bookmarkUpdated(updated) }
    }

    func removeBookmark(_ bookmark: Bookmark) {
        store.removeBookmark(bookmark)
        dispatch { await $0.bookmarkRemoved(bookmark) }
    }

    func loadAnnotations() {
        store.loadAnnotations()
        onDecorationRefresh?()
    }

    func addAnnotation(text: String, note: String?, style: ReaderAnnotationStyle, colorHex: String) {
        withLocation { [self] location in
            let annotation = store.addAnnotation(text: text, note: note, style: style, colorHex: colorHex, location: location)
            history.record(.added(annotation))
            onDecorationRefresh?()
            dispatch { await $0.annotationUpserted(annotation) }
        }
    }

    func addAnnotationFromSelection(style: ReaderAnnotationStyle, colorHex: String, note: String? = nil) {
        markSelection(style: style, colorHex: colorHex, note: note, clearsSelection: true)
    }

    func selectionDidChange(_ selection: ReaderSelectionSnapshot?) {
        var trigger: ReaderMarkupSelectionSettler.Trigger?
        if isPenArmed {
            trigger = .pen
        } else if markupPreferences?().autoHighlightsSettledSelection == true {
            trigger = .settled
        }
        settler.selectionChanged(selection, trigger: trigger)
        if selection == nil { settledMark = nil }
    }

    func undo() {
        guard let edit = history.popUndo() else { return }
        if !perform(edit) { history.discardLastMove(wasUndo: true) }
        onChange?()
    }

    func redo() {
        guard let edit = history.popRedo() else { return }
        if !perform(edit) { history.discardLastMove(wasUndo: false) }
        onChange?()
    }

    private func markSettledSelection(_ selection: ReaderSelectionSnapshot, trigger: ReaderMarkupSelectionSettler.Trigger) {
        guard contextProvider?()?.selection?.locatorJSON == selection.locatorJSON else { return }
        // Extending a selection that was already marked replaces that mark instead of stacking a second one.
        if let settledMark, settledMark.locatorJSON != selection.locatorJSON,
            let stale = annotations.first(where: { $0.id == settledMark.annotationID })
        {
            self.settledMark = nil
            store.removeAnnotation(stale)
            history.forget(annotationID: stale.id)
            dispatch { await $0.annotationRemoved(stale) }
        }
        let tool = markupPreferences?().tool ?? .standard
        // A settled highlight keeps the selection so copy, define and the annotate bar still work on it.
        markSelection(style: tool.style, colorHex: tool.colorHex, note: nil, clearsSelection: trigger == .pen)
    }

    private func markSelection(style: ReaderAnnotationStyle, colorHex: String, note: String?, clearsSelection: Bool) {
        guard let context = contextProvider?(), let selection = context.selection else { return }
        let text = selection.locator.text.highlight ?? ""
        guard !text.isEmpty else { return }

        if let settledMark, settledMark.locatorJSON == selection.locatorJSON,
            let existing = annotations.first(where: { $0.id == settledMark.annotationID })
        {
            updateAnnotation(existing, style: style, colorHex: colorHex, note: note)
            if clearsSelection { clearSelection?() }
            return
        }

        let position =
            selection.locator.locations.totalProgression
            ?? selection.locator.locations.progression
            ?? context.progress ?? 0
        let engineLocator =
            EpubLocationBridge.markingSourceEngine(
                context.engineKind,
                in: selection.locatorJSON
            ) ?? selection.locatorJSON
        let locator = EpubLocationBridge.markingEPUBCFI(selection.epubCFI, in: engineLocator) ?? engineLocator

        let annotation = store.addAnnotation(
            text: text,
            note: note,
            style: style,
            colorHex: colorHex,
            location: ReaderArtifactLocation(
                position: position,
                locator: markRecovery?.stamp(locator) ?? locator,
                chapterTitle: context.chapterTitle?.isEmpty == false ? context.chapterTitle : nil
            )
        )
        history.record(.added(annotation))
        if markupPreferences?().capturesSelectedVocabulary == true, Self.isVocabularyCandidate(text),
            let entry = vocabEntryFromSelection()
        {
            saveVocab(entry)
        }
        onDecorationRefresh?()
        if clearsSelection {
            settledMark = nil
            clearSelection?()
        } else {
            settledMark = (annotation.id, selection.locatorJSON)
        }
        dispatch { await $0.annotationUpserted(annotation) }
    }

    static func isVocabularyCandidate(_ text: String) -> Bool {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let words = trimmed.split(whereSeparator: \.isWhitespace)
        return (1...3).contains(words.count) && trimmed.count <= 40 && trimmed.contains(where: \.isLetter)
    }

    func updateAnnotation(
        _ annotation: ReaderAnnotation,
        style: ReaderAnnotationStyle? = nil,
        colorHex: String? = nil,
        note: String? = nil,
        replaceNote: Bool = false
    ) {
        guard
            let before = annotations.first(where: { $0.id == annotation.id }),
            let updated = store.updateAnnotation(
                annotation,
                style: style,
                colorHex: colorHex,
                note: note,
                replaceNote: replaceNote,
                chapterTitle: contextProvider?()?.chapterTitle
            )
        else { return }
        if (before.style, before.colorHex, before.note) != (updated.style, updated.colorHex, updated.note) {
            history.record(.changed(before: before, after: updated))
        }
        onDecorationRefresh?()
        dispatch { await $0.annotationUpserted(updated) }
    }

    func removeAnnotation(_ annotation: ReaderAnnotation) {
        let removed = annotations.first(where: { $0.id == annotation.id }) ?? annotation
        store.removeAnnotation(annotation)
        history.record(.removed(removed))
        if editingAnnotation?.id == annotation.id { editingAnnotation = nil }
        onDecorationRefresh?()
        dispatch { await $0.annotationRemoved(annotation) }
    }

    /// Applies a history edit without recording it. Returns false when sync has since made the edit meaningless.
    private func perform(_ edit: ReaderMarkupEdit) -> Bool {
        switch edit {
        case .added(let annotation):
            guard !annotations.contains(where: { $0.id == annotation.id }) else { return false }
            // The provider deleted its copy, so the restored mark must be created again rather than updated.
            var restored = annotation
            restored.remoteID = nil
            restored.isRemotePlaceholder = false
            restored.updatedAt = Date()
            store.replace(bookmarks: bookmarks, annotations: annotations + [restored])
            onDecorationRefresh?()
            dispatch { await $0.annotationUpserted(restored) }
        case .removed(let annotation):
            guard let current = annotations.first(where: { $0.id == annotation.id }) else { return false }
            store.removeAnnotation(current)
            if editingAnnotation?.id == current.id { editingAnnotation = nil }
            if settledMark?.annotationID == current.id { settledMark = nil }
            onDecorationRefresh?()
            dispatch { await $0.annotationRemoved(current) }
        case .changed(_, let target):
            guard let current = annotations.first(where: { $0.id == target.id }),
                let updated = store.updateAnnotation(
                    current,
                    style: target.style,
                    colorHex: target.colorHex,
                    note: target.note,
                    replaceNote: true,
                    chapterTitle: nil
                )
            else { return false }
            if editingAnnotation?.id == updated.id { editingAnnotation = updated }
            onDecorationRefresh?()
            dispatch { await $0.annotationUpserted(updated) }
        }
        return true
    }

    func vocabEntryFromSelection() -> VocabEntry? {
        guard let context = contextProvider?(), let selection = context.selection else { return nil }
        let word = selection.locator.text.highlight ?? ""
        let trimmed = word.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }

        let before = selection.locator.text.before ?? ""
        let after = selection.locator.text.after ?? ""
        let sentence = SentenceExtractor.enclosingSentence(before: before, word: trimmed, after: after)
        let position =
            selection.locator.locations.totalProgression
            ?? selection.locator.locations.progression
            ?? context.progress ?? 0

        return VocabEntry(
            bookStableId: book.stableId,
            word: trimmed,
            sentence: sentence,
            sentenceBefore: before,
            sentenceAfter: after,
            locator: selection.locatorJSON,
            position: position,
            chapterTitle: context.chapterTitle?.isEmpty == false ? context.chapterTitle : nil,
            sourceLanguage: book.language
        )
    }

    @discardableResult
    func saveVocab(_ entry: VocabEntry) -> Task<Void, Never> {
        let write = Task { await persistVocab(entry) }
        if entry.definitionSnapshot?.isEmpty ?? true {
            Task {
                await write.value
                if let definition = await defineWord(entry.word, entry.sourceLanguage) {
                    await fillDefinition(entry.id, definition)
                }
            }
        }
        return write
    }

    func syncNotebookEntriesIfNeeded() async {
        store.loadBookmarks()
        store.loadAnnotations()
        let outcome = await sync.pull(localArtifacts: {
            ReaderNotebookMerge.Snapshot(bookmarks: self.bookmarks, annotations: self.annotations)
        })
        apply(outcome)
    }

    var highlightOpacity = 0.4

    func recoverMarks(in publication: Publication) async {
        guard let markRecovery else { return }
        var recovered: [String: Locator] = [:]
        var resolved: [String: Bool] = [:]
        for annotation in annotations where markRecovery.needsRecovery(annotation.locator) {
            guard !Task.isCancelled else { return }
            let match = await markRecovery.recover(annotation.locator, selectedText: annotation.text, in: publication)
            recovered[annotation.id] = match
            resolved[annotation.id] = match != nil
        }
        guard !Task.isCancelled else { return }
        recoveredMarks = recovered
        updateAnchorResolution(resolved)
    }

    var foliateAnnotations: [ReaderAnnotation] {
        annotations.map { annotation in
            guard let recovered = recoveredMarks[annotation.id] else { return annotation }
            var copy = annotation
            copy.locator = try? recovered.jsonString()
            return copy
        }
    }

    var readiumDecorations: (annotations: [Decoration], noteIndicators: [Decoration]) {
        var decorations: [Decoration] = []
        var noteIndicators: [Decoration] = []
        for annotation in annotations {
            let locator: Locator
            if let recovered = recoveredMarks[annotation.id] {
                locator = recovered
            } else {
                guard anchorResolution[annotation.id] != false, let json = annotation.locator,
                    let portable = EpubLocationBridge.locatorForReadiumRestore(json),
                    let stored = try? Locator(jsonString: portable) else { continue }
                locator = stored
            }
            let tint = UIColor(hexString: annotation.colorHex) ?? UIColor.systemYellow
            let style: Decoration.Style
            switch annotation.style {
            case .highlight:
                style = Decoration.Style(
                    id: "enve-saved-highlight",
                    config: Decoration.Style.HighlightConfig(tint: tint.withAlphaComponent(highlightOpacity), isActive: false)
                )
            case .underline:
                style = .underline(tint: tint, isActive: false)
            case .strikethrough:
                style = Decoration.Style(
                    id: Decoration.Style.Id(rawValue: "strikethrough"),
                    config: Decoration.Style.HighlightConfig(tint: tint, isActive: false)
                )
            case .squiggly:
                style = Decoration.Style(
                    id: Decoration.Style.Id(rawValue: "squiggly"),
                    config: Decoration.Style.HighlightConfig(tint: tint, isActive: false)
                )
            }
            decorations.append(Decoration(id: annotation.id, locator: locator, style: style))

            if let note = annotation.note, !note.isEmpty {
                let noteStyle = Decoration.Style(
                    id: Decoration.Style.Id(rawValue: "note-indicator"),
                    config: Decoration.Style.HighlightConfig(tint: tint, isActive: false)
                )
                noteIndicators.append(Decoration(id: "note-\(annotation.id)", locator: locator, style: noteStyle))
            }
        }
        return (decorations, noteIndicators)
    }

    func observeDecorationInteractions(on navigator: EPUBNavigatorViewController) {
        navigator.observeDecorationInteractions(inGroup: Self.annotationDecorationGroup) { [weak self] event in
            self?.activateAnnotation(id: event.decoration.id)
        }
        navigator.observeDecorationInteractions(inGroup: Self.noteIndicatorDecorationGroup) { [weak self] event in
            let decorationId = event.decoration.id
            self?.activateAnnotation(id: decorationId.hasPrefix("note-") ? String(decorationId.dropFirst(5)) : decorationId)
        }
    }

    func activateAnnotation(id: String) {
        guard let annotation = annotations.first(where: { $0.id == id }) else { return }
        editingAnnotation = annotation
    }

    private func dispatch(_ operation: @escaping (any ReaderNotebookSyncing) async -> ReaderNotebookSyncOutcome) {
        Task { @MainActor [sync] in
            apply(await operation(sync))
        }
    }

    private func apply(_ outcome: ReaderNotebookSyncOutcome) {
        switch outcome {
        case .unchanged:
            break
        case .bookmarkRemoteID(let localID, let remoteID):
            store.updateBookmarkRemoteID(bookmarkID: localID, remoteID: remoteID)
        case .annotationRemoteRecord(let localID, let remoteID, let updatedAt):
            store.updateAnnotationRemoteRecord(annotationID: localID, remoteID: remoteID, updatedAt: updatedAt)
        case .replace(let bookmarks, let annotations):
            store.replace(bookmarks: bookmarks, annotations: annotations)
            onDecorationRefresh?()
        case .reload:
            store.loadBookmarks()
            store.loadAnnotations()
            onDecorationRefresh?()
        }
    }

    private static func makeDecorationTemplates() -> [Decoration.Style.Id: HTMLDecorationTemplate] {
        var templates = HTMLDecorationTemplate.defaultTemplates()
        // Readium's default template replaces the tint alpha with a fixed value.
        templates["enve-saved-highlight"] = HTMLDecorationTemplate(
            layout: .boxes,
            element: { decoration in
                let config = decoration.style.config as? Decoration.Style.HighlightConfig
                let tint = config?.tint ?? UIColor.systemYellow.withAlphaComponent(0.4)
                return "<div style=\"background-color:\(tint.cssValue()) !important;border-radius:2px;\" />"
            }
        )
        templates["strikethrough"] = HTMLDecorationTemplate(
            layout: .boxes,
            element: { decoration in
                let config = decoration.style.config as? Decoration.Style.HighlightConfig
                let tint = config?.tint ?? .systemYellow
                return "<div class=\"enve-strikethrough\" style=\"--strike-color: \(tint.cssValue());\" />"
            },
            stylesheet: """
                .enve-strikethrough {
                    background: linear-gradient(
                        to bottom,
                        transparent 45%,
                        var(--strike-color) 45%,
                        var(--strike-color) 55%,
                        transparent 55%
                    ) !important;
                    border-radius: 1px;
                }
                """
        )
        templates["squiggly"] = HTMLDecorationTemplate(
            layout: .boxes,
            element: { decoration in
                let config = decoration.style.config as? Decoration.Style.HighlightConfig
                let tint = config?.tint ?? .systemYellow
                return "<div class=\"enve-squiggly\" style=\"--squiggly-color: \(tint.cssValue());\" />"
            },
            stylesheet: """
                .enve-squiggly {
                    background-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='6' height='3'%3E%3Cpath d='M0 3 Q1.5 0 3 3 Q4.5 6 6 3' fill='none' stroke='currentColor' stroke-width='1'/%3E%3C/svg%3E");
                    background-repeat: repeat-x;
                    background-position: bottom;
                    background-size: 6px 3px;
                    padding-bottom: 3px;
                    color: var(--squiggly-color);
                }
                """
        )
        templates["note-indicator"] = HTMLDecorationTemplate(
            layout: .bounds,
            element: { decoration in
                let config = decoration.style.config as? Decoration.Style.HighlightConfig
                let tint = config?.tint ?? .systemYellow
                return """
                    <div class="enve-note-indicator" style="--note-color: \(tint.cssValue());">
                        <span class="enve-note-badge">✱</span>
                    </div>
                    """
            },
            stylesheet: """
                .enve-note-indicator {
                    position: relative;
                    pointer-events: auto;
                }
                .enve-note-badge {
                    position: absolute;
                    top: -4px;
                    right: -2px;
                    font-size: 14px;
                    font-weight: bold;
                    color: var(--note-color);
                    text-shadow: 0 0 2px rgba(0,0,0,0.3);
                    cursor: pointer;
                    z-index: 10;
                    line-height: 1;
                }
                """
        )
        return templates
    }
}
