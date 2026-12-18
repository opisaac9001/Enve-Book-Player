#if os(iOS)
import Foundation

struct HardcoverReconciliationChange: Identifiable {
    let localKey: String
    let field: HardcoverReconciliationField
    let change: HardcoverChange
    let importBlock: String?
    let exportBlock: String?
    let caution: String?
    var duplicateBlock: String?

    var id: String { Self.id(localKey, field) }

    static func id(_ localKey: String, _ field: HardcoverReconciliationField) -> String { "\(localKey)|\(field.rawValue)" }

    var warnings: [String] { [change.warning, caution].compactMap { $0 } }

    var directions: [HardcoverReconciliationDirection] {
        var result: [HardcoverReconciliationDirection] = []
        if change.canImport, change.remote != nil, importBlock == nil { result.append(.toEnve) }
        if change.canExport, change.local != nil, exportBlock == nil, duplicateBlock == nil { result.append(.toHardcover) }
        return result
    }

    var blockReason: String? {
        guard directions.isEmpty else { return nil }
        return duplicateBlock ?? importBlock ?? exportBlock ?? "Neither library accepts this change."
    }

    var notes: [String] {
        guard blockReason == nil else { return [] }
        return [importBlock, exportBlock, duplicateBlock].compactMap { $0 }
    }

    var suggested: HardcoverReconciliationDirection? {
        change.suggested.flatMap(HardcoverReconciliationDirection.init(rawValue:)).flatMap { directions.contains($0) ? $0 : nil }
    }

    func value(_ direction: HardcoverReconciliationDirection) -> Double? {
        direction == .toEnve ? change.remote : change.local
    }

    func current(_ direction: HardcoverReconciliationDirection) -> Double? {
        direction == .toEnve ? change.local : change.remote
    }

    var needsReview: Bool { blockReason == nil && (suggested == nil || !warnings.isEmpty) }

    // Automatic passes only fill an empty side with data the comparison suggests and nothing warns about.
    var isSafeMissing: Bool {
        guard let suggested, warnings.isEmpty, duplicateBlock == nil else { return false }
        return current(suggested) == nil && value(suggested) != nil
    }

    func matches(_ other: HardcoverChange) -> Bool {
        other.local == change.local && other.remote == change.remote
    }
}

struct HardcoverReconciliationRow: Identifiable {
    let book: Book
    let snapshot: HardcoverLibrarySnapshot
    let candidate: HardcoverCandidate
    let remote: HardcoverTransferBook?
    var changes: [HardcoverReconciliationChange]
    var siblings = 0

    var id: String { candidate.key }
}

enum HardcoverReconciliationPlanner {
    private static let finished = Double(HardcoverReadingStatus.finished.rawValue)

    static func value(_ field: HardcoverReconciliationField, in snapshot: HardcoverLibrarySnapshot) -> Double? {
        switch field {
        case .status: snapshot.status.map(Double.init)
        case .rating: snapshot.rating
        case .progress: snapshot.progress
        }
    }

    static func value(_ field: HardcoverReconciliationField, in remote: HardcoverTransferBook) -> Double? {
        switch field {
        case .status: remote.status.map(Double.init)
        case .rating: remote.rating
        case .progress: remote.progress
        }
    }

    static func row(book: Book, snapshot: HardcoverLibrarySnapshot, candidate: HardcoverCandidate,
                    remote: [Int: HardcoverTransferBook], settings: HardcoverReconciliationSettings) -> HardcoverReconciliationRow {
        let match = candidate.remoteId.flatMap { remote[$0] }
        return HardcoverReconciliationRow(book: book, snapshot: snapshot, candidate: candidate, remote: match,
            changes: match.map { changes(localKey: candidate.key, snapshot: snapshot, remote: $0, settings: settings) } ?? [])
    }

