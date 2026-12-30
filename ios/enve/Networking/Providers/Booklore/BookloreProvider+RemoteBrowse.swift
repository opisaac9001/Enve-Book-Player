import Foundation
import Logging

extension BookloreProvider {
    func remoteBookCount(libraryId: String) async throws -> Int {
        try await fetchRemoteBrowsePage(
            libraryId: libraryId,
            page: 0,
            size: 1,
            sort: .addedOn,
            descending: true,
            search: nil
        ).totalElements
    }

    private func browseBooks(_ records: some Sequence<BookloreLegacyBook>, libraryId: String) -> [Book] {
        let context = catalogMapperContext(libraryId: libraryId)
        var books = records.map { BookloreCatalogMapper.book(from: $0, context: context) }
        BookloreCatalogMapper.disambiguateAudiobooks(&books)
        return books
    }

    func remoteBooksPage(
        libraryId: String,
        offset: Int,
        limit: Int,
        sort: GrimmoryRemoteSort,
        descending: Bool
    ) async throws -> GrimmoryRemotePage {
        guard offset >= 0, limit > 0 else { throw ProviderError.invalidResponse }
        let size = min(limit, remoteBrowsePageSize)
        let firstPage = offset / size
        let lastPage = (offset + limit - 1) / size
        let pageNumbers = Array(firstPage...lastPage)

        var pages: [BooklorePage<BookloreLegacyBook>] = []
        var chunkStart = 0
        while chunkStart < pageNumbers.count {
            let chunkEnd = min(chunkStart + pageConcurrency, pageNumbers.count)
            let chunk = Array(pageNumbers[chunkStart..<chunkEnd])
            let dataByPage = try await withThrowingTaskGroup(of: (Int, Data).self) { group in
                for page in chunk {
                    group.addTask {
                        (
                            page,
                            try await self.fetchRemoteBrowsePageData(
                                libraryId: libraryId,
                                page: page,
                                size: size,
                                sort: sort,
                                descending: descending,
                                search: nil
                            )
                        )
                    }
                }
                var loaded: [Int: Data] = [:]
                for try await (page, data) in group { loaded[page] = data }
                return loaded
            }

            var reachedEnd = false
            for page in chunk {
                guard let data = dataByPage[page] else { throw ProviderError.invalidResponse }
                let decoded = try decodeLibraryPage(data, libraryId: libraryId)
                pages.append(decoded)
                if !decoded.hasNext {
                    reachedEnd = true
                    break
                }
            }
            if reachedEnd { break }
            chunkStart = chunkEnd
        }

        let window = pages.flatMap(\.content).dropFirst(offset - firstPage * size).prefix(limit)
        return GrimmoryRemotePage(
            books: browseBooks(window, libraryId: libraryId),
            totalCount: pages[0].totalElements
        )
    }

    func relatedBooksPage(libraryId: String, facet: RemoteCatalogFacet, name: String, cursor: String?) async throws -> RemoteCatalogPage {
        let page = cursor.flatMap(Int.init) ?? 0
        let data = try await fetchBrowsePageData(
            facets: ["library:\(libraryId)", "\(facet.rawValue):\(name)"],
            sort: facet == .series ? "seriesNumber" : "title", page: page, size: catalogPageSize
        )
        let response = try decodeLibraryPage(data, libraryId: libraryId)
        return RemoteCatalogPage(
            books: browseBooks(response.content, libraryId: libraryId),
            nextCursor: response.hasNext ? String(response.page + 1) : nil
        )
    }

    func remoteSearchBooks(libraryId: String, query: String, limit: Int) async throws -> [Book] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, limit > 0 else { return [] }

        let page = try await fetchRemoteBrowsePage(
            libraryId: libraryId,
            page: 0,
            size: min(limit, catalogPageSize),
            sort: .addedOn,
            descending: true,
            search: trimmed
        )

        let needle = trimmed.lowercased()
        return browseBooks(page.content, libraryId: libraryId)
            .filter { book in
                let fields: [String?] = [book.title, book.author, book.narrator, book.series]
                return fields.contains { $0?.lowercased().contains(needle) == true }
            }
    }

    private func fetchRemoteBrowsePage(
        libraryId: String,
        page: Int,
        size: Int,
        sort: GrimmoryRemoteSort,
        descending: Bool,
        search: String?
    ) async throws -> BooklorePage<BookloreLegacyBook> {
        let data = try await fetchRemoteBrowsePageData(
            libraryId: libraryId,
            page: page,
            size: size,
            sort: sort,
            descending: descending,
            search: search
        )
        let result = try decodeLibraryPage(data, libraryId: libraryId)
        rejectedContent.update(
            connection: connection,
            libraryId: libraryId,
            acceptedItemIdentifiers: Set(result.content.map { $0.id.stringValue }),
            rejectedItems: result.rejectedItems,
            fallbackScope: "browse-page-\(page)"
        )
        return result
    }

    private func fetchRemoteBrowsePageData(
        libraryId: String,
        page: Int,
        size: Int,
        sort: GrimmoryRemoteSort,
        descending: Bool,
        search: String?
    ) async throws -> Data {
        guard supportsRemoteBrowsing else { throw ProviderError.notImplemented }

        return try await fetchBrowsePageData(
            facets: ["library:\(libraryId)"],
            sort: descending ? "-\(sort.rawValue)" : sort.rawValue,
            query: search,
            page: page,
            size: size
        )
    }
}
