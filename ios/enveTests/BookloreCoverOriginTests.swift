import Foundation
import Testing

@testable import enve

@MainActor
struct BookloreCoverOriginTests {
    @Test func coverURLsRouteToBookloreOnlyOnItsOwnOrigin() async throws {
        let suite = UUID().uuidString
        let defaults = try #require(UserDefaults(suiteName: suite))
        let keychain = SharedKeychainStore(profileID: suite)
        let booklore = ServerConnection(name: "Booklore", url: "http://127.0.0.1:6060", type: .booklore)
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
}
