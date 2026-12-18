#if os(iOS)
import Foundation

enum HardcoverInsightsError: LocalizedError {
    case accountChanged
    case notOnShelf
    case emptyReview
    case unreadable

    var errorDescription: String? {
        switch self {
        case .emptyReview: "Write something before publishing."
        case .accountChanged: "The Hardcover account changed. Nothing was sent."
        case .notOnShelf: "This book is no longer on your Hardcover shelves."
        case .unreadable: "Saved Hardcover insights could not be opened. They have been kept."
        }
    }
}

enum HardcoverReviewPublishOutcome: Equatable {
    case published
    case conflict(remote: String?)
}

@MainActor
@Observable
final class HardcoverInsightsStore {

    let account: String
    private(set) var archive = HardcoverInsightsArchive()
    private(set) var loadError: String?
    private let url: URL
    private let currentAccount: @MainActor () -> String?

    init(directory: URL, account: String, currentAccount: @escaping @MainActor () -> String?) {
        self.account = account
        self.currentAccount = currentAccount
        url = directory.appendingPathComponent("insights-\(account).json")
        do {
            if FileManager.default.fileExists(atPath: url.path) {
                archive = try JSONDecoder().decode(HardcoverInsightsArchive.self, from: Data(contentsOf: url))
            }
        } catch { loadError = HardcoverInsightsError.unreadable.localizedDescription }
    }

    static func current() -> HardcoverInsightsStore? {
        let account: @MainActor () -> String? = {
            guard HardcoverSyncService.hasProfileAccess else { return nil }
            return SettingsManager.shared.hardcoverApiKey.map(HardcoverRequestPacer.accountKey)
        }
        guard HardcoverSyncService.hasProfileAccess, let key = account() else { return nil }
        let directory = ProfileSwitchCoordinator.shared.activeSession.storage.applicationSupportDirectory
            .appendingPathComponent("Enve/Hardcover/Insights", isDirectory: true)
        return HardcoverInsightsStore(directory: directory, account: key, currentAccount: account)
    }

    var preferences: HardcoverInsightsPreferences { archive.preferences }
    var notes: [HardcoverInsightsNote] {
        archive.notes.values.sorted { $0.editedAt == $1.editedAt ? $0.remoteId < $1.remoteId : $0.editedAt > $1.editedAt }
    }

    func setPreferences(_ preferences: HardcoverInsightsPreferences) throws {
        var next = archive
        next.preferences = preferences
        next.books = next.books.map { Self.filtered($0, by: preferences) }
        if !preferences.importReviews { next.notes = next.notes.filter { $0.value.hasUnpublishedChanges } }
        if !preferences.importGoals { next.goals = [:] }
        if !preferences.friendRecommendations { next.friendPicks = nil }
        try persist(next)
    }

    /// Records a successful scan and returns the remote ids that became available since the previous scan.
    @discardableResult
    func ingest(remote: [HardcoverTransferBook], available: Set<Int>, now: Date = .now, refreshPreferences: Bool = false) throws -> Set<Int> {
        guard currentAccount() == account else { throw HardcoverInsightsError.accountChanged }
        let preferences = archive.preferences
        var next = archive
        next.books = remote.map { Self.filtered($0, by: preferences) }
        let fresh = HardcoverInsights.newlyAvailable(current: available, previous: archive.available)
        if !refreshPreferences { next.newlyAvailable = fresh }
        next.available = available
        next.scannedAt = now
        if preferences.importReviews { next.notes = Self.reconcileNotes(next.notes, with: next.books, now: now) }
        try persist(next)
        return fresh
    }

    func refreshGoals() async throws {
        guard archive.preferences.importGoals else { return }
        try ensureAccount()
        let goals = try await HardcoverInsightsSocial.annualGoals(check: ensureAccount)
        try recordGoals(goals)
    }

    func recordGoals(_ goals: [Int: HardcoverInsightsGoal]) throws {
        guard archive.preferences.importGoals else { return }
        try ensureAccount()
        var next = archive
        next.goals = goals
        try persist(next)
    }

    func refreshFriendPicks(candidates: Set<Int>) async throws {
        guard archive.preferences.friendRecommendations else { return }
        try ensureAccount()
        let picks = try await HardcoverInsightsSocial.friendPicks(candidates: candidates, check: ensureAccount)
        try recordFriendPicks(picks)
    }

