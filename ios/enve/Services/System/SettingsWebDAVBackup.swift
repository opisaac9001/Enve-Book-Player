import Foundation

#if os(iOS)
import Network
import Security
import UIKit

nonisolated enum SettingsWebDAVBackupError: LocalizedError {
    case ownerOnly
    case notConfigured
    case missingPassphrase
    case unsupportedSource
    case offOrigin
    case redirected
    case authenticationFailed
    case alreadyExists
    case tooLarge
    case server(Int)
    case keychain
    case busy

    var errorDescription: String? {
        switch self {
        case .ownerOnly: return "Only the owner profile can back up to WebDAV."
        case .notConfigured: return "Choose a WebDAV source for backups."
        case .missingPassphrase: return "Set a backup passphrase first."
        case .unsupportedSource: return "That source can't store backups."
        case .offOrigin: return "The server pointed outside the WebDAV source, so Enve stopped."
        case .redirected: return "The server redirected the request, so Enve stopped. Check the WebDAV address."
        case .authenticationFailed: return "The WebDAV source rejected its sign-in. Verify it in Sources."
        case .alreadyExists: return "A backup with that name already exists. Try again in a moment."
        case .tooLarge: return "That file is too large to be an Enve backup."
        case .server(let status): return "The WebDAV server answered with HTTP \(status)."
        case .keychain: return "Enve couldn't use the Keychain for the backup passphrase."
        case .busy: return "A backup is already running."
        }
    }
}

nonisolated struct SettingsWebDAVBackupSchedule {
    static let retryInterval: TimeInterval = 60 * 60

    var calendar = Calendar.current

    func isDue(now: Date, lastSuccess: Date?, lastAttempt: Date?) -> Bool {
        if let lastSuccess, lastSuccess <= now, calendar.isDate(lastSuccess, inSameDayAs: now) {
            return false
        }
        if let lastAttempt, lastAttempt > (lastSuccess ?? .distantPast), lastAttempt <= now,
           now.timeIntervalSince(lastAttempt) < Self.retryInterval {
            return false
        }
        return true
    }
}

nonisolated enum SettingsWebDAVBackupNaming {
    static let folderName = "Enve Backups"
    private static let prefix = "Enve-Backup_"
    private static let suffix = ".json"

    static func fileName(device: String, installID: String, date: Date) -> String {
        "\(prefix)\(sanitized(device))-\(sanitized(installID))_\(stamp(date))\(suffix)"
    }

    static func date(fromFileName name: String) -> Date? {
        guard name.hasPrefix(prefix), name.hasSuffix(suffix),
            let stampText = name.dropLast(suffix.count).split(separator: "_").last
        else { return nil }
        let characters = Array(stampText)
        guard characters.count == 18, characters[4] == "-", characters[7] == "-", characters[10] == "T",
            characters[17] == "Z"
        else { return nil }
        func number(_ range: Range<Int>) -> Int? { Int(String(characters[range])) }
        guard let year = number(0..<4), let month = number(5..<7), let day = number(8..<10),
            let hour = number(11..<13), let minute = number(13..<15), let second = number(15..<17),
            let date = utc.date(from: DateComponents(
                year: year, month: month, day: day, hour: hour, minute: minute, second: second
            )),
            stamp(date) == String(stampText)
        else { return nil }
        return date
    }

    static func deviceLabel(fromFileName name: String) -> String? {
        guard date(fromFileName: name) != nil else { return nil }
        let parts = name.dropFirst(prefix.count).split(separator: "_")
        return parts.count == 2 ? String(parts[0]) : nil
    }

    private static func sanitized(_ value: String) -> String {
        let allowed = CharacterSet.alphanumerics
        let scalars = value.unicodeScalars.map { allowed.contains($0) && $0.isASCII ? Character($0) : "-" }
        let text = String(scalars).trimmingCharacters(in: CharacterSet(charactersIn: "-"))
        return text.isEmpty ? "Device" : String(text.prefix(32))
    }

    private static var utc: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC") ?? .gmt
        return calendar
    }

    private static func stamp(_ date: Date) -> String {
        let parts = utc.dateComponents([.year, .month, .day, .hour, .minute, .second], from: date)
        return String(
            format: "%04d-%02d-%02dT%02d%02d%02dZ",
            parts.year ?? 0, parts.month ?? 0, parts.day ?? 0, parts.hour ?? 0, parts.minute ?? 0, parts.second ?? 0
        )
    }
}

