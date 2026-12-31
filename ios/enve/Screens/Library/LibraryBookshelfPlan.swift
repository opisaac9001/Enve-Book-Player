import CoreGraphics
import Foundation

struct LibraryBookshelfProgress: Equatable {
    enum Kind: Equatable {
        case unstarted, reading, listening, both, finished
    }

    let kind: Kind
    let reading: Double?
    let listening: Double?

    static let startedThreshold = 0.001

    init(members: [Book]) {
        let active = members.filter { !$0.isFinished }
        reading = Self.startedFraction(active.filter { $0.mediaType == .ebook })
        listening = Self.startedFraction(active.filter { $0.mediaType != .ebook })
        switch (reading, listening) {
        case (.some, .some): kind = .both
        case (.some, nil): kind = .reading
        case (nil, .some): kind = .listening
        case (nil, nil): kind = members.contains(where: \.isFinished) ? .finished : .unstarted
        }
    }

    var isInProgress: Bool {
        kind == .reading || kind == .listening || kind == .both
    }

    var accessibilityLabel: String? {
        var parts: [String] = []
        if kind == .finished {
            parts.append("Finished")
        }
        let fractions = [("Reading", reading), ("Listening", listening)]
        for (verb, fraction) in fractions {
            guard let fraction else { continue }
            let label = "\(verb) \(Self.percent(fraction)) percent"
            parts.append(parts.isEmpty ? label : label.lowercased())
        }
        return parts.isEmpty ? nil : parts.joined(separator: ", ")
    }

    static func percent(_ fraction: Double) -> Int {
        Int((min(max(fraction, 0), 1) * 100).rounded())
    }

    private static func startedFraction(_ books: [Book]) -> Double? {
        guard let fraction = books.map(\.canonicalProgress).max(), fraction > startedThreshold else { return nil }
        return fraction
    }
}

struct LibraryBookshelfRowSpan: Identifiable, Equatable {
    let id: String
    let range: Range<Int>
}

enum LibraryBookshelfPlan {
    static func rows(of books: [Book], capacity: Int) -> [LibraryBookshelfRowSpan] {
        let capacity = max(capacity, 1)
        return stride(from: 0, to: books.count, by: capacity).map { start in
            LibraryBookshelfRowSpan(id: books[start].uniqueId, range: start..<min(start + capacity, books.count))
        }
    }

    static func faceOutID(in row: [Book], featuredIDs: [String], members: (Book) -> [Book]) -> String? {
        if let featured = featuredIDs.last(where: { id in row.contains { $0.uniqueId == id } }) {
            return featured
        }
        var recent: (id: String, date: Date)?
        for book in row {
            let formats = members(book)
            guard LibraryBookshelfProgress(members: formats).isInProgress,
                let date = formats.filter({ !$0.isFinished && $0.canonicalProgress > LibraryBookshelfProgress.startedThreshold }).map(\.lastUpdate).max()
            else { continue }
            if recent.map({ date > $0.date }) ?? true {
                recent = (book.uniqueId, date)
            }
        }
        if let recent {
            return recent.id
        }
        return row.map(\.uniqueId).min { lhs, rhs in
            let left = stableHash(lhs)
            let right = stableHash(rhs)
            return left == right ? lhs < rhs : left < right
        }
    }

    static func stableHash(_ string: String) -> UInt64 {
        var hash: UInt64 = 0xcbf2_9ce4_8422_2325
        for byte in string.utf8 {
            hash ^= UInt64(byte)
            hash = hash &* 0x0000_0100_0000_01b3
        }
        return hash
    }
}

struct LibraryBookshelfSpineStyle: Equatable {
    enum Ornament: Int, CaseIterable {
        case bands, doubleBands, panel, plain
    }

    static let clothCount = 12

    let clothIndex: Int
    let ornament: Ornament
    let widthWeight: CGFloat
    let heightFraction: CGFloat

    init(seed: String) {
        let hash = LibraryBookshelfPlan.stableHash(seed)
        clothIndex = Int(hash % UInt64(Self.clothCount))
        ornament = Ornament(rawValue: Int((hash >> 8) % UInt64(Ornament.allCases.count))) ?? .plain
        widthWeight = 0.82 + CGFloat((hash >> 16) % 41) / 100
        heightFraction = 0.8 + CGFloat((hash >> 32) % 21) / 100
    }
}

