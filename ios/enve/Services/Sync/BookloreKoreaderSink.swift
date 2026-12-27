import CryptoKit
import Foundation
import Logging

#if canImport(UIKit)
import UIKit
#endif

struct BookloreKoreaderCredentials: Codable, Equatable {
    var username: String
    var passwordMD5: String
    var enabled: Bool = false
    var syncWithBookloreReader: Bool = false

    var isActive: Bool { enabled && !username.isEmpty && !passwordMD5.isEmpty }

    func matches(_ config: KOReaderConfig, server: URL) -> Bool {
        guard isActive, config.isConfigured, username == config.username, passwordMD5 == config.passwordHash,
            let endpoint = config.baseURL else { return false }
        return endpoint == server.appendingPathComponent("api/koreader")
    }

    static func draft(username: String, password: String, saved: Self?) -> Self? {
        let name = username.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { return nil }
        let hash: String
        if password.isEmpty {
            guard let saved, saved.username == name, !saved.passwordMD5.isEmpty else { return nil }
            hash = saved.passwordMD5
        } else {
            hash = BookloreKoreaderSink.md5Hex(password)
        }
        return Self(username: name, passwordMD5: hash, enabled: true,
            syncWithBookloreReader: saved?.syncWithBookloreReader ?? false)
    }
}

@MainActor
final class BookloreKoreaderSink {

    private var credentialsCache: [UUID: BookloreKoreaderCredentials] = [:]
    private var documentHashCache: [String: String] = [:]
    private var documentHashFingerprint: [String: String] = [:]
    private let providerConnections: any ProviderConnectionAccessing

    private let session: URLSession
    private unowned let profileSession: ProfileSession

    init(
        providerConnections: any ProviderConnectionAccessing,
        profileSession: ProfileSession,
        configuration: URLSessionConfiguration = .default
    ) {
        self.profileSession = profileSession
        self.providerConnections = providerConnections
        configuration.timeoutIntervalForRequest = 20
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        self.session = URLSession(configuration: configuration)
    }

    func retire() { session.invalidateAndCancel() }

    func credentials(for providerId: UUID) -> BookloreKoreaderCredentials? {
        if let cached = credentialsCache[providerId] { return cached }
        guard profileSession.defaults.object(forKey: storageKey("enabled", providerId: providerId)) != nil,
            let username = profileSession.legacyKeychain.get(storageKey("username", providerId: providerId)),
            !username.isEmpty,
            let hash = profileSession.legacyKeychain.get(storageKey("passwordMD5", providerId: providerId)),
            !hash.isEmpty
        else { return nil }
        let saved = BookloreKoreaderCredentials(
            username: username, passwordMD5: hash,
            enabled: profileSession.defaults.bool(forKey: storageKey("enabled", providerId: providerId)),
            syncWithBookloreReader: profileSession.defaults.bool(forKey: storageKey("syncWithReader", providerId: providerId))
        )
        credentialsCache[providerId] = saved
        return saved
    }

    func setCredentials(_ creds: BookloreKoreaderCredentials, for providerId: UUID) {
        credentialsCache[providerId] = creds
        persistCredentials(creds, for: providerId)
    }

    func testAuth(_ creds: BookloreKoreaderCredentials, baseURL: URL) async throws -> Bool {
        guard creds.isActive else { return false }
        var req = URLRequest(url: baseURL.appendingPathComponent("api/koreader/users/auth"))
        req.httpMethod = "GET"
        addKoreaderHeaders(&req, creds: creds)
        let (data, response) = try await session.data(for: req)
        guard let http = response as? HTTPURLResponse,
            KOReaderResponseClass(statusCode: http.statusCode) == .success else { return false }
        if data.isEmpty { return true }
        struct Account: Decodable { let username: String }
        return try JSONDecoder().decode(Account.self, from: data).username == creds.username
    }

    func alsoConfigured(in config: KOReaderConfig, for book: Book) -> Bool {
        guard config.isConfigured, let provider = providerConnections.provider(for: book) as? BookloreProvider,
            let server = buildBaseURL(from: provider.connection),
            let saved = credentials(for: provider.connection.id) else { return false }
        return saved.matches(config, server: server)
    }

    func pullBeforeOpening(_ book: Book) async -> KOReaderProgress? {
        guard let provider = providerConnections.provider(for: book) as? BookloreProvider,
            credentials(for: provider.connection.id)?.isActive == true,
            let url = profileSession.ebookChapters.resolvedFileURL(for: book) else { return nil }
        let edits = profileSession.pendingBookEdits
        let generation = edits.resetGeneration
        guard !edits.hasGrimmoryReset(for: book, connection: provider.connection),
            let remote = await pull(book: book, provider: provider, epubFileURL: url),
            !edits.hasGrimmoryReset(for: book, connection: provider.connection, since: generation),
            let timestamp = remote.timestamp, timestamp >= floor(book.lastUpdate.timeIntervalSince1970)
        else { return nil }
        return remote
    }

