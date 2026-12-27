import Foundation
import Observation

@MainActor
@Observable
final class TVReadAlongSync {
    struct Incoming {
        let position: StorytellerSyncedPosition
        let target: TVStorytellerTimeline.Target?
        let resume: Bool
    }

    private(set) var incoming: Incoming?
    private static let queue = PerBookSerialQueue()
    private var seenTimestamp = 0
    private weak var player: TVStorytellerAudioPlayer?

    private func provider(for book: Book) -> StorytellerProvider? {
        guard book.source == .storyteller, ProfileSession.owner.serverSyncEnabled,
            ProfileSession.owner.progress.syncProgressToServer,
            let provider = AppState.shared.providerConnections.provider(for: book) as? StorytellerProvider,
            provider.connection.id == book.providerId
        else { return nil }
        return provider
    }

    func start(book: Book, player: TVStorytellerAudioPlayer) async {
        self.player = player
        incoming = nil
        guard let provider = provider(for: book) else {
            player.restorePosition(for: book)
            return
        }
        let latest = await StorytellerPositionSyncService.shared.authoritativePosition(for: book, through: provider)
        guard !Task.isCancelled else { return }
        let position = latest?.position
        seenTimestamp = position?.timestampMilliseconds ?? Int(book.lastUpdate.timeIntervalSince1970 * 1_000)
        player.restorePosition(for: book, freshLocator: position?.locatorJSON, observedAt: position?.observedAt)
        if let saved = TVReadAlongProgressStore.shared.position(for: book.stableId),
            let json = saved.pendingLocator, player.target(for: json) != nil
        {
            if let position, position.observedAt >= saved.observedAt {
                TVReadAlongProgressStore.shared.acknowledge(saved.observedAt, for: book.stableId)
            } else {
                Task { await self.update(book: book, checkpoint: (json, saved.observedAt)) }
            }
        }
        player.onCheckpoint = { [weak self] json, date in
            guard let self, self.incoming == nil else { return }
            Task { await self.update(book: book, checkpoint: (json, date)) }
        }
    }

    func watch(book: Book) async {
        guard provider(for: book) != nil else { return }
        while !Task.isCancelled {
            if player?.isPlaying == false, incoming == nil {
                await update(book: book)
            }
            do { try await Task.sleep(for: .seconds(15)) } catch { return }
        }
    }

    private func update(book: Book, checkpoint: (String, Date)? = nil) async {
        await Self.queue.enqueue(bookId: book.stableId) { [self] in
            guard incoming == nil, let provider = provider(for: book) else { return }
            if let checkpoint, TVReadAlongProgressStore.shared.position(for: book.stableId)?.observedAt != checkpoint.1 { return }
            let service = StorytellerPositionSyncService.shared
            let remote = await service.authoritativePosition(for: book, through: provider)
            guard incoming == nil, self.provider(for: book) != nil else { return }
            if let position = remote?.position, position.timestampMilliseconds > seenTimestamp {
                offer(position)
                if incoming != nil { return }
            }
            guard let (json, date) = checkpoint else { return }
            do {
                switch try await service.submit(book: book, locatorJSON: json, observedAt: date, through: provider) {
                case .accepted:
                    TVReadAlongProgressStore.shared.acknowledge(date, for: book.stableId)
                    seenTimestamp = max(seenTimestamp, Int(date.timeIntervalSince1970 * 1_000))
                case .conflict(let position):
                    offer(position)
                }
            } catch {
                // The shared ledger retains the original observed time for offline replay.
                seenTimestamp = max(seenTimestamp, Int(date.timeIntervalSince1970 * 1_000))
            }
        }
    }

    private func offer(_ position: StorytellerSyncedPosition) {
        guard let player, position.timestampMilliseconds > seenTimestamp else { return }
        seenTimestamp = position.timestampMilliseconds
        let target = player.target(for: position.locatorJSON)
        incoming = Incoming(position: position, target: target, resume: player.isPlaying)
        player.awaitingDecision = true
        player.pause()
    }

    func choose(jump: Bool) {
        guard let incoming, let player else { return }
        self.incoming = nil
        player.awaitingDecision = false
        if jump, let target = incoming.target {
            player.restore(target, observedAt: incoming.position.observedAt)
        } else {
            player.saveProgress(force: true)
        }
        if incoming.resume { player.resume() }
    }
}
