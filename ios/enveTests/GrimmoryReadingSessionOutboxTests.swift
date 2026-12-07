import Foundation
import Testing

@testable import enve

@MainActor
struct GrimmoryReadingSessionOutboxTests {
    @Test func eventIsPersistedBeforeTheUploadRequest() async throws {
        let fixture = Fixture()
        defer { fixture.tearDown() }
        let endpoint = FakeEndpoint()
        var persistedDuringUpload: [GrimmoryReadingSessionEvent] = []
        endpoint.onUpload = { persistedDuringUpload = fixture.relaunched(endpoint: endpoint).events }
        let outbox = fixture.outbox(endpoint: endpoint)
        let event = fixture.event()

        outbox.enqueue(event)
        await outbox.flush()

        #expect(persistedDuringUpload.map(\.id) == [event.id])
        #expect(persistedDuringUpload.first?.deliveryUncertain == true)
        #expect(endpoint.uploaded == [event.session])
        #expect(outbox.events.isEmpty)
        #expect(fixture.relaunched(endpoint: endpoint).events.isEmpty)
    }

    @Test func offlineEventReplaysAfterRelaunchWithOriginalWindow() async throws {
        let fixture = Fixture()
        defer { fixture.tearDown() }
        let offline = FakeEndpoint()
        offline.uploadErrors = [URLError(.notConnectedToInternet)]
        let event = fixture.event(start: Date(timeIntervalSince1970: 1_700_000_000))
        let first = fixture.outbox(endpoint: offline)
        first.enqueue(event)
        await first.flush()
        #expect(first.events.first?.nextAttemptAt == .distantPast)

        fixture.clock = Date(timeIntervalSince1970: 1_800_000_000)
        let online = FakeEndpoint()
        let relaunched = fixture.relaunched(endpoint: online)
        await relaunched.flush()

        #expect(online.uploaded.count == 1)
        #expect(online.uploaded.first?.startTime == Date(timeIntervalSince1970: 1_700_000_000))
        #expect(online.uploaded.first?.endTime == Date(timeIntervalSince1970: 1_700_000_600))
        #expect(online.uploaded.first?.durationSeconds == 420)
        #expect(relaunched.events.isEmpty)
    }

    @Test func onlyTheSentEventIsDeleted() async throws {
        let fixture = Fixture()
        defer { fixture.tearDown() }
        let reachable = FakeEndpoint()
        let unreachable = FakeEndpoint()
        unreachable.uploadErrors = [URLError(.cannotConnectToHost)]
        let otherConnection = UUID()
        let outbox = GrimmoryReadingSessionOutbox(
            fileURL: fixture.fileURL,
            resolveEndpoint: { $0 == otherConnection ? .available(unreachable) : .available(reachable) },
            isEnabled: { true },
            now: { fixture.clock }
        )
        let sent = fixture.event()
        let kept = fixture.event(connectionId: otherConnection, start: Date(timeIntervalSince1970: 2_000))

        outbox.enqueue(sent)
        outbox.enqueue(kept)
        await outbox.flush()

        #expect(outbox.events.map(\.id) == [kept.id])
        #expect(fixture.relaunched(endpoint: reachable).events.map(\.id) == [kept.id])
    }

    @Test func disabledServerUploadNeitherQueuesNorSends() async throws {
        let fixture = Fixture()
        defer { fixture.tearDown() }
        let endpoint = FakeEndpoint()
        fixture.enabled = false
        let outbox = fixture.outbox(endpoint: endpoint)

        outbox.enqueue(fixture.event())
        #expect(outbox.events.isEmpty)

        fixture.enabled = true
        let event = fixture.event()
        outbox.enqueue(event)
        fixture.enabled = false
        await outbox.flush()

        #expect(endpoint.uploadAttempts == 0)
        #expect(outbox.events.map(\.id) == [event.id])
    }

    @Test func sessionFromAnotherAccountIsDiscardedWithoutUpload() async throws {
        let fixture = Fixture()
        defer { fixture.tearDown() }
        let endpoint = FakeEndpoint()
        endpoint.username = "someone-else"
        let outbox = fixture.outbox(endpoint: endpoint)

        outbox.enqueue(fixture.event(username: "Reader"))
        await outbox.flush()

        #expect(endpoint.uploadAttempts == 0)
        #expect(outbox.events.isEmpty)
    }

    @Test func replacementServerNeverReceivesAnExistingSession() async {
        let fixture = Fixture()
        defer { fixture.tearDown() }
        let endpoint = FakeEndpoint()
        let outbox = fixture.outbox(endpoint: endpoint)
        outbox.enqueue(fixture.event())
        endpoint.readingSessionServerKey = "replacement-server"

        await outbox.flush()

        #expect(endpoint.usernameRequests == 0)
        #expect(endpoint.uploadAttempts == 0)
        #expect(outbox.events.isEmpty)
    }