#endif

nonisolated struct SettingsWebDAVBackupOrigin: Equatable {
    let scheme: String
    let host: String
    let port: Int

    init?(_ url: URL) {
        guard let scheme = url.scheme?.lowercased(), ["http", "https"].contains(scheme),
            let host = url.host?.lowercased(), !host.isEmpty, url.user == nil, url.password == nil
        else { return nil }
        self.scheme = scheme
        self.host = host
        port = url.port ?? (scheme == "https" ? 443 : 80)
    }

    func contains(_ url: URL) -> Bool {
        Self(url) == self
    }
}

#if os(iOS)
nonisolated struct SettingsWebDAVPassphraseStore {
    private static let service = "com.enve.settings-backup.webdav"
    private static let account = "owner-passphrase"

    private var query: [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: Self.service,
            kSecAttrAccount as String: Self.account,
            kSecAttrSynchronizable as String: false,
        ]
    }

    var hasPassphrase: Bool {
        var request = query
        request[kSecReturnData as String] = false
        return SecItemCopyMatching(request as CFDictionary, nil) == errSecSuccess
    }

    func passphrase() throws -> String? {
        var request = query
        request[kSecReturnData as String] = true
        request[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = result as? Data else { throw SettingsWebDAVBackupError.keychain }
        return String(data: data, encoding: .utf8)
    }

    func save(_ passphrase: String) throws {
        guard passphrase.count >= 12, passphrase.utf8.count <= 1024 else { throw SettingsBackupError.invalidPassphrase }
        let data = Data(passphrase.utf8)
        let update: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
        ]
        var status = SecItemUpdate(query as CFDictionary, update as CFDictionary)
        if status == errSecItemNotFound {
            var item = query
            item.merge(update) { $1 }
            status = SecItemAdd(item as CFDictionary, nil)
        }
        guard status == errSecSuccess else { throw SettingsWebDAVBackupError.keychain }
    }

    func remove() {
        SecItemDelete(query as CFDictionary)
    }
}

@MainActor
final class SettingsWebDAVBackup {
    struct RemoteBackup: Identifiable, Hashable {
        let url: URL
        let date: Date
        let device: String
        var id: URL { url }
    }

    struct Status {
        let lastSuccess: Date?
        let lastAttempt: Date?
    }

    private enum Key {
        static let enabled = "enve.settingsBackup.webdav.enabled.v1"
        static let connection = "enve.settingsBackup.webdav.connection.v1"
        static let lastSuccess = "enve.settingsBackup.webdav.lastSuccess.v1"
        static let lastAttempt = "enve.settingsBackup.webdav.lastAttempt.v1"
        static let installID = "enve.settingsBackup.webdav.installID.v1"
    }

    private static let maximumFileSize = 16 * 1024 * 1024
    private static var inFlight = false

    private let session: ProfileSession
    private let passphrases = SettingsWebDAVPassphraseStore()
    private var defaults: UserDefaults { session.defaults }

    init(session: ProfileSession) {
        self.session = session
    }

    var isAvailable: Bool { session.isOwner && !session.isRetired }

    var isEnabled: Bool {
        get { isAvailable && defaults.bool(forKey: Key.enabled) }
        set {
            guard isAvailable else { return }
            defaults.set(newValue, forKey: Key.enabled)
        }
    }

    var hasPassphrase: Bool { isAvailable && passphrases.hasPassphrase }

    var connectionID: UUID? {
        get { defaults.string(forKey: Key.connection).flatMap(UUID.init(uuidString:)) }
        set {
            guard isAvailable else { return }
            defaults.set(newValue?.uuidString, forKey: Key.connection)
        }
    }

