import Foundation

enum RemoteCatalogSort: Equatable, Sendable {
    case title
    case recentlyAdded
}

enum RemoteCatalogStatus: Equatable, Sendable {
    case all, listening, reading, finished
}

enum RemoteCatalogFacet: String, CaseIterable, Sendable {
    case author, narrator, series, genre

    func sortedDirectoryValues(_ values: [String]) -> [String] {
        if self == .genre { return LibraryAdvancedFilterPolicy.uniqueSorted(values) }
        var seen = Set<String>()
        return values
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && seen.insert($0.lowercased()).inserted }
            .sorted { $0.localizedStandardCompare($1) == .orderedAscending }
    }

    func values(in book: Book) -> [String] {
        switch self {
        case .author: book.authors ?? book.author.map { [$0] } ?? []
        case .narrator: book.narrator.map { [$0] } ?? []
        case .series: book.series.map { [$0] } ?? []
        case .genre: book.genres ?? []
        }
    }
}

struct RemoteCatalogFacetValues: Sendable {
    var values: [String] = []
    /// The source holds names it will not list here; only a narrower search reaches them.
    var hasMore = false
    /// Continues this library's directory from where `values` ended. Independent of `hasMore`.
    var nextCursor: String?
}

struct RemoteCatalogRequest: Equatable, Sendable {
    var search: String?
    var mediaType: AppMediaType?
    var sort: RemoteCatalogSort
    var genres: Set<String> = []
    var languages: Set<String> = []
    var authors: Set<String> = []
    var narrators: Set<String> = []
    var seriesNames: Set<String> = []
    var status: RemoteCatalogStatus = .all
    var groupBySeries = false

    func matchesAdvancedFilters(_ book: Book) -> Bool {
        for (facet, selected) in [(RemoteCatalogFacet.author, authors), (.narrator, narrators), (.series, seriesNames)] {
            if !selected.isEmpty,
                Set(selected.map(Self.folded)).isDisjoint(with: facet.values(in: book).map(Self.folded)) {
                return false
            }
        }
        let allowsContinue = book.source != .booklore || book.serverReadStatus == nil
            || ["READING", "RE_READING", "IN_PROGRESS"].contains(book.serverReadStatus ?? "")
        switch status {
        case .all: break
        case .listening:
            guard !book.isFinished, book.currentTime > 0, allowsContinue,
                book.mediaType != .ebook || book.readAloudSourceStableId != nil else { return false }
        case .reading:
            guard book.mediaType == .ebook, !book.isFinished, allowsContinue,
                book.canonicalEbookProgress > 0.001 else { return false }
        case .finished:
            guard book.isFinished else { return false }
        }
        if !genres.isEmpty,
            Set(genres.map(Self.folded)).isDisjoint(with: (book.genres ?? []).map(Self.folded)) {
            return false
        }
        if !languages.isEmpty {
            guard let language = book.language,
                Set(languages.map(Self.folded)).contains(Self.folded(language)) else { return false }
        }
        return true
    }

    func onDeviceBooks(
        from candidates: [Book],
        providerId: UUID?,
        libraryId: String?,
        isOnDevice: (Book) -> Bool
    ) -> [Book] {
        let terms = search.map(Self.folded)?.split(separator: " ").map(String.init) ?? []
        var seen = Set<String>()
        return candidates
            .filter { book in
                (providerId == nil || book.providerId == providerId)
                    && (libraryId == nil || book.libraryId == libraryId)
                    && (mediaType == nil || book.mediaType == mediaType)
                    && Self.matches(book, terms: terms)
                    && matchesAdvancedFilters(book)
                    && isOnDevice(book)
                    && seen.insert(book.uniqueId).inserted
            }
            .sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
    }

    private static func matches(_ book: Book, terms: [String]) -> Bool {
        guard !terms.isEmpty else { return true }
        let haystack = folded(
            ([book.title, book.author, book.narrator, book.series].compactMap { $0 } + (book.authors ?? []))
                .joined(separator: " ")
        )
        return terms.allSatisfy(haystack.contains)
    }

    private static func folded(_ value: String) -> String {
        value.trimmingCharacters(in: .whitespacesAndNewlines)
            .folding(options: [.caseInsensitive, .diacriticInsensitive], locale: .current)
    }
}

struct RemoteCatalogPage {
    let books: [Book]
    let nextCursor: String?
    var startsOver = false
}

// Summary pages apply filters before pagination and never authorize catalog deletion.
protocol RemoteCatalogBrowsingProvider: LibraryProvider {
    func fetchRemoteCatalogBookCount() async throws -> Int

    func fetchRemoteCatalogPage(
        libraryId: String,
        request: RemoteCatalogRequest,
        cursor: String?,
        limit: Int
    ) async throws -> RemoteCatalogPage

    func fetchRemoteCatalogFilterOptions(
        libraryId: String, mediaType: AppMediaType?, search: String
    ) async throws -> RemoteCatalogFilterOptions

    func fetchRemoteCatalogFacetValues(
        libraryId: String, mediaType: AppMediaType?, facet: RemoteCatalogFacet, search: String, cursor: String?
    ) async throws -> RemoteCatalogFacetValues
}

struct RemoteCatalogFilterOptions: Sendable {
    var genres: [String] = []
    var languages: [String] = []
    var hasMore = false
}

extension RemoteCatalogBrowsingProvider {
    func fetchRemoteCatalogBookCount() async throws -> Int {
        throw ProviderError.notImplemented
    }

    func fetchRemoteCatalogFacetValues(
        libraryId: String, mediaType: AppMediaType?, facet: RemoteCatalogFacet, search: String, cursor: String?
    ) async throws -> RemoteCatalogFacetValues {
        throw ProviderError.notImplemented
    }

    func fetchRemoteCatalogFacetValues(
        libraryId: String, mediaType: AppMediaType?, facet: RemoteCatalogFacet, search: String
    ) async throws -> RemoteCatalogFacetValues {
        try await fetchRemoteCatalogFacetValues(
            libraryId: libraryId, mediaType: mediaType, facet: facet, search: search, cursor: nil
        )
    }

    func fetchRemoteCatalogFilterOptions(
        libraryId: String, mediaType: AppMediaType?, search: String
    ) async throws -> RemoteCatalogFilterOptions {
        throw ProviderError.notImplemented
    }
}

enum RemoteCatalogConnectivity {
    static func isUnavailable(_ error: any Error) -> Bool {
        if case ProviderError.networkError = error { return true }
        guard let code = (error as? URLError)?.code else { return false }
        switch code {
        case .notConnectedToInternet, .networkConnectionLost, .timedOut, .cannotConnectToHost,
            .cannotFindHost, .dnsLookupFailed, .dataNotAllowed, .internationalRoamingOff, .callIsActive:
            return true
        default:
            return false
        }
    }
}
