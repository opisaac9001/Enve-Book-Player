#if os(iOS)
import Foundation
import ReadiumShared
import Testing
import UIKit

@testable import enve

@MainActor
struct ReaderMarkupTests {
    @Test func historyUndoReturnsTheInverseAndRedoReplaysTheEdit() {
        var history = ReaderMarkupHistory()
        let annotation = ReaderAnnotation(bookId: "book-1", text: "Passage")
        history.record(.added(annotation))

        #expect(history.popUndo() == .removed(annotation))
        #expect(history.canRedo)
        #expect(history.popRedo() == .added(annotation))
        #expect(history.canUndo)
        #expect(!history.canRedo)
    }

    @Test func historyRecordingClearsRedoAndKeepsOnlyTheNewestEdits() {
        var history = ReaderMarkupHistory()
        for index in 0..<(ReaderMarkupHistory.limit + 5) {
            history.record(.added(ReaderAnnotation(id: "a\(index)", bookId: "book-1", text: "t")))
        }
        #expect(history.undoStack.count == ReaderMarkupHistory.limit)
        #expect(history.undoStack.first?.annotationID == "a5")

        _ = history.popUndo()
        history.record(.added(ReaderAnnotation(id: "new", bookId: "book-1", text: "t")))
        #expect(!history.canRedo)

        history.forget(annotationID: "new")
        #expect(history.undoStack.last?.annotationID != "new")
    }

    @Test func paletteStartsWithTheBuiltInMeaningsAndPersistsCustomInks() {
        let palette = ReaderMarkupPalette(defaults: makeDefaults())
        #expect(palette.inks == ReaderMarkupPalette.standard)

        palette.add(UIColor(red: 1, green: 0.5, blue: 0, alpha: 1), meaning: "  Foreshadowing  ")
        #expect(palette.inks.last == ReaderMarkupInk(hex: "#FF8000", meaning: "Foreshadowing"))

        palette.rename(hex: "#fff59d", meaning: "Quote")
        #expect(palette.inks.first?.meaning == "Quote")

        palette.add(UIColor(red: 1, green: 0.5, blue: 0, alpha: 1), meaning: "Duplicate")
        #expect(palette.inks.filter { $0.hex == "#FF8000" }.count == 1)

        palette.reset()
        #expect(palette.inks == ReaderMarkupPalette.standard)
    }

    @Test func removingEveryInkFallsBackToTheStandardPalette() {
        let palette = ReaderMarkupPalette(defaults: makeDefaults())
        for ink in ReaderMarkupPalette.standard { palette.remove(hex: ink.hex) }
        #expect(palette.inks == ReaderMarkupPalette.standard)
    }

    @Test func preferencesRememberTheLastToolAndKeepCaptureOptIn() {
        let preferences = ReaderMarkupPreferences(defaults: makeDefaults())
        #expect(preferences.tool == .standard)
        #expect(!preferences.autoHighlightsSettledSelection)
        #expect(!preferences.capturesSelectedVocabulary)

        preferences.tool = ReaderMarkupTool(style: .squiggly, colorHex: "#90CAF9")
        #expect(ReaderMarkupPreferences(defaults: preferences.defaults).tool == ReaderMarkupTool(style: .squiggly, colorHex: "#90CAF9"))
    }

    @Test func recentInksPreferTheCustomPaletteOrder() {
        let inks = ReaderInkRecents.palette(recent: ["#123456"], selected: "#ABCDEF", base: ["#ABCDEF", "#000000"], slots: 4)
        #expect(inks == ["#ABCDEF", "#123456", "#000000"])
    }

