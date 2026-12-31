import Foundation
import Network
import os

nonisolated struct SeriesContinuation: Equatable, Sendable {
    struct Step: Equatable, Sendable {
        let book: Book
        let label: String?
        let isOnDevice: Bool
        let crossesSource: Bool
        let downloads: Bool
        let sourceName: String
    }

    struct Unavailable: Equatable, Sendable {
        let label: String?
        let title: String
    }

    // Why moving straight into the next comic issue waits for the reader's decision.
    nonisolated enum Stop: Equatable, Sendable {
        case gap, special, ambiguousEdition, newSource, deniedAccess, requiredDownload
    }

    let next: Step?
    let missing: [String]
    let unavailable: [Unavailable]
    // Another copy of the next entry ranks the same, so the choice between them is the reader's.
    var hasAmbiguousEdition = false

    var requiresConfirmation: Bool {
        guard let next else { return false }
        return next.crossesSource || next.downloads
    }

    var isEmpty: Bool { next == nil && unavailable.isEmpty }

    @MainActor
    func stop(after current: Book, isOnline: Bool) -> Stop? {
        guard let next else { return unavailable.isEmpty ? nil : .deniedAccess }
        if !missing.isEmpty || Self.skipsNumbers(from: current, to: next.book) { return .gap }
        if Self.isSpecial(next.book, after: current) { return .special }
        if hasAmbiguousEdition { return .ambiguousEdition }
        if next.crossesSource { return .newSource }
        if !unavailable.isEmpty { return .deniedAccess }
        if next.downloads || (!isOnline && !next.isOnDevice) { return .requiredDownload }
        return nil
    }

    // Longer runs than the planner lists by number are still a gap.
    @MainActor
    private static func skipsNumbers(from current: Book, to next: Book) -> Bool {
        guard let start = SeriesContinuationPlanner.key(of: current), let end = SeriesContinuationPlanner.key(of: next),
            start.volume == end.volume
        else { return false }
        return end.number - start.number > 1
    }

    // Specials sit outside the numbered run, either in their own section or between whole issue numbers.
    @MainActor
    private static func isSpecial(_ next: Book, after current: Book) -> Bool {
        guard next.isComic else { return false }
        if next.comicMetadata?.section == .specials, current.comicMetadata?.section != .specials { return true }
        guard let from = current.comicMetadata?.issueOrder, let to = next.comicMetadata?.issueOrder else { return false }
        return from == from.rounded() && to != to.rounded()
    }
}

nonisolated struct ComicContinuationConditions: Equatable, Sendable {
    var optedIn: Bool
    var offerShown: Bool
    var isOnline: Bool
    var allowsData: Bool
    var isLowPowerMode: Bool
    var isUnderThermalPressure: Bool
    // Bytes the process may still allocate, when the system reports it.
    var availableMemory: Int?
}

enum ComicContinuationPrefetchPolicy {
    static let minimumAvailableMemory = 96 * 1024 * 1024

    // One opening page may be readied only for an issue the reader could continue into without a decision.
    static func allowsPrefetch(
        of plan: SeriesContinuation,
        after current: Book,
        conditions: ComicContinuationConditions
    ) -> Bool {
        guard conditions.optedIn, conditions.offerShown, current.isComic,
            let next = plan.next, next.book.isComic, !next.isOnDevice,
            plan.stop(after: current, isOnline: conditions.isOnline) == nil,
            conditions.isOnline, conditions.allowsData,
            !conditions.isLowPowerMode, !conditions.isUnderThermalPressure
        else { return false }
        if let available = conditions.availableMemory, available < minimumAvailableMemory { return false }
        return true
    }
}

struct SeriesContinuationProbe {
    var isOnDevice: (Book) -> Bool
    var canOpen: (Book) -> Bool
    var needsDownload: (Book) -> Bool
    var sourceName: (Book) -> String
}

enum SeriesContinuationPlanner {
    static let maximumMissingRun = 12