    var status: Status {
        Status(
            lastSuccess: defaults.object(forKey: Key.lastSuccess) as? Date,
            lastAttempt: defaults.object(forKey: Key.lastAttempt) as? Date
        )
    }

    var candidateConnections: [ServerConnection] {
        guard isAvailable else { return [] }
        return session.providerConnections.connections.filter { connection in
            connection.type == .webdav && !connection.isArchived
                && URL(string: connection.url)?.host?.lowercased().contains("torbox") == false
        }
    }

    var selectedConnection: ServerConnection? {
        guard let connectionID else { return nil }
        return candidateConnections.first { $0.id == connectionID }
    }

    func setPassphrase(_ passphrase: String) throws {
        guard isAvailable else { throw SettingsWebDAVBackupError.ownerOnly }
        try passphrases.save(passphrase)
    }

    func disable() {
        guard isAvailable else { return }
        defaults.set(false, forKey: Key.enabled)
        passphrases.remove()
    }

    func backUpIfDue(now: Date = Date()) {
        guard isEnabled, hasPassphrase, selectedConnection != nil, !Self.inFlight,
            SettingsWebDAVBackupSchedule().isDue(now: now, lastSuccess: status.lastSuccess, lastAttempt: status.lastAttempt)
        else { return }
        Self.inFlight = true
        Task(priority: .utility) { [self] in
            defer { Self.inFlight = false }
            guard await Self.isOnUnmeteredWiFi(), isEnabled, !session.isRetired else { return }
            _ = try? await upload(now: now)
        }
    }

    func backUpNow() async throws -> String {
        guard isAvailable else { throw SettingsWebDAVBackupError.ownerOnly }
        guard !Self.inFlight else { throw SettingsWebDAVBackupError.busy }
        Self.inFlight = true
        defer { Self.inFlight = false }
        return try await upload(now: Date())
    }

    func listBackups() async throws -> [RemoteBackup] {
        let target = try target()
        let folder = target.folder
        var request = URLRequest(url: folder)
        request.httpMethod = "PROPFIND"
        request.setValue("1", forHTTPHeaderField: "Depth")
        request.setValue("application/xml", forHTTPHeaderField: "Content-Type")
        request.httpBody = Data(
            #"<?xml version="1.0" encoding="UTF-8"?><D:propfind xmlns:D="DAV:"><D:prop><D:resourcetype/></D:prop></D:propfind>"#.utf8
        )
        let (data, status) = try await perform(request, target: target)
        if status == 404 { return [] }
        guard status == 207 || status == 200 else { throw Self.failure(status) }
        guard data.count <= Self.maximumFileSize else { throw SettingsWebDAVBackupError.tooLarge }

        var backups: [URL: RemoteBackup] = [:]
        for href in WebDAVHrefParser.hrefs(in: data) {
            guard let url = URL(string: href, relativeTo: folder)?.absoluteURL else { continue }
            guard target.origin.contains(url), url.query == nil, url.fragment == nil,
                  url.deletingLastPathComponent().standardized.path == folder.standardized.path else { continue }
            let name = url.lastPathComponent
            guard let date = SettingsWebDAVBackupNaming.date(fromFileName: name) else { continue }
            backups[url] = RemoteBackup(
                url: url, date: date,
                device: SettingsWebDAVBackupNaming.deviceLabel(fromFileName: name) ?? ""
            )
        }
        return backups.values.sorted { $0.date > $1.date }
    }

    func download(_ backup: RemoteBackup) async throws -> SettingsBackupService.ImportFile {
        let target = try target()
        guard target.origin.contains(backup.url),
              backup.url.deletingLastPathComponent().standardized.path == target.folder.standardized.path
        else { throw SettingsWebDAVBackupError.offOrigin }
        var request = URLRequest(url: backup.url)
        request.httpMethod = "GET"
        let (data, status) = try await perform(request, target: target)
        guard status == 200 else { throw Self.failure(status) }
        guard data.count <= Self.maximumFileSize else { throw SettingsWebDAVBackupError.tooLarge }
        return try SettingsBackupService.shared.importFile(from: data)
    }

