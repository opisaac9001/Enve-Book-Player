import Foundation

final class EnveLibraryProvider: LibraryServiceProvider, @unchecked Sendable {
    private var nativeRenewal: Task<Void, Error>?
    private var nativePlayback: (bookID: Int, manifest: AudiobookManifestDTO, state: AudiobookPlaybackStateDTO)?
    private var refreshTokenKey: String { EnveLibrarySession.refreshKey(for: connection.id) }
    private var advertisesReaderDelivery = false

    override var usesEnveLibraryAPI: Bool { true }
    override var maximumCatalogOffset: Int { 1_000_000 }

    override var requestHeaders: [String: String] {
        EnveLibrarySession.gatewayHeaders(connection.customHeaders)
    }

    struct ReadingGoal: Decodable {
        let year: Int
        let goalBooks: Int?
        let completedBooks: Int
    }

    struct GoalAccount: Decodable {
        struct Settings: Codable {
            let yearlyReadingGoals: [String: Int]
        }

        let id: Int
        let settings: Settings
    }

    func annualReadingGoal() async throws -> ReadingGoal? {
        let path = "dashboard/widgets/reading-goal"
        let (data, response) = try await perform(path)
        if response.statusCode == 404 { return nil }
        try Self.requireSuccess(response, data: data, path: path)
        return try JSONDecoder().decode(ReadingGoal.self, from: data)
    }

    func goalAccount() async throws -> GoalAccount {
        try await requestJSON("auth/me")
    }

    func saveReadingGoal(year: Int, target: Int?, account: GoalAccount) async throws -> Bool {
        struct Update: Encodable {
            let accountId: Int
            let expectedYearlyGoals: [String: Int]
            let settings: GoalAccount.Settings
        }

        let current = account.settings.yearlyReadingGoals
        var next = current
        next[String(year)] = target
        let body = try JSONEncoder().encode(Update(accountId: account.id, expectedYearlyGoals: current,
            settings: .init(yearlyReadingGoals: next)))
        let path = "users/me/settings"
        let (data, response) = try await perform(path, method: "PATCH", body: body)
        if response.statusCode == 409 { return false }
        try Self.requireSuccess(response, data: data, path: path)
        return true
    }

    static let roomSettingsFeature = "room-settings-v1"

    private struct RoomSettings: Codable {
        let revision: Int
        let room: HearthRoom?

        // The server requires each object's placement, so an incomplete or oversized room is rejected rather than repaired.
        func envelope() throws -> HearthRoomEnvelope {
            guard revision >= 0, room?.isWithinContract ?? true else { throw ProviderError.invalidResponse }
            return HearthRoomEnvelope(revision: revision, room: room)
        }
    }

    /// Returns `nil` when this server does not advertise room settings.
    func roomSettings() async throws -> HearthRoomEnvelope? {
        let identity: EnveLibrarySession.Identity = try await requestJSON("enve")
        guard identity.features.contains(Self.roomSettingsFeature) else { return nil }
        let settings: RoomSettings = try await requestJSON("enve/room")
        return try settings.envelope()
    }

    /// `revision` is the account revision this edit started from; the server answers 409 when it has moved on.
    func saveRoomSettings(revision: Int, room: HearthRoom) async throws -> HearthRoomSaveResult {
        guard room.isWithinContract else { throw ProviderError.invalidResponse }
        let path = "enve/room"
        let body = try JSONEncoder().encode(RoomSettings(revision: revision, room: room))
        let (data, response) = try await perform(path, method: "PUT", body: body)
        if response.statusCode == 409 { return .conflict }
        try Self.requireSuccess(response, data: data, path: path)
        return .saved(try Self.decoder.decode(RoomSettings.self, from: data).envelope())
    }

    override func applyCustomHeaders(_ request: inout URLRequest) {
        request.httpShouldHandleCookies = false
        super.applyCustomHeaders(&request)
    }

    override func validateConnection() async throws -> Bool {
        try EnveProvenance.checkServerAddress(connection.url)
        if connection.password?.isEmpty == false {
            try await refreshAccessToken()
            return true
        }
        return try await super.validateConnection()
    }

    private func storedRefreshToken() -> String? { keychain.get(refreshTokenKey) }

