import CryptoKit
import Foundation

extension ProfileSession {
    var automaticBookDetails: Bool {
        get { profile.role == .adult && defaults.bool(forKey: "automaticBookDetails") }
        set { defaults.set(newValue, forKey: "automaticBookDetails") }
    }
}

extension Book {
    var needsCatalogMetadata: Bool {
        !isComic && (mediaType == .ebook || mediaType == .audiobook) &&
            (Self.validAuthor(author) == nil || DescriptionNormalizer.normalize(description) == nil ||
             publishedYear == nil || genres?.isEmpty != false || thumb?.isEmpty != false)
    }

    private static func normalizedISBN(_ raw: String?) -> String? {
        let value = raw?.uppercased().filter { !$0.isWhitespace && $0 != "-" } ?? ""
        guard [10, 13].contains(value.count), value.dropLast().allSatisfy(\.isNumber),
              value.last?.isNumber == true || (value.count == 10 && value.last == "X") else { return nil }
        return value
    }

    func matchesCatalogEntry(title candidate: String?, authors names: [String]?, identifiers: [String]) -> Bool {
        if let isbn = Self.normalizedISBN(isbn) {
            return identifiers.compactMap(Self.normalizedISBN).contains(isbn)
        }
        func key(_ text: String) -> String {
            text.lowercased().split { !$0.isLetter && !$0.isNumber }.joined(separator: " ")
        }
        guard let author = Self.validAuthor(author), let candidate, !key(title).isEmpty,
              key(title) == key(candidate), !key(author).isEmpty else { return false }
        return names?.contains { key($0) == key(author) } == true
    }

    func catalogMetadata() async -> OpenLibraryMetadataLayer? {
        let identifier = Self.normalizedISBN(isbn)
        let writer = Self.validAuthor(author)
        guard identifier != nil || (writer != nil && !title.isEmpty) else { return nil }
        let query = identifier == nil ? title : ""
        let results = try? await GoogleBooksService.shared.search(
            query: query, author: identifier == nil ? writer : nil, isbn: identifier, limit: 5
        )
        guard !Task.isCancelled else { return nil }
        if let hit = results?.first(where: {
            matchesCatalogEntry(title: $0.title, authors: $0.authors, identifiers: [$0.isbn].compactMap { $0 })
        }) {
            return OpenLibraryMetadataLayer(
                authors: hit.authors, publisher: hit.publisher,
                publishedYear: hit.publishedDate.flatMap { Int($0.prefix(4)) },
                coverUrl: hit.imageLinks?.thumbnail ?? hit.imageLinks?.smallThumbnail,
                subjects: hit.categories, description: hit.description
            )
        }
        let library = OpenLibraryService.shared
        let docs = try? await library.search(query: identifier ?? "\(title) \(writer ?? "")", limit: 5)
        guard !Task.isCancelled, let doc = docs?.first(where: {
            matchesCatalogEntry(title: $0.title, authors: $0.authorName, identifiers: $0.isbn ?? [])
        }) else { return nil }
        var layer = library.toMetadataLayer(doc)
        if DescriptionNormalizer.normalize(description) == nil, let key = doc.key {
            layer.description = try? await library.getWorkDescription(workKey: key)
        }
        return layer
    }
}

nonisolated struct ResolvedBookDetails: Codable, Sendable {
    let saved: Date
    let source: OpenLibraryMetadataLayer
    let external: OpenLibraryMetadataLayer?

    init(book: Book, external: OpenLibraryMetadataLayer?, saved: Date = Date()) {
        self.saved = saved
        source = OpenLibraryMetadataLayer(
            authors: book.authors?.isEmpty == false ? book.authors : [book.author].compactMap { $0 },
            publisher: book.publisher, publishedYear: book.publishedYear, isbn: book.isbn,
            subjects: book.genres, language: book.language, description: book.description,
            seriesName: book.series, seriesNumber: book.seriesNumber, seriesSequence: book.seriesSequence
        )
        self.external = external
    }

    @MainActor
    func applying(to book: Book, includeExternal: Bool) -> Book {
        var result = book
        for layer in [source, includeExternal ? external : nil].compactMap({ $0 }) {
            var fields = book
            fields.authors = layer.authors
            fields.author = layer.authors?.first
            fields.publisher = layer.publisher
            fields.publishedYear = layer.publishedYear
            fields.description = layer.description
            fields.genres = layer.subjects
            fields.language = layer.language
            fields.isbn = layer.isbn
            fields.series = layer.seriesName
            fields.seriesNumber = layer.seriesNumber
            fields.seriesSequence = layer.seriesSequence
            result.fillMissingBookDetails(from: fields)
        }
        if includeExternal, result.thumb?.isEmpty != false, let cover = external?.coverUrl,
           var url = URLComponents(string: cover), let host = url.host,
           ["books.google.com", "books.googleusercontent.com", "covers.openlibrary.org"].contains(host) {
            url.scheme = "https"
            result.thumb = url.url?.absoluteString
        }
        return result
    }

    static func location(for book: Book, in directory: URL) -> URL {
        let fields = [book.uniqueId, book.libraryId, book.source.rawValue, book.mediaType.rawValue,
                      book.title, book.author ?? "", book.isbn ?? ""]
        let key = SHA256.hash(data: Data(fields.joined(separator: "\u{0}").utf8))
        return directory.appendingPathComponent("ResolvedDetails")
            .appendingPathComponent(key.map { String(format: "%02x", $0) }.joined())
    }

    static func load(_ url: URL) async -> Self? {
        guard let data = try? Data(contentsOf: url),
              let value = try? JSONDecoder().decode(Self.self, from: data),
              Date().timeIntervalSince(value.saved) < 86400 else { return nil }
        return value
    }

    func save(_ url: URL) async {
        guard !Task.isCancelled, let data = try? JSONEncoder().encode(self) else { return }
        try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? data.write(to: url, options: .atomic)
    }
}
