#if os(iOS)
import Foundation

enum SeriesNextDownloadPolicy {
    struct Selection {
        let book: Book
        let sequence: String

        var label: String {
            "Book \(sequence) · \(LibraryDisplayFormatter.displayTitle(book.title))"
        }
    }

    static func nextBook(after current: Book, in groups: [TitleGroup], canDownload: (Book) -> Bool) -> Selection? {
        guard let currentSequence = SeriesVolume.of(current) else { return nil }
        let later = groups.compactMap { group -> (Double, String, TitleGroup)? in
            guard !group.members.contains(where: { $0.stableId == current.stableId }),
                  let volume = group.members.first(where: { !$0.isPodcastEpisode && SeriesVolume.of($0) != nil }),
                  let sequence = SeriesVolume.of(volume), sequence > currentSequence,
                  let label = volume.seriesInfo?.sequence else { return nil }
            return (sequence, label, group)
        }
        guard let next = later.map(\.0).min() else { return nil }
        let candidates = later.filter { $0.0 == next }.flatMap { _, label, group in
            group.members.filter {
                !$0.isPodcastEpisode && TitleFormat($0) == .audiobook && (SeriesVolume.of($0) ?? next) == next && canDownload($0)
            }.map { Selection(book: $0, sequence: label) }
        }
        let sameLibrary = candidates.filter {
            $0.book.providerId == current.providerId && $0.book.libraryId == current.libraryId
        }
        let choices = sameLibrary.isEmpty ? candidates : sameLibrary
        return choices.count == 1 ? choices[0] : nil
    }
}
#endif