    static func changes(localKey: String, snapshot: HardcoverLibrarySnapshot, remote: HardcoverTransferBook,
                        settings: HardcoverReconciliationSettings) -> [HardcoverReconciliationChange] {
        var byPolicy: [HardcoverReconciliationPolicy: [HardcoverChange]] = [:]
        return HardcoverReconciliationField.allCases.compactMap { field in
            guard settings.isEnabled(field) else { return nil }
            let policy = settings.policy(field)
            let all = byPolicy[policy] ?? HardcoverComparison.changes(local: snapshot, remote: remote, policy: policy.rawValue)
            byPolicy[policy] = all
            guard let change = all.first(where: { $0.field == field.rawValue }), change.local != change.remote else { return nil }
            return make(localKey: localKey, field: field, change: change, snapshot: snapshot, remote: remote)
        }
    }

    static func make(localKey: String, field: HardcoverReconciliationField, change: HardcoverChange,
                     snapshot: HardcoverLibrarySnapshot, remote: HardcoverTransferBook) -> HardcoverReconciliationChange {
        let local = change.local, hardcover = change.remote
        let localFinished = snapshot.status == HardcoverReadingStatus.finished.rawValue || (snapshot.progress ?? 0) >= 1
        let remoteFinished = remote.status == HardcoverReadingStatus.finished.rawValue || (remote.progress ?? 0) >= 1
        var importBlock: String?
        var exportBlock: String?
        var caution: String?
        switch field {
        case .status:
            if remote.status == HardcoverReadingStatus.finished.rawValue, local != finished {
                exportBlock = "Hardcover keeps this completed read. Enve never resets it."
            }
            if snapshot.protectedStatus { importBlock = "Enve protects this book's reading state." }
            else if snapshot.status == HardcoverReadingStatus.finished.rawValue, hardcover != finished {
                importBlock = "Enve keeps finished books finished."
            }
            if importBlock == nil, let status = remote.status, snapshot.writableStatuses?.contains(status) == false {
                importBlock = "This library can't apply that reading status."
            }
            if local == finished || hardcover == finished {
                caution = "Marking finished records today as the finish date unless one already exists."
            }
        case .progress:
            if let local, let hardcover {
                if remoteFinished, local < hardcover { exportBlock = "Lower progress would reset a completed Hardcover read." }
                if localFinished || snapshot.protectedStatus, hardcover < local {
                    importBlock = "Lower progress would reset a finished Enve book."
                }
                if remote.reads.count > 1 { caution = "Hardcover tracks rereads for this book; progress applies to the newest read." }
            }
        case .rating:
            if let hardcover, hardcover.rounded() != hardcover || !(1...5).contains(hardcover) {
                importBlock = "This library only accepts whole-star ratings."
            }
        }
        return HardcoverReconciliationChange(localKey: localKey, field: field, change: change,
            importBlock: importBlock, exportBlock: exportBlock, caution: caution)
    }

    // Formats sharing one Hardcover work must agree before Enve writes for them, and only one of them sends it.
    static func resolveDuplicates(_ rows: inout [HardcoverReconciliationRow]) {
        var groups: [Int: [Int]] = [:]
        for index in rows.indices {
            rows[index].siblings = 0
            for change in rows[index].changes.indices { rows[index].changes[change].duplicateBlock = nil }
            if let id = rows[index].candidate.remoteId { groups[id, default: []].append(index) }
        }
        for members in groups.values where members.count > 1 {
            for index in members { rows[index].siblings = members.count - 1 }
            for field in HardcoverReconciliationField.allCases {
                let exporting = members.compactMap { index in
                    rows[index].changes.firstIndex { $0.field == field && $0.directions.contains(.toHardcover) }.map { (index, $0) }
                }
                guard exporting.count > 1 else { continue }
                let conflicting = Set(exporting.map { rows[$0.0].changes[$0.1].change.local }).count > 1
                for (offset, position) in exporting.enumerated() where conflicting || offset > 0 {
                    rows[position.0].changes[position.1].duplicateBlock = conflicting
                        ? "Formats of this book disagree. Align them in Enve before sending."
                        : "Another format sends the same value."
                }
            }
        }
    }

    static func remoteOnly(remote: [HardcoverTransferBook], candidates: [HardcoverCandidate]) -> Int {
        let matched = Set(candidates.compactMap(\.remoteId))
        return remote.reduce(0) { $0 + (matched.contains($1.id) ? 0 : 1) }
    }
}
#endif
