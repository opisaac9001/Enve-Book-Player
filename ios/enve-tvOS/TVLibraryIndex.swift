import Foundation

nonisolated struct TVLibraryIndex {
    enum Order: String, CaseIterable {
        case title = "Titles"
        case newest = "Newest"
        case authors = "Authors"
        case series = "Series"

        var grouped: Bool { self == .authors || self == .series }
    }

    struct Group: Identifiable {
        let name: String
        var books: [Book]
        var id: String { name }
    }

    var books: [Book] = []
    var groups: [Group] = []
    var letters: [String] = []

    private static func initial(_ name: String) -> String {
        guard let letter = name.first, letter.isLetter else { return "#" }
        return String(letter).uppercased()
    }

    @concurrent
    static func browse(_ books: [Book], order: Order, letter: String?) async -> Self {
        if !order.grouped {
            let letters = Set(books.map { initial($0.title) }).sorted()
            var matches = letter.map { key in books.filter { initial($0.title) == key } } ?? books
            if order == .newest {
                matches.sort { ($0.addedAt ?? .distantPast) > ($1.addedAt ?? .distantPast) }
            }
            return Self(books: matches, letters: letters)
        }

        var groups: [String: Group] = [:]
        for book in books {
            if Task.isCancelled { return Self() }
            let names: [String]
            if order == .series {
                names = [book.series ?? ""]
            } else if let authors = book.authors, !authors.isEmpty {
                names = authors
            } else {
                names = [book.author ?? ""]
            }
            for name in names {
                let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
                let key = trimmed.lowercased()
                guard !key.isEmpty, groups[key]?.books.last?.stableId != book.stableId else { continue }
                groups[key, default: Group(name: trimmed, books: [])].books.append(book)
            }
        }
        if order == .series {
            for key in groups.keys {
                groups[key]?.books.sort { sequence($0) < sequence($1) }
            }
        }
        let letters = Set(groups.values.map { initial($0.name) }).sorted()
        let matches = groups.values.filter { letter == nil || initial($0.name) == letter }
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
        return Self(groups: matches, letters: letters)
    }

    static func sequence(_ book: Book) -> Double {
        book.seriesSequence.flatMap(Double.init) ?? book.seriesNumber.map(Double.init) ?? .infinity
    }
}
