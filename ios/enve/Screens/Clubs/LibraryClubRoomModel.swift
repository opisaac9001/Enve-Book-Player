#if os(iOS)
import Foundation
import Observation

@MainActor
@Observable
final class LibraryClubRoomModel {
    let api: LibraryClubsAPI
    let club: LibraryClub
    let archivedID: Int?
    private(set) var room: LibraryClub.Room?
    private var past: LibraryClub.Read?
    private(set) var invitation: String?
    private(set) var busy = false
    private(set) var checkpoint = 0
    private(set) var older: LibraryClub.Thread?
    var error: String?

    init(api: LibraryClubsAPI, club: LibraryClub, archivedID: Int? = nil) {
        self.api = api
        self.club = club
        self.archivedID = archivedID
    }

    var read: LibraryClub.Read? { past ?? room?.current }
    var host: Bool { room?.host ?? club.host }
    var thread: LibraryClub.Thread? { older ?? read?.thread(at: checkpoint) }

    func select(_ point: Int) {
        guard read?.unlocked.contains(point) == true else { return }
        checkpoint = point
        older = nil
    }

    func refresh() async {
        await run { try await self.reload() }
    }

    private func reload() async throws {
        let previous = read?.id
        do {
            if let archivedID {
                past = try await api.past(club.id, pick: archivedID)
            } else {
                room = try await api.room(club.id)
            }
            if read?.id != previous || read?.unlocked.contains(checkpoint) != true {
                checkpoint = 0
            }
            older = nil
        } catch {
            room = nil
            past = nil
            older = nil
            invitation = nil
            throw error
        }
    }

    func olderPosts() async {
        guard let read, let cursor = thread?.next else { return }
        let point = checkpoint
        await run {
            do {
                let page = try await self.api.posts(self.club.id, pick: read.id, checkpoint: point, before: cursor)
                guard self.checkpoint == point, self.read?.id == read.id else { return }
                self.older = page
            } catch {
                try await self.reload()
                throw error
            }
        }
    }

    func invite() async {
        guard host else { return }
        await run {
            self.invitation = nil
            self.invitation = try await self.api.invite(self.club.id)
        }
    }

    func update(_ action: LibraryClubsAPI.Action, then complete: @escaping () -> Void = {}) {
        Task {
            await run {
                do {
                    try await self.api.update(self.club.id, action)
                } catch {
                    try await self.reload()
                    throw error
                }
                complete()
                if case .leave = action { return }
                try await self.reload()
            }
        }
    }

    private func run(_ action: () async throws -> Void) async {
        guard !busy else { return }
        busy = true
        defer { busy = false }
        error = nil
        do {
            try await action()
        } catch {
            self.error = error.libraryClubMessage
        }
    }
}
#endif
