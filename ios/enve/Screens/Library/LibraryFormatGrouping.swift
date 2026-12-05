import Foundation

struct LibraryFormatGrouping {
    let books: [Book]
    let membersByRepresentative: [String: [Book]]
    let representativeByMember: [String: String]

    init(_ candidates: [Book]) {
        struct Key: Hashable {
            let providerId: UUID
            let libraryId: String
            let source: String
            let stableId: String

            init(_ book: Book, stableId: String? = nil) {
                providerId = book.providerId
                libraryId = book.libraryId
                source = book.source.rawValue
                self.stableId = stableId ?? book.stableId
            }
        }

        var audioByKey: [Key: Book] = [:]
        for book in candidates where book.mediaType == .audiobook && book.hasAlternateFormat {
            audioByKey[Key(book)] = book
        }
        var members: [String: [Book]] = [:]
        var representatives: [String: String] = [:]
        for ebook in candidates where ebook.mediaType == .ebook && ebook.hasAlternateFormat {
            guard let linkedId = ebook.linkedAudiobookStableId,
                let audio = audioByKey[Key(ebook, stableId: linkedId)],
                audio.linkedAudiobookStableId == ebook.stableId
            else { continue }
            members[audio.uniqueId] = [audio, ebook]
            representatives[ebook.uniqueId] = audio.uniqueId
        }

        var emitted = Set<String>()
        books = candidates.compactMap { book in
            let representative = representatives[book.uniqueId] ?? book.uniqueId
            guard emitted.insert(representative).inserted else { return nil }
            return members[representative]?.first ?? book
        }
        membersByRepresentative = members
        representativeByMember = representatives
    }
}
