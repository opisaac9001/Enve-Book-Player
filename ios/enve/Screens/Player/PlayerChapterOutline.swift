import Foundation

struct PlayerChapterOutline: Equatable {
    struct Row: Identifiable, Equatable {
        let index: Int
        let chapter: Chapter
        let title: String

        var id: Int { index }
    }

    struct Group: Identifiable, Equatable {
        let title: String
        let heading: Row?
        let members: [Row]

        var id: Int { rows[0].index }
        var rows: [Row] { (heading.map { [$0] } ?? []) + members }
        var duration: Double { rows.reduce(0) { $0 + $1.chapter.duration } }

        func contains(_ index: Int) -> Bool {
            rows.contains { $0.index == index }
        }
    }

    enum Item: Identifiable, Equatable {
        case chapter(Row)
        case group(Group)

        var id: Int {
            switch self {
            case .chapter(let row): row.index
            case .group(let group): group.id
            }
        }
    }

    let items: [Item]

    init(chapters: [Chapter]) {
        items = Self.delimitedItems(chapters)
            ?? Self.headingItems(chapters)
            ?? chapters.indices.map { .chapter(Self.row(chapters, $0)) }
    }

    var isNested: Bool {
        items.contains { if case .group = $0 { true } else { false } }
    }

    func group(containing index: Int) -> Group? {
        for case .group(let group) in items where group.contains(index) {
            return group
        }
        return nil
    }
}

extension PlayerChapterOutline {
    private static let headingLabels = ["volume", "book", "part", "section"]

    private static let writtenNumbers: [String: Int] = [
        "one": 1, "two": 2, "three": 3, "four": 4, "five": 5, "six": 6, "seven": 7, "eight": 8, "nine": 9,
        "ten": 10, "eleven": 11, "twelve": 12, "thirteen": 13, "fourteen": 14, "fifteen": 15, "sixteen": 16,
        "seventeen": 17, "eighteen": 18, "nineteen": 19, "twenty": 20, "thirty": 30, "forty": 40, "fifty": 50,
        "sixty": 60, "seventy": 70, "eighty": 80, "ninety": 90,
    ]

    private static func row(_ chapters: [Chapter], _ index: Int, title: String? = nil) -> Row {
        let trimmed = (title ?? chapters[index].title).trimmingCharacters(in: .whitespacesAndNewlines)
        return Row(index: index, chapter: chapters[index], title: trimmed.isEmpty ? "Chapter \(index + 1)" : trimmed)
    }

    private static func headingItems(_ chapters: [Chapter]) -> [Item]? {
        let headings = chapters.map { heading(in: $0.title) }

        for label in headingLabels {
            let starts = headings.indices.filter { headings[$0]?.label == label }
            guard starts.count >= 2 else { continue }
            let numbers = starts.compactMap { headings[$0]?.number }
            guard zip(numbers, numbers.dropFirst()).allSatisfy({ $0 < $1 }) else { continue }

            var items: [Item] = (0..<starts[0]).map { .chapter(row(chapters, $0)) }
            var memberCounts: [Int] = []
            for (offset, start) in starts.enumerated() {
                let end = offset + 1 < starts.count ? starts[offset + 1] : chapters.count
                let headingRow = row(chapters, start)
                let members = (start + 1..<end).map { row(chapters, $0) }
                items.append(.group(Group(title: headingRow.title, heading: headingRow, members: members)))
                memberCounts.append(members.count)
            }

            guard memberCounts.filter({ $0 > 0 }).count >= 2,
                  memberCounts.reduce(0, +) >= starts.count
            else { continue }
            return items
        }
        return nil
    }