    func push(
        book: Book,
        locatorJSON: String?,
        progress: Double,
        provider: BookloreProvider,
        epubFileURL: URL?
    ) async {
        let providerId = provider.connection.id
        let diagnosticID = DiagnosticLogSanitizer.identifier(for: book.stableId)
        guard let creds = credentials(for: providerId), creds.isActive else { return }
        guard let baseURL = buildBaseURL(from: provider.connection) else { return }

        guard let hash = await resolveDocumentHash(for: book, epubFileURL: epubFileURL) else {
            AppLogger.sync.debug("[BookloreKOReader] No document hash bookDiagnosticID=\(diagnosticID)")
            return
        }

        let xpointerProgress: String
        if let locJSON = locatorJSON, !locJSON.isEmpty, let epubURL = epubFileURL {
            if let xptr = await KOReaderXPointerConverter.xpointer(forLocatorJSON: locJSON, epubFileURL: epubURL) {
                xpointerProgress = xptr
            } else {
                xpointerProgress = String(format: "%.6f", progress)
            }
        } else {
            xpointerProgress = String(format: "%.6f", progress)
        }

        let body: [String: Any] = [
            "document": hash,
            "progress": xpointerProgress,
            "percentage": min(max(progress, 0), 1),
            "device": deviceName(),
            "device_id": deviceId(),
            "timestamp": Int(Date().timeIntervalSince1970),
        ]

        guard let payload = try? JSONSerialization.data(withJSONObject: body) else { return }
        guard !Task.isCancelled, credentials(for: providerId) == creds else { return }
        var req = URLRequest(url: baseURL.appendingPathComponent("api/koreader/syncs/progress"))
        req.httpMethod = "PUT"
        req.httpBody = payload
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        addKoreaderHeaders(&req, creds: creds)

        do {
            let (_, response) = try await session.data(for: req)
            let status = (response as? HTTPURLResponse)?.statusCode ?? -1
            if KOReaderResponseClass(statusCode: status) == .success {
                AppLogger.sync.debug("[BookloreKOReader] Pushed xpointer bookDiagnosticID=\(diagnosticID)")
            } else {
                AppLogger.sync.error("[BookloreKOReader] Push returned HTTP \(status) bookDiagnosticID=\(diagnosticID)")
            }
        } catch {
            AppLogger.sync.error("[BookloreKOReader] Push failed bookDiagnosticID=\(diagnosticID)")
        }
    }

    func pull(book: Book, provider: BookloreProvider, epubFileURL: URL?) async -> KOReaderProgress? {
        let providerId = provider.connection.id
        let diagnosticID = DiagnosticLogSanitizer.identifier(for: book.stableId)
        guard let creds = credentials(for: providerId), creds.isActive else { return nil }
        guard let baseURL = buildBaseURL(from: provider.connection) else { return nil }
        guard let hash = await resolveDocumentHash(for: book, epubFileURL: epubFileURL) else { return nil }

        var req = URLRequest(url: baseURL.appendingPathComponent("api/koreader/syncs/progress/\(hash)"))
        req.httpMethod = "GET"
        addKoreaderHeaders(&req, creds: creds)

        let data: Data
        let response: URLResponse
        do {
            (data, response) = try await session.data(for: req)
        } catch {
            if !Task.isCancelled { AppLogger.sync.warning("[KOReader] pull network error bookDiagnosticID=\(diagnosticID)") }
            return nil
        }
        guard let http = response as? HTTPURLResponse else { return nil }
        switch KOReaderResponseClass(statusCode: http.statusCode) {
        case .success:
            break
        case .unauthorized:
            AppLogger.sync.error("[KOReader] auth failed (\(http.statusCode)) - check credentials")
            return nil
        case .failure:
            guard http.statusCode != 404 else { return nil }
            AppLogger.sync.warning("[KOReader] unexpected status \(http.statusCode) bookDiagnosticID=\(diagnosticID)")
            return nil
        }
        // A 204 or an empty 200 body means the server has no stored progress for this document.
        guard http.statusCode != 204, !data.isEmpty else { return nil }

        guard let remote = try? JSONDecoder().decode(KOReaderProgress.self, from: data),
            remote.document == hash, !remote.progress.isEmpty, (0...1).contains(remote.percentage),
            credentials(for: providerId) == creds, !Task.isCancelled
        else { return nil }
        return remote
    }