    func endNativeSession() {
        nativeRenewal?.cancel()
        connection.token = nil
        connection.isConnected = false
        nativePlayback = nil
        let token = storedRefreshToken()
        keychain.delete(refreshTokenKey)
        guard let token, let apiBase else { return }
        let client = EnveLibrarySession(apiBase: apiBase, session: session ?? InsecureURLSession.shared, headers: connection.customHeaders)
        client.logout(token)
    }

    override func refreshAccessToken() async throws {
        if let nativeRenewal { return try await nativeRenewal.value }
        guard let apiBase else { throw ProviderError.invalidURL }
        let client = EnveLibrarySession(apiBase: apiBase, session: session ?? InsecureURLSession.shared, headers: connection.customHeaders)
        let renewal = Task { @MainActor in
            let credentials: EnveLibrarySession.Credentials
            let previous = storedRefreshToken()
            if let username = connection.username, !username.isEmpty,
                let password = connection.password, !password.isEmpty
            {
                credentials = try await client.login(username: username, password: password)
            } else if let previous, !previous.isEmpty {
                credentials = try await client.refresh(previous)
            } else {
                throw ProviderError.unauthorized
            }
            try Task.checkCancellation()
            guard previous == storedRefreshToken() else {
                client.logout(credentials.refreshToken)
                throw CancellationError()
            }
            if let user = credentials.user {
                guard connection.userId == nil || connection.userId == String(user.id) else {
                    client.logout(credentials.refreshToken)
                    throw ProviderError.serverError("Sign in with the original Enve Library account or add a new source.")
                }
                connection.userId = String(user.id)
                connection.username = user.username
            }
            if connection.password != nil, let previous, previous != credentials.refreshToken {
                client.logout(previous)
            }
            keychain.set(credentials.refreshToken, key: refreshTokenKey)
            connection.token = credentials.accessToken
            if connection.password != nil { connection.authMode = .usernamePassword }
            connection.password = nil
            connection.isConnected = true
            connection.lastVerified = Date()
            notifyTokenUpdated()
        }
        nativeRenewal = renewal
        defer { nativeRenewal = nil }
        try await renewal.value
    }

    override func ebookFileId(for book: Book) async throws -> Int {
        guard book.providerId == connection.id, book.source == .enveLibrary, book.mediaType == .ebook else {
            throw ProviderError.invalidResponse
        }
        let parts = book.id.components(separatedBy: Self.ebookSideIDSeparator)
        guard let serverID = parts.first.flatMap(Int.init), serverID > 0 else { throw ProviderError.invalidURL }
        if parts.count != 1 {
            guard parts.count == 2, let selected = Int(parts[1]), selected > 0,
                book.audioFileIno == nil || book.audioFileIno == parts[1]
            else { throw ProviderError.invalidResponse }
            return selected
        }
        if let fileID = book.audioFileIno.flatMap(Int.init), fileID > 0 { return fileID }
        return try await resolveEbookFileID(bookId: serverID, requireUnambiguous: true)
    }

    override func playbackBookID(for book: Book) throws -> Int {
        guard book.providerId == connection.id, book.source == .enveLibrary, book.mediaType == .audiobook,
            let id = Int(book.id), id > 0
        else { throw ProviderError.invalidResponse }
        return id
    }

    override func updatePlaybackProgress(
        book: Book,
        sessionId: String?,
        currentTime: TimeInterval,
        isFinished: Bool,
        timeListened: TimeInterval
    ) async throws {
        let bookId = try playbackBookID(for: book)
        try await saveNativePlayback(bookID: bookId, currentTime: currentTime, book: book)
    }

