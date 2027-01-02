import Foundation

enum LibraryStatusFilter: String, CaseIterable, Codable {
    case all, listening, reading, finished, downloaded

    var title: String {
        switch self {
        case .all: "All"
        case .listening: "Listening"
        case .reading: "Reading"
        case .finished: "Finished"
        case .downloaded: "Downloaded"
        }
    }
}

enum LibrarySort: String, CaseIterable, Codable {
    case recent, recentlyRead, title, author, authorSurname, narrator, narratorSurname, series, progress, duration, year, goodreadsRating

    var title: String {
        switch self {
        case .recent: "Recently Added"
        case .recentlyRead: "Recently Read"
        case .title: "Title"
        case .author: "Author given"
        case .authorSurname: "Author surname"
        case .narrator: "Narrator given"
        case .narratorSurname: "Narrator surname"
        case .series: "Series"
        case .progress: "Progress"
        case .duration: "Duration"
        case .year: "Published year"
        case .goodreadsRating: "Rating"
        }
    }
}

enum LibrarySortDirection: String, CaseIterable, Codable {
    case ascending, descending

    var title: String {
        switch self {
        case .ascending: "Ascending"
        case .descending: "Descending"
        }
    }

    var glyph: String {
        switch self {
        case .ascending: "arrow.up"
        case .descending: "arrow.down"
        }
    }
}

struct LibrarySortDescriptor: Hashable, Codable {
    var field: LibrarySort
    var direction: LibrarySortDirection

    var title: String {
        field.title
    }

    var summary: String {
        "\(field.title) \(direction == .ascending ? "asc" : "desc")"
    }
}

nonisolated enum DetailSeriesOrder {
    static func sorted(_ books: [Book]) -> [Book] {
        books.sorted { lhs, rhs in
            let l = sequence(of: lhs)
            let r = sequence(of: rhs)
            if l != r { return l < r }
            return lhs.title.localizedStandardCompare(rhs.title) == .orderedAscending
        }
    }

    private static func sequence(of book: Book) -> Double {
        book.seriesSequence.flatMap(Double.init)
            ?? book.seriesNumber.map(Double.init)
            ?? .greatestFiniteMagnitude
    }
}

struct FolderOptions: Equatable, Codable {
    enum Field: Hashable, Codable {
        case library(LibrarySort)
        case publication
        case download

        static var all: [Self] { [.publication, .download] + LibrarySort.allCases.map(Self.library) }

        var title: String {
            switch self {
            case .library(let sort): sort.title
            case .publication: "Publication date"
            case .download: "Download date"
            }
        }

        var direction: LibrarySortDirection {
            switch self {
            case .library(.title), .library(.series), .library(.author), .library(.authorSurname),
                 .library(.narrator), .library(.narratorSurname): .ascending
            default: .descending
            }
        }
    }

    struct Rule: Codable, Equatable {
        let field: Field
        var direction: LibrarySortDirection
    }

    var rules: [Rule] = []
    var status = LibraryStatusFilter.all
    var needsDates: Bool { rules.contains { $0.field == .download } }
}
