import Foundation
import ReadiumShared
import ReadiumZIPFoundation
import Testing

@testable import enve

nonisolated private final class EnveLibraryProtocol: Foundation.URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        guard let url = request.url, !request.httpShouldHandleCookies, url.query == nil,
            request.value(forHTTPHeaderField: "Cookie") == nil
        else {
            reject()
            return
        }
        let authorization = request.value(forHTTPHeaderField: "Authorization")
        var status = 200
        let payload: [String: Any]
        let initial = String(repeating: "a", count: 64)
        let rotated = String(repeating: "b", count: 64)
        switch (request.httpMethod, url.path) {
        case ("GET", "/library/api/v1/enve"):
            guard authorization == nil else { return reject() }
            payload = [
                "apiVersion": 1,
                "product": url.host == "other.invalid" ? "Other" : "Enve Library",
                "features": ["native-sessions", "hearth-v1"],
            ]
        case ("GET", "/library/api/v1/auth/login-options"):
            guard authorization == nil else { return reject() }
            payload = ["oidcProviders": [
                ["enabled": false, "slug": "old", "clientId": "old", "scopes": "openid"],
                ["enabled": true, "slug": "club", "clientId": "player", "scopes": "openid profile"],
            ]]
        case ("POST", "/library/api/v1/auth/oidc/club/state"):
            guard authorization == nil else { return reject() }
            payload = ["state": "saved", "authorizationEndpoint": "https://accounts.invalid/authorize?hint=reader"]
        case ("POST", "/library/api/v1/auth/oidc/callback"):
            let body = bodyJSON()
            guard authorization == nil, body["clientKind"] == "native", body["state"] == "saved",
                body["redirectUri"] == "com.enve.library://oauth2-callback",
                body["code"] == String(repeating: "z", count: 3000),
                body["nonce"]?.count == 64, body["codeVerifier"]?.count == 64
            else { return reject() }
            payload = [
                "mode": url.host == "link.invalid" ? "link" : "login",
                "accessToken": "renewed", "refreshToken": rotated,
                "user": ["id": 42, "username": "reader"],
            ]
        case ("POST", "/library/api/v1/auth/login"):
            let body = bodyJSON()
            guard authorization == nil, body["clientKind"] == "native",
                body["username"] == "reader", body["password"] == "fixture",
                request.value(forHTTPHeaderField: "X-Gateway") == "gateway"
            else { return reject() }
            payload = [
                "accessToken": "first", "refreshToken": initial,
                "user": ["id": 42, "username": "reader"],
            ]
        case ("GET", "/library/api/v1/auth/me"):
            if authorization != "Bearer renewed" { status = 401 }
            payload = ["id": 42, "username": "reader"]
        case ("GET", "/library/api/v1/clubs/3"):
            guard request.value(forHTTPHeaderField: "X-Gateway") == "gateway" else { return reject() }
            if authorization != "Bearer renewed" { status = 401 }
            payload = [
                "id": 3, "name": "Sunday", "host": true, "readers": 1,
                "ballot": [], "current": NSNull(), "restricted": false,
            ]
        case ("POST", "/library/api/v1/auth/refresh"):
            guard authorization == nil, bodyJSON() == ["refreshToken": initial] else { return reject() }
            payload = ["accessToken": "renewed", "refreshToken": rotated]
        case ("POST", "/library/api/v1/auth/logout"):
            guard authorization == nil, bodyJSON() == ["refreshToken": rotated] else { return reject() }
            payload = [:]
        case ("GET", "/library/api/v1/enve/hearth"):
            guard authorization == "Bearer renewed" else { return reject() }
            let timestamp = "2026-01-01T12:00:00.000Z"
            let books: [[String: Any]] = [
                [
                    "bookId": 1, "fileId": 10, "fileFormat": "epub", "progress": 7,
                    "positions": [["fileId": 10, "percentage": 34, "updatedAt": timestamp]],
                ],
                [
                    "bookId": 2, "fileId": 20, "fileFormat": "m4b", "progress": 81,
                    "audioFile": ["id": 20, "format": "m4b"],
                    "positions": [["fileId": 21, "percentage": 12, "updatedAt": timestamp]],
                    "audioPosition": ["percentage": 45, "updatedAt": timestamp, "globalPositionMs": 45000, "totalDurationMs": 100000, "positionSeconds": 7],
                ],
                ["bookId": 3, "fileId": 30, "fileFormat": "epub", "progress": 90, "positions": []],
            ]
            if url.host == "partial.invalid" {
                payload = ["currentlyReading": NSNull()]
            } else {
                payload = ["currentlyReading": ["books": books], "readingGoal": NSNull(), "agenda": NSNull()]
            }
        case ("GET", "/library/api/v1/books/2"):
            guard authorization == "Bearer renewed" else { return reject() }
            payload = [
                "id": 2, "title": "Two editions",
                "files": [
                    ["id": 20, "format": "m4b", "role": "primary"],
                    ["id": 21, "format": "epub", "role": "content"],
                ],
            ]
        default:
            return reject()
        }
        guard let data = try? JSONSerialization.data(withJSONObject: payload),
            let response = HTTPURLResponse(
                url: url, statusCode: status, httpVersion: nil, headerFields: ["Content-Type": "application/json"]
            )
        else { return reject() }
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: data)
        client?.urlProtocolDidFinishLoading(self)
    }

    private func reject() {
        client?.urlProtocol(self, didFailWithError: URLError(.badServerResponse))
    }

    private func bodyJSON() -> [String: String] {
        var data = request.httpBody ?? Data()
        if let stream = request.httpBodyStream {
            stream.open()
            defer { stream.close() }
            var buffer = [UInt8](repeating: 0, count: 1024)
            while stream.hasBytesAvailable {
                let count = stream.read(&buffer, maxLength: buffer.count)
                guard count > 0 else { break }
                data.append(contentsOf: buffer.prefix(count))
            }
        }
        return (try? JSONDecoder().decode([String: String].self, from: data)) ?? [:]
    }
}

@MainActor
struct EnveLibraryConnectionTests {
    private func makeSession() -> URLSession {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [EnveLibraryProtocol.self]
        return URLSession(configuration: configuration)
    }

    private func connection(host: String = "enve.invalid") -> ServerConnection {
        ServerConnection(
            name: "Enve Library", url: "https://\(host)/library", type: .enveLibrary,
            username: "reader", token: "renewed", customHeaders: ["X-Gateway": "gateway"], authMode: .usernamePassword
        )
    }

