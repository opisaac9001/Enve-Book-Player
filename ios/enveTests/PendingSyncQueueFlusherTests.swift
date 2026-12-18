import Foundation
import Testing

@testable import enve

@MainActor
private final class PendingSyncTransportStub: PendingSyncTransporting {
    var results: [String: [Result<PendingSyncDisposition, Error>]] = [:]
    private(set) var attempts: [String] = []
    var waitsForRelease = false
    private var releaseContinuation: CheckedContinuation<Void, Never>?

    func push(stableId: String, entry: PendingServerSync) async throws -> PendingSyncDisposition {
        attempts.append(stableId)
        if waitsForRelease {
            await withCheckedContinuation { releaseContinuation = $0 }
        }
        guard var queued = results[stableId], !queued.isEmpty else { return .remove }
        let result = queued.removeFirst()
        results[stableId] = queued
        return try result.get()
    }

    func release() {
        releaseContinuation?.resume()
        releaseContinuation = nil
    }
}

@MainActor
private final class PendingSyncProviderResolverStub: LibraryProviderResolving {
    var resolved: LibraryProvider?
    func provider(for providerId: UUID) -> LibraryProvider? { resolved }
    func provider(for book: Book) -> LibraryProvider? { resolved }
}

@MainActor
private final class PendingSyncTestClock {
    var date: Date

    init(_ date: Date) {
        self.date = date
    }
}

@MainActor
private final class PendingSyncRecentlyPlayedStub: RecentlyPlayedSyncing {
    func sync(trigger: ServerStatusSyncTrigger) async -> ServerStatusSyncResult { .idle }
}

@MainActor
struct PendingSyncQueueFlusherTests {
    @Test func providerTransportUsesInjectedBookLookup() async throws {
        var requestedStableIds: [String] = []
        let transport = ProviderPendingSyncTransport(
            providerResolver: PendingSyncProviderResolverStub(), storytellerPositions: { .shared },
            bookLookup: { stableId in
                requestedStableIds.append(stableId)
                return nil
            }
        )

        let remote = PendingServerSync(
            stableId: "remote",
            sourceRaw: Book.BookSource.audiobookshelf.rawValue,
            backendId: UUID().uuidString,
            serverItemId: "server-remote",
            position: 10,
            duration: 100,
            updatedAt: 10
        )
        let local = PendingServerSync(
            stableId: "local",
            sourceRaw: Book.BookSource.local.rawValue,
            backendId: nil,
            serverItemId: "server-local",
            position: 10,
            duration: 100,
            updatedAt: 10
        )

        #expect(try await transport.push(stableId: "remote", entry: remote) == .retain)
        #expect(try await transport.push(stableId: "local", entry: local) == .remove)
        #expect(requestedStableIds == ["remote", "local"])
    }

    private func librarySync(_ session: ProfileSession, provider: LibraryServiceProvider) -> (SyncCoordinator, PendingSyncQueueFlusher) {
        let resolver = PendingSyncProviderResolverStub()
        resolver.resolved = provider
        let transport = ProviderPendingSyncTransport(
            providerResolver: resolver, storytellerPositions: { .shared },
            bookLookup: { await session.bookStore.book(stableId: $0) }, pendingSync: session.pendingSync
        )
        let flusher = PendingSyncQueueFlusher(store: session.pendingSync, transport: transport)
        let coordinator = SyncCoordinator(
            providerResolver: resolver, pendingSyncFlusher: flusher,
            recentlyPlayedSync: PendingSyncRecentlyPlayedStub(), profileSession: session
        )
        session.registry.register(sink: ProviderSyncSink(
            providerResolver: resolver, storytellerPositions: { .shared }, pendingSync: session.pendingSync
        ))
        return (coordinator, flusher)
    }

    enum QueuedAudio: CaseIterable {
        case reset, newerRemote, newerLocal, staleReset, malformedReset, mismatchedManifest
    }

