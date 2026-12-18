#if os(iOS)
import Foundation

struct HardcoverCandidate: Equatable, Identifiable {
    let key: String
    let remoteId: Int?
    let alternatives: [Int]
    let reason: String
    let confident: Bool

    var id: String { key }
}

struct HardcoverChange: Equatable, Identifiable {
    let field: String
    let local: Double?
    let remote: Double?
    let canImport: Bool
    let canExport: Bool
    let suggested: String?
    let warning: String?

    var id: String { field }
}

enum HardcoverComparison {
    private static func normalized(_ value: String?) -> String {
        (value ?? "").folding(options: [.diacriticInsensitive, .caseInsensitive], locale: Locale(identifier: "en_US_POSIX"))
            .split { !$0.isLetter && !$0.isNumber }.joined(separator: " ")
    }

    private static func isbnKey(_ isbn: String?) -> String? {
        guard let isbn else { return nil }
        if isbn.count == 10 { return "978" + isbn.dropLast() }
        return String(isbn.dropLast())
    }

    static func matches(books: [Book], snapshots: [HardcoverLibrarySnapshot], remote: [HardcoverTransferBook],
                        saved: [String: Int], rejected: Set<String>) -> [HardcoverCandidate] {
        precondition(books.count == snapshots.count)
        var catalog: [Int: HardcoverTransferBook] = [:]
        var slugs: [String: Set<Int>] = [:]
        var identifiers: [String: Set<Int>] = [:]
        var titles: [String: Set<Int>] = [:]
        for item in remote where item.id > 0 {
            catalog[item.id] = item
            if let slug = item.slug?.lowercased(), !slug.isEmpty { slugs[slug, default: []].insert(item.id) }
            let codes = HardcoverIdentifiers(isbn: item.isbn, asin: item.asin)
            if let isbn = isbnKey(codes.isbn) { identifiers[isbn, default: []].insert(item.id) }
            if let asin = codes.asin { identifiers[asin, default: []].insert(item.id) }
            let title = normalized(item.title)
            if !title.isEmpty { titles[title, default: []].insert(item.id) }
        }
        return zip(books, snapshots).map { book, local in
            let key = book.stableId
            func result(_ reason: String, _ ids: Set<Int> = [], selected: Int? = nil) -> HardcoverCandidate {
                HardcoverCandidate(key: key, remoteId: selected, alternatives: ids.sorted(), reason: reason, confident: selected != nil)
            }
            if rejected.contains(key + ":*") { return result("Unlinked") }
            func allowed(_ id: Int) -> Bool { !rejected.contains("\(key):\(id)") }
            if let id = saved[key] {
                guard allowed(id) else { return result("Rejected match") }
                return catalog[id] == nil ? result("Linked book missing from Hardcover") : result("Saved link", [id], selected: id)
            }
            var strong = Set<Int>()
            if let id = local.hardcoverBookId, id > 0 { strong.insert(id) }
            if let slug = local.hardcoverSlug { strong.formUnion(slugs[slug.lowercased()] ?? []) }
            let direct = !strong.isEmpty
            let codes = HardcoverIdentifiers(isbn: book.isbn, asin: book.asin)
            for code in [isbnKey(codes.isbn), codes.asin].compactMap({ $0 }) {
                strong.formUnion(identifiers[code] ?? [])
            }
            let exact = !strong.isEmpty
            let hits = exact ? strong : titles[normalized(book.title)] ?? []
            let available = hits.filter { catalog[$0] != nil && allowed($0) }
            if strong.count > 1 { return result("Conflicting identifiers", available) }
            if available.isEmpty { return result(hits.isEmpty ? "No match" : "No available match") }
            let author = normalized(book.author)
            let series = normalized(book.series)
            let volume = book.seriesSequence.flatMap(Double.init) ?? book.seriesNumber.map(Double.init)
            let viable = available.filter { id in
                guard let other = catalog[id] else { return false }
                if !series.isEmpty && !normalized(other.series).isEmpty && normalized(other.series) != series { return false }
                if let volume, let number = other.seriesNumber, abs(volume - number) > 0.001 { return false }
                return exact || (!author.isEmpty && author == normalized(other.author))
            }
            guard viable.count == 1, let id = viable.first, let other = catalog[id] else {
                return result(viable.count > 1 ? "Multiple editions" : "Verify author or series", available)
            }
            if let seconds = other.seconds, seconds > 0, let duration = book.duration, duration > 0,
               abs(duration - Double(seconds)) > max(90, duration * 0.03) {
                return result("Different audio length", available)
            }
            let narrator = normalized(book.narrator)
            if !narrator.isEmpty && !normalized(other.narrator).isEmpty && narrator != normalized(other.narrator) {
                return result("Different narrator", available)
            }
            let reason = direct ? "Hardcover ID" : exact ? "Edition identifier" : "Title and author"
            return result(reason, available, selected: id)
        }
    }

