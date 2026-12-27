import Foundation
import Logging

#if canImport(UIKit)
import UIKit
#endif

class LibraryServiceProvider: IncrementalCatalogProvider, PlaybackSessionProvider, AudiobookProgressProvider,
    EbookProgressProvider, EbookDownloadProvider, PersonalRatingProvider, ReadStatusEditingProvider, SavedBooksProvider,
    HistorySessionSyncProvider, @unchecked Sendable
{
    var connection: ServerConnection
    let session: URLSession?
    private let certificateTransport: InsecureURLSession
    private var cachedContinueSnapshot = ContinueSnapshot(progress: [], resets: [])
    private var cachedContinueProgressAt: Date = .distantPast
    private var continueCacheGeneration = 0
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
        var audioDuration: TimeInterval? = nil
        var hasIndependentPosition = false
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
        var pageIndex: Int? = nil
        var note: String? = nil
        var locator: String? = nil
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
        var locator: String? = nil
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

    var capabilities: ProviderCapabilities {
        var result: ProviderCapabilities = [
            .fullImport, .pagedImport,
            .audiobookProgressPull, .audiobookProgressPush,
            .ebookProgressPull, .ebookProgressPush,
            .downloads, .collections, .coverAuthHeader, .backgroundOperation,
        ]
        if usesEnveLibraryAPI { result.insert(.audiobookProgressRefreshOnResume) }
        return result
    }

    var usesEnveLibraryAPI: Bool { false }

    var supportsPersonalRating: Bool { true }

    var onTokenUpdated: ((ServerConnection) -> Void)?

    func notifyTokenUpdated() {
        let conn = connection
        let cb = onTokenUpdated
        DispatchQueue.main.async { cb?(conn) }
    }

    func invalidateContinueCache() {
        continueCacheGeneration += 1
        cachedContinueSnapshot = ContinueSnapshot(progress: [], resets: [])
        cachedContinueProgressAt = .distantPast
    }

    let keychain: KeychainHelper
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

    var apiBase: URL? {
        guard let base = URL(string: connection.url) else { return nil }
        return base.appendingPathComponent("api/v1")
    }

    func audiobookAssetURL(bookId: Int, assetId: String) -> URL? {
        apiBase?.appendingPathComponent("audiobooks/\(bookId)/assets/\(assetId)/content")
    }

    private func coverURLString(bookId: Int) -> String? {
        apiBase?.appendingPathComponent("books/\(bookId)/cover").absoluteString
    }

    static let decoder: JSONDecoder = {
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
                debugDescription: "Unsupported date value"
            )
        }
        return d
    }()

    func refreshAccessToken() async throws {
        throw ProviderError.unauthorized
    }

    func ensureValidToken() async throws {
        if let token = connection.token, !token.isEmpty, !Self.jwtExpiring(token, within: 60) { return }
        try await refreshAccessToken()
    }

    var requestHeaders: [String: String] { connection.customHeaders ?? [:] }

    func applyCustomHeaders(_ request: inout URLRequest) {
        for (key, value) in requestHeaders {
            request.setValue(value, forHTTPHeaderField: key)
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

    func perform(
        _ path: String,
        method: String = "GET",
        body: Data? = nil,
        query: [URLQueryItem]? = nil
    ) async throws -> (Data, HTTPURLResponse) {
        try await ensureValidToken()
        let sentToken = connection.token
        var (data, response) = try await send(path, method: method, body: body, query: query)
        if response.statusCode == 401 {
            if sentToken == connection.token { try await refreshAccessToken() }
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
                    throw ProviderError.serverError("The server could not load the \(type) widget. Try again.")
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

    static func requireSuccess(_ http: HTTPURLResponse, data: Data, path: String) throws {
        guard !(200...299).contains(http.statusCode) else { return }
        guard http.statusCode != 404 else { throw FeatureError.unavailable }
        throw ProviderError.serverError(serverMessage(data: data) ?? "The server returned HTTP \(http.statusCode) for /api/v1/\(path)")
    }

    static func serverMessage(data: Data) -> String? {
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return nil }
        if let message = json["message"] as? String, !message.isEmpty { return message }
        return (json["message"] as? [String])?.first
    }

    func guardJSON(data: Data, response: HTTPURLResponse, endpoint: String) throws {
        if response.statusCode == 302 || response.statusCode == 303,
            let location = response.value(forHTTPHeaderField: "Location"),
            location.lowercased().contains("cloudflareaccess.com") || location.contains("/cdn-cgi/access/")
        {
            AppLogger.network.info("[\(self.connection.type.rawValue)] Cloudflare Access rejected /\(endpoint)")
            throw ProviderError.serverError(cloudflareAccessErrorMessage(from: location, endpoint: endpoint))
        }

        let contentType = response.value(forHTTPHeaderField: "Content-Type") ?? ""
        let isHTML =
            contentType.contains("text/html") || (data.count > 5 && String(data: data.prefix(20), encoding: .utf8)?.contains("<") == true)
        if isHTML {
            let preview = String(data: data.prefix(200), encoding: .utf8) ?? "<binary>"
            AppLogger.network.info("[\(self.connection.type.rawValue)] /\(endpoint) returned HTML instead of JSON. Content-Type: \(contentType)")

            let previewLower = preview.lowercased()
            if previewLower.contains("cloudflare access") || previewLower.contains("cloudflareaccess") {
                throw ProviderError.serverError(
                    "Cloudflare Access is blocking the request to /\(endpoint). "
                        + "Your service token may be invalid, expired, or not associated with the correct Access policy. "
                        + "Try 'Login with Browser' instead, or verify your service token in the Cloudflare Zero Trust dashboard."
                )
            }

            throw ProviderError.serverError(
                "The server returned an HTML page instead of JSON for /\(endpoint) (HTTP \(response.statusCode)). "
                    + "Check that your server URL points at the library server. The app appends `/api/v1` automatically, "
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

    struct SeriesIndex: Decodable, Sendable {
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

    struct AudiobookManifestDTO: Decodable, Sendable {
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

        func playbackTime(for state: AudiobookPlaybackStateDTO) -> (seconds: Double, trackIndex: Int)? {
            let ordered = assets.sorted { $0.sequence < $1.sequence }
            guard let track = ordered.firstIndex(where: { $0.assetId == state.assetId }) else { return nil }
            let preceding = ordered.prefix(track)
            guard preceding.allSatisfy({ $0.durationMs != nil }) else { return nil }
            let prior = preceding.reduce(0.0) { $0 + max(0, $1.durationMs ?? 0) }
            return ((prior + max(0, state.positionMs)) / 1000, track)
        }
    }

    struct AudiobookPlaybackStateDTO: Decodable, Sendable {
        let assetId: String
        let positionMs: Double
        let capturedAt: Date?
        let percentage: Double?
        let revision: Int
        let manifestRevision: String
    }

    private struct FileProgressDTO: Decodable, Sendable {
        let fileId: Int?
        let cfi: String?
        let pageNumber: Int?
        let percentage: Double?
        let narrationPercentage: Double?
        let positionSeconds: Double?
        let updatedAt: Date?
        let textUpdatedAt: Date?
        let narrationUpdatedAt: Date?
        let mediaOverlayFragment: String?
        let mediaOverlaySectionIndex: Int?
        var locator: [String: JSONValue]? = nil
        var resetAt: Date? = nil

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

        var positionPercentage: Double? { usesNarration ? narrationPercentage ?? percentage : percentage }

        func locator(format: String?) -> String? {
            #if !os(tvOS)
            if let pageNumber, pageNumber > 0 {
                switch format?.lowercased() {
                case "pdf": return ReaderLocatorProgress.makePDFLocator(pageIndex: pageNumber - 1)
                case "cbz", "cbr", "cb7": return ReaderLocatorProgress.makeComicLocator(pageIndex: pageNumber - 1)
                default: break
                }
            }
            #endif
            let fraction = min(max((positionPercentage ?? 0) / 100, 0), 1)
            let textLocator = locator.flatMap {
                EnveLibraryLocator.appLocator(fromServerObject: $0.mapValues(\.anyValue), fallbackTotalProgression: fraction)
            }
            if usesNarration, let mediaOverlayFragment, let mediaOverlaySectionIndex {
                let fragment = mediaOverlayFragment.components(separatedBy: "#").last ?? mediaOverlayFragment
                let seconds = positionSeconds.flatMap { $0.isFinite && $0 >= 0 ? $0 : nil }
                var locations: [String: Any] = [
                    "totalProgression": fraction, "fragments": [fragment],
                    "enveSpineIndex": mediaOverlaySectionIndex, "enveNarration": true,
                ]
                if let seconds {
                    locations["enveSpokenTime"] = seconds
                } else if narrationUpdatedAt == textPositionUpdatedAt {
                    // A narration row that mirrors a text commit restores through the text anchor.
                    if let textLocator { return textLocator }
                    if let cfi = EpubLocationBridge.canonicalFullEPUBCFI(cfi) {
                        locations["cfi"] = cfi
                        locations["enveSourceEngine"] = "foliate"
                        locations["envePreferTextAnchor"] = true
                        locations["enveNarration"] = false
                    }
                }
                let resource = mediaOverlayFragment.contains("#") ? String(mediaOverlayFragment.prefix { $0 != "#" }) : ""
                return EpubCFI.jsonString(["href": resource, "type": "application/xhtml+xml", "locations": locations])
            }
            if let textLocator { return textLocator }
            guard cfi != nil || (fraction > 0 && EbookFormat.from(fileExtension: format ?? "epub") == .epub)
            else { return nil }
            return EpubLocationBridge.readiumLocator(
                href: nil, epubCFI: EpubLocationBridge.canonicalFullEPUBCFI(cfi),
                fraction: fraction, sourceEngine: .foliate
            )
        }
    }

    private enum JSONValue: Decodable, Sendable {
        case string(String)
        case number(Double)
        case bool(Bool)
        case object([String: JSONValue])
        case array([JSONValue])
        case null

        init(from decoder: Decoder) throws {
            let container = try decoder.singleValueContainer()
            if container.decodeNil() {
                self = .null
            } else if let value = try? container.decode(Bool.self) {
                self = .bool(value)
            } else if let value = try? container.decode(Double.self) {
                self = .number(value)
            } else if let value = try? container.decode(String.self) {
                self = .string(value)
            } else if let value = try? container.decode([String: JSONValue].self) {
                self = .object(value)
            } else if let value = try? container.decode([JSONValue].self) {
                self = .array(value)
            } else {
                throw DecodingError.dataCorruptedError(in: container, debugDescription: "Unsupported JSON value")
            }
        }

        var anyValue: Any {
            switch self {
            case .string(let value): return value
            case .number(let value): return value as NSNumber
            case .bool(let value): return value as NSNumber
            case .object(let value): return value.mapValues(\.anyValue)
            case .array(let value): return value.map(\.anyValue)
            case .null: return NSNull()
            }
        }
    }

    private struct HearthDTO: Decodable { let currentlyReading: CurrentlyReadingWidgetDTO? }

    private struct CurrentlyReadingWidgetDTO: Decodable {
        let books: [CurrentlyReadingBookDTO]
        let resets: [LibraryReset]?
    }

    struct ContinueSnapshot: Sendable {
        let progress: [UserMediaProgress]
        let resets: [LibraryReset]
    }

    struct LibraryReset: Decodable, Sendable {
        let bookId: Int
        let fileIds: [Int]
        let kind: String
        let resetAt: Date

        func candidateIDs(providerId: UUID) -> [String] {
            let primary = "\(providerId)_\(bookId)"
            guard kind == "text", fileIds.count == 1 else { return [primary] }
            return [primary + LibraryServiceProvider.ebookSideIDSeparator + String(fileIds[0]), primary]
        }

        func matches(_ book: Book, providerId: UUID) -> Bool {
            guard book.source == .enveLibrary, book.providerId == providerId, bookId > 0,
                LibraryServiceProvider.remoteBookID(book.id) == String(bookId), !fileIds.isEmpty,
                fileIds.allSatisfy({ $0 > 0 }), book.lastUpdate < resetAt
            else { return false }
            switch (kind, book.mediaType) {
            case ("text", .ebook):
                return fileIds.count == 1 && book.audioFileIno == String(fileIds[0])
            case ("audio", .audiobook):
                guard let primary = book.audioFileIno, fileIds.contains(where: { String($0) == primary }) else { return false }
                guard let tracks = book.audioFileInos else { return true }
                return tracks.count == fileIds.count && Set(tracks) == Set(fileIds.map(String.init))
            default:
                return false
            }
        }
    }

    struct MeDTO: Decodable {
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
        struct AudioPosition: Decodable {
            let currentFileId: Int?
            let percentage: Double
            let updatedAt: Date
            let globalPositionMs: Double?
            let totalDurationMs: Double?
        }

        let positions: [FileProgressDTO]?
        let audioFile: FileDTO?
        let audioPosition: AudioPosition?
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
        let pageIndex: Int?
        let note: String?
        let cfi: String?
        let title: String
        let positionSeconds: Double?
        let createdAt: Date
        let locator: [String: JSONValue]?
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
        let locator: [String: JSONValue]?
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
                "The server returned HTTP \(http.statusCode) for /api/v1/libraries. Check your server URL, credentials, and any reverse proxy or Access policy in front of the server."
            )
        }
        do {
            let libs = try Self.decoder.decode([LibraryDTO].self, from: data)
            return libs.map { Library(id: String($0.id), name: $0.name, type: "book", providerId: connection.id) }
        } catch {
            AppLogger.network.error("[\(self.connection.type.rawValue)] Could not decode /api/v1/libraries response: \(error.localizedDescription)")
            throw ProviderError.serverError(
                "The server at /api/v1/libraries returned 200 but the response could not be decoded as the expected JSON. The server may be running an unsupported version."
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
        AppLogger.player.info("[\(self.connection.type.rawValue)] Fetched \(all.count) books from library \(libraryId)")
        return all
    }

    private static let libraryPageSize = 200

    var maximumCatalogOffset: Int { 50_000 }

    private var lastLibraryPage: Int { maximumCatalogOffset / Self.libraryPageSize }

    func makeCatalogBatchSource(
        libraryId: String,
        resumeAfter: String?,
        expectedSnapshotIdentifier: String?
    ) async throws -> LibraryCatalogBatchSource {
        let firstPage = try await fetchCatalogPage(libraryId: libraryId, page: 0)
        return LibraryCatalogBatchSource.paged(
            firstPage: firstPage,
            pageSize: Self.libraryPageSize,
            pageConcurrency: 6,
            resumeAfter: resumeAfter,
            expectedSnapshotIdentifier: expectedSnapshotIdentifier,
            fetchPage: { try await self.fetchCatalogPage(libraryId: libraryId, page: $0) }
        )
    }

    private func fetchCatalogPage(libraryId: String, page: Int) async throws -> LibraryCatalogPage {
        guard let libraryId = Int(libraryId) else { throw ProviderError.invalidURL }
        guard page <= lastLibraryPage else {
            throw ProviderError.serverError("The catalog API cannot read beyond page \(lastLibraryPage)")
        }
        let pageSize = Self.libraryPageSize
        let body = try JSONSerialization.data(withJSONObject: [
            "pagination": ["page": page, "size": pageSize],
            "sort": [["field": "addedAt", "dir": "asc"]]
        ])
        let (data, http) = try await perform("libraries/\(libraryId)/books", method: "POST", body: body)
        guard (200...299).contains(http.statusCode) else {
            throw ProviderError.serverError("The server returned HTTP \(http.statusCode) for library \(libraryId), page \(page)")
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
            throw ProviderError.serverError("The server returned HTTP \(http.statusCode) for recent books")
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
            throw ProviderError.serverError("The server returned HTTP \(http.statusCode) for collections")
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
            throw ProviderError.serverError("The server returned HTTP \(http.statusCode) for collection books")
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
            throw ProviderError.serverError("The server returned HTTP \(http.statusCode) for collection membership")
        }
        let editable = try await currentUserIsAdmin()
        return try Self.decoder.decode([CollectionDTO].self, from: data).map {
            (collection($0, editable: editable), $0.memberCount == 1)
        }
    }

    func currentUserIsAdmin(force: Bool = false) async throws -> Bool {
        if !force, let cachedAdminStatus { return cachedAdminStatus }
        return try await accountDetails().isSuperuser
    }

    func accountDetails() async throws -> MeDTO {
        let (data, http) = try await perform("auth/me")
        guard http.statusCode == 200 else {
            throw ProviderError.serverError("The server returned HTTP \(http.statusCode) for account details")
        }
        let me = try Self.decoder.decode(MeDTO.self, from: data)
        cachedAdminStatus = me.isSuperuser
        return me
    }

    func createCollection(_ edit: CollectionEdit) async throws -> Collection {
        let body = try collectionBody(edit)
        let (data, http) = try await perform("collections", method: "POST", body: body)
        guard http.statusCode == 200 || http.statusCode == 201 else {
            throw ProviderError.serverError("The server returned HTTP \(http.statusCode) while creating the collection")
        }
        return collection(try Self.decoder.decode(CollectionDTO.self, from: data), editable: true)
    }

    func updateCollection(id: String, edit: CollectionEdit) async throws -> Collection {
        guard let remoteId = Int(id) else { throw ProviderError.invalidURL }
        let (data, http) = try await perform("collections/\(remoteId)", method: "PATCH", body: try collectionBody(edit))
        guard http.statusCode == 200 else {
            throw ProviderError.serverError("The server returned HTTP \(http.statusCode) while updating the collection")
        }
        return collection(try Self.decoder.decode(CollectionDTO.self, from: data), editable: true)
    }

    func deleteCollection(id: String) async throws {
        guard let remoteId = Int(id) else { throw ProviderError.invalidURL }
        let (_, http) = try await perform("collections/\(remoteId)", method: "DELETE")
        guard (200...299).contains(http.statusCode) else {
            throw ProviderError.serverError("The server returned HTTP \(http.statusCode) while deleting the collection")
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
        let prefix = "\(connection.type.rawValue):\(book.providerId.uuidString):"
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
            throw ProviderError.serverError("The server returned HTTP \(http.statusCode) while reordering collections")
        }
    }

    private func collection(_ dto: CollectionDTO, editable: Bool) -> Collection {
        Collection(
            id: "\(connection.type.rawValue)-\(connection.id.uuidString)-\(dto.id)",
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
            throw ProviderError.serverError("The server returned HTTP \(http.statusCode) while changing collection membership")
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

    func fetchSeries(libraryId: String) async throws -> [Series] { [] }
    func fetchUserMediaProgress(libraryId: String) async throws -> [UserMediaProgress] {
        try await fetchContinueSnapshot().progress.filter { $0.progress > 0.001 && $0.progress < 0.999 }
    }

    func fetchContinueSnapshot(refresh: Bool = false) async throws -> ContinueSnapshot {
        if refresh { invalidateContinueCache() }
        let now = Date()
        if now.timeIntervalSince(cachedContinueProgressAt) < 20 {
            return cachedContinueSnapshot
        }

        let generation = continueCacheGeneration
        let widget: CurrentlyReadingWidgetDTO
        if usesEnveLibraryAPI {
            let hearth: HearthDTO = try await requestJSON("enve/hearth")
            guard let currentlyReading = hearth.currentlyReading else {
                throw ProviderError.serverError("Enve Library couldn’t load reading progress. Try again later.")
            }
            widget = currentlyReading
        } else {
            widget = try await requestDashboardWidget("currently-reading")
        }
        let lookupIDs = Set(widget.books.flatMap { item in
            let primaryID = "\(connection.id)_\(item.bookId)"
            let fileIDs = item.positions?.compactMap(\.fileId) ?? [item.fileId].compactMap { $0 }
            return [primaryID] + fileIDs.map { primaryID + Self.ebookSideIDSeparator + String($0) }
        })
        let storedBooks = await appState.bookStore.booksByAnyIds(lookupIDs)
        var entries: [UserMediaProgress] = []
        entries.reserveCapacity(widget.books.count)
        for (index, item) in widget.books.enumerated() {
            let uniqueId = "\(connection.id)_\(item.bookId)"
            let primary = appState.bookInMemory(uniqueId: uniqueId) ?? storedBooks[uniqueId]
            func ebook(for fileID: Int?) -> Book? {
                if let fileID {
                    let companionID = uniqueId + Self.ebookSideIDSeparator + String(fileID)
                    if let companion = appState.bookInMemory(uniqueId: companionID) ?? storedBooks[companionID] {
                        return companion
                    }
                    if let selectedID = primary?.audioFileIno, selectedID != String(fileID) { return nil }
                }
                return primary?.mediaType == .ebook ? primary : nil
            }

            func append(
                book: Book?, audio: Bool, percentage: Double?, updatedAt: Date?,
                locator: String? = nil, globalPositionMs: Double? = nil, totalDurationMs: Double? = nil,
                companionFileID: Int? = nil
            ) {
                guard let percentage else { return }
                let progress = percentage / 100
                guard (0...1).contains(progress) else { return }
                if !usesEnveLibraryAPI || updatedAt == nil {
                    guard progress > 0.001, progress < 0.999 else { return }
                }
                let localID = book?.id ?? String(item.bookId) + (companionFileID.map { Self.ebookSideIDSeparator + String($0) } ?? "")
                let duration = totalDurationMs.map { $0 / 1000 } ?? max(book?.duration ?? 0, 0)
                let seconds = globalPositionMs.map { $0 / 1000 } ?? (duration > 0 ? duration * progress : 1)
                if usesEnveLibraryAPI, audio, globalPositionMs == nil, duration <= 0 { return }
                entries.append(UserMediaProgress(
                    id: "\(connection.type.rawValue)-\(localID)",
                    libraryItemId: localID,
                    providerId: connection.id,
                    episodeId: nil,
                    currentTime: audio ? seconds : 0,
                    progress: progress,
                    isFinished: usesEnveLibraryAPI && progress >= Book.finishedProgressThreshold,
                    duration: duration,
                    lastUpdate: updatedAt ?? book?.lastUpdate ?? now.addingTimeInterval(-TimeInterval(index)),
                    ebookProgress: audio ? nil : progress,
                    epubLocator: audio ? nil : locator
                ))
            }

            if usesEnveLibraryAPI {
                if let audio = item.audioPosition, primary?.mediaType != .ebook,
                    await matchesHearthTrack(audio.currentFileId ?? item.audioFile?.id, book: primary)
                {
                    append(
                        book: primary, audio: true, percentage: audio.percentage,
                        updatedAt: audio.updatedAt, globalPositionMs: audio.globalPositionMs,
                        totalDurationMs: audio.totalDurationMs
                    )
                }
                for position in item.positions ?? [] {
                    guard let fileID = position.fileId else { continue }
                    let book = ebook(for: fileID)
                    let mixed = item.audioFile != nil || item.audioPosition != nil || isAudio(item.fileFormat)
                    if book == nil {
                        guard primary == nil, fileID != item.audioFile?.id,
                            !(fileID == item.fileId && isAudio(item.fileFormat)), mixed || fileID == item.fileId
                        else { continue }
                    }
                    append(
                        book: book, audio: false, percentage: position.positionPercentage,
                        updatedAt: position.positionUpdatedAt, locator: position.locator(format: book?.ebookFormat ?? item.fileFormat),
                        companionFileID: mixed ? fileID : nil
                    )
                }
                continue
            }

            let isAudiobook = item.fileFormat.map { isAudio($0) } ?? (primary?.mediaType == .audiobook)
            let knownBook = isAudiobook ? primary : ebook(for: item.fileId)
            if !isAudiobook, primary != nil, knownBook == nil { continue }
            let exact = await fetchCurrentProgress(for: item, isAudiobook: isAudiobook)
            append(
                book: knownBook, audio: isAudiobook, percentage: exact?.percentage ?? item.progress,
                updatedAt: exact?.updatedAt, locator: exact?.locator
            )
        }

        let snapshot = ContinueSnapshot(progress: entries, resets: usesEnveLibraryAPI ? widget.resets ?? [] : [])
        if generation == continueCacheGeneration {
            cachedContinueSnapshot = snapshot
            cachedContinueProgressAt = now
        }
        return snapshot
    }

    private func matchesHearthTrack(_ fileID: Int?, book: Book?) async -> Bool {
        guard let fileID, let book else { return true }
        let track = String(fileID)
        if let tracks = book.audioFileInos { return tracks.contains(track) }
        if book.audioFileIno == track { return true }
        // A cold catalog row only has the primary ID. Check the full edition before accepting a secondary track.
        guard let details = try? await fetchFullBookDetails(bookId: book.id, libraryId: book.libraryId),
            details.audioFileIno == book.audioFileIno else { return false }
        return details.audioFileInos?.contains(track) == true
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
            return (progress.percentage, progress.capturedAt, nil)
        }

        guard let fileId = item.fileId, let progress = try? await loadFileProgress(fileId) else { return nil }
        return (progress.positionPercentage, progress.positionUpdatedAt ?? .distantPast, progress.locator(format: item.fileFormat))
    }

    func fetchActivitySnapshot() async throws -> [ActivityRecord] {
        let libraries = try await fetchLibraries()
        let libraryIds: [String]
        if let selected = connection.selectedLibraryIds, !selected.isEmpty {
            libraryIds = libraries.map(\.id).filter { selected.contains($0) }
            guard !libraryIds.isEmpty else {
                throw ProviderError.serverError("The selected libraries are unavailable")
            }
        } else {
            libraryIds = libraries.map(\.id)
        }

        var candidates: [ActivityCandidate] = []
        var seenBookIds = Set<Int>()
        let pageSize = Self.libraryPageSize
        let serverPageCeiling = lastLibraryPage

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
                        "The server returned HTTP \(http.statusCode) while fetching activity"
                    )
                }

                let response = try Self.decoder.decode(BooksPageDTO.self, from: data)
                if let expectedTotal, expectedTotal != response.total {
                    throw ProviderError.serverError("Library activity changed during refresh")
                }
                expectedTotal = response.total

                let missingStatusCount = response.items.filter { $0.readStatus?.status == nil }.count
                if missingStatusCount == response.items.count, !response.items.isEmpty, page == 0 {
                    throw ActivitySnapshotError.unsupported
                }
                guard missingStatusCount == 0 else {
                    throw ProviderError.serverError("The server returned an incomplete activity snapshot")
                }

                for card in response.items {
                    guard libraryBookIds.insert(card.id).inserted,
                        let rawStatus = card.readStatus?.status,
                        let status = BookOrbitReadStatus(rawValue: rawStatus)
                    else {
                        throw ProviderError.serverError("The server returned inconsistent activity rows")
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
                    throw ProviderError.serverError("Library activity snapshot exceeded the server page limit")
                }
                page += 1
            }
        }

        let records = try await mapConcurrently(candidates) { candidate in
            let books = await self.cards(candidate.card, libraryId: candidate.card.libraryId.map(String.init) ?? "")
            var records: [ActivityRecord] = []
            for book in books {
                let independent = book.source == .enveLibrary && book.hasAlternateFormat
                let exact = try await self.fetchActivityProgress(for: candidate, book: book, independent: independent)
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
                        || [.unread, .wantToRead].contains(candidate.status)
                        || (!independent && [.read, .skimmed].contains(candidate.status)),
                    epubLocator: exact?.locator,
                    audioDuration: book.duration,
                    hasIndependentPosition: independent
                ))
            }
            return records
        }
        return records.flatMap { $0 }
    }

    private func fetchActivityProgress(
        for candidate: ActivityCandidate, book: Book, independent: Bool
    ) async throws -> (progress: Double, cfi: String?, updatedAt: Date?, locator: String?)? {
        switch candidate.status {
        case .reading, .rereading, .onHold, .abandoned:
            break
        case .read, .skimmed:
            guard independent else { return nil }
        case .unread, .wantToRead:
            return nil
        }

        if book.mediaType == .audiobook {
            guard let progress = try await fetchAudiobookPlaybackState(bookId: candidate.card.id) else { return nil }
            return (
                Book.normalizedFractionProgress(progress.percentage.map { $0 / 100 }) ?? 0,
                nil,
                progress.capturedAt ?? candidate.statusUpdatedAt,
                nil
            )
        }

        guard let fileID = book.audioFileIno.flatMap(Int.init),
            let progress = try await loadFileProgress(fileID)
        else { return nil }
        if book.hasAlternateFormat, progress.positionPercentage == 0, progress.cfi == nil,
            progress.locator == nil, progress.positionUpdatedAt == nil { return nil }
        return (
            Book.normalizedFractionProgress(progress.positionPercentage.map { $0 / 100 }) ?? 0,
            progress.cfi,
            progress.positionUpdatedAt ?? .distantPast,
            progress.locator(format: book.ebookFormat)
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
            throw ProviderError.serverError("Ebook file unavailable")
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
        let coverURL = (dto.hasCover == true || (usesEnveLibraryAPI && dto.hasCover == nil)) ? coverURLString(bookId: dto.id).flatMap { URL(string: $0) } : nil

        let measured = usesEnveLibraryAPI && isAudiobook
            && audioFiles.allSatisfy { ($0.durationSeconds ?? 0) > 0 }
        let tracks = isAudiobook ? buildTracks(from: audioFiles, durations: measured) : nil

        var book = Book(
            id: String(dto.id) + (ebookFileID.map { Self.ebookSideIDSeparator + String($0) } ?? ""),
            title: dto.title ?? "Untitled",
            author: dto.authors?.joined(separator: ", "),
            narrator: dto.narrators?.joined(separator: ", "),
            seriesInfo: dto.seriesName.map { SeriesInfo(name: $0, sequence: dto.seriesIndex?.value) },
            duration: measured ? tracks?.totalDuration : nil,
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
            source: usesEnveLibraryAPI ? .enveLibrary : .bookOrbit,
            publishedYear: dto.publishedYear,
            personalRating: pendingRating(bookId: dto.id) ?? dto.rating,
            language: dto.language
        )
        book.mediaType = isAudiobook ? .audiobook : .ebook
        book.ebookFormat = ebookFile?.format?.lowercased()
        book.hasAlternateFormat = !audioFiles.isEmpty && ebookFile != nil
        if book.hasAlternateFormat, let ebookFile {
            let counterpartID = String(dto.id) + (isAudiobook ? Self.ebookSideIDSeparator + String(ebookFile.id) : "")
            book.linkedAudiobookStableId = "\(connection.type.rawValue):\(connection.id.uuidString):\(counterpartID)"
        }
        if !isAudiobook, let overlay = ebookFile?.mediaOverlay, overlay.available {
            book.epub3Features = EPUB3Features(hasMediaOverlay: true, estimatedAudioDuration: overlay.durationSeconds)
        }
        let progress = Book.normalizedFractionProgress(dto.readingProgress.map { $0 / 100 }) ?? 0
        applyCatalogStatus(dto.readStatus, bookID: dto.id, cardProgress: progress, to: &book)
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
        let coverURL = (dto.hasCover == true || dto.coverSource != nil || (usesEnveLibraryAPI && dto.hasCover == nil)) ? coverURLString(bookId: dto.id).flatMap { URL(string: $0) } : nil

        let tracks = isAudiobook ? buildTracks(from: audioFiles, durations: true) : nil
        let totalDuration: TimeInterval?
        if usesEnveLibraryAPI {
            if let duration = dto.audioMetadata?.durationSeconds, duration > 0 {
                totalDuration = duration
            } else {
                totalDuration = audioFiles.allSatisfy { ($0.durationSeconds ?? 0) > 0 } ? tracks?.totalDuration : nil
            }
        } else {
            totalDuration = dto.audioMetadata?.durationSeconds ?? tracks?.totalDuration
        }
        let chapters = isAudiobook ? makeChapters(dto.audioMetadata?.chapters, totalDuration: totalDuration ?? 0) : nil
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
            source: usesEnveLibraryAPI ? .enveLibrary : .bookOrbit,
            publishedYear: dto.publishedYear,
            personalRating: pendingRating(bookId: dto.id) ?? dto.rating,
            language: dto.language
        )
        book.mediaType = isAudiobook ? .audiobook : .ebook
        book.ebookFormat = ebookFile?.format?.lowercased()
        book.hasAlternateFormat = !audioFiles.isEmpty && ebookFile != nil
        if book.hasAlternateFormat, let ebookFile {
            let counterpartID = String(dto.id) + (isAudiobook ? Self.ebookSideIDSeparator + String(ebookFile.id) : "")
            book.linkedAudiobookStableId = "\(connection.type.rawValue):\(connection.id.uuidString):\(counterpartID)"
        }
        if !isAudiobook, let overlay = ebookFile?.mediaOverlay, overlay.available {
            book.epub3Features = EPUB3Features(hasMediaOverlay: true, estimatedAudioDuration: overlay.durationSeconds)
        }
        applyCatalogStatus(dto.readStatus, bookID: dto.id, to: &book)
        return book
    }

    private func applyCatalogStatus(_ remote: ReadStatusDTO?, bookID: Int, cardProgress: Double? = nil, to book: inout Book) {
        let pending = pendingReadStatus(bookId: bookID)
        let status = pending ?? remote?.status.flatMap(BookOrbitReadStatus.init(rawValue:))
        let independent = book.source == .enveLibrary && book.hasAlternateFormat && pending == nil
            && status != .unread && status != .wantToRead
        // Neither a catalog fetch nor the other format's shelf status dates a reading position.
        let undatedEbook = book.source == .enveLibrary && book.mediaType == .ebook && pending == nil && remote?.updatedAt == nil
        if independent || undatedEbook { book.lastUpdate = .distantPast }
        guard let status else { return }
        book.serverReadStatus = status.rawValue.uppercased()
        book.hideFromContinue = ![.unread, .reading, .rereading].contains(status)
        guard !independent else { return }
        book.isFinished = status == .read || status == .skimmed
        if let cardProgress, book.mediaType == .ebook {
            book.ebookProgress = book.isFinished ? 1 : (pending == .unread ? 0 : (book.hasAlternateFormat ? nil : cardProgress))
        }
        if pending == nil, let updatedAt = remote?.updatedAt { book.lastUpdate = updatedAt }
    }

    private func buildTracks(from files: [FileDTO], durations: Bool) -> [AudioTrack] {
        var tracks: [AudioTrack] = []
        var offset: TimeInterval = 0
        let headers = usesEnveLibraryAPI ? nil : getStreamingHeaders()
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
        var headers = requestHeaders
        if let token = connection.token, !token.isEmpty { headers["Authorization"] = "Bearer \(token)" }
        return headers
    }

    func startPlaybackSession(for book: Book) async throws -> PlaybackSessionInfo {
        try await ensureValidToken()
        let detailed = (try? await fetchFullBookDetails(bookId: book.id, libraryId: book.libraryId)) ?? book
        let bookId = try playbackBookID(for: book)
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
        return PlaybackSessionInfo(sessionId: "\(connection.type.rawValue):\(book.id)", audioTracks: infos, chapters: chapters)
    }

    func fetchAudiobookManifest(bookId: Int) async throws -> AudiobookManifestDTO {
        let (data, http) = try await perform("audiobooks/\(bookId)/manifest")
        guard http.statusCode == 200 else {
            throw ProviderError.serverError("The server returned HTTP \(http.statusCode) for audiobook manifest")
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
        let bookId = try playbackBookID(for: book)
        let manifest = try await fetchAudiobookManifest(bookId: bookId)
        let assets = manifest.assets.sorted { $0.sequence < $1.sequence }
        let (asset, localPosition) = assetAndOffset(in: assets, globalPosition: currentTime, requireMeasuredTracks: false)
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
        if data.isEmpty { return nil }
        return try Self.decoder.decode(AudiobookPlaybackStateDTO?.self, from: data)
    }

    func assetAndOffset(
        in assets: [AudiobookManifestDTO.Asset],
        globalPosition: TimeInterval,
        requireMeasuredTracks: Bool
    ) -> (asset: AudiobookManifestDTO.Asset?, offset: TimeInterval) {
        guard !assets.isEmpty else { return (nil, globalPosition) }
        var elapsed: TimeInterval = 0
        for asset in assets {
            if requireMeasuredTracks, asset.durationMs == nil, asset.assetId != assets.last?.assetId {
                return (nil, globalPosition)
            }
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
        if usesEnveLibraryAPI {
            payload["source"] = "ios"
            payload["sessionType"] = session.mediaType == AppMediaType.ebook.rawValue ? "read" : "listen"
        }
        if let progressDelta = session.progressDelta {
            payload["progressDelta"] = min(max(progressDelta * 100, -100), 100)
        }
        if let endProgress = session.endProgress {
            payload["endProgress"] = min(max(endProgress * 100, 0), 100)
        }

        let body = try JSONSerialization.data(withJSONObject: payload)
        let (_, http) = try await perform("books/files/\(fileId)/sessions", method: "POST", body: body)
        guard http.statusCode == 204 else {
            throw ProviderError.serverError("Failed to sync reading session (HTTP \(http.statusCode))")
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
                throw ProviderError.serverError("Failed to fetch reading sessions (HTTP \(http.statusCode))")
            }
            let response = try Self.decoder.decode(ReadingSessionsPageDTO.self, from: data)
            records.append(
                contentsOf: response.items.filter { record in
                    guard record.durationSeconds >= 0 else { return false }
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

    func playbackBookID(for book: Book) throws -> Int {
        guard let id = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidResponse }
        return id
    }

    func fetchReaderBookmarks(for book: Book) async throws -> [ReaderBookmarkRecord] {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        var query: [URLQueryItem]?
        if usesEnveLibraryAPI {
            let fileID = try await ebookFileId(for: book)
            query = [URLQueryItem(name: "readerFileId", value: String(fileID))]
            if book.ebookFormat?.lowercased() == "pdf" { query?.append(URLQueryItem(name: "kind", value: "page")) }
        }
        let (data, http) = try await perform("books/\(bookId)/bookmarks", query: query)
        guard http.statusCode == 200 else {
            throw ProviderError.serverError("Failed to fetch bookmarks (HTTP \(http.statusCode))")
        }
        return try Self.decoder.decode([ReaderBookmarkDTO].self, from: data)
            .filter { bookmark in
                if usesEnveLibraryAPI { return bookmark.positionSeconds == nil }
                return !book.hasAlternateFormat || (bookmark.positionSeconds != nil && bookmark.cfi == nil) == (book.mediaType == .audiobook)
            }
            .map(Self.readerBookmarkRecord)
    }

    func createReaderBookmark(for book: Book, bookmark: Bookmark) async throws -> ReaderBookmarkRecord {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        var payload: [String: Any] = ["title": String(bookmark.title.prefix(500))]
        if usesEnveLibraryAPI {
            payload["bookFileId"] = try await ebookFileId(for: book)
        }
        if usesEnveLibraryAPI, book.ebookFormat?.lowercased() == "pdf",
            let page = Self.pageIndex(bookmark.locator, format: book.ebookFormat), page >= 0
        {
            payload["page"] = page
        } else if bookmark.mediaType == .audiobook {
            payload["positionSeconds"] = max(0, bookmark.position)
        } else if usesEnveLibraryAPI {
            guard let locator = EnveLibraryLocator.serverObject(fromAppLocator: bookmark.locator) else { throw ProviderError.invalidResponse }
            payload["locator"] = locator
            if let note = bookmark.note { payload["note"] = String(note.prefix(4000)) }
        } else if let cfi = await providerCFI(from: bookmark.locator, book: book) {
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
            throw ProviderError.serverError("Failed to create bookmark (HTTP \(http.statusCode))")
        }
        let record = Self.readerBookmarkRecord(try Self.decoder.decode(ReaderBookmarkDTO.self, from: data))
        if usesEnveLibraryAPI, let note = bookmark.note, !note.isEmpty, record.note != note {
            return try await replaceReaderBookmark(for: book, bookmark: bookmark, remoteId: record.id)
        }
        return record
    }

    func replaceReaderBookmark(for book: Book, bookmark: Bookmark, remoteId: Int) async throws -> ReaderBookmarkRecord {
        if usesEnveLibraryAPI {
            guard let bookID = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
            let payload: [String: Any] = ["title": String(bookmark.title.prefix(500)), "note": bookmark.note.map { String($0.prefix(4000)) } ?? NSNull()]
            let dto: ReaderBookmarkDTO = try await requestJSON(
                "books/\(bookID)/bookmarks/\(remoteId)", method: "PATCH", body: JSONSerialization.data(withJSONObject: payload)
            )
            return Self.readerBookmarkRecord(dto)
        }
        try await deleteReaderBookmark(for: book, remoteId: remoteId)
        return try await createReaderBookmark(for: book, bookmark: bookmark)
    }

    func deleteReaderBookmark(for book: Book, remoteId: Int) async throws {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        let (_, http) = try await perform("books/\(bookId)/bookmarks/\(remoteId)", method: "DELETE")
        guard http.statusCode == 204 || http.statusCode == 404 else {
            throw ProviderError.serverError("Failed to delete bookmark (HTTP \(http.statusCode))")
        }
    }

    func fetchReaderAnnotations(for book: Book) async throws -> [ReaderAnnotationRecord] {
        if book.hasAlternateFormat, book.mediaType == .audiobook { return [] }
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        var query: [URLQueryItem]?
        if usesEnveLibraryAPI {
            let fileID = try await ebookFileId(for: book)
            query = [URLQueryItem(name: "readerFileId", value: String(fileID))]
        }
        let (data, http) = try await perform("books/\(bookId)/annotations", query: query)
        guard http.statusCode == 200 else {
            throw ProviderError.serverError("Failed to fetch annotations (HTTP \(http.statusCode))")
        }
        return try Self.decoder.decode([ReaderAnnotationDTO].self, from: data).map(Self.readerAnnotationRecord)
    }

    func createReaderAnnotation(for book: Book, annotation: ReaderAnnotation) async throws -> ReaderAnnotationRecord {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        var payload: [String: Any] = [
            "text": annotation.text,
            "color": String(annotation.colorHex.prefix(20)),
            "style": annotation.style.rawValue,
        ]
        if usesEnveLibraryAPI {
            guard let locator = EnveLibraryLocator.serverObject(fromAppLocator: annotation.locator) else { throw ProviderError.invalidResponse }
            payload["locator"] = locator
            payload["bookFileId"] = try await ebookFileId(for: book)
        } else {
            guard let cfi = await providerCFI(from: annotation.locator, book: book) else { throw ProviderError.noCFI }
            payload["cfi"] = cfi
        }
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
            throw ProviderError.serverError("Failed to create annotation (HTTP \(http.statusCode))")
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
            throw ProviderError.serverError("Failed to update annotation (HTTP \(http.statusCode))")
        }
        return Self.readerAnnotationRecord(try Self.decoder.decode(ReaderAnnotationDTO.self, from: data))
    }

    func deleteReaderAnnotation(for book: Book, remoteId: Int) async throws {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        let (_, http) = try await perform("books/\(bookId)/annotations/\(remoteId)", method: "DELETE")
        guard http.statusCode == 204 || http.statusCode == 404 else {
            throw ProviderError.serverError("Failed to delete annotation (HTTP \(http.statusCode))")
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
            createdAt: dto.createdAt,
            pageIndex: dto.pageIndex,
            note: dto.note,
            locator: dto.locator.flatMap {
                EnveLibraryLocator.appLocator(fromServerObject: $0.mapValues(\.anyValue), fallbackTotalProgression: nil)
            }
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
            createdAt: dto.createdAt,
            locator: dto.locator.flatMap {
                EnveLibraryLocator.appLocator(fromServerObject: $0.mapValues(\.anyValue), fallbackTotalProgression: nil)
            }
        )
    }

    private func providerCFI(from locator: String?, book: Book) async -> String? {
        guard let locator else { return nil }
        if let cfi = EpubLocationBridge.canonicalFullEPUBCFI(EpubLocationBridge.epubCFI(from: locator)) { return cfi }
        #if !os(tvOS)
        if let file = ebookImporter.cachedEbook(for: book) ?? book.ebookFileURL,
            file.isFileURL, EbookFormat.from(fileExtension: file.pathExtension) == .epub
        {
            let generated = await EpubCFI.providerCFI(forLocatorJSON: locator, epubFileURL: file)
            return EpubLocationBridge.canonicalFullEPUBCFI(generated)
        }
        #endif
        return nil
    }

    private struct NarrationWriteComponents {
        let seconds: Double
        let overlayFragment: String
        let spineIndex: Int?
        let embeddedCFI: String?
        let href: String?
    }

    private static func narrationComponents(from epubLocator: String?) -> NarrationWriteComponents? {
        guard let epubLocator, let audioTime = EpubLocationBridge.narratedAudioTime(from: epubLocator),
            let object = EpubCFI.jsonObject(epubLocator),
            let locations = object["locations"] as? [String: Any],
            (locations["enveNarration"] as? Bool) == true,
            let fragment = (locations["fragments"] as? [String])?.first(where: { !$0.hasPrefix("t=") && !$0.hasPrefix("epubcfi(") })
        else { return nil }
        let href = object["href"] as? String
        return NarrationWriteComponents(
            seconds: (locations["enveSpokenTime"] as? Double) ?? audioTime,
            overlayFragment: href.map { "\($0)#\(fragment)" } ?? fragment,
            spineIndex: locations["enveSpineIndex"] as? Int,
            embeddedCFI: EpubLocationBridge.epubCFI(from: epubLocator),
            href: href
        )
    }

    private static func narrationSectionIndex(fromCFI cfi: String?) -> Int? {
        guard let cfi, let parsed = EpubCFI.parse(cfi), let itemref = parsed.package.last,
            itemref.index > 0, itemref.index.isMultiple(of: 2)
        else { return nil }
        return itemref.index / 2 - 1
    }

    /// Enve Library resolves the narration section without generating a CFI;
    /// an already embedded legacy CFI is parsed but never minted.
    private func narrationSectionIndex(
        for narration: NarrationWriteComponents, book: Book
    ) async -> Int? {
        if let section = narration.spineIndex, section >= 0 { return section }
        if let section = Self.narrationSectionIndex(fromCFI: narration.embeddedCFI) { return section }
        #if !os(tvOS)
        if let href = narration.href, !href.isEmpty,
            let file = ebookImporter.cachedEbook(for: book) ?? book.ebookFileURL,
            file.isFileURL, file.pathExtension.lowercased() == "epub"
        {
            return await EpubCFI.spineIndex(forHref: href, epubFileURL: file)
        }
        #endif
        return nil
    }

    func updateReadStatus(for book: Book, status: BookOrbitReadStatus) async throws {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        let body = try JSONSerialization.data(withJSONObject: ["status": status.rawValue])
        let (_, http) = try await perform("books/\(bookId)/status", method: "PATCH", body: body)
        guard (200...299).contains(http.statusCode) else {
            throw ProviderError.serverError("Failed to update read status (HTTP \(http.statusCode))")
        }
        invalidateContinueCache()
    }

    func updateReadStatus(for book: Book, rawStatus: String) async throws {
        guard let status = BookOrbitReadStatus(rawValue: rawStatus) else { throw ProviderError.invalidResponse }
        try await updateReadStatus(for: book, status: status)
    }

    func updatePersonalRating(for book: Book, rating: Int) async throws {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        let stars = min(max(rating, 1), 5)
        let body = try JSONSerialization.data(withJSONObject: [
            "bookIds": [bookId],
            "rating": stars
        ])
        let (_, http) = try await perform("books/bulk-set-rating", method: "POST", body: body)
        guard (200...299).contains(http.statusCode) else {
            throw ProviderError.serverError("Failed to update rating (HTTP \(http.statusCode))")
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
        guard let result = try await fetchAudiobookProgressState(for: book) else { return nil }
        return (result.positionSeconds, result.percentage, result.trackIndex, result.updatedAt, result.readState.isFinished)
    }

    func fetchAudiobookProgressState(for book: Book) async throws -> ProviderAudiobookProgress? {
        let bookId = try playbackBookID(for: book)
        guard let dto = try await fetchAudiobookPlaybackState(bookId: bookId) else { return nil }
        let manifest = try await fetchAudiobookManifest(bookId: bookId)
        return Self.audiobookProgress(manifest: manifest, state: dto)
    }

    static func audiobookProgress(manifest: AudiobookManifestDTO, state: AudiobookPlaybackStateDTO) -> ProviderAudiobookProgress? {
        guard let global = manifest.playbackTime(for: state) else { return nil }
        let percentage = min(max((state.percentage ?? 0) / 100, 0), 1)
        return ProviderAudiobookProgress(
            positionSeconds: global.seconds, percentage: percentage, trackIndex: global.trackIndex,
            updatedAt: state.capturedAt, readState: percentage >= Book.finishedProgressThreshold ? .finished : .unspecified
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

    func ebookFileId(for book: Book) async throws -> Int {
        if book.mediaType == .ebook, let fileId = book.audioFileIno.flatMap(Int.init) { return fileId }
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        return try await resolveEbookFileID(bookId: bookId, requireUnambiguous: false)
    }

    func resolveEbookFileID(bookId: Int, requireUnambiguous: Bool) async throws -> Int {
        let (data, http) = try await perform("books/\(bookId)")
        guard http.statusCode == 200 else { throw ProviderError.invalidResponse }
        let detail = try Self.decoder.decode(BookDetailDTO.self, from: data)
        if requireUnambiguous, (detail.files ?? []).filter({ $0.isContent && $0.isReadable }).count != 1 {
            throw ProgressValidationError(message: "Open the edition you want to sync from the library.")
        }
        guard let file = preferredEbook(in: detail.files ?? []) else {
            throw ProviderError.serverError("Ebook file unavailable")
        }
        return file.id
    }

    private static func isPDF(_ url: URL) throws -> Bool {
        guard try url.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile == true else { return false }
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        return try file.read(upToCount: 5) == Data("%PDF-".utf8)
    }

    private struct ReadingPositionResponse: Decodable {
        struct Position: Decodable {
            struct Text: Decodable {
                let page: Int?
                let cfi: String?
                let locator: [String: JSONValue]?
                let updatedAt: Date?
            }

            struct Narration: Decodable {
                let percentage: Double?
                let seconds: Double?
                let sectionIndex: Int?
                let fragment: String?
                let updatedAt: Date?
            }

            let fileId: Int
            let percentage: Double
            let updatedAt: Date?
            let resetAt: Date?
            let text: Text?
            let narration: Narration?

            var row: FileProgressDTO {
                FileProgressDTO(
                    fileId: fileId, cfi: text?.cfi, pageNumber: text?.page, percentage: percentage,
                    narrationPercentage: narration?.percentage, positionSeconds: narration?.seconds,
                    updatedAt: updatedAt, textUpdatedAt: text?.updatedAt, narrationUpdatedAt: narration?.updatedAt,
                    mediaOverlayFragment: narration?.fragment, mediaOverlaySectionIndex: narration?.sectionIndex,
                    locator: text?.locator, resetAt: resetAt
                )
            }

            func replacement(for book: Book, fileID: Int) -> LibraryProgressSuperseded.Position? {
                guard fileId == fileID else { return nil }
                let row = self.row
                guard let percent = row.positionPercentage, (0...100).contains(percent) else { return nil }
                let stamp = row.positionUpdatedAt
                if let stamp {
                    guard stamp >= book.lastUpdate else { return nil }
                } else {
                    guard updatedAt == nil, percent == 0, text?.page == nil,
                        text?.locator == nil, text?.cfi == nil, narration?.updatedAt == nil, narration?.fragment == nil
                    else { return nil }
                    if let resetAt, resetAt < book.lastUpdate { return nil }
                }
                return .init(
                    submitted: book, fileID: String(fileID), progress: percent / 100,
                    locator: stamp == nil ? nil : row.locator(format: book.ebookFormat),
                    updatedAt: stamp ?? resetAt ?? book.lastUpdate, isReset: stamp == nil
                )
            }
        }

        struct Result: Decodable {
            let fileId: Int
            let status: String
            let progress: Position?

            private enum CodingKeys: String, CodingKey { case fileId, status, progress }

            init(from decoder: Decoder) throws {
                let values = try decoder.container(keyedBy: CodingKeys.self)
                fileId = try values.decode(Int.self, forKey: .fileId)
                status = try values.decode(String.self, forKey: .status)
                // A rejected checkpoint is terminal even when its replacement cannot be decoded.
                progress = status == "superseded" ? try? values.decode(Position.self, forKey: .progress) : nil
            }
        }
        let results: [Result]
    }

    private static func pageIndex(_ locator: String?, format: String?) -> Int? {
        #if !os(tvOS)
        switch format?.lowercased() {
        case "pdf": return ReaderLocatorProgress.parsePDFLocator(locator)
        case "cbz", "cbr", "cb7": return ReaderLocatorProgress.parseComicLocator(locator)
        default: break
        }
        #endif
        return nil
    }

    func updateEbookProgress(for book: Book, progress: Double, epubLocator: String?) async throws {
        let fileId = try await ebookFileId(for: book)
        let percentage = min(max(progress * 100, 0), 100)
        let narration = Self.narrationComponents(from: epubLocator)

        if usesEnveLibraryAPI {
            var write: [String: Any] = [
                "fileId": fileId, "percentage": percentage,
                "editedAt": Self.sessionDateFormatter.string(from: book.lastUpdate),
                "kind": "text",
            ]
            if let page = Self.pageIndex(epubLocator, format: book.ebookFormat), (0..<Int(Int32.max)).contains(page) {
                write["text"] = ["page": page + 1]
            } else if let locator = EnveLibraryLocator.serverObject(fromAppLocator: epubLocator) {
                write["text"] = ["locator": locator]
            }
            if let narration,
                let section = await narrationSectionIndex(for: narration, book: book)
            {
                write["kind"] = "narration"
                write["narration"] = [
                    "seconds": narration.seconds, "fragment": narration.overlayFragment, "sectionIndex": section,
                ]
            }
            let body = try JSONSerialization.data(withJSONObject: ["writes": [write]])
            let response: ReadingPositionResponse = try await requestJSON("reading-progress", method: "PUT", body: body)
            guard response.results.count == 1, let result = response.results.first, result.fileId == fileId else {
                throw ProviderError.invalidResponse
            }
            invalidateContinueCache()
            if result.status == "superseded" {
                throw LibraryProgressSuperseded(position: result.progress?.replacement(for: book, fileID: fileId))
            }
            guard result.status == "saved" else { throw ProviderError.invalidResponse }
            return
        }

        var payload: [String: Any] = ["percentage": percentage]
        let cfi = await providerCFI(from: epubLocator, book: book)
        if let cfi {
            guard cfi.unicodeScalars.count <= 2_000 else {
                throw ProgressValidationError(
                    message: "This server cannot accept this reading position. The saved position on this device has been kept."
                )
            }
            payload["cfi"] = cfi
        }
        if let narration, let section = Self.narrationSectionIndex(fromCFI: cfi) {
            payload["positionSeconds"] = narration.seconds
            payload["mediaOverlayFragment"] = narration.overlayFragment
            payload["mediaOverlaySectionIndex"] = section
            payload["source"] = "narration"
        }
        let body = try JSONSerialization.data(withJSONObject: payload)
        let (_, http) = try await perform("books/files/\(fileId)/progress", method: "POST", body: body)
        guard (200...299).contains(http.statusCode) else {
            throw ProviderError.serverError("Failed to sync ebook progress (HTTP \(http.statusCode))")
        }
        invalidateContinueCache()
    }

    private struct ReadingProgressList: Decodable {
        let items: [ReadingPositionResponse.Position]
    }

    private func loadFileProgress(_ fileId: Int) async throws -> FileProgressDTO? {
        if usesEnveLibraryAPI {
            let response: ReadingProgressList = try await requestJSON(
                "reading-progress", query: [URLQueryItem(name: "fileId", value: String(fileId))]
            )
            guard response.items.count == 1, let entry = response.items.first, entry.fileId == fileId,
                (0...100).contains(entry.percentage)
            else { throw ProviderError.invalidResponse }
            return entry.row
        }
        let (data, http) = try await perform("books/files/\(fileId)/progress")
        if http.statusCode == 404 || http.statusCode == 204 { return nil }
        guard http.statusCode == 200 else { throw ProviderError.invalidResponse }
        guard let dto = try Self.decoder.decode(FileProgressDTO?.self, from: data) else { return nil }
        if let remoteFile = dto.fileId, remoteFile != fileId { throw ProviderError.invalidResponse }
        return dto
    }

    func fetchEbookProgress(for book: Book) async throws -> (progress: Double, locator: String?, updatedAt: Date?, isFinished: Bool)? {
        let fileId = try await ebookFileId(for: book)
        guard let dto = try await loadFileProgress(fileId) else { return nil }
        if usesEnveLibraryAPI {
            invalidateContinueCache()
            if dto.positionUpdatedAt == nil, dto.cfi == nil, dto.pageNumber == nil, dto.locator == nil,
                dto.positionPercentage == 0
            {
                guard let resetAt = dto.resetAt, dto.updatedAt == nil, dto.narrationUpdatedAt == nil else { return nil }
                return (progress: 0, locator: nil, updatedAt: resetAt, isFinished: false)
            }
        }
        let progress = min(max((dto.positionPercentage ?? 0) / 100, 0), 1)
        return (progress: progress, locator: dto.locator(format: book.ebookFormat), updatedAt: dto.positionUpdatedAt, isFinished: progress >= Book.finishedProgressThreshold)
    }

    static let sessionDateFormatter: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter
    }()
}
