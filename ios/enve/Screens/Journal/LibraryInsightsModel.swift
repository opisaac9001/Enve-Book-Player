#if os(iOS)
import Foundation
import Observation

@MainActor
@Observable
final class LibraryInsightsModel {
    nonisolated struct Candidate: Identifiable, Sendable {
        let book: Book
        let file: URL

        var id: String { book.stableId }
    }

    nonisolated struct Failure: Identifiable, Sendable {
        let candidate: Candidate
        let message: String

        var id: String { candidate.id }
    }

    nonisolated struct RunProgress: Equatable, Sendable {
        let completed: Int
        let total: Int
        let bookID: String
        let title: String
    }

    enum Scope { case newAndChanged, all }

    private static let preferredDifficultyKey = "libraryInsights.preferredDifficulty"

    let session: ProfileSession
    private(set) var loaded = false
    private(set) var books: [LibraryInsightsBook] = []
    private(set) var pending: [Candidate] = []
    private(set) var staleIDs: Set<String> = []
    private(set) var failures: [Failure] = []
    private(set) var progress: RunProgress?
    private(set) var storageBytes: Int64 = 0
    var languageKey = ""

    @ObservationIgnored private var candidates: [String: Candidate] = [:]
    @ObservationIgnored private var runTask: Task<Void, Never>?

    init(session: ProfileSession) {
        self.session = session
    }

    deinit {
        runTask?.cancel()
    }

    var isRunning: Bool { progress != nil }
    var downloadedCount: Int { candidates.count }
    var languages: [LibraryInsightsLanguage] { LibraryInsightsSummary.languages(books) }
    var languageBooks: [LibraryInsightsBook] { books.filter { $0.languageKey == languageKey } }

    func catalogBook(_ id: String) -> Book? { candidates[id]?.book }

    func currentBookFraction() -> Double? {
        progress.flatMap { session.bookAnalysis.progressByBookKey[$0.bookID] }
    }

    func load() async {
        let downloads = await session.engine.library.downloadedEbooks(limit: Int.max)
        let indexed = Set(session.defaults.stringArray(forKey: InsightReport.indexKey) ?? [])
        var found: [String: Candidate] = [:]
        var analyzed: [LibraryInsightsBook] = []
        var waiting: [Candidate] = []
        var stale: Set<String> = []
        for book in downloads {
            guard !Task.isCancelled, !session.isRetired else { return }
            guard let file = session.downloads.existingReaderAsset(for: book),
                file.isFileURL, file.pathExtension.lowercased() == "epub"
            else { continue }
            let candidate = Candidate(book: book, file: file)
            found[candidate.id] = candidate
            if let analysis = await session.bookAnalysis.cachedAnalysis(bookKey: candidate.id, epubURL: file, languageHint: book.language) {
                analyzed.append(await Self.summarize(book, analysis))
            } else if !failures.contains(where: { $0.id == candidate.id }) {
                waiting.append(candidate)
                if indexed.contains(candidate.id) { stale.insert(candidate.id) }
            }
        }
        guard !Task.isCancelled else { return }
        candidates = found
        books = analyzed
        pending = waiting
        staleIDs = stale
        failures.removeAll { found[$0.id] == nil }
        if !languages.contains(where: { $0.id == languageKey }), let first = languages.first {
            languageKey = first.id
        }
        loaded = true
        await refreshStorage()
    }

    func analyze(_ scope: Scope) {
        guard runTask == nil else { return }
        let targets = switch scope {
        case .newAndChanged: pending + failures.map(\.candidate)
        case .all: candidates.values.sorted { $0.book.title.localizedStandardCompare($1.book.title) == .orderedAscending }
        }
        start(targets, force: scope == .all)
    }

    func retry(_ failure: Failure) {
        guard runTask == nil else { return }
        start([failure.candidate], force: false)
    }

    func cancel() {
        runTask?.cancel()
    }

    func clearAll() async {
        runTask?.cancel()
        await runTask?.value
        await session.bookAnalysis.removeAll()
        session.defaults.removeObject(forKey: InsightReport.indexKey)
        failures.removeAll()
        await load()
    }

    func preferredDifficulty() -> Double? {
        (session.defaults.dictionary(forKey: Self.preferredDifficultyKey) as? [String: Double])?[languageKey]
    }

    func setPreferredDifficulty(_ value: Double?) {
        var stored = session.defaults.dictionary(forKey: Self.preferredDifficultyKey) as? [String: Double] ?? [:]
        stored[languageKey] = value
        session.defaults.set(stored, forKey: Self.preferredDifficultyKey)
    }

    private func start(_ targets: [Candidate], force: Bool) {
        guard !targets.isEmpty else { return }
        progress = RunProgress(completed: 0, total: targets.count, bookID: targets[0].id, title: targets[0].book.title)
        runTask = Task { [weak self] in
            for (index, candidate) in targets.enumerated() {
                guard let self, !Task.isCancelled, !self.session.isRetired else { break }
                self.progress = RunProgress(completed: index, total: targets.count, bookID: candidate.id, title: candidate.book.title)
                await self.run(candidate, force: force)
            }
            self?.progress = nil
            self?.runTask = nil
            await self?.refreshStorage()
        }
    }

    private func run(_ candidate: Candidate, force: Bool) async {
        let service = session.bookAnalysis
        if force {
            await service.invalidate(bookKey: candidate.id)
            books.removeAll { $0.id == candidate.id }
            if !pending.contains(where: { $0.id == candidate.id }) { pending.append(candidate) }
        }
        do {
            let analysis = try await service.analysis(bookKey: candidate.id, epubURL: candidate.file, languageHint: candidate.book.language)
            guard !session.isRetired else { return }
            var ids = session.defaults.stringArray(forKey: InsightReport.indexKey) ?? []
            if !ids.contains(candidate.id) {
                ids.append(candidate.id)
                session.defaults.set(ids, forKey: InsightReport.indexKey)
            }
            let summary = await Self.summarize(candidate.book, analysis)
            if let index = books.firstIndex(where: { $0.id == summary.id }) {
                books[index] = summary
            } else {
                books.append(summary)
            }
            if !languages.contains(where: { $0.id == languageKey }) { languageKey = summary.languageKey }
            pending.removeAll { $0.id == candidate.id }
            staleIDs.remove(candidate.id)
            failures.removeAll { $0.id == candidate.id }
        } catch {
            guard !Task.isCancelled, !(error is CancellationError) else { return }
            pending.removeAll { $0.id == candidate.id }
            failures.removeAll { $0.id == candidate.id }
            failures.append(Failure(candidate: candidate, message: error.localizedDescription))
        }
    }

    private func refreshStorage() async {
        storageBytes = await Self.directorySize(BookAnalysisCache(storage: session.storage).directory)
    }

    @concurrent
    private nonisolated static func summarize(_ book: Book, _ analysis: BookAnalysis) async -> LibraryInsightsBook {
        LibraryInsightsBook(book: book, analysis: analysis)
    }

    @concurrent
    private nonisolated static func directorySize(_ directory: URL) async -> Int64 {
        let keys: Set<URLResourceKey> = [.totalFileAllocatedSizeKey, .fileSizeKey]
        guard let files = FileManager.default.enumerator(at: directory, includingPropertiesForKeys: Array(keys)) else { return 0 }
        var total: Int64 = 0
        while let url = files.nextObject() as? URL {
            let values = try? url.resourceValues(forKeys: keys)
            total += Int64(values?.totalFileAllocatedSize ?? values?.fileSize ?? 0)
        }
        return total
    }
}
#endif