    @Test func settlerWaitsForTheSelectionToStopChanging() async throws {
        let settler = ReaderMarkupSelectionSettler(penDelay: .milliseconds(20), settleDelay: .milliseconds(20))
        var settled: [String] = []
        settler.onSettled = { selection, _ in settled.append(selection.locator.text.highlight ?? "") }

        settler.selectionChanged(try makeSelection("Hel"), trigger: .pen)
        settler.selectionChanged(try makeSelection("Hello"), trigger: .pen)
        try await Task.sleep(for: .milliseconds(150))
        #expect(settled == ["Hello"])

        settler.selectionChanged(try makeSelection("Again"), trigger: .settled)
        settler.selectionChanged(nil, trigger: .settled)
        try await Task.sleep(for: .milliseconds(150))
        #expect(settled == ["Hello"])

        settler.selectionChanged(try makeSelection("Ignored"), trigger: nil)
        try await Task.sleep(for: .milliseconds(150))
        #expect(settled == ["Hello"])
    }

    @Test func undoAndRedoOfAHighlightPersistAndSync() async throws {
        let harness = MarkupHarness()
        harness.context = try harness.makeContext(highlight: "Selected words")
        harness.controller.addAnnotationFromSelection(style: .highlight, colorHex: "#FFF59D")
        let annotation = try #require(harness.store.annotations.first)
        harness.store.setRemoteID(7, for: annotation.id)

        harness.controller.undo()
        #expect(harness.store.annotations.isEmpty)
        #expect(harness.controller.canRedo)
        await harness.waitUntil { harness.sync.removed.contains(annotation.id) }

        harness.controller.redo()
        let restored = try #require(harness.store.annotations.first)
        #expect(restored.id == annotation.id)
        #expect(restored.remoteID == nil)
        await harness.waitUntil { harness.sync.upserted.filter { $0 == annotation.id }.count == 2 }
        #expect(harness.sync.upserted.filter { $0 == annotation.id }.count == 2)
    }