    static func plan(after current: Book, in members: [Book], probe: SeriesContinuationProbe) -> SeriesContinuation {
        let comic = current.isComic
        let section = current.comicMetadata?.section
        let candidates = members.filter { book in
            book.stableId != current.stableId
                && book.mediaType != .podcast
                && !book.isPodcastEpisode
                && book.isComic == comic
                && (!comic || book.comicMetadata?.section == section)
        }

        let groups: [[Book]]
        if let currentKey = key(of: current) {
            let later = candidates.compactMap { book -> (Key, Book)? in
                guard let key = key(of: book), key > currentKey else { return nil }
                return (key, book)
            }
            groups = Dictionary(grouping: later) { $0.0 }
                .sorted { $0.key < $1.key }
                .map { $0.value.map { $0.1 } }
        } else if let index = members.firstIndex(where: { $0.stableId == current.stableId }) {
            // Without positions, the caller's order is the only order there is.
            let following = Set(members[(index + 1)...].map(\.stableId))
            groups = candidates.filter { following.contains($0.stableId) }.map { [$0] }
        } else {
            groups = []
        }

        var unavailable: [SeriesContinuation.Unavailable] = []
        var next: SeriesContinuation.Step?
        var ambiguous = false
        for group in groups {
            guard !group.contains(where: { RediscoverPolicy.isCompleted($0) }) else { continue }
            let ranked = group.filter { $0.mediaType == .ebook }.sorted { preferred($0, over: $1, current: current, probe: probe) }
            let openable = ranked.filter(probe.canOpen)
            if let best = openable.first {
                next = step(for: best, after: current, probe: probe)
                ambiguous = openable.dropFirst().contains { ranksEqually($0, best, current: current, probe: probe) }
                break
            }
            if let entry = ranked.first ?? group.first {
                unavailable.append(.init(label: label(of: entry), title: entry.title))
            }
        }

        return SeriesContinuation(
            next: next,
            missing: missingNumbers(after: current, before: next?.book ?? groups.last?.first, among: candidates),
            unavailable: unavailable,
            hasAmbiguousEdition: ambiguous
        )
    }

    // Copies the preference order separates only by identifier are different editions of one entry.
    private static func ranksEqually(_ lhs: Book, _ rhs: Book, current: Book, probe: SeriesContinuationProbe) -> Bool {
        rank(lhs, current: current, probe: probe) == rank(rhs, current: current, probe: probe)
            && (lhs.ebookFormat?.lowercased() == current.ebookFormat?.lowercased())
                == (rhs.ebookFormat?.lowercased() == current.ebookFormat?.lowercased())
            && lhs.canonicalProgress == rhs.canonicalProgress
    }

    static func step(for book: Book, after current: Book, probe: SeriesContinuationProbe) -> SeriesContinuation.Step {
        let onDevice = probe.isOnDevice(book)
        return SeriesContinuation.Step(
            book: book,
            label: label(of: book),
            isOnDevice: onDevice,
            crossesSource: book.providerId != current.providerId,
            downloads: !onDevice && probe.needsDownload(book),
            sourceName: probe.sourceName(book)
        )
    }

    static func missingNumbers(after current: Book, before next: Book?, among members: [Book]) -> [String] {
        guard let start = key(of: current), let next, let end = key(of: next), start.volume == end.volume,
            let low = wholeNumber(start.number), let high = wholeNumber(end.number), high - low > 1,
            high - low - 1 <= maximumMissingRun
        else { return [] }
        let present = Set(members.compactMap { book -> Int? in
            guard let key = key(of: book), key.volume == start.volume else { return nil }
            return wholeNumber(key.number)
        })
        return (low + 1..<high).filter { !present.contains($0) }.map(String.init)
    }

    nonisolated struct Key: Hashable, Comparable, Sendable {
        let volume: Double
        let number: Double

        static func < (lhs: Key, rhs: Key) -> Bool {
            lhs.volume != rhs.volume ? lhs.volume < rhs.volume : lhs.number < rhs.number
        }
    }

    static func key(of book: Book) -> Key? {
        let number = book.comicMetadata?.issueOrder
            ?? book.seriesSequence.flatMap { Double($0.trimmingCharacters(in: .whitespaces)) }
            ?? book.seriesNumber.map(Double.init)
        guard let number, number.isFinite else { return nil }
        return Key(volume: book.comicMetadata?.volumeOrder ?? 0, number: number)
    }

    static func label(of book: Book) -> String? {
        if let issue = book.comicMetadata?.issueLabel?.trimmingCharacters(in: .whitespaces), !issue.isEmpty {
            return issue
        }
        return book.seriesSequence ?? book.seriesNumber.map(String.init)
    }

    private static func preferred(_ lhs: Book, over rhs: Book, current: Book, probe: SeriesContinuationProbe) -> Bool {
        let l = rank(lhs, current: current, probe: probe)
        let r = rank(rhs, current: current, probe: probe)
        if l != r { return l < r }
        let lFormat = lhs.ebookFormat?.lowercased() == current.ebookFormat?.lowercased()
        let rFormat = rhs.ebookFormat?.lowercased() == current.ebookFormat?.lowercased()
        if lFormat != rFormat { return lFormat }
        if lhs.canonicalProgress != rhs.canonicalProgress { return lhs.canonicalProgress > rhs.canonicalProgress }
        return lhs.stableId < rhs.stableId
    }

    private static func rank(_ book: Book, current: Book, probe: SeriesContinuationProbe) -> Int {
        let sameSource = book.providerId == current.providerId
        switch (probe.isOnDevice(book), sameSource) {
        case (true, true): return 0
        case (true, false): return 1
        case (false, true): return 2
        case (false, false): return 3
        }
    }

    private static func wholeNumber(_ value: Double) -> Int? {
        guard value == value.rounded(), value >= 0, value < 100_000 else { return nil }
        return Int(value)
    }
}