    private func saveNativePlayback(bookID: Int, currentTime: TimeInterval, book: Book) async throws {
        guard currentTime.isFinite, currentTime >= 0 else { throw ProviderError.invalidResponse }
        let capturedAt = Self.sessionDateFormatter.string(from: book.lastUpdate)
        let operationID = UUID().uuidString
        var originalPosition: (assetID: String, milliseconds: Int64)?
        var revisionConflict = false
        for attempt in 0...1 {
            let manifest: AudiobookManifestDTO
            let state: AudiobookPlaybackStateDTO?
            if let cached = nativePlayback, cached.bookID == bookID {
                manifest = cached.manifest
                state = cached.state
            } else {
                manifest = try await fetchAudiobookManifest(bookId: bookID)
                state = try await fetchNativePlaybackState(bookID: bookID).state
            }
            if revisionConflict, state?.capturedAt == nil { throw ProviderError.invalidResponse }
            if let state, let stamp = state.capturedAt, stamp > book.lastUpdate {
                invalidateContinueCache()
                nativePlayback = nil
                guard state.manifestRevision == manifest.revision, state.positionMs >= 0,
                    let global = manifest.playbackTime(for: state)
                else { throw ProviderError.invalidResponse }
                let duration = manifest.totalDurationMs > 0 ? manifest.totalDurationMs / 1000 : book.duration ?? 0
                let fraction = state.percentage.map { $0 / 100 } ?? (duration > 0 ? global.seconds / duration : 0)
                guard (0...1).contains(fraction), duration <= 0 || global.seconds <= duration else {
                    throw ProviderError.invalidResponse
                }
                throw LibraryProgressSuperseded(position: .init(
                    submitted: book, fileID: book.audioFileIno, progress: fraction, locator: nil,
                    updatedAt: stamp, isReset: false, positionSeconds: global.seconds, duration: duration
                ))
            }

            let assets = manifest.assets.sorted { $0.sequence < $1.sequence }
            let (asset, offset) = assetAndOffset(in: assets, globalPosition: currentTime, requireMeasuredTracks: true)
            guard let asset, let positionMs = Int64(exactly: (offset * 1000).rounded()) else {
                throw ProgressValidationError(message: "The server hasn't measured the tracks needed to save this position.")
            }
            if let originalPosition, originalPosition != (asset.assetId, positionMs) {
                throw ProgressValidationError(message: "The audio files changed. Reopen the book to confirm your position.")
            }
            if state?.assetId == asset.assetId, state?.positionMs == Double(positionMs) { return }
            originalPosition = (asset.assetId, positionMs)
            let body = try JSONSerialization.data(withJSONObject: [
                "assetId": asset.assetId, "positionMs": positionMs,
                "capturedAt": capturedAt,
                "operationId": operationID, "baseRevision": state?.revision ?? 0,
                "manifestRevision": manifest.revision,
            ])
            let (data, http) = try await perform("audiobooks/\(bookID)/playback-state", method: "PUT", body: body)
            if http.statusCode == 409 || http.statusCode == 412 {
                nativePlayback = nil
                invalidateContinueCache()
                if http.statusCode == 409,
                    let error = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                    error["errorCode"] as? String == "PLAYBACK_RESET"
                {
                    // The wire timestamp omits sub-millisecond precision.
                    guard let meta = error["errorMeta"] as? [String: Any], let raw = meta["resetAt"] as? String,
                        let resetAt = ISO8601Timestamp.parse(raw),
                        let sentAt = ISO8601Timestamp.parse(capturedAt), resetAt >= sentAt
                    else { throw ProviderError.invalidResponse }
                    throw LibraryProgressSuperseded(position: .init(
                        submitted: book, fileID: book.audioFileIno, progress: 0, locator: nil,
                        updatedAt: resetAt, isReset: true, duration: book.duration ?? 0
                    ))
                }
                revisionConflict = http.statusCode == 409
                if attempt == 0 { continue }
            }
            try Self.requireSuccess(http, data: data, path: "audiobook playback")
            let saved = try Self.decoder.decode(AudiobookPlaybackStateDTO.self, from: data)
            nativePlayback = (bookID, manifest, saved)
            invalidateContinueCache()
            return
        }
    }

    override func fetchAudiobookProgressState(for book: Book) async throws -> ProviderAudiobookProgress? {
        let bookId = try playbackBookID(for: book)
        let response = try await fetchNativePlaybackState(bookID: bookId)
        invalidateContinueCache()
        guard let dto = response.state else {
            if nativePlayback?.bookID == bookId { nativePlayback = nil }
            guard let resetAt = response.resetAt else { return nil }
            return ProviderAudiobookProgress(
                positionSeconds: 0, percentage: 0, trackIndex: nil, updatedAt: resetAt,
                readState: .unspecified, isExplicitReset: true
            )
        }
        let manifest = try await fetchAudiobookManifest(bookId: bookId)
        guard let progress = Self.audiobookProgress(manifest: manifest, state: dto) else { return nil }
        nativePlayback = (bookId, manifest, dto)
        return progress
    }

