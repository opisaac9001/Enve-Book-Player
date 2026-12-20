import Foundation

/// Decides whether reaching the end of an ebook was deliberate reading or an accidental jump to the last page.
/// Restoring the saved location, the scrubber, search and table-of-contents moves all count as jumps.
nonisolated struct ReaderCompletionTracker: Sendable {
    enum Movement: Sendable { case pageTurn, jump }

    static let finalStretch = 0.95
    static let requiredPageTurns = 3
    static let requiredDwell: TimeInterval = 20

    private var lastJumpAt: Date?
    private var stretchEnteredAt: Date?
    private var enteredAfterJump = false
    private var pageTurnsInStretch = 0

    private(set) var reachedEndDeliberately = false

    /// True when this movement is a page turn onto the final page that follows deliberate reading.
    mutating func record(progress: Double, movement: Movement, at date: Date) -> Bool {
        let finished = evaluate(progress: progress, movement: movement, at: date)
        if finished {
            reachedEndDeliberately = true
        } else if !progress.isFinite || progress < Self.finalStretch {
            reachedEndDeliberately = false
        }
        return finished
    }

    private mutating func evaluate(progress: Double, movement: Movement, at date: Date) -> Bool {
        if movement == .jump { lastJumpAt = date }
        guard progress.isFinite, progress >= Self.finalStretch else {
            stretchEnteredAt = nil
            pageTurnsInStretch = 0
            return false
        }
        if movement == .jump || stretchEnteredAt == nil {
            stretchEnteredAt = date
            pageTurnsInStretch = 0
            enteredAfterJump = lastJumpAt.map { date.timeIntervalSince($0) < Self.requiredDwell } ?? false
        } else {
            pageTurnsInStretch += 1
        }
        guard movement == .pageTurn, progress >= Book.finishedProgressThreshold else { return false }
        guard enteredAfterJump, let entered = stretchEnteredAt else { return true }
        return pageTurnsInStretch >= Self.requiredPageTurns && date.timeIntervalSince(entered) >= Self.requiredDwell
    }
}

/// Per-profile record of which finishes have already had their private moment, so a re-read or a later visit to the
/// last page does not repeat it.
@MainActor
struct ReaderCompletionMomentStore {
    let defaults: UserDefaults

    private static let key = "reader.completionMoments"

    func hasShown(_ book: Book) -> Bool {
        moments[book.stableId] != nil
    }

    func markShown(_ book: Book, at date: Date = .now) {
        var updated = moments
        updated[book.stableId] = date.timeIntervalSince1970
        defaults.set(updated, forKey: Self.key)
    }

    func shouldPresent(for book: Book, deliberateFinish: Bool) -> Bool {
        deliberateFinish && book.mediaType == .ebook && !hasShown(book)
    }

    private var moments: [String: TimeInterval] {
        defaults.dictionary(forKey: Self.key) as? [String: TimeInterval] ?? [:]
    }
}

enum ReaderCompletionNext {
    static func next(after book: Book, in series: [Book]) -> Book? {
        let ordered = DetailSeriesOrder.sorted(series.filter { $0.stableId != book.stableId } + [book])
        guard let index = ordered.firstIndex(where: { $0.stableId == book.stableId }) else { return nil }
        let current = position(of: book)
        let later = ordered.dropFirst(index + 1).filter { candidate in
            candidate.mediaType != .podcast
                && !RediscoverPolicy.isCompleted(candidate)
                && (current == nil || position(of: candidate) != current)
        }
        guard let first = later.first else { return nil }
        let volume = position(of: first)
        return later.first { position(of: $0) == volume && $0.mediaType == book.mediaType } ?? first
    }

    private static func position(of book: Book) -> Double? {
        book.seriesSequence.flatMap { Double($0.trimmingCharacters(in: .whitespaces)) } ?? book.seriesNumber.map(Double.init)
    }
}
