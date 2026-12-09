import Foundation
import Network
import Testing

@testable import enve

nonisolated private struct EbookProgressWrite: Decodable {
    struct File: Decodable {
        let bookFileId: Int
        let progressPercent: Double
        let positionData: String?
    }

    let bookId: Int
    let fileProgress: File
}

nonisolated private final class ReadStatusServer: @unchecked Sendable {
    private let listener: NWListener
    private let queue = DispatchQueue(label: "ReadStatusServer")
    private let lock = NSLock()
    private var started = false
    private var requests: [(method: String, path: String, body: String)] = []
    private var unavailable = false
    private let mixedFormats: Bool
    private let primaryType: String
    private var fileProgress: [Int: Double]
    private var lastReadTime = "2026-01-01T00:00:01Z"
    private var readStatus = "READ"

    func setUnavailable(_ unavailable: Bool) {
        lock.withLock { self.unavailable = unavailable }
    }

    var progressByFile: [Int: Double] { lock.withLock { fileProgress } }

    init(mixedFormats: Bool = false, primaryType: String = "EPUB") throws {
        self.mixedFormats = mixedFormats
        self.primaryType = primaryType
        fileProgress = mixedFormats ? [501: 70, 502: 45, 503: 28] : [501: 70]
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
        listener = try NWListener(using: parameters)
    }

    func advanceFromOtherDevice() {
        lock.withLock {
            fileProgress[501] = 85
        }
    }

    var writes: [(method: String, path: String, body: String)] {
        lock.withLock { requests.filter { $0.method != "GET" } }
    }

    func start() async throws -> UInt16 {
        try await withCheckedThrowingContinuation { continuation in
            listener.stateUpdateHandler = { [weak self] state in
                guard let self else { return }
                let first: Bool = self.lock.withLock {
                    guard !self.started else { return false }
                    switch state {
                    case .ready, .failed: self.started = true; return true
                    default: return false
                    }
                }
                guard first else { return }
                if case .failed(let error) = state {
                    continuation.resume(throwing: error)
                } else if let port = self.listener.port?.rawValue {
                    continuation.resume(returning: port)
                }
            }
            listener.newConnectionHandler = { [weak self] connection in
                guard let self else { return }
                connection.start(queue: self.queue)
                self.receive(connection, buffer: Data())
            }
            listener.start(queue: queue)
        }
    }

    func stop() { listener.cancel() }

    private func receive(_ connection: NWConnection, buffer: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, isComplete, _ in
            guard let self else { return }
            var buffer = buffer
            if let data { buffer.append(data) }
            if let separator = buffer.range(of: Data("\r\n\r\n".utf8)) {
                let head = String(decoding: buffer[..<separator.lowerBound], as: UTF8.self)
                let length = head.split(separator: "\r\n").compactMap { line -> Int? in
                    guard line.lowercased().hasPrefix("content-length:") else { return nil }
                    return Int(line.split(separator: ":", maxSplits: 1).last?.trimmingCharacters(in: .whitespaces) ?? "")
                }.first ?? 0
                let body = buffer[separator.upperBound...]
                if body.count >= length {
                    let parts = (head.split(separator: "\r\n").first ?? "").split(separator: " ")
                    let method = parts.first.map(String.init) ?? "GET"
                    let path = parts.dropFirst().first.map(String.init) ?? "/"
                    let text = String(decoding: body.prefix(length), as: UTF8.self)
                    let (acceptingRequests, answer) = lock.withLock {
                        requests.append((method, path, text))
                        guard !unavailable else { return (false, "[]") }
                        if path == "/api/v1/books/progress",
                            let write = try? JSONDecoder().decode(EbookProgressWrite.self, from: Data(text.utf8))
                        {
                            fileProgress[write.fileProgress.bookFileId] = write.fileProgress.progressPercent
                            lastReadTime = "2026-01-01T00:00:03Z"
                        }
                        if path == "/api/v1/books/status",
                            let body = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any],
                            let status = body["status"] as? String
                        {
                            readStatus = status
                        }
                        let alternatives = mixedFormats
                            ? #"[{"id":502,"bookType":"AUDIOBOOK"},{"id":503,"bookType":"PDF"}]"#
                            : "[]"
                        let progressKey = primaryType == "AUDIOBOOK" ? "audiobookProgress" : "epubProgress"
                        return (true, method == "GET" ? """
                            {"id":124,"readStatus":"\(readStatus)","lastReadTime":"\(lastReadTime)",
                             "primaryFile":{"id":501,"bookType":"\(primaryType)"},"alternativeFormats":\(alternatives),
                             "\(progressKey)":{"percentage":\(fileProgress[501, default: 0])}}
                            """ : "[]")
                    }
                    let status = acceptingRequests ? "200 OK" : "503 Service Unavailable"
                    let response = "HTTP/1.1 \(status)\r\nContent-Type: application/json\r\nContent-Length: \(answer.utf8.count)\r\nConnection: close\r\n\r\n\(answer)"
                    connection.send(content: Data(response.utf8), completion: .contentProcessed { _ in connection.cancel() })
                    return
                }
            }
            if !isComplete { self.receive(connection, buffer: buffer) }
        }
    }
}