    @Test func accountIDTakesPrecedenceOverUsername() async {
        let fixture = Fixture()
        defer { fixture.tearDown() }
        let endpoint = FakeEndpoint()
        let outbox = fixture.outbox(endpoint: endpoint)
        outbox.enqueue(fixture.event(accountID: "99"))
        outbox.enqueue(fixture.event(username: nil, accountID: "12", start: Date(timeIntervalSince1970: 5_000)))
        outbox.enqueue(fixture.event(username: nil, start: Date(timeIntervalSince1970: 6_000)))

        await outbox.flush()

        #expect(endpoint.uploaded.map(\.startTime) == [Date(timeIntervalSince1970: 5_000)])
        #expect(outbox.events.isEmpty)
    }

    @Test func sameAccountMatchesCaseInsensitively() async throws {
        let fixture = Fixture()
        defer { fixture.tearDown() }
        let endpoint = FakeEndpoint()
        endpoint.username = "READER"
        let outbox = fixture.outbox(endpoint: endpoint)

        outbox.enqueue(fixture.event(username: "reader"))
        outbox.enqueue(fixture.event(username: "reader", start: Date(timeIntervalSince1970: 5_000)))
        await outbox.flush()

        #expect(endpoint.uploaded.count == 2)
        #expect(endpoint.usernameRequests == 1)
    }

    @Test func removedSourceDiscardsAndUnavailableProviderKeeps() async throws {
        let fixture = Fixture()
        defer { fixture.tearDown() }
        let removedConnection = UUID()
        let outbox = GrimmoryReadingSessionOutbox(
            fileURL: fixture.fileURL,
            resolveEndpoint: { $0 == removedConnection ? .removed : .unavailable },
            isEnabled: { true },
            now: { fixture.clock }
        )
        let kept = fixture.event()

        outbox.enqueue(fixture.event(connectionId: removedConnection))
        outbox.enqueue(kept)
        await outbox.flush()

        #expect(outbox.events.map(\.id) == [kept.id])
        #expect(outbox.events.first?.attempts == 0)
    }

    @Test func legacyTierWaitsWithoutRequests() async throws {
        let fixture = Fixture()
        defer { fixture.tearDown() }
        let endpoint = FakeEndpoint()
        endpoint.acceptsReadingSessions = false
        let outbox = fixture.outbox(endpoint: endpoint)
        let event = fixture.event(username: "reader")

        outbox.enqueue(event)
        await outbox.flush()
        await outbox.flush()

        #expect(endpoint.uploadAttempts == 0)
        #expect(endpoint.usernameRequests == 0)
        #expect(outbox.events.map(\.id) == [event.id])
    }

    @Test func authenticationFailureRetriesOnNextTriggerWithoutBackoff() async throws {
        let fixture = Fixture()
        defer { fixture.tearDown() }
        let endpoint = FakeEndpoint()
        endpoint.uploadErrors = [BookloreReadingSessionClient.HTTPStatusError(statusCode: 401)]
        let outbox = fixture.outbox(endpoint: endpoint)

        outbox.enqueue(fixture.event())
        outbox.enqueue(fixture.event(start: Date(timeIntervalSince1970: 3_000)))
        await outbox.flush()
        #expect(endpoint.uploadAttempts == 1)
        #expect(outbox.events.count == 2)

        await outbox.flush()
        #expect(endpoint.uploaded.count == 2)
        #expect(outbox.events.isEmpty)
    }

    @Test func serverErrorBacksOffAndChecksHistoryBeforeResending() async throws {
        let fixture = Fixture()
        defer { fixture.tearDown() }
        let endpoint = FakeEndpoint()
        endpoint.uploadErrors = [URLError(.timedOut)]
        endpoint.serverHasSession = true
        let outbox = fixture.outbox(endpoint: endpoint)

        outbox.enqueue(fixture.event())
        await outbox.flush()
        let pending = try #require(outbox.events.first)
        #expect(pending.deliveryUncertain)
        #expect(pending.nextAttemptAt > fixture.clock)

        await outbox.flush()
        #expect(endpoint.uploadAttempts == 1)
        #expect(endpoint.containsRequests == 0)

        fixture.clock = pending.nextAttemptAt
        await outbox.flush()
        #expect(endpoint.containsRequests == 1)
        #expect(endpoint.uploadAttempts == 1)
        #expect(outbox.events.isEmpty)
    }

    @Test func uncertainEventMissingFromHistoryIsResent() async throws {
        let fixture = Fixture()
        defer { fixture.tearDown() }
        let endpoint = FakeEndpoint()
        endpoint.uploadErrors = [BookloreReadingSessionClient.HTTPStatusError(statusCode: 502)]
        let outbox = fixture.outbox(endpoint: endpoint)

        outbox.enqueue(fixture.event())
        await outbox.flush()
        fixture.clock = try #require(outbox.events.first).nextAttemptAt
        await outbox.flush()

        #expect(endpoint.containsRequests == 1)
        #expect(endpoint.uploaded.count == 1)
        #expect(outbox.events.isEmpty)
    }

