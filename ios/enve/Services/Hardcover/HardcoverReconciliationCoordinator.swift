#if os(iOS)
import Foundation
import UserNotifications

struct HardcoverReconciliationScan {
    let account: String
    let date: Date
    let books: [Book]
    var remote: [HardcoverTransferBook]
    var candidates: [HardcoverCandidate]
    var rows: [HardcoverReconciliationRow]

    var availableIDs: Set<Int> = []

    mutating func indexAvailability(rejected: Set<String>) {
        availableIDs = Set(candidates.compactMap(\.remoteId))
        for row in rows where row.snapshot.hardcoverBookId != nil && row.candidate.remoteId == nil {
            if let id = row.snapshot.hardcoverBookId, !rejected.contains("\(row.id):*"), !rejected.contains("\(row.id):\(id)") {
                availableIDs.insert(id)
            }
        }
    }

    var remoteOnly: Int { HardcoverReconciliationPlanner.remoteOnly(remote: remote, candidates: candidates) }
}

@MainActor
@Observable
final class HardcoverReconciliationCoordinator {
    static let shared = HardcoverReconciliationCoordinator()

    enum Phase: Equatable {
        case idle
        case scanning
        case applying(done: Int, total: Int)
    }

    enum Access: Equatable { case ready, disconnected, profile }

    private static let automaticInterval: TimeInterval = 15 * 60

    private(set) var phase = Phase.idle
    private(set) var scan: HardcoverReconciliationScan?
    private(set) var state = HardcoverReconciliationState()
    private(set) var error: String?
    private(set) var decisions: [String: HardcoverReconciliationDirection] = [:]
    private var store: HardcoverReconciliationStore?
    private var scope: Scope?

    private struct Scope: Equatable {
        let account: String
        let profileID: String
    }

    private init() {}

    var access: Access {
        guard SettingsManager.shared.hardcoverApiKey != nil else { return .disconnected }
        return HardcoverSyncService.hasProfileAccess ? .ready : .profile
    }

    private func currentScope() -> Scope? {
        guard HardcoverSyncService.hasProfileAccess, let token = SettingsManager.shared.hardcoverApiKey else { return nil }
        return Scope(account: HardcoverRequestPacer.accountKey(token),
                     profileID: ProfileSwitchCoordinator.shared.activeSession.profile.id)
    }

    private func isCurrent(_ scope: Scope) -> Bool { !Task.isCancelled && currentScope() == scope }

    @discardableResult
    func activate() -> Bool {
        let next = currentScope()
        guard next != scope else { return next != nil }
        scope = next
        scan = nil
        decisions = [:]
        error = nil
        guard let next else {
            store = nil
            state = HardcoverReconciliationState()
            return false
        }
        let url = ProfileSwitchCoordinator.shared.activeSession.storage.applicationSupportDirectory
            .appendingPathComponent("Enve/Hardcover/Reconciliation/\(next.account).json")
        let opened = HardcoverReconciliationStore(url: url)
        store = opened
        state = opened.state
        error = opened.loadError
        return true
    }

    func updateSettings(_ change: (inout HardcoverReconciliationSettings) -> Void) {
        persist { change(&$0.settings) }
        guard var scan, phase == .idle else { return }
        rebuild(&scan, keys: nil)
        self.scan = scan
    }

