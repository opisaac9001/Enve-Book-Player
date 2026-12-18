import Foundation
import Logging

final class BookOrbitProvider: LibraryServiceProvider, @unchecked Sendable {
    enum BookDockError: LocalizedError {
        case accessDenied(String?)

        var errorDescription: String? {
            switch self {
            case .accessDenied(let message):
                let reason = message.map { " \($0)" } ?? ""
                return "Your account isn't allowed to do this.\(reason)"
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

    private var refreshTokenKey: String { "bookorbit_refresh_\(connection.id.uuidString)" }
    private func storedRefreshToken() -> String? { keychain.get(refreshTokenKey) }

    private var usernameKey: String { "bookorbit_username_\(connection.id.uuidString)" }
    private var passwordKey: String { "bookorbit_password_\(connection.id.uuidString)" }

    private func storedUsername() -> String? { connection.username ?? keychain.get(usernameKey) }
    private func storedPassword() -> String? { connection.password ?? keychain.get(passwordKey) }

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

    override func ensureValidToken() async throws {
        if connection.token?.isEmpty != false, storedRefreshToken() == nil {
            try await login()
            return
        }
        try await super.ensureValidToken()
    }

    override func refreshAccessToken() async throws {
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

    private func captureRefreshCookie(from response: HTTPURLResponse, requestURL: URL?) {
        guard let requestURL,
            let fields = response.allHeaderFields as? [String: String]
        else { return }
        let cookies = HTTPCookie.cookies(withResponseHeaderFields: fields, for: requestURL)
        if let refresh = cookies.first(where: { $0.name == "refresh_token" }) {
            keychain.set(refresh.value, key: refreshTokenKey)
        }
    }

    func fetchBookDockAccess() async throws -> BookDockAccess {
        let me = try await accountDetails()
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
        let bodyURL = try await MultipartUploadBody.prepare(fileURL: fileURL, filename: filename, boundary: boundary)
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
}