    @Test(arguments: ["127.0.0.1", "localhost", "[::1]"])
    func loopbackLibraryAuthenticatesOnlyItsOwnPlaybackAsset(host: String) throws {
        let source = connection(host: host + ":13916")
        let provider = EnveLibraryProvider(connection: source)
        let book = Book(id: "41", title: "Atlas", source: .enveLibrary, providerId: source.id)
        let stream = try #require(URL(string: source.url + "/api/v1/audiobooks/41/assets/aud_test/content"))
        let otherPort = try #require(URL(string: stream.absoluteString.replacingOccurrences(of: ":13916", with: ":13917")))
        #expect(!PlaybackManager.isLocalPlaybackProxy(stream, provider: provider, book: book, assetID: "aud_test"))
        #expect(PlaybackManager.isLocalPlaybackProxy(otherPort, provider: provider, book: book, assetID: "aud_test"))
        #expect(PlaybackManager.isLocalPlaybackProxy(stream, provider: provider, book: book, assetID: "aud_other"))
        #expect(PlaybackManager.isLocalPlaybackProxy(stream, provider: nil, book: book, assetID: "aud_test"))
    }

    @Test func discoveryPreservesProxyPrefixAndUsesDedicatedSource() async throws {
        let session = makeSession()
        defer { session.invalidateAndCancel() }
        let url = connection().url
        guard case .identified(let server) = await ServerProbe.detect(rawURL: url, session: session) else {
            Issue.record("Enve Library was not detected")
            return
        }
        #expect(server.providerType == .enveLibrary)
        #expect(server.normalizedURL == url)
        #expect(server.displayName == "Enve Library")
        #expect(try JSONDecoder().decode(ProviderType.self, from: Data(#""envelibrary""#.utf8)) == .enveLibrary)
        #expect(try JSONDecoder().decode(ProviderType.self, from: Data(#""bookorbit""#.utf8)) == .bookOrbit)
    }

    @Test func nativeSignInAndRotationNeverUseBrowserCookies() async throws {
        let session = makeSession()
        defer { session.invalidateAndCancel() }
        var source = connection()
        source.token = nil
        source.password = "fixture"
        let key = EnveLibrarySession.refreshKey(for: source.id)
        defer { KeychainHelper.shared.delete(key) }
        let provider = EnveLibraryProvider(connection: source, session: session)
        #expect(try await provider.validateConnection())
        #expect(provider.connection.token == "first")
        #expect(provider.connection.userId == "42")
        #expect(provider.connection.password == nil)
        #expect(KeychainHelper.shared.get(key) == String(repeating: "a", count: 64))
        #expect(try await provider.validateConnection())
        #expect(provider.connection.token == "renewed")
        #expect(KeychainHelper.shared.get(key) == String(repeating: "b", count: 64))
        provider.endNativeSession()
        session.invalidateAndCancel()
        await Task.yield()
        #expect(provider.connection.token == nil)
        #expect(!provider.connection.isConnected)
        #expect(KeychainHelper.shared.get(key) == nil)
    }

    @Test func libraryClubsRenewTheExistingSessionOnUnauthorized() async throws {
        let session = makeSession()
        defer { session.invalidateAndCancel() }
        var source = connection()
        source.token = nil
        source.password = "fixture"
        let key = EnveLibrarySession.refreshKey(for: source.id)
        defer { KeychainHelper.shared.delete(key) }
        let provider = EnveLibraryProvider(connection: source, session: session)
        #expect(try await provider.validateConnection())
        let account = try #require(LibraryClubSource(provider.connection, profileID: "adult"))
        let api = LibraryClubsAPI(source: account, profileID: "adult") { provider }
        let room = try await api.room(3)
        #expect(room.name == "Sunday")
        #expect(provider.connection.token == "renewed")
        #expect(KeychainHelper.shared.get(key) == String(repeating: "b", count: 64))
    }

    @Test func librarySingleSignOnUsesStatePKCEAndANativeSession() async throws {
        let session = makeSession()
        defer { session.invalidateAndCancel() }
        let base = try #require(URL(string: connection().url + "/api/v1"))
        let client = EnveLibrarySession(apiBase: base, session: session, headers: ["Cookie": "ignored"])
        let result = try await client.signInWithOIDC(expectedUserID: "42") { url, scheme in
            let query = try #require(URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems)
            let fields = Dictionary(uniqueKeysWithValues: query.map { ($0.name, $0.value ?? "") })
            #expect(url.host == "accounts.invalid")
            #expect(scheme == "com.enve.library")
            #expect(fields["redirect_uri"] == "com.enve.library://oauth2-callback")
            #expect(fields["hint"] == "reader")
            #expect(fields["code_challenge_method"] == "S256")
            #expect(fields["code_challenge"]?.count == 43)
            #expect(fields["code_verifier"] == nil)
            let code = String(repeating: "z", count: 3000)
            return try #require(URL(string: "\(scheme)://oauth2-callback?state=saved&code=\(code)"))
        }
        #expect(result.user?.id == 42)
        #expect(result.refreshToken == String(repeating: "b", count: 64))
        var source = connection()
        source.authMode = .sso
        source.token = "first"
        let key = EnveLibrarySession.refreshKey(for: source.id)
        defer { KeychainHelper.shared.delete(key) }
        KeychainHelper.shared.set(String(repeating: "a", count: 64), key: key)
        let provider = EnveLibraryProvider(connection: source, session: session)
        #expect(try await provider.validateConnection())
        #expect(provider.connection.authMode == .sso)
        #expect(provider.connection.token == "renewed")
    }

    @Test(arguments: ["bookorbit://oauth2-callback?state=saved", "com.enve.library://oauth2-callback?state=wrong",
        "com.enve.library://oauth2-callback?state=saved&state=other", "com.enve.library://user@oauth2-callback?state=saved",
        "com.enve.library://oauth2-callback?state=saved&code=other", "com.enve.library://oauth2-callback/?state=saved"])
    func libraryRejectsUnexpectedCallback(_ redirect: String) async throws {
        let session = makeSession()
        defer { session.invalidateAndCancel() }
        let base = try #require(URL(string: connection().url + "/api/v1"))
        let client = EnveLibrarySession(apiBase: base, session: session, headers: nil)
        await #expect(throws: OAuthError.self) {
            try await client.signInWithOIDC(expectedUserID: nil) { _, _ in
                try #require(URL(string: redirect + "&code=" + String(repeating: "z", count: 3000)))
            }
        }
    }

    @Test func unrelatedServerCannotAcceptEnveCredentials() async {
        let session = makeSession()
        defer { session.invalidateAndCancel() }
        var source = connection(host: "other.invalid")
        source.token = nil
        source.password = "fixture"
        let provider = EnveLibraryProvider(connection: source, session: session)
        await #expect(throws: ProviderError.self) { try await provider.validateConnection() }
        #expect(provider.connection.token == nil)
    }

    @Test func hearthUsesIndependentTextAndWholeBookPositions() async throws {
        let session = makeSession()
        defer { session.invalidateAndCancel() }
        let provider = EnveLibraryProvider(connection: connection(), session: session)
        let progress = try await provider.fetchUserMediaProgress(libraryId: "1")
        #expect(progress.map(\.libraryItemId) == ["1", "2", "2_ebook_21"])
        #expect(progress.first?.ebookProgress == 0.34)
        let mixed = try #require(progress.first { $0.libraryItemId == "2" })
        #expect(mixed.progress == 0.45)
        #expect(mixed.currentTime == 45)
        #expect(mixed.duration == 100)
        #expect(mixed.ebookProgress == nil)
        #expect(progress.last?.ebookProgress == 0.12)
        let audio = try await provider.fetchFullBookDetails(bookId: "2", libraryId: "1")
        let ebook = try await provider.fetchFullBookDetails(bookId: "2_ebook_21", libraryId: "1")
        #expect(ebook.source == .enveLibrary)
        #expect(audio.stableId == "envelibrary:\(provider.connection.id):2")
        #expect(ebook.linkedAudiobookStableId == audio.stableId)
        #expect(audio.linkedAudiobookStableId == ebook.stableId)
    }

    @Test func missingHearthSectionIsNotAnEmptySnapshot() async {
        let session = makeSession()
        defer { session.invalidateAndCancel() }
        let provider = EnveLibraryProvider(connection: connection(host: "partial.invalid"), session: session)
        await #expect(throws: ProviderError.self) { try await provider.fetchUserMediaProgress(libraryId: "") }
    }
}

