import Foundation

enum BookloreCatalogMapper {
    struct Context {
        let providerId: UUID
        let libraryId: String
        let source: Book.BookSource
        let serverURL: String
    }

    static let preferServerTitlesKey = "grimmoryPreferServerTitles"

    struct AudiobookDuplicates {
        private var titles: [String: [String]] = [:]
        private var members: [[String]: Set<String>] = [:]

        mutating func disambiguate(_ books: inout [Book], preferServerTitles: Bool = false) {
            guard !preferServerTitles else { return }
            let audiobooks = books.indices.filter { books[$0].mediaType == .audiobook }.map { index in
                let book = books[index]
                let name = [book.title, book.author ?? ""].map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
                return (index: index, key: [book.libraryId] + name)
            }
            for (index, key) in audiobooks {
                let id = books[index].id
                if let old = titles.updateValue(key, forKey: id), old != key {
                    members[old]?.remove(id)
                    if members[old]?.isEmpty == true { members[old] = nil }
                }
                members[key, default: []].insert(id)
            }
            for (index, key) in audiobooks where (members[key]?.count ?? 0) > 1 {
                if let title = BookloreBookMapper.title(fromPrimaryFileName: books[index].filePath) {
                    books[index].title = title
                }
            }
        }
    }

    static func isPlaceholderAudiobookTitle(_ title: String?) -> Bool {
        let value = title?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
        return value.isEmpty
            || ["unknown", "untitled", "unknown title"].contains(value)
    }

    static func audiobookTitle(_ title: String?, fileName: String?) -> String? {
        let value = title?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard isPlaceholderAudiobookTitle(value) else { return value }
        return BookloreBookMapper.title(fromPrimaryFileName: fileName) ?? (value.isEmpty ? nil : value)
    }

    static func publicationDate(_ value: String?) -> Date? {
        guard let value, value.count >= 10 else { return nil }
        let day = String(value.prefix(10))
        guard day.wholeMatch(of: /[0-9]{4}-[0-9]{2}-[0-9]{2}/) != nil else { return nil }
        return try? Date(day, strategy: .iso8601.year().month().day())
    }

    static func book(from legacy: BookloreLegacyBook, context: Context) -> Book {
        let metadata = legacy.metadata
        let resolvedType = resolvedFileType(file: legacy.primaryFile)
        let mediaType = BookloreBookMapper.mediaType(from: resolvedType)
        let title: String
        if mediaType == .audiobook {
            let candidate = [metadata?.title, legacy.title].compactMap { $0 }.first {
                !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            }
            title = audiobookTitle(
                candidate, fileName: legacy.primaryFile?.fileName ?? legacy.primaryFile?.filePath
            ) ?? legacy.name ?? "Unknown"
        } else {
            title = legacy.title ?? metadata?.title ?? legacy.name ?? "Unknown"
        }
        let seriesInfo = BookloreBookMapper.normalizedSeriesInfo(
            name: metadata?.seriesName,
            sequence: metadata?.seriesNumber.map { String($0) }
        )
        // Like Grimmory's own readProgress, catalog progress never includes audiobook progress.
        let readProgress = BookloreBookMapper.fraction(fromPercent: legacy.readProgressPercent) ?? 0
        let serverReadStatus = legacy.readStatus?.uppercased()
        let now = Date()
        let coverURL = BookloreBookMapper.versionedCoverURL(
            BookloreBookMapper.absoluteURL(
                from: "/api/books/\(legacy.id.stringValue)/cover",
                serverURL: context.serverURL,
                mediaType: mediaType
            ),
            updatedOn: mediaType == .audiobook ? metadata?.audiobookCoverUpdatedOn : nil
        )
        var result = Book(
            id: legacy.id.stringValue,
            title: title,
            author: BookloreBookMapper.displayAuthor(from: metadata?.authors),
            authors: metadata?.authors,
            narrator: metadata?.narrator,
            seriesInfo: seriesInfo,
            duration: nil,
            coverURL: coverURL,
            mediaType: mediaType,
            epubLocator: nil,
            ebookProgress: mediaType == .ebook ? readProgress : nil,
            hideFromContinue: BookloreBookMapper.statusSuppressesContinue(serverReadStatus),
            dateAdded: legacy.addedOn?.date,
            releaseDate: publicationDate(metadata?.publishedDate),
            description: metadata?.description,
            genres: metadata?.categories?.sorted(),
            chapters: [],
            publisher: metadata?.publisher,
            currentTime: 0,
            isFinished: readProgress >= Book.finishedProgressThreshold
                || serverReadStatus == "READ"
                || legacy.dateFinished != nil,
            lastUpdate: min(
                FlexibleDate.parse(legacy.dateFinished) ?? FlexibleDate.parse(legacy.lastReadTime) ?? legacy.addedOn?.date ?? now,
                now
            ),
            libraryId: legacy.libraryId?.stringValue ?? context.libraryId,
            providerId: context.providerId,
            source: context.source,
            rawMetadata: nil,
            filePath: legacy.primaryFile?.fileName ?? legacy.primaryFile?.filePath,
            publishedYear: BookloreBookMapper.publishedYear(from: metadata?.publishedDate),
            personalRating: legacy.personalRating.map { $0 / 2 },
            goodreadsRating: metadata?.goodreadsRating,
            language: metadata?.language
        )
        result.isbn = metadata?.isbn13 ?? metadata?.isbn10
        result.hardcoverBookId = metadata?.hardcoverBookId.flatMap { Int($0.stringValue) }.flatMap { $0 > 0 ? $0 : nil }
        if let slug = metadata?.hardcoverId?.trimmingCharacters(in: .whitespacesAndNewlines), !slug.isEmpty {
            result.hardcoverSlug = slug
        }
        result.serverReadStatus = serverReadStatus

        if mediaType == .ebook, legacy.hasAudiobookAlternative {
            result.hasAlternateFormat = true
        }
        if mediaType == .ebook {
            result.ebookFormat = BookloreBookMapper.normalizedEbookFormat(resolvedType)
        }
        result = applyingFormats(legacy, to: result)
        if result.mediaType == .ebook,
            legacy.epubProgress != nil || legacy.pdfProgress != nil || legacy.cbxProgress != nil,
            let progress = BookloreProgressClient.ebookProgress(
                for: result, from: legacy, format: result.ebookFormat ?? resolvedType
            )
        {
            result.ebookProgress = progress.progress
            result.epubLocator = progress.locator
            result.isFinished = result.isFinished || progress.progress >= Book.finishedProgressThreshold
        }
        return result
    }

