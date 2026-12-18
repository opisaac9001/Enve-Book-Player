import Foundation

struct HardcoverTransferBook: Codable, Equatable, Sendable {
    var id: Int
    var title: String
    var userBookId: Int? = nil
    var slug: String? = nil
    var author: String? = nil
    var series: String? = nil
    var seriesNumber: Double? = nil
    var narrator: String? = nil
    var editionId: Int? = nil
    var isbn: String? = nil
    var asin: String? = nil
    var pages: Int? = nil
    var seconds: Int? = nil
    var status: Int? = nil
    var rating: Double? = nil
    var progress: Double? = nil
    var review: String? = nil
    var updatedAt: String? = nil
    var reads: [HardcoverTransferRead] = []
    var lists: [String] = []
    var cover: String? = nil
}

struct HardcoverTransferRead: Codable, Equatable, Sendable {
    var id: Int
    var started: String? = nil
    var finished: String? = nil
}

enum HardcoverTransferError: LocalizedError, Equatable {
    case invalidValue
    case invalidStatus
    case notInLibrary
    case editionMismatch
    case completedRead
    case missingLength
    case rejected

    var errorDescription: String? {
        switch self {
        case .invalidValue: "The value is outside the range Hardcover accepts."
        case .invalidStatus: "Hardcover does not recognize this reading status."
        case .notInLibrary: "This book is not in your Hardcover library."
        case .editionMismatch: "The edition does not match the one selected on Hardcover."
        case .completedRead: "Hardcover already records this read as finished."
        case .missingLength: "The Hardcover edition has no page count or audio length."
        case .rejected: "Hardcover did not apply the change."
        }
    }
}

enum HardcoverTransferQuery {
    static let pageSize = 100

    // Narrators are edition contributions; authors are the book's uncredited-role contributions.
    static let edition = """
        id book_id pages audio_seconds reading_format_id isbn_10 isbn_13 asin image { url }
        contributions(where: {contribution: {_eq: "Narrator"}}, order_by: {id: asc}) { author { name } }
        """
    static let book = """
        id title slug cached_contributors image { url }
        contributions(where: {contribution: {_is_null: true}}, order_by: {id: asc}) { author { name } }
        featured_book_series { position series { name } }
        """
    static let userBook = """
        id book_id status_id rating review_markdown review_raw edition_id updated_at
        book { \(book) } edition { \(edition) }
        """
    static let read = """
        id user_book_id started_at finished_at progress_pages progress_seconds edition_id edition { \(edition) }
        """
    static let listBook = """
        id list_id book_id edition_id list { name } book { \(book) } edition { \(edition) }
        """

    static let userBooks = """
        query TransferUserBooks($limit: Int!, $offset: Int!) {
            me { user_books(order_by: {id: asc}, limit: $limit, offset: $offset) { \(userBook) } }
        }
        """
    static let reads = """
        query TransferReads($userId: Int!, $limit: Int!, $offset: Int!) {
            user_book_reads(
                where: {user_book: {user_id: {_eq: $userId}}},
                order_by: [{user_book_id: asc}, {id: asc}], limit: $limit, offset: $offset
            ) { \(read) }
        }
        """
    static let listBooks = """
        query TransferListBooks($userId: Int!, $limit: Int!, $offset: Int!) {
            list_books(
                where: {list: {user_id: {_eq: $userId}}},
                order_by: [{list_id: asc}, {id: asc}], limit: $limit, offset: $offset
            ) { \(listBook) }
        }
        """
    static let single = """
        query TransferBook($bookId: Int!, $userId: Int!) {
            me { user_books(where: {book_id: {_eq: $bookId}}, order_by: {id: asc}, limit: 1) { \(userBook) } }
            user_book_reads(
                where: {user_book: {user_id: {_eq: $userId}, book_id: {_eq: $bookId}}},
                order_by: [{user_book_id: asc}, {id: asc}]
            ) { \(read) }
            list_books(
                where: {book_id: {_eq: $bookId}, list: {user_id: {_eq: $userId}}},
                order_by: [{list_id: asc}, {id: asc}]
            ) { \(listBook) }
        }
        """
    static let statusTarget = """
        query TransferStatusTarget($bookId: Int!) {
            me { user_books(where: {book_id: {_eq: $bookId}}, order_by: {id: asc}, limit: 1) { id status_id } }
        }
        """
    static let progressTarget = """
        query TransferProgressTarget($bookId: Int!, $editionId: Int!) {
            me {
                user_books(where: {book_id: {_eq: $bookId}}, order_by: {id: asc}, limit: 1) {
                    id edition_id
                    user_book_reads(order_by: {id: desc}, limit: 1) { id started_at finished_at edition_id }
                }
            }
            editions(where: {id: {_eq: $editionId}}, limit: 1) { id book_id pages audio_seconds reading_format_id }
        }
        """