    @Test func permanentRejectionIsDiscarded() async throws {
        let fixture = Fixture()
        defer { fixture.tearDown() }
        let endpoint = FakeEndpoint()
        endpoint.uploadErrors = [
            BookloreReadingSessionClient.HTTPStatusError(statusCode: 404),
            BookloreReadingSessionClient.HTTPStatusError(statusCode: 403),
        ]
        let outbox = fixture.outbox(endpoint: endpoint)

        outbox.enqueue(fixture.event())
        outbox.enqueue(fixture.event(start: Date(timeIntervalSince1970: 4_000)))
        await outbox.flush()

        #expect(endpoint.uploadAttempts == 2)
        #expect(outbox.events.isEmpty)
    }

    @Test func overlappingFlushesSendEachEventOnce() async throws {
        let fixture = Fixture()
        defer { fixture.tearDown() }
        let endpoint = FakeEndpoint()
        let outbox = fixture.outbox(endpoint: endpoint)
        outbox.enqueue(fixture.event())
        outbox.enqueue(fixture.event(start: Date(timeIntervalSince1970: 6_000)))

        async let first: Void = outbox.flush()
        async let second: Void = outbox.flush()
        _ = await (first, second)

        #expect(endpoint.uploadAttempts == 2)
        #expect(outbox.events.isEmpty)
    }

    @Test func eventQueuedDuringAFlushIsSentByThatFlush() async throws {
        let fixture = Fixture()
        defer { fixture.tearDown() }
        let endpoint = FakeEndpoint()
        let outbox = fixture.outbox(endpoint: endpoint)
        let late = fixture.event(start: Date(timeIntervalSince1970: 7_000))
        endpoint.onUpload = { [weak endpoint] in
            guard endpoint?.uploadAttempts == 1 else { return }
            outbox.enqueue(late)
            Task { await outbox.flush() }
        }
        outbox.enqueue(fixture.event())

        await outbox.flush()

        #expect(endpoint.uploaded.map(\.startTime).contains(late.session.startTime))
        #expect(outbox.events.isEmpty)
    }
}

@MainActor
private final class Fixture {
    private let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    var fileURL: URL { directory.appending(path: "pending.json") }
    let connectionId = UUID()
    var clock = Date(timeIntervalSince1970: 10_000)
    var enabled = true

    func tearDown() {
        try? FileManager.default.removeItem(at: directory)
    }

    func outbox(endpoint: FakeEndpoint) -> GrimmoryReadingSessionOutbox {
        GrimmoryReadingSessionOutbox(
            fileURL: fileURL,
            resolveEndpoint: { _ in .available(endpoint) },
            isEnabled: { [unowned self] in enabled },
            now: { [unowned self] in clock }
        )
    }

    func relaunched(endpoint: FakeEndpoint) -> GrimmoryReadingSessionOutbox {
        outbox(endpoint: endpoint)
    }

    func event(
        connectionId: UUID? = nil,
        username: String? = "reader",
        accountID: String? = nil,
        serverKey: String = "fixture-server",
        start: Date = Date(timeIntervalSince1970: 1_000)
    ) -> GrimmoryReadingSessionEvent {
        GrimmoryReadingSessionEvent(
            connectionId: connectionId ?? self.connectionId,
            serverKey: serverKey,
            accountID: accountID,
            username: username,
            bookStableId: "grimmory:42",
            session: GrimmoryEbookReadingSession(
                bookId: 42,
                bookType: "EPUB",
                startTime: start,
                endTime: start.addingTimeInterval(600),
                durationSeconds: 420,
                startProgress: 0.1,
                endProgress: 0.3,
                locator: "{\"locations\":{\"position\":30}}"
            )
        )
    }
}

@MainActor
private final class FakeEndpoint: GrimmoryReadingSessionEndpoint {
    var acceptsReadingSessions = true
    var username = "reader"
    var readingSessionServerKey = "fixture-server"
    var uploadErrors: [Error] = []
    var serverHasSession = false
    var onUpload: (() -> Void)?
    private(set) var uploaded: [GrimmoryEbookReadingSession] = []
    private(set) var uploadAttempts = 0
    private(set) var usernameRequests = 0
    private(set) var containsRequests = 0

    func readingSessionAccount() async throws -> (id: String, username: String) {
        usernameRequests += 1
        return ("12", username)
    }

    func uploadEbookReadingSession(_ session: GrimmoryEbookReadingSession) async throws {
        uploadAttempts += 1
        onUpload?()
        await Task.yield()
        if !uploadErrors.isEmpty { throw uploadErrors.removeFirst() }
        uploaded.append(session)
    }

    func containsEbookReadingSession(_ session: GrimmoryEbookReadingSession) async throws -> Bool {
        containsRequests += 1
        return serverHasSession
    }
}
