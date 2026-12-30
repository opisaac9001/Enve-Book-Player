import CryptoKit
import Foundation

/// Page and zoom for companion PDFs, kept apart from the audiobook's playback and the primary ebook's locator.
final class CompanionPDFPositionStore {
    static let shared = CompanionPDFPositionStore()

    struct Position: Codable, Equatable {
        var pageIndex: Int
        var scale: Double
        var updatedAt: Date
    }

    private let defaults: UserDefaults
    private let storageKey: String
    private let limit: Int

    init(defaults: UserDefaults = .standard, storageKey: String = "companionPDFPositions", limit: Int = 200) {
        self.defaults = defaults
        self.storageKey = storageKey
        self.limit = limit
    }

    func position(connection: ServerConnection, document: EnveLibraryProvider.CompanionDocument) -> Position? {
        positions[Self.key(connection: connection, document: document)]
    }

    func save(_ position: Position, connection: ServerConnection, document: EnveLibraryProvider.CompanionDocument) {
        guard position.pageIndex >= 0, position.scale.isFinite, position.scale > 0 else { return }
        var stored = positions
        stored[Self.key(connection: connection, document: document)] = position
        if stored.count > limit {
            let oldest = stored.sorted { $0.value.updatedAt < $1.value.updatedAt }.prefix(stored.count - limit)
            for (key, _) in oldest { stored.removeValue(forKey: key) }
        }
        guard let data = try? JSONEncoder().encode(stored) else { return }
        defaults.set(data, forKey: storageKey)
    }

    private var positions: [String: Position] {
        guard let data = defaults.data(forKey: storageKey) else { return [:] }
        return (try? JSONDecoder().decode([String: Position].self, from: data)) ?? [:]
    }

    private static func key(connection: ServerConnection, document: EnveLibraryProvider.CompanionDocument) -> String {
        let material = [
            connection.id.uuidString, ServerMirrorFingerprint.accountKey(for: connection),
            String(document.bookId), String(document.fileId), document.version,
        ].joined(separator: "\u{0}")
        return SHA256.hash(data: Data(material.utf8)).map { String(format: "%02x", $0) }.joined()
    }
}
