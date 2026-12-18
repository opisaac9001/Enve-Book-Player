#if os(iOS)
import Foundation

struct LibraryClubPassage: Identifiable {
    let id: String
    let source: LibraryClubSource
    let bookID: Int
    let stableID: String
    let text: String

    init?(source: LibraryClubSource, book: Book, annotation: ReaderAnnotation) {
        guard let bookID = source.bookID(for: book), book.mediaType == .ebook,
              [book.id, book.uniqueId, book.stableId].contains(annotation.bookId),
              !annotation.isRemotePlaceholder else { return nil }
        let excerpt = annotation.text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !excerpt.isEmpty else { return nil }
        self.source = source
        self.bookID = bookID
        self.id = annotation.id
        stableID = book.stableId
        text = excerpt
    }

    static func message(excerpt: String, comment: String) -> String? {
        let quote = excerpt.trimmingCharacters(in: .whitespacesAndNewlines)
        let response = comment.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !quote.isEmpty, quote.count <= 600 else { return nil }
        let body = "“\(quote)”" + (response.isEmpty ? "" : "\n\n\(response)")
        return body.unicodeScalars.count <= 2000 ? body : nil
    }

    func checkpoints(for target: LibraryClub.Agenda, using api: LibraryClubsAPI) async throws -> [Int] {
        guard source == api.source, bookID == target.bookId else { throw ShareError.changed }
        let room = try await api.room(target.clubId)
        guard !room.restricted, room.id == target.clubId, room.name == target.name,
              let read = room.current, read.id == target.id, read.bookId == bookID, read.title == target.title
        else { throw ShareError.changed }
        return read.unlocked
    }

    func share(with target: LibraryClub.Agenda, checkpoint: Int, body: String, using api: LibraryClubsAPI) async throws {
        let points = try await checkpoints(for: target, using: api)
        guard points.contains(checkpoint) else { throw ShareError.changed }
        try await api.update(target.clubId, .discuss(target.id, checkpoint: checkpoint, body: body))
    }

    enum ShareError: Error {
        case changed
    }
}
#endif