    func resolveDocumentHash(for book: Book, epubFileURL: URL?) async -> String? {
        let bookId = book.stableId
        guard let fileURL = epubFileURL ?? findLocalEpubURL(for: book) else { return nil }
        let fingerprint = fileFingerprint(at: fileURL)

        if let cached = documentHashCache[bookId],
            let cachedFingerprint = documentHashFingerprint[bookId],
            cachedFingerprint == fingerprint
        {
            return cached
        }

        guard let hash = await KOReaderSyncService.computePartialMD5(fileURL: fileURL) else { return nil }
        documentHashCache[bookId] = hash
        if let fingerprint { documentHashFingerprint[bookId] = fingerprint }
        return hash
    }

    private func fileFingerprint(at url: URL) -> String? {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: url.path) else { return nil }
        let size = (attrs[.size] as? NSNumber)?.intValue ?? -1
        let mtime = (attrs[.modificationDate] as? Date)?.timeIntervalSince1970 ?? 0
        return "\(size):\(mtime)"
    }

    private func findLocalEpubURL(for book: Book) -> URL? {
        profileSession.ebookChapters.resolvedFileURL(for: book)
    }

    private func addKoreaderHeaders(_ req: inout URLRequest, creds: BookloreKoreaderCredentials) {
        req.setValue(creds.username, forHTTPHeaderField: "x-auth-user")
        req.setValue(creds.passwordMD5, forHTTPHeaderField: "x-auth-key")
        req.setValue("application/vnd.koreader.v1+json", forHTTPHeaderField: "Accept")
    }

    private func buildBaseURL(from connection: ServerConnection) -> URL? {
        var str = connection.url.trimmingCharacters(in: .whitespacesAndNewlines)
        if str.hasSuffix("/") { str.removeLast() }

        if !str.hasPrefix("http") { str = "http://\(str)" }
        return URL(string: str)
    }

    private func deviceName() -> String {
        #if canImport(UIKit)
        return UIDevice.current.name
        #else
        return "Enve"
        #endif
    }

    private func deviceId() -> String {
        profileSession.storageService.loadDeviceUUID()
    }

    private func storageKey(_ field: String, providerId: UUID) -> String {
        "enve.booklore.koreader.\(field).\(providerId.uuidString)"
    }

    private func persistCredentials(_ creds: BookloreKoreaderCredentials, for providerId: UUID) {
        if !creds.username.isEmpty {
            profileSession.legacyKeychain.set(creds.username, key: storageKey("username", providerId: providerId))
        }
        if !creds.passwordMD5.isEmpty {
            profileSession.legacyKeychain.set(creds.passwordMD5, key: storageKey("passwordMD5", providerId: providerId))
        }
        profileSession.defaults.set(creds.enabled, forKey: storageKey("enabled", providerId: providerId))
        profileSession.defaults.set(creds.syncWithBookloreReader, forKey: storageKey("syncWithReader", providerId: providerId))
    }
}

extension BookloreKoreaderSink {
    nonisolated static func md5Hex(_ string: String) -> String {
        let data = Data(string.utf8)
        let digest = Insecure.MD5.hash(data: data)
        return digest.map { String(format: "%02x", $0) }.joined()
    }
}

extension BookloreKoreaderSink: SyncSink {
    var id: String { "booklore.koreader" }
    var displayName: String { "KOReader (Booklore)" }

    func isApplicable(to book: Book, domain: ProgressSyncDomain) -> Bool {
        guard domain.usesEbookProgress else { return false }
        guard let provider = providerConnections.provider(for: book) as? BookloreProvider else { return false }
        return credentials(for: provider.connection.id)?.isActive == true
    }

    func pull(book: Book, domain: ProgressSyncDomain) async -> SyncSnapshot? {
        guard domain.usesEbookProgress else { return nil }
        guard let provider = providerConnections.provider(for: book) as? BookloreProvider else { return nil }
        let epubURL = profileSession.ebookChapters.resolvedFileURL(for: book)
        guard let raw = await pull(book: book, provider: provider, epubFileURL: epubURL) else { return nil }
        let sourceName = provider.connection.name.isEmpty ? provider.connection.type.rawValue : provider.connection.name
        return SyncSnapshot(
            progress: raw.percentage,
            positionSeconds: 0,
            locator: Double(raw.progress) == nil ? raw.progress : nil,
            lastUpdate: raw.timestamp.map(Date.init(timeIntervalSince1970:)) ?? Date(),
            isFinished: false,
            source: "KOReader@\(sourceName)"
        )
    }

    func push(_ update: ProgressUpdate) async throws {
        guard let provider = providerConnections.provider(for: update.book) as? BookloreProvider else { return }
        let epubURL = profileSession.ebookChapters.resolvedFileURL(for: update.book)
        await push(
            book: update.book,
            locatorJSON: update.locator,
            progress: update.progress,
            provider: provider,
            epubFileURL: epubURL
        )
    }
}
