import Foundation
import Testing

@testable import enve

@MainActor
struct StorytellerPositionSyncTests {
    @Test func pendingPositionTakesPrecedenceOverConfirmedServerPosition() {
        withLedger { ledger, key in
            let confirmed = position(key: key, progression: 0.2, timestamp: 1_000)
            let pending = position(key: key, progression: 0.6, timestamp: 2_000)

            ledger.mergeServer(confirmed)
            #expect(ledger.stage(pending))

            let authoritative = ledger.authoritative(for: key)
            #expect(authoritative?.position == pending)
            #expect(authoritative?.source == .pending)
        }
    }

    @Test func newerServerPositionClearsAnOlderPendingPosition() {
        withLedger { ledger, key in
            let pending = position(key: key, progression: 0.4, timestamp: 1_000)
            let server = position(key: key, progression: 0.8, timestamp: 2_000)

            #expect(ledger.stage(pending))
            ledger.mergeServer(server)

            #expect(ledger.pending(for: key) == nil)
            #expect(ledger.authoritative(for: key)?.position == server)
        }
    }

    @Test func staleLocalPositionCannotReplaceKnownServerPosition() {
        withLedger { ledger, key in
            let server = position(key: key, progression: 0.8, timestamp: 2_000)
            let stale = position(key: key, progression: 0.3, timestamp: 1_000)

            ledger.mergeServer(server)

            #expect(!ledger.stage(stale))
            #expect(ledger.authoritative(for: key)?.position == server)
        }
    }

    @Test func duplicateTimestampDoesNotReplaceTheQueuedLocator() {
        withLedger { ledger, key in
            let queued = position(key: key, progression: 0.4, timestamp: 1_000)
            let duplicate = position(key: key, progression: 0.7, timestamp: 1_000)

            #expect(ledger.stage(queued))
            #expect(!ledger.stage(duplicate))
            #expect(ledger.pending(for: key) == queued)
        }
    }

    @Test func acceptingAnOlderSendDoesNotRemoveANewerQueuedPosition() {
        withLedger { ledger, key in
            let first = position(key: key, progression: 0.3, timestamp: 1_000)
            let newer = position(key: key, progression: 0.7, timestamp: 2_000)

            #expect(ledger.stage(first))
            #expect(ledger.stage(newer))
            ledger.markAccepted(first)

            #expect(ledger.pending(for: key) == newer)
            #expect(ledger.authoritative(for: key)?.position == newer)
        }
    }

    @Test func pendingQueueSurvivesLedgerRecreation() {
        let suiteName = "StorytellerPositionSyncTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let key = StorytellerPositionKey(providerId: UUID(), bookId: "book")
        let pending = position(key: key, progression: 0.5, timestamp: 1_000)

        #expect(StorytellerPositionLedger(defaults: defaults).stage(pending))

        let restored = StorytellerPositionLedger(defaults: defaults)
        #expect(restored.pending(for: key) == pending)
    }