    @Test func undoingADeletionRestoresTheNoteAndUndoingANoteEditRevertsIt() throws {
        let harness = MarkupHarness()
        harness.location = ReaderArtifactLocation(position: 0.2, locator: "{}", chapterTitle: nil)
        harness.controller.addAnnotation(text: "Line", note: "First", style: .highlight, colorHex: "#FFF59D")
        let annotation = try #require(harness.store.annotations.first)

        harness.controller.updateAnnotation(annotation, note: "Second", replaceNote: true)
        harness.controller.removeAnnotation(try #require(harness.store.annotations.first))
        #expect(harness.store.annotations.isEmpty)

        harness.controller.undo()
        #expect(harness.store.annotations.first?.note == "Second")
        harness.controller.undo()
        #expect(harness.store.annotations.first?.note == "First")
    }

    @Test func undoSkipsAnEditThatSyncAlreadyRemoved() {
        let harness = MarkupHarness()
        harness.location = ReaderArtifactLocation(position: 0.2, locator: "{}", chapterTitle: nil)
        harness.controller.addAnnotation(text: "Line", note: nil, style: .highlight, colorHex: "#FFF59D")
        harness.store.replace(bookmarks: [], annotations: [])

        harness.controller.undo()
        #expect(!harness.controller.canUndo)
        #expect(!harness.controller.canRedo)
    }

    @Test func settledSelectionIsMarkedWithTheLastToolAndStaysSelected() async throws {
        let harness = MarkupHarness(settler: ReaderMarkupSelectionSettler(penDelay: .milliseconds(10), settleDelay: .milliseconds(10)))
        harness.preferences.autoHighlightsSettledSelection = true
        harness.preferences.tool = ReaderMarkupTool(style: .underline, colorHex: "#A5D6A7")
        harness.context = try harness.makeContext(highlight: "Settled")

        harness.controller.selectionDidChange(harness.context?.selection)
        await harness.waitUntil { !harness.store.annotations.isEmpty }

        let annotation = try #require(harness.store.annotations.first)
        #expect(annotation.style == .underline)
        #expect(annotation.colorHex == "#A5D6A7")
        #expect(!harness.selectionCleared)

        harness.controller.addAnnotationFromSelection(style: .highlight, colorHex: "#90CAF9")
        #expect(harness.store.annotations.count == 1)
        #expect(harness.store.annotations.first?.colorHex == "#90CAF9")
        #expect(harness.selectionCleared)
    }

    @Test func armedPenMarksAndClearsTheSelection() async throws {
        let harness = MarkupHarness(settler: ReaderMarkupSelectionSettler(penDelay: .milliseconds(10), settleDelay: .milliseconds(10)))
        harness.controller.isPenArmed = true
        harness.context = try harness.makeContext(highlight: "Pen stroke")

        harness.controller.selectionDidChange(harness.context?.selection)
        await harness.waitUntil { harness.selectionCleared }

        #expect(harness.store.annotations.map(\.text) == ["Pen stroke"])
    }

    @Test func vocabularyIsCapturedOnlyWhenOptedInForShortSelections() async throws {
        let harness = MarkupHarness()
        harness.context = try harness.makeContext(highlight: "loquacious")
        harness.controller.addAnnotationFromSelection(style: .highlight, colorHex: "#FFF59D")
        try await Task.sleep(for: .milliseconds(50))
        #expect(harness.vocabularyWrites == 0)

        harness.preferences.capturesSelectedVocabulary = true
        harness.context = try harness.makeContext(highlight: "loquacious")
        harness.controller.addAnnotationFromSelection(style: .highlight, colorHex: "#FFF59D")
        await harness.waitUntil { harness.vocabularyWrites == 1 }
        #expect(harness.vocabularyWrites == 1)

        #expect(!ReaderAnnotationController.isVocabularyCandidate("a sentence with far too many words"))
        #expect(!ReaderAnnotationController.isVocabularyCandidate("1984"))
    }
}

private func makeDefaults() -> UserDefaults {
    let suite = "ReaderMarkupTests.\(UUID().uuidString)"
    let defaults = UserDefaults(suiteName: suite)!
    defaults.removePersistentDomain(forName: suite)
    return defaults
}

private func makeSelection(_ highlight: String) throws -> ReaderSelectionSnapshot {
    let payload: [String: Any] = [
        "href": "c1.xhtml",
        "type": "application/xhtml+xml",
        "locations": ["progression": 0.5, "totalProgression": 0.6],
        "text": ["before": "", "highlight": highlight, "after": ""],
    ]
    let json = String(decoding: try JSONSerialization.data(withJSONObject: payload), as: UTF8.self)
    return ReaderSelectionSnapshot(locator: try Locator(jsonString: json), locatorJSON: json, frame: nil)
}

@MainActor
private final class MarkupHarness {
    let store = MarkupArtifactsStore()
    let sync = MarkupNotebookSync()
    let preferences = ReaderMarkupPreferences(defaults: makeDefaults())
    var controller: ReaderAnnotationController!
    var location: ReaderArtifactLocation?
    var context: ReaderAnnotationController.Context?
    var selectionCleared = false
    var vocabularyWrites = 0

    init(settler: ReaderMarkupSelectionSettler = ReaderMarkupSelectionSettler()) {
        controller = ReaderAnnotationController(
            book: Book(
                id: "book-1",
                title: "Reader",
                source: .booklore,
                backendId: "unit",
                providerId: UUID(uuidString: "037F7AEC-8674-481B-AE53-8F93B92B9401")!,
                libraryId: "library-1"
            ),
            store: store,
            sync: sync,
            persistVocab: { [weak self] _ in self?.vocabularyWrites += 1 },
            fillDefinition: { _, _ in },
            defineWord: { _, _ in nil },
            settler: settler
        )
        let preferences = preferences
        controller.markupPreferences = { preferences }
        controller.locationProvider = { [weak self] in self?.location }
        controller.contextProvider = { [weak self] in self?.context }
        controller.clearSelection = { [weak self] in
            self?.selectionCleared = true
            self?.context = nil
        }
    }

    func makeContext(highlight: String) throws -> ReaderAnnotationController.Context {
        ReaderAnnotationController.Context(selection: try makeSelection(highlight), engineKind: .readium, progress: 0.3, chapterTitle: nil)
    }

