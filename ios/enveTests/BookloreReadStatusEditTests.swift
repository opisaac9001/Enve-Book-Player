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
    private func waitUntil(_ condition: () -> Bool) async throws {
        for _ in 0..<150 where !condition() { try await Task.sleep(for: .milliseconds(100)) }
    }

    @Test(.timeLimit(.minutes(1))) func legacyUnreadCannotEraseServerProgress() async throws {
        let server = try ReadStatusServer()
        defer { server.stop() }
        let port = try await server.start()
        let provider = BookloreProvider(connection: ServerConnection(name: "Grimmory", url: "http://127.0.0.1:\(port)", type: .booklore, token: "token"))
        defer { Task { await provider.retire() } }
        var book = Book(id: "124", title: "Book", source: .booklore, mediaType: .ebook, providerId: provider.connection.id, libraryId: "1")
        book.ebookFormat = "epub"

        await #expect(throws: ProviderError.self) {
            try await provider.updateReadStatus(for: book, rawStatus: "UNREAD")
        }
        #expect(server.writes.isEmpty)
        #expect(server.progressByFile == [501: 70])

        try await provider.updateReadStatus(for: book, rawStatus: "READ")
        #expect(server.writes.map(\.path) == ["/api/v1/books/status"])
        #expect(server.writes.last?.body.contains(#""status":"READ""#) == true)
    }

    @Test(.timeLimit(.minutes(1))) func finishSyncsButResetStaysLocal() async throws {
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
        #expect(session.bookEdits.status(for: book, kind: .readStatus) == .localReset)
        await session.bookEdits.flush()
        #expect(server.writes.isEmpty)
        #expect(session.appState.bookInMemory(uniqueId: book.uniqueId)?.serverReadStatus == "UNREAD")

        var resumed = unfinished
        resumed.epubLocator = #"{"locations":{"totalProgression":0.4}}"#
        await session.bookStore.upsertBooks([resumed])
        session.appState.ensureBookInMemory(resumed)
        let finished = engine.toggleFinished(resumed)
        #expect(finished.epubLocator == resumed.epubLocator)
        #expect(finished.canonicalEbookProgress == 0.4)
        #expect(session.appState.bookInMemory(uniqueId: book.uniqueId)?.canonicalEbookProgress == 0.4)
        try await waitUntil { session.bookEdits.pendingEdit(for: book, kind: .readStatus) == nil }
        #expect(server.writes.map(\.path) == ["/api/v1/books/status"])
        #expect(server.writes.last?.body.contains(#""status":"READ""#) == true)

        engine.resetProgressToBeginning(for: finished)
        #expect(session.bookEdits.status(for: finished, kind: .readStatus) == .localReset)
        await session.bookEdits.retry(finished, kind: .readStatus)
        #expect(server.writes.count == 1)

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
        #expect(session.pendingBookEdits.hasGrimmoryReset(for: book, connection: connection))
        #expect(server.writes.isEmpty)

        server.advanceFromOtherDevice()
        server.setUnavailable(false)
        await session.bookEdits.flush(afterReconnect: true)

        #expect(session.bookEdits.status(for: book, kind: .readStatus) == .localReset)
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
        await session.bookEdits.flush()
        #expect(session.bookEdits.status(for: book, kind: .readStatus) == .localReset)
        #expect(session.appState.bookInMemory(uniqueId: book.uniqueId)?.canonicalEbookProgress == 0)
        for _ in 0..<100 {
            if await session.bookStore.book(uniqueId: book.uniqueId)?.canonicalEbookProgress == 0 { break }
            try await Task.sleep(for: .milliseconds(10))
        }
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
        let profile = try SyncTestProfile()
        let session = profile.session
        let connection = ServerConnection(name: "Grimmory", url: "http://127.0.0.1:\(port)", type: .booklore, token: "token", isConnected: true)
        session.providerConnections.connections = [connection]
        if let generated = session.providerConnections[connection.id] { await generated.retire() }
        let provider = BookloreProvider(connection: connection)
        session.providerConnections[connection.id] = provider
        var book = Book(id: "124", title: "Audiobook", source: .booklore, mediaType: .audiobook, providerId: connection.id, libraryId: "1")
        book.duration = 100
        book.currentTime = 70
        session.appState.ensureBookInMemory(book)
        session.engine.library.resetProgressToBeginning(for: book)
        #expect(session.appState.bookInMemory(uniqueId: book.uniqueId)?.currentTime == 0)
        #expect(session.bookEdits.status(for: book, kind: .readStatus) == .localReset)
        await session.bookEdits.flush()
        #expect(server.writes.isEmpty)
        #expect(server.progressByFile == [501: 70])
        await provider.retire()
        await profile.tearDown()
    }

    @Test(.timeLimit(.minutes(1))) func resumedReadingSendsStatusWithoutZeroingProgress() async throws {
        let server = try ReadStatusServer()
        defer { server.stop() }
        let port = try await server.start()
        let provider = BookloreProvider(connection: ServerConnection(name: "Grimmory", url: "http://127.0.0.1:\(port)", type: .booklore, token: "token"))
        defer { Task { await provider.retire() } }
        let book = Book(id: "124", title: "Book", source: .booklore, mediaType: .ebook, providerId: provider.connection.id, libraryId: "1")
        try await provider.updateReadStatus(for: book, rawStatus: "READING")
        #expect(server.writes.map(\.path) == ["/api/v1/books/status"])
        #expect(server.writes.first?.body.contains(#""status":"READING""#) == true)
        #expect(server.progressByFile == [501: 70])
    }
}