extension EnveLibraryConnectionTests {
    private static let manifest = """
        {"revision":"v1","totalDurationMs":180000,"chapters":[],"assets":[
          {"assetId":"B","sequence":2,"format":"mp3","durationMs":120000},
          {"assetId":"A","sequence":1,"format":"mp3","durationMs":60000}
        ]}
        """

    private static let audio = """
        {"assetId":"B","positionMs":12000,"percentage":40,"revision":3,"manifestRevision":"v1","capturedAt":"2026-01-01T12:00:00.000Z"}
        """

    private func scripted(_ replies: [BookOrbitFixtureProtocol.Reply]) -> EnveLibraryFixtureServer {
        EnveLibraryFixtureServer(replies)
    }

    private func audioBook(_ fixture: EnveLibraryFixtureServer) -> Book {
        var book = Book(id: "41", title: "Audio", duration: 180, providerId: fixture.provider.connection.id, source: .enveLibrary)
        book.lastUpdate = Date(timeIntervalSince1970: 1_767_268_805)
        return book
    }

    private func ebook(_ fixture: EnveLibraryFixtureServer, file: String = "412", format: String = "epub") -> Book {
        var book = Book(
            id: "41_ebook_412", title: "Text", audioFileIno: file, providerId: fixture.provider.connection.id, source: .enveLibrary
        )
        book.mediaType = .ebook
        book.ebookFormat = format
        book.lastUpdate = Date(timeIntervalSince1970: 1_767_268_805)
        return book
    }

