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

    @Test func textAndAudioResumeIndependentlyAfterUpgradingTheLedger() {
        withLedger { ledger, oldKey in
            let old = position(key: oldKey, progression: 0.5, timestamp: 2_000)
            #expect(ledger.stage(old))
            let book = Book(id: oldKey.bookId, title: "Book", mediaType: .ebook, providerId: oldKey.providerId, source: .storyteller)
            var audio = book
            audio.mediaType = .audiobook
            let reading = StorytellerPositionKey(book: book)
            let listening = StorytellerPositionKey(book: audio)
            #expect(ledger.pending(for: listening) == nil)
            #expect(ledger.pending(for: reading)?.locatorJSON == old.locatorJSON)
            #expect(ledger.pending(for: oldKey) == nil)
            let spoken = StorytellerSyncedPosition(
                key: listening,
                locatorJSON: #"{"href":"two.mp3","type":"audio/mpeg","locations":{"fragments":["t=15"],"totalProgression":0.625}}"#,
                timestampMilliseconds: 3_000
            )!
            ledger.mergeServer(spoken)
            #expect(ledger.authoritative(for: listening)?.position == spoken)
            #expect(ledger.pending(for: reading)?.progression == 0.5)
        }
    }

    @Test func formatProgressPreservesMillisecondsAndTrackRelativeTime() throws {
        var book = Book(id: "book", title: "Book", mediaType: .audiobook, providerId: UUID(), source: .storyteller)
        let audio = StorytellerProgressDocument(
            modified: "2026-12-28T17:54:07.704Z", progression: 0.625, references: ["two.mp3#t=15"], device: nil
        )
        let position = try #require(audio.position(for: book))
        #expect(position.modified == audio.modified)
        #expect(position.storytellerPosition.locatorComponents?.audioFragmentTime == 15)
        book.mediaType = .ebook
        #expect(audio.position(for: book) == nil)
        let text = StorytellerProgressDocument(
            modified: audio.modified, progression: 0.5,
            references: ["OPS/one.xhtml#char=10", "#epubcfi(/6/2!/4/4[part.2]/1:0)", "OPS/one.xhtml#part.2"], device: nil
        )
        let reading = try #require(text.position(for: book))
        let data = Data(reading.locatorJSON.utf8)
        let locator = try #require(JSONSerialization.jsonObject(with: data) as? [String: Any])
        #expect(StorytellerProgressDocument.reference(for: locator, audio: false) == "OPS/one.xhtml#char=10")
        #expect(StorytellerProgressDocument.reference(for: locator, audio: true) == nil)
        #expect(reading.locatorJSON.contains("epubcfi("))
    }

    @Test func textReferencesOmitQueriesAndRequireAPortableTarget() {
        let href = "OPS/one.xhtml?session=private"
        let fraction: [String: Any] = ["href": href, "locations": ["progression": 0.3]]
        #expect(StorytellerProgressDocument.reference(for: fraction, audio: false) == nil)
        let anchor: [String: Any] = ["href": href, "locations": ["fragments": ["part.2"]]]
        #expect(StorytellerProgressDocument.reference(for: anchor, audio: false) == "OPS/one.xhtml#part.2")
        let cfi: [String: Any] = ["href": href, "locations": ["cfi": "epubcfi(/6/2!/4/2)"]]
        #expect(StorytellerProgressDocument.reference(for: cfi, audio: false) == "#epubcfi(/6/2!/4/2)")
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

    @Test func rejectedPairedLocatorStillAppliesServerReadStatusWithoutMovingThePosition() {
        let listened = Date(timeIntervalSince1970: 2)
        var local = Book(id: "book", title: "Book", mediaType: .audiobook, providerId: UUID(), source: .storyteller)
        local.duration = 100
        local.currentTime = 40
        local.lastUpdate = listened
        local.hasAlternateFormat = true
        var remote = local
        remote.epubLocator = #"{"href":"chapter.xhtml","type":"application/xhtml+xml","locations":{"totalProgression":0.9}}"#
        remote.currentTime = 100
        remote.lastUpdate = Date(timeIntervalSince1970: 3)
        let rejected = StorytellerSnapshotReconciliation(authoritative: nil, pushedPendingPosition: false)

        for (status, finished) in [("READ", true), ("TO_READ", false)] {
            remote.serverReadStatus = status
            let update = StorytellerSyncStrategy.activityUpdate(
                remoteBook: remote, localBook: local, reconciliation: rejected
            )
            #expect(update.serverReadStatus == status)
            #expect(update.progress.isFinished == finished)
            #expect(update.hideFromContinue)
            #expect(update.progress.currentTime == 40)
            #expect(update.progress.lastUpdate == listened)
            #expect(update.progress.ebookProgress == nil)
            #expect(update.epubLocator == nil)
        }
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
