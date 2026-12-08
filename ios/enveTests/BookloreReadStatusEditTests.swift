import Foundation
import Network
import Testing

@testable import enve

nonisolated private final class ReadStatusServer: @unchecked Sendable {
    private let listener: NWListener
    private let queue = DispatchQueue(label: "ReadStatusServer")
    private let lock = NSLock()
    private var started = false
    private var requests: [(method: String, path: String, body: String)] = []

    init() throws {
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
        listener = try NWListener(using: parameters)
    }

    var writes: [(method: String, path: String, body: String)] {
        lock.withLock { requests.filter { $0.method != "GET" } }
    }

    var statusWrites: [String] {
        writes.map(\.path).filter { $0.hasPrefix("/api/v1/books/reset-progress") || $0 == "/api/v1/books/status" }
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
                    lock.withLock { requests.append((method, path, text)) }
                    let answer = method == "GET" ? #"{"id":124,"readStatus":"READ"}"# : "[]"
                    let response = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: \(answer.utf8.count)\r\nConnection: close\r\n\r\n\(answer)"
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
        "/api/v1/books/reset-progress?type=BOOKLORE", "/api/v1/books/reset-progress?type=KOREADER", "/api/v1/books/status",
    ]

    private func waitUntil(_ condition: () -> Bool) async throws {
        for _ in 0..<150 where !condition() { try await Task.sleep(for: .milliseconds(100)) }
    }

    @Test(.timeLimit(.minutes(1))) func unreadClearsBothProgressRecordsBeforeTheStatus() async throws {
        let server = try ReadStatusServer()
        defer { server.stop() }
        let port = try await server.start()
        let provider = BookloreProvider(connection: ServerConnection(name: "Grimmory", url: "http://127.0.0.1:\(port)", type: .booklore, token: "token"))
        defer { Task { await provider.retire() } }
        let book = Book(id: "124", title: "Book", source: .booklore, mediaType: .ebook, providerId: provider.connection.id, libraryId: "1")

        try await provider.updateReadStatus(for: book, rawStatus: "UNREAD")
        #expect(server.writes.map(\.path) == resetThenUnread)
        #expect(server.writes[0].body == "[124]")
        #expect(server.writes[2].body.contains(#""status":"UNREAD""#))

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
        try await waitUntil { server.statusWrites.count >= 3 }
        #expect(server.statusWrites == resetThenUnread)
        #expect(server.writes.last { $0.path == "/api/v1/books/status" }?.body.contains(#""status":"UNREAD""#) == true)
        try await waitUntil { session.bookEdits.pendingEdit(for: book, kind: .readStatus) == nil }
        #expect(session.bookEdits.pendingEdit(for: book, kind: .readStatus) == nil)
        #expect(session.appState.bookInMemory(uniqueId: book.uniqueId)?.serverReadStatus == "UNREAD")

        _ = engine.toggleFinished(unfinished)
        try await waitUntil { server.statusWrites.count >= 4 }
        #expect(server.statusWrites.dropFirst(3) == ["/api/v1/books/status"])
        #expect(server.writes.last?.body.contains(#""status":"READ""#) == true)

        engine.resetProgressToBeginning(for: book)
        try await waitUntil { server.statusWrites.count >= 7 }
        #expect(Array(server.statusWrites.dropFirst(4)) == resetThenUnread)

        await provider.retire()
        await profile.tearDown()
    }
}