@MainActor
@Suite(.serialized)
struct BookloreReadStatusEditTests {
    private let resetThenUnread = [
        "/api/v1/books/progress", "/api/v1/books/reset-progress?type=KOREADER", "/api/v1/books/status",
    ]

    private func waitUntil(_ condition: () -> Bool) async throws {
        for _ in 0..<150 where !condition() { try await Task.sleep(for: .milliseconds(100)) }
    }

    @Test(.timeLimit(.minutes(1))) func unreadClearsSingleEbookAndKOReader() async throws {
        let server = try ReadStatusServer()
        defer { server.stop() }
        let port = try await server.start()
        let provider = BookloreProvider(connection: ServerConnection(name: "Grimmory", url: "http://127.0.0.1:\(port)", type: .booklore, token: "token"))
        defer { Task { await provider.retire() } }
        var book = Book(id: "124", title: "Book", source: .booklore, mediaType: .ebook, providerId: provider.connection.id, libraryId: "1")
        book.ebookFormat = "epub"

        let target = try await provider.prepareReadReset(for: book)
        #expect(try await provider.resetReadStatus(for: book, target: target, isCurrent: { true }, resumedStatus: { nil }))
        let writes = server.writes
        try #require(writes.map(\.path) == resetThenUnread)
        let reset = try JSONDecoder().decode(EbookProgressWrite.self, from: Data(writes[0].body.utf8))
        #expect(reset.bookId == 124)
        #expect(reset.fileProgress.bookFileId == 501)
        #expect(reset.fileProgress.progressPercent == 0)
        #expect(reset.fileProgress.positionData == nil)
        #expect(writes[1].body == "[124]")
        #expect(writes[2].body.contains(#""status":"UNREAD""#))
        #expect(server.progressByFile == [501: 0])

        try await provider.updateReadStatus(for: book, rawStatus: "READ")
        #expect(server.writes.dropFirst(3).map(\.path) == ["/api/v1/books/status"])
        #expect(server.writes.last?.body.contains(#""status":"READ""#) == true)
    }

