import Foundation

enum SeriesNextDownloadPolicy {
    static func nextBook(after current: Book, in series: [Book], canDownload: (Book) -> Bool) -> Book? {
        guard let currentSequence = SeriesAutoAdvancePolicy.sequenceValue(of: current) else { return nil }
        let later = series.compactMap { book -> (Double, Book)? in
            guard book.uniqueId != current.uniqueId,
                book.stableId != current.stableId,
                !book.isPodcastEpisode,
                TitleFormat(book) == .audiobook,
                let sequence = SeriesAutoAdvancePolicy.sequenceValue(of: book),
                sequence > currentSequence
            else { return nil }
            return (sequence, book)
        }
        guard let nextSequence = later.map(\.0).min() else { return nil }
        let atNext = later.filter { $0.0 == nextSequence }.map(\.1)
        let sameLibrary = atNext.filter { $0.providerId == current.providerId && $0.libraryId == current.libraryId }
        let choices = sameLibrary.isEmpty ? atNext : sameLibrary
        guard choices.count == 1, canDownload(choices[0]) else { return nil }
        return choices[0]
    }

    static func label(for book: Book) -> String {
        let title = LibraryDisplayFormatter.displayTitle(book.title)
        guard let sequence = book.seriesInfo?.sequence?.trimmingCharacters(in: .whitespacesAndNewlines), !sequence.isEmpty else {
            return title
        }
        return "Book \(sequence) · \(title)"
    }
}
