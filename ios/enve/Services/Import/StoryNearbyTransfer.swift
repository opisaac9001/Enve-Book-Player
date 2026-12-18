#if os(iOS)
import CryptoKit
import Foundation
import Network
import Observation

nonisolated struct StoryNearbyCode: Equatable, Sendable {
    let host: String
    let port: UInt16
    let key: Data

    var text: String { "enve-stories:1:\(host):\(port):\(StoryNearbyWire.base64URL(key))" }

    init?(host: String, port: UInt16, key: Data) {
        guard SettingsTransferCode.isLocalAddress(host), port != 0, key.count == 32 else { return nil }
        self.host = host
        self.port = port
        self.key = key
    }

    init?(text: String) {
        let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard value.utf8.count <= 128 else { return nil }
        let fields = value.split(separator: ":", omittingEmptySubsequences: false)
        guard fields.count == 5, fields[0] == "enve-stories", fields[1] == "1",
              fields[3].allSatisfy(\.isASCII), let port = UInt16(fields[3]), String(port) == fields[3],
              let key = StoryNearbyWire.base64URL(decoding: String(fields[4]))
        else { return nil }
        self.init(host: String(fields[2]), port: port, key: key)
    }
}

nonisolated enum StoryNearbyError: LocalizedError, Equatable {
    case noWiFi, invalidCode, connection, mismatch, empty

    var errorDescription: String? {
        switch self {
        case .noWiFi: "Connect both devices to the same Wi-Fi network and try again."
        case .invalidCode: "Scan a fresh Enve story transfer code."
        case .connection: "The connection was interrupted. Keep both devices on the same Wi-Fi network and try again."
        case .mismatch: "The received library didn't match what was sent. Try the transfer again."
        case .empty: "Choose at least one story to send."
        }
    }
}

nonisolated enum StoryNearbyWire {
    static let chunkSize = 262_144
    static let maxTotal = 96 * 1024 * 1024
    static let idleTimeout: Duration = .seconds(15)
    static let waitingTimeout: Duration = .seconds(180)
    static let acknowledgement = Data("OK".utf8)
    static let overhead = 12 + 16
    private static let urlAlphabet = Set("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".utf8)

    static func base64URL(_ data: Data) -> String {
        data.base64EncodedString().replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }

    static func base64URL(decoding text: String) -> Data? {
        guard text.utf8.count == 43, text.utf8.allSatisfy(urlAlphabet.contains) else { return nil }
        let standard = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/") + "="
        guard let key = Data(base64Encoded: standard), key.count == 32, base64URL(key) == text else { return nil }
        return key
    }

    static func randomBytes(_ bits: SymmetricKeySize) -> Data {
        SymmetricKey(size: bits).withUnsafeBytes { Data($0) }
    }

    static func proof(key: Data, challenge: Data) -> Data {
        Data(HMAC<SHA256>.authenticationCode(for: challenge, using: SymmetricKey(data: key)))
    }

    static func verify(_ mac: Data, key: Data, challenge: Data) -> Bool {
        mac.count == 32 && HMAC<SHA256>.isValidAuthenticationCode(mac, authenticating: challenge, using: SymmetricKey(data: key))
    }

    static func encode(_ value: UInt64) -> Data {
        withUnsafeBytes(of: value.bigEndian) { Data($0) }
    }

    static func decode(_ bytes: Data) -> UInt64 {
        bytes.reduce(0) { ($0 << 8) | UInt64($1) }
    }

    static func aad(digest: Data, total: Int, offset: Int) -> Data {
        digest + encode(UInt64(total)) + encode(UInt64(offset))
    }

    static func chunkLength(total: Int, offset: Int) -> Int {
        min(chunkSize, total - offset)
    }

    static func isValidResume(_ offset: UInt64, total: Int) -> Bool {
        offset <= UInt64(total) && offset % UInt64(chunkSize) == 0
    }

    static func seal(_ plaintext: Data, key: Data, digest: Data, total: Int, offset: Int,
                     nonce: AES.GCM.Nonce = AES.GCM.Nonce()) throws -> Data {
        let box = try AES.GCM.seal(plaintext, using: SymmetricKey(data: key), nonce: nonce,
                                   authenticating: aad(digest: digest, total: total, offset: offset))
        guard let combined = box.combined else { throw StoryNearbyError.connection }
        return combined
    }

    static func open(_ wire: Data, key: Data, digest: Data, total: Int, offset: Int) throws -> Data {
        do {
            let box = try AES.GCM.SealedBox(combined: wire)
            return try AES.GCM.open(box, using: SymmetricKey(data: key),
                                    authenticating: aad(digest: digest, total: total, offset: offset))
        } catch {
            throw StoryNearbyError.connection
        }
    }

    static func send(_ data: Data, on connection: NWConnection) async throws {
        let watchdog = idleWatchdog(connection)
        defer { watchdog.cancel() }
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, any Error>) in
            connection.send(content: data, completion: .contentProcessed { error in
                if error != nil { continuation.resume(throwing: StoryNearbyError.connection) }
                else { continuation.resume() }
            })
        }
    }

    static func read(_ count: Int, from connection: NWConnection) async throws -> Data {
        var result = Data(capacity: count)
        while result.count < count {
            let next = min(count - result.count, 64 * 1024)
            let watchdog = idleWatchdog(connection)
            defer { watchdog.cancel() }
            let data = try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Data, any Error>) in
                connection.receive(minimumIncompleteLength: 1, maximumLength: next) { bytes, _, _, error in
                    if error == nil, let bytes, !bytes.isEmpty { continuation.resume(returning: bytes) }
                    else { continuation.resume(throwing: StoryNearbyError.connection) }
                }
            }
            result.append(data)
        }
        return result
    }

    private static func idleWatchdog(_ connection: NWConnection) -> Task<Void, Never> {
        Task {
            try? await Task.sleep(for: idleTimeout)
            if !Task.isCancelled { connection.cancel() }
        }
    }
}

