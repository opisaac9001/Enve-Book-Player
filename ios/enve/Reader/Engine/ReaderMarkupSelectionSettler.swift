#if os(iOS)
import Foundation
@preconcurrency import ReadiumShared

/// Waits for a text selection to stop changing before marking it, so a drag that is still extending is never committed.
@MainActor
final class ReaderMarkupSelectionSettler {
    enum Trigger: Equatable {
        case pen
        case settled
    }

    var onSettled: ((ReaderSelectionSnapshot, Trigger) -> Void)?

    private let penDelay: Duration
    private let settleDelay: Duration
    private var pending: Task<Void, Never>?
    private var pendingKey: String?
    private var committedKey: String?

    init(penDelay: Duration = .milliseconds(350), settleDelay: Duration = .milliseconds(1200)) {
        self.penDelay = penDelay
        self.settleDelay = settleDelay
    }

    func selectionChanged(_ selection: ReaderSelectionSnapshot?, trigger: Trigger?) {
        guard let selection, let trigger, Self.hasText(selection) else {
            cancel()
            if selection == nil { committedKey = nil }
            return
        }
        // Readium republishes the same selection once its CFI resolves; that must not restart the wait.
        let key = selection.locatorJSON
        guard key != committedKey, key != pendingKey || pending == nil else { return }
        pending?.cancel()
        pendingKey = key
        let delay = trigger == .pen ? penDelay : settleDelay
        pending = Task { [weak self] in
            try? await Task.sleep(for: delay)
            guard !Task.isCancelled, let self, self.pendingKey == key else { return }
            self.pending = nil
            self.pendingKey = nil
            self.committedKey = key
            self.onSettled?(selection, trigger)
        }
    }

    func cancel() {
        pending?.cancel()
        pending = nil
        pendingKey = nil
    }

    private static func hasText(_ selection: ReaderSelectionSnapshot) -> Bool {
        !(selection.locator.text.highlight ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }
}
#endif