    private static func delimitedItems(_ chapters: [Chapter]) -> [Item]? {
        let splits = chapters.map { delimitedParts(of: $0.title) }
        let delimitedCount = splits.compactMap { $0 }.count
        guard delimitedCount >= 2, delimitedCount * 2 >= chapters.count else { return nil }

        var items: [Item] = []
        var keys: [String] = []
        var run: [Int] = []

        func closeRun() {
            guard let first = run.first, let prefix = splits[first]?.prefix else { return }
            let members = run.map { row(chapters, $0, title: splits[$0]?.suffix) }
            items.append(.group(Group(title: prefix, heading: nil, members: members)))
            keys.append(prefix.lowercased())
            run = []
        }

        for index in chapters.indices {
            if let split = splits[index] {
                if let last = run.last, splits[last]?.prefix.lowercased() != split.prefix.lowercased() {
                    closeRun()
                }
                run.append(index)
            } else {
                closeRun()
                items.append(.chapter(row(chapters, index)))
            }
        }
        closeRun()

        let groups = items.compactMap { if case .group(let group) = $0 { group } else { nil } }
        let repeatedCount = groups.filter { $0.members.count >= 2 }.reduce(0) { $0 + $1.members.count }
        guard groups.count >= 2,
              Set(keys).count == keys.count,
              repeatedCount * 2 >= delimitedCount
        else { return nil }
        return items
    }

    private static func heading(in title: String) -> (label: String, number: Int)? {
        let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard
            let match = trimmed.wholeMatch(
                of: /(?<label>volume|vol\.?|book|part|section)\s+(?<number>[a-z0-9]+(?:-[a-z]+)?)(?:\s*[:.,\-–—]\s*.*)?/
                    .ignoresCase()
            ),
            let number = number(from: String(match.number))
        else { return nil }
        let label = match.label.lowercased()
        return (label.hasPrefix("vol") ? "volume" : label, number)
    }

    private static func delimitedParts(of title: String) -> (prefix: String, suffix: String)? {
        let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let strong = [" > ", " | ", " / ", " » ", " › "]
            .compactMap { trimmed.range(of: $0) }
            .min { $0.lowerBound < $1.lowerBound }
        if let strong {
            return nonEmpty(String(trimmed[..<strong.lowerBound]), String(trimmed[strong.upperBound...]))
        }

        // Colons and dashes are common inside ordinary titles, so they only split after a numbered heading label.
        guard
            let match = trimmed.wholeMatch(
                of: /(?<prefix>(?:volume|vol\.?|book|part|section)\s+(?<number>[a-z0-9]+(?:-[a-z]+)?))(?:\s*[:,–—]\s*|\s+-\s+)(?<suffix>.+)/
                    .ignoresCase()
            ),
            number(from: String(match.number)) != nil
        else { return nil }
        return nonEmpty(String(match.prefix), String(match.suffix))
    }

    private static func nonEmpty(_ prefix: String, _ suffix: String) -> (prefix: String, suffix: String)? {
        let prefix = prefix.trimmingCharacters(in: .whitespaces)
        let suffix = suffix.trimmingCharacters(in: .whitespaces)
        return prefix.isEmpty || suffix.isEmpty ? nil : (prefix, suffix)
    }

    private static func number(from token: String) -> Int? {
        let token = token.lowercased()
        if let value = Int(token) { return value }
        if let value = romanValue(token) { return value }

        let words = token.split(separator: "-").map(String.init)
        let values = words.compactMap { writtenNumbers[$0] }
        guard values.count == words.count else { return nil }
        switch values.count {
        case 1:
            return values[0]
        case 2 where values[0] >= 20 && values[1] < 10:
            return values[0] + values[1]
        default:
            return nil
        }
    }

    private static func romanValue(_ token: String) -> Int? {
        guard !token.isEmpty, token.wholeMatch(of: /c{0,3}(?:xc|xl|l?x{0,3})(?:ix|iv|v?i{0,3})/) != nil else {
            return nil
        }
        let digits: [Character: Int] = ["i": 1, "v": 5, "x": 10, "l": 50, "c": 100]
        var total = 0
        var previous = 0
        for value in token.reversed().compactMap({ digits[$0] }) {
            total += value < previous ? -value : value
            previous = value
        }
        return total
    }
}
