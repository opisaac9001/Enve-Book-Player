#if os(iOS)
import CryptoKit
import Foundation

@MainActor
enum WidgetBookRouter {
    static let indexKey = "widget.recentBookIDs"

    static func key(for book: Book) -> String {
        key(type: book.mediaType.rawValue, uniqueID: book.uniqueId)
    }

    nonisolated private static let hex = (0...255).map { String(format: "%02x", $0) }

    nonisolated static func key(type: String, uniqueID: String) -> String {
        let value = type + ":" + uniqueID
        return SHA256.hash(data: Data(value.utf8)).map { hex[Int($0)] }.joined()
    }

    static func permitted(_ session: ProfileSession) -> Bool {
        let profiles = ProfileSwitchCoordinator.shared
        return !profiles.isLocked && !profiles.isSwitching && profiles.activeSession === session &&
            session.isOwner && !session.isRetired
    }

    static func resolve(_ id: String, session: ProfileSession) async -> Book? {
        guard permitted(session) else { return nil }
        let stableID = session.defaults.dictionary(forKey: indexKey)?[id] as? String
        let book = await storedBook(id, stableID: stableID, session: session)
        return permitted(session) ? book : nil
    }

    static func storedBook(_ id: String, stableID: String?, session: ProfileSession) async -> Book? {
        guard let store = session.bookStore as? SwiftDataBookStore else { return nil }
        let title = WidgetCatalog.shared?.book(id: id)?.title
        guard stableID != nil || title != nil else { return nil }
        let worker = await store.makeBackgroundWorker()
        guard let book = try? await worker.widgetBook(id: id, stableID: stableID, title: title),
              book.mediaType == .audiobook || (book.mediaType == .ebook && session.preferences.readingEnabled)
        else { return nil }
        return book
    }

    static func perform(_ id: String, command: String) async throws {
        let session = ProfileSwitchCoordinator.shared.activeSession
        guard let book = await resolve(id, session: session), book.mediaType == .audiobook else { return }
        // An audio intent can launch without creating a SwiftUI scene.
        if !session.allowsSystemAccess {
            session.start()
            session.activateSystemAccess()
        }
        let snapshot = session.playback.composition.controller.snapshot
        if snapshot.currentBook?.uniqueId == book.uniqueId && snapshot.isLoaded && !snapshot.isLoading {
            switch command {
            case "toggle": session.playback.player.togglePlay()
            case "backward": session.playback.player.skipBackward()
            case "forward": session.playback.player.skipForward()
            default: return
            }
        } else if command == "toggle", !snapshot.isLoading {
            try await SiriAudiobookService.startPlayback(book, session: session)
        }
        session.widgetBridge.refreshShelf()
    }
}
#endif
