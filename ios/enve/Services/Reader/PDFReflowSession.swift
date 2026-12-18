#if os(iOS)
import Foundation
import Observation
import PDFKit

@MainActor
@Observable
final class PDFReflowSession {
    enum Availability: Equatable {
        case preparing
        case ready
        case unavailable(String)
    }

    private static let requestReach = 12
    private static let residentReach = 48
    private static let originalQuietPeriod: TimeInterval = 0.8

    let bookID: String
    let pageCount: Int
    let originPage: Int
    let store: PDFReflowStore
    private(set) var availability = Availability.preparing
    private(set) var pages: [Int: PDFReflowPage] = [:]
    private(set) var failures: [Int: String] = [:]
    private(set) var converting: Set<Int> = []
    private(set) var convertedPages: Set<Int> = []
    private(set) var scan: PDFReflowScan?
    private(set) var sample: [PDFReflowPage] = []
    private(set) var isSampling = false
    private(set) var isConvertingAll = false
    private(set) var storageBytes: Int64 = 0
    private(set) var cleanupRanges: [PDFReflowCleanupRange]
    private(set) var reviewedMarkIDs: Set<String>
    private(set) var resolvedMarkAnchors: [String: PDFReflowAnchor]
    private(set) var fontScale: Double
    private(set) var outline: [(title: String, page: Int)] = []

    @ObservationIgnored private var converter: PDFReflowConverter?
    @ObservationIgnored private var worker: Task<Void, Never>?
    @ObservationIgnored private var workerGeneration = 0
    @ObservationIgnored private var backgroundPage: Int?
    @ObservationIgnored private var requests: [Int] = []
    @ObservationIgnored private var priorityRequests: [Int] = []
    @ObservationIgnored private var focusPage: Int
    @ObservationIgnored private var fullCursor = 0
    @ObservationIgnored private var originalQuietAfter = Date.distantPast
    @ObservationIgnored private var isClosed = false

    init(bookID: String, pageCount: Int, originPage: Int, store: PDFReflowStore) {
        self.bookID = bookID
        self.pageCount = pageCount
        self.originPage = min(max(originPage, 0), max(pageCount - 1, 0))
        self.store = store
        focusPage = self.originPage
        fontScale = store.fontScale
        cleanupRanges = store.cleanupRanges(forBookID: bookID)
        reviewedMarkIDs = store.reviewedMarkIDs(forBookID: bookID)
        resolvedMarkAnchors = store.resolvedMarkAnchors(forBookID: bookID)
    }

    var convertedFraction: Double {
        pageCount == 0 ? 0 : Double(convertedPages.count) / Double(pageCount)
    }

    func start(document: PDFDocument, fileURL: URL?, cachesDirectory: URL) async {
        guard availability == .preparing, converter == nil else { return }
        if document.isLocked {
            availability = .unavailable(PDFReflowError.locked.localizedDescription)
            return
        }
        guard document.allowsCopying else {
            availability = .unavailable(PDFReflowError.copyingNotAllowed.localizedDescription)
            return
        }
        outline = PDFTextExtractor.outlineSections(document)
        let source: PDFReflowSource
        if let fileURL, fileURL.isFileURL {
            source = .file(fileURL)
        } else if let data = document.dataRepresentation() {
            source = .data(data)
        } else {
            availability = .unavailable(PDFReflowError.unreadable.localizedDescription)
            return
        }
        let bookID = bookID
        do {
            let converter = try await Task.detached(priority: .userInitiated) {
                try PDFReflowConverter(source: source, bookID: bookID, cachesDirectory: cachesDirectory)
            }.value
            self.converter = converter
            availability = .ready
            priorityRequests.append(focusPage)
            runWorker()
            scan = try? await converter.scan()
            storageBytes = await converter.storageBytes()
        } catch {
            availability = .unavailable(error.localizedDescription)
        }
    }

