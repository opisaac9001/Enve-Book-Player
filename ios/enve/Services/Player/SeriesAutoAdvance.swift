import Foundation

enum SeriesAutoAdvancePolicy {
    nonisolated static func nextBook(after finished: Book, in seriesBooks: [Book]) -> Book? {
        candidates(after: finished, in: seriesBooks).first
    }

    nonisolated static func candidates(after current: Book, in books: [Book], allowUnnumbered: Bool = false) -> [Book] {
        guard let series = normalizedSeries(current.series) else { return [] }
        let matches = books.filter {
            $0.providerId == current.providerId && $0.source == current.source
                && $0.libraryId == current.libraryId && $0.mediaType == .audiobook
                && !$0.isPodcastEpisode && normalizedSeries($0.series) == series
        }
        guard let position = sequenceValue(of: current) else {
            guard allowUnnumbered else { return [] }
            let ordered = matches.sorted { lhs, rhs in
                let left = BookSortKeys.seriesNumber(lhs.seriesSequence)
                let right = BookSortKeys.seriesNumber(rhs.seriesSequence)
                if left != right { return left < right }
                return lhs.title.localizedStandardCompare(rhs.title) == .orderedAscending
            }
            guard let index = ordered.firstIndex(where: { $0.stableId == current.stableId }) else { return [] }
            var seen = Set([current.stableId])
            return ordered.dropFirst(index + 1).filter {
                !PlaybackQueuePolicy.isFinished($0) && seen.insert($0.stableId).inserted
            }
        }

        var volumes = Set<Double>()
        var seen = Set([current.stableId])
        return matches.compactMap { book -> (Double, Book)? in
            guard let sequence = sequenceValue(of: book), sequence > position,
                book.stableId != current.stableId, !PlaybackQueuePolicy.isFinished(book)
            else { return nil }
            return (sequence, book)
        }
        .sorted { lhs, rhs in
            if lhs.0 != rhs.0 { return lhs.0 < rhs.0 }
            let order = lhs.1.title.localizedStandardCompare(rhs.1.title)
            return order == .orderedSame ? lhs.1.stableId < rhs.1.stableId : order == .orderedAscending
        }
        .compactMap { sequence, book in
            guard !seen.contains(book.stableId), volumes.insert(sequence).inserted else { return nil }
            seen.insert(book.stableId)
            return book
        }
    }

    nonisolated private static func sequenceValue(of book: Book) -> Double? {
        if let raw = book.seriesSequence?.trimmingCharacters(in: .whitespacesAndNewlines),
            let value = Double(raw), value.isFinite { return value }
        return book.seriesNumber.map(Double.init)
    }

    nonisolated private static func normalizedSeries(_ value: String?) -> String? {
        guard let value = value?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty else { return nil }
        return value.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: .current)
    }
}