    private static let userBookResult = "error user_book { id status_id rating privacy_setting_id review_markdown }"
    private static let readResult = "error user_book_read { id progress_pages progress_seconds edition_id }"

    static let updateUserBook = """
        mutation TransferUpdateUserBook($id: Int!, $object: UserBookUpdateInput!) {
            result: update_user_book(id: $id, object: $object) { \(userBookResult) }
        }
        """
    static let insertUserBook = """
        mutation TransferInsertUserBook($object: UserBookCreateInput!) {
            result: insert_user_book(object: $object) { \(userBookResult) }
        }
        """
    static let updateRead = """
        mutation TransferUpdateRead($id: Int!, $object: DatesReadInput!) {
            result: update_user_book_read(id: $id, object: $object) { \(readResult) }
        }
        """
    static let insertRead = """
        mutation TransferInsertRead($userBookId: Int!, $object: DatesReadInput!) {
            result: insert_user_book_read(user_book_id: $userBookId, user_book_read: $object) { \(readResult) }
        }
        """
}

enum HardcoverTransferPayload {
    struct Name: Decodable { let name: String? }
    struct Contribution: Decodable { let author: Name? }

    struct Edition: Decodable {
        let id: Int
        var bookId: Int? = nil
        var pages: Int? = nil
        var audioSeconds: Int? = nil
        var readingFormatId: Int? = nil
        var isbn10: String? = nil
        var isbn13: String? = nil
        var asin: String? = nil
        var image: HardcoverImage? = nil
        var contributions: [Contribution]? = nil
    }

    struct Book: Decodable {
        struct SeriesLink: Decodable {
            let position: Double?
            let series: Name?
        }

        let id: Int
        let title: String
        let slug: String?
        let cachedContributors: FlexibleContributors?
        let image: HardcoverImage?
        let contributions: [Contribution]?
        let featuredBookSeries: SeriesLink?
    }

    struct UserBook: Decodable {
        let id: Int
        let bookId: Int
        let statusId: Int?
        let rating: Double?
        let reviewMarkdown: String?
        let reviewRaw: String?
        let editionId: Int?
        let updatedAt: String?
        let book: Book
        let edition: Edition?
    }

    struct Read: Decodable {
        let id: Int
        let userBookId: Int
        let startedAt: String?
        let finishedAt: String?
        let progressPages: Int?
        let progressSeconds: Int?
        let editionId: Int?
        let edition: Edition?
    }

    struct ListBook: Decodable {
        let id: Int
        let listId: Int
        let bookId: Int
        let editionId: Int?
        let list: Name?
        let book: Book
        let edition: Edition?
    }

    struct Owner<Entry: Decodable>: Decodable { let userBooks: [Entry] }

    struct UserBooksPage: Decodable {
        let me: [Owner<UserBook>]
        func rows() throws -> [UserBook] {
            guard let owner = me.first else { throw HardcoverError.invalidResponse }
            return owner.userBooks
        }
    }

    struct ReadsPage: Decodable { let userBookReads: [Read] }
    struct ListBooksPage: Decodable { let listBooks: [ListBook] }

    struct Snapshot: Decodable {
        let me: [Owner<UserBook>]
        let userBookReads: [Read]
        let listBooks: [ListBook]
    }

    struct StatusTarget: Decodable {
        struct Entry: Decodable {
            let id: Int
            let statusId: Int?
        }
        let me: [Owner<Entry>]
    }