    func close() {
        isClosed = true
        isConvertingAll = false
        worker?.cancel()
        worker = nil
        requests.removeAll()
        priorityRequests.removeAll()
    }

    func imageURL(for name: String) -> URL? {
        converter?.imageURL(for: name)
    }

    func request(_ index: Int) {
        guard (0..<pageCount).contains(index), pages[index] == nil, !converting.contains(index), failures[index] == nil else { return }
        requests.removeAll { $0 == index }
        requests.append(index)
        if requests.count > 16 { requests.removeFirst(requests.count - 16) }
        runWorker()
    }

    func focus(on page: Int) {
        guard page != focusPage else { return }
        focusPage = page
        for index in Array(pages.keys) where abs(index - page) > Self.residentReach {
            pages[index] = nil
        }
        request(page + 1)
    }

    /// Background conversion yields while the original pages are being scrolled or rendered.
    func noteOriginalActivity() {
        originalQuietAfter = Date().addingTimeInterval(Self.originalQuietPeriod)
    }

    func convertAll() {
        isConvertingAll = true
        fullCursor = 0
        runWorker()
    }

    func cancelConversion() {
        isConvertingAll = false
        guard let page = backgroundPage, converting.contains(page) else { return }
        worker?.cancel()
        worker = nil
        runWorker()
    }

    func retry(_ index: Int) {
        failures[index] = nil
        priorityRequests.append(index)
        runWorker()
    }

    func retryFailures() {
        let failed = failures.keys.sorted()
        failures.removeAll()
        priorityRequests += failed.reversed()
        runWorker()
    }

    func setFontScale(_ scale: Double) {
        store.fontScale = scale
        fontScale = store.fontScale
    }

    func cleanup(for index: Int) -> PDFReflowCleanup {
        cleanupRanges.last { $0.pages.contains(index) }?.cleanup ?? PDFReflowCleanup()
    }

    func applyCleanup(_ cleanup: PDFReflowCleanup, to range: ClosedRange<Int>) {
        guard pageCount > 0 else { return }
        let pages = max(range.lowerBound, 0)...min(range.upperBound, pageCount - 1)
        cleanupRanges.removeAll { pages.contains($0.pages.lowerBound) && pages.contains($0.pages.upperBound) }
        cleanupRanges.append(PDFReflowCleanupRange(pages: pages, cleanup: cleanup))
        store.setCleanupRanges(cleanupRanges, forBookID: bookID)
        for index in pages {
            self.pages[index] = nil
            convertedPages.remove(index)
            failures[index] = nil
        }
        sample.removeAll()
        priorityRequests += pages.filter { abs($0 - focusPage) <= 2 }.reversed()
        runWorker()
    }

    func cleanupPreview(page: Int, cleanup: PDFReflowCleanup) async throws -> PDFReflowCleanupPreview {
        guard let converter else { throw PDFReflowError.unreadable }
        return try await converter.cleanupPreview(page, cleanup: cleanup)
    }

    func runSample() async {
        guard let converter, !isSampling, sample.isEmpty else { return }
        isSampling = true
        defer { isSampling = false }
        if scan == nil { scan = try? await converter.scan() }
        var results: [PDFReflowPage] = []
        for index in PDFReflowLayoutAnalyzer.samplePageIndices(characterCounts: scan?.characterCounts ?? [], pageCount: pageCount) {
            do {
                let page = try await converter.page(index, cleanup: cleanup(for: index))
                results.append(page)
                convertedPages.insert(index)
            } catch {
                failures[index] = error.localizedDescription
            }
        }
        sample = results
        storageBytes = await converter.storageBytes()
    }

    func markSampleReviewed() {
        store.setSampleReviewed(forBookID: bookID)
    }

    func refreshStorage() async {
        guard let converter else { return }
        storageBytes = await converter.storageBytes()
    }