    private func upload(now: Date) async throws -> String {
        defaults.set(now, forKey: Key.lastAttempt)
        guard let passphrase = try passphrases.passphrase() else { throw SettingsWebDAVBackupError.missingPassphrase }
        let target = try target()
        let data = try await SettingsBackupService.shared.encryptedBackup(
            session: session, includeSettings: true, includeSources: true, includeIntegrations: true,
            includeSignIns: false, passphrase: passphrase
        )

        guard data.count <= Self.maximumFileSize else { throw SettingsWebDAVBackupError.tooLarge }
        var folderRequest = URLRequest(url: target.folder)
        folderRequest.httpMethod = "MKCOL"
        let (_, folderStatus) = try await perform(folderRequest, target: target)
        // 405 means the collection already exists.
        guard (200..<300).contains(folderStatus) || folderStatus == 405 else { throw Self.failure(folderStatus) }

        let name = SettingsWebDAVBackupNaming.fileName(device: UIDevice.current.model, installID: installID, date: now)
        let file = target.folder.appendingPathComponent(name, isDirectory: false)
        var request = URLRequest(url: file)
        request.httpMethod = "PUT"
        request.httpBody = data
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        // Never replace an existing file, even if two uploads land on the same second.
        request.setValue("*", forHTTPHeaderField: "If-None-Match")
        let (_, status) = try await perform(request, target: target)
        if status == 412 { throw SettingsWebDAVBackupError.alreadyExists }
        guard (200..<300).contains(status) else { throw Self.failure(status) }

        defaults.set(now, forKey: Key.lastSuccess)
        return name
    }

    private var installID: String {
        if let existing = defaults.string(forKey: Key.installID), !existing.isEmpty { return existing }
        let created = String(UUID().uuidString.replacingOccurrences(of: "-", with: "").prefix(8)).lowercased()
        defaults.set(created, forKey: Key.installID)
        return created
    }

    private struct Target {
        let folder: URL
        let origin: SettingsWebDAVBackupOrigin
        let username: String
        let password: String
    }

    private func target() throws -> Target {
        guard isAvailable else { throw SettingsWebDAVBackupError.ownerOnly }
        guard let connection = selectedConnection else { throw SettingsWebDAVBackupError.notConfigured }
        let saved = session.remoteImport.webDAVServers.first { $0.id == connection.id.uuidString }
        guard saved?.isEnabled != false, let source = URL(string: connection.url),
              let origin = SettingsWebDAVBackupOrigin(source), origin.contains(saved?.baseURL ?? source) else {
            throw SettingsWebDAVBackupError.unsupportedSource
        }
        let server = saved ?? WebDAVServerConfig(
            id: connection.id.uuidString, name: connection.name, baseURL: source, rootPath: connection.rootPath ?? "/"
        )
        let folder = server.url(for: "/").appendingPathComponent(SettingsWebDAVBackupNaming.folderName, isDirectory: true)
        guard origin.contains(folder) else {
            throw SettingsWebDAVBackupError.unsupportedSource
        }
        let username = [connection.username, saved?.username].compactMap { $0 }.first { !$0.isEmpty } ?? ""
        let password = [connection.password, connection.token, saved?.password].compactMap { $0 }.first { !$0.isEmpty } ?? ""
        return Target(
            folder: folder, origin: origin,
            username: username.trimmingCharacters(in: .whitespacesAndNewlines),
            password: password
        )
    }