    func recordFriendPicks(_ picks: [HardcoverFriendPick]) throws {
        guard archive.preferences.friendRecommendations else { return }
        try ensureAccount()
        var next = archive
        next.friendPicks = picks
        try persist(next)
    }

    func saveNote(remoteId: Int, title: String, text: String, now: Date = .now) throws {
        var next = archive
        var note = next.notes[remoteId] ?? HardcoverInsightsNote(remoteId: remoteId, title: title, text: "", baseline: nil, editedAt: now)
        note.title = title
        note.text = text
        note.editedAt = now
        next.notes[remoteId] = note
        try persist(next)
    }

    func forgetImportedData() throws {
        try persist(HardcoverInsightsArchive(preferences: archive.preferences))
    }

    func adoptRemoteReview(remoteId: Int, review: String?, now: Date = .now) throws {
        guard var note = archive.notes[remoteId] else { return }
        var next = archive
        note.text = review ?? ""
        note.baseline = HardcoverInsights.reviewText(review)
        note.editedAt = now
        next.notes[remoteId] = note
        try persist(next)
    }

    /// User-initiated requests deliberately run without `HardcoverService.syncToken`, which cancels whenever background
    /// auto-sync is off; the account is checked on both sides of the request instead.
    func withAccount<Result>(_ operation: () async throws -> Result) async throws -> Result {
        try ensureAccount()
        let result = try await operation()
        try ensureAccount()
        return result
    }

    private func ensureAccount() throws {
        guard currentAccount() == account else { throw HardcoverInsightsError.accountChanged }
    }

    /// Publishes only text the user explicitly confirmed. A review that changed on Hardcover since the note's
    /// baseline is returned as a conflict unless it is exactly the version the user already chose to replace.
    func publishReview(remoteId: Int, text: String, replacing acceptedRemote: String?? = nil) async throws -> HardcoverReviewPublishOutcome {
        guard let draft = HardcoverInsights.reviewText(text) else { throw HardcoverInsightsError.emptyReview }
        let fresh = try await withAccount { try await HardcoverService.shared.transferBook(id: remoteId) }
        guard let fresh, let userBookId = fresh.userBookId else { throw HardcoverInsightsError.notOnShelf }
        let remoteReview = HardcoverInsights.reviewText(fresh.review)
        let baseline = HardcoverInsights.reviewText(archive.notes[remoteId]?.baseline)
        if remoteReview != baseline, remoteReview != draft,
           acceptedRemote.map({ HardcoverInsights.reviewText($0) != remoteReview }) ?? true {
            return .conflict(remote: fresh.review)
        }
        try await withAccount { try await HardcoverService.shared.transferReview(userBookId: userBookId, review: draft) }
        var next = archive
        var note = next.notes[remoteId] ?? HardcoverInsightsNote(remoteId: remoteId, title: fresh.title, text: draft, baseline: nil, editedAt: .now)
        note.text = draft
        note.baseline = draft
        next.notes[remoteId] = note
        try persist(next)
        return .published
    }

    private static func reconcileNotes(_ notes: [Int: HardcoverInsightsNote], with books: [HardcoverTransferBook], now: Date) -> [Int: HardcoverInsightsNote] {
        var notes = notes
        for book in books {
            guard let review = HardcoverInsights.reviewText(book.review) else { continue }
            if var note = notes[book.id] {
                guard !note.hasUnpublishedChanges, HardcoverInsights.reviewText(note.baseline) != review else { continue }
                note.text = review
                note.baseline = review
                notes[book.id] = note
            } else {
                notes[book.id] = HardcoverInsightsNote(remoteId: book.id, title: book.title, text: review, baseline: review, editedAt: now)
            }
        }
        return notes
    }

    private static func filtered(_ book: HardcoverTransferBook, by preferences: HardcoverInsightsPreferences) -> HardcoverTransferBook {
        var book = book
        if !preferences.importReviews { book.review = nil }
        if !preferences.importLists { book.lists = [] }
        if !preferences.importRatings { book.rating = nil }
        book.reads = preferences.importHistory ? book.reads : []
        return book
    }

    private func persist(_ next: HardcoverInsightsArchive) throws {
        guard loadError == nil else { throw HardcoverInsightsError.unreadable }
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try JSONEncoder().encode(next).write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        archive = next
    }
}
#endif
