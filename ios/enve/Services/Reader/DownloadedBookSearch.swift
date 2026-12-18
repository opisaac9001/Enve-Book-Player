#if os(iOS)
import Foundation
import Observation
@preconcurrency import ReadiumShared
@preconcurrency import ReadiumStreamer

@MainActor
@Observable
final class DownloadedBookSearch {
    struct Group: Identifiable {
        let book: Book
        let before: [EbookSearchResult]
        let ahead: [EbookSearchResult]
        let unknown: [EbookSearchResult]
        let earlierCount: Int
        let moreAhead: Bool
        var id: String { book.stableId }
    }

    struct Results {
        let query: String
        let groups: [Group]
        let skipped: Int
        let searched: Int
        let total: Int
    }

    private(set) var groups: [Group] = []
    private(set) var skipped = 0
    private(set) var searched = 0
    private(set) var total = 0
    private(set) var running = false
    private var completedQuery: String?
    private var generation = 0

    var results: Results? {
        completedQuery.map { Results(query: $0, groups: groups, skipped: skipped, searched: searched, total: total) }
    }

    func restore(_ results: Results) {
        generation += 1
        running = false
        groups = results.groups
        skipped = results.skipped
        searched = results.searched
        total = results.total
        completedQuery = results.query
    }

    func search(query: String, session: ProfileSession) async {
        generation += 1
        guard !query.isEmpty else {
            running = false
            return
        }
        guard query != completedQuery else { return }
        let request = generation
        groups = []
        skipped = 0
        searched = 0
        total = 0
        completedQuery = nil
        running = true
        defer { if request == generation { running = false } }
        let client = DefaultHTTPClient()
        let retriever = AssetRetriever(httpClient: client)
        let opener = PublicationOpener(
            parser: DefaultPublicationParser(httpClient: client, assetRetriever: retriever, pdfFactory: DefaultPDFDocumentFactory()),
            onCreatePublication: TokenSearchInstaller.publicationTransform
        )
        let books = await session.bookStore.downloadedEbooks(limit: .max)
        guard !Task.isCancelled, request == generation, !session.isRetired else { return }
        total = books.count
        for book in books {
            guard !Task.isCancelled, request == generation, !session.isRetired else { return }
            defer { if request == generation { searched += 1 } }
            guard let file = session.ebooks.offlineEbookURL(for: book), file.isFileURL,
                let url = FileURL(url: file), let asset = try? await retriever.retrieve(url: url).get(),
                let publication = try? await opener.open(asset: asset, allowUserInteraction: false).get(),
                !publication.isRestricted, let service = publication.findService(SearchService.self)
            else {
                if request == generation { skipped += 1 }
                continue
            }
            let readingOrder = publication.readingOrder
            let anchor = DownloadedBookSearchWindow<EbookSearchResult>.anchor(
                epubLocator: book.epubLocator, ebookProgress: book.ebookProgress, readingOrder: readingOrder
            )
            var window = DownloadedBookSearchWindow<EbookSearchResult>()
            do {
                let iterator = try await service.search(query: query, options: nil).get()
                while !window.isComplete(hasAnchor: anchor != nil) {
                    try Task.checkCancellation()
                    guard let batch = try await iterator.next().get() else { break }
                    for locator in batch.locators {
                        let place = ReaderSearchPlace(locator: locator, readingOrder: readingOrder)
                        window.add(
                            EbookSearchResult(
                                text: locator.text.highlight ?? query, locator: locator, chapterTitle: locator.title,
                                contextBefore: locator.text.before ?? "", contextAfter: locator.text.after ?? "", place: place
                            ),
                            side: ReaderSearchPlacement.side(of: place, relativeTo: anchor)
                        )
                        if window.isComplete(hasAnchor: anchor != nil) { break }
                    }
                }
                guard !Task.isCancelled, request == generation, !session.isRetired else { return }
                if !(window.before.isEmpty && window.ahead.isEmpty && window.unknown.isEmpty) {
                    groups.append(Group(
                        book: book, before: window.before, ahead: window.ahead, unknown: window.unknown,
                        earlierCount: window.earlierCount, moreAhead: window.moreAhead
                    ))
                }
            } catch {
                if request == generation && !Task.isCancelled { skipped += 1 }
            }
        }
        if request == generation && !Task.isCancelled && !session.isRetired { completedQuery = query }
    }
}
#endif
