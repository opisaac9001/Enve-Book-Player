#if !os(tvOS)
import Foundation
import Observation

@MainActor
@Observable
final class BookAnalysisService {
    private nonisolated struct Run {
        let id: UUID
        let bookKey: String
        let task: Task<BookAnalysis, any Error>
    }

    private(set) var progressByBookKey: [String: Double] = [:]

    @ObservationIgnored private let cache: BookAnalysisCache
    @ObservationIgnored private let limits: BookAnalysisLimits
    @ObservationIgnored private var runs: [String: Run] = [:]

    init(storage: ProfileStorageLocations, limits: BookAnalysisLimits = .standard) {
        cache = BookAnalysisCache(storage: storage)
        self.limits = limits
    }

    func isAnalyzing(bookKey: String) -> Bool {
        progressByBookKey[bookKey] != nil
    }

    func cachedAnalysis(bookKey: String, epubURL: URL, languageHint: String? = nil) async -> BookAnalysis? {
        await Self.loadCached(cache: cache, bookKey: bookKey, epubURL: epubURL, languageHint: languageHint)
    }

    /// Callers awaiting the same book and language share one run; cancelling any of them cancels it.
    func analysis(bookKey: String, epubURL: URL, languageHint: String? = nil) async throws -> BookAnalysis {
        try Task.checkCancellation()
        let runKey = "\(bookKey)\u{1F}\(languageHint ?? "")"
        let task = runs[runKey]?.task ?? startRun(runKey: runKey, bookKey: bookKey, epubURL: epubURL, languageHint: languageHint)
        return try await withTaskCancellationHandler {
            try await task.value
        } onCancel: {
            task.cancel()
        }
    }

    func invalidate(bookKey: String) async {
        for (runKey, run) in runs where run.bookKey == bookKey {
            run.task.cancel()
            runs[runKey] = nil
        }
        progressByBookKey[bookKey] = nil
        await Self.remove(cache: cache, bookKey: bookKey)
    }

    func removeAll() async {
        let pending = runs.values.map(\.task)
        pending.forEach { $0.cancel() }
        runs.removeAll()
        progressByBookKey.removeAll()
        for task in pending { _ = await task.result }
        await Self.removeAll(cache: cache)
    }

    private func startRun(runKey: String, bookKey: String, epubURL: URL, languageHint: String?) -> Task<BookAnalysis, any Error> {
        let id = UUID()
        let cache = cache
        let limits = limits
        progressByBookKey[bookKey] = progressByBookKey[bookKey] ?? 0
        let task = Task(priority: .utility) { [weak self] in
            defer { self?.finishRun(runKey: runKey, id: id) }
            return try await Self.compute(
                cache: cache,
                limits: limits,
                bookKey: bookKey,
                epubURL: epubURL,
                languageHint: languageHint
            ) { [weak self] fraction in
                await self?.report(fraction, runKey: runKey, id: id)
            }
        }
        runs[runKey] = Run(id: id, bookKey: bookKey, task: task)
        return task
    }

    private func report(_ fraction: Double, runKey: String, id: UUID) {
        guard let run = runs[runKey], run.id == id else { return }
        progressByBookKey[run.bookKey] = fraction
    }

    private func finishRun(runKey: String, id: UUID) {
        guard let run = runs[runKey], run.id == id else { return }
        runs[runKey] = nil
        if !runs.values.contains(where: { $0.bookKey == run.bookKey }) {
            progressByBookKey[run.bookKey] = nil
        }
    }

    @concurrent
    private nonisolated static func compute(
        cache: BookAnalysisCache,
        limits: BookAnalysisLimits,
        bookKey: String,
        epubURL: URL,
        languageHint: String?,
        progress: @escaping @Sendable (Double) async -> Void
    ) async throws -> BookAnalysis {
        let fingerprint = try BookAnalysisFingerprint(epubURL: epubURL, languageHint: languageHint)
        if let cached = cache.load(bookKey: bookKey, fingerprint: fingerprint) {
            return cached
        }
        let analysis = try await BookAnalysisEPUBReader.analyze(
            epubURL: epubURL,
            languageHint: languageHint,
            limits: limits,
            progress: progress
        )
        try Task.checkCancellation()
        // The result is still valid if caching fails; the next request recomputes it.
        try? cache.save(analysis, bookKey: bookKey, fingerprint: fingerprint)
        return analysis
    }

    @concurrent
    private nonisolated static func loadCached(
        cache: BookAnalysisCache,
        bookKey: String,
        epubURL: URL,
        languageHint: String?
    ) async -> BookAnalysis? {
        guard let fingerprint = try? BookAnalysisFingerprint(epubURL: epubURL, languageHint: languageHint) else { return nil }
        return cache.load(bookKey: bookKey, fingerprint: fingerprint)
    }

    @concurrent
    private nonisolated static func remove(cache: BookAnalysisCache, bookKey: String) async {
        cache.remove(bookKey: bookKey)
    }

    @concurrent
    private nonisolated static func removeAll(cache: BookAnalysisCache) async {
        cache.removeAll()
    }
}
#endif