    @Test(arguments: QueuedAudio.allCases)
    func queuedAudioReconcilesOnlyConfirmedConflicts(_ outcome: QueuedAudio) async throws {
        let manifest = BookOrbitFixtureProtocol.Reply(status: 200, json: """
            {"revision":"v1","totalDurationMs":180000,"chapters":[],"assets":[
              {"assetId":"B","sequence":2,"format":"mp3","durationMs":120000},
              {"assetId":"A","sequence":1,"format":"mp3","durationMs":60000}]}
            """)
        var script: [BookOrbitFixtureProtocol.Reply] = [manifest, .init(status: 204, json: "")]
        if outcome == .newerRemote || outcome == .mismatchedManifest {
            script += [.init(status: 409, json: "{}"), manifest, .init(status: 200, json: """
                {"assetId":"B","positionMs":12000,"percentage":40,"revision":3,
                 "manifestRevision":"\(outcome == .mismatchedManifest ? "other" : "v1")","capturedAt":"2026-01-01T12:00:06.000Z"}
                """)]
        } else {
            let stamp = switch outcome {
            case .staleReset: "2026-01-01T12:00:04.999Z"
            case .malformedReset: "not-a-date"
            default: "2026-01-01T12:00:05.000Z"
            }
            script.append(.init(status: 409, json: """
                {"errorCode":"PLAYBACK_RESET","errorMeta":{"resetAt":"\(stamp)"}}
                """))
        }
        let server = EnveLibraryFixtureServer(script)
        defer { server.close() }
        let profile = try SyncTestProfile()
        let session = profile.session
        let (coordinator, flusher) = librarySync(session, provider: server.provider)
        let providerID = server.provider.connection.id
        let submittedAt = Date(timeIntervalSince1970: 1_767_268_805)
        let audio = Book(id: "41", title: "Audio", duration: 180, source: .enveLibrary, currentTime: 60,
            lastUpdate: submittedAt, providerId: providerID)
        let text = Book(id: "41_ebook_412", title: "Text", source: .enveLibrary, audioFileIno: "412",
            mediaType: .ebook, epubLocator: "reader", ebookProgress: 0.4, lastUpdate: submittedAt, providerId: providerID)
        await session.bookStore.upsertBooks([audio, text])
        session.appState.hotCache.insert(audio)
        session.bookProgress.saveProgress(for: audio, progress: 60, duration: 180, at: submittedAt)
        coordinator.enqueuePendingSync(book: audio, position: 60, duration: 180, serverItemId: audio.id)
        if outcome == .newerLocal {
            session.bookProgress.saveProgress(for: audio, progress: 81, duration: 180, at: submittedAt.addingTimeInterval(1))
        }
        await flusher.flush()
        await flusher.flush()

        #expect(server.requests.filter { $0.httpMethod == "PUT" }.count == 1)
        let stored = try #require(await session.bookStore.book(stableId: audio.stableId))
        let visible = try #require(session.appState.bookInMemory(stableId: audio.stableId))
        let cached = try #require(session.bookProgress.loadProgress(for: audio))
        switch outcome {
        case .reset, .newerRemote:
            #expect(session.pendingSync.isEmpty)
            let seconds = outcome == .reset ? 0.0 : 72.0
            #expect(stored.currentTime == seconds)
            #expect(visible.currentTime == seconds)
            #expect(cached.progress == seconds)
            #expect(stored.serverReadStatus == (outcome == .reset ? "UNREAD" : "READING"))
            #expect(stored.lastUpdate == submittedAt.addingTimeInterval(outcome == .reset ? 0 : 1))
        case .newerLocal:
            #expect(session.pendingSync.isEmpty)
            #expect(cached.progress == 81)
            #expect(stored.currentTime == 60)
        case .staleReset, .malformedReset, .mismatchedManifest:
            #expect(session.pendingSync.entries[audio.stableId]?.retryCount == 1)
            #expect(stored.currentTime == 60)
            #expect(cached.progress == 60)
        }
        let companion = try #require(await session.bookStore.book(stableId: text.stableId))
        #expect(companion.epubLocator == "reader")
        #expect(companion.ebookProgress == 0.4)
        await coordinator.retire()
        await profile.tearDown()
    }