    @Test func newerTimestampWinsEvenWhenPositionMovesBackward() {
        let old = Date(timeIntervalSince1970: 1_000)
        let new = Date(timeIntervalSince1970: 2_000)

        #expect(
            resolveStorytellerPosition(
                localHasPosition: true,
                localDate: new,
                serverHasPosition: true,
                serverDate: old
            ) == .push
        )
        #expect(
            resolveStorytellerPosition(
                localHasPosition: true,
                localDate: old,
                serverHasPosition: true,
                serverDate: new
            ) == .pull
        )
    }

    @Test func equalTimestampsDoNotUseProgressAsATiebreaker() {
        let timestamp = Date(timeIntervalSince1970: 1_000)

        #expect(
            resolveStorytellerPosition(
                localHasPosition: true,
                localDate: timestamp,
                serverHasPosition: true,
                serverDate: timestamp
            ) == .none
        )
    }

    @Test func audioLocatorUsesTheSameLedgerAsTextLocators() {
        let suiteName = "StorytellerPositionSyncTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let key = StorytellerPositionKey(providerId: UUID(), bookId: "book")
        let locator =
            "{\"href\":\"audio/chapter-11.m4b\",\"type\":\"audio/mp4\",\"locations\":{\"fragments\":[\"t=42.5\"],\"progression\":0.4,\"totalProgression\":0.71}}"
        let position = StorytellerSyncedPosition(
            key: key,
            locatorJSON: locator,
            timestampMilliseconds: 2_000
        )!
        let ledger = StorytellerPositionLedger(defaults: defaults)

        #expect(ledger.stage(position))
        #expect(ledger.authoritative(for: key)?.position.locatorJSON == locator)
        #expect(ledger.authoritative(for: key)?.position.progression == 0.71)
    }

    @Test func livePromptIsScopedToOneVisibleBookAndResolvesOnce() {
        let live = StorytellerLivePosition()
        let player = UUID(), reader = UUID()
        let book = Book(id: "storyalign_book", title: "Book", source: .storyteller,
                        ebookProgress: 0.6, lastUpdate: Date(timeIntervalSince1970: 2))
        let key = StorytellerPositionKey(book: book)
        let remote = position(key: key, progression: 0.25, timestamp: 3_000)
        live.receive(remote, local: book)
        #expect(!live.hasOffer(key))
        live.observe(key, id: player)
        live.observe(key, id: reader)
        live.receive(position(key: key, progression: 0.7, timestamp: 2_000), local: book)
        #expect(!live.hasOffer(key))
        let other = Book(id: "book", title: "Other", source: .storyteller, lastUpdate: .distantPast)
        live.receive(remote, local: other)
        #expect(!live.hasOffer(key))
        live.receive(remote, local: book)
        #expect(live.offer(for: key, id: reader) == remote)
        #expect(live.offer(for: key, id: player) == nil)
        #expect(!live.resolve(remote, id: player))
        #expect(live.resolve(remote, id: reader))
        live.receive(remote, local: book)
        #expect(!live.hasOffer(key))
        live.stopObserving(key, id: reader)
        let newer = position(key: key, progression: 0.9, timestamp: 4_000)
        live.receive(newer, local: book)
        #expect(live.offer(for: key, id: player) == newer)
        live.stopObserving(key, id: player)
        #expect(!live.hasOffer(key))
        #expect(!live.isWatching(key))
    }

    @Test func narrationHydrationDoesNotReplaceNewerOfflineReading() throws {
        let book = Book(id: "book", title: "Book", source: .storyteller,
                        ebookProgress: 0.6, lastUpdate: Date(timeIntervalSince1970: 2))
        let key = StorytellerPositionKey(book: book)
        #expect(!position(key: key, progression: 0.9, timestamp: 1_000).canResumeReading(over: book))
        #expect(!position(key: key, progression: 0.8, timestamp: 2_000).canResumeReading(over: book))
        #expect(position(key: key, progression: 0.3, timestamp: 3_000).canResumeReading(over: book))
        let audio = try #require(StorytellerSyncedPosition(
            key: key, locatorJSON: #"{"type":"audio/mp4","href":"book.mp4","locations":{"totalProgression":0.8}}"#,
            timestampMilliseconds: 4_000
        ))
        #expect(!audio.canResumeReading(over: book))
    }

    private func withLedger(
        _ body: (StorytellerPositionLedger, StorytellerPositionKey) -> Void
    ) {
        let suiteName = "StorytellerPositionSyncTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }
        body(
            StorytellerPositionLedger(defaults: defaults),
            StorytellerPositionKey(providerId: UUID(), bookId: "book")
        )
    }

    private func position(
        key: StorytellerPositionKey,
        progression: Double,
        timestamp: Int
    ) -> StorytellerSyncedPosition {
        StorytellerSyncedPosition(
            key: key,
            locatorJSON:
                "{\"href\":\"chapter.xhtml\",\"type\":\"application/xhtml+xml\",\"locations\":{\"totalProgression\":\(progression)}}",
            timestampMilliseconds: timestamp
        )!
    }
}