    @Test(.timeLimit(.minutes(1))) func finishToggleAndResetReachGrimmory() async throws {
        let server = try ReadStatusServer()
        defer { server.stop() }
        let port = try await server.start()
        let profile = try SyncTestProfile()
        let session = profile.session
        session.progress.syncProgressToServer = true
        let connection = ServerConnection(name: "Grimmory", url: "http://127.0.0.1:\(port)", type: .booklore, token: "token", isConnected: true)
        let provider = BookloreProvider(connection: connection)
        session.providerConnections.connections = [connection]
        if let generated = session.providerConnections[connection.id] { await generated.retire() }
        session.providerConnections[connection.id] = provider
        var book = Book(id: "124", title: "Book", source: .booklore, mediaType: .ebook, providerId: connection.id, libraryId: "1")
        book.ebookProgress = 1
        book.isFinished = true
        book.serverReadStatus = "READ"
        await session.bookStore.upsertBooks([book])
        session.appState.ensureBookInMemory(book)
        let engine = LibraryEngine(
            profileSession: session, appState: session.appState, catalog: session.catalog,
            progressStore: session.progress, recovery: session.recovery
        )

        let unfinished = engine.toggleFinished(book)
        try await waitUntil { server.writes.count >= 3 }
        #expect(server.writes.map(\.path) == resetThenUnread)
        #expect(server.writes.last { $0.path == "/api/v1/books/status" }?.body.contains(#""status":"UNREAD""#) == true)
        try await waitUntil { session.bookEdits.pendingEdit(for: book, kind: .readStatus) == nil }
        #expect(session.bookEdits.pendingEdit(for: book, kind: .readStatus) == nil)
        #expect(session.appState.bookInMemory(uniqueId: book.uniqueId)?.serverReadStatus == "UNREAD")

        var resumed = unfinished
        resumed.epubLocator = #"{"locations":{"totalProgression":0.4}}"#
        await session.bookStore.upsertBooks([resumed])
        session.appState.ensureBookInMemory(resumed)
        let finished = engine.toggleFinished(resumed)
        #expect(finished.epubLocator == resumed.epubLocator)
        try await waitUntil { server.writes.count >= 4 }
        #expect(server.writes.map(\.path).dropFirst(3) == ["/api/v1/books/status"])
        #expect(server.writes.last?.body.contains(#""status":"READ""#) == true)

        engine.resetProgressToBeginning(for: book)
        try await waitUntil { server.writes.count >= 7 }
        #expect(Array(server.writes.map(\.path).dropFirst(4)) == resetThenUnread)

        await provider.retire()
        await profile.tearDown()
    }

    @Test(.timeLimit(.minutes(1))) func offlineResetDoesNotEraseAnotherDevicesProgress() async throws {
        let server = try ReadStatusServer()
        defer { server.stop() }
        let port = try await server.start()
        let profile = try SyncTestProfile()
        let session = profile.session
        session.progress.syncProgressToServer = true
        let connection = ServerConnection(name: "Grimmory", url: "http://127.0.0.1:\(port)", type: .booklore, token: "token", isConnected: true)
        session.providerConnections.connections = [connection]
        if let generated = session.providerConnections[connection.id] { await generated.retire() }
        let provider = BookloreProvider(connection: connection)
        session.providerConnections[connection.id] = provider
        var book = Book(id: "124", title: "Book", source: .booklore, mediaType: .ebook, providerId: connection.id, libraryId: "1")
        book.ebookFormat = "epub"
        book.ebookProgress = 0.7
        await session.bookStore.upsertBooks([book])
        session.appState.ensureBookInMemory(book)
        _ = try await provider.fetchEbookProgressState(for: book)
        server.setUnavailable(true)
        let engine = LibraryEngine(
            profileSession: session, appState: session.appState, catalog: session.catalog,
            progressStore: session.progress, recovery: session.recovery
        )

        engine.resetProgressToBeginning(for: book)
        try await waitUntil { session.bookEdits.pendingEdit(for: book, kind: .readStatus)?.lastFailure != nil }
        let reset = try #require(session.bookEdits.pendingEdit(for: book, kind: .readStatus))
        guard case .grimmoryReset(let target) = reset.value else {
            Issue.record("The queued reset did not record a file and server snapshot")
            await profile.tearDown()
            return
        }
        #expect(target?.fileId == 501)
        #expect(server.writes.isEmpty)

        server.advanceFromOtherDevice()
        server.setUnavailable(false)
        await session.bookEdits.flush(afterReconnect: true)

        #expect(session.bookEdits.pendingEdit(for: book, kind: .readStatus)?.lastFailure?.category == .rejected)
        #expect(server.writes.isEmpty)
        #expect(server.progressByFile == [501: 85])
        await provider.retire()
        await profile.tearDown()
    }