    struct ProgressTarget: Decodable {
        struct Entry: Decodable {
            let id: Int
            let editionId: Int?
            let userBookReads: [Read]
        }
        struct Read: Decodable {
            let id: Int
            let startedAt: String?
            let finishedAt: String?
            let editionId: Int?
        }
        let me: [Owner<Entry>]
        let editions: [Edition]
    }

    struct UserBookWrite: Decodable {
        struct Row: Decodable {
            let id: Int
            let statusId: Int?
            let rating: Double?
            let privacySettingId: Int?
            let reviewMarkdown: String?
        }
        struct Result: Decodable {
            let error: String?
            let userBook: Row?
        }
        let result: Result?

        func confirmed(id expected: Int?, where accepted: (Row) -> Bool) throws {
            guard let result else { throw HardcoverError.invalidResponse }
            if let error = result.error, !error.isEmpty { throw HardcoverError.graphQLError(message: error) }
            guard let row = result.userBook, row.id > 0, expected.map({ $0 == row.id }) ?? true, accepted(row) else {
                throw HardcoverTransferError.rejected
            }
        }
    }

    struct ReadWrite: Decodable {
        struct Row: Decodable {
            let id: Int
            let progressPages: Int?
            let progressSeconds: Int?
            let editionId: Int?
        }
        struct Result: Decodable {
            let error: String?
            let userBookRead: Row?
        }
        let result: Result?

        func confirm(_ plan: HardcoverTransferProgressPlan) throws {
            guard let result else { throw HardcoverError.invalidResponse }
            if let error = result.error, !error.isEmpty { throw HardcoverError.graphQLError(message: error) }
            guard let row = result.userBookRead, row.id > 0, plan.readId.map({ $0 == row.id }) ?? true,
                  row.editionId == plan.editionId,
                  plan.pages.map({ $0 == row.progressPages }) ?? true,
                  plan.seconds.map({ $0 == row.progressSeconds }) ?? true
            else { throw HardcoverTransferError.rejected }
        }
    }
}

struct HardcoverTransferProgressPlan: Equatable {
    let userBookId: Int
    let readId: Int?
    let startedAt: String?
    let editionId: Int
    let pages: Int?
    let seconds: Int?

    var readInput: [String: Any] {
        var input: [String: Any] = ["edition_id": editionId]
        if let pages { input["progress_pages"] = pages }
        if let seconds { input["progress_seconds"] = seconds }
        if let startedAt { input["started_at"] = startedAt }
        return input
    }
}

extension HardcoverTransferProgressPlan {
    init(bookId: Int, editionId: Int, progress: Double, target: HardcoverTransferPayload.ProgressTarget) throws {
        guard progress.isFinite, (0...1).contains(progress) else { throw HardcoverTransferError.invalidValue }
        guard let entry = target.me.first?.userBooks.first else { throw HardcoverTransferError.notInLibrary }
        guard let edition = target.editions.first, edition.id == editionId, edition.bookId == bookId else {
            throw HardcoverTransferError.editionMismatch
        }
        let read = entry.userBookReads.first
        guard read?.finishedAt == nil else { throw HardcoverTransferError.completedRead }
        if let selected = read?.editionId ?? entry.editionId, selected != editionId {
            throw HardcoverTransferError.editionMismatch
        }
        let audio = edition.audioSeconds.flatMap { $0 > 0 ? $0 : nil }
        let pages = edition.pages.flatMap { $0 > 0 ? $0 : nil }
        if let audio, edition.readingFormatId == 2 || pages == nil {
            self.init(userBookId: entry.id, readId: read?.id, startedAt: read?.startedAt, editionId: editionId,
                      pages: nil, seconds: Int((progress * Double(audio)).rounded()))
        } else if let pages {
            self.init(userBookId: entry.id, readId: read?.id, startedAt: read?.startedAt, editionId: editionId,
                      pages: Int((progress * Double(pages)).rounded()), seconds: nil)
        } else {
            throw HardcoverTransferError.missingLength
        }
    }
}

enum HardcoverTransferCatalog {
    typealias Payload = HardcoverTransferPayload