enum LibraryBookshelfAuthorMark {
    private static let particles: Set<String> = ["da", "de", "del", "della", "der", "di", "du", "la", "le", "van", "von"]
    private static let suffixes: Set<String> = ["jr", "sr", "ii", "iii", "iv", "phd", "md"]

    static func surname(_ author: String?) -> String? {
        let words = nameWords(author)
        guard let last = words.last else { return nil }
        var surname = [last]
        for word in words.dropLast().reversed() {
            guard particles.contains(word.lowercased()) else { break }
            surname.insert(word, at: 0)
        }
        return surname.joined(separator: " ")
    }

    static func initials(_ author: String?) -> String? {
        let letters = nameWords(author).compactMap { word in word.first(where: \.isLetter) }.map { String($0).uppercased() }
        guard let first = letters.first, let last = letters.last else { return nil }
        return letters.count > 3 ? first + last : letters.joined()
    }

    private static func nameWords(_ author: String?) -> [String] {
        guard var name = author?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty else { return [] }
        for separator in [" & ", " and ", ";"] {
            if let range = name.range(of: separator, options: .caseInsensitive) {
                name = String(name[..<range.lowerBound])
            }
        }
        let parts = name.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        if parts.count > 1 {
            // "Tolkien, J. R. R." is one inverted name; "Neil Gaiman, Terry Pratchett" lists two authors.
            let invertsName = !parts[0].contains(" ") && !isSuffix(parts[1])
            name = invertsName ? "\(parts[1]) \(parts[0])" : parts[0]
        } else {
            name = parts.first ?? ""
        }
        return name.split(whereSeparator: \.isWhitespace).map(String.init).filter { !isSuffix($0) }
    }

    private static func isSuffix(_ word: String) -> Bool {
        suffixes.contains(word.lowercased().filter(\.isLetter))
    }
}

struct LibraryBookshelfMetrics: Equatable {
    let outerPadding: CGFloat
    let stileWidth: CGFloat
    let interiorInset: CGFloat
    let spineGap: CGFloat
    let spineWidth: CGFloat
    let spineHeight: CGFloat
    let headroom: CGFloat
    let ledgeHeight: CGFloat
    let coverSlotWidth: CGFloat
    let coverGutter: CGFloat
    let interiorWidth: CGFloat

    init(width: CGFloat, isAccessibilitySize: Bool) {
        let wide = HearthAdaptive.isWide(width)
        outerPadding = wide ? 24 : 12
        stileWidth = wide ? 12 : 8
        interiorInset = wide ? 10 : 6
        spineGap = 1.5
        spineWidth = (wide ? 38 : 30) + (isAccessibilitySize ? 16 : 0)
        spineHeight = (wide ? 196 : 148) + (isAccessibilitySize ? 32 : 0)
        headroom = wide ? 18 : 14
        ledgeHeight = wide ? 16 : 13
        coverGutter = wide ? 10 : 7
        coverSlotWidth = (spineHeight * 0.94 / 1.3).rounded()
        interiorWidth = max(width - (outerPadding + stileWidth + interiorInset) * 2, spineWidth)
    }

    var bayHeight: CGFloat { spineHeight + headroom }
    var coverHeight: CGFloat { (spineHeight * 0.94).rounded() }
    var coverSlotSpan: CGFloat { coverSlotWidth + coverGutter * 2 }

    func capacity(for style: LibraryBookshelfStyle) -> Int {
        switch style {
        case .spines:
            max(spineSlots(in: interiorWidth), 3)
        case .mixed:
            max(spineSlots(in: interiorWidth - coverSlotSpan - spineGap), 1) + 1
        }
    }

    func spineWidths(weights: [CGFloat], slots: Int, available: CGFloat) -> [CGFloat] {
        guard !weights.isEmpty else { return [] }
        let gaps = CGFloat(max(max(weights.count, slots) - 1, 0)) * spineGap
        let unit = max(available - gaps, 0) / max(weights.reduce(0, +), CGFloat(slots))
        return weights.map { $0 * unit }
    }

    private func spineSlots(in available: CGFloat) -> Int {
        Int(((available + spineGap) / (spineWidth + spineGap)).rounded(.down))
    }
}

enum LibraryBookshelfRibbonMetrics {
    static func length(fraction: Double, stripWidth: CGFloat, maximum: CGFloat) -> CGFloat {
        let minimum = min(stripWidth * 1.9, maximum)
        return minimum + (maximum - minimum) * CGFloat(min(max(fraction, 0), 1))
    }
}
