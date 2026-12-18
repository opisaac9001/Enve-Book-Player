import Foundation
import Testing
@testable import enve

@MainActor
struct HardcoverReconciliationTests {
    private func location() -> URL {
        FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString).appendingPathComponent("state.json")
    }

    private func entry(_ field: HardcoverReconciliationField, before: Double?, after: Double?,
                       outcome: HardcoverReconciliationEntry.Outcome = .applied) -> HardcoverReconciliationEntry {
        HardcoverReconciliationEntry(localKey: "book", remoteId: 7, title: "Fixture", field: field,
            direction: .toHardcover, before: before, after: after, outcome: outcome, automatic: false)
    }

    private func snapshot(status: Int? = nil, progress: Double? = nil, protected: Bool = false) -> HardcoverLibrarySnapshot {
        HardcoverLibrarySnapshot(status: status, rating: nil, progress: progress, hardcoverBookId: nil, hardcoverSlug: nil,
            updatedAt: nil, protectedStatus: protected, canStatus: true, canRate: true, canProgress: true)
    }

    private func change(_ field: HardcoverReconciliationField, local: Double?, remote: Double?,
                        suggested: HardcoverReconciliationDirection? = nil, warning: String? = nil) -> HardcoverChange {
        HardcoverChange(field: field.rawValue, local: local, remote: remote, canImport: true, canExport: true,
                        suggested: suggested?.rawValue, warning: warning)
    }

    @Test func settingsHistoryAndRejectionsPersistPerFile() throws {
        let url = location()
        defer { try? FileManager.default.removeItem(at: url.deletingLastPathComponent()) }
        let store = HardcoverReconciliationStore(url: url)
        try store.update {
            $0.settings.setPolicy(.newest, for: .rating)
            $0.settings.setEnabled(false, for: .progress)
            $0.rejected.insert(HardcoverReconciliationState.rejectionKey("book", remoteId: nil))
            $0.record(entry(.rating, before: 3, after: 4))
        }
        let restored = HardcoverReconciliationStore(url: url).state
        #expect(restored.settings.policy(.rating) == .newest)
        #expect(!restored.settings.isEnabled(.progress))
        #expect(!restored.settings.automatic)
        #expect(restored.rejected == ["book:*"])
        #expect(restored.history.count == 1)
        #expect(HardcoverReconciliationStore(url: location()).state.settings.policy(.status) == .missing)
    }

    @Test func unreadableStateIsNeverOverwritten() throws {
        let url = location()
        defer { try? FileManager.default.removeItem(at: url.deletingLastPathComponent()) }
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data("not json".utf8).write(to: url)
        let store = HardcoverReconciliationStore(url: url)
        #expect(store.loadError != nil)
        #expect(throws: HardcoverReconciliationError.self) { try store.update { $0.settings.automatic = true } }
        #expect(try String(contentsOf: url, encoding: .utf8) == "not json")
    }

    @Test func historyIsBoundedNewestFirst() {
        var state = HardcoverReconciliationState()
        for index in 0..<(HardcoverReconciliationState.historyLimit + 5) {
            state.record(entry(.rating, before: Double(index), after: 5))
        }
        #expect(state.history.count == HardcoverReconciliationState.historyLimit)
        #expect(state.history.first?.before == Double(HardcoverReconciliationState.historyLimit + 4))
    }

    @Test func undoOnlyForNonNilValuesThatCannotResetReads() {
        #expect(entry(.rating, before: 3, after: 4).canUndo)
        #expect(!entry(.rating, before: nil, after: 4).canUndo)
        #expect(!entry(.status, before: 2, after: 3).canUndo)
        #expect(entry(.status, before: 1, after: 2).canUndo)
        #expect(!entry(.progress, before: 0.4, after: 1).canUndo)
        #expect(entry(.progress, before: 0.2, after: 0.4).canUndo)
        #expect(!entry(.rating, before: 3, after: 4, outcome: .failed).canUndo)
        #expect(!entry(.rating, before: 3, after: 4, outcome: .undone).canUndo)
    }

    @Test func completedHardcoverReadIsNeverReset() {
        let remote = HardcoverTransferBook(id: 7, title: "Fixture", status: 3, progress: 1,
            reads: [HardcoverTransferRead(id: 1, started: "2026-01-01", finished: "2026-02-01")])
        let status = HardcoverReconciliationPlanner.make(localKey: "book", field: .status,
            change: change(.status, local: 2, remote: 3), snapshot: snapshot(status: 2), remote: remote)
        #expect(!status.directions.contains(.toHardcover))
        #expect(!status.warnings.isEmpty)
        let progress = HardcoverReconciliationPlanner.make(localKey: "book", field: .progress,
            change: change(.progress, local: 0.3, remote: 1), snapshot: snapshot(progress: 0.3), remote: remote)
        #expect(progress.directions == [.toEnve])
    }

    @Test func unsupportedValuesAreBlockedBeforeApplying() {
        var local = snapshot()
        local.writableStatuses = [2, 3]
        let remote = HardcoverTransferBook(id: 7, title: "Fixture", status: 4, rating: 3.5)
        let changes = HardcoverReconciliationPlanner.changes(localKey: "book", snapshot: local, remote: remote, settings: .init())
        #expect(changes.count == 2)
        #expect(changes.allSatisfy { $0.directions.isEmpty && $0.blockReason != nil && !$0.isSafeMissing })
    }

    @Test func protectedLocalStateIsNotImported() {
        let remote = HardcoverTransferBook(id: 7, title: "Fixture", status: 1)
        let planned = HardcoverReconciliationPlanner.make(localKey: "book", field: .status,
            change: change(.status, local: 2, remote: 1, suggested: .toEnve), snapshot: snapshot(status: 2, protected: true),
            remote: remote)
        #expect(planned.directions == [.toHardcover])
        #expect(planned.suggested == nil)
        #expect(planned.needsReview)
    }

    @Test func onlyWarningFreeFillsOfEmptySidesAreSafe() {
        let remote = HardcoverTransferBook(id: 7, title: "Fixture", rating: 4)
        let fill = HardcoverReconciliationPlanner.make(localKey: "book", field: .rating,
            change: change(.rating, local: nil, remote: 4, suggested: .toEnve), snapshot: snapshot(), remote: remote)
        #expect(fill.isSafeMissing)
        let overwrite = HardcoverReconciliationPlanner.make(localKey: "book", field: .rating,
            change: change(.rating, local: 2, remote: 4, suggested: .toEnve), snapshot: snapshot(), remote: remote)
        #expect(!overwrite.isSafeMissing)
        let warned = HardcoverReconciliationPlanner.make(localKey: "book", field: .rating,
            change: change(.rating, local: nil, remote: 4, suggested: .toEnve, warning: "Check"), snapshot: snapshot(), remote: remote)
        #expect(!warned.isSafeMissing)
        #expect(warned.needsReview)
    }
}