#if os(iOS)
@MainActor
enum SeriesContinuationSource {
    static func plan(for book: Book, engine: EnveEngine, session: ProfileSession) async -> SeriesContinuation? {
        let probe = probe(engine: engine)
        if let sequence = engine.readerOpen.readingSequence, let index = sequence.firstIndex(of: book.uniqueId) {
            for id in sequence.dropFirst(index + 1) {
                guard let next = await engine.library.book(uniqueId: id) else { continue }
                guard probe.canOpen(next) else {
                    return SeriesContinuation(
                        next: nil,
                        missing: [],
                        unavailable: [.init(label: SeriesContinuationPlanner.label(of: next), title: next.title)]
                    )
                }
                return SeriesContinuation(
                    next: SeriesContinuationPlanner.step(for: next, after: book, probe: probe),
                    missing: [],
                    unavailable: []
                )
            }
            return nil
        }
        guard book.mediaType == .ebook else { return nil }
        let members = await seriesMembers(of: book, engine: engine, session: session)
        guard !Task.isCancelled, !members.isEmpty else { return nil }
        let plan = SeriesContinuationPlanner.plan(after: book, in: members, probe: probe)
        return plan.isEmpty ? nil : plan
    }

    private static func seriesMembers(of book: Book, engine: EnveEngine, session: ProfileSession) async -> [Book] {
        if book.isComic, let aggregate = await engine.library.seriesAggregate(for: book) {
            var members: [Book] = []
            while !Task.isCancelled {
                let page = await engine.library.seriesBooksPage(
                    for: aggregate, mediaScope: ["ebook"], offset: members.count, limit: 200)
                members += page
                if page.count < 200 { break }
            }
            if members.contains(where: { $0.stableId == book.stableId }) { return members }
            return members + [book]
        }
        guard let series = book.series?.trimmingCharacters(in: .whitespacesAndNewlines), !series.isEmpty else { return [] }
        let stored = await session.appState.bookStore.books(inSeries: series)
        let remote = await engine.library.relatedCatalogBooks(.series, named: series)
        return LibraryEngine.mergingRelatedBooks(stored + [book], remote: remote)
    }

    // Readies the next issue's opening page in the reading cache. Cancelling the calling task abandons the
    // fetch, and nothing here opens the issue, records it as opened or reports progress for it.
    static func prepareOpeningPage(
        of plan: SeriesContinuation,
        after book: Book,
        optedIn: Bool,
        session: ProfileSession
    ) async {
        let info = ProcessInfo.processInfo
        let downloads = session.downloads
        let available = os_proc_available_memory()
        let conditions = ComicContinuationConditions(
            optedIn: optedIn,
            offerShown: true,
            isOnline: NetworkPolicyService.shared.isConnected,
            allowsData: !downloads.isCellularWithDownloadsDisabled && !downloads.networkMonitorCurrentPath.isConstrained,
            isLowPowerMode: info.isLowPowerModeEnabled,
            isUnderThermalPressure: info.thermalState == .serious || info.thermalState == .critical,
            availableMemory: available > 0 ? available : nil
        )
        guard ComicContinuationPrefetchPolicy.allowsPrefetch(of: plan, after: book, conditions: conditions),
            let next = plan.next?.book, let pageIndex = openingPageIndex(of: next),
            let provider = session.appState.providerConnections.capability(ServerPageProvider.self, for: next),
            provider.capabilities.contains(.serverPageStreaming), provider.canStreamPages(for: next)
        else { return }
        _ = await session.comicStreamingPages.prefetchOpeningPage(pageIndex, for: next, provider: provider)
    }

    // The page the reader would open on. An issue with progress but no known page count has no certain answer.
    static func openingPageIndex(of book: Book) -> Int? {
        if let index = ReaderLocatorProgress.parseComicLocator(book.epubLocator) { return max(0, index) }
        guard book.canonicalEbookProgress > 0 else { return 0 }
        guard let pageCount = book.comicMetadata?.pageCount, pageCount > 0 else { return nil }
        return ReaderLocatorProgress.restoreComicPageIndex(book: book, totalPages: pageCount)
    }

    private static func probe(engine: EnveEngine) -> SeriesContinuationProbe {
        let reader = engine.readerOpen
        let library = engine.library
        // Offline, only files already on the device can continue a series.
        let isOnline = NetworkPolicyService.shared.isConnected
        return SeriesContinuationProbe(
            isOnDevice: { $0.source == .local || reader.hasLocalReaderFile($0) },
            canOpen: {
                $0.source == .local || reader.hasLocalReaderFile($0)
                    || (isOnline && library.hasConnection(id: $0.providerId))
            },
            needsDownload: { reader.requiresPreparation($0, hasLocalFile: false) },
            sourceName: { book in
                if let name = library.sourceConnection(for: book)?.name, !name.isEmpty { return name }
                if let backend = book.backendName, !backend.isEmpty { return backend }
                return book.source == .local ? "On this device" : book.source.rawValue.capitalized
            }
        )
    }
}
#endif