    static func changes(local: HardcoverLibrarySnapshot, remote: HardcoverTransferBook, policy: String) -> [HardcoverChange] {
        var result: [HardcoverChange] = []
        func compare(_ field: String, _ a: Double?, _ b: Double?, inbound: Bool, outbound: Bool, warning: String? = nil) {
            guard a != b else { return }
            let canImport = inbound && b != nil
            let canExport = outbound && a != nil
            guard canImport || canExport || warning != nil else { return }
            var direction: String?
            if warning == nil && policy != "ask" {
                if a == nil { direction = "import" }
                else if b == nil { direction = "export" }
                else if policy == "hardcover" { direction = "import" }
                else if policy == "library" { direction = "export" }
                else if policy == "newest", field == "progress", let left = instant(local.updatedAt),
                        let right = instant(remote.updatedAt), left != right {
                    direction = left < right ? "import" : "export"
                }
            }
            if direction == "import" && !canImport || direction == "export" && !canExport { direction = nil }
            result.append(HardcoverChange(field: field, local: a, remote: b, canImport: canImport, canExport: canExport,
                                          suggested: direction, warning: warning))
        }

        let active = (local.progress ?? 0) > 0 && (local.progress ?? 0) < 1
        let finished = local.status == 3 || remote.status == 3
        let protected = local.protectedStatus || (finished && (active || local.status == 2 || remote.status == 2))
        let writeStatuses: Set<Int> = [2, 3, 4, 5]
        let statusWarning: String?
        if protected { statusWarning = "Keep the existing reading state and position." }
        else if finished { statusWarning = "Marking finished can record today as the finish date." }
        else if remote.status == 6 || local.status == 6 { statusWarning = "Ignored and won’t read have different meanings." }
        else if remote.status == 1 && local.status != nil { statusWarning = "This book is on Want to Read." }
        else { statusWarning = nil }

        if remote.status != 1 || local.status != nil {
            compare("status", local.status.map(Double.init), remote.status.map(Double.init),
                    inbound: local.canStatus && !protected && local.status != 3 && writeStatuses.contains(remote.status ?? 0),
                    outbound: !protected && remote.status != 3 && writeStatuses.contains(local.status ?? 0),
                    warning: statusWarning)
        }
        let rating = local.rating.flatMap { $0 > 0 && $0 <= 5 ? $0 : nil }
        let theirs = remote.rating.flatMap { $0 > 0 && $0 <= 5 ? $0 : nil }
        if (remote.rating == nil || theirs != nil) && (local.rating == nil || rating != nil) {
            compare("rating", rating, theirs, inbound: local.canRate, outbound: remote.userBookId != nil)
        }
        let here = local.progress.flatMap { $0 > 0 && $0 < 1 ? $0 : nil }
        let there = remote.progress.flatMap { $0 > 0 && $0 < 1 ? $0 : nil }
        if !protected && !finished && (local.progress ?? 0) < 1 && (remote.progress ?? 0) < 1 &&
            abs((here ?? 0) - (there ?? 0)) > 0.0001 {
            let canPush = remote.editionId != nil && ((remote.seconds ?? 0) > 0 || (remote.pages ?? 0) > 0)
            compare("progress", here, there, inbound: local.canProgress && (there ?? 0) > (here ?? 0),
                    outbound: canPush && (here ?? 0) > (there ?? 0) && remote.status == 2,
                    warning: [4, 5, 6].contains(remote.status ?? 0) || [4, 5, 6].contains(local.status ?? 0)
                        ? "Check the reading status before moving the position." : nil)
        }
        return result
    }

    private static func instant(_ text: String?) -> Date? {
        guard let text else { return nil }
        return (try? Date(text, strategy: .iso8601)) ?? (try? Date(text, strategy: Date.ISO8601FormatStyle(includingFractionalSeconds: true)))
    }
}
#endif