    static func isEbookType(_ type: String?) -> Bool {
        guard let type else { return false }
        return ["EPUB", "PDF", "CBX", "CBR", "CBZ", "FB2", "MOBI", "AZW3", "AZW"].contains(type.uppercased())
    }

    static func applyingFormats(_ legacy: BookloreLegacyBook, to book: Book) -> Book {
        let files = legacy.files
        guard let ebookFile = files.first(where: { isEbookType(resolvedFileType(file: $0)) }),
            files.contains(where: { BookloreBookMapper.mediaType(from: resolvedFileType(file: $0)) == .audiobook })
        else { return book }

        var result = Book(
            id: book.id,
            title: legacy.title ?? legacy.metadata?.title ?? book.title,
            author: book.author,
            authors: book.authors,
            narrator: book.narrator,
            seriesInfo: book.seriesInfo,
            duration: nil,
            coverURL: book.coverURL,
            mediaType: .ebook,
            hideFromContinue: book.hideFromContinue,
            dateAdded: book.dateAdded,
            releaseDate: book.releaseDate,
            description: book.description,
            genres: book.genres,
            publisher: book.publisher,
            lastUpdate: book.lastUpdate,
            libraryId: book.libraryId,
            providerId: book.providerId,
            source: book.source,
            rawMetadata: book.rawMetadata,
            filePath: ebookFile.filePath ?? ebookFile.fileName,
            epub3Features: book.epub3Features,
            publishedYear: book.publishedYear,
            personalRating: book.personalRating,
            goodreadsRating: book.goodreadsRating,
            language: book.language
        )
        result.isbn = book.isbn
        result.hardcoverBookId = book.hardcoverBookId
        result.hardcoverSlug = book.hardcoverSlug
        result.serverReadStatus = book.serverReadStatus
        result.ebookFormat = BookloreBookMapper.normalizedEbookFormat(resolvedFileType(file: ebookFile))
        result.hasAlternateFormat = true
        // Absent per-file progress falls back to the summary-mapped fraction and finished state.
        result.ebookProgress = book.progressPercentage
        result.isFinished =
            book.isFinished || (result.ebookProgress ?? 0) >= Book.finishedProgressThreshold || legacy.readStatus?.uppercased() == "READ"
        return result
    }