    @Test(.timeLimit(.minutes(1))) func mixedFormatResetPreservesAudioLocallyAndOnServer() async throws {
        let server = try ReadStatusServer(mixedFormats: true)
        defer { server.stop() }
        let port = try await server.start()
        let profile = try SyncTestProfile()
        let session = profile.session
        let connection = ServerConnection(name: "Grimmory", url: "http://127.0.0.1:\(port)", type: .booklore, token: "token", isConnected: true)
        session.providerConnections.connections = [connection]
        if let generated = session.providerConnections[connection.id] { await generated.retire() }
        let provider = BookloreProvider(connection: connection)
        session.providerConnections[connection.id] = provider
        var book = Book(id: "124", title: "Mixed book", source: .booklore, mediaType: .ebook, providerId: connection.id, libraryId: "1")
        book.ebookFormat = "epub"
        book.ebookProgress = 0.7
        book.hasAlternateFormat = true
        book.lastUpdate = Date().addingTimeInterval(120)
        var ebooks = [book]
        var audiobook = try #require(provider.makeCompanionAudiobooks(forEbooks: &ebooks).first)
        book = try #require(ebooks.first)
        audiobook.duration = 100
        audiobook.currentTime = 45
        await session.bookStore.upsertBooks([book, audiobook])
        session.appState.ensureBookInMemory(book)
        session.appState.ensureBookInMemory(audiobook)
        let engine = LibraryEngine(
            profileSession: session, appState: session.appState, catalog: session.catalog,
            progressStore: session.progress, recovery: session.recovery
        )

        await engine.markUnread(book)
        try await waitUntil { session.bookEdits.pendingEdit(for: book, kind: .readStatus)?.lastFailure?.category == .rejected }
        #expect(session.bookEdits.pendingEdit(for: book, kind: .readStatus)?.lastFailure?.category == .rejected)
        #expect(session.appState.bookInMemory(uniqueId: book.uniqueId)?.canonicalEbookProgress == 0)
        #expect(await session.bookStore.book(uniqueId: book.uniqueId)?.canonicalEbookProgress == 0)
        #expect(session.appState.bookInMemory(uniqueId: audiobook.uniqueId)?.currentTime == 45)
        #expect(server.writes.isEmpty)
        #expect(server.progressByFile == [501: 70, 502: 45, 503: 28])
        await provider.retire()
        await profile.tearDown()
    }

    @Test(.timeLimit(.minutes(1))) func standaloneAudiobookCanBeReset() async throws {
        let server = try ReadStatusServer(primaryType: "AUDIOBOOK")
        defer { server.stop() }
        let port = try await server.start()
        let provider = BookloreProvider(connection: ServerConnection(name: "Grimmory", url: "http://127.0.0.1:\(port)", type: .booklore, token: "token"))
        defer { Task { await provider.retire() } }
        let book = Book(id: "124", title: "Audiobook", source: .booklore, mediaType: .audiobook, providerId: provider.connection.id, libraryId: "1")
        let target = try await provider.prepareReadReset(for: book)
        #expect(try await provider.resetReadStatus(for: book, target: target, isCurrent: { true }, resumedStatus: { nil }))
        #expect(server.writes.map(\.path) == resetThenUnread)
        #expect(server.progressByFile == [501: 0])
    }

    @Test(.timeLimit(.minutes(1))) func resumedReadingSendsStatusWithoutZeroingProgress() async throws {
        let server = try ReadStatusServer()
        defer { server.stop() }
        let port = try await server.start()
        let provider = BookloreProvider(connection: ServerConnection(name: "Grimmory", url: "http://127.0.0.1:\(port)", type: .booklore, token: "token"))
        defer { Task { await provider.retire() } }
        let book = Book(id: "124", title: "Book", source: .booklore, mediaType: .ebook, providerId: provider.connection.id, libraryId: "1")
        let target = try await provider.prepareReadReset(for: book)
        #expect(try await provider.resetReadStatus(for: book, target: target, isCurrent: { true }, resumedStatus: { .reading }))
        #expect(server.writes.map(\.path) == ["/api/v1/books/status"])
        #expect(server.writes.first?.body.contains(#""status":"READING""#) == true)
        #expect(server.progressByFile == [501: 70])
    }
}