    func waitUntil(_ condition: () -> Bool) async {
        for _ in 0..<200 {
            if condition() { return }
            try? await Task.sleep(for: .milliseconds(5))
        }
    }
}

@MainActor
private final class MarkupNotebookSync: ReaderNotebookSyncing {
    private(set) var upserted: [String] = []
    private(set) var removed: [String] = []

    func pull(localArtifacts: () -> ReaderNotebookMerge.Snapshot) async -> ReaderNotebookSyncOutcome { .unchanged }
    func bookmarkAdded(_ bookmark: Bookmark) async -> ReaderNotebookSyncOutcome { .unchanged }
    func bookmarkUpdated(_ bookmark: Bookmark) async -> ReaderNotebookSyncOutcome { .unchanged }
    func bookmarkRemoved(_ bookmark: Bookmark) async -> ReaderNotebookSyncOutcome { .unchanged }

    func annotationUpserted(_ annotation: ReaderAnnotation) async -> ReaderNotebookSyncOutcome {
        upserted.append(annotation.id)
        return .unchanged
    }

    func annotationRemoved(_ annotation: ReaderAnnotation) async -> ReaderNotebookSyncOutcome {
        removed.append(annotation.id)
        return .unchanged
    }
}

@MainActor
private final class MarkupArtifactsStore: ReaderArtifactsStoring {
    var onChange: (() -> Void)?
    private(set) var bookmarks: [Bookmark] = []
    private(set) var annotations: [ReaderAnnotation] = []

    func setRemoteID(_ remoteID: Int, for id: String) {
        guard let index = annotations.firstIndex(where: { $0.id == id }) else { return }
        annotations[index].remoteID = remoteID
    }

    func loadBookmarks() {}

    func addBookmark(location: ReaderArtifactLocation, title: String?, note: String?) -> Bookmark {
        let bookmark = Bookmark(bookId: "stable-1", position: location.position, title: title ?? "Bookmark", mediaType: .ebook)
        bookmarks.append(bookmark)
        return bookmark
    }

    func removeBookmark(_ bookmark: Bookmark) {
        bookmarks.removeAll { $0.id == bookmark.id }
    }

    func updateBookmark(_ bookmark: Bookmark, title: String, note: String?) -> Bookmark? { nil }
    func updateBookmarkRemoteID(bookmarkID: String, remoteID: Int) -> Bookmark? { nil }
    func loadAnnotations() {}

    func addAnnotation(
        text: String,
        note: String?,
        style: ReaderAnnotationStyle,
        colorHex: String,
        location: ReaderArtifactLocation
    ) -> ReaderAnnotation {
        let annotation = ReaderAnnotation(
            bookId: "book-1",
            locator: location.locator,
            position: location.position,
            text: text,
            note: note,
            colorHex: colorHex,
            style: style,
            chapterTitle: location.chapterTitle
        )
        annotations.append(annotation)
        return annotation
    }

    func updateAnnotation(
        _ annotation: ReaderAnnotation,
        style: ReaderAnnotationStyle?,
        colorHex: String?,
        note: String?,
        replaceNote: Bool,
        chapterTitle: String?
    ) -> ReaderAnnotation? {
        guard let index = annotations.firstIndex(where: { $0.id == annotation.id }) else { return nil }
        if let style { annotations[index].style = style }
        if let colorHex { annotations[index].colorHex = colorHex }
        if replaceNote || note != nil { annotations[index].note = note }
        return annotations[index]
    }

    func removeAnnotation(_ annotation: ReaderAnnotation) {
        annotations.removeAll { $0.id == annotation.id }
    }

    func updateAnnotationRemoteRecord(annotationID: String, remoteID: Int, updatedAt: Date?) -> ReaderAnnotation? { nil }

    func replace(bookmarks newBookmarks: [Bookmark], annotations newAnnotations: [ReaderAnnotation]) {
        bookmarks = newBookmarks
        annotations = newAnnotations
    }
}
#endif