    private func fetchNativePlaybackState(bookID: Int) async throws -> (state: AudiobookPlaybackStateDTO?, resetAt: Date?) {
        let (data, http) = try await perform("audiobooks/\(bookID)/playback-state")
        if http.statusCode == 204, let header = http.value(forHTTPHeaderField: "X-Enve-Playback-Reset-At") {
            guard let stamp = ISO8601Timestamp.parse(header) else { throw ProviderError.invalidResponse }
            return (nil, stamp)
        }
        if http.statusCode == 404 || http.statusCode == 204 { return (nil, nil) }
        guard http.statusCode == 200 else { throw ProviderError.invalidResponse }
        if data.isEmpty { return (nil, nil) }
        return (try Self.decoder.decode(AudiobookPlaybackStateDTO?.self, from: data), nil)
    }

    override func updatePersonalRating(for book: Book, rating: Int) async throws {
        guard let bookId = Int(Self.remoteBookID(book.id)) else { throw ProviderError.invalidURL }
        let stars = min(max(rating, 1), 5)
        let data = try JSONSerialization.data(withJSONObject: ["rating": stars])
        try await requestVoid("books/\(bookId)/personal-rating", method: "PATCH", body: data)
    }

    struct NativeAudioBookmark: Decodable {
        let id: UUID
        let title: String
        let note: String?
        let positionMs: Int64
        let createdAt: Date
    }

    func fetchNativeAudioBookmarks(for book: Book) async throws -> [NativeAudioBookmark] {
        try await requestJSON(nativeBookmarkPath(for: book))
    }

    func saveNativeAudioBookmark(_ bookmark: Bookmark, for book: Book) async throws {
        let path = try nativeBookmarkPath(for: book)
        guard let id = UUID(uuidString: bookmark.id),
            let position = Int64(exactly: (bookmark.position * 1000).rounded()), position >= 0
        else { throw ProviderError.invalidResponse }
        let title = String(bookmark.title.prefix(500))
        let note = bookmark.note.map { String($0.prefix(4000)) }
        var payload: [String: Any] = ["clientId": id.uuidString, "title": title, "positionMs": position]
        if let note { payload["note"] = note }
        let saved: NativeAudioBookmark = try await requestJSON(path, method: "POST", body: JSONSerialization.data(withJSONObject: payload))
        guard saved.id == id else { throw ProviderError.invalidResponse }
        // Creation returns the existing row on retry, including its original title and note.
        if saved.title != title || saved.note != note {
            let edit: [String: Any] = ["title": title, "note": note ?? NSNull()]
            let _: NativeAudioBookmark = try await requestJSON(
                "\(path)/\(id.uuidString)", method: "PATCH", body: JSONSerialization.data(withJSONObject: edit)
            )
        }
    }

    func deleteNativeAudioBookmark(for book: Book, id: UUID) async throws {
        let path = try nativeBookmarkPath(for: book)
        let (data, http) = try await perform("\(path)/\(id.uuidString)", method: "DELETE")
        if http.statusCode != 404 { try Self.requireSuccess(http, data: data, path: path) }
    }

    struct SpokenTextPage: Decodable, Sendable {
        struct Item: Decodable, Sendable {
            let id: Int64
            let book: Int
            let title: String
            let media: String
            let version: String
            let text: String
            let startMs: Int64
            let endMs: Int64
        }

        let items: [Item]
        let next: Int64?
        let version: String?
    }

    // A nil bound searches the whole book. Items past the bound are rejected so a server fault cannot spoil ahead.
    func searchSpokenText(for book: Book, phrase: String, heardThroughMs: Int64?, after cursor: Int64?) async throws -> SpokenTextPage {
        let bookID = try playbackBookID(for: book)
        var query = [URLQueryItem(name: "book", value: String(bookID)), URLQueryItem(name: "q", value: phrase)]
        if let heardThroughMs { query.append(URLQueryItem(name: "until", value: String(heardThroughMs))) }
        if let cursor { query.append(URLQueryItem(name: "after", value: String(cursor))) }
        let page: SpokenTextPage = try await requestJSON("enve/spoken", query: query)
        let valid = page.items.allSatisfy { item in
            item.book == bookID && item.startMs >= 0 && item.endMs >= item.startMs
                && heardThroughMs.map { item.endMs <= $0 } ?? true
        }
        guard valid else { throw ProviderError.invalidResponse }
        return page
    }

    private func nativeBookmarkPath(for book: Book) throws -> String {
        return "audiobooks/\(try playbackBookID(for: book))/bookmarks"
    }