    static func resolvedFileType(file: BookloreLegacyBookFile?) -> String? {
        BookloreBookMapper.resolvedFileType([
            file?.fileType,
            file?.fileExtension,
            file?.bookType,
            BookloreBookMapper.fileExtension(from: file?.fileName),
            BookloreBookMapper.fileExtension(from: file?.filePath),
        ])
    }
}

nonisolated struct GrimmoryTrack: Decodable {
    let index: Int?
    let fileName: String?
    let title: String?
    let duration: Double?
    let mimeType: String?
    let cumulativeStart: Double?

    private enum CodingKeys: String, CodingKey {
        case index
        case trackIndex
        case fileName
        case filename
        case title
        case duration
        case durationMs
        case mimeType
        case contentType
        case cumulativeStart
        case cumulativeStartMs
        case startOffset
        case startOffsetMs
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        index =
            try container.decodeIfPresent(Int.self, forKey: .index)
            ?? container.decodeIfPresent(Int.self, forKey: .trackIndex)
        fileName =
            try container.decodeIfPresent(String.self, forKey: .fileName)
            ?? container.decodeIfPresent(String.self, forKey: .filename)
        title = try container.decodeIfPresent(String.self, forKey: .title)

        let durationMilliseconds = try container.decodeIfPresent(Double.self, forKey: .durationMs)
        let durationValue = try container.decodeIfPresent(Double.self, forKey: .duration)
        duration = durationMilliseconds.map { $0 / 1_000 }
            ?? durationValue.map { $0 > 10_000 ? $0 / 1_000 : $0 }
        mimeType =
            try container.decodeIfPresent(String.self, forKey: .mimeType)
            ?? container.decodeIfPresent(String.self, forKey: .contentType)
        let startMilliseconds =
            try container.decodeIfPresent(Double.self, forKey: .cumulativeStartMs)
            ?? container.decodeIfPresent(Double.self, forKey: .startOffsetMs)
        let startValue =
            try container.decodeIfPresent(Double.self, forKey: .cumulativeStart)
            ?? container.decodeIfPresent(Double.self, forKey: .startOffset)
        cumulativeStart = startMilliseconds.map { $0 / 1_000 }
            ?? startValue.map { $0 > 10_000 ? $0 / 1_000 : $0 }
    }
}

nonisolated struct GrimmoryChapter: Decodable {
    let title: String?
    let start: Double?
    let end: Double?

    private enum CodingKeys: String, CodingKey {
        case title
        case start
        case end
        case startTimeMs
        case endTimeMs
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        title = try container.decodeIfPresent(String.self, forKey: .title)

        let startMilliseconds = try container.decodeIfPresent(Double.self, forKey: .startTimeMs)
        let startValue = try container.decodeIfPresent(Double.self, forKey: .start)
        let endMilliseconds = try container.decodeIfPresent(Double.self, forKey: .endTimeMs)
        let endValue = try container.decodeIfPresent(Double.self, forKey: .end)
        start = startMilliseconds.map { $0 / 1_000 }
            ?? startValue.map { $0 > 10_000 ? $0 / 1_000 : $0 }
        end = endMilliseconds.map { $0 / 1_000 }
            ?? endValue.map { $0 > 10_000 ? $0 / 1_000 : $0 }
    }
}

nonisolated struct BookloreAudiobookInfo: Decodable {
    let bookId: Int?
    let bookFileId: Int?
    let title: String?
    let author: String?
    let narrator: String?
    let duration: Double?
    let tracks: [GrimmoryTrack]?
    let chapters: [GrimmoryChapter]?

    private enum CodingKeys: String, CodingKey {
        case bookId
        case bookFileId
        case title
        case author
        case narrator
        case duration
        case durationMs
        case tracks
        case chapters
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        bookId = try container.decodeIfPresent(Int.self, forKey: .bookId)
        bookFileId = try container.decodeIfPresent(Int.self, forKey: .bookFileId)
        title = try container.decodeIfPresent(String.self, forKey: .title)
        author = try container.decodeIfPresent(String.self, forKey: .author)
        narrator = try container.decodeIfPresent(String.self, forKey: .narrator)
        let durationMilliseconds = try container.decodeIfPresent(Double.self, forKey: .durationMs)
        let durationValue = try container.decodeIfPresent(Double.self, forKey: .duration)
        duration = durationMilliseconds.map { $0 / 1_000 }
            ?? durationValue.map { $0 > 10_000 ? $0 / 1_000 : $0 }
        tracks = try container.decodeIfPresent([GrimmoryTrack].self, forKey: .tracks)
        chapters = try container.decodeIfPresent([GrimmoryChapter].self, forKey: .chapters)
    }
}
