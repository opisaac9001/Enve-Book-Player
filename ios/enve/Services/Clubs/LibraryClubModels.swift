#if os(iOS)
import Foundation

struct LibraryClubSource: Identifiable, Hashable {
    let id: UUID
    let name: String
    let username: String?
    private let account: String
    private let endpoint: String

    init?(_ connection: ServerConnection, profileID: String) {
        guard connection.type == .enveLibrary, connection.isConnected, !connection.isArchived else { return nil }
        id = connection.id
        name = connection.name
        username = connection.username
        account = ServerMirrorFingerprint.accountKey(for: connection, profileId: profileID)
        endpoint = ServerMirrorFingerprint.cursor(connection.url)
    }

    static func available(in session: ProfileSession) -> [Self] {
        guard session.profile.role == .adult, !session.isRetired else { return [] }
        let sources = session.providerConnections
        let blocked = Set(sources.connectionsNeedingReauth.map(\.id))
        return sources.connections.compactMap {
            blocked.contains($0.id) ? nil : Self($0, profileID: session.profile.id)
        }
    }

    var label: String {
        guard let username, !username.isEmpty else { return name }
        return "\(name) · \(username)"
    }

    func bookID(for book: Book) -> Int? {
        guard book.source == .enveLibrary, book.providerId == id,
              let remote = Int(BookOrbitProvider.remoteBookID(book.id)), remote > 0 else { return nil }
        return remote
    }

    func copies(of bookID: Int, in session: ProfileSession) async -> [Book] {
        guard let primary = await session.bookStore.book(uniqueId: "\(id)_\(bookID)"),
              self.bookID(for: primary) == bookID else { return [] }
        var copies = [primary]
        if let linked = primary.linkedAudiobookStableId,
           let companion = await session.bookStore.book(stableId: linked),
           self.bookID(for: companion) == bookID, companion.mediaType != primary.mediaType {
            copies.append(companion)
        }
        guard Self.available(in: session).contains(self) else { return [] }
        return copies.filter(session.preferences.includesLibraryBook)
    }
}

struct LibraryClub: Identifiable, Decodable, Hashable {
    let id: Int
    let name: String
    let host: Bool

    struct Agenda: Decodable, Identifiable {
        let id: Int
        let clubId: Int
        let bookId: Int
        let title: String
        let name: String
        let finishBy: Date?
        let startsAt: Date?
        let checkpoint: Int?
    }

    struct Room: Decodable {
        let id: Int
        let name: String
        let host: Bool
        let readers: Int
        let ballot: [Nomination]
        let current: Read?
        let restricted: Bool
    }

    struct Candidate: Identifiable, Decodable {
        let id: Int
        let title: String?
        let authors: [String]
        let libraryName: String
        let formats: [String]
    }

    struct Nomination: Identifiable, Decodable {
        let id: Int
        let bookId: Int
        let title: String
        let votes: Int
        let mine: Bool
    }

    struct Read: Decodable, Identifiable {
        let id: Int
        let bookId: Int
        let title: String
        let finishBy: Date?
        let progress: Int
        let offline: Int
        let posts: [Post]
        let olderCheckpoints: [Int]
        let meeting: Meeting?

        static let checkpoints = [0, 25, 50, 75, 100]
        var unlocked: [Int] { Self.checkpoints.filter { $0 <= max(progress, offline) } }

        func thread(at checkpoint: Int) -> Thread {
            guard unlocked.contains(checkpoint) else { return Thread(posts: [], next: nil) }
            let visible = posts.filter { $0.checkpoint == checkpoint }
            return Thread(posts: visible, next: olderCheckpoints.contains(checkpoint) ? visible.last?.id : nil)
        }
    }

    nonisolated struct Meeting: Decodable, Identifiable {
        let id: Int
        let startsAt: Date
        let checkpoint: Int
        let going: Int
        let attending: Bool
    }

    struct Thread: Decodable {
        let posts: [Post]
        let next: Int?
    }

    struct Post: Identifiable, Decodable {
        let id: Int
        let author: String
        let body: String
        let checkpoint: Int
        let postedAt: Date
        let mine: Bool
    }

    struct Archive: Decodable {
        struct Pick: Identifiable, Decodable {
            let id: Int
            let title: String
            let closedAt: Date?
        }
        let picks: [Pick]
        let next: Int?
    }
}
#endif
