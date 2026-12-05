import Foundation
import Logging

#if canImport(UIKit)
import UIKit
#endif

final class BookOrbitProvider: IncrementalCatalogProvider, PlaybackSessionProvider, AudiobookProgressProvider,
    EbookProgressProvider, EbookDownloadProvider, PersonalRatingProvider, ReadStatusEditingProvider, SavedBooksProvider,
    HistorySessionSyncProvider, @unchecked Sendable
{
    var connection: ServerConnection
    private let session: URLSession?
    private let certificateTransport: InsecureURLSession
    private var cachedContinueProgress: [UserMediaProgress] = []
    private var cachedContinueProgressAt: Date = .distantPast
    private var cachedAdminStatus: Bool?

    enum BookOrbitReadStatus: String {
        case unread
        case wantToRead = "want_to_read"
        case reading
        case onHold = "on_hold"
        case rereading
        case read
        case skimmed
        case abandoned
    }

    enum ActivitySnapshotError: Error {
        case unsupported
    }

    enum FeatureError: Error {
        case unavailable
    }

    struct ActivityRecord: Sendable {
        let bookId: String
        let status: BookOrbitReadStatus
        let progress: Double
        let epubCFI: String?
        let updatedAt: Date
        let rating: Double?
        var hasProgress = true
        var epubLocator: String? = nil
    }

    struct ReadingSessionRecord: Sendable {
        let id: Int
        let startedAt: Date
        let endedAt: Date
        let durationSeconds: Int
        let progressDelta: Double?
        let endProgress: Double?
    }

    struct ReaderBookmarkRecord: Sendable {
        let id: Int
        let cfi: String?
        let title: String
        let positionSeconds: Double?
        let createdAt: Date
    }

    struct ReaderAnnotationRecord: Sendable {
        let id: Int
        let cfi: String?
        let text: String
        let color: String
        let style: String
        let note: String?
        let chapterTitle: String?
        let createdAt: Date
    }

    struct CollectionPage: Sendable {
        let books: [Book]
        let total: Int
        let page: Int
        let size: Int

        var hasMore: Bool { (page + 1) * size < total }
    }

    struct CollectionEdit: Sendable {
        let name: String
        let description: String?
        let icon: String
        let syncToKobo: Bool
    }

    struct SmartScope: Decodable, Sendable, Identifiable, Equatable {
        let id: Int
        let name: String
        let icon: String?
        let isOwner: Bool?
        let displayOrder: Int?
        /// Nil when the server could not evaluate the scope's saved filter.
        let bookCount: Int?
    }

    struct SmartScopeQuery: Sendable, Equatable {
        var page = 0
        var size = 50
        var search: String?

        var body: [String: Any] {
            var body: [String: Any] = [
                "sort": [[String: String]](),
                "pagination": ["page": max(0, page), "size": min(max(1, size), 200)],
            ]
            if let trimmed = search?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty {
                body["q"] = String(trimmed.prefix(200))
            }
            return body
        }
    }

    enum BookDockError: LocalizedError {
        case accessDenied(String?)

        var errorDescription: String? {
            switch self {
            case .accessDenied(let message):
                let reason = message.map { " \($0)" } ?? ""
                return "Your BookOrbit account isn't allowed to do this.\(reason)"
            }
        }
    }

    struct BookDockAccess: Sendable, Equatable {
        /// `book_dock_access`: list, upload, edit, and discard the account's own staged files.
        let canUse: Bool
        /// Filing into a library additionally needs `library_upload`.
        let canFinalize: Bool
        /// `manage_book_dock` holders see every user's staged files.
        let managesAll: Bool
    }

    struct BookDockMetadata: Decodable, Sendable, Equatable {
        var title: String?
        var subtitle: String?
        var authors: [String]?
        var narrators: [String]?
        var description: String?
        var publisher: String?
        var publishedYear: Int?
        var language: String?
        var isbn13: String?
        var seriesName: String?
        var seriesIndex: String?
        var genres: [String]?

        private var clearedFields: Set<String> = []

        private enum CodingKeys: String, CodingKey, CaseIterable {
            case title, subtitle, authors, narrators, description, publisher, publishedYear, language, isbn13
            case seriesName, seriesIndex, genres
        }

        init() {}

        init(from decoder: Decoder) throws {
            let container = try decoder.container(keyedBy: CodingKeys.self)
            title = try container.decodeIfPresent(String.self, forKey: .title)
            subtitle = try container.decodeIfPresent(String.self, forKey: .subtitle)
            authors = try container.decodeIfPresent([String].self, forKey: .authors)
            narrators = try container.decodeIfPresent([String].self, forKey: .narrators)
            description = try container.decodeIfPresent(String.self, forKey: .description)
            publisher = try container.decodeIfPresent(String.self, forKey: .publisher)
            publishedYear = try container.decodeIfPresent(Int.self, forKey: .publishedYear)
            language = try container.decodeIfPresent(String.self, forKey: .language)
            isbn13 = try container.decodeIfPresent(String.self, forKey: .isbn13)
            seriesName = try container.decodeIfPresent(String.self, forKey: .seriesName)
            seriesIndex = try container.decodeIfPresent(SeriesIndex.self, forKey: .seriesIndex)?.value
            genres = try container.decodeIfPresent([String].self, forKey: .genres)
            for key in CodingKeys.allCases where container.contains(key) {
                if try container.decodeNil(forKey: key) { clearedFields.insert(key.rawValue) }
            }
        }

        /// Later layers win field by field, matching how the server merges embedded, fetched, and chosen metadata.
        func merging(_ other: BookDockMetadata?) -> BookDockMetadata {
            guard let other else { return self }
            var merged = self
            func value<Value>(_ key: CodingKeys, _ next: Value?, _ previous: Value?) -> Value? {
                other.clearedFields.contains(key.rawValue) ? nil : (next ?? previous)
            }
            merged.title = value(.title, other.title, title)
            merged.subtitle = value(.subtitle, other.subtitle, subtitle)
            merged.authors = value(.authors, other.authors, authors)
            merged.narrators = value(.narrators, other.narrators, narrators)
            merged.description = value(.description, other.description, description)
            merged.publisher = value(.publisher, other.publisher, publisher)
            merged.publishedYear = value(.publishedYear, other.publishedYear, publishedYear)
            merged.language = value(.language, other.language, language)
            merged.isbn13 = value(.isbn13, other.isbn13, isbn13)
            merged.seriesName = value(.seriesName, other.seriesName, seriesName)
            merged.seriesIndex = value(.seriesIndex, other.seriesIndex, seriesIndex)
            merged.genres = value(.genres, other.genres, genres)
            return merged
        }

        /// JSON for the fields that differ from `base`; a cleared field is sent as null so it overrides lower layers.
        func changes(from base: BookDockMetadata) -> [String: Any] {
            var changes: [String: Any] = [:]
            func set<Value: Equatable>(_ key: String, _ value: Value?, _ old: Value?) {
                guard value != old else { return }
                changes[key] = value.map { $0 as Any } ?? NSNull()
            }
            set("title", title, base.title)
            set("subtitle", subtitle, base.subtitle)
            set("authors", authors, base.authors)
            set("narrators", narrators, base.narrators)
            set("description", description, base.description)
            set("publisher", publisher, base.publisher)
            set("publishedYear", publishedYear, base.publishedYear)
            set("language", language, base.language)
            set("isbn13", isbn13, base.isbn13)
            set("seriesName", seriesName, base.seriesName)
            set("seriesIndex", seriesIndex, base.seriesIndex)
            set("genres", genres, base.genres)
            return changes
        }
    }

    struct BookDockFile: Decodable, Sendable, Identifiable, Equatable {
        struct HoldDetail: Decodable, Sendable, Equatable {
            let libraryName: String?
            let bookId: Int?
        }

        let id: Int
        let fileName: String
        let fileSize: Int64?
        let format: String?
        /// `pending`, `extracting`, `fetching`, `ready`, or `error`; newer servers may add values.
        let status: String
        let embeddedMetadata: BookDockMetadata?
        let selectedMetadata: BookDockMetadata?
        let fetchedMetadata: BookDockMetadata?
        let targetLibraryId: Int?
        let targetFolderId: Int?
        let confidence: Double?
        let errorMessage: String?
        let metadataEditedAt: Date?
        let holdReason: String?
        let holdDetail: HoldDetail?
        let alsoIn: [String]?
        /// The chosen metadata exactly as the server sent it, so an edit keeps fields Enve does not model.
        var selectedMetadataJSON: Data?

        private enum CodingKeys: String, CodingKey {
            case id, fileName, fileSize, format, status, embeddedMetadata, selectedMetadata, fetchedMetadata
            case targetLibraryId, targetFolderId, confidence, errorMessage, metadataEditedAt, holdReason, holdDetail, alsoIn
        }

        var metadata: BookDockMetadata {
            (embeddedMetadata ?? BookDockMetadata()).merging(fetchedMetadata).merging(selectedMetadata)
        }

        var isSettled: Bool { status == "ready" || status == "error" }
    }

    struct BookDockPage: Sendable {
        let items: [BookDockFile]
        let total: Int
        let page: Int
        let size: Int

        var hasMore: Bool { page * size < total }
    }

    struct BookDockQuery: Sendable, Equatable {
        var page = 1
        var limit = 50
        /// `pending`, `ready`, or `error`; nil lists everything.
        var status: String?
        var search: String?

        var queryItems: [URLQueryItem] {
            var items = [
                URLQueryItem(name: "page", value: String(max(1, page))),
                URLQueryItem(name: "limit", value: String(min(max(1, limit), 100))),
            ]
            if let status { items.append(URLQueryItem(name: "status", value: status)) }
            if let trimmed = search?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty {
                items.append(URLQueryItem(name: "search", value: String(trimmed.prefix(500))))
            }
            return items
        }
    }

    struct BookDockSummary: Decodable, Sendable, Equatable {
        let pending: Int
        let ready: Int
        let error: Int
        let total: Int
        let needsReview: Int?
        let readyToFile: Int?
        let paused: Bool?
    }

    struct BookDockDestination: Decodable, Sendable, Identifiable, Equatable {
        struct Folder: Decodable, Sendable, Identifiable, Equatable {
            let id: Int
            let path: String
        }

        let id: Int
        let name: String
        let folders: [Folder]

        private enum CodingKeys: String, CodingKey { case id, name, folders }

        init(from decoder: Decoder) throws {
            let container = try decoder.container(keyedBy: CodingKeys.self)
            id = try container.decode(Int.self, forKey: .id)
            name = try container.decode(String.self, forKey: .name)
            folders = try container.decodeIfPresent([Folder].self, forKey: .folders) ?? []
        }
    }

    struct BookDockApplyResult: Decodable, Sendable, Equatable {
        let total: Int
        let applied: Int
        let skipped: Int
        let skippedEdited: Int
    }

    struct BookDockTargetResult: Decodable, Sendable, Equatable {
        let total: Int
        let updated: Int
        let failed: Int
    }

    struct BookDockFinalizeResult: Decodable, Sendable, Equatable {
        struct FileResult: Decodable, Sendable, Identifiable, Equatable {
            let fileId: Int
            let fileName: String
            let newName: String?
            let success: Bool
            let bookId: Int?
            let isDuplicate: Bool?
            let existingBookId: Int?
            let message: String?
            let errorCode: String?

            var id: Int { fileId }
        }

        let total: Int
        let succeeded: Int
        let failed: Int
        let results: [FileResult]
    }

    var capabilities: ProviderCapabilities {

        [
            .fullImport, .pagedImport,
            .audiobookProgressPull, .audiobookProgressPush,
            .ebookProgressPull, .ebookProgressPush,
            .downloads, .collections, .coverAuthHeader, .backgroundOperation,
        ]
    }

    var supportsPersonalRating: Bool { true }

    var onTokenUpdated: ((ServerConnection) -> Void)?

    private func notifyTokenUpdated() {
        let conn = connection
        let cb = onTokenUpdated
        DispatchQueue.main.async { cb?(conn) }
    }

    private func invalidateContinueCache() {
        cachedContinueProgress = []
        cachedContinueProgressAt = .distantPast
    }

    private let keychain: KeychainHelper
    private let appState: AppState
    private let rejectedContent: RejectedContentStore
    private let ebookImporter: LocalEbookImporter
    private let pendingEdits: PendingBookEditStore

    init(
        connection: ServerConnection,
        session: URLSession? = nil,
        profileSession: ProfileSession? = nil,
        pendingEdits: PendingBookEditStore? = nil
    ) {
        self.connection = connection
        self.session = session ?? profileSession?.networkSession ?? InsecureURLSession.shared
        certificateTransport = profileSession?.transport ?? (session?.delegate as? InsecureURLSession) ?? .delegateInstance
        keychain = profileSession?.legacyKeychain ?? .shared
        appState = profileSession?.appState ?? .shared
        rejectedContent = profileSession?.rejectedContent ?? .shared
        ebookImporter = profileSession?.ebooks ?? .shared
        self.pendingEdits = pendingEdits ?? profileSession?.pendingBookEdits ?? .shared
    }

    nonisolated static let ebookSideIDSeparator = "_ebook_"

    nonisolated static func remoteBookID(_ id: String) -> String {
        id.components(separatedBy: ebookSideIDSeparator)[0]
    }

    private func pendingEdit(bookId: Int, kind: PendingBookEditKind) -> PendingBookEdit.Value? {
        guard !pendingEdits.isEmpty else { return nil }
        let accountKey = ServerMirrorFingerprint.accountKey(for: connection)
        return pendingEdits.entries.values.filter {
            $0.key.connectionId == connection.id && $0.key.accountKey == accountKey
                && $0.key.kind == kind && Self.remoteBookID($0.key.bookId) == String(bookId)
        }.max { $0.editedAt < $1.editedAt }?.value
    }

    private func pendingRating(bookId: Int) -> Double? {
        guard case .rating(let rating) = pendingEdit(bookId: bookId, kind: .rating) else { return nil }
        return Double(rating)
    }

    private func pendingReadStatus(bookId: Int) -> BookOrbitReadStatus? {
        guard case .readStatus(let raw) = pendingEdit(bookId: bookId, kind: .readStatus) else { return nil }
        return BookOrbitReadStatus(rawValue: raw)
    }

    /// Books whose queued edit of `kind` has not reached this account on the server yet.
    func pendingEditBookIds(_ kind: PendingBookEditKind) -> Set<String> {
        guard !pendingEdits.isEmpty else { return [] }
        let ids = pendingEdits.bookIds(
            connectionId: connection.id,
            accountKey: ServerMirrorFingerprint.accountKey(for: connection),
            kind: kind
        )
        return Set(ids.map(Self.remoteBookID))
    }

    private var refreshTokenKey: String { "bookorbit_refresh_\(connection.id.uuidString)" }
    private var usernameKey: String { "bookorbit_username_\(connection.id.uuidString)" }
    private var passwordKey: String { "bookorbit_password_\(connection.id.uuidString)" }

    private func storedRefreshToken() -> String? { keychain.get(refreshTokenKey) }
    private func storedUsername() -> String? { connection.username ?? keychain.get(usernameKey) }
    private func storedPassword() -> String? { connection.password ?? keychain.get(passwordKey) }

    private var apiBase: URL? {
        guard let base = URL(string: connection.url) else { return nil }
        return base.appendingPathComponent("api/v1")
    }

    private func audiobookAssetURL(bookId: Int, assetId: String) -> URL? {
        apiBase?.appendingPathComponent("audiobooks/\(bookId)/assets/\(assetId)/content")
    }

    private func coverURLString(bookId: Int) -> String? {
        apiBase?.appendingPathComponent("books/\(bookId)/cover").absoluteString
    }

    private static let decoder: JSONDecoder = {
        let d = JSONDecoder()
        d.dateDecodingStrategy = .custom { decoder in
            let container = try decoder.singleValueContainer()
            if let raw = try? container.decode(String.self),
                let parsed = ISO8601Timestamp.parse(raw)
            {
                return parsed
            }
            if let epochMs = try? container.decode(Double.self) {
                return Date(timeIntervalSince1970: epochMs > 1_000_000_000_000 ? epochMs / 1000 : epochMs)
            }
            if let epochMs = try? container.decode(Int64.self) {
                let value = Double(epochMs)
                return Date(timeIntervalSince1970: value > 1_000_000_000_000 ? value / 1000 : value)
            }
            throw DecodingError.dataCorruptedError(
                in: container,
                debugDescription: "Unsupported BookOrbit date value"
            )
        }
        return d
    }()

    private func login() async throws {
        guard let apiBase,
            let username = storedUsername(), !username.isEmpty,
            let password = storedPassword(), !password.isEmpty
        else {
            throw ProviderError.unauthorized
        }

        var request = URLRequest(url: apiBase.appendingPathComponent("auth/login"))
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        applyCustomHeaders(&request)
        request.httpBody = try JSONSerialization.data(withJSONObject: ["username": username, "password": password])

        let (data, response) = try await (session ?? InsecureURLSession.shared).data(for: request)
        guard let http = response as? HTTPURLResponse else { throw ProviderError.invalidResponse }
        guard http.statusCode == 200 else {
            if http.statusCode == 401 { throw ProviderError.unauthorized }
            throw ProviderError.serverError("Login failed (HTTP \(http.statusCode))")
        }

        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
            let accessToken = json["accessToken"] as? String, !accessToken.isEmpty
        else {
            throw ProviderError.invalidResponse
        }

        captureRefreshCookie(from: http, requestURL: request.url)
        keychain.set(username, key: usernameKey)
        keychain.set(password, key: passwordKey)

        connection.token = accessToken
        connection.password = nil
        connection.isConnected = true
        connection.lastVerified = Date()
        notifyTokenUpdated()
        AppLogger.player.info("[BookOrbit] Login successful")
    }

    private func refreshAccessToken() async throws {
        guard let apiBase, let refresh = storedRefreshToken(), !refresh.isEmpty else {
            guard connection.authMode != .sso else { throw ProviderError.unauthorized }
            try await login()
            return
        }

        var request = URLRequest(url: apiBase.appendingPathComponent("auth/refresh"))
        request.httpMethod = "POST"
        applyCustomHeaders(&request)
        let cookies = (request.value(forHTTPHeaderField: "Cookie")?.components(separatedBy: ";") ?? [])
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty && !$0.lowercased().hasPrefix("refresh_token=") }
        request.setValue((cookies + ["refresh_token=\(refresh)"]).joined(separator: "; "), forHTTPHeaderField: "Cookie")

        let (data, response) = try await (session ?? InsecureURLSession.shared).data(for: request)
        guard let http = response as? HTTPURLResponse, http.statusCode == 200,
            let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
            let accessToken = json["accessToken"] as? String, !accessToken.isEmpty
        else {
            guard connection.authMode != .sso else {
                AppLogger.player.info("[BookOrbit] SSO refresh failed")
                throw ProviderError.unauthorized
            }
            AppLogger.player.info("[BookOrbit] Refresh failed, falling back to credential login")
            try await login()
            return
        }

        captureRefreshCookie(from: http, requestURL: request.url)
        connection.token = accessToken
        connection.isConnected = true
        connection.lastVerified = Date()
        notifyTokenUpdated()
    }

    private func ensureValidToken() async throws {
        if let token = connection.token, !token.isEmpty, !Self.jwtExpiring(token, within: 60) {
            return
        }
        if connection.token == nil || connection.token!.isEmpty {
            if storedRefreshToken() != nil {
                try await refreshAccessToken()
            } else {
                try await login()
            }
        } else {
            try await refreshAccessToken()
        }
    }

    private func captureRefreshCookie(from response: HTTPURLResponse, requestURL: URL?) {
        guard let requestURL,
            let fields = response.allHeaderFields as? [String: String]
        else { return }
        let cookies = HTTPCookie.cookies(withResponseHeaderFields: fields, for: requestURL)
        if let refresh = cookies.first(where: { $0.name == "refresh_token" }) {
            keychain.set(refresh.value, key: refreshTokenKey)
        }
    }

    private func applyCustomHeaders(_ request: inout URLRequest) {
        if let custom = connection.customHeaders {
            for (k, v) in custom { request.setValue(v, forHTTPHeaderField: k) }
        }
    }

    private static func jwtExpiring(_ token: String, within seconds: TimeInterval) -> Bool {
        let parts = token.split(separator: ".")
        guard parts.count == 3 else { return false }
        var payload = String(parts[1]).replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while payload.count % 4 != 0 { payload += "=" }
        guard let data = Data(base64Encoded: payload),
            let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
            let exp = json["exp"] as? Double
        else {
            return false
        }
        return Date(timeIntervalSince1970: exp).timeIntervalSinceNow < seconds
    }

    private func perform(
        _ path: String,
        method: String = "GET",
        body: Data? = nil,
        query: [URLQueryItem]? = nil
    ) async throws -> (Data, HTTPURLResponse) {
        try await ensureValidToken()
        var (data, response) = try await send(path, method: method, body: body, query: query)
        if response.statusCode == 401 {
            try await refreshAccessToken()
            (data, response) = try await send(path, method: method, body: body, query: query)
        }

        try guardJSON(data: data, response: response, endpoint: path)
        return (data, response)
    }

    func requestJSON<T: Decodable>(
        _ path: String,
        method: String = "GET",
        body: Data? = nil,
        query: [URLQueryItem]? = nil
    ) async throws -> T {
        let (data, http) = try await perform(path, method: method, body: body, query: query)
        try Self.requireSuccess(http, data: data, path: path)
        return try Self.decoder.decode(T.self, from: data)
    }

    func requestOptionalJSON<T: Decodable>(_ path: String, query: [URLQueryItem]? = nil) async throws -> T? {
        let (data, http) = try await perform(path, query: query)
        try Self.requireSuccess(http, data: data, path: path)
        return try Self.decoder.decode(T?.self, from: data)
    }

    func requestDashboardWidget<T: Decodable>(_ type: String) async throws -> T {
        let path = "dashboard/widgets/batch"
        let body = try JSONSerialization.data(withJSONObject: ["widgets": [type]])
        let (data, http) = try await perform(path, method: "POST", body: body)
        // Older servers expose only the individual widget routes.
        if http.statusCode == 404 || http.statusCode == 405 {
            return try await requestJSON("dashboard/widgets/\(type)")
        }
        try Self.requireSuccess(http, data: data, path: path)
        let response = try Self.decoder.decode(DashboardWidgetResponse<T>.self, from: data)
        guard response.items.count == 1, let item = response.items.first, item.type == type else {
            throw ProviderError.invalidResponse
        }
        return item.data
    }

    private struct DashboardWidgetResponse<T: Decodable>: Decodable {
        let items: [Item]

        struct Item: Decodable {
            let type: String
            let data: T

            private enum CodingKeys: String, CodingKey { case type, data, failed }

            init(from decoder: Decoder) throws {
                let container = try decoder.container(keyedBy: CodingKeys.self)
                type = try container.decode(String.self, forKey: .type)
                guard try !container.decode(Bool.self, forKey: .failed) else {
                    throw ProviderError.serverError("BookOrbit could not load the \(type) widget. Try again.")
                }
                data = try container.decode(T.self, forKey: .data)
            }
        }
    }

    func requestVoid(
        _ path: String,
        method: String,
        body: Data? = nil,
        query: [URLQueryItem]? = nil
    ) async throws {
        let (data, http) = try await perform(path, method: method, body: body, query: query)
        try Self.requireSuccess(http, data: data, path: path)
    }

    func requestRaw(_ path: String, query: [URLQueryItem]? = nil) async throws -> (Data, HTTPURLResponse) {
        try await ensureValidToken()
        var (data, http) = try await send(path, method: "GET", body: nil, query: query)
        if http.statusCode == 401 {
            try await refreshAccessToken()
            (data, http) = try await send(path, method: "GET", body: nil, query: query)
        }
        try Self.requireSuccess(http, data: data, path: path)
        return (data, http)
    }

    private static func requireSuccess(_ http: HTTPURLResponse, data: Data, path: String) throws {
        guard !(200...299).contains(http.statusCode) else { return }
        guard http.statusCode != 404 else { throw FeatureError.unavailable }
        throw ProviderError.serverError(serverMessage(data: data) ?? "BookOrbit returned HTTP \(http.statusCode) for /api/v1/\(path)")
    }

    private static func serverMessage(data: Data) -> String? {
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return nil }
        if let message = json["message"] as? String, !message.isEmpty { return message }
        return (json["message"] as? [String])?.first
    }

    private func guardJSON(data: Data, response: HTTPURLResponse, endpoint: String) throws {
        if response.statusCode == 302 || response.statusCode == 303,
            let location = response.value(forHTTPHeaderField: "Location"),
            location.lowercased().contains("cloudflareaccess.com") || location.contains("/cdn-cgi/access/")
        {
            AppLogger.network.info("[BookOrbit] Cloudflare Access rejected /\(endpoint)")
            throw ProviderError.serverError(cloudflareAccessErrorMessage(from: location, endpoint: endpoint))
        }

        let contentType = response.value(forHTTPHeaderField: "Content-Type") ?? ""
        let isHTML =
            contentType.contains("text/html") || (data.count > 5 && String(data: data.prefix(20), encoding: .utf8)?.contains("<") == true)
        if isHTML {
            let preview = String(data: data.prefix(200), encoding: .utf8) ?? "<binary>"
            AppLogger.network.info("[BookOrbit] /\(endpoint) returned HTML instead of JSON. Content-Type: \(contentType)")

            let previewLower = preview.lowercased()
            if previewLower.contains("cloudflare access") || previewLower.contains("cloudflareaccess") {
                throw ProviderError.serverError(
                    "Cloudflare Access is blocking the request to /\(endpoint). "
                        + "Your service token may be invalid, expired, or not associated with the correct Access policy. "
                        + "Try 'Login with Browser' instead, or verify your service token in the Cloudflare Zero Trust dashboard."
                )
            }

            throw ProviderError.serverError(
                "BookOrbit server returned an HTML page instead of JSON for /\(endpoint) (HTTP \(response.statusCode)). "
                    + "Check that your server URL points at a BookOrbit instance. The app appends `/api/v1` automatically, "
                    + "so the URL should NOT already include it."
            )
        }
    }

    private func cloudflareAccessErrorMessage(from location: String, endpoint: String) -> String {
        guard let details = decodeCloudflareAccessRedirectDetails(from: location) else {
            return "Cloudflare Access rejected the request to /\(endpoint). "
                + "Your service token may be invalid, expired, or not associated with the correct Access policy. "
                + "Try 'Login with Browser' instead, or verify your service token in the Cloudflare Zero Trust dashboard."
        }
        var message = "Cloudflare Access rejected the request to /\(endpoint)."
        if details.serviceTokenStatus == false {
            message +=
                " Cloudflare reported service_token_status=false, meaning the service token was not accepted for this Access application."
        }
        if let authStatus = details.authStatus, !authStatus.isEmpty, authStatus != "NONE" {
            message += " auth_status=\(authStatus)."
        }
        message += " Check the Zero Trust Access policy for this app and ensure it includes a Service Auth rule for your service token."
        return message
    }

    private func decodeCloudflareAccessRedirectDetails(from location: String) -> CloudflareAccessRedirectDetails? {
        guard let components = URLComponents(string: location),
            let metaToken = components.queryItems?.first(where: { $0.name == "meta" })?.value
        else {
            return nil
        }
        let segments = metaToken.split(separator: ".")
        guard segments.count >= 2,
            let payload = base64URLDecode(String(segments[1])),
            let details = try? JSONDecoder().decode(CloudflareAccessRedirectDetails.self, from: payload)
        else {
            return nil
        }
        return details
    }

    private func base64URLDecode(_ value: String) -> Data? {
        var base64 = value.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        let padding = base64.count % 4
        if padding != 0 { base64 += String(repeating: "=", count: 4 - padding) }
        return Data(base64Encoded: base64)
    }

    private struct CloudflareAccessRedirectDetails: Decodable {
        let authStatus: String?
        let serviceTokenStatus: Bool?
        private enum CodingKeys: String, CodingKey {
            case authStatus = "auth_status"
            case serviceTokenStatus = "service_token_status"
        }
    }

    private func send(_ path: String, method: String, body: Data?, query: [URLQueryItem]?) async throws -> (Data, HTTPURLResponse) {
        guard let apiBase else { throw ProviderError.invalidURL }
        var components = URLComponents(url: apiBase.appendingPathComponent(path), resolvingAgainstBaseURL: false)
        components?.queryItems = query
        guard let url = components?.url else { throw ProviderError.invalidURL }

        var request = URLRequest(url: url)
        request.httpMethod = method
        applyCustomHeaders(&request)
        if let token = connection.token { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        if let body {
            request.httpBody = body
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }

        let (data, response) = try await (session ?? InsecureURLSession.shared).data(for: request)
        guard let http = response as? HTTPURLResponse else { throw ProviderError.invalidResponse }
        return (data, http)
    }

    func validateConnection() async throws -> Bool {
        try EnveProvenance.checkServerAddress(connection.url)
        try await ensureValidToken()
        let (_, http) = try await perform("auth/me")
        let ok = http.statusCode == 200
        if ok {
            connection.isConnected = true
            connection.lastVerified = Date()
        }
        return ok
    }

    private struct LibraryDTO: Decodable { let id: Int; let name: String }

    private struct FileDTO: Decodable, Sendable {
        let id: Int
        let format: String?
        let role: String?
        let durationSeconds: Double?
        let filename: String?
        let mediaOverlay: MediaOverlayDTO?

        var isAudio: Bool { ["m4b", "mp3", "m4a", "opus", "ogg", "flac"].contains(format?.lowercased() ?? "") }
        var isReadable: Bool {
            ["epub", "kepub", "pdf", "cbz", "cbr", "cb7", "mobi", "azw3", "azw", "fb2", "djvu"].contains(format?.lowercased() ?? "")
        }
        var isContent: Bool { ["primary", "content"].contains(role ?? "") && (isAudio || isReadable) }
    }

    private struct MediaOverlayDTO: Decodable, Sendable {
        let available: Bool
        let durationSeconds: Double?
    }

    private struct BooksPageDTO: Decodable {
        let items: [BookCardDTO]
        let total: Int
        let page: Int
        let size: Int
        let rejectedItems: [RejectedContentCandidate]
        var rawItemCount: Int { items.count + rejectedItems.count }

        private enum CodingKeys: String, CodingKey {
            case items, total, page, size
        }

        init(from decoder: Decoder) throws {
            let container = try decoder.container(keyedBy: CodingKeys.self)
            let items = try container.decode(LossyDecodableArray<BookCardDTO>.self, forKey: .items)
            self.items = items.values
            rejectedItems = items.rejectedItems
            total = try container.decode(Int.self, forKey: .total)
            page = try container.decode(Int.self, forKey: .page)
            size = try container.decode(Int.self, forKey: .size)
        }
    }

    private struct SeriesIndex: Decodable, Sendable {
        let value: String

        init(from decoder: Decoder) throws {
            let container = try decoder.singleValueContainer()
            if let text = try? container.decode(String.self) {
                value = text
            } else {
                value = try container.decode(Decimal.self).description
            }
        }
    }

    private struct BookCardDTO: Decodable, Sendable {
        let id: Int
        let libraryId: Int?
        let title: String?
        let subtitle: String?
        let authors: [String]?
        let narrators: [String]?
        let seriesName: String?
        let seriesIndex: SeriesIndex?
        let publishedYear: Int?
        let language: String?
        let genres: [String]?
        let rating: Double?
        let publisher: String?
        let isbn13: String?
        let hasCover: Bool?
        let addedAt: Date?
        let files: [FileDTO]?
        let readingProgress: Double?
        let readStatus: ReadStatusDTO?
    }

    private struct ChapterDTO: Decodable { let title: String; let startMs: Double }
    private struct NarratorDTO: Decodable { let name: String }
    private struct AuthorDTO: Decodable { let name: String }
    private struct AudioMetadataDTO: Decodable {
        let narrators: [NarratorDTO]?
        let durationSeconds: Double?
        let chapters: [ChapterDTO]?
    }

    private struct BookDetailDTO: Decodable {
        let id: Int
        let libraryId: Int?
        let title: String?
        let subtitle: String?
        let description: String?
        let isbn13: String?
        let publisher: String?
        let publishedYear: Int?
        let language: String?
        let seriesName: String?
        let seriesIndex: SeriesIndex?
        let authors: [AuthorDTO]?
        let genres: [String]?
        let rating: Double?
        let addedAt: Date?
        let hasCover: Bool?
        let coverSource: String?
        let files: [FileDTO]?
        let audioMetadata: AudioMetadataDTO?
        let readStatus: ReadStatusDTO?
    }

    private struct AudiobookManifestDTO: Decodable, Sendable {
        struct Asset: Decodable, Sendable {
            let assetId: String
            let sequence: Int
            let format: String
            let durationMs: Double?
            let sizeBytes: Int64?
            let etag: String?
        }

        struct ManifestChapter: Decodable, Sendable {
            let title: String
            let startMs: Double
        }

        let revision: String
        let assets: [Asset]
        let chapters: [ManifestChapter]
        let totalDurationMs: Double
    }

    private struct AudiobookPlaybackStateDTO: Decodable, Sendable {
        let assetId: String
        let positionMs: Double
        let percentage: Double?
        let revision: Int
        let manifestRevision: String
    }

    private struct FileProgressDTO: Decodable, Sendable {
        let cfi: String?
        let percentage: Double?
        let positionSeconds: Double?
        let updatedAt: Date?
        let textUpdatedAt: Date?
        let narrationUpdatedAt: Date?
        let mediaOverlayFragment: String?
        let mediaOverlaySectionIndex: Int?

        var textPositionUpdatedAt: Date? {
            textUpdatedAt ?? (narrationUpdatedAt == nil ? updatedAt : nil)
        }

        var usesNarration: Bool {
            guard let narrationUpdatedAt,
                narrationUpdatedAt >= (textPositionUpdatedAt ?? .distantPast),
                let mediaOverlayFragment, !mediaOverlayFragment.isEmpty,
                let mediaOverlaySectionIndex, mediaOverlaySectionIndex >= 0
            else { return false }
            return true
        }

        var positionUpdatedAt: Date? { usesNarration ? narrationUpdatedAt : textPositionUpdatedAt }

        var locator: String? {
            let fraction = min(max((percentage ?? 0) / 100, 0), 1)
            if usesNarration, let mediaOverlayFragment, let mediaOverlaySectionIndex {
                let fragment = mediaOverlayFragment.components(separatedBy: "#").last ?? mediaOverlayFragment
                let seconds = positionSeconds.flatMap { $0.isFinite && $0 >= 0 ? $0 : nil }
                var locations: [String: Any] = [
                    "totalProgression": fraction, "fragments": [fragment],
                    "enveSpineIndex": mediaOverlaySectionIndex, "enveNarration": true,
                ]
                if let seconds {
                    locations["enveSpokenTime"] = seconds
                } else if narrationUpdatedAt == textPositionUpdatedAt,
                    let cfi = EpubLocationBridge.canonicalFullEPUBCFI(cfi) {
                    locations["cfi"] = cfi
                    locations["enveSourceEngine"] = "foliate"
                    locations["envePreferTextAnchor"] = true
                    locations["enveNarration"] = false
                }
                return EpubCFI.jsonString(["href": "", "type": "application/xhtml+xml", "locations": locations])
            }
            return EpubLocationBridge.readiumLocator(
                href: nil, epubCFI: EpubLocationBridge.canonicalFullEPUBCFI(cfi),
                fraction: fraction, sourceEngine: .foliate
            )
        }
    }

    private struct CurrentlyReadingWidgetDTO: Decodable { let books: [CurrentlyReadingBookDTO] }

    private struct MeDTO: Decodable {
        let isSuperuser: Bool
        let permissions: [String]?
    }

    private struct CollectionDTO: Decodable {
        let id: Int
        let name: String
        let icon: String?
        let description: String?
        let syncToKobo: Bool
        let displayOrder: Int
        let bookCount: Int
        let memberCount: Int?
        let isOwner: Bool?
    }

    private struct CurrentlyReadingBookDTO: Decodable {
        let bookId: Int
        let progress: Double?
        let fileFormat: String?
        let fileId: Int?
    }

    private struct ReadStatusDTO: Decodable, Sendable {
        let status: String?
        let updatedAt: Date?
    }

    private struct ReadingSessionDTO: Decodable {
        let id: Int
        let startedAt: Date
        let endedAt: Date
        let durationSeconds: Int
        let progressDelta: Double?
        let endProgress: Double?
        let bookFileId: Int?
        let format: String?
    }

    private struct ReadingSessionsPageDTO: Decodable {
        let items: [ReadingSessionDTO]
        let total: Int
        let page: Int
        let pageSize: Int
    }

    private struct ReaderBookmarkDTO: Decodable {
        let id: Int
        let cfi: String?
        let title: String
        let positionSeconds: Double?
        let createdAt: Date
    }

    private struct ReaderAnnotationDTO: Decodable {
        let id: Int
        let cfi: String?
        let text: String
        let color: String
        let style: String
        let note: String?
        let chapterTitle: String?
        let createdAt: Date
    }

    private struct ActivityCandidate: Sendable {
        let card: BookCardDTO
        let status: BookOrbitReadStatus
        let statusUpdatedAt: Date
    }

    func fetchLibraries() async throws -> [Library] {
        let (data, http) = try await perform("libraries")
        guard http.statusCode == 200 else {
            throw ProviderError.serverError(
                "BookOrbit returned HTTP \(http.statusCode) for /api/v1/libraries. Check your server URL, credentials, and any reverse proxy or Access policy in front of BookOrbit."
            )
        }
        do {
            let libs = try Self.decoder.decode([LibraryDTO].self, from: data)
            return libs.map { Library(id: String($0.id), name: $0.name, type: "book", providerId: connection.id) }
        } catch {
            AppLogger.network.error("[BookOrbit] Could not decode /api/v1/libraries response: \(error.localizedDescription)")
            throw ProviderError.serverError(
                "BookOrbit /api/v1/libraries returned 200 but the response could not be decoded as the expected JSON. The server may be running an unsupported version."
            )
        }
    }

    func fetchBooks(libraryId: String) async throws -> [Book] {
        var all: [Book] = []
        let source = try await makeCatalogBatchSource(
            libraryId: libraryId,
            resumeAfter: nil,
            expectedSnapshotIdentifier: nil
        )
        while let batch = try await source.next() { all.append(contentsOf: batch.books) }
        AppLogger.player.info("[BookOrbit] Fetched \(all.count) books from library \(libraryId)")
        return all
    }

    func makeCatalogBatchSource(
        libraryId: String,
        resumeAfter: String?,
        expectedSnapshotIdentifier: String?
    ) async throws -> LibraryCatalogBatchSource {
        let firstPage = try await fetchCatalogPage(libraryId: libraryId, page: 0)
        return LibraryCatalogBatchSource.paged(
            firstPage: firstPage,
            pageSize: 200,
            pageConcurrency: 6,
            resumeAfter: resumeAfter,
            expectedSnapshotIdentifier: expectedSnapshotIdentifier,
            fetchPage: { try await self.fetchCatalogPage(libraryId: libraryId, page: $0) }
        )
    }

    private func fetchCatalogPage(libraryId: String, page: Int) async throws -> LibraryCatalogPage {
        guard let libraryId = Int(libraryId) else { throw ProviderError.invalidURL }
        guard page <= 250 else {
            throw ProviderError.serverError("BookOrbit's catalog API cannot read beyond page 250")
        }
        let pageSize = 200
        let body = try JSONSerialization.data(withJSONObject: [
            "pagination": ["page": page, "size": pageSize],
            "sort": [["field": "addedAt", "dir": "asc"]]
        ])
        let (data, http) = try await perform("libraries/\(libraryId)/books", method: "POST", body: body)
        guard (200...299).contains(http.statusCode) else {
            throw ProviderError.serverError("BookOrbit returned HTTP \(http.statusCode) for library \(libraryId), page \(page)")
        }
        let result = try Self.decoder.decode(BooksPageDTO.self, from: data)
        updateRejectedContent(result, libraryId: String(libraryId), fallbackScope: "page-\(page)")
        return LibraryCatalogPage(
            books: result.items.flatMap { cards($0, libraryId: String(libraryId)) },
            totalCount: result.total,
            isLast: result.rawItemCount < pageSize || (page + 1) * pageSize >= result.total,
            isComplete: result.rejectedItems.isEmpty,
            sourceBookIDs: Set(result.items.map { "\(connection.id)_\($0.id)" })
        )
    }

    func fetchRecentBooks(libraryId: String, limit: Int) async throws -> [Book] {
        guard let libIdInt = Int(libraryId) else { throw ProviderError.invalidURL }
        let cappedLimit = max(1, min(limit, 200))

        let body = try JSONSerialization.data(withJSONObject: [
            "pagination": ["page": 0, "size": cappedLimit],
            "sort": [["field": "addedAt", "dir": "desc"]]
        ])
        let (data, http) = try await perform("libraries/\(libIdInt)/books", method: "POST", body: body)
        guard (200...299).contains(http.statusCode) else {
            throw ProviderError.serverError("BookOrbit returned HTTP \(http.statusCode) for recent books")
        }
        let pageDTO = try Self.decoder.decode(BooksPageDTO.self, from: data)
        updateRejectedContent(pageDTO, libraryId: libraryId, fallbackScope: "recent-page-0")
        return pageDTO.items.flatMap { cards($0, libraryId: libraryId) }
    }

    private func updateRejectedContent(
        _ page: BooksPageDTO,
        libraryId: String,
        fallbackScope: String
    ) {
        rejectedContent.update(
            connection: connection,
            libraryId: libraryId,
            acceptedItemIdentifiers: Set(page.items.map { String($0.id) }),
            rejectedItems: page.rejectedItems,
            fallbackScope: fallbackScope
        )
    }

    func fetchCollections(libraryId: String?) async throws -> [Collection] {
        let (data, http) = try await perform("collections")
        guard http.statusCode == 200 else {
            throw ProviderError.serverError("BookOrbit returned HTTP \(http.statusCode) for collections")
        }
        let editable = (try? await currentUserIsAdmin()) == true
        return try Self.decoder.decode([CollectionDTO].self, from: data)
            .sorted { lhs, rhs in
                lhs.displayOrder == rhs.displayOrder
                    ? lhs.name.localizedCaseInsensitiveCompare(rhs.name) == .orderedAscending
                    : lhs.displayOrder < rhs.displayOrder
            }
            .map { collection($0, editable: editable) }
    }

    func fetchCollectionBooks(
        collectionId: String,
        page: Int,
        size: Int = 60,
        query: String? = nil
    ) async throws -> CollectionPage {
        guard let id = Int(collectionId) else { throw ProviderError.invalidURL }
        var queryItems = [
            URLQueryItem(name: "page", value: String(max(0, page))),
            URLQueryItem(name: "size", value: String(min(max(1, size), 100))),
        ]
        if let query, !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            queryItems.append(URLQueryItem(name: "q", value: query))
        }
        let (data, http) = try await perform("collections/\(id)/books", query: queryItems)
        guard http.statusCode == 200 else {
            throw ProviderError.serverError("BookOrbit returned HTTP \(http.statusCode) for collection books")
        }
        let result = try Self.decoder.decode(BooksPageDTO.self, from: data)
        return CollectionPage(
            books: result.items.flatMap { cards($0, libraryId: "") },
            total: result.total,
            page: result.page,
            size: result.size
        )
    }

    func collectionsContaining(bookId: String) async throws -> [(collection: Collection, containsBook: Bool)] {
        let bookId = Self.remoteBookID(bookId)
        guard Int(bookId) != nil else { return [] }
        let (data, http) = try await perform("collections", query: [URLQueryItem(name: "bookIds", value: bookId)])
        guard http.statusCode == 200 else {
            throw ProviderError.serverError("BookOrbit returned HTTP \(http.statusCode) for collection membership")
        }
        let editable = try await currentUserIsAdmin()
        return try Self.decoder.decode([CollectionDTO].self, from: data).map {
            (collection($0, editable: editable), $0.memberCount == 1)
        }
    }

    func currentUserIsAdmin(force: Bool = false) async throws -> Bool {
        if !force, let cachedAdminStatus { return cachedAdminStatus }
        let (data, http) = try await perform("auth/me")
        guard http.statusCode == 200 else {
            throw ProviderError.serverError("BookOrbit returned HTTP \(http.statusCode) for account details")
        }
        let isAdmin = try Self.decoder.decode(MeDTO.self, from: data).isSuperuser
        cachedAdminStatus = isAdmin
        return isAdmin
    }

    func createCollection(_ edit: CollectionEdit) async throws -> Collection {
        let body = try collectionBody(edit)
        let (data, http) = try await perform("collections", method: "POST", body: body)
        guard http.statusCode == 200 || http.statusCode == 201 else {
            throw ProviderError.serverError("BookOrbit returned HTTP \(http.statusCode) while creating the collection")
        }
        return collection(try Self.decoder.decode(CollectionDTO.self, from: data), editable: true)
    }

    func updateCollection(id: String, edit: CollectionEdit) async throws -> Collection {
        guard let remoteId = Int(id) else { throw ProviderError.invalidURL }
        let (data, http) = try await perform("collections/\(remoteId)", method: "PATCH", body: try collectionBody(edit))
        guard http.statusCode == 200 else {
            throw ProviderError.serverError("BookOrbit returned HTTP \(http.statusCode) while updating the collection")
        }
        return collection(try Self.decoder.decode(CollectionDTO.self, from: data), editable: true)
    }

    func deleteCollection(id: String) async throws {
        guard let remoteId = Int(id) else { throw ProviderError.invalidURL }
        let (_, http) = try await perform("collections/\(remoteId)", method: "DELETE")
        guard (200...299).contains(http.statusCode) else {
            throw ProviderError.serverError("BookOrbit returned HTTP \(http.statusCode) while deleting the collection")
        }
    }

    func addBooks(_ bookIds: [String], toCollection id: String) async throws {
        try await mutateCollectionBooks(bookIds, collectionId: id, method: "POST")
    }

    func removeBooks(_ bookIds: [String], fromCollection id: String) async throws {
        try await mutateCollectionBooks(bookIds, collectionId: id, method: "DELETE")
    }

    func canSyncSavedBooks() async throws -> Bool {
        try await validateConnection()
    }

    private func ownedCollections() async throws -> [Collection] {
        let (data, http) = try await perform("collections")
        guard http.statusCode == 200 else { throw ProviderError.invalidResponse }
        return try Self.decoder.decode([CollectionDTO].self, from: data)
            .filter { $0.isOwner == true }
            .map { collection($0, editable: true) }
    }

    func relatedSavedBookIDs(for book: Book) -> Set<String> {
        var ids: Set<String> = [book.uniqueId]
        let prefix = "bookorbit:\(book.providerId.uuidString):"
        if let linkedID = book.linkedAudiobookStableId, linkedID.hasPrefix(prefix) {
            ids.insert("\(book.providerId)_\(linkedID.dropFirst(prefix.count))")
        }
        return ids
    }

    func fetchSavedBookIDs(libraryIds: Set<String>) async throws -> [SavedBookList: Set<String>] {
        let collections = try await ownedCollections()
        var snapshot: [SavedBookList: Set<String>] = [:]
        for list in SavedBookList.allCases {
            let name = list == .favorites ? "Enve Favorites" : "Enve For Later"
            guard let collection = collections.first(where: {
                $0.name.localizedCaseInsensitiveCompare(name) == .orderedSame
            }), let remoteId = collection.remoteId else {
                snapshot[list] = []
                continue
            }

            var ids = Set<String>()
            var remoteIDs = Set<String>()
            var page = 0
            var expectedTotal: Int?
            repeat {
                guard page < 500 else { throw ProviderError.invalidResponse }
                let result = try await fetchCollectionBooks(collectionId: remoteId, page: page, size: 100)
                guard result.page == page,
                      result.total == (expectedTotal ?? result.total),
                      !result.books.isEmpty || result.total == 0
                else { throw ProviderError.invalidResponse }
                expectedTotal = result.total
                ids.formUnion(result.books.map(\.id))
                remoteIDs.formUnion(result.books.map { Self.remoteBookID($0.id) })
                page += 1
            } while remoteIDs.count < (expectedTotal ?? 0)
            guard remoteIDs.count == collection.bookCount else { throw ProviderError.invalidResponse }
            snapshot[list] = ids
        }
        return snapshot
    }

    func setSavedBook(_ book: Book, list: SavedBookList, saved: Bool) async throws {
        let name = list == .favorites ? "Enve Favorites" : "Enve For Later"
        let collection = try await ownedCollections().first {
            $0.name.localizedCaseInsensitiveCompare(name) == .orderedSame
        }
        let target: Collection
        if let collection {
            target = collection
        } else if saved {
            target = try await createCollection(
                CollectionEdit(
                    name: name,
                    description: nil,
                    icon: list == .favorites ? "FolderHeart" : "Bookmark",
                    syncToKobo: false
                )
            )
        } else {
            return
        }
        guard let remoteId = target.remoteId else { throw ProviderError.invalidResponse }
        if try await collectionsContaining(bookId: book.id).first(where: { $0.collection.id == target.id })?.containsBook == saved {
            return
        }
        if saved {
            try await addBooks([book.id], toCollection: remoteId)
        } else {
            try await removeBooks([book.id], fromCollection: remoteId)
        }
    }

    func reorderCollections(_ ids: [String]) async throws {
        let order = ids.enumerated().compactMap { index, id -> [String: Int]? in
            guard let remoteId = Int(id) else { return nil }
            return ["id": remoteId, "displayOrder": index]
        }
        let body = try JSONSerialization.data(withJSONObject: ["order": order])
        let (_, http) = try await perform("collections/reorder", method: "POST", body: body)
        guard (200...299).contains(http.statusCode) else {
            throw ProviderError.serverError("BookOrbit returned HTTP \(http.statusCode) while reordering collections")
        }
    }

    private func collection(_ dto: CollectionDTO, editable: Bool) -> Collection {
        Collection(
            id: "bookorbit-\(connection.id.uuidString)-\(dto.id)",
            name: dto.name,
            description: dto.description,
            books: [],
            bookCount: dto.bookCount,
            iconName: "folder.fill",
            color: "orange",
            providerId: connection.id,
            remoteId: String(dto.id),
            serverIcon: dto.icon,
            syncToKobo: dto.syncToKobo,
            displayOrder: dto.displayOrder,
            isServerEditable: editable || dto.isOwner == true
        )
    }

    private func collectionBody(_ edit: CollectionEdit) throws -> Data {
        var body: [String: Any] = [
            "name": edit.name.trimmingCharacters(in: .whitespacesAndNewlines),
            "icon": edit.icon,
            "syncToKobo": edit.syncToKobo,
        ]
        if let description = edit.description?.trimmingCharacters(in: .whitespacesAndNewlines), !description.isEmpty {
            body["description"] = description
        }
        return try JSONSerialization.data(withJSONObject: body)
    }

    private func mutateCollectionBooks(_ bookIds: [String], collectionId: String, method: String) async throws {
        guard let remoteId = Int(collectionId) else { throw ProviderError.invalidURL }
        let ids = bookIds.compactMap { Int(Self.remoteBookID($0)) }
        guard !ids.isEmpty else { return }
        let body = try JSONSerialization.data(withJSONObject: ["bookIds": Array(Set(ids))])
        let (_, http) = try await perform("collections/\(remoteId)/books", method: method, body: body)
        guard (200...299).contains(http.statusCode) else {
            throw ProviderError.serverError("BookOrbit returned HTTP \(http.statusCode) while changing collection membership")
        }
    }

    func fetchSmartScopes() async throws -> [SmartScope] {
        let scopes: [SmartScope] = try await requestJSON("smart-scopes")
        return scopes.sorted {
            ($0.displayOrder ?? .max, $0.name.lowercased(), $0.id) < ($1.displayOrder ?? .max, $1.name.lowercased(), $1.id)
        }
    }

    func fetchSmartScopeBooks(scopeId: Int, query: SmartScopeQuery) async throws -> CollectionPage {
        let body = try JSONSerialization.data(withJSONObject: query.body)
        let result: BooksPageDTO = try await requestJSON("smart-scopes/\(scopeId)/books/query", method: "POST", body: body)
        return CollectionPage(
            books: result.items.flatMap { cards($0, libraryId: $0.libraryId.map(String.init) ?? "") },
            total: result.total,
            page: result.page,
            size: result.size
        )
    }

    func fetchBookDockAccess() async throws -> BookDockAccess {
        let (data, http) = try await perform("auth/me")
        guard http.statusCode == 200 else {
            throw ProviderError.serverError("BookOrbit returned HTTP \(http.statusCode) for account details")
        }
        let me = try Self.decoder.decode(MeDTO.self, from: data)
        cachedAdminStatus = me.isSuperuser
        let permissions = Set(me.permissions ?? [])
        let all = me.isSuperuser || permissions.contains("*")
        return BookDockAccess(
            canUse: all || permissions.contains("book_dock_access"),
            canFinalize: all || (permissions.contains("book_dock_access") && permissions.contains("library_upload")),
            managesAll: all || permissions.contains("manage_book_dock")
        )
    }

    func fetchBookDockFiles(_ query: BookDockQuery) async throws -> BookDockPage {
        let data = try await bookDockRequest("book-dock/files", query: query.queryItems)
        let page = try Self.decoder.decode(BookDockPageDTO.self, from: data)
        let raw = (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?["items"] as? [[String: Any]]
        let items = page.items.enumerated().map { index, file in
            Self.attachingSelectedMetadata(to: file, from: raw.flatMap { $0.indices.contains(index) ? $0[index] : nil })
        }
        return BookDockPage(items: items, total: page.total, page: page.page, size: page.size)
    }

    func fetchBookDockFile(id: Int) async throws -> BookDockFile {
        try Self.bookDockFile(from: try await bookDockRequest("book-dock/files/\(id)"))
    }

    func fetchBookDockSummary() async throws -> BookDockSummary {
        try Self.decoder.decode(BookDockSummary.self, from: try await bookDockRequest("book-dock/summary"))
    }

    func fetchBookDockDestinations() async throws -> [BookDockDestination] {
        let libraries: [BookDockDestination] = try await requestJSON("libraries")
        return libraries.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    func uploadBookDockFile(at fileURL: URL, filename: String) async throws -> BookDockFile {
        try await ensureValidToken()
        let boundary = "enve-\(UUID().uuidString)"
        let bodyURL = try await Task.detached(priority: .utility) {
            try BookOrbitProvider.multipartBody(fileURL: fileURL, filename: filename, boundary: boundary)
        }.value
        defer { try? FileManager.default.removeItem(at: bodyURL) }

        var (data, http) = try await sendUpload("book-dock/upload", bodyURL: bodyURL, boundary: boundary)
        if http.statusCode == 401 {
            try await refreshAccessToken()
            (data, http) = try await sendUpload("book-dock/upload", bodyURL: bodyURL, boundary: boundary)
        }
        try guardJSON(data: data, response: http, endpoint: "book-dock/upload")
        try Self.requireBookDockSuccess(http, data: data, path: "book-dock/upload")
        return try Self.bookDockFile(from: data)
    }

    /// `selectedMetadata` replaces the server's chosen layer, so pass the previous raw object merged with the edits.
    func updateBookDockFile(
        id: Int,
        selectedMetadata: [String: Any]? = nil,
        target: (libraryId: Int, folderId: Int)? = nil
    ) async throws -> BookDockFile {
        var payload: [String: Any] = [:]
        if let selectedMetadata { payload["selectedMetadata"] = selectedMetadata }
        if let target {
            payload["targetLibraryId"] = target.libraryId
            payload["targetFolderId"] = target.folderId
        }
        let body = try JSONSerialization.data(withJSONObject: payload)
        return try Self.bookDockFile(from: try await bookDockRequest("book-dock/files/\(id)", method: "PATCH", body: body))
    }

    func setBookDockTarget(ids: [Int], libraryId: Int, folderId: Int) async throws -> BookDockTargetResult {
        let body = try JSONSerialization.data(withJSONObject: [
            "fileIds": ids, "targetLibraryId": libraryId, "targetFolderId": folderId,
        ])
        return try Self.decoder.decode(
            BookDockTargetResult.self,
            from: try await bookDockRequest("book-dock/files/set-target", method: "POST", body: body)
        )
    }

    func applyFetchedBookDockMetadata(ids: [Int]) async throws -> BookDockApplyResult {
        let body = try JSONSerialization.data(withJSONObject: ["fileIds": ids])
        return try Self.decoder.decode(
            BookDockApplyResult.self,
            from: try await bookDockRequest("book-dock/files/apply-fetched", method: "POST", body: body)
        )
    }

    func refetchBookDockMetadata(id: Int) async throws {
        _ = try await bookDockRequest("book-dock/files/\(id)/refetch-metadata", method: "POST")
    }

    /// Files each staged item into its own chosen library and folder. The server rejects an empty selection.
    func finalizeBookDockFiles(ids: [Int]) async throws -> BookDockFinalizeResult {
        let body = try JSONSerialization.data(withJSONObject: ["fileIds": ids])
        return try Self.decoder.decode(
            BookDockFinalizeResult.self,
            from: try await bookDockRequest("book-dock/finalize", method: "POST", body: body)
        )
    }

    func discardBookDockFiles(ids: [Int]) async throws {
        guard !ids.isEmpty else { return }
        let body = try JSONSerialization.data(withJSONObject: ["fileIds": ids])
        _ = try await bookDockRequest("book-dock/files/discard", method: "POST", body: body)
    }

    private struct BookDockPageDTO: Decodable {
        let items: [BookDockFile]
        let total: Int
        let page: Int
        let size: Int
    }

    private func bookDockRequest(
        _ path: String,
        method: String = "GET",
        body: Data? = nil,
        query: [URLQueryItem]? = nil
    ) async throws -> Data {
        let (data, http) = try await perform(path, method: method, body: body, query: query)
        try Self.requireBookDockSuccess(http, data: data, path: path)
        return data
    }

    // A refused request must never read as an empty inbox.
    private static func requireBookDockSuccess(_ http: HTTPURLResponse, data: Data, path: String) throws {
        if http.statusCode == 403 { throw BookDockError.accessDenied(serverMessage(data: data)) }
        try requireSuccess(http, data: data, path: path)
    }

    private static func bookDockFile(from data: Data) throws -> BookDockFile {
        attachingSelectedMetadata(
            to: try decoder.decode(BookDockFile.self, from: data),
            from: try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        )
    }

    private static func attachingSelectedMetadata(to file: BookDockFile, from raw: [String: Any]?) -> BookDockFile {
        guard let selected = raw?["selectedMetadata"] as? [String: Any] else { return file }
        var file = file
        file.selectedMetadataJSON = try? JSONSerialization.data(withJSONObject: selected)
        return file
    }

    private func sendUpload(_ path: String, bodyURL: URL, boundary: String) async throws -> (Data, HTTPURLResponse) {
        guard let url = apiBase?.appendingPathComponent(path) else { throw ProviderError.invalidURL }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        applyCustomHeaders(&request)
        if let token = connection.token { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        request.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        let (data, response) = try await (session ?? InsecureURLSession.shared).upload(for: request, fromFile: bodyURL)
        guard let http = response as? HTTPURLResponse else { throw ProviderError.invalidResponse }
        return (data, http)
    }

    // Streamed to disk so a multi-gigabyte audiobook is never held in memory.
    private nonisolated static func multipartBody(fileURL: URL, filename: String, boundary: String) throws -> URL {
        let safeName = filename.components(separatedBy: CharacterSet(charactersIn: "\"\r\n\\/")).joined(separator: "_")
        let bodyURL = FileManager.default.temporaryDirectory.appendingPathComponent("\(boundary).multipart")
        guard FileManager.default.createFile(atPath: bodyURL.path, contents: nil) else {
            throw CocoaError(.fileWriteUnknown)
        }
        do {
            let output = try FileHandle(forWritingTo: bodyURL)
            defer { try? output.close() }
            let input = try FileHandle(forReadingFrom: fileURL)
            defer { try? input.close() }
            let header = "--\(boundary)\r\nContent-Disposition: form-data; name=\"file\"; filename=\"\(safeName)\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n"
            try output.write(contentsOf: Data(header.utf8))
            while let chunk = try input.read(upToCount: 1 << 20), !chunk.isEmpty {
                try output.write(contentsOf: chunk)
            }
            try output.write(contentsOf: Data("\r\n--\(boundary)--\r\n".utf8))
            return bodyURL
        } catch {
            try? FileManager.default.removeItem(at: bodyURL)
            throw error
        }
    }

    func fetchSeries(libraryId: String) async throws -> [Series] { [] }
    func fetchUserMediaProgress(libraryId: String) async throws -> [UserMediaProgress] {
        let now = Date()
        if now.timeIntervalSince(cachedContinueProgressAt) < 20 {
            return cachedContinueProgress
        }

        let widget: CurrentlyReadingWidgetDTO = try await requestDashboardWidget("currently-reading")
        let lookupIDs = Set(widget.books.flatMap { item in
            let primaryID = "\(connection.id)_\(item.bookId)"
            return [primaryID] + (item.fileId.map { [primaryID + Self.ebookSideIDSeparator + String($0)] } ?? [])
        })
        let storedBooks = await appState.bookStore.booksByAnyIds(lookupIDs)
        var entries: [UserMediaProgress] = []
        entries.reserveCapacity(widget.books.count)
        for (index, item) in widget.books.enumerated() {
            let uniqueId = "\(connection.id)_\(item.bookId)"
            let primary = appState.bookInMemory(uniqueId: uniqueId) ?? storedBooks[uniqueId]
            let companionID = item.fileId.map { uniqueId + Self.ebookSideIDSeparator + String($0) }
            let companion = companionID.flatMap { appState.bookInMemory(uniqueId: $0) ?? storedBooks[$0] }
            let isAudiobook = item.fileFormat.map { isAudio($0) } ?? (primary?.mediaType == .audiobook)
            let knownBook = isAudiobook ? primary : (companion ?? primary)
            if !isAudiobook, let fileID = item.fileId, let selectedID = knownBook?.audioFileIno,
                knownBook?.mediaType == .ebook, String(fileID) != selectedID { continue }
            if !isAudiobook, primary?.mediaType == .audiobook, companion == nil { continue }
            let localID = knownBook?.id ?? String(item.bookId)
            let exact = await fetchCurrentProgress(for: item, isAudiobook: isAudiobook)
            let progress = min(max((exact?.percentage ?? item.progress ?? 0) / 100.0, 0), 1)
            guard progress > 0.001, progress < 0.999 else { continue }

            let duration = max(knownBook?.duration ?? 0, 0)
            let currentTime: TimeInterval = isAudiobook ? (duration > 0 ? duration * progress : 1) : 0
            let rankedFallback = now.addingTimeInterval(-TimeInterval(index))

            entries.append(
                UserMediaProgress(
                    id: "bookorbit-\(localID)",
                    libraryItemId: localID,
                    providerId: connection.id,
                    episodeId: nil,
                    currentTime: currentTime,
                    progress: progress,
                    isFinished: false,
                    duration: duration,
                    lastUpdate: exact?.updatedAt ?? knownBook?.lastUpdate ?? rankedFallback,
                    ebookProgress: isAudiobook ? nil : progress,
                    epubLocator: isAudiobook ? nil : exact?.locator
                )
            )
        }

        cachedContinueProgress = entries
        cachedContinueProgressAt = now
        return entries
    }

    private func fetchCurrentProgress(
        for item: CurrentlyReadingBookDTO,
        isAudiobook: Bool
    ) async -> (percentage: Double?, updatedAt: Date?, locator: String?)? {
        if isAudiobook {
            guard let (data, http) = try? await perform("audiobooks/\(item.bookId)/playback-state"),
                http.statusCode == 200,
                let progress = try? Self.decoder.decode(AudiobookPlaybackStateDTO.self, from: data)
            else {
                return nil
            }
            return (progress.percentage, nil, nil)
        }

        guard let fileId = item.fileId,
            let (data, http) = try? await perform("books/files/\(fileId)/progress"),
            http.statusCode == 200,
            let progress = try? Self.decoder.decode(FileProgressDTO.self, from: data)
        else {
            return nil
        }
        return (progress.percentage, progress.positionUpdatedAt ?? .distantPast, progress.locator)
    }

    func fetchActivitySnapshot() async throws -> [ActivityRecord] {
        let libraries = try await fetchLibraries()
        let libraryIds: [String]
        if let selected = connection.selectedLibraryIds, !selected.isEmpty {
            libraryIds = libraries.map(\.id).filter { selected.contains($0) }
            guard !libraryIds.isEmpty else {
                throw ProviderError.serverError("BookOrbit selected libraries are unavailable")
            }
        } else {
            libraryIds = libraries.map(\.id)
        }

        var candidates: [ActivityCandidate] = []
        var seenBookIds = Set<Int>()
        let pageSize = 200
        let serverPageCeiling = 250

        for libraryId in libraryIds {
            guard let numericLibraryId = Int(libraryId) else {
                throw ProviderError.invalidURL
            }
            var page = 0
            var expectedTotal: Int?
            var libraryBookIds = Set<Int>()

            while true {
                let body = try JSONSerialization.data(withJSONObject: [
                    "filter": [
                        "type": "group",
                        "join": "AND",
                        "rules": [
                            [
                                "type": "rule",
                                "field": "readStatus",
                                "operator": "isNotEmpty",
                            ]
                        ],
                    ],
                    "pagination": ["page": page, "size": pageSize],
                ])
                let (data, http) = try await perform(
                    "libraries/\(numericLibraryId)/books",
                    method: "POST",
                    body: body
                )
                if http.statusCode == 400 {
                    throw ActivitySnapshotError.unsupported
                }
                guard (200...299).contains(http.statusCode) else {
                    throw ProviderError.serverError(
                        "BookOrbit returned HTTP \(http.statusCode) while fetching activity"
                    )
                }

                let response = try Self.decoder.decode(BooksPageDTO.self, from: data)
                if let expectedTotal, expectedTotal != response.total {
                    throw ProviderError.serverError("BookOrbit activity changed during refresh")
                }
                expectedTotal = response.total

                let missingStatusCount = response.items.filter { $0.readStatus?.status == nil }.count
                if missingStatusCount == response.items.count, !response.items.isEmpty, page == 0 {
                    throw ActivitySnapshotError.unsupported
                }
                guard missingStatusCount == 0 else {
                    throw ProviderError.serverError("BookOrbit returned an incomplete activity snapshot")
                }

                for card in response.items {
                    guard libraryBookIds.insert(card.id).inserted,
                        let rawStatus = card.readStatus?.status,
                        let status = BookOrbitReadStatus(rawValue: rawStatus)
                    else {
                        throw ProviderError.serverError("BookOrbit returned inconsistent activity rows")
                    }
                    guard seenBookIds.insert(card.id).inserted else { continue }
                    candidates.append(
                        ActivityCandidate(
                            card: card,
                            status: status,
                            statusUpdatedAt: card.readStatus?.updatedAt ?? .distantPast
                        )
                    )
                }

                if libraryBookIds.count == response.total { break }
                guard !response.items.isEmpty, page < serverPageCeiling else {
                    throw ProviderError.serverError("BookOrbit activity snapshot exceeded the server page limit")
                }
                page += 1
            }
        }

        let records = try await mapConcurrently(candidates) { candidate in
            let books = await self.cards(candidate.card, libraryId: candidate.card.libraryId.map(String.init) ?? "")
            var records: [ActivityRecord] = []
            for book in books {
                let exact = try await self.fetchActivityProgress(for: candidate, book: book)
                let fallback = book.hasAlternateFormat
                    ? 0 : (Book.normalizedFractionProgress(candidate.card.readingProgress.map { $0 / 100 }) ?? 0)
                records.append(ActivityRecord(
                    bookId: book.id,
                    status: candidate.status,
                    progress: exact?.progress ?? fallback,
                    epubCFI: exact?.cfi,
                    updatedAt: exact?.updatedAt ?? candidate.statusUpdatedAt,
                    rating: candidate.card.rating,
                    hasProgress: exact != nil || !book.hasAlternateFormat
                        || [.unread, .wantToRead, .read, .skimmed].contains(candidate.status),
                    epubLocator: exact?.locator
                ))
            }
            return records
        }
        return records.flatMap { $0 }
    }

    private func fetchActivityProgress(
        for candidate: ActivityCandidate, book: Book
    ) async throws -> (progress: Double, cfi: String?, updatedAt: Date?, locator: String?)? {
        switch candidate.status {
        case .reading, .rereading, .onHold, .abandoned:
            break
        case .unread, .wantToRead, .read, .skimmed:
            return nil
        }

        if book.mediaType == .audiobook {
            let (data, http) = try await perform("audiobooks/\(candidate.card.id)/playback-state")
            guard http.statusCode == 200 else {
                throw ProviderError.serverError(
                    "BookOrbit returned HTTP \(http.statusCode) for audiobook activity"
                )
            }
            let progress = try Self.decoder.decode(AudiobookPlaybackStateDTO?.self, from: data)
            guard let progress else { return nil }
            return (
                Book.normalizedFractionProgress(progress.percentage.map { $0 / 100 }) ?? 0,
                nil,
                candidate.statusUpdatedAt,
                nil
            )
        }

        guard let fileID = book.audioFileIno else { return nil }
        let (data, http) = try await perform("books/files/\(fileID)/progress")
        if http.statusCode == 204 || http.statusCode == 404 { return nil }
        guard http.statusCode == 200 else {
            throw ProviderError.serverError(
                "BookOrbit returned HTTP \(http.statusCode) for ebook activity"
            )
        }
        guard let progress = try Self.decoder.decode(FileProgressDTO?.self, from: data) else { return nil }
        if book.hasAlternateFormat, progress.percentage == 0, progress.cfi == nil,
            progress.positionUpdatedAt == nil { return nil }
        return (
            Book.normalizedFractionProgress(progress.percentage.map { $0 / 100 }) ?? 0,
            progress.cfi,
            progress.positionUpdatedAt ?? .distantPast,
            progress.locator
        )
    }

    private func mapConcurrently<Input: Sendable, Output: Sendable>(
        _ values: [Input],
        limit: Int = 6,
        transform: @escaping @Sendable (Input) async throws -> Output
    ) async throws -> [Output] {
        guard !values.isEmpty else { return [] }
        return try await withThrowingTaskGroup(of: (Int, Output).self) { group in
            var nextIndex = 0
            while nextIndex < min(limit, values.count) {
                let index = nextIndex
                group.addTask { (index, try await transform(values[index])) }
                nextIndex += 1
            }

            var results: [(Int, Output)] = []
            results.reserveCapacity(values.count)
            while let result = try await group.next() {
                results.append(result)
                if nextIndex < values.count {
                    let index = nextIndex
                    group.addTask { (index, try await transform(values[index])) }
                    nextIndex += 1
                }
            }
            return results.sorted { $0.0 < $1.0 }.map(\.1)
        }
    }

    func fetchFullBookDetails(bookId: String, libraryId: String) async throws -> Book {
        guard let idInt = Int(Self.remoteBookID(bookId)) else { throw ProviderError.invalidURL }
        let (data, http) = try await perform("books/\(idInt)")
        guard http.statusCode == 200 else { throw ProviderError.invalidResponse }
        let detail = try Self.decoder.decode(BookDetailDTO.self, from: data)
        let ebookFileID = bookId.components(separatedBy: Self.ebookSideIDSeparator).dropFirst().first.flatMap(Int.init)
        if let ebookFileID, !(detail.files ?? []).contains(where: { $0.id == ebookFileID && $0.isContent && $0.isReadable }) {
            throw ProviderError.serverError("BookOrbit ebook file unavailable")
        }
        return detailBook(detail, fallbackLibraryId: libraryId, ebookFileID: ebookFileID)
    }

    private func isAudio(_ format: String?) -> Bool {
        guard let f = format?.lowercased() else { return false }
        return ["m4b", "mp3", "m4a", "opus", "ogg", "flac"].contains(f)
    }

    private func preferredEbook(in files: [FileDTO]) -> FileDTO? {
        let readable = files.filter { $0.isContent && $0.isReadable }
        return (files.contains(where: { $0.isContent && $0.isAudio })
            ? readable.first(where: { $0.mediaOverlay?.available == true }) : nil)
            ?? readable.first(where: { $0.role == "primary" })
            ?? readable.first
    }

    private func cards(_ dto: BookCardDTO, libraryId: String) -> [Book] {
        let primary = card(dto, libraryId: libraryId)
        guard primary.mediaType == .audiobook, let ebookFile = preferredEbook(in: dto.files ?? []) else { return [primary] }
        return [primary, card(dto, libraryId: libraryId, ebookFileID: ebookFile.id)]
    }

    private func card(_ dto: BookCardDTO, libraryId: String, ebookFileID: Int? = nil) -> Book {
        let files = (dto.files ?? []).filter(\.isContent)
        let audioFiles = files.filter(\.isAudio)
        let ebookFile = ebookFileID.flatMap { id in files.first { $0.id == id } } ?? preferredEbook(in: files)
        let isAudiobook = !audioFiles.isEmpty && ebookFileID == nil
        let primaryFile =
            isAudiobook
            ? (audioFiles.first(where: { $0.role?.lowercased() == "content" }) ?? audioFiles.first)
            : ebookFile
        let coverURL = (dto.hasCover == true) ? coverURLString(bookId: dto.id).flatMap { URL(string: $0) } : nil

        let tracks: [AudioTrack]? = isAudiobook ? buildTracks(from: audioFiles, durations: false) : nil

        var book = Book(
            id: String(dto.id) + (ebookFileID.map { Self.ebookSideIDSeparator + String($0) } ?? ""),
            title: dto.title ?? "Untitled",
            author: dto.authors?.joined(separator: ", "),
            narrator: dto.narrators?.joined(separator: ", "),
            seriesInfo: dto.seriesName.map { SeriesInfo(name: $0, sequence: dto.seriesIndex?.value) },
            duration: nil,
            coverURL: coverURL,
            partKey: String(dto.id),
            audioFileIno: primaryFile.map { String($0.id) },
            audioFileInos: isAudiobook ? audioFiles.map { String($0.id) } : nil,
            audioTracks: tracks,
            dateAdded: dto.addedAt,
            description: nil,
            genres: dto.genres,
            publisher: dto.publisher,
            libraryId: libraryId,
            providerId: connection.id,
            backendId: connection.id.uuidString,
            source: .bookOrbit,
            publishedYear: dto.publishedYear,
            personalRating: pendingRating(bookId: dto.id) ?? dto.rating,
            language: dto.language
        )
        book.mediaType = isAudiobook ? .audiobook : .ebook
        book.ebookFormat = ebookFile?.format?.lowercased()
        book.hasAlternateFormat = !audioFiles.isEmpty && ebookFile != nil
        if book.hasAlternateFormat, let ebookFile {
            let counterpartID = String(dto.id) + (isAudiobook ? Self.ebookSideIDSeparator + String(ebookFile.id) : "")
            book.linkedAudiobookStableId = "bookorbit:\(connection.id.uuidString):\(counterpartID)"
        }
        if !isAudiobook, let overlay = ebookFile?.mediaOverlay, overlay.available {
            book.epub3Features = EPUB3Features(hasMediaOverlay: true, estimatedAudioDuration: overlay.durationSeconds)
        }
        let pendingStatus = pendingReadStatus(bookId: dto.id)
        if let status = pendingStatus ?? dto.readStatus?.status.flatMap(BookOrbitReadStatus.init(rawValue:)) {
            let progress = Book.normalizedFractionProgress(dto.readingProgress.map { $0 / 100 }) ?? 0
            book.serverReadStatus = status.rawValue.uppercased()
            book.isFinished = status == .read || status == .skimmed
            book.hideFromContinue = ![.unread, .reading, .rereading].contains(status)
            if !isAudiobook {
                book.ebookProgress = book.isFinished ? 1 : (pendingStatus == .unread ? 0 : (ebookFileID == nil ? progress : nil))
            }
            if pendingStatus == nil, let updatedAt = dto.readStatus?.updatedAt {
                book.lastUpdate = updatedAt
            }
        }
        return book
    }

    private func detailBook(_ dto: BookDetailDTO, fallbackLibraryId: String, ebookFileID: Int? = nil) -> Book {
        let files = (dto.files ?? []).filter(\.isContent)
        let audioFiles = files.filter(\.isAudio)
        let ebookFile = ebookFileID.flatMap { id in files.first { $0.id == id } } ?? preferredEbook(in: files)
        let isAudiobook = !audioFiles.isEmpty && ebookFileID == nil
        let primaryFile =
            isAudiobook
            ? (audioFiles.first(where: { $0.role?.lowercased() == "content" }) ?? audioFiles.first)
            : ebookFile
        let coverURL = (dto.hasCover == true || dto.coverSource != nil) ? coverURLString(bookId: dto.id).flatMap { URL(string: $0) } : nil

        let tracks = isAudiobook ? buildTracks(from: audioFiles, durations: true) : nil
        let totalDuration =
            dto.audioMetadata?.durationSeconds
            ?? (audioFiles.compactMap { $0.durationSeconds }.reduce(0, +))
        let chapters = isAudiobook ? makeChapters(dto.audioMetadata?.chapters, totalDuration: totalDuration) : nil
        let narrator = dto.audioMetadata?.narrators?.map { $0.name }.joined(separator: ", ")

        var book = Book(
            id: String(dto.id) + (ebookFileID.map { Self.ebookSideIDSeparator + String($0) } ?? ""),
            title: dto.title ?? "Untitled",
            author: dto.authors?.map { $0.name }.joined(separator: ", "),
            narrator: narrator,
            seriesInfo: dto.seriesName.map { SeriesInfo(name: $0, sequence: dto.seriesIndex?.value) },
            duration: isAudiobook ? totalDuration : nil,
            coverURL: coverURL,
            partKey: String(dto.id),
            audioFileIno: primaryFile.map { String($0.id) },
            audioFileInos: isAudiobook ? audioFiles.map { String($0.id) } : nil,
            audioTracks: tracks,
            dateAdded: dto.addedAt,
            description: dto.description,
            genres: dto.genres,
            chapters: chapters,
            publisher: dto.publisher,
            libraryId: dto.libraryId.map(String.init) ?? fallbackLibraryId,
            providerId: connection.id,
            backendId: connection.id.uuidString,
            source: .bookOrbit,
            publishedYear: dto.publishedYear,
            personalRating: pendingRating(bookId: dto.id) ?? dto.rating,
            language: dto.language
        )
        book.mediaType = isAudiobook ? .audiobook : .ebook
        book.ebookFormat = ebookFile?.format?.lowercased()
        book.hasAlternateFormat = !audioFiles.isEmpty && ebookFile != nil
        if book.hasAlternateFormat, let ebookFile {
            let counterpartID = String(dto.id) + (isAudiobook ? Self.ebookSideIDSeparator + String(ebookFile.id) : "")
            book.linkedAudiobookStableId = "bookorbit:\(connection.id.uuidString):\(counterpartID)"
        }
        if !isAudiobook, let overlay = ebookFile?.mediaOverlay, overlay.available {
            book.epub3Features = EPUB3Features(hasMediaOverlay: true, estimatedAudioDuration: overlay.durationSeconds)
        }
        let pendingStatus = pendingReadStatus(bookId: dto.id)
        if let status = pendingStatus ?? dto.readStatus?.status.flatMap(BookOrbitReadStatus.init(rawValue:)) {
            book.serverReadStatus = status.rawValue.uppercased()
            book.isFinished = status == .read || status == .skimmed
            book.hideFromContinue = ![.unread, .reading, .rereading].contains(status)
            if pendingStatus == nil, let updatedAt = dto.readStatus?.updatedAt {
                book.lastUpdate = updatedAt
            }
        }
        return book
    }

    private func buildTracks(from files: [FileDTO], durations: Bool) -> [AudioTrack] {
        var tracks: [AudioTrack] = []
        var offset: TimeInterval = 0
        let headers = getStreamingHeaders()
        for (index, file) in files.enumerated() {
            let dur = durations ? (file.durationSeconds ?? 0) : 0
            tracks.append(
                AudioTrack(
                    id: String(file.id),
                    index: index,
                    title: file.filename,
                    filePath: String(file.id),
                    contentUrl: nil,
                    duration: dur,
                    startOffset: offset,
                    format: file.format,
                    headers: headers
                )
            )
            offset += dur
        }
        return tracks
    }

    private func makeChapters(_ chapters: [ChapterDTO]?, totalDuration: TimeInterval) -> [Chapter]? {
        guard let chapters, !chapters.isEmpty else { return nil }
        let sorted = chapters.sorted { $0.startMs < $1.startMs }
        return sorted.enumerated().map { index, ch in
            let start = ch.startMs / 1000.0
            let end = index + 1 < sorted.count ? sorted[index + 1].startMs / 1000.0 : max(start, totalDuration)
            return Chapter(id: String(index), start: start, end: end, title: ch.title, index: index)
        }
    }

    func getAudioURL(for book: Book) -> URL? {
        if let contentUrl = book.audioTracks?.first?.contentUrl, let url = URL(string: contentUrl) {
            return url
        }
        return nil
    }

    func getStreamingHeaders() -> [String: String] {
        var headers: [String: String] = [:]
        if let custom = connection.customHeaders { for (k, v) in custom { headers[k] = v } }
        if let token = connection.token, !token.isEmpty { headers["Authorization"] = "Bearer \(token)" }
        return headers
    }

    func startPlaybackSession(for book: Book) async throws -> PlaybackSessionInfo {
        try await ensureValidToken()
        let detailed = (try? await fetchFullBookDetails(bookId: book.id, libraryId: book.libraryId)) ?? book
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidResponse }
        let manifest = try await fetchAudiobookManifest(bookId: bookId)
        let assets = manifest.assets.sorted { $0.sequence < $1.sequence }
        let sourceTracks = detailed.audioTracks ?? []
        guard !assets.isEmpty else { throw ProviderError.invalidResponse }

        var infos: [AudioTrackInfo] = []
        var offset: Double = 0
        for (index, asset) in assets.enumerated() {
            guard let contentUrl = audiobookAssetURL(bookId: bookId, assetId: asset.assetId)?.absoluteString else { continue }
            let sourceTrack = sourceTracks.indices.contains(index) ? sourceTracks[index] : nil
            let duration = max(0, (asset.durationMs ?? 0) / 1000)
            infos.append(
                AudioTrackInfo(
                    id: asset.assetId,
                    index: index,
                    startOffset: offset,
                    duration: duration,
                    contentUrl: contentUrl,
                    mimeType: Self.mimeType(forFormat: asset.format),
                    title: sourceTrack?.title ?? "Track \(index + 1)"
                )
            )
            offset += duration
        }

        let chapters: [Chapter]
        if !manifest.chapters.isEmpty {
            let ordered = manifest.chapters.sorted { $0.startMs < $1.startMs }
            let totalDuration = max(offset, manifest.totalDurationMs / 1000)
            chapters = ordered.enumerated().map { index, chapter in
                let start = chapter.startMs / 1000
                let end = index + 1 < ordered.count ? ordered[index + 1].startMs / 1000 : totalDuration
                return Chapter(id: String(index), start: start, end: max(start, end), title: chapter.title, index: index)
            }
        } else {
            chapters = infos.map {
                Chapter(
                    id: String($0.index),
                    start: $0.startOffset,
                    end: $0.startOffset + $0.duration,
                    title: $0.title ?? "Track \($0.index + 1)",
                    index: $0.index
                )
            }
        }
        return PlaybackSessionInfo(sessionId: "bookorbit:\(book.id)", audioTracks: infos, chapters: chapters)
    }

    private func fetchAudiobookManifest(bookId: Int) async throws -> AudiobookManifestDTO {
        let (data, http) = try await perform("audiobooks/\(bookId)/manifest")
        guard http.statusCode == 200 else {
            throw ProviderError.serverError("BookOrbit returned HTTP \(http.statusCode) for audiobook manifest")
        }
        return try Self.decoder.decode(AudiobookManifestDTO.self, from: data)
    }

    private static func mimeType(forFormat format: String?) -> String {
        switch format?.lowercased() {
        case "mp3": return "audio/mpeg"
        case "m4b", "m4a": return "audio/mp4"
        case "flac": return "audio/flac"
        case "ogg", "opus": return "audio/ogg"
        default: return "audio/mpeg"
        }
    }

    func updatePlaybackProgress(
        book: Book,
        sessionId: String?,
        currentTime: TimeInterval,
        isFinished: Bool,
        timeListened: TimeInterval
    ) async throws {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidResponse }

        let manifest = try await fetchAudiobookManifest(bookId: bookId)
        let assets = manifest.assets.sorted { $0.sequence < $1.sequence }
        let (asset, localPosition) = assetAndOffset(in: assets, globalPosition: currentTime)
        guard let asset else { throw ProviderError.invalidResponse }
        let currentState = try await fetchAudiobookPlaybackState(bookId: bookId)

        let body = try JSONSerialization.data(withJSONObject: [
            "assetId": asset.assetId,
            "positionMs": Int64(max(0, localPosition) * 1000),
            "capturedAt": ISO8601DateFormatter().string(from: Date()),
            "operationId": UUID().uuidString,
            "baseRevision": currentState?.revision ?? 0,
            "manifestRevision": manifest.revision,
        ])
        let (_, http) = try await perform("audiobooks/\(bookId)/playback-state", method: "PUT", body: body)
        guard (200...299).contains(http.statusCode) else {
            throw ProviderError.serverError("Failed to sync audio progress (HTTP \(http.statusCode))")
        }
        invalidateContinueCache()
    }

    private func fetchAudiobookPlaybackState(bookId: Int) async throws -> AudiobookPlaybackStateDTO? {
        let (data, http) = try await perform("audiobooks/\(bookId)/playback-state")
        if http.statusCode == 404 || http.statusCode == 204 { return nil }
        guard http.statusCode == 200 else { throw ProviderError.invalidResponse }
        return try Self.decoder.decode(AudiobookPlaybackStateDTO?.self, from: data)
    }

    private func assetAndOffset(
        in assets: [AudiobookManifestDTO.Asset],
        globalPosition: TimeInterval
    ) -> (asset: AudiobookManifestDTO.Asset?, offset: TimeInterval) {
        guard !assets.isEmpty else { return (nil, globalPosition) }
        var elapsed: TimeInterval = 0
        for asset in assets {
            let duration = max(0, (asset.durationMs ?? 0) / 1000)
            if globalPosition < elapsed + duration || asset.assetId == assets.last?.assetId {
                return (asset, min(max(0, globalPosition - elapsed), duration > 0 ? duration : .greatestFiniteMagnitude))
            }
            elapsed += duration
        }
        return (assets.last, max(0, globalPosition - elapsed))
    }

    func uploadHistorySession(_ session: HistorySession, for book: Book) async throws {
        guard session.source == .local, session.durationSeconds >= 10 else { return }
        let fetched = try? await fetchFullBookDetails(bookId: book.id, libraryId: book.libraryId)
        guard let fileId = try await historySessionFileId(for: session, book: fetched ?? book) else {
            throw fetched == nil ? ProviderError.invalidResponse : HistorySessionUploadError.noMatchingFile
        }

        let wallClockSeconds = max(0, Int(session.endTime.timeIntervalSince(session.startTime)))
        let durationSeconds = min(session.durationSeconds, wallClockSeconds)
        guard durationSeconds >= 10 else { return }

        var payload: [String: Any] = [
            "sessionId": String("enve-\(session.id)".prefix(64)),
            "startedAt": Self.sessionDateFormatter.string(from: session.startTime),
            "endedAt": Self.sessionDateFormatter.string(from: session.endTime),
            "durationSeconds": durationSeconds,
        ]
        if let progressDelta = session.progressDelta {
            payload["progressDelta"] = min(max(progressDelta * 100, -100), 100)
        }
        if let endProgress = session.endProgress {
            payload["endProgress"] = min(max(endProgress * 100, 0), 100)
        }

        let body = try JSONSerialization.data(withJSONObject: payload)
        let (_, http) = try await perform("books/files/\(fileId)/sessions", method: "POST", body: body)
        guard http.statusCode == 204 else {
            throw ProviderError.serverError("Failed to sync BookOrbit reading session (HTTP \(http.statusCode))")
        }
    }

    func fetchReadingSessions(for book: Book) async throws -> [ReadingSessionRecord] {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        var records: [ReadingSessionRecord] = []
        var loaded = 0
        var page = 1

        while true {
            let (data, http) = try await perform(
                "books/\(bookId)/sessions",
                query: [
                    URLQueryItem(name: "page", value: String(page)),
                    URLQueryItem(name: "pageSize", value: "100"),
                    URLQueryItem(name: "sortBy", value: "startedAt"),
                    URLQueryItem(name: "sortDir", value: "desc"),
                ]
            )
            guard http.statusCode == 200 else {
                throw ProviderError.serverError("Failed to fetch BookOrbit reading sessions (HTTP \(http.statusCode))")
            }
            let response = try Self.decoder.decode(ReadingSessionsPageDTO.self, from: data)
            records.append(
                contentsOf: response.items.filter { record in
                    guard book.hasAlternateFormat || book.id.contains(Self.ebookSideIDSeparator) else { return true }
                    if let fileID = record.bookFileId {
                        return book.mediaType == .ebook
                            ? String(fileID) == book.audioFileIno
                            : (book.audioFileInos ?? []).contains(String(fileID))
                    }
                    if let format = record.format { return isAudio(format) == (book.mediaType == .audiobook) }
                    return !book.id.contains(Self.ebookSideIDSeparator)
                }.map {
                    ReadingSessionRecord(
                        id: $0.id,
                        startedAt: $0.startedAt,
                        endedAt: $0.endedAt,
                        durationSeconds: $0.durationSeconds,
                        progressDelta: $0.progressDelta,
                        endProgress: $0.endProgress
                    )
                }
            )
            loaded += response.items.count
            guard loaded < response.total, !response.items.isEmpty else { break }
            page += 1
        }
        return records
    }

    func fetchReaderBookmarks(for book: Book) async throws -> [ReaderBookmarkRecord] {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        let (data, http) = try await perform("books/\(bookId)/bookmarks")
        guard http.statusCode == 200 else {
            throw ProviderError.serverError("Failed to fetch BookOrbit bookmarks (HTTP \(http.statusCode))")
        }
        return try Self.decoder.decode([ReaderBookmarkDTO].self, from: data)
            .filter { bookmark in
                !book.hasAlternateFormat || (bookmark.positionSeconds != nil && bookmark.cfi == nil) == (book.mediaType == .audiobook)
            }
            .map(Self.readerBookmarkRecord)
    }

    func createReaderBookmark(for book: Book, bookmark: Bookmark) async throws -> ReaderBookmarkRecord {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        var payload: [String: Any] = ["title": String(bookmark.title.prefix(500))]
        if bookmark.mediaType == .audiobook {
            payload["positionSeconds"] = max(0, bookmark.position)
        } else if let cfi = Self.extractCFI(from: bookmark.locator) {
            payload["cfi"] = cfi
        } else {
            throw ProviderError.noCFI
        }
        let (data, http) = try await perform(
            "books/\(bookId)/bookmarks",
            method: "POST",
            body: try JSONSerialization.data(withJSONObject: payload)
        )
        guard (200...201).contains(http.statusCode) else {
            throw ProviderError.serverError("Failed to create BookOrbit bookmark (HTTP \(http.statusCode))")
        }
        return Self.readerBookmarkRecord(try Self.decoder.decode(ReaderBookmarkDTO.self, from: data))
    }

    func replaceReaderBookmark(for book: Book, bookmark: Bookmark, remoteId: Int) async throws -> ReaderBookmarkRecord {
        try await deleteReaderBookmark(for: book, remoteId: remoteId)
        return try await createReaderBookmark(for: book, bookmark: bookmark)
    }

    func deleteReaderBookmark(for book: Book, remoteId: Int) async throws {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        let (_, http) = try await perform("books/\(bookId)/bookmarks/\(remoteId)", method: "DELETE")
        guard http.statusCode == 204 || http.statusCode == 404 else {
            throw ProviderError.serverError("Failed to delete BookOrbit bookmark (HTTP \(http.statusCode))")
        }
    }

    func fetchReaderAnnotations(for book: Book) async throws -> [ReaderAnnotationRecord] {
        if book.hasAlternateFormat, book.mediaType == .audiobook { return [] }
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        let (data, http) = try await perform("books/\(bookId)/annotations")
        guard http.statusCode == 200 else {
            throw ProviderError.serverError("Failed to fetch BookOrbit annotations (HTTP \(http.statusCode))")
        }
        return try Self.decoder.decode([ReaderAnnotationDTO].self, from: data).map(Self.readerAnnotationRecord)
    }

    func createReaderAnnotation(for book: Book, annotation: ReaderAnnotation) async throws -> ReaderAnnotationRecord {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        guard let cfi = Self.extractCFI(from: annotation.locator) else { throw ProviderError.noCFI }
        var payload: [String: Any] = [
            "cfi": cfi,
            "text": annotation.text,
            "color": String(annotation.colorHex.prefix(20)),
            "style": annotation.style.rawValue,
        ]
        if let note = annotation.note { payload["note"] = note }
        if let chapterTitle = annotation.chapterTitle {
            payload["chapterTitle"] = String(chapterTitle.prefix(500))
        }
        let (data, http) = try await perform(
            "books/\(bookId)/annotations",
            method: "POST",
            body: try JSONSerialization.data(withJSONObject: payload)
        )
        guard (200...201).contains(http.statusCode) else {
            throw ProviderError.serverError("Failed to create BookOrbit annotation (HTTP \(http.statusCode))")
        }
        return Self.readerAnnotationRecord(try Self.decoder.decode(ReaderAnnotationDTO.self, from: data))
    }

    func updateReaderAnnotation(for book: Book, annotation: ReaderAnnotation, remoteId: Int) async throws -> ReaderAnnotationRecord {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        let payload: [String: Any] = [
            "note": annotation.note ?? NSNull(),
            "color": String(annotation.colorHex.prefix(20)),
            "style": annotation.style.rawValue,
        ]
        let (data, http) = try await perform(
            "books/\(bookId)/annotations/\(remoteId)",
            method: "PATCH",
            body: try JSONSerialization.data(withJSONObject: payload)
        )
        guard http.statusCode == 200 else {
            throw ProviderError.serverError("Failed to update BookOrbit annotation (HTTP \(http.statusCode))")
        }
        return Self.readerAnnotationRecord(try Self.decoder.decode(ReaderAnnotationDTO.self, from: data))
    }

    func deleteReaderAnnotation(for book: Book, remoteId: Int) async throws {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        let (_, http) = try await perform("books/\(bookId)/annotations/\(remoteId)", method: "DELETE")
        guard http.statusCode == 204 || http.statusCode == 404 else {
            throw ProviderError.serverError("Failed to delete BookOrbit annotation (HTTP \(http.statusCode))")
        }
    }

    private func historySessionFileId(for session: HistorySession, book: Book) async throws -> Int? {
        if session.mediaType == AppMediaType.ebook.rawValue { return try await ebookFileId(for: book) }
        guard book.mediaType == .audiobook,
            let endProgress = session.endProgress,
            let duration = book.duration,
            duration > 0
        else {
            return book.audioFileIno.flatMap(Int.init)
        }
        return currentFileAndOffset(book: book, globalPosition: duration * endProgress).fileId
            ?? book.audioFileIno.flatMap(Int.init)
    }

    private static func readerBookmarkRecord(_ dto: ReaderBookmarkDTO) -> ReaderBookmarkRecord {
        ReaderBookmarkRecord(
            id: dto.id,
            cfi: dto.cfi,
            title: dto.title,
            positionSeconds: dto.positionSeconds,
            createdAt: dto.createdAt
        )
    }

    private static func readerAnnotationRecord(_ dto: ReaderAnnotationDTO) -> ReaderAnnotationRecord {
        ReaderAnnotationRecord(
            id: dto.id,
            cfi: dto.cfi,
            text: dto.text,
            color: dto.color,
            style: dto.style,
            note: dto.note,
            chapterTitle: dto.chapterTitle,
            createdAt: dto.createdAt
        )
    }

    // The pull side only trusts canonical full CFIs, so uploading a partial one would come back as a
    // percentage-only position and quietly lose the exact anchor.
    private static func extractCFI(from locator: String?) -> String? {
        EpubLocationBridge.canonicalFullEPUBCFI(EpubLocationBridge.epubCFI(from: locator))
    }

    func updateReadStatus(for book: Book, status: BookOrbitReadStatus) async throws {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        let body = try JSONSerialization.data(withJSONObject: ["status": status.rawValue])
        let (_, http) = try await perform("books/\(bookId)/status", method: "PATCH", body: body)
        guard (200...299).contains(http.statusCode) else {
            throw ProviderError.serverError("Failed to update BookOrbit read status (HTTP \(http.statusCode))")
        }
        invalidateContinueCache()
    }

    func updateReadStatus(for book: Book, rawStatus: String) async throws {
        guard let status = BookOrbitReadStatus(rawValue: rawStatus) else { throw ProviderError.invalidResponse }
        try await updateReadStatus(for: book, status: status)
    }

    func updatePersonalRating(for book: Book, rating: Int) async throws {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        let body = try JSONSerialization.data(withJSONObject: [
            "bookIds": [bookId],
            "rating": min(max(rating, 1), 5)
        ])
        let (_, http) = try await perform("books/bulk-set-rating", method: "POST", body: body)
        guard (200...299).contains(http.statusCode) else {
            throw ProviderError.serverError("Failed to update BookOrbit rating (HTTP \(http.statusCode))")
        }
    }

    func fetchReadStatus(for book: Book) async -> BookOrbitReadStatus? {
        if let idInt = Int(Self.remoteBookID(book.id)), let pending = pendingReadStatus(bookId: idInt) { return pending }
        guard let idInt = Int(Self.remoteBookID(book.id)),
            let (data, http) = try? await perform("books/\(idInt)"),
            http.statusCode == 200,
            let detail = try? Self.decoder.decode(BookDetailDTO.self, from: data),
            let raw = detail.readStatus?.status
        else { return nil }
        return BookOrbitReadStatus(rawValue: raw)
    }

    func fetchAudiobookProgress(
        for book: Book
    ) async throws -> (positionSeconds: TimeInterval, percentage: Double, trackIndex: Int?, updatedAt: Date?, isFinished: Bool)? {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidResponse }
        guard let dto = try await fetchAudiobookPlaybackState(bookId: bookId) else { return nil }
        let manifest = try await fetchAudiobookManifest(bookId: bookId)
        let assets = manifest.assets.sorted { $0.sequence < $1.sequence }
        guard let trackIndex = assets.firstIndex(where: { $0.assetId == dto.assetId }) else { return nil }
        let priorDuration = assets.prefix(trackIndex).reduce(0.0) { $0 + max(0, ($1.durationMs ?? 0) / 1000) }
        let global = priorDuration + max(0, dto.positionMs / 1000)
        let percentage = (dto.percentage ?? 0) / 100.0
        return (
            positionSeconds: global, percentage: percentage, trackIndex: trackIndex,
            updatedAt: nil, isFinished: percentage >= Book.finishedProgressThreshold
        )
    }

    private func currentFileAndOffset(book: Book, globalPosition: TimeInterval) -> (fileId: Int?, offset: TimeInterval) {
        if let tracks = book.audioTracks, !tracks.isEmpty {
            let track = tracks.last { $0.startOffset <= globalPosition } ?? tracks.first
            let fileId = track.flatMap { Int($0.filePath ?? $0.id) }
            let offset = globalPosition - (track?.startOffset ?? 0)
            return (fileId, offset)
        }
        if let ino = book.audioFileIno, let fileId = Int(ino) {
            return (fileId, globalPosition)
        }
        return (nil, globalPosition)
    }

    func downloadEbook(for book: Book, onProgress: (@Sendable (Double) -> Void)? = nil) async throws -> URL {
        if let cached = ebookImporter.cachedEbook(for: book) {
            if cached.pathExtension.lowercased() != "pdf", try Self.isPDF(cached) {
                let corrected: URL
                if LocalEbookImporter.matchesRemoteBookIdentifier(cached.lastPathComponent, identifier: book.ebookStorageID) {
                    corrected = cached.deletingPathExtension().appendingPathExtension("pdf")
                    try FileManager.default.moveItem(at: cached, to: corrected)
                } else {
                    let temporary = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
                    try FileManager.default.copyItem(at: cached, to: temporary)
                    defer { try? FileManager.default.removeItem(at: temporary) }
                    corrected = try ebookImporter.cacheRemoteEbook(tempURL: temporary, preferredFilename: "book.pdf", bookIdentifier: book.ebookStorageID)
                }
                onProgress?(1)
                return corrected
            }
            onProgress?(1)
            return cached
        }
        try await ensureValidToken()
        let fileId = try await ebookFileId(for: book)
        guard let url = apiBase?.appendingPathComponent("books/files/\(fileId)/download"),
            let token = connection.token
        else {
            throw ProviderError.unauthorized
        }

        var request = URLRequest(url: url)
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        applyCustomHeaders(&request)

        onProgress?(0)
        var (tempURL, http) = try await download(request, onProgress: onProgress)
        if http.statusCode == 401 {
            try? FileManager.default.removeItem(at: tempURL)
            try await refreshAccessToken()
            request.setValue(connection.token.map { "Bearer " + $0 }, forHTTPHeaderField: "Authorization")
            (tempURL, http) = try await download(request, onProgress: onProgress)
        }
        guard http.statusCode == 200 else {
            try? FileManager.default.removeItem(at: tempURL)
            throw ProviderError.invalidResponse
        }
        onProgress?(1)

        let isPDF = try Self.isPDF(tempURL)
        let format = isPDF || http.mimeType == "application/pdf" ? "pdf" : (book.ebookFormat ?? "epub")
        var filename = "\(book.title.replacingOccurrences(of: "/", with: "-")).\(format)"
        if http.value(forHTTPHeaderField: "Content-Disposition") != nil, let suggested = http.suggestedFilename {
            filename = suggested
        }
        if isPDF {
            filename = (filename as NSString).deletingPathExtension + ".pdf"
        }

        return try ebookImporter.cacheRemoteEbook(tempURL: tempURL, preferredFilename: filename, bookIdentifier: book.ebookStorageID)
    }

    private func download(_ request: URLRequest, onProgress: (@Sendable (Double) -> Void)?) async throws -> (URL, HTTPURLResponse) {
        if let onProgress {
            let config = (session ?? InsecureURLSession.shared).configuration
            config.timeoutIntervalForRequest = 60
            config.timeoutIntervalForResource = 300
            let delegate = URLSessionDownloadProgressDelegate(
                progressHandler: onProgress,
                allowedOrigin: request.url,
                sensitiveHeaderNames: Set(connection.customHeaders?.keys.map { $0 } ?? []),
                certificateTransport: certificateTransport
            )
            let downloads = URLSession(configuration: config, delegate: delegate, delegateQueue: nil)
            defer { downloads.finishTasksAndInvalidate() }
            return try await delegate.awaitResult { downloads.downloadTask(with: request) }
        }
        let (url, response) = try await (session ?? InsecureURLSession.shared).download(for: request)
        guard let http = response as? HTTPURLResponse else {
            try? FileManager.default.removeItem(at: url)
            throw ProviderError.invalidResponse
        }
        return (url, http)
    }

    private func ebookFileId(for book: Book) async throws -> Int {
        if book.mediaType == .ebook, let fileId = book.audioFileIno.flatMap(Int.init) { return fileId }
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        let (data, http) = try await perform("books/\(bookId)")
        guard http.statusCode == 200 else { throw ProviderError.invalidResponse }
        let detail = try Self.decoder.decode(BookDetailDTO.self, from: data)
        guard let file = preferredEbook(in: detail.files ?? []) else {
            throw ProviderError.serverError("BookOrbit ebook file unavailable")
        }
        return file.id
    }

    private static func isPDF(_ url: URL) throws -> Bool {
        guard try url.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile == true else { return false }
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        return try file.read(upToCount: 5) == Data("%PDF-".utf8)
    }

    func updateEbookProgress(for book: Book, progress: Double, epubLocator: String?) async throws {
        let fileId = try await ebookFileId(for: book)
        var payload: [String: Any] = ["percentage": min(max(progress * 100, 0), 100)]
        var cfi = Self.extractCFI(from: epubLocator)
        #if !os(tvOS)
        if cfi == nil, let epubLocator, let fileURL = ebookImporter.cachedEbook(for: book),
            fileURL.pathExtension.lowercased() == "epub" {
            cfi = await EpubCFI.providerCFI(forLocatorJSON: epubLocator, epubFileURL: fileURL)
        }
        #endif
        if let cfi {
            guard cfi.unicodeScalars.count <= 2_000 else {
                throw ProgressValidationError(
                    message: "BookOrbit cannot accept this reading position. The saved position on this device has been kept."
                )
            }
            payload["cfi"] = cfi
        }
        if let epubLocator, let seconds = EpubLocationBridge.narratedAudioTime(from: epubLocator),
            let object = EpubCFI.jsonObject(epubLocator),
            let locations = object["locations"] as? [String: Any],
            (locations["enveNarration"] as? Bool) == true,
            let fragment = (locations["fragments"] as? [String])?.first(where: { !$0.hasPrefix("t=") && !$0.hasPrefix("epubcfi(") }),
            let cfi, let parsed = EpubCFI.parse(cfi), let itemref = parsed.package.last,
            itemref.index > 0, itemref.index.isMultiple(of: 2) {
            payload["positionSeconds"] = (locations["enveSpokenTime"] as? Double) ?? seconds
            payload["mediaOverlayFragment"] = (object["href"] as? String).map { "\($0)#\(fragment)" } ?? fragment
            payload["mediaOverlaySectionIndex"] = itemref.index / 2 - 1
            payload["source"] = "narration"
        }
        let body = try JSONSerialization.data(withJSONObject: payload)
        let (_, http) = try await perform("books/files/\(fileId)/progress", method: "POST", body: body)
        guard (200...299).contains(http.statusCode) else {
            throw ProviderError.serverError("Failed to sync ebook progress (HTTP \(http.statusCode))")
        }
        invalidateContinueCache()
    }

    func fetchEbookProgress(for book: Book) async throws -> (progress: Double, locator: String?, updatedAt: Date?, isFinished: Bool)? {
        let fileId = try await ebookFileId(for: book)
        let (data, http) = try await perform("books/files/\(fileId)/progress")
        if http.statusCode == 404 || http.statusCode == 204 { return nil }
        guard http.statusCode == 200 else { throw ProviderError.invalidResponse }
        guard let dto = try Self.decoder.decode(FileProgressDTO?.self, from: data) else { return nil }
        let progress = (dto.percentage ?? 0) / 100.0
        return (progress: progress, locator: dto.locator, updatedAt: dto.positionUpdatedAt, isFinished: progress >= Book.finishedProgressThreshold)
    }

    private static let sessionDateFormatter: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter
    }()
}