    @Test(arguments: [true, false])
    func datedListeningResetHonorsANewerLocalEdit(localMoved: Bool) async throws {
        let server = EnveLibraryFixtureServer([.init(status: 204, json: "", headers: [
            "X-Enve-Playback-Reset-At": "2026-01-01T12:00:05.500Z"
        ])])
        defer { server.close() }
        let profile = try SyncTestProfile()
        let session = profile.session
        let (coordinator, _) = librarySync(session, provider: server.provider)
        let timestamp = Date(timeIntervalSince1970: 1_767_268_805)
        let audio = Book(id: "41", title: "Audio", duration: 180, source: .enveLibrary, currentTime: 60,
            lastUpdate: timestamp, providerId: server.provider.connection.id)
        await session.bookStore.upsertBooks([audio])
        session.appState.hotCache.insert(audio)
        session.bookProgress.saveProgress(for: audio, progress: localMoved ? 81 : 60, duration: 180,
            at: timestamp.addingTimeInterval(localMoved ? 1 : 0))
        await coordinator.pullOnOpen(book: audio, domain: .audiobook)

        #expect(server.requests.map(\.httpMethod) == ["GET"])
        let stored = try #require(await session.bookStore.book(stableId: audio.stableId))
        let cached = try #require(session.bookProgress.loadProgress(for: audio))
        #expect(stored.currentTime == (localMoved ? 60 : 0))
        #expect(cached.progress == (localMoved ? 81 : 0))
        #expect(stored.lastUpdate == timestamp.addingTimeInterval(localMoved ? 0 : 0.5))
        if !localMoved { #expect(stored.serverReadStatus == "UNREAD") }
        await coordinator.retire()
        await profile.tearDown()
    }

    @Test(arguments: [true, false])
    func datedReadingResetHonorsANewerLocalEdit(localMoved: Bool) async throws {
        let server = EnveLibraryFixtureServer([.init(status: 200, json: """
            {"items":[{"fileId":412,"percentage":0,"updatedAt":null,"resetAt":"2026-01-01T12:00:05.500Z"}]}
            """)])
        defer { server.close() }
        let profile = try SyncTestProfile()
        let session = profile.session
        let (coordinator, _) = librarySync(session, provider: server.provider)
        let timestamp = Date(timeIntervalSince1970: 1_767_268_805)
        let book = Book(id: "41_ebook_412", title: "Text", source: .enveLibrary, audioFileIno: "412",
            mediaType: .ebook, epubLocator: "reader", ebookProgress: 0.4,
            lastUpdate: timestamp, providerId: server.provider.connection.id)
        var current = book
        if localMoved {
            current.lastUpdate = timestamp.addingTimeInterval(1)
            current.epubLocator = "later"
            current.ebookProgress = 0.6
        }
        await session.bookStore.upsertBooks([current])
        session.appState.hotCache.insert(current)
        await coordinator.pullOnOpen(book: book, domain: .ebook)

        #expect(server.requests.map(\.httpMethod) == ["GET"])
        let stored = try #require(await session.bookStore.book(stableId: book.stableId))
        let visible = try #require(session.appState.bookInMemory(stableId: book.stableId))
        #expect(stored.ebookProgress == (localMoved ? 0.6 : 0))
        #expect(stored.epubLocator == (localMoved ? "later" : nil))
        #expect(visible.epubLocator == stored.epubLocator)
        #expect(stored.lastUpdate == timestamp.addingTimeInterval(localMoved ? 1 : 0.5))
        if !localMoved { #expect(stored.serverReadStatus == "UNREAD") }
        await coordinator.retire()
        await profile.tearDown()
    }

    enum SupersededReading: CaseIterable {
        case newerOnServer, reset, newerOnDevice, otherFile
    }

    @Test(arguments: SupersededReading.allCases)
    func supersededReadingReplacesOnlyTheRejectedEdition(_ outcome: SupersededReading) async throws {
        let remote = outcome == .reset
            ? #"{"fileId":412,"percentage":0,"updatedAt":null,"text":{"cfi":null,"page":null,"updatedAt":null}}"#
            : """
              {"fileId":\(outcome == .otherFile ? 413 : 412),"percentage":23,"updatedAt":"2026-01-01T12:01:00Z",
               "text":{"cfi":"epubcfi(/6/4!/4/2/1:0)","updatedAt":"2026-01-01T12:01:00Z"}}
              """
        let server = EnveLibraryFixtureServer([.init(
            status: 200,
            json: #"{"results":[{"fileId":412,"status":"superseded","progress":\#(remote)}]}"#
        )])
        defer { server.close() }
        let fixture = try SyncTestProfile()
        let session = fixture.session
        let submittedAt = Date(timeIntervalSince1970: 1_767_268_800)
        let providerID = server.provider.connection.id
        let audio = Book(id: "41", title: "Audio", duration: 18, source: .enveLibrary,
            currentTime: 10, lastUpdate: submittedAt, providerId: providerID)
        let book = Book(id: "41_ebook_412", title: "Text", source: .enveLibrary, audioFileIno: "412",
            mediaType: .ebook, ebookFormat: "epub", epubLocator: "previous", ebookProgress: 0.7,
            lastUpdate: submittedAt, providerId: providerID)
        await session.bookStore.upsertBooks([book, audio])
        var visible = book
        if outcome == .newerOnDevice {
            visible.lastUpdate = submittedAt.addingTimeInterval(1)
            visible.ebookProgress = 0.75
            visible.epubLocator = "newer page"
        }
        session.appState.hotCache.insert(visible)
        let (coordinator, flusher) = librarySync(session, provider: server.provider)
        coordinator.enqueuePendingSync(
            book: book, position: 0, duration: 0, serverItemId: "41", domain: .ebook,
            progress: book.ebookProgress, locator: book.epubLocator
        )
        #expect(session.pendingSync.entries[book.stableId]?.ebookFileID == "412")
        await flusher.flush()
        await flusher.flush()

        #expect(server.requests.count == 1)
        #expect(session.pendingSync.isEmpty)
        let local = try #require(session.appState.bookInMemory(stableId: book.stableId))
        let stored = try #require(await session.bookStore.book(stableId: book.stableId))
        switch outcome {
        case .newerOnServer:
            #expect(local.ebookProgress == 0.23)
            #expect(EpubLocationBridge.epubCFI(from: local.epubLocator) == "epubcfi(/6/4!/4/2/1:0)")
            #expect(stored.epubLocator == local.epubLocator)
            #expect(stored.lastUpdate == submittedAt.addingTimeInterval(60))
        case .reset:
            #expect(local.ebookProgress == 0)
            #expect(local.epubLocator == nil)
            #expect(stored.ebookProgress == 0)
            #expect(stored.epubLocator == nil)
            #expect(stored.serverReadStatus == "UNREAD")
        case .newerOnDevice, .otherFile:
            #expect(local.epubLocator == visible.epubLocator)
            #expect(local.ebookProgress == visible.ebookProgress)
            #expect(stored.epubLocator == book.epubLocator)
        }
        let savedAudio = try #require(await session.bookStore.book(stableId: audio.stableId))
        #expect(savedAudio.currentTime == 10)
        await coordinator.retire()
        await fixture.tearDown()
    }

    @Test func queuedReadingNeverFollowsAChangedFileOrANewerLocalEdit() async throws {
        let server = EnveLibraryFixtureServer([])
        defer { server.close() }
        let resolver = PendingSyncProviderResolverStub()
        resolver.resolved = server.provider
        let book = Book(id: "41", title: "New edition", source: .enveLibrary, audioFileIno: "413",
            mediaType: .ebook, ebookProgress: 0.6, lastUpdate: Date(timeIntervalSince1970: 30), providerId: server.provider.connection.id)
        let transport = ProviderPendingSyncTransport(
            providerResolver: resolver, storytellerPositions: { .shared }, bookLookup: { _ in book }
        )
        for (file, stamp) in [("412", 30.0), ("413", 29.0)] {
            let queued = PendingServerSync(
                stableId: book.stableId, sourceRaw: book.source.rawValue, backendId: book.backendId,
                serverItemId: book.id, position: 0, duration: 0, updatedAt: stamp, domainRaw: "ebook",
                ebookFileID: file, progress: 0.5
            )
            #expect(try await transport.push(stableId: book.stableId, entry: queued) == .remove)
        }
        #expect(server.requests.isEmpty)
    }

    @Test func flushesReadyEntriesOnceInStableOrder() async {
        let fixture = makeStore()
        defer { fixture.defaults.removePersistentDomain(forName: fixture.suiteName) }
        fixture.store.enqueue(entry(id: "later", updatedAt: 20))
        fixture.store.enqueue(entry(id: "earlier", updatedAt: 10))
        let transport = PendingSyncTransportStub()
        let flusher = PendingSyncQueueFlusher(store: fixture.store, transport: transport)

        await flusher.flush()
        await flusher.flush()

        #expect(transport.attempts == ["earlier", "later"])
        #expect(fixture.store.isEmpty)
    }

    @Test func overlappingFlushesDoNotPushAnEntryTwice() async {
        let fixture = makeStore()
        defer { fixture.defaults.removePersistentDomain(forName: fixture.suiteName) }
        fixture.store.enqueue(entry(id: "book", updatedAt: 10))
        let transport = PendingSyncTransportStub()
        transport.waitsForRelease = true
        let flusher = PendingSyncQueueFlusher(store: fixture.store, transport: transport)

        let first = Task { @MainActor in await flusher.flush() }
        while transport.attempts.isEmpty {
            await Task.yield()
        }
        let overlapping = Task { @MainActor in await flusher.flush() }
        await overlapping.value

        #expect(transport.attempts == ["book"])
        transport.release()
        await first.value
        #expect(fixture.store.isEmpty)
    }

    @Test(arguments: [200, 401, 404, 503])
    func inFlightResultDoesNotMutateReplacement(status: Int) async {
        let fixture = makeStore()
        defer { fixture.defaults.removePersistentDomain(forName: fixture.suiteName) }
        fixture.store.enqueue(entry(id: "book", updatedAt: 10))
        let replacement = entry(id: "book", updatedAt: 20)
        let transport = PendingSyncTransportStub()
        transport.waitsForRelease = true
        if status != 200 {
            transport.results["book"] = [.failure(ProviderError.serverError("HTTP \(status)"))]
        }
        let flusher = PendingSyncQueueFlusher(store: fixture.store, transport: transport)

        let task = Task { @MainActor in await flusher.flush() }
        while transport.attempts.isEmpty { await Task.yield() }
        fixture.store.enqueue(replacement)
        transport.release()
        await task.value

        #expect(fixture.store.entries["book"] == replacement)
        transport.waitsForRelease = false
        await flusher.flush()
        #expect(transport.attempts == ["book", "book"])
        #expect(fixture.store.isEmpty)
    }

    @Test func flushSkipsEntriesReplacedWhileAnotherRequestIsInFlight() async {
        let fixture = makeStore()
        defer { fixture.defaults.removePersistentDomain(forName: fixture.suiteName) }
        fixture.store.enqueue(entry(id: "first", updatedAt: 10))
        fixture.store.enqueue(entry(id: "second", updatedAt: 20))
        let replacement = entry(id: "second", updatedAt: 30)
        let transport = PendingSyncTransportStub()
        transport.waitsForRelease = true
        let flusher = PendingSyncQueueFlusher(store: fixture.store, transport: transport)

        let task = Task { @MainActor in await flusher.flush() }
        while transport.attempts.isEmpty { await Task.yield() }
        fixture.store.enqueue(replacement)
        transport.waitsForRelease = false
        transport.release()
        await task.value

        #expect(transport.attempts == ["first"])
        #expect(fixture.store.entries["second"] == replacement)
        await flusher.flush()
        #expect(transport.attempts == ["first", "second"])
        #expect(fixture.store.isEmpty)
    }

    @Test func retryUsesInjectedClockAndDoesNotPushDuringBackoff() async {
        let fixture = makeStore()
        defer { fixture.defaults.removePersistentDomain(forName: fixture.suiteName) }
        fixture.store.enqueue(entry(id: "book", updatedAt: 10))
        let transport = PendingSyncTransportStub()
        transport.results["book"] = [
            .failure(URLError(.timedOut)),
            .success(.remove),
        ]
        let clock = PendingSyncTestClock(Date(timeIntervalSince1970: 1_000))
        let flusher = PendingSyncQueueFlusher(
            store: fixture.store,
            transport: transport,
            now: { clock.date }
        )

        await flusher.flush()
        await flusher.flush()
        #expect(transport.attempts == ["book"])
        #expect(fixture.store.entries["book"]?.retryCount == 1)
        #expect(fixture.store.entries["book"]?.nextRetryAfter == 1_010)

        clock.date = Date(timeIntervalSince1970: 1_011)
        await flusher.flush()
        #expect(transport.attempts == ["book", "book"])
        #expect(fixture.store.isEmpty)
    }

    @Test func prolongedOutageKeepsTheCheckpointAcrossRestartUntilReconnection() async throws {
        let fixture = makeStore()
        defer { fixture.defaults.removePersistentDomain(forName: fixture.suiteName) }
        fixture.store.enqueue(entry(id: "book", updatedAt: 10))
        let clock = PendingSyncTestClock(Date(timeIntervalSince1970: 1_000))
        let outage = PendingSyncTransportStub()
        outage.results["book"] = Array(repeating: .failure(URLError(.notConnectedToInternet)), count: 15)
        var flusher = PendingSyncQueueFlusher(store: fixture.store, transport: outage, now: { clock.date })

        for _ in 0..<15 {
            await flusher.flush()
            let pending = try #require(fixture.store.entries["book"])
            #expect(pending.nextRetryAfter - clock.date.timeIntervalSince1970 <= 900)
            clock.date = Date(timeIntervalSince1970: pending.nextRetryAfter + 1)
        }
        #expect(outage.attempts.count == 15)
        #expect(fixture.store.entries["book"]?.position == 10)

        let newer = entry(id: "book", updatedAt: 30)
        fixture.store.enqueue(newer)
        let restored = PendingSyncQueueStore(defaults: fixture.defaults, storageKey: fixture.storageKey)
        #expect(restored.entries["book"] == newer)

        let reconnected = PendingSyncTransportStub()
        flusher = PendingSyncQueueFlusher(store: restored, transport: reconnected, now: { clock.date })
        await flusher.flush()
        #expect(reconnected.attempts == ["book"])
        #expect(restored.isEmpty)
    }

    @Test func retryDelayIsCappedAfterManyFailures() {
        let fixture = makeStore()
        defer { fixture.defaults.removePersistentDomain(forName: fixture.suiteName) }
        fixture.store.enqueue(entry(id: "book", updatedAt: 10))
        let now = Date(timeIntervalSince1970: 5_000)

        for _ in 0..<40 { fixture.store.markRetry(stableId: "book", at: now) }

        let pending = PendingSyncQueueStore(defaults: fixture.defaults, storageKey: fixture.storageKey).entries["book"]
        #expect(pending != nil)
        #expect(pending?.nextRetryAfter == 5_900)
    }

    @Test func persistedEntriesRecoverAfterStoreRecreation() {
        let fixture = makeStore()
        defer { fixture.defaults.removePersistentDomain(forName: fixture.suiteName) }
        fixture.store.enqueue(entry(id: "book", updatedAt: 10))

        let restored = PendingSyncQueueStore(
            defaults: fixture.defaults,
            storageKey: fixture.storageKey
        )

        #expect(restored.entries["book"] == fixture.store.entries["book"])
    }

    @Test func ebookRetryStateSurvivesStoreRecreation() {
        let fixture = makeStore()
        defer { fixture.defaults.removePersistentDomain(forName: fixture.suiteName) }
        fixture.store.enqueue(
            PendingServerSync(
                stableId: "ebook",
                sourceRaw: Book.BookSource.booklore.rawValue,
                backendId: UUID().uuidString,
                serverItemId: "server-ebook",
                position: 0,
                duration: 0,
                updatedAt: 10,
                domainRaw: "ebook",
                progress: 0.42,
                locator: #"{"href":"chapter-4.xhtml"}"#,
                isFinished: false
            )
        )

        let restored = PendingSyncQueueStore(
            defaults: fixture.defaults,
            storageKey: fixture.storageKey
        )

        #expect(restored.entries["ebook"]?.domain == .ebook)
        #expect(restored.entries["ebook"]?.progress == 0.42)
        #expect(restored.entries["ebook"]?.locator == #"{"href":"chapter-4.xhtml"}"#)
        #expect(restored.entries["ebook"]?.isFinished == false)
    }

    @Test func legacyAudiobookEntriesDecodeWithoutNewDomainFields() throws {
        let fixture = makeStore()
        defer { fixture.defaults.removePersistentDomain(forName: fixture.suiteName) }
        let legacyQueue: [String: Any] = [
            "legacy": [
                "stableId": "legacy",
                "sourceRaw": Book.BookSource.local.rawValue,
                "serverItemId": "server-legacy",
                "position": 30.0,
                "duration": 100.0,
                "updatedAt": 10.0,
                "retryCount": 2,
                "nextRetryAfter": 20.0,
            ]
        ]
        fixture.defaults.set(
            try JSONSerialization.data(withJSONObject: legacyQueue),
            forKey: fixture.storageKey
        )

        let restored = PendingSyncQueueStore(
            defaults: fixture.defaults,
            storageKey: fixture.storageKey
        )

        #expect(restored.entries["legacy"]?.domain == .audiobook)
        #expect(restored.entries["legacy"]?.position == 30)
        #expect(restored.entries["legacy"]?.retryCount == 2)
    }

    @Test func authenticationFailureSuspendsAndPermanentFailureDrops() async {
        let fixture = makeStore()
        defer { fixture.defaults.removePersistentDomain(forName: fixture.suiteName) }
        fixture.store.enqueue(entry(id: "auth", updatedAt: 10))
        fixture.store.enqueue(entry(id: "missing", updatedAt: 20))
        let transport = PendingSyncTransportStub()
        transport.results["auth"] = [.failure(ProviderError.serverError("Authentication failed (HTTP 401)"))]
        transport.results["missing"] = [.failure(ProviderError.serverError("HTTP 404: progress record missing"))]
        let flusher = PendingSyncQueueFlusher(store: fixture.store, transport: transport)

        await flusher.flush()

        #expect(fixture.store.entries["auth"]?.nextRetryAfter == Date.distantFuture.timeIntervalSince1970)
        #expect(fixture.store.entries["missing"] == nil)
    }

    @Test func suspendedEntriesResumeAndPersistAfterAuthenticationRecovery() {
        let fixture = makeStore()
        defer { fixture.defaults.removePersistentDomain(forName: fixture.suiteName) }
        fixture.store.enqueue(entry(id: "auth", updatedAt: 10))
        fixture.store.suspend(stableId: "auth")

        fixture.store.resumeSuspended()

        #expect(fixture.store.entriesReady().keys.contains("auth"))
        let restored = PendingSyncQueueStore(
            defaults: fixture.defaults,
            storageKey: fixture.storageKey
        )
        #expect(restored.entriesReady().keys.contains("auth"))
    }

    @Test func validationFailureRetainsTheCheckpointWithoutSpendingRetries() async throws {
        let fixture = makeStore()
        defer { fixture.defaults.removePersistentDomain(forName: fixture.suiteName) }
        let locator = #"{"href":"chapter.xhtml","locations":{"cfi":"epubcfi(/6/8!/4/2:10)"}}"#
        let checkpoint = PendingServerSync(
            stableId: "ebook",
            sourceRaw: Book.BookSource.bookOrbit.rawValue,
            backendId: UUID().uuidString,
            serverItemId: "1",
            position: 0,
            duration: 0,
            updatedAt: 10,
            domainRaw: "ebook",
            progress: 0.42,
            locator: locator,
            isFinished: false
        )
        fixture.store.enqueue(checkpoint)
        let transport = PendingSyncTransportStub()
        let validation = ProgressValidationError(message: "BookOrbit cannot accept this reading position.")
        transport.results["ebook"] = [.failure(validation)]
        let flusher = PendingSyncQueueFlusher(store: fixture.store, transport: transport)
        var failures: [(String, String)] = []
        flusher.onValidationFailure = { failures.append(($0, $1)) }

        await flusher.flush()
        fixture.store.resumeSuspended()
        await flusher.flush()

        let stored = try #require(fixture.store.entries["ebook"])
        #expect(stored.locator == locator)
        #expect(stored.progress == 0.42)
        #expect(stored.retryCount == 0)
        #expect(stored.validationFailureMessage == validation.localizedDescription)
        #expect(transport.attempts == ["ebook"])
        #expect(failures.count == 1)
        #expect(failures.first?.0 == "ebook")
        #expect(failures.first?.1 == validation.localizedDescription)

        let restored = PendingSyncQueueStore(defaults: fixture.defaults, storageKey: fixture.storageKey)
        #expect(restored.entries["ebook"] == stored)
        #expect(restored.entriesReady().isEmpty)
    }

    @Test func aNewCheckpointReplacesABlockedValidationFailure() {
        let fixture = makeStore()
        defer { fixture.defaults.removePersistentDomain(forName: fixture.suiteName) }
        fixture.store.enqueue(entry(id: "book", updatedAt: 10))
        fixture.store.suspend(stableId: "book", validationFailureMessage: "Invalid reading position")
        let replacement = entry(id: "book", updatedAt: 20)

        fixture.store.enqueue(replacement)

        #expect(fixture.store.entries["book"] == replacement)
        #expect(fixture.store.entriesReady().keys.contains("book"))
    }

    @Test(.timeLimit(.minutes(1)))
    func queuedValidationFailuresPublishNonretryableSyncEvents() async throws {
        let profile = try SyncTestProfile()
        let book = Book(id: UUID().uuidString, title: "Validation fixture", source: .bookOrbit, mediaType: .ebook)
        profile.session.pendingSync.enqueue(entry(id: book.stableId, updatedAt: 10))
        let transport = PendingSyncTransportStub()
        let validation = ProgressValidationError(message: "BookOrbit cannot accept this reading position.")
        transport.results[book.stableId] = [.failure(validation)]
        let flusher = PendingSyncQueueFlusher(store: profile.session.pendingSync, transport: transport)
        let coordinator = SyncCoordinator(
            providerResolver: PendingSyncProviderResolverStub(),
            pendingSyncFlusher: flusher,
            recentlyPlayedSync: PendingSyncRecentlyPlayedStub(),
            profileSession: profile.session
        )
        let events = coordinator.subscribe(book: book)

        await flusher.flush()

        var iterator = events.makeAsyncIterator()
        let event = try #require(await iterator.next())
        if case .pushFailed(let bookId, let message, let retryable) = event {
            #expect(bookId == book.stableId)
            #expect(message == validation.localizedDescription)
            #expect(!retryable)
        } else {
            Issue.record("Expected a progress failure event")
        }
        await coordinator.retire()
        await profile.tearDown()
    }

    @Test(.timeLimit(.minutes(1)))
    func newSubscribersSeeAPersistedValidationFailure() async throws {
        let profile = try SyncTestProfile()
        let book = Book(id: UUID().uuidString, title: "Blocked fixture", source: .bookOrbit, mediaType: .ebook)
        profile.session.pendingSync.enqueue(entry(id: book.stableId, updatedAt: 10))
        profile.session.pendingSync.suspend(stableId: book.stableId, validationFailureMessage: "Reading position could not sync")
        let restored = PendingSyncQueueStore(defaults: profile.defaults)
        let flusher = PendingSyncQueueFlusher(store: restored, transport: PendingSyncTransportStub())
        let coordinator = SyncCoordinator(
            providerResolver: PendingSyncProviderResolverStub(),
            pendingSyncFlusher: flusher,
            recentlyPlayedSync: PendingSyncRecentlyPlayedStub(),
            profileSession: profile.session
        )
        let events = coordinator.subscribe(book: book)
        var iterator = events.makeAsyncIterator()
        let event = try #require(await iterator.next())

        if case .pushFailed(let bookId, let message, let retryable) = event {
            #expect(bookId == book.stableId)
            #expect(message == flusher.validationFailure(for: book.stableId))
            #expect(!retryable)
        } else {
            Issue.record("Expected the persisted validation error")
        }
        await coordinator.retire()
        await profile.tearDown()
    }

    private func entry(id: String, updatedAt: TimeInterval) -> PendingServerSync {
        PendingServerSync(
            stableId: id,
            sourceRaw: Book.BookSource.local.rawValue,
            backendId: nil,
            serverItemId: "server-\(id)",
            position: 10,
            duration: 100,
            updatedAt: updatedAt
        )
    }

    private func makeStore() -> (
        store: PendingSyncQueueStore,
        defaults: UserDefaults,
        suiteName: String,
        storageKey: String
    ) {
        let suiteName = "PendingSyncQueueFlusherTests.\(UUID().uuidString)"
        let storageKey = "queue"
        let defaults = UserDefaults(suiteName: suiteName)!
        defaults.removePersistentDomain(forName: suiteName)
        return (
            PendingSyncQueueStore(defaults: defaults, storageKey: storageKey),
            defaults,
            suiteName,
            storageKey
        )
    }
}
