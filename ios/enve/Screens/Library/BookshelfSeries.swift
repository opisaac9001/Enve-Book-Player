#if os(iOS)
import Foundation

nonisolated struct BookshelfSeries: Identifiable {
    struct ID: Hashable {
        let provider: UUID
        let source: Book.BookSource
        let backend: String?
        let library: String
        let series: String
        let mapped: Bool

        init?(_ book: Book) {
            let name = book.series?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            guard !name.isEmpty, !book.isPodcastEpisode else { return nil }
            provider = book.providerId
            source = book.source
            backend = book.backendId
            library = book.libraryId
            let identity = book.comicMetadata?.seriesID ?? ""
            mapped = !identity.isEmpty
            series = mapped ? identity : name.lowercased()
        }
    }

    let id: ID
    let title: String
    let volumes: [Book]
    let next: Book?
    let finished: Int

    static func group(_ books: [Book]) -> (shelf: [Book], boxes: [String: BookshelfSeries]) {
        var members: [ID: [Book]] = [:]
        var shelf: [Book] = []
        for book in books {
            guard let id = ID(book) else { shelf.append(book); continue }
            if members[id] == nil { shelf.append(book) }
            members[id, default: []].append(book)
        }
        var boxes: [String: BookshelfSeries] = [:]
        for (id, run) in members where run.count > 1 {
            let ordered = run.sorted { lhs, rhs in
                let left = lhs.comicMetadata
                let right = rhs.comicMetadata
                let a = left?.section.sortOrder ?? 0
                let b = right?.section.sortOrder ?? 0
                if a != b { return a < b }
                let x = left?.issueOrder ?? SeriesVolume.of(lhs) ?? .infinity
                let y = right?.issueOrder ?? SeriesVolume.of(rhs) ?? .infinity
                if x != y { return x < y }
                return SeriesVolume.precedes(lhs, rhs)
            }
            let active = ordered.filter { !$0.isFinished && $0.canonicalProgress > 0 }
                .max { $0.lastUpdate < $1.lastUpdate }
            let next = active ?? ordered.first { !$0.isFinished && $0.comicMetadata?.section != .specials }
            boxes[run[0].uniqueId] = BookshelfSeries(
                id: id, title: run[0].series ?? "", volumes: ordered, next: next,
                finished: ordered.filter { $0.isFinished }.count
            )
        }
        return (shelf, boxes)
    }
}
#endif
