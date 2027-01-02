import Foundation
import Logging

extension BookloreProvider {
    static func isCancellation(_ error: Error) -> Bool {
        error is CancellationError || (error as? URLError)?.code == .cancelled
    }

    func hardcoverCatalogLinks() async throws -> [Int: (Int?, String?)] {
        struct Row: Decodable {
            struct Metadata: Decodable {
                let hardcoverId: String?
                let hardcoverBookId: FlexibleID?
            }
            let id: FlexibleID
            let metadata: Metadata?
        }
        let request = try makeRequest(path: "/api/v1/books", queryItems: [
            URLQueryItem(name: "withDescription", value: "false"),
            URLQueryItem(name: "stripForListView", value: "false")
        ])
        let (data, response) = try await performAuthorizedRequest(request)
        guard response.statusCode == 200 else { throw ProviderError.invalidResponse }
        let rows = try JSONDecoder().decode([Row].self, from: data)
        var links: [Int: (Int?, String?)] = [:]
        for row in rows {
            guard let id = Int(row.id.stringValue), let metadata = row.metadata else { continue }
            let number = metadata.hardcoverBookId.flatMap { Int($0.stringValue) }
            if number != nil || metadata.hardcoverId != nil { links[id] = (number, metadata.hardcoverId) }
        }
        return links
    }

    func makeCompanionAudiobooks(forEbooks ebooks: inout [Book]) -> [Book] {
        disambiguateAudiobooks(&ebooks)
        var companions: [Book] = []
        for index in ebooks.indices {
            let ebook = ebooks[index]
            guard ebook.mediaType == .ebook,
                ebook.hasAlternateFormat,
                ebook.epub3Features?.hasMediaOverlay != true,
                !ebook.id.hasPrefix(Self.companionAudiobookIDPrefix)
            else { continue }

            let audiobookStableId = "grimmory:\(connection.id.uuidString):\(Self.companionAudiobookIDPrefix + ebook.id)"

            ebooks[index].linkedAudiobookStableId = audiobookStableId
            ebooks[index].hasAlternateFormat = false

            companions.append(makeCompanionAudiobook(forEbook: ebook))
        }
        return companions
    }

    func makeCompanionAudiobook(forEbook ebook: Book) -> Book {
        let audiobookId = Self.companionAudiobookIDPrefix + ebook.id
        let ebookStableId = "grimmory:\(connection.id.uuidString):\(ebook.id)"

        var audiobook = Book(
            id: audiobookId,
            title: ebook.title,
            author: ebook.author,
            authors: ebook.authors,
            narrator: nil,
            seriesInfo: ebook.seriesInfo,
            duration: nil,
            coverURL: absoluteURL(
                from: fallbackCoverPath(for: ebook.id, mediaType: .audiobook),
                mediaType: .audiobook
            ),
            mediaType: .audiobook,
            hideFromContinue: false,
            dateAdded: ebook.addedAt,
            releaseDate: ebook.releaseDate,
            description: ebook.description,
            genres: ebook.genres,
            publisher: ebook.publisher,
            currentTime: 0,
            isFinished: false,
            lastUpdate: ebook.lastUpdate,
            libraryId: ebook.libraryId,
            providerId: connection.id,
            source: .booklore,
            rawMetadata: nil,
            filePath: nil,
            publishedYear: ebook.publishedYear,
            personalRating: ebook.personalRating,
            goodreadsRating: ebook.goodreadsRating
        )
        audiobook.hardcoverBookId = ebook.hardcoverBookId
        audiobook.hardcoverSlug = ebook.hardcoverSlug
        audiobook.linkedAudiobookStableId = ebookStableId
        return audiobook
    }

    func mapToBook(_ detail: BookloreLegacyBook, fallbackLibraryId: String) -> Book {
        var books = [BookloreCatalogMapper.book(from: detail, context: catalogMapperContext(libraryId: fallbackLibraryId))]
        disambiguateAudiobooks(&books)
        var book = books[0]

        let readAloudTags: Set<String> = ["read aloud", "readaloud", "read-aloud"]
        if book.genres?.contains(where: { readAloudTags.contains($0.lowercased()) }) == true {
            book.epub3Features = EPUB3Features(hasMediaOverlay: true, hasFixedLayout: false, smilFileCount: 1)
        }

        return book
    }
}
