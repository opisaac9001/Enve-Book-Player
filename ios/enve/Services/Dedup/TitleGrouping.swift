import Foundation

nonisolated enum TitleFormat: Int, CaseIterable, Comparable, Sendable {
    case audiobook, ebook, readAloud

    init(_ book: Book) {
        if book.isReadAloudBook || book.hasEPUB3MediaOverlay {
            self = .readAloud
        } else {
            self = book.mediaType == .ebook ? .ebook : .audiobook
        }
    }

    var label: String {
        switch self {
        case .audiobook: "Audiobook"
        case .ebook: "Ebook"
        case .readAloud: "Read along"
        }
    }

    var glyph: String {
        switch self {
        case .audiobook: "headphones"
        case .ebook: "book"
        case .readAloud: "waveform"
        }
    }

    static func < (lhs: TitleFormat, rhs: TitleFormat) -> Bool { lhs.rawValue < rhs.rawValue }
}

struct TitleGroup: Identifiable {
    let members: [Book]
    let representative: Book

    var id: String { representative.uniqueId }
    var formats: [TitleFormat] { Set(members.map(TitleFormat.init)).sorted() }
}

nonisolated struct LinkedEditions: Sendable {
    var books: [Book] = []
    var audioByEbook: [String: String] = [:]
}

enum TitleGrouping {
    nonisolated static func linkedIDs(for books: [Book], links: [(String, String?, String?)]) -> Set<String> {
        var neighbors: [String: Set<String>] = [:]
        func connect(_ id: String, _ other: String?) {
            guard let other, !id.isEmpty, !other.isEmpty, id != other else { return }
            neighbors[id, default: []].insert(other)
            neighbors[other, default: []].insert(id)
        }
        for (id, audio, source) in links {
            connect(id, audio)
            connect(id, source)
        }
        for book in books {
            connect(book.stableId, book.linkedAudiobookStableId)
            connect(book.stableId, book.readAloudSourceStableId)
        }
        var pending = books.map(\.stableId).filter { neighbors[$0] != nil }
        var result = Set(pending)
        while let id = pending.popLast() {
            for other in neighbors[id] ?? [] where result.insert(other).inserted { pending.append(other) }
        }
        return result
    }

    static func groups(_ matches: [Book], linked: LinkedEditions = .init(), mergedWorkKey: (Book) -> String? = { _ in nil }) -> [TitleGroup] {
        let matchedIDs = Set(matches.map(\.uniqueId))
        var seen = Set<String>()
        let books = (matches + linked.books).filter { seen.insert($0.uniqueId).inserted }
        var parent = Array(books.indices)

        func root(_ index: Int) -> Int {
            var index = index
            while parent[index] != index {
                parent[index] = parent[parent[index]]
                index = parent[index]
            }
            return index
        }
        func union(_ indices: [Int]) {
            guard let first = indices.first else { return }
            for other in indices.dropFirst() {
                let a = root(first)
                let b = root(other)
                if a != b { parent[b] = a }
            }
        }

        var indicesByStableId: [String: [Int]] = [:]
        for (index, book) in books.enumerated() {
            indicesByStableId[book.stableId, default: []].append(index)
        }
        func uniqueTarget(_ stableId: String?, mediaType: AppMediaType?) -> Int? {
            guard let stableId, let targets = indicesByStableId[stableId], targets.count == 1 else { return nil }
            if let mediaType, books[targets[0]].mediaType != mediaType { return nil }
            return targets[0]
        }

        var audioLinks: [Int: [Int]] = [:]
        var narratedLinks: [Int: [Int]] = [:]
        var readAloudLinks: [Int: [Int]] = [:]
        for (index, book) in books.enumerated() {
            let audioID = linked.audioByEbook[book.stableId] ?? book.linkedAudiobookStableId
            if book.mediaType == .ebook, let target = uniqueTarget(audioID, mediaType: .audiobook) {
                if book.hasEPUB3MediaOverlay {
                    narratedLinks[target, default: []].append(index)
                } else {
                    audioLinks[target, default: []].append(index)
                }
            }
            if let target = uniqueTarget(book.readAloudSourceStableId, mediaType: nil), target != index {
                readAloudLinks[target, default: []].append(index)
            }
        }
        var ambiguous = Set<Int>()
        for links in [readAloudLinks, audioLinks, narratedLinks] {
            for (target, claimants) in links {
                guard Set(claimants.map { root($0) }).count == 1 else {
                    ambiguous.formUnion(claimants)
                    continue
                }
                union([target, claimants[0]])
            }
        }

        var byMergedWork: [String: [Int]] = [:]
        var byEdition: [String: [Int]] = [:]
        for (index, book) in books.enumerated() {
            if let merged = mergedWorkKey(book) {
                byMergedWork[merged, default: []].append(index)
                continue
            }
            guard !ambiguous.contains(index) else { continue }
            let author = TextNormalizer.normalizeAuthor(book.author ?? "")
            guard !author.isEmpty, author != "unknown author" else { continue }
            let edition = WorkIdentity.editionKey(for: book)
            if !edition.isEmpty { byEdition["\(edition)|\(TitleFormat(book).rawValue)", default: []].append(index) }
        }
        byMergedWork.values.forEach(union)
        for members in byEdition.values where members.count > 1 {
            let providers = members.map { books[$0].providerId }
            guard Set(providers).count == providers.count else { continue }
            union(members)
        }

        var order: [Int] = []
        var membersByRoot: [Int: [Book]] = [:]
        for (index, book) in books.enumerated() {
            let r = root(index)
            if membersByRoot[r] == nil { order.append(r) }
            membersByRoot[r, default: []].append(book)
        }
        return order.compactMap { r in
            guard let members = membersByRoot[r] else { return nil }
            let matching = members.filter { matchedIDs.contains($0.uniqueId) }
            guard !matching.isEmpty else { return nil }
            return TitleGroup(members: members, representative: representative(matching))
        }
    }

    static func representative(_ members: [Book]) -> Book {
        let started = members.filter { !$0.isFinished && WorkGrouping.progressFraction($0) > 0.001 }
        if let recent = started.max(by: { $0.lastUpdate < $1.lastUpdate }) { return recent }
        let audio = members.filter { TitleFormat($0) == .audiobook }
        return WorkGrouping.representative(audio.isEmpty ? members : audio)
    }
}
