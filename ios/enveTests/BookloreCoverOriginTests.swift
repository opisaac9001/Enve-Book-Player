import Foundation
import Testing

@testable import enve

@MainActor
struct BookloreCoverOriginTests {
    @Test func coverURLsRouteToBookloreOnlyOnItsOwnOrigin() async throws {
        let suite = UUID().uuidString
        let defaults = try #require(UserDefaults(suiteName: suite))
        let keychain = SharedKeychainStore(profileID: suite)
        let booklore = ServerConnection(name: "Booklore", url: "HTTP://127.0.0.1:6060", type: .booklore)
        let bare = ServerConnection(name: "Bare", url: "books.example:7070/", type: .booklore)
        defer {
            defaults.removePersistentDomain(forName: suite)
            for id in [booklore.id, bare.id] { keychain.deleteAll(forConnectionId: id.uuidString) }
        }
        let store = ProviderConnectionStore(
            profileID: suite, defaults: defaults, keychain: keychain,
            serverConfig: ServerConfigStore(profileID: suite, defaults: defaults),
            initialConnections: [booklore, bare],
            providerFactory: { BookloreProvider(connection: $0) }
        )

        let own = try #require(URL(string: "http://127.0.0.1:6060/api/v1/media/book/7/cover"))
        #expect(store.bookloreProvider(for: own)?.connection.id == booklore.id)
        let otherPort = try #require(URL(string: "http://127.0.0.1:13378/api/items/li_1/cover?token=other"))
        #expect(store.bookloreProvider(for: otherPort) == nil)
        let otherScheme = try #require(URL(string: "https://127.0.0.1:6060/api/v1/media/book/7/cover"))
        #expect(store.bookloreProvider(for: otherScheme) == nil)
        let bareCover = try #require(URL(string: "http://BOOKS.example:7070/api/v1/media/book/1/cover"))
        #expect(store.bookloreProvider(for: bareCover)?.connection.id == bare.id)
        await store.retire()
    }

    @Test func imageFetcherRejectsOtherOriginsBeforeAuthenticating() async throws {
        let connection = ServerConnection(name: "Books", url: "HTTPS://books.example", type: .booklore)
        let provider = BookloreProvider(connection: connection)
        let own = try #require(URL(string: "https://BOOKS.example:443/cover"))
        #expect(BookloreTransport.origin(for: connection.url)?.matches(own) == true)
        let wrongPort = try #require(URL(string: "https://books.example:8443/cover"))
        do {
            _ = try await provider.fetchImageData(url: wrongPort)
            Issue.record("A cover on another port reached the authenticated fetcher")
        } catch ProviderError.invalidURL {}
        await provider.retire()
    }

    @Test func redirectedCoverKeepsCredentialsOnlyOnTheBookloreOrigin() async throws {
        let source = try #require(URL(string: "https://books.example/cover?token=fixture"))
        let delegate = BookloreAuthDelegate(username: "", password: "", origin: HTTPOrigin(url: source))
        delegate.customHeadersProvider = { ["X-Custom": "new-setting"] }
        let session = URLSession(configuration: .ephemeral)
        defer { session.invalidateAndCancel() }
        var original = URLRequest(url: source)
        original.setValue("fixture", forHTTPHeaderField: "X-Custom")
        original.setValue("previous", forHTTPHeaderField: "X-Removed-Setting")
        let task = session.dataTask(with: original)
        let redirect = try #require(HTTPURLResponse(url: source, statusCode: 302, httpVersion: nil, headerFields: nil))
        func follow(_ url: URL) async -> URLRequest? {
            var request = URLRequest(url: url)
            request.setValue("Bearer fixture", forHTTPHeaderField: "Authorization")
            request.setValue("previous", forHTTPHeaderField: "X-Removed-Setting")
            return await withCheckedContinuation { continuation in
                delegate.urlSession(session, task: task, willPerformHTTPRedirection: redirect, newRequest: request) {
                    continuation.resume(returning: $0)
                }
            }
        }

        let own = try #require(URL(string: "https://books.example:443/thumbnail"))
        let sameOrigin = await follow(own)
        #expect(sameOrigin?.value(forHTTPHeaderField: "X-Custom") == "fixture")

        let cdn = try #require(URL(string: "https://books.example:8443/thumbnail?token=cdn-signature"))
        let external = await follow(cdn)
        #expect(external?.url == cdn)
        #expect(external?.value(forHTTPHeaderField: "Authorization") == nil)
        #expect(external?.value(forHTTPHeaderField: "X-Custom") == nil)
        #expect(external?.value(forHTTPHeaderField: "X-Removed-Setting") == nil)

        let copied = try #require(URL(string: "https://books.example:8443/thumbnail?token=fixture"))
        #expect(await follow(copied) == nil)
    }
}