    static func books(userBooks: [Payload.UserBook], reads: [Payload.Read], listBooks: [Payload.ListBook]) -> [HardcoverTransferBook] {
        var readsByUserBook: [Int: [Int: Payload.Read]] = [:]
        for read in reads { readsByUserBook[read.userBookId, default: [:]][read.id] = read }

        var listNames: [Int: [String]] = [:]
        var listOnly: [Int: Payload.ListBook] = [:]
        var listOnlyOrder: [Int] = []
        let ownedBookIds = Set(userBooks.map(\.bookId))
        for entry in listBooks.sorted(by: { ($0.listId, $0.id) < ($1.listId, $1.id) }) {
            if let name = entry.list?.name, !(listNames[entry.bookId]?.contains(name) ?? false) {
                listNames[entry.bookId, default: []].append(name)
            }
            if !ownedBookIds.contains(entry.bookId), listOnly[entry.bookId] == nil {
                listOnly[entry.bookId] = entry
                listOnlyOrder.append(entry.bookId)
            }
        }

        var seenBooks = Set<Int>()
        let owned = userBooks.sorted { $0.id < $1.id }.filter { seenBooks.insert($0.bookId).inserted }.map { userBook in
            let history = (readsByUserBook[userBook.id] ?? [:]).values.sorted { $0.id < $1.id }
            return book(userBook, reads: history, lists: listNames[userBook.bookId] ?? [])
        }
        let unshelved = listOnlyOrder.compactMap { listOnly[$0] }.map { entry in
            book(entry.book, edition: entry.edition, editionId: entry.editionId, lists: listNames[entry.bookId] ?? [])
        }
        return owned + unshelved
    }

    static func book(_ userBook: Payload.UserBook, reads: [Payload.Read], lists: [String]) -> HardcoverTransferBook {
        let newest = reads.last
        let editionId = newest?.editionId ?? userBook.editionId
        let edition = newest?.editionId == nil ? userBook.edition : newest?.edition
        var result = book(userBook.book, edition: edition, editionId: editionId, lists: lists)
        result.userBookId = userBook.id
        result.status = userBook.statusId
        result.rating = userBook.rating
        result.review = [userBook.reviewMarkdown, userBook.reviewRaw]
            .compactMap { $0 }
            .first { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
        result.updatedAt = userBook.updatedAt
        result.progress = progress(of: newest, edition: edition)
        result.reads = reads.map { HardcoverTransferRead(id: $0.id, started: $0.startedAt, finished: $0.finishedAt) }
        return result
    }

    static func progress(of read: Payload.Read?, edition: Payload.Edition?) -> Double? {
        guard let read else { return nil }
        if read.finishedAt != nil { return 1 }
        if let seconds = read.progressSeconds, let total = edition?.audioSeconds, total > 0 {
            return min(1, max(0, Double(seconds) / Double(total)))
        }
        if let pages = read.progressPages, let total = edition?.pages, total > 0 {
            return min(1, max(0, Double(pages) / Double(total)))
        }
        return nil
    }

    private static func book(_ book: Payload.Book, edition: Payload.Edition?, editionId: Int?, lists: [String]) -> HardcoverTransferBook {
        HardcoverTransferBook(
            id: book.id,
            title: book.title,
            slug: book.slug,
            author: names(book.contributions) ?? book.cachedContributors?.value,
            series: book.featuredBookSeries?.series?.name,
            seriesNumber: book.featuredBookSeries?.position,
            narrator: names(edition?.contributions),
            editionId: editionId,
            isbn: edition?.isbn13 ?? edition?.isbn10,
            asin: edition?.asin,
            pages: edition?.pages,
            seconds: edition?.audioSeconds,
            lists: lists,
            cover: edition?.image?.url ?? book.image?.url
        )
    }

    private static func names(_ contributions: [Payload.Contribution]?) -> String? {
        var seen = Set<String>()
        let names = (contributions ?? []).compactMap(\.author?.name).filter { !$0.isEmpty && seen.insert($0).inserted }
        return names.isEmpty ? nil : names.joined(separator: ", ")
    }
}
