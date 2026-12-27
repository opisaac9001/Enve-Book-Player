import Combine
import Foundation
import Logging
@preconcurrency import ReadiumNavigator
@preconcurrency import ReadiumShared

struct EbookSearchResult: Identifiable, Equatable {
    let id = UUID()
    let text: String
    let locator: Locator
    let locatorJSON: String?
    let chapterTitle: String?
    let contextBefore: String
    let contextAfter: String
    let place: ReaderSearchPlace?

    init(
        text: String,
        locator: Locator,
        locatorJSON: String? = nil,
        chapterTitle: String?,
        contextBefore: String,
        contextAfter: String,
        place: ReaderSearchPlace? = nil
    ) {
        self.text = text
        self.locator = locator
        self.locatorJSON = locatorJSON
        self.chapterTitle = chapterTitle
        self.contextBefore = Self.snippetLead(contextBefore)
        self.contextAfter = Self.collapsingWhitespace(contextAfter)
        self.place = place
    }

    // A result row shows three lines, so a long lead-in would push the match out of view.
    static func snippetLead(_ text: String, limit: Int = 60) -> String {
        var lead = collapsingWhitespace(text)
        let trailingSpace = lead.hasSuffix(" ") ? " " : ""
        lead = lead.trimmingCharacters(in: .whitespaces)
        guard lead.count > limit else { return lead + trailingSpace }
        let tail = lead.suffix(limit)
        let wholeWords = tail.firstIndex(of: " ").map { tail[tail.index(after: $0)...] } ?? tail
        return "…" + wholeWords + trailingSpace
    }

    private static func collapsingWhitespace(_ text: String) -> String {
        text.replacingOccurrences(of: "\\s+", with: " ", options: .regularExpression)
    }

    static func == (lhs: EbookSearchResult, rhs: EbookSearchResult) -> Bool {
        lhs.id == rhs.id
    }
}

@MainActor
@Observable
final class EbookSearchService {
    var results: [EbookSearchResult] = []
    var isSearching = false
    var currentIndex: Int = 0
    var query: String = ""
    private(set) var anchor: ReaderSearchPlace?

    @ObservationIgnored private var searchIterator: SearchIterator?
    @ObservationIgnored private var searchTask: Task<Void, Never>?

    func search(in adapter: any ReaderEngineAdapter, query: String, from anchor: Locator?) {
        cancel()
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        self.query = trimmed
        self.anchor = anchor.map { ReaderSearchPlace(locator: $0, readingOrder: []) }
        results = []
        currentIndex = 0
        isSearching = !trimmed.isEmpty
        searchTask = Task { [weak self] in
            guard !Task.isCancelled else { return }
            guard !trimmed.isEmpty else {
                await adapter.clearSearch()
                return
            }
            let hits = await adapter.search(query: trimmed)
            guard !Task.isCancelled else { return }
            self?.results = hits
            self?.isSearching = false
        }
    }

    func search(in publication: Publication, query: String, from anchor: Locator?) {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let readingOrder = publication.readingOrder
        searchTask?.cancel()
        self.query = trimmed
        self.anchor = anchor.map { ReaderSearchPlace(locator: $0, readingOrder: readingOrder) }
        guard !trimmed.isEmpty else {
            results = []
            currentIndex = 0
            isSearching = false
            return
        }

        results = []
        currentIndex = 0
        isSearching = true

        searchTask = Task {
            defer {
                if self.query == trimmed {
                    self.isSearching = false
                }
            }
            do {
                guard let service = publication.findService(SearchService.self) else {
                    return
                }

                let iterator = try await service.search(query: trimmed, options: nil).get()
                self.searchIterator = iterator

                while !Task.isCancelled {
                    let collection = try await iterator.next().get()
                    guard let collection else { break }
                    let newResults = collection.locators.map { locator in
                        EbookSearchResult(
                            text: locator.text.highlight ?? trimmed,
                            locator: locator,
                            chapterTitle: locator.title,
                            contextBefore: locator.text.before ?? "",
                            contextAfter: locator.text.after ?? "",
                            place: ReaderSearchPlace(locator: locator, readingOrder: readingOrder)
                        )
                    }
                    results.append(contentsOf: newResults)
                }
            } catch {
                if !Task.isCancelled {
                    AppLogger.network.error("Search failed: \(error)")
                }
            }
        }
    }

    func cancel() {
        searchTask?.cancel()
        searchTask = nil
        isSearching = false
    }

    func nextResult() {
        guard !results.isEmpty else { return }
        currentIndex = (currentIndex + 1) % results.count
    }

    func previousResult() {
        guard !results.isEmpty else { return }
        currentIndex = (currentIndex - 1 + results.count) % results.count
    }

    var currentResult: EbookSearchResult? {
        guard !results.isEmpty, currentIndex < results.count else { return nil }
        return results[currentIndex]
    }
}