    func scanLibraries() async {
        guard phase == .idle, activate(), let scope else { return }
        phase = .scanning
        error = nil
        defer { if phase == .scanning { phase = .idle } }
        do {
            let remote = try await HardcoverService.shared.transferBooks()
            guard isCurrent(scope) else { return }
            let bridge = HardcoverLibraryBridge.shared
            let books = await bridge.books(includeCatalogLinks: true)
            guard isCurrent(scope) else { return }
            var snapshots: [HardcoverLibrarySnapshot] = []
            snapshots.reserveCapacity(books.count)
            for (index, book) in books.enumerated() {
                snapshots.append(bridge.snapshot(book))
                if index % 200 == 199 {
                    await Task.yield()
                    guard isCurrent(scope) else { return }
                }
            }
            let candidates = HardcoverComparison.matches(books: books, snapshots: snapshots, remote: remote,
                                                         saved: savedLinks(), rejected: state.rejected)
            let lookup = Dictionary(remote.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
            var rows: [HardcoverReconciliationRow] = []
            rows.reserveCapacity(books.count)
            for index in books.indices where index < candidates.count {
                rows.append(HardcoverReconciliationPlanner.row(book: books[index], snapshot: snapshots[index],
                    candidate: candidates[index], remote: lookup, settings: state.settings))
                if index % 200 == 199 {
                    await Task.yield()
                    guard isCurrent(scope) else { return }
                }
            }
            HardcoverReconciliationPlanner.resolveDuplicates(&rows)
            guard isCurrent(scope) else { return }
            scan = HardcoverReconciliationScan(account: scope.account, date: Date(), books: books, remote: remote,
                                               candidates: candidates, rows: rows)
            scan?.indexAvailability(rejected: state.rejected)
            resetDecisions()
            try await updateAvailability(remote, candidates: candidates, scope: scope)
        } catch is CancellationError {
        } catch {
            guard isCurrent(scope) else { return }
            self.error = error.localizedDescription
        }
    }

    private func updateAvailability(_ remote: [HardcoverTransferBook], candidates: [HardcoverCandidate], scope: Scope) async throws {
        guard let archive = HardcoverInsightsStore.current(), archive.preferences.importsAnything || archive.preferences.notifyNewlyAvailable else { return }
        let ids = Set(candidates.compactMap(\.remoteId))
        let fresh = try archive.ingest(remote: remote, available: ids)
        guard archive.preferences.notifyNewlyAvailable else { return }
        let available = remote.filter { fresh.contains($0.id) && ($0.status == 1 || !$0.lists.isEmpty) }
        guard !available.isEmpty else { return }
        let center = UNUserNotificationCenter.current()
        guard await center.notificationSettings().authorizationStatus == .authorized, isCurrent(scope) else { return }
        let content = UNMutableNotificationContent()
        content.title = available.count == 1 ? "Now in your library" : "\(available.count) wanted books are now in your library"
        content.body = available.prefix(3).map(\.title).formatted(.list(type: .and))
        content.threadIdentifier = "hardcover-available"
        try await center.add(UNNotificationRequest(identifier: "hardcover-available-\(UUID().uuidString)", content: content, trigger: nil))
    }

    // Opt-in only: called when the Hub appears, refreshes or returns to the foreground.
    func automaticPass() async {
        guard activate(), state.settings.automaticScan, phase == .idle, let scope else { return }
        if let last = state.lastAutomaticRun, Date().timeIntervalSince(last) < Self.automaticInterval { return }
        persist { $0.lastAutomaticRun = Date() }
        await scanLibraries()
        guard isCurrent(scope), state.settings.automatic, error == nil, let scan else { return }
        let links = savedLinks()
        let safe = scan.rows.filter { $0.candidate.confident && links[$0.id] == $0.candidate.remoteId }.flatMap { row in
            row.changes.compactMap { change in change.isSafeMissing ? change.suggested.map { (change.id, $0) } : nil }
        }
        await apply(safe, automatic: true)
    }

    func direction(for change: HardcoverReconciliationChange) -> HardcoverReconciliationDirection? {
        decisions[change.id].flatMap { change.directions.contains($0) ? $0 : nil }
    }

    func decide(_ direction: HardcoverReconciliationDirection?, for change: HardcoverReconciliationChange) {
        decisions[change.id] = direction
    }

    private func resetDecisions() {
        var next: [String: HardcoverReconciliationDirection] = [:]
        for row in scan?.rows ?? [] {
            for change in row.changes where change.warnings.isEmpty {
                if let suggested = change.suggested { next[change.id] = suggested }
            }
        }
        decisions = next
    }

    var decidedChanges: [(id: String, direction: HardcoverReconciliationDirection)] {
        (scan?.rows ?? []).flatMap { row in
            row.changes.compactMap { change in direction(for: change).map { (change.id, $0) } }
        }
    }

    func apply(_ targets: [(id: String, direction: HardcoverReconciliationDirection)], automatic: Bool = false) async {
        guard phase == .idle, !targets.isEmpty, let scope, isCurrent(scope), scan?.account == scope.account else { return }
        phase = .applying(done: 0, total: targets.count)
        defer { phase = .idle }
        let indexed = Dictionary((scan?.rows ?? []).flatMap { row in row.changes.map { ($0.id, row) } },
                                 uniquingKeysWith: { first, _ in first })
        for (index, target) in targets.enumerated() {
            guard isCurrent(scope), !automatic || state.settings.automatic else { break }
            guard let row = indexed[target.id] else { continue }
            guard let change = row.changes.first(where: { $0.id == target.id }), change.directions.contains(target.direction),
                  let remoteId = row.candidate.remoteId else { continue }
            let book = row.book
            do {
                let written = try await write(field: change.field, direction: target.direction, book: book,
                                              remoteId: remoteId, expected: change, scope: scope)
                guard isCurrent(scope) else { break }
                record(HardcoverReconciliationEntry(localKey: row.id, remoteId: remoteId, title: row.book.title,
                    field: change.field, direction: target.direction, before: written.before, after: written.after,
                    outcome: .applied, automatic: automatic))
                drop(target.id)
            } catch is CancellationError {
                break
            } catch {
                guard isCurrent(scope) else { break }
                record(HardcoverReconciliationEntry(localKey: row.id, remoteId: remoteId, title: row.book.title,
                    field: change.field, direction: target.direction, before: change.current(target.direction),
                    after: change.value(target.direction), outcome: .failed,
                    message: error.localizedDescription, automatic: automatic))
            }
            phase = .applying(done: index + 1, total: targets.count)
        }
    }

    private func write(field: HardcoverReconciliationField, direction: HardcoverReconciliationDirection, book: Book,
                       remoteId: Int, expected: HardcoverReconciliationChange, scope: Scope) async throws -> (before: Double?, after: Double) {
        guard permitsAutomaticMatch(book.stableId, remoteId: remoteId),
              savedRemoteId(for: book.stableId).map({ $0 == remoteId }) ?? true,
              let remote = try await HardcoverService.shared.transferBook(id: remoteId) else { throw HardcoverReconciliationError.stale }
        guard isCurrent(scope) else { throw HardcoverReconciliationError.accountChanged }
        let bridge = HardcoverLibraryBridge.shared
        guard let current = await bridge.currentBook(book), isCurrent(scope) else { throw HardcoverReconciliationError.stale }
        let snapshot = bridge.snapshot(current)
        let fresh = HardcoverComparison.changes(local: snapshot, remote: remote, policy: state.settings.policy(field).rawValue)
            .first { $0.field == field.rawValue }
        guard let fresh, expected.matches(fresh) else { throw HardcoverReconciliationError.stale }
        let planned = HardcoverReconciliationPlanner.make(localKey: expected.localKey, field: field, change: fresh,
                                                         snapshot: snapshot, remote: remote)
        guard planned.directions.contains(direction), let value = planned.value(direction) else {
            throw HardcoverReconciliationError.blocked(planned.blockReason ?? planned.notes.first ?? "This change is no longer allowed.")
        }
        let before = planned.current(direction)
        try await send(field: field, direction: direction, value: value, book: current, snapshot: snapshot, remote: remote, scope: scope)
        return (before, value)
    }

    private func send(field: HardcoverReconciliationField, direction: HardcoverReconciliationDirection, value: Double,
                      book: Book, snapshot: HardcoverLibrarySnapshot, remote: HardcoverTransferBook, scope: Scope) async throws {
        guard isCurrent(scope), permitsAutomaticMatch(book.stableId, remoteId: remote.id),
              savedRemoteId(for: book.stableId).map({ $0 == remote.id }) ?? true
        else { throw HardcoverReconciliationError.stale }
        switch direction {
        case .toEnve:
            try await HardcoverLibraryBridge.shared.apply(book: book, expected: snapshot, field: field.rawValue, value: value)
        case .toHardcover:
            let service = HardcoverService.shared
            switch field {
            case .status:
                try await service.transferStatus(id: remote.id, status: Int(value))
            case .rating:
                guard let userBookId = remote.userBookId else { throw HardcoverReconciliationError.missingUserBook }
                try await service.transferRating(userBookId: userBookId, rating: value)
            case .progress:
                guard let editionId = remote.editionId else { throw HardcoverReconciliationError.missingEdition }
                try await service.transferProgress(id: remote.id, editionId: editionId, progress: value)
            }
        }
    }

    func undo(_ entry: HardcoverReconciliationEntry) async {
        guard entry.canUndo, let before = entry.before, let after = entry.after, phase == .idle,
              let scope, isCurrent(scope) else { return }
        phase = .applying(done: 0, total: 1)
        defer { phase = .idle }
        do {
            let bridge = HardcoverLibraryBridge.shared
            guard let book = await bridge.books().first(where: { $0.stableId == entry.localKey }),
                  let remote = try await HardcoverService.shared.transferBook(id: entry.remoteId) else {
                throw HardcoverReconciliationError.stale
            }
            guard isCurrent(scope) else { throw HardcoverReconciliationError.accountChanged }
            let snapshot = bridge.snapshot(book)
            let current = entry.direction == .toEnve
                ? HardcoverReconciliationPlanner.value(entry.field, in: snapshot)
                : HardcoverReconciliationPlanner.value(entry.field, in: remote)
            guard current == after else { throw HardcoverReconciliationError.stale }
            try await send(field: entry.field, direction: entry.direction, value: before, book: book,
                           snapshot: snapshot, remote: remote, scope: scope)
            guard isCurrent(scope) else { return }
            persist { $0.mark(entry.id, .undone) }
            error = nil
            if let fresh = try? await HardcoverService.shared.transferBook(id: entry.remoteId) {
                refresh(entry.localKey, remote: fresh, scope: scope)
            }
        } catch is CancellationError {
        } catch {
            guard isCurrent(scope) else { return }
            self.error = "Undo stopped: \(error.localizedDescription)"
        }
    }

    // Retrying never replays the old plan; it compares fresh values and only writes if the same direction is still safe.
    func retry(_ entry: HardcoverReconciliationEntry) async {
        guard entry.outcome == .failed, phase == .idle, let scope, isCurrent(scope) else { return }
        phase = .applying(done: 0, total: 1)
        defer { phase = .idle }
        do {
            let bridge = HardcoverLibraryBridge.shared
            guard let book = await bridge.books().first(where: { $0.stableId == entry.localKey }),
                  let remote = try await HardcoverService.shared.transferBook(id: entry.remoteId) else {
                throw HardcoverReconciliationError.stale
            }
            guard isCurrent(scope) else { return }
            let snapshot = bridge.snapshot(book)
            let changes = HardcoverReconciliationPlanner.changes(localKey: entry.localKey, snapshot: snapshot,
                                                                 remote: remote, settings: state.settings)
            persist { $0.mark(entry.id, .retried) }
            guard let change = changes.first(where: { $0.field == entry.field }) else { return }
            guard change.directions.contains(entry.direction), change.warnings.isEmpty, change.suggested == entry.direction else {
                error = "\(entry.title) needs review: \(change.blockReason ?? change.warnings.first ?? "the fresh values differ.")"
                return
            }
            let written = try await write(field: entry.field, direction: entry.direction, book: book,
                                          remoteId: entry.remoteId, expected: change, scope: scope)
            guard isCurrent(scope) else { return }
            record(HardcoverReconciliationEntry(localKey: entry.localKey, remoteId: entry.remoteId, title: entry.title,
                field: entry.field, direction: entry.direction, before: written.before, after: written.after,
                outcome: .applied, automatic: false))
            drop(change.id)
        } catch is CancellationError {
        } catch {
            guard isCurrent(scope) else { return }
            record(HardcoverReconciliationEntry(localKey: entry.localKey, remoteId: entry.remoteId, title: entry.title,
                field: entry.field, direction: entry.direction, before: entry.before, after: entry.after,
                outcome: .failed, message: error.localizedDescription, automatic: false))
        }
    }

    func clearHistory() { persist { $0.history.removeAll() } }

    func permitsAutomaticMatch(_ key: String, remoteId: Int) -> Bool {
        guard activate() else { return false }
        return !state.rejected.contains(HardcoverReconciliationState.rejectionKey(key, remoteId: remoteId)) &&
            !state.rejected.contains(HardcoverReconciliationState.rejectionKey(key, remoteId: nil))
    }

    func isAvailable(_ id: Int) -> Bool {
        guard let scope, isCurrent(scope) else { return false }
        return scan?.availableIDs.contains(id) == true || SettingsManager.shared.getHardcoverMatch(forHardcoverBookId: id) != nil
    }

    func savedLinks() -> [String: Int] {
        Dictionary(SettingsManager.shared.getAllHardcoverMatches().map { ($0.localBookId, $0.hardcoverBookId) },
                   uniquingKeysWith: { _, last in last })
    }

    func savedRemoteId(for key: String) -> Int? { SettingsManager.shared.getHardcoverMatch(forLocalBookId: key)?.hardcoverBookId }

    func remoteBook(_ id: Int) -> HardcoverTransferBook? { scan?.remote.first { $0.id == id } }

    func link(_ key: String, to remoteId: Int) {
        guard phase == .idle, let scope, isCurrent(scope), let row = scan?.rows.first(where: { $0.id == key }) else { return }
        SettingsManager.shared.addHardcoverMatch(HardcoverBookMatch(localBookId: key, hardcoverBookId: remoteId,
            matchType: .manual, localBookTitle: row.book.title, hardcoverBookTitle: remoteBook(remoteId)?.title))
        persist {
            $0.rejected.remove(HardcoverReconciliationState.rejectionKey(key, remoteId: remoteId))
            $0.rejected.remove(HardcoverReconciliationState.rejectionKey(key, remoteId: nil))
        }
        rematch([key])
    }

    func approveConfident() {
        guard phase == .idle, let scope, isCurrent(scope), let scan else { return }
        let saved = savedLinks()
        let pending = scan.rows.filter { row in
            row.candidate.confident && row.candidate.remoteId != nil && saved[row.id] != row.candidate.remoteId
        }
        for row in pending {
            guard let remoteId = row.candidate.remoteId else { continue }
            SettingsManager.shared.addHardcoverMatch(HardcoverBookMatch(localBookId: row.id, hardcoverBookId: remoteId,
                matchType: .manual, localBookTitle: row.book.title, hardcoverBookTitle: row.remote?.title))
        }
        rematch(Set(pending.map(\.id)))
    }

    var confidentPending: Int {
        guard let scan else { return 0 }
        let saved = savedLinks()
        return scan.rows.reduce(0) { count, row in
            count + (row.candidate.confident && row.candidate.remoteId != nil && saved[row.id] != row.candidate.remoteId ? 1 : 0)
        }
    }

    func reject(_ key: String, remoteId: Int?) {
        guard phase == .idle, let scope, isCurrent(scope) else { return }
        let saved = savedRemoteId(for: key)
        if remoteId == nil || saved == remoteId { SettingsManager.shared.removeHardcoverMatch(forLocalBookId: key) }
        persist { $0.rejected.insert(HardcoverReconciliationState.rejectionKey(key, remoteId: remoteId)) }
        rematch([key])
    }

    func restore(_ rejection: String) {
        guard phase == .idle, let scope, isCurrent(scope) else { return }
        persist { $0.rejected.remove(rejection) }
        if let colon = rejection.lastIndex(of: ":") { rematch([String(rejection[..<colon])]) }
    }

    private func refresh(_ key: String, remote: HardcoverTransferBook, scope: Scope) {
        guard isCurrent(scope), var scan, let index = scan.remote.firstIndex(where: { $0.id == remote.id }) else { return }
        scan.remote[index] = remote
        rebuild(&scan, keys: [key])
        self.scan = scan
    }

    private func rematch(_ keys: Set<String>) {
        guard var scan else { return }
        rebuild(&scan, keys: keys)
        self.scan = scan
    }

    private func rebuild(_ scan: inout HardcoverReconciliationScan, keys: Set<String>?) {
        let bridge = HardcoverLibraryBridge.shared
        let lookup = Dictionary(scan.remote.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        let rematched = keys == nil ? [] : HardcoverComparison.matches(books: scan.books, snapshots: scan.rows.map(\.snapshot),
            remote: scan.remote, saved: savedLinks(), rejected: state.rejected)
        for index in scan.rows.indices where keys?.contains(scan.rows[index].id) ?? true {
            let row = scan.rows[index]
            let snapshot = keys == nil ? row.snapshot : bridge.snapshot(row.book)
            let candidate = keys == nil ? row.candidate : rematched[index]
            scan.rows[index] = HardcoverReconciliationPlanner.row(book: row.book, snapshot: snapshot, candidate: candidate,
                                                                  remote: lookup, settings: state.settings)
            if index < scan.candidates.count { scan.candidates[index] = candidate }
        }
        scan.indexAvailability(rejected: state.rejected)
        HardcoverReconciliationPlanner.resolveDuplicates(&scan.rows)
        let valid = Set(scan.rows.flatMap { $0.changes.map(\.id) })
        decisions = decisions.filter { valid.contains($0.key) }
    }

    private func drop(_ changeId: String) {
        guard var scan, let index = scan.rows.firstIndex(where: { $0.changes.contains { $0.id == changeId } }) else { return }
        scan.rows[index].changes.removeAll { $0.id == changeId }
        decisions[changeId] = nil
        scan.indexAvailability(rejected: state.rejected)
        HardcoverReconciliationPlanner.resolveDuplicates(&scan.rows)
        self.scan = scan
    }

    private func record(_ entry: HardcoverReconciliationEntry) { persist { $0.record(entry) } }

    private func persist(_ change: (inout HardcoverReconciliationState) -> Void) {
        guard let store else { return }
        do {
            try store.update(change)
            state = store.state
        } catch {
            self.error = error.localizedDescription
        }
    }
}
#endif