nonisolated enum StoryNearbySelection {
    static func hasNotes(_ story: PortableStory) -> Bool {
        story.marks.contains(where: isNote)
    }

    static func payload(from archive: StoryArchive, books ids: Set<String>, includeNotes: Bool) throws -> Data {
        var result = archive
        result.rules = []
        result.deletions = []
        result.books = archive.books.filter { ids.contains($0.id) }
        guard !result.books.isEmpty else { throw StoryNearbyError.empty }
        if !includeNotes {
            for index in result.books.indices { result.books[index].marks.removeAll(where: isNote) }
        }
        return try StoryArchiveCodec.encode(result)
    }

    private static func isNote(_ mark: StoryMark) -> Bool {
        mark.kind == "note" || !mark.note.isEmpty
    }
}

nonisolated struct StoryNearbyPartial: Sendable, Equatable {
    var digest = Data()
    var total = 0
    var data = Data()
}

nonisolated enum StoryNearbyClient {
    @concurrent
    static func receive(host: String, port: UInt16, key: Data, partial: inout StoryNearbyPartial,
                        progress: @escaping @Sendable (Double) -> Void) async throws -> Data {
        guard let endpointPort = NWEndpoint.Port(rawValue: port) else { throw StoryNearbyError.invalidCode }
        let connection = NWConnection(host: NWEndpoint.Host(host), port: endpointPort, using: .tcp)
        defer { connection.cancel() }
        return try await withTaskCancellationHandler {
            connection.start(queue: .global(qos: .userInitiated))
            let challenge = try await StoryNearbyWire.read(16, from: connection)
            try await StoryNearbyWire.send(StoryNearbyWire.proof(key: key, challenge: challenge), on: connection)
            let header = try await StoryNearbyWire.read(40, from: connection)
            let size = StoryNearbyWire.decode(header.prefix(8))
            guard (1...UInt64(StoryNearbyWire.maxTotal)).contains(size) else { throw StoryNearbyError.connection }
            let total = Int(size)
            let digest = Data(header.suffix(32))
            if partial.digest != digest || partial.total != total || partial.data.count % StoryNearbyWire.chunkSize != 0 {
                partial = StoryNearbyPartial(digest: digest, total: total, data: Data(capacity: total))
            }
            try await StoryNearbyWire.send(StoryNearbyWire.encode(UInt64(partial.data.count)), on: connection)
            progress(Double(partial.data.count) / Double(total))
            while partial.data.count < total {
                try Task.checkCancellation()
                let offset = partial.data.count
                let length = StoryNearbyWire.chunkLength(total: total, offset: offset)
                let wire = try await StoryNearbyWire.read(length + StoryNearbyWire.overhead, from: connection)
                let chunk = try StoryNearbyWire.open(wire, key: key, digest: digest, total: total, offset: offset)
                guard chunk.count == length else { throw StoryNearbyError.connection }
                partial.data.append(chunk)
                progress(Double(partial.data.count) / Double(total))
            }
            guard Data(SHA256.hash(data: partial.data)) == digest else {
                partial = StoryNearbyPartial()
                throw StoryNearbyError.mismatch
            }
            try await StoryNearbyWire.send(StoryNearbyWire.acknowledgement, on: connection)
            return partial.data
        } onCancel: {
            connection.cancel()
        }
    }
}

@MainActor
@Observable
final class StoryNearbyDownload {
    let code: StoryNearbyCode
    private(set) var progress = 0.0
    private var partial = StoryNearbyPartial()

    init(code: StoryNearbyCode) {
        self.code = code
    }

    func receive() async throws -> Data {
        var attempt = 0
        while true {
            var current = partial
            do {
                let data = try await StoryNearbyClient.receive(
                    host: code.host, port: code.port, key: code.key, partial: &current
                ) { [weak self] value in
                    Task { @MainActor in
                        guard let self else { return }
                        self.progress = max(self.progress, value)
                    }
                }
                partial = StoryNearbyPartial()
                progress = 1
                return data
            } catch {
                partial = current
                attempt += 1
                guard error as? StoryNearbyError == .connection, attempt < 3 else { throw error }
                try await Task.sleep(for: .seconds(1))
            }
        }
    }
}

