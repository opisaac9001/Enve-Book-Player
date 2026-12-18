#if !os(tvOS)
import Foundation

@MainActor
struct ReaderNotebookSpoilers {
    private static let key = "reader.notebook.revealedAhead"

    let defaults: UserDefaults
    let bookStableID: String

    var revealed: Set<String> {
        Set(stored[bookStableID] ?? [])
    }

    func reveal(_ entryIDs: [String]) {
        update(revealed.union(entryIDs))
    }

    func conceal(_ entryID: String) {
        update(revealed.subtracting([entryID]))
    }

    func concealAll() {
        update([])
    }

    // Reveals for entries the reader has since passed are dropped so the list cannot grow without bound.
    func prune(keeping aheadIDs: Set<String>) {
        let current = revealed
        let kept = current.intersection(aheadIDs)
        if kept != current { update(kept) }
    }

    private var stored: [String: [String]] {
        defaults.dictionary(forKey: Self.key) as? [String: [String]] ?? [:]
    }

    private func update(_ ids: Set<String>) {
        var all = stored
        all[bookStableID] = ids.isEmpty ? nil : ids.sorted()
        if all.isEmpty {
            defaults.removeObject(forKey: Self.key)
        } else {
            defaults.set(all, forKey: Self.key)
        }
    }
}
#endif