    struct CompanionDocument: Decodable, Hashable, Identifiable, Sendable {
        let bookId: Int
        let fileId: Int
        let title: String
        let version: String

        var id: String { "\(bookId)/\(fileId)" }
    }

    static let companionLimit = 50

    func companionDocuments(for book: Book) async throws -> [CompanionDocument] {
        struct Page: Decodable { let items: [CompanionDocument] }
        let query = [URLQueryItem(name: "book", value: String(try playbackBookID(for: book)))]
        let page: Page
        do {
            page = try await requestJSON("enve/companions", query: query)
        } catch FeatureError.unavailable {
            return []
        }
        var seen = Set<String>()
        return Array(page.items.filter {
            $0.bookId > 0 && $0.fileId > 0 && !$0.title.isEmpty && seen.insert($0.id).inserted
        }.prefix(Self.companionLimit))
    }

    /// Fetched into memory so the authenticated file route never reaches a URL-based viewer or disk cache.
    func companionPDF(_ document: CompanionDocument) async throws -> Data {
        let (data, _) = try await requestRaw("books/\(document.bookId)/files/\(document.fileId)/content")
        guard data.starts(with: Data("%PDF-".utf8)) else { throw ProviderError.invalidResponse }
        return data
    }

    struct SpokenPhrase: Equatable, Sendable {
        static let maximumLength = 200
        let text: String

        init?(_ raw: String) {
            let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !text.isEmpty, text.count <= Self.maximumLength else { return nil }
            self.text = text
        }
    }

    struct SpokenPassage: Decodable, Identifiable, Sendable {
        let id: Int64
        let book: Int
        let title: String
        let media: String
        let version: String
        let text: String
        let startMs: Int64
        let endMs: Int64
    }

    struct SpokenPassagePage: Decodable, Sendable {
        let items: [SpokenPassage]
        let next: Int64?
    }

    static let spokenPageLimit = 100

    func searchSpokenPassages(_ phrase: SpokenPhrase, after cursor: Int64? = nil) async throws -> SpokenPassagePage {
        var query = [URLQueryItem(name: "q", value: phrase.text)]
        if let cursor { query.append(URLQueryItem(name: "after", value: String(cursor))) }
        let page: SpokenPassagePage = try await requestJSON("enve/spoken", query: query)
        guard page.items.count <= Self.spokenPageLimit, page.next == nil || page.next != cursor,
            page.items.allSatisfy({ $0.book > 0 && !$0.media.isEmpty && $0.startMs >= 0 && $0.endMs >= $0.startMs })
        else { throw ProviderError.invalidResponse }
        return page
    }

    func spokenPassageStart(_ passage: SpokenPassage) async throws -> TimeInterval {
        let manifest = try await fetchAudiobookManifest(bookId: passage.book)
        guard let seconds = Self.playbackSeconds(for: passage, in: manifest) else {
            throw ProgressValidationError(message: "The audio changed since this passage was indexed. Search again to find it.")
        }
        return seconds
    }

    // The server indexes absolute times across all assets. Text corrections only change version.
    static func playbackSeconds(for passage: SpokenPassage, in manifest: AudiobookManifestDTO) -> TimeInterval? {
        guard manifest.revision == passage.media, passage.startMs >= 0,
            Double(passage.startMs) < manifest.totalDurationMs else { return nil }
        return Double(passage.startMs) / 1000
    }
}

extension EnveLibraryProvider: ReaderDeliveryProvider {
    static let readerDeliveryPageLimit = 24
    static let readerDeliveryItemLimit = 50

    func readerDeliveryOptions() async throws -> ReaderDelivery.Options? {
        struct Reply: Decodable {
            struct Destination: Decodable {
                let id: Int
                let label: String
                let kind: String
            }

            struct Limits: Decodable {
                let items: Int
                let formats: [String]
            }

            let canSend: Bool
            let items: [Destination]
            let limits: Limits
        }

        if !advertisesReaderDelivery {
            let identity: EnveLibrarySession.Identity = try await requestJSON("enve")
            guard identity.product == "Enve Library", identity.apiVersion == 1,
                identity.features.contains("room-delivery-v1")
            else { return nil }
            advertisesReaderDelivery = true
        }
        let reply: Reply = try await requestJSON("enve/room-delivery/destinations")
        var seen = Set<Int>()
        // Destination kinds this build cannot describe truthfully are not offered.
        let destinations = reply.items.compactMap { item -> ReaderDelivery.Destination? in
            let label = item.label.trimmingCharacters(in: .whitespacesAndNewlines)
            guard item.id > 0, !label.isEmpty, let kind = ReaderDelivery.Destination.Kind(rawValue: item.kind),
                seen.insert(item.id).inserted
            else { return nil }
            return .init(id: item.id, label: label, kind: kind)
        }
        return .init(
            canSend: reply.canSend,
            destinations: destinations,
            maximumItems: min(max(reply.limits.items, 0), Self.readerDeliveryItemLimit),
            formats: Set(reply.limits.formats.map { $0.lowercased() })
        )
    }