@MainActor
@Observable
final class StoryNearbyOffer {
    enum Status: Equatable { case waiting, sending(Double), sent, ended }

    let key: Data
    private let listener: NWListener
    private let host: String
    private let payload: Data
    private let digest: Data
    private var peer: NWConnection?
    private var handshakes: [ObjectIdentifier: NWConnection] = [:]
    private var expiry: Task<Void, Never>?
    private var expired = false
    private var readiness: CheckedContinuation<Void, any Error>?
    private(set) var status = Status.waiting

    var port: UInt16? { listener.port?.rawValue }

    var code: StoryNearbyCode? {
        guard status != .sent, status != .ended, let port else { return nil }
        return StoryNearbyCode(host: host, port: port, key: key)
    }

    private init(host: String, key: Data, payload: Data, digest: Data) throws {
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = .hostPort(host: NWEndpoint.Host(host), port: .any)
        listener = try NWListener(using: parameters, on: .any)
        self.host = host
        self.key = key
        self.payload = payload
        self.digest = digest
    }

    static func start(payload: Data, host: String? = SettingsQRTransferOffer.wifiAddress(),
                      key: Data = StoryNearbyWire.randomBytes(.bits256)) async throws -> StoryNearbyOffer {
        guard (1...StoryNearbyWire.maxTotal).contains(payload.count) else { throw StoryTransferError.oversized }
        guard let host else { throw StoryNearbyError.noWiFi }
        let digest = await Task.detached(priority: .userInitiated) { Data(SHA256.hash(data: payload)) }.value
        try Task.checkCancellation()
        let offer = try StoryNearbyOffer(host: host, key: key, payload: payload, digest: digest)
        try await withTaskCancellationHandler {
            try await offer.startListening()
        } onCancel: {
            Task { @MainActor in offer.close() }
        }
        try Task.checkCancellation()
        return offer
    }

    private func startListening() async throws {
        listener.stateUpdateHandler = { [weak self] state in
            Task { @MainActor in
                guard let self else { return }
                switch state {
                case .ready:
                    self.readiness?.resume()
                    self.readiness = nil
                case .failed, .cancelled:
                    self.close()
                default:
                    break
                }
            }
        }
        listener.newConnectionHandler = { [weak self] connection in
            Task { @MainActor in
                guard let self else { connection.cancel(); return }
                self.accept(connection)
            }
        }
        expiry = Task { [weak self] in
            do {
                try await Task.sleep(for: StoryNearbyWire.waitingTimeout)
                self?.expire()
            } catch {}
        }
        try await withCheckedThrowingContinuation { continuation in
            readiness = continuation
            listener.start(queue: .main)
        }
    }

    func close() {
        expiry?.cancel()
        expiry = nil
        if status != .sent { status = .ended }
        listener.cancel()
        peer?.cancel()
        peer = nil
        handshakes.values.forEach { $0.cancel() }
        handshakes = [:]
        readiness?.resume(throwing: StoryNearbyError.connection)
        readiness = nil
    }

    private var isOpen: Bool { status != .sent && status != .ended }

    private func expire() {
        expired = true
        if peer == nil { close() }
    }

    private func accept(_ connection: NWConnection) {
        let id = ObjectIdentifier(connection)
        guard isOpen, handshakes.count < 4 else { connection.cancel(); return }
        handshakes[id] = connection
        connection.start(queue: .main)
        Task { [weak self] in
            guard let self else { connection.cancel(); return }
            await self.serve(connection)
            connection.cancel()
            self.handshakes[id] = nil
            if self.peer === connection {
                self.peer = nil
                guard self.isOpen else { return }
                if self.expired { self.close() } else { self.status = .waiting }
            }
        }
    }

    private func serve(_ connection: NWConnection) async {
        do {
            let challenge = StoryNearbyWire.randomBytes(.bits128)
            try await StoryNearbyWire.send(challenge, on: connection)
            let proof = try await StoryNearbyWire.read(32, from: connection)
            guard StoryNearbyWire.verify(proof, key: key, challenge: challenge), isOpen, peer == nil else { return }
            handshakes[ObjectIdentifier(connection)] = nil
            peer = connection
            let total = payload.count
            try await StoryNearbyWire.send(StoryNearbyWire.encode(UInt64(total)) + digest, on: connection)
            let resume = StoryNearbyWire.decode(try await StoryNearbyWire.read(8, from: connection))
            guard StoryNearbyWire.isValidResume(resume, total: total) else { return }
            var offset = Int(resume)
            status = .sending(Double(offset) / Double(total))
            while offset < total {
                guard peer === connection else { return }
                let length = StoryNearbyWire.chunkLength(total: total, offset: offset)
                let wire = try StoryNearbyWire.seal(payload.subdata(in: offset..<(offset + length)),
                                                    key: key, digest: digest, total: total, offset: offset)
                try await StoryNearbyWire.send(wire, on: connection)
                offset += length
                status = .sending(Double(offset) / Double(total))
            }
            guard try await StoryNearbyWire.read(2, from: connection) == StoryNearbyWire.acknowledgement,
                  peer === connection else { return }
            status = .sent
            close()
        } catch {}
    }
}
#endif
