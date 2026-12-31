import Foundation

final class ReaderDeliveryKeyStore {
    private struct Entry: Codable {
        let key: UUID
        let createdAt: Date
    }

    private let defaults: UserDefaults
    private let storageKey = "readerDeliveryUnansweredKeys"
    private let limit: Int

    init(defaults: UserDefaults, limit: Int = 200) {
        self.defaults = defaults
        self.limit = limit
    }

    func key(for slot: String, now: Date = Date()) -> UUID {
        var stored = entries
        if let existing = stored[slot] { return existing.key }
        let key = UUID()
        stored[slot] = Entry(key: key, createdAt: now)
        if stored.count > limit {
            let oldest = stored.sorted { $0.value.createdAt < $1.value.createdAt }.prefix(stored.count - limit)
            for (slot, _) in oldest { stored.removeValue(forKey: slot) }
        }
        save(stored)
        return key
    }

    func resolve(_ slots: [String]) {
        var stored = entries
        for slot in slots { stored.removeValue(forKey: slot) }
        save(stored)
    }

    private var entries: [String: Entry] {
        guard let data = defaults.data(forKey: storageKey) else { return [:] }
        return (try? JSONDecoder().decode([String: Entry].self, from: data)) ?? [:]
    }

    private func save(_ entries: [String: Entry]) {
        guard let data = try? JSONEncoder().encode(entries) else { return }
        defaults.set(data, forKey: storageKey)
    }
}
