#if os(iOS)
import Foundation
import Observation

@MainActor
@Observable
final class StorytellerLivePosition {
    private var offers: [StorytellerPositionKey: StorytellerSyncedPosition] = [:]
    private var observers: [StorytellerPositionKey: [UUID]] = [:]
    private var handled: [StorytellerPositionKey: Int] = [:]

    func observe(_ key: StorytellerPositionKey, id: UUID) {
        observers[key, default: []].append(id)
    }

    func stopObserving(_ key: StorytellerPositionKey, id: UUID) {
        observers[key]?.removeAll { $0 == id }
        if observers[key]?.isEmpty == true {
            observers[key] = nil
            offers[key] = nil
        }
    }

    func isWatching(_ key: StorytellerPositionKey) -> Bool {
        observers[key] != nil
    }

    func hasOffer(_ key: StorytellerPositionKey) -> Bool {
        offers[key] != nil
    }

    func offer(for key: StorytellerPositionKey, id: UUID) -> StorytellerSyncedPosition? {
        guard observers[key]?.last == id else { return nil }
        return offers[key]
    }

    func receive(_ position: StorytellerSyncedPosition, local: Book) {
        let key = position.key
        guard isWatching(key), StorytellerPositionKey(book: local) == key,
            position.timestampMilliseconds > (handled[key] ?? 0),
            position.timestampMilliseconds > Int(local.lastUpdate.timeIntervalSince1970 * 1_000),
            position.locatorJSON != local.epubLocator,
            !hasOffer(key)
        else { return }
        offers[key] = position
    }

    func resolve(_ position: StorytellerSyncedPosition, id: UUID) -> Bool {
        guard offer(for: position.key, id: id) == position else { return false }
        handled[position.key] = position.timestampMilliseconds
        offers[position.key] = nil
        return true
    }
}
#endif