    @Test func manualCatalogRefreshBypassesCachedHearthAndResetsOnlyTheListeningTrack() async throws {
        let fixture = scripted([
            .init(status: 200, json: #"{"currentlyReading":{"books":[]}}"#),
            .init(status: 200, json: """
                {"currentlyReading":{"books":[],"resets":[
                  {"kind":"audio","bookId":41,"fileIds":[410],"resetAt":"2026-01-01T12:00:06.000Z"}
                ]}}
                """),
        ])
        defer { fixture.close() }
        let provider = fixture.provider
        let profile = try SyncTestProfile()
        let session = profile.session
        session.configureSyncPlugins()
        let id = provider.connection.id
        session.providerConnections[id] = provider
        let timestamp = Date(timeIntervalSince1970: 1_767_268_805)
        let audio = Book(id: "41", title: "Audio", duration: 180, source: .enveLibrary, audioFileIno: "410",
            audioFileInos: ["410"], currentTime: 60, lastUpdate: timestamp, providerId: id)
        var text = ebook(fixture)
        text.ebookProgress = 0.6
        await session.bookStore.upsertBooks([audio, text])
        session.appState.hotCache.insertMany([audio, text])
        session.bookProgress.saveProgress(for: audio, progress: 60, duration: 180, at: timestamp)
        _ = try await provider.fetchContinueSnapshot()
        ProfileServerSyncPreferences(defaults: profile.defaults, isOwner: false).isEnabled = false
        await session.catalog.refreshEnvePositions(for: provider)
        #expect(fixture.requests.count == 1)
        ProfileServerSyncPreferences(defaults: profile.defaults, isOwner: false).isEnabled = true
        await session.catalog.refreshEnvePositions(for: provider)
        #expect(fixture.requests.count == 2)
        #expect(session.bookProgress.loadProgress(for: audio)?.progress == 0)
        #expect(session.appState.bookInMemory(stableId: audio.stableId)?.currentTime == 0)
        let stored = try #require(await session.bookStore.book(stableId: audio.stableId))
        #expect(stored.lastUpdate == timestamp.addingTimeInterval(1))
        #expect(stored.currentTime == 0)
        #expect(await session.bookStore.book(stableId: text.stableId)?.ebookProgress == 0.6)
        await profile.tearDown()
    }

    @Test(arguments: [411, 413])
    func hearthRequiresTheCurrentAudioTrackButKeepsTheCompanion(fileID: Int) async throws {
        let fixture = scripted([.init(status: 200, json: """
            {"currentlyReading":{"books":[{"bookId":41,"fileId":410,"fileFormat":"m4b",
              "audioFile":{"id":\(fileID),"format":"m4b"},
              "audioPosition":{"currentFileId":\(fileID),"percentage":50,"updatedAt":"2026-01-01T12:00:06Z","globalPositionMs":90000,"totalDurationMs":180000},
              "positions":[{"fileId":412,"percentage":60,"locator":{"href":"chapter.xhtml","type":"application/xhtml+xml","locations":{"progression":0.3}},"updatedAt":"2026-01-01T12:00:06Z"}]}]}}
            """)])
        defer { fixture.close() }
        let profile = try SyncTestProfile()
        let session = profile.session
        let provider = EnveLibraryProvider(connection: fixture.provider.connection, session: fixture.session, profileSession: session)
        let audio = Book(id: "41", title: "Tracks", source: .enveLibrary, audioFileIno: "410", audioFileInos: ["410", "411"],
            lastUpdate: .distantPast, providerId: provider.connection.id)
        session.appState.hotCache.insertMany([audio, ebook(fixture)])
        let updates = try await provider.fetchContinueSnapshot().progress
        #expect(updates.first(where: { $0.libraryItemId == "41" })?.currentTime == (fileID == 411 ? 90 : nil))
        #expect(updates.last?.ebookProgress == 0.6)
        #expect(fixture.requests.count == 1)
        await profile.tearDown()
    }

    @Test func datedEndpointsSyncWithoutCreatingContinueCards() async throws {
        let fixture = scripted([.init(status: 200, json: """
            {"currentlyReading":{"books":[{"bookId":41,"fileId":410,"fileFormat":"m4b",
              "audioFile":{"id":410,"format":"m4b"},
              "audioPosition":{"percentage":100,"updatedAt":"2026-01-01T12:00:06Z","globalPositionMs":180000,"totalDurationMs":180000},
              "positions":[{"fileId":412,"percentage":0,"locator":{"href":"chapter.xhtml","type":"application/xhtml+xml","locations":{"progression":0.3}},"updatedAt":"2026-01-01T12:00:06Z"}]}]}}
            """)])
        defer { fixture.close() }
        let provider = fixture.provider
        #expect(try await provider.fetchUserMediaProgress(libraryId: "").isEmpty)
        let updates = try await provider.fetchContinueSnapshot().progress
        #expect(updates.map(\.libraryItemId) == ["41", "41_ebook_412"])
        #expect(updates.first?.isFinished == true)
        #expect(updates.last?.ebookProgress == 0)
        #expect(updates.last?.epubLocator != nil)
        #expect(fixture.requests.count == 1)
    }

    @Test func hearthKeepsDatedResetsOutOfContinueAndMatchesTheExactEdition() async throws {
        let fixture = scripted([.init(status: 200, json: """
            {"currentlyReading":{"books":[],"resets":[
              {"kind":"text","bookId":41,"fileIds":[412],"resetAt":"2026-01-01T12:00:05.500Z"},
              {"kind":"audio","bookId":41,"fileIds":[411,410],"resetAt":"2026-01-01T12:00:06.000Z"}
            ]}}
            """)])
        defer { fixture.close() }
        let provider = fixture.provider
        let id = provider.connection.id
        let progress = try await provider.fetchUserMediaProgress(libraryId: "")
        #expect(progress.isEmpty)
        let snapshot = try await provider.fetchContinueSnapshot()
        #expect(fixture.requests.count == 1)
        let text = try #require(snapshot.resets.first)
        let audio = try #require(snapshot.resets.last)
        var book = ebook(fixture)
        #expect(text.candidateIDs(providerId: id).contains(book.uniqueId))
        #expect(text.matches(book, providerId: id))
        #expect(!text.matches(book, providerId: UUID()))
        #expect(!text.matches(ebook(fixture, file: "413"), providerId: id))
        #expect(!audio.matches(book, providerId: id))
        book.lastUpdate = text.resetAt
        #expect(!text.matches(book, providerId: id))
        let tracks = Book(id: "41", title: "Tracks", source: .enveLibrary, audioFileIno: "410", audioFileInos: ["410", "411"],
            lastUpdate: .distantPast, providerId: id)
        #expect(audio.matches(tracks, providerId: id))
        let changed = Book(id: "41", title: "Tracks", source: .enveLibrary, audioFileIno: "410", audioFileInos: ["410", "420"],
            lastUpdate: .distantPast, providerId: id)
        #expect(!audio.matches(changed, providerId: id))
        let stored = try #require(BookRecord(from: tracks).toBook())
        #expect(stored.matchesLibraryFiles(of: tracks))
        #expect(!changed.matchesLibraryFiles(of: tracks))
        #expect(audio.matches(stored, providerId: id))
    }

    @Test func directReadingRewindOutranksCachedHearthAndDelayedDetailWrites() async throws {
        let earlier = #"{"fileId":412,"percentage":60,"locator":{"href":"earlier.xhtml","type":"application/xhtml+xml","locations":{"progression":0.3}},"updatedAt":"2026-01-01T12:00:05.000Z"}"#
        let later = #"{"fileId":412,"percentage":40,"locator":{"href":"chapter.xhtml","type":"application/xhtml+xml","locations":{"progression":0.3}},"updatedAt":"2026-01-01T12:00:05.500Z"}"#
        func hearth(_ row: String) -> BookOrbitFixtureProtocol.Reply {
            .init(status: 200, json: """
                {"currentlyReading":{"books":[{"bookId":41,"fileId":410,"fileFormat":"m4b",
                  "audioFile":{"id":410,"format":"m4b"},"positions":[\(row)]}]}}
                """)
        }
        let fixture = scripted([hearth(earlier), .init(status: 200, json: """
            {"items":[{"fileId":412,"percentage":40,"text":{"locator":{"href":"chapter.xhtml","type":"application/xhtml+xml","locations":{"progression":0.3}},"updatedAt":"2026-01-01T12:00:05.500Z"}}]}
            """), hearth(later)])
        defer { fixture.close() }
        let provider = fixture.provider
        let stale = try #require(await provider.fetchUserMediaProgress(libraryId: "").first)
        var seed = ebook(fixture)
        seed.ebookProgress = stale.ebookProgress
        seed.epubLocator = stale.epubLocator
        #expect(stale.uniqueId == seed.uniqueId)
        #expect(seed.canonicalEbookProgress == 0.6)

        let result = try #require(await provider.fetchEbookProgress(for: seed))
        var current = seed
        current.ebookProgress = result.progress
        current.epubLocator = result.locator
        current.lastUpdate = try #require(result.updatedAt)
        let fresh = try #require(await provider.fetchUserMediaProgress(libraryId: "").first)
        #expect(fresh.ebookProgress == 0.4)
        #expect(EpubLocationBridge.href(from: fresh.epubLocator) == "chapter.xhtml")
        #expect(fixture.requests.count == 3)

        let profile = try SyncTestProfile()
        let session = profile.session
        await session.bookStore.upsertBooks([seed])
        session.appState.hotCache.insert(current)
        await session.progress.applyAuthoritativeServerProgress([(stale, seed)])
        let detail = await session.engine.library.detailSnapshot(for: seed, current: seed)
        #expect(detail.book.canonicalEbookProgress == 0.4)
        #expect(EpubLocationBridge.href(from: detail.book.epubLocator) == "chapter.xhtml")

        await session.progress.applyAuthoritativeServerProgress([(fresh, seed)])
        await session.progress.applyAuthoritativeServerProgress([(stale, seed)])
        let stored = try #require(await session.bookStore.book(uniqueId: seed.uniqueId))
        #expect(stored.canonicalEbookProgress == 0.4)
        #expect(EpubLocationBridge.href(from: stored.epubLocator) == "chapter.xhtml")
        #expect(stored.lastUpdate == current.lastUpdate)
        #expect(session.progress.progress(forUniqueId: seed.uniqueId)?.ebookProgress == 0.4)
        await profile.tearDown()
    }

    @Test func undatedCardsDoNotOutrankSavedFileProgress() async throws {
        let fixture = scripted([.init(status: 200, json: """
            {"items":[{"id":41,"title":"Wild Letters","files":[{"id":412,"format":"epub","role":"primary"}]}],
             "page":0,"size":1,"total":1}
            """)])
        defer { fixture.close() }
        let book = try #require(await fixture.provider.fetchRecentBooks(libraryId: "1", limit: 1).first)
        #expect(book.lastUpdate == .distantPast)
    }

    @Test func olderPercentageCannotUndoARecentLocalRewind() {
        let fixture = scripted([])
        defer { fixture.close() }
        var book = ebook(fixture)
        book.ebookProgress = 0.4
        let older = UserMediaProgress(
            id: book.id, libraryItemId: book.id, providerId: book.providerId, episodeId: nil,
            currentTime: 0, progress: 0.6, isFinished: false, duration: 0,
            lastUpdate: book.lastUpdate.addingTimeInterval(-0.5), ebookProgress: 0.6
        )
        #expect(BookOrbitSyncStrategy.serverProgressIsStale(book: book, serverProgress: older, serverLocator: nil))
    }

    @Test func mixedCardsMeasureOnlyCompleteAudioTimelines() async throws {
        let fixture = scripted([.init(status: 200, json: """
            {"items":[
              {"id":41,"title":"Winter Atlas","readingProgress":42,"readStatus":{"status":"reading"},"files":[
                {"id":410,"format":"m4b","role":"content","durationSeconds":18},
                {"id":412,"format":"epub","role":"primary"}]},
              {"id":42,"files":[
                {"id":420,"format":"mp3","role":"primary","durationSeconds":12},
                {"id":421,"format":"mp3","role":"content","durationSeconds":null}]}
            ],"page":0,"size":2,"total":2}
            """)])
        defer { fixture.close() }
        let books = try await fixture.provider.fetchRecentBooks(libraryId: "1", limit: 2)
        #expect(books.map(\.id) == ["41", "41_ebook_412", "42"])
        var audio = try #require(books.first)
        #expect(audio.duration == 18)
        #expect(audio.audioTracks?.first?.duration == 18)
        #expect(audio.audioTracks?.first?.headers == nil)
        #expect(fixture.provider.getStreamingHeaders()["Authorization"] != nil)
        audio.currentTime = 3.2
        #expect(abs(audio.canonicalProgress - 3.2 / 18) < 0.0001)
        #expect(books.dropFirst().allSatisfy { $0.duration == nil })
    }

    @Test(arguments: [true, false])
    func finishedShelfKeepsTheOtherFormatAtItsOwnPosition(audioFinished: Bool) async throws {
        let page = """
            {"items":[{"id":41,"title":"Winter Atlas","readStatus":{"status":"read","updatedAt":"2026-01-01T12:15:00Z"},
              "readingProgress":100,"files":[{"id":410,"format":"m4b","role":"content","durationSeconds":18},
                {"id":412,"format":"epub","role":"primary"}]}],"page":0,"size":1,"total":1}
            """
        let playback = """
            {"assetId":"410","positionMs":\(audioFinished ? 18000 : 9000),"percentage":\(audioFinished ? 100 : 50),
             "revision":1,"manifestRevision":"v1","capturedAt":"2026-01-01T12:00:00Z"}
            """
        let position = """
            {"items":[{"fileId":412,"percentage":\(audioFinished ? 42 : 100),"text":{"locator":{"href":"chapter.xhtml","type":"application/xhtml+xml","locations":{"progression":0.3}},"updatedAt":"2026-01-01T11:45:00Z"}}]}
            """
        let fixture = scripted([
            .init(status: 200, json: page),
            .init(status: 200, json: #"[{"id":1,"name":"Fixture"}]"#),
            .init(status: 200, json: page),
            .init(status: 200, json: playback),
            .init(status: 200, json: position),
        ])
        defer { fixture.close() }
        let books = try await fixture.provider.fetchRecentBooks(libraryId: "1", limit: 1)
        #expect(books.allSatisfy { !$0.isFinished && $0.lastUpdate == .distantPast && $0.serverReadStatus == "READ" })
        let records = try await fixture.provider.fetchActivitySnapshot()
        let updates = zip(records, books).map { BookOrbitSyncStrategy.activityUpdate(record: $0, book: $1) }
        try #require(updates.count == 2)
        #expect(updates[0].progress.currentTime == (audioFinished ? 18 : 9))
        #expect(updates[0].progress.isFinished == audioFinished)
        #expect(updates[0].progress.lastUpdate == ISO8601Timestamp.parse("2026-01-01T12:00:00Z"))
        #expect(updates[1].progress.ebookProgress == (audioFinished ? 0.42 : 1))
        #expect(updates[1].progress.isFinished != audioFinished)
        #expect(updates[1].progress.lastUpdate == ISO8601Timestamp.parse("2026-01-01T11:45:00Z"))
        #expect(EpubLocationBridge.href(from: updates[1].epubLocator) == "chapter.xhtml")
        #expect(updates.allSatisfy { $0.serverReadStatus == "READ" })
    }

    @Test func missingPlaybackOnlyResetsWithAConfirmedLibraryTimestamp() async throws {
        let fixture = scripted([
            .init(status: 204, json: ""),
            .init(status: 204, json: "", headers: ["X-Enve-Playback-Reset-At": "invalid"]),
            .init(status: 204, json: "", headers: ["X-Enve-Playback-Reset-At": "2026-01-01T12:00:05.500Z"]),
        ])
        defer { fixture.close() }
        let book = audioBook(fixture)
        let missing = try await fixture.provider.fetchAudiobookProgress(for: book)
        #expect(missing == nil)
        await #expect(throws: ProviderError.self) { try await fixture.provider.fetchAudiobookProgress(for: book) }
        let reset = try #require(await fixture.provider.fetchAudiobookProgress(for: book))
        #expect(reset.updatedAt == book.lastUpdate.addingTimeInterval(0.5))
        #expect(reset.positionSeconds == 0 && reset.percentage == 0 && !reset.isFinished)
    }

    @Test func unchangedPlaybackDoesNotBumpTheRevisionOnFlush() async throws {
        let fixture = scripted([
            .init(status: 200, json: Self.manifest), .init(status: 200, json: Self.audio),
        ])
        defer { fixture.close() }
        try await fixture.provider.updatePlaybackProgress(
            book: audioBook(fixture), sessionId: nil, currentTime: 72, isFinished: false, timeListened: 0
        )
        #expect(fixture.requests.count == 2)
        #expect(fixture.requests.allSatisfy { $0.httpMethod == "GET" })
    }

    @Test func audioConvertsAssetMillisecondsAndPreservesCaptureTime() async throws {
        let fixture = scripted([
            .init(status: 200, json: Self.audio), .init(status: 200, json: Self.manifest),
            .init(status: 200, json: Self.audio),
        ])
        defer { fixture.close() }
        let book = audioBook(fixture)
        let remote = try #require(await fixture.provider.fetchAudiobookProgress(for: book))
        #expect(remote.positionSeconds == 72)
        #expect(remote.percentage == 0.4)
        #expect(remote.trackIndex == 1)
        #expect(remote.updatedAt == Date(timeIntervalSince1970: 1_767_268_800))
        try await fixture.provider.updatePlaybackProgress(book: book, sessionId: nil, currentTime: 63.125, isFinished: false, timeListened: 0)
        try #require(fixture.requests.count == 3)
        let body = try fixture.jsonBody(2)
        #expect(body["assetId"] as? String == "B")
        #expect(body["positionMs"] as? Int == 3125)
        #expect(body["capturedAt"] as? String == "2026-01-01T12:00:05.000Z")
        #expect(body["baseRevision"] as? Int == 3)
    }

    @Test func revisionConflictDoesNotOverwriteNewerRemotePosition() async throws {
        let newer = Self.audio.replacingOccurrences(of: "12:00:00", with: "12:05:00")
        let fixture = scripted([
            .init(status: 200, json: Self.manifest), .init(status: 204, json: ""),
            .init(status: 409, json: "{}"), .init(status: 200, json: Self.manifest),
            .init(status: 200, json: newer),
        ])
        defer { fixture.close() }
        let book = audioBook(fixture)
        await #expect(throws: LibraryProgressSuperseded.self) {
            try await fixture.provider.updatePlaybackProgress(book: book, sessionId: nil, currentTime: 60, isFinished: false, timeListened: 0)
        }
        #expect(fixture.requests.filter { $0.httpMethod == "PUT" }.count == 1)
        let body = try fixture.jsonBody(2)
        #expect(body["assetId"] as? String == "B")
        #expect(body["positionMs"] as? Int == 0)
        #expect(body["baseRevision"] as? Int == 0)
    }

    @Test func manifestRetryKeepsTheOriginalOperationAndPosition() async throws {
        let newer = Self.manifest.replacingOccurrences(of: "v1", with: "v2")
        let fixture = scripted([
            .init(status: 200, json: Self.manifest), .init(status: 200, json: ""),
            .init(status: 412, json: "{}"), .init(status: 200, json: newer),
            .init(status: 200, json: Self.audio), .init(status: 200, json: Self.audio),
        ])
        defer { fixture.close() }
        try await fixture.provider.updatePlaybackProgress(
            book: audioBook(fixture), sessionId: nil, currentTime: 61, isFinished: false, timeListened: 0
        )
        try #require(fixture.requests.count == 6)
        let first = try fixture.jsonBody(2)
        let retry = try fixture.jsonBody(5)
        #expect(retry["operationId"] as? String == first["operationId"] as? String)
        #expect(retry["positionMs"] as? Int == 1000)
        #expect(retry["manifestRevision"] as? String == "v2")
        #expect(retry["baseRevision"] as? Int == 3)
    }

    @Test func pdfPageIsOneBasedOnTheWireAndNewerTextWins() async throws {
        let fixture = scripted([
            .init(status: 200, json: #"{"items":[{"fileId":412,"percentage":25,"text":{"page":17,"updatedAt":"2026-01-01T12:00:00Z"}}]}"#),
            .init(status: 200, json: #"{"results":[{"fileId":412,"status":"superseded"}]}"#),
        ])
        defer { fixture.close() }
        let book = ebook(fixture, format: "pdf")
        let remote = try #require(await fixture.provider.fetchEbookProgress(for: book))
        #expect(fixture.requests.first?.url?.path == "/api/v1/reading-progress")
        #expect(fixture.requests.first?.url?.query == "fileId=412")
        #expect(ReaderLocatorProgress.parsePDFLocator(remote.locator) == 16)
        await #expect(throws: LibraryProgressSuperseded.self) {
            try await fixture.provider.updateEbookProgress(for: book, progress: 0.25, epubLocator: remote.locator)
        }
        try #require(fixture.requests.count == 2)
        #expect(fixture.requests.last?.httpMethod == "PUT")
        #expect(fixture.requests.last?.url?.path == "/api/v1/reading-progress")
        let write = try #require((fixture.jsonBody(1)["writes"] as? [[String: Any]])?.first)
        #expect(write["fileId"] as? Int == 412)
        #expect(write["editedAt"] as? String == "2026-01-01T12:00:05.000Z")
        #expect(write["kind"] as? String == "text")
        #expect(write["text"] as? [String: Int] == ["page": 17])
    }

    @Test func samePercentageCanMoveBetweenReadiumFragments() async throws {
        let saved = BookOrbitFixtureProtocol.Reply(status: 200, json: #"{"results":[{"fileId":412,"status":"saved"}]}"#)
        let fixture = scripted([saved, saved])
        defer { fixture.close() }
        let book = ebook(fixture)
        for (index, fragment) in ["p2", "p3"].enumerated() {
            let locator = #"{"href":"chapter.xhtml","type":"application/xhtml+xml","locations":{"totalProgression":0.42,"fragments":["\#(fragment)"]}}"#
            try await fixture.provider.updateEbookProgress(for: book, progress: 0.42, epubLocator: locator)
            let write = try #require((fixture.jsonBody(index)["writes"] as? [[String: Any]])?.first)
            let text = try #require(write["text"] as? [String: Any])
            let sent = try #require(text["locator"] as? [String: Any])
            let locations = try #require(sent["locations"] as? [String: Any])
            #expect(locations["fragments"] as? [String] == [fragment])
            #expect(text["cfi"] == nil)
        }
    }

    @Test func locatorWritesCarryOnlyThePortableReadiumContract() async throws {
        let saved = BookOrbitFixtureProtocol.Reply(status: 200, json: #"{"results":[{"fileId":412,"status":"saved"}]}"#)
        let fixture = scripted([saved, saved])
        defer { fixture.close() }
        let book = ebook(fixture)
        let highlight = String(repeating: "h", count: 2048)
        let oversizedBefore = String(repeating: "b", count: 513)
        let ids = (0..<9).map { #""p\#($0)""# }.joined(separator: ",")
        let locator = """
            {"href":"/OEBPS/ch%20one.xhtml#frag","type":"text/plain","locations":{"progression":0.25,\
            "totalProgression":1.5,"position":12.5,"cssSelector":"#p12 > span",\
            "cfi":"epubcfi(/6/4!/4/2:1)","domRange":{"start":{"cssSelector":"#p12"}},\
            "enveSourceEngine":"foliate","enveSpineIndex":3,\
            "fragments":["t=12.5","epubcfi(/6/4!/4/2)","#intro",\(ids)]},\
            "text":{"highlight":"\(highlight)","before":"\(oversizedBefore)","after":"After"}}
            """
        try await fixture.provider.updateEbookProgress(for: book, progress: 0.42, epubLocator: locator)
        let write = try #require((fixture.jsonBody(0)["writes"] as? [[String: Any]])?.first)
        #expect(write["kind"] as? String == "text")
        #expect(abs((write["percentage"] as? Double ?? 0) - 42) < 0.0001)
        let sent = try #require((write["text"] as? [String: Any])?["locator"] as? [String: Any])
        #expect(sent["href"] as? String == "OEBPS/ch one.xhtml")
        #expect(sent["type"] as? String == "application/xhtml+xml")
        let locations = try #require(sent["locations"] as? [String: Any])
        #expect(locations["progression"] as? Double == 0.25)
        #expect(locations["totalProgression"] == nil)
        #expect(locations["position"] == nil)
        #expect(locations["cssSelector"] as? String == "#p12 > span")
        #expect(locations["fragments"] as? [String] == ["intro"] + (0..<7).map { "p\($0)" })
        #expect(locations["cfi"] == nil && locations["domRange"] == nil)
        #expect(locations["enveSourceEngine"] == nil && locations["enveSpineIndex"] == nil)
        let text = try #require(sent["text"] as? [String: Any])
        #expect((text["highlight"] as? String)?.utf8.count == 2048)
        #expect(text["before"] == nil)
        #expect(text["after"] as? String == "After")

        let legacy = #"{"href":"","locations":{"cfi":"epubcfi(/6/8!/4/2:5)","enveSourceEngine":"foliate","totalProgression":0.42}}"#
        try await fixture.provider.updateEbookProgress(for: book, progress: 0.42, epubLocator: legacy)
        let second = try #require((fixture.jsonBody(1)["writes"] as? [[String: Any]])?.first)
        #expect(second["text"] == nil)
        #expect(second["kind"] as? String == "text")
    }

    @Test func narrationWritesResolveTheSectionWithoutMintingACFI() async throws {
        let saved = BookOrbitFixtureProtocol.Reply(status: 200, json: #"{"results":[{"fileId":412,"status":"saved"}]}"#)
        let fixture = scripted([saved, saved])
        defer { fixture.close() }
        let book = ebook(fixture)

        let modern = """
            {"href":"chapter.xhtml","type":"application/xhtml+xml","locations":{"totalProgression":0.42,\
            "fragments":["s12","t=34.5"],"enveNarration":true,"enveSpokenTime":34.5,"enveSpineIndex":3}}
            """
        try await fixture.provider.updateEbookProgress(for: book, progress: 0.42, epubLocator: modern)
        let write = try #require((fixture.jsonBody(0)["writes"] as? [[String: Any]])?.first)
        #expect(write["kind"] as? String == "narration")
        let narration = try #require(write["narration"] as? [String: Any])
        #expect(narration["seconds"] as? Double == 34.5)
        #expect(narration["fragment"] as? String == "chapter.xhtml#s12")
        #expect(narration["sectionIndex"] as? Int == 3)
        let sent = try #require((write["text"] as? [String: Any])?["locator"] as? [String: Any])
        #expect((sent["locations"] as? [String: Any])?["fragments"] as? [String] == ["s12"])
        #expect((sent["locations"] as? [String: Any])?["enveNarration"] == nil)

        let legacy = """
            {"href":"","locations":{"cfi":"epubcfi(/6/8!/4/2:5)","enveSourceEngine":"foliate",\
            "enveNarration":true,"fragments":["s7","t=12"],"totalProgression":0.3}}
            """
        try await fixture.provider.updateEbookProgress(for: book, progress: 0.3, epubLocator: legacy)
        let second = try #require((fixture.jsonBody(1)["writes"] as? [[String: Any]])?.first)
        #expect(second["kind"] as? String == "narration")
        let fallback = try #require(second["narration"] as? [String: Any])
        #expect(fallback["sectionIndex"] as? Int == 3)
        #expect(fallback["seconds"] as? Double == 12)
        #expect(second["text"] == nil)
    }

    @Test func serverLocatorOutranksTheLegacyCFIOnTheSameRow() async throws {
        func hearth(_ position: String) -> BookOrbitFixtureProtocol.Reply {
            .init(status: 200, json: """
                {"currentlyReading":{"books":[{"bookId":41,"fileId":410,"fileFormat":"m4b",
                  "audioFile":{"id":410,"format":"m4b"},"positions":[\(position)]}]}}
                """)
        }
        let both = #"{"fileId":412,"percentage":40,"cfi":"epubcfi(/6/8!/4/2:10)","locator":{"href":"OEBPS/chapter.xhtml","type":"application/xhtml+xml","locations":{"progression":0.3}},"updatedAt":"2026-01-01T12:00:06Z"}"#
        let preferredFixture = scripted([hearth(both)])
        defer { preferredFixture.close() }
        let preferred = try #require(
            try await preferredFixture.provider.fetchContinueSnapshot().progress
                .first { $0.libraryItemId == "41_ebook_412" }
        )
        let locator = try #require(preferred.epubLocator)
        #expect(EpubLocationBridge.href(from: locator) == "OEBPS/chapter.xhtml")
        #expect(!locator.contains("epubcfi("))
        #expect(EpubLocationBridge.sourceEngine(from: locator) == .readium)

        let legacy = #"{"fileId":412,"percentage":40,"cfi":"epubcfi(/6/8!/4/2:10)","updatedAt":"2026-01-01T12:00:06Z"}"#
        let legacyFixture = scripted([hearth(legacy)])
        defer { legacyFixture.close() }
        let fallback = try #require(
            try await legacyFixture.provider.fetchContinueSnapshot().progress
                .first { $0.libraryItemId == "41_ebook_412" }
        )
        #expect(EpubLocationBridge.epubCFI(from: fallback.epubLocator) == "epubcfi(/6/8!/4/2:10)")
        #expect(EpubLocationBridge.sourceEngine(from: fallback.epubLocator) == .foliate)
    }

    @Test func restorableServerLocatorOutranksALegacyLocalCFI() {
        var book = Book(id: "41", title: "Legacy", source: .bookOrbit, mediaType: .ebook)
        book.lastUpdate = Date(timeIntervalSince1970: 1_000_000)
        book.ebookProgress = 0.4
        book.epubLocator = EpubLocationBridge.readiumLocator(
            href: nil, epubCFI: "epubcfi(/6/8!/4/2:10)", fraction: 0.4, sourceEngine: .foliate
        )
        let newer = UserMediaProgress(
            id: book.id, libraryItemId: book.id, providerId: book.providerId, episodeId: nil,
            currentTime: 0, progress: 0.5, isFinished: false, duration: 0,
            lastUpdate: book.lastUpdate.addingTimeInterval(60), ebookProgress: 0.5
        )
        let restorable = #"{"href":"chapter.xhtml","type":"application/xhtml+xml","locations":{"progression":0.2,"totalProgression":0.5}}"#
        let coarse = #"{"href":"chapter.xhtml","type":"application/xhtml+xml","locations":{"totalProgression":0.5}}"#
        #expect(!BookOrbitSyncStrategy.serverProgressIsStale(book: book, serverProgress: newer, serverLocator: restorable))
        #expect(!BookOrbitSyncStrategy.serverProgressIsStale(book: book, serverProgress: newer, serverLocator: coarse))
    }

    @Test func ignoresAnUntouchedFileAndRejectsAnUnrelatedEdition() async throws {
        let fixture = scripted([
            .init(status: 200, json: #"{"items":[{"fileId":412,"percentage":0,"updatedAt":null}]}"#),
            .init(status: 200, json: #"{"items":[{"fileId":411,"percentage":0,"resetAt":"2026-01-01T12:00:06Z"}]}"#),
        ])
        defer { fixture.close() }
        let book = ebook(fixture)
        let untouched = try await fixture.provider.fetchEbookProgress(for: book)
        #expect(untouched == nil)
        await #expect(throws: ProviderError.self) { try await fixture.provider.fetchEbookProgress(for: book) }
    }

    @Test func mismatchedSelectedEbookNeverReadsOrWritesAnotherEdition() async {
        let fixture = scripted([])
        defer { fixture.close() }
        let book = ebook(fixture, file: "411")
        await #expect(throws: ProviderError.self) { try await fixture.provider.fetchEbookProgress(for: book) }
        await #expect(throws: ProviderError.self) {
            try await fixture.provider.updateEbookProgress(for: book, progress: 0.1, epubLocator: nil)
        }
        #expect(fixture.requests.isEmpty)
    }

    @Test func progressRequestsCannotCrossNativeFormats() async {
        let fixture = scripted([])
        defer { fixture.close() }
        let audio = audioBook(fixture)
        let text = ebook(fixture)
        await #expect(throws: ProviderError.self) { try await fixture.provider.fetchEbookProgress(for: audio) }
        await #expect(throws: ProviderError.self) { try await fixture.provider.fetchAudiobookProgress(for: text) }
        await #expect(throws: ProviderError.self) {
            try await fixture.provider.updateEbookProgress(for: audio, progress: 0.55, epubLocator: nil)
        }
        await #expect(throws: ProviderError.self) {
            try await fixture.provider.updatePlaybackProgress(
                book: text, sessionId: nil, currentTime: 3.6, isFinished: false, timeListened: 0
            )
        }
        #expect(fixture.requests.isEmpty)
    }

    @Test func audioBookmarksUseGlobalMillisecondsAndUUIDRoutes() async throws {
        let id = UUID()
        let json = """
            {"id":"\(id)","positionMs":72125,"createdAt":"2026-01-01T12:00:00Z","title":"Chapter","note":"First"}
            """
        let fixture = scripted([
            .init(status: 200, json: "[\(json)]"),
            .init(status: 201, json: json),
            .init(status: 200, json: json.replacingOccurrences(of: "First", with: "Edited")),
            .init(status: 204, json: ""),
        ])
        defer { fixture.close() }
        let book = audioBook(fixture)
        let bookmarks = try await fixture.provider.fetchNativeAudioBookmarks(for: book)
        #expect(bookmarks.first?.positionMs == 72125)
        let mark = Bookmark(id: id.uuidString, bookId: book.stableId, position: 72.125, title: "Chapter", note: "Edited")
        try await fixture.provider.saveNativeAudioBookmark(mark, for: book)
        try await fixture.provider.deleteNativeAudioBookmark(for: book, id: id)
        #expect(fixture.requests.map(\.httpMethod) == ["GET", "POST", "PATCH", "DELETE"])
        #expect(fixture.requests.last?.url?.path == "/api/v1/audiobooks/41/bookmarks/\(id)")
        let body = try fixture.jsonBody(1)
        #expect(body["clientId"] as? String == id.uuidString)
        #expect(body["positionMs"] as? Int == 72125)
        #expect(body["positionSeconds"] == nil)
    }
}

extension EnveLibraryConnectionTests {
    @Test func onlyExplicitGatewayHeadersSurvive() {
        let headers = EnveLibrarySession.gatewayHeaders([
            "Cookie": "omitted", "HoSt": "omitted", "PROXY-Authorization": "omitted",
            "content-length": "omitted", "Transfer-Encoding": "omitted", " Authorization ": "omitted",
            "X-Gateway": "allowed",
        ])
        #expect(headers == ["X-Gateway": "allowed"])
    }

    @Test func chapterLocatorRoundTripsThroughReadiumAndBookmarks() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let contents = root.appendingPathComponent("book")
        try FileManager.default.createDirectory(at: contents.appendingPathComponent("META-INF"), withIntermediateDirectories: true)
        let files = [
            "mimetype": "application/epub+zip",
            "META-INF/container.xml": #"<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="package.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"#,
            "package.opf": #"<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata/><manifest><item id="cover" href="cover.xhtml" media-type="application/xhtml+xml"/><item id="main" href="main.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="cover" linear="no"/><itemref idref="main"/></spine></package>"#,
            "cover.xhtml": #"<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Cover</title></head><body><p>Title page</p></body></html>"#,
            "main.xhtml": #"<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Chapter</title></head><body><p id="line">The first line is here. This is the second sentence.</p></body></html>"#,
        ]
        for (path, value) in files { try Data(value.utf8).write(to: contents.appendingPathComponent(path)) }
        let file = root.appendingPathComponent("position.epub")
        try await FileManager.default.zipItem(at: contents, to: file, shouldKeepParent: false)
        let raw = #"{"href":"main.xhtml","type":"application/xhtml+xml","locations":{"fragments":["line"],"totalProgression":0.38},"text":{"highlight":"first line"}}"#
        let location = try #require(await ReaderInitialLocationResolver.libraryReadiumLocator(
            raw, progress: 0.38, publication: nil
        ))
        #expect(location.href.string.hasSuffix("main.xhtml"))
        #expect(location.locations.totalProgression == 0.38)
        let json = try location.jsonString()
        let fixture = scripted([
            .init(status: 200, json: #"{"results":[{"fileId":412,"status":"saved"}]}"#),
            .init(status: 201, json: #"{"id":17,"createdAt":"2026-01-01T12:00:00Z","title":"Here"}"#),
        ])
        defer { fixture.close() }
        var book = ebook(fixture)
        book.ebookFileURL = file
        try await fixture.provider.updateEbookProgress(for: book, progress: 0.38, epubLocator: json)
        let bookmark = Bookmark(bookId: book.stableId, position: 0.38, title: "Here", locator: json, mediaType: .ebook)
        _ = try await fixture.provider.createReaderBookmark(for: book, bookmark: bookmark)
        let write = try #require((fixture.jsonBody(0)["writes"] as? [[String: Any]])?.first)
        let text = try #require(write["text"] as? [String: Any])
        let sent = try #require(text["locator"] as? [String: Any])
        #expect(sent["href"] as? String == "main.xhtml")
        #expect(text["cfi"] == nil)
        let body = try fixture.jsonBody(1)
        let saved = try #require(body["locator"] as? [String: Any])
        #expect((saved as NSDictionary).isEqual(to: sent))
        #expect(body["cfi"] == nil)
        #expect(body["bookFileId"] as? Int == 412)
    }
}