    func readerDeliveryFiles(bookID: Int) async throws -> [ReaderDelivery.File] {
        struct Detail: Decodable {
            struct File: Decodable {
                let id: Int
                let format: String?
                let filename: String?
            }

            let id: Int
            let files: [File]?
        }

        let detail: Detail = try await requestJSON("books/\(bookID)")
        guard detail.id == bookID else { throw ProviderError.invalidResponse }
        var seen = Set<Int>()
        return (detail.files ?? []).compactMap { file -> ReaderDelivery.File? in
            guard file.id > 0, let format = file.format?.lowercased(), !format.isEmpty,
                seen.insert(file.id).inserted
            else { return nil }
            return .init(id: file.id, format: format, filename: file.filename)
        }
    }

    func sendToReader(_ items: [ReaderDelivery.Item], destinationID: Int) async throws -> [ReaderDelivery.Outcome] {
        struct Reply: Decodable {
            struct Item: Decodable {
                let key: String
                let status: String
                let reason: String?
            }

            let items: [Item]
        }

        let body = try JSONSerialization.data(withJSONObject: [
            "deviceId": destinationID,
            "items": items.map {
                ["key": $0.key.uuidString.lowercased(), "bookId": $0.bookID, "fileId": $0.fileID] as [String: Any]
            },
        ] as [String: Any])
        let reply: Reply = try await requestJSON("enve/room-delivery", method: "POST", body: body)
        var answers: [UUID: ReaderDelivery.Outcome] = [:]
        for item in reply.items {
            guard let key = UUID(uuidString: item.key), let status = ReaderDelivery.Outcome.Status(rawValue: item.status),
                answers.updateValue(.init(key: key, status: status, reason: item.reason), forKey: key) == nil
            else { throw ProviderError.invalidResponse }
        }
        // An item the server did not answer keeps its key, so the next attempt cannot queue it twice.
        guard answers.count == items.count else { throw ProviderError.invalidResponse }
        return try items.map {
            guard let outcome = answers[$0.key] else { throw ProviderError.invalidResponse }
            return outcome
        }
    }

    func readerDeliveryRequests(bookID: Int?) async throws -> ReaderDelivery.RequestPage {
        struct Reply: Decodable {
            struct Item: Decodable {
                let id: Int
                let device: String?
                let bookId: Int
                let title: String?
                let filename: String?
                let state: String
                let reason: String?
                let available: Bool
                let format: String
            }

            let items: [Item]
            let next: Int?
        }

        var query = [URLQueryItem(name: "limit", value: String(Self.readerDeliveryPageLimit))]
        if let bookID { query.append(URLQueryItem(name: "bookId", value: String(bookID))) }
        let reply: Reply = try await requestJSON("enve/room-delivery", query: query)
        guard reply.items.count <= Self.readerDeliveryPageLimit,
            Set(reply.items.map(\.id)).count == reply.items.count,
            reply.items.allSatisfy({ $0.id > 0 && $0.bookId > 0 && (bookID == nil || $0.bookId == bookID) })
        else { throw ProviderError.invalidResponse }
        let requests = reply.items.map {
            ReaderDelivery.Request(
                id: $0.id, device: $0.device, bookID: $0.bookId, title: $0.title, filename: $0.filename,
                state: ReaderDelivery.State(rawValue: $0.state) ?? .unrecognized, reason: $0.reason,
                isFileAvailable: $0.available, format: $0.format.lowercased()
            )
        }
        return .init(requests: requests, hasOlder: reply.next != nil)
    }

    func updateReaderDelivery(_ requestID: Int, action: ReaderDelivery.Action) async throws {
        try await requestVoid("enve/room-delivery/\(requestID)/\(action.rawValue)", method: "POST", body: Data("{}".utf8))
    }
}