    private func perform(_ request: URLRequest, target: Target) async throws -> (Data, Int) {
        guard let url = request.url, target.origin.contains(url) else { throw SettingsWebDAVBackupError.offOrigin }
        let delegate = SameOriginWebDAVDelegate(
            origin: target.origin, username: target.username, password: target.password,
            certificateTransport: session.transport
        )
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 60
        configuration.timeoutIntervalForResource = 300
        configuration.waitsForConnectivity = false
        let urlSession = URLSession(configuration: configuration, delegate: delegate, delegateQueue: nil)
        defer { urlSession.finishTasksAndInvalidate() }
        let (bytes, response) = try await urlSession.bytes(for: request)
        guard response.expectedContentLength <= Self.maximumFileSize else { throw SettingsWebDAVBackupError.tooLarge }
        var data = Data()
        for try await byte in bytes {
            guard data.count < Self.maximumFileSize else { throw SettingsWebDAVBackupError.tooLarge }
            data.append(byte)
        }
        guard let http = response as? HTTPURLResponse else { throw SettingsWebDAVBackupError.server(0) }
        if (300..<400).contains(http.statusCode) { throw SettingsWebDAVBackupError.redirected }
        return (data, http.statusCode)
    }

    private static func failure(_ status: Int) -> SettingsWebDAVBackupError {
        status == 401 || status == 403 ? .authenticationFailed : .server(status)
    }

    private nonisolated static func isOnUnmeteredWiFi() async -> Bool {
        await withCheckedContinuation { continuation in
            let monitor = NWPathMonitor()
            let queue = DispatchQueue(label: "com.enve.settings-backup.path")
            let resumed = ResumeOnce()
            monitor.pathUpdateHandler = { path in
                guard resumed.claim() else { return }
                monitor.pathUpdateHandler = nil
                monitor.cancel()
                continuation.resume(
                    returning: path.status == .satisfied && path.usesInterfaceType(.wifi)
                        && !path.isExpensive && !path.isConstrained
                )
            }
            monitor.start(queue: queue)
        }
    }
}

private nonisolated final class ResumeOnce: @unchecked Sendable {
    private var claimed = false

    func claim() -> Bool {
        guard !claimed else { return false }
        claimed = true
        return true
    }
}

#endif

nonisolated final class SameOriginWebDAVDelegate: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    private let origin: SettingsWebDAVBackupOrigin
    private let credential: URLCredential?
    private let certificateTransport: InsecureURLSession

    init(origin: SettingsWebDAVBackupOrigin, username: String, password: String, certificateTransport: InsecureURLSession) {
        self.origin = origin
        credential = username.isEmpty ? nil : URLCredential(user: username, password: password, persistence: .none)
        self.certificateTransport = certificateTransport
    }

    func urlSession(
        _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }

    func urlSession(
        _ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
        completionHandler: @escaping @Sendable (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
    ) {
        let space = challenge.protectionSpace
        let method = space.authenticationMethod
        let sameHost = space.host.lowercased() == origin.host && space.port == origin.port

        if method == NSURLAuthenticationMethodClientCertificate {
            guard sameHost else { return completionHandler(.cancelAuthenticationChallenge, nil) }
            certificateTransport.urlSession(session, didReceive: challenge, completionHandler: completionHandler)
        } else if method == NSURLAuthenticationMethodHTTPBasic || method == NSURLAuthenticationMethodHTTPDigest {
            if sameHost, let credential, challenge.previousFailureCount == 0 {
                completionHandler(.useCredential, credential)
            } else {
                completionHandler(.cancelAuthenticationChallenge, nil)
            }
        } else {
            completionHandler(.performDefaultHandling, nil)
        }
    }
}

#if os(iOS)
nonisolated final class WebDAVHrefParser: NSObject, XMLParserDelegate {
    private var hrefs: [String] = []
    private var current: String?

    static func hrefs(in data: Data) -> [String] {
        let delegate = WebDAVHrefParser()
        let parser = XMLParser(data: data)
        parser.shouldProcessNamespaces = true
        parser.shouldResolveExternalEntities = false
        parser.delegate = delegate
        guard parser.parse() else { return [] }
        return delegate.hrefs
    }

    func parser(
        _ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?,
        qualifiedName qName: String?, attributes attributeDict: [String: String] = [:]
    ) {
        if elementName.lowercased() == "href" { current = "" }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        current? += string
    }

    func parser(
        _ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?
    ) {
        guard elementName.lowercased() == "href", let value = current else { return }
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty { hrefs.append(trimmed) }
        current = nil
    }
}
#endif