    func removeDerivedFiles() async {
        guard let converter else { return }
        isConvertingAll = false
        worker?.cancel()
        worker = nil
        workerGeneration += 1
        requests.removeAll()
        priorityRequests.removeAll()
        await converter.removeDerivedFiles()
        pages.removeAll()
        convertedPages.removeAll()
        failures.removeAll()
        sample.removeAll()
        storageBytes = await converter.storageBytes()
        priorityRequests.append(focusPage)
        runWorker()
    }

    func markResults(for marks: [PDFReflowMark]) -> [PDFReflowMarkResult] {
        marks.map {
            PDFReflowMarkResult(mark: $0, status: PDFReflowMarkMatcher.status(of: $0, in: pages, resolved: resolvedMarkAnchors[$0.id]))
        }
    }

    func markReviewed(_ id: String) {
        reviewedMarkIDs.insert(id)
        store.setReviewedMarkIDs(reviewedMarkIDs, forBookID: bookID)
    }

    func resolveMark(_ id: String, at anchor: PDFReflowAnchor) {
        resolvedMarkAnchors[id] = anchor
        store.setResolvedMarkAnchors(resolvedMarkAnchors, forBookID: bookID)
        markReviewed(id)
    }

    func forgetMark(_ id: String) {
        if resolvedMarkAnchors.removeValue(forKey: id) != nil {
            store.setResolvedMarkAnchors(resolvedMarkAnchors, forBookID: bookID)
        }
        if reviewedMarkIDs.remove(id) != nil {
            store.setReviewedMarkIDs(reviewedMarkIDs, forBookID: bookID)
        }
    }

    private func runWorker() {
        guard worker == nil, !isClosed, let converter else { return }
        workerGeneration += 1
        let generation = workerGeneration
        worker = Task(priority: .utility) { [weak self] in
            while let index = await self?.nextPage() {
                await self?.convert(index, using: converter, generation: generation)
            }
            if self?.workerGeneration == generation { self?.worker = nil }
        }
    }

    private func nextPage() async -> Int? {
        while !Task.isCancelled {
            while let index = priorityRequests.popLast() {
                if isPending(index) {
                    backgroundPage = nil
                    return index
                }
            }
            while let index = requests.popLast() {
                if abs(index - focusPage) <= Self.requestReach, isPending(index) {
                    backgroundPage = nil
                    return index
                }
            }
            guard isConvertingAll else { return nil }
            if Date() < originalQuietAfter {
                try? await Task.sleep(for: .milliseconds(300))
                continue
            }
            while fullCursor < pageCount, convertedPages.contains(fullCursor) || failures[fullCursor] != nil || converting.contains(fullCursor) {
                fullCursor += 1
            }
            guard fullCursor < pageCount else {
                isConvertingAll = false
                return nil
            }
            backgroundPage = fullCursor
            return fullCursor
        }
        return nil
    }

    private func isPending(_ index: Int) -> Bool {
        (0..<pageCount).contains(index) && pages[index] == nil && !converting.contains(index) && failures[index] == nil
    }

    private func convert(_ index: Int, using converter: PDFReflowConverter, generation: Int) async {
        let cleanup = cleanup(for: index)
        converting.insert(index)
        defer { converting.remove(index) }
        do {
            let page = try await converter.page(index, cleanup: cleanup)
            guard generation == workerGeneration, !Task.isCancelled, cleanup == self.cleanup(for: index) else {
                requeueIfNearby(index)
                return
            }
            convertedPages.insert(index)
            if abs(index - focusPage) <= Self.residentReach { pages[index] = page }
            if index.isMultiple(of: 8) { storageBytes = await converter.storageBytes() }
        } catch is CancellationError {
            requeueIfNearby(index)
        } catch {
            failures[index] = error.localizedDescription
        }
    }

    private func requeueIfNearby(_ index: Int) {
        guard abs(index - focusPage) <= Self.requestReach else { return }
        priorityRequests.append(index)
        Task { [weak self] in self?.runWorker() }
    }
}
#endif
