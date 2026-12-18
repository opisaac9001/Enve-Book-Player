#if os(iOS)
import Observation
import Foundation

struct VocabPracticeStore {
    let defaults: UserDefaults
    private let key = "vocabulary.dailyPractice"

    func count(on date: Date = .now) -> Int {
        let day = ReadingGoalStore.dayKey(for: date, calendar: .current)
        return defaults.dictionary(forKey: key)?[day] as? Int ?? 0
    }

    func record(on date: Date = .now) {
        let day = ReadingGoalStore.dayKey(for: date, calendar: .current)
        defaults.set([day: count(on: date) + 1], forKey: key)
    }
}

enum VocabStudyMode: Equatable {
    case scheduled
    case practice
}

@MainActor
@Observable
final class VocabStudySession {
    @ObservationIgnored private let vocabulary: VocabularyEngine

    private(set) var mode: VocabStudyMode
    private(set) var queue: [VocabEntry] = []
    private(set) var currentIndex = 0
    private(set) var isGrading = false
    private(set) var graded: [(entry: VocabEntry, grade: LeitnerScheduler.Action)] = []
    private(set) var practicedCount = 0
    var isRevealed = false
    var saveFailed = false

    init(mode: VocabStudyMode, vocabulary: VocabularyEngine = EnveEngine.shared.vocabulary) {
        self.mode = mode
        self.vocabulary = vocabulary
    }

    var currentEntry: VocabEntry? {
        guard currentIndex < queue.count else { return nil }
        return queue[currentIndex]
    }

    var isEmpty: Bool { queue.isEmpty }
    var isFinished: Bool { !queue.isEmpty && currentIndex >= queue.count }
    var totalCards: Int { queue.count }
    var cardsAnswered: Int { min(currentIndex, queue.count) }
    var missedEntries: [VocabEntry] { graded.filter { $0.grade == .again }.map(\.entry) }

    func start(with entries: [VocabEntry]) {
        queue = entries
        currentIndex = 0
        isRevealed = false
        isGrading = false
        graded = []
        practicedCount = 0
    }

    func restartAsPractice(with entries: [VocabEntry]) {
        mode = .practice
        start(with: entries)
    }

    func updateDefinition(for entryID: String, _ definition: String?, onlyIfMissing: Bool) async {
        guard let idx = queue.firstIndex(where: { $0.id == entryID }) else { return }
        let trimmed = definition?.trimmingCharacters(in: .whitespacesAndNewlines)
        if onlyIfMissing && queue[idx].definitionSnapshot != nil { return }
        let value = (trimmed?.isEmpty ?? true) ? nil : trimmed
        do {
            try await vocabulary.updateDefinition(id: entryID, definition: value, onlyIfMissing: onlyIfMissing)
            if queue.indices.contains(idx), queue[idx].id == entryID { queue[idx].definitionSnapshot = value }
        } catch {
            if !onlyIfMissing { saveFailed = true }
        }
    }

    func grade(_ action: LeitnerScheduler.Action) async {
        guard mode == .scheduled, isRevealed, !isGrading, currentIndex < queue.count else { return }
        isGrading = true
        defer { isGrading = false }

        var entry = queue[currentIndex]
        let now = Date()
        let previous = entry.lastReviewedAt
        if entry.isNew { entry.firstReviewedAt = now }
        let result = LeitnerScheduler.apply(
            action: action,
            currentBox: entry.studyBox,
            currentStreak: entry.reviewStreak,
            now: now
        )
        entry.studyBox = result.newBox
        entry.nextReviewAt = result.nextReviewAt
        entry.lastReviewedAt = now
        entry.reviewStreak = result.reviewStreak
        do {
            try await vocabulary.saveReview(entry, previousReview: previous)
        } catch {
            saveFailed = true
            return
        }
        entry.definitionSnapshot = queue[currentIndex].definitionSnapshot
        queue[currentIndex] = entry
        graded.append((entry: entry, grade: action))
        advance()
    }

    func practiceNext(store: VocabPracticeStore) {
        guard mode == .practice, isRevealed, currentIndex < queue.count else { return }
        store.record()
        practicedCount += 1
        advance()
    }

    private func advance() {
        currentIndex += 1
        isRevealed = false
    }
}
#endif
