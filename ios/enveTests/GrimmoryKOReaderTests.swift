import Foundation
import Testing
@testable import enve

@MainActor
struct GrimmoryKOReaderTests {
    @Test func savedPasswordIsOnlyReusedForTheSameAccount() throws {
        let saved = try #require(BookloreKoreaderCredentials.draft(username: " reader ", password: UUID().uuidString, saved: nil))
        #expect(saved.username == "reader")
        #expect(saved.isActive)
        #expect(BookloreKoreaderCredentials.draft(username: "reader", password: "", saved: saved) == saved)
        #expect(BookloreKoreaderCredentials.draft(username: "other", password: "", saved: saved) == nil)
        #expect(BookloreKoreaderCredentials.draft(username: "reader", password: "", saved: nil) == nil)
        #expect(BookloreKoreaderCredentials.draft(username: "  ", password: UUID().uuidString, saved: saved) == nil)
    }

    @Test func onlyAnIdenticalEnabledEndpointAndAccountAreDuplicates() throws {
        let base = try #require(URL(string: "https://host.invalid/books/"))
        var saved = try #require(BookloreKoreaderCredentials.draft(username: "reader", password: UUID().uuidString, saved: nil))
        var config = KOReaderConfig(serverURL: "host.invalid/books/api/koreader/", username: saved.username,
                                    passwordHash: saved.passwordMD5)
        #expect(saved.matches(config, server: base))
        config.username = "other"
        #expect(!saved.matches(config, server: base))
        config.username = saved.username
        config.serverURL = "https://host.invalid/other/api/koreader"
        #expect(!saved.matches(config, server: base))
        config.serverURL = "https://host.invalid/books/api/koreader"
        saved.enabled = false
        #expect(!saved.matches(config, server: base))
    }

    @Test func sourceAloneRestoresTheAccountAndExchangesTheSameEPUBPosition() async throws {
        let fixture = try ReaderOfflineOpeningTests.Fixture(mode: .reachable)
        do {
            try await checkSync(fixture)
        } catch {
            await fixture.close()
            throw error
        }
        await fixture.close()
    }

    private func checkSync(_ fixture: ReaderOfflineOpeningTests.Fixture) async throws {
        let session = fixture.session
        let host = UUID().uuidString.lowercased() + ".invalid"
        let base = try #require(URL(string: "https://\(host)/books"))
        var connection = ServerConnection(name: "Shelf", url: base.absoluteString, type: .booklore)
        connection.isConnected = true
        let provider = BookloreProvider(connection: connection, profileSession: session)
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [BookOrbitFixtureProtocol.self]
        let sink = BookloreKoreaderSink(providerConnections: session.providerConnections, profileSession: session,
                                        configuration: configuration)
        defer {
            sink.retire()
            BookOrbitFixtureProtocol.store.remove(host)
            try? session.legacyKeychain.removeAll()
        }
        session.providerConnections.connections = [connection]
        session.providerConnections[connection.id] = provider
        let file = try await fixture.writeEPUB()
        let book = Book(id: "one", title: "One", mediaType: .ebook, ebookFormat: "epub",
                        ebookFileURL: file, lastUpdate: .distantPast, libraryId: "1", providerId: connection.id, source: .booklore)
        let hash = try #require(await KOReaderSyncService.computePartialMD5(fileURL: file))
        let pointer = "/body/DocFragment[2]/body/p[1]/text().4"
        let remote = """
        {"document":"\(hash)","percentage":0.63,"progress":"\(pointer)","timestamp":1700000000}
        """
        BookOrbitFixtureProtocol.store.install([
            .init(status: 200, json: #"{"username":"reader"}"#),
            .init(status: 401, json: "{}"),
            .init(status: 200, json: remote),
            .init(status: 200, json: "{}"),
            .init(status: 200, json: remote),
        ], host: host)
        let account = try #require(BookloreKoreaderCredentials.draft(username: "reader", password: UUID().uuidString, saved: nil))
        #expect(try await sink.testAuth(account, baseURL: base))
        session.koreaderSink.setCredentials(account, for: connection.id)
        let other = try #require(BookloreKoreaderCredentials.draft(username: "other", password: UUID().uuidString, saved: nil))
        #expect(try await !sink.testAuth(other, baseURL: base))
        #expect(sink.credentials(for: connection.id) == account)
        #expect(sink.isApplicable(to: book, domain: .ebook))
        #expect(!sink.isApplicable(to: book, domain: .audiobook))
        let position = try #require(await sink.pullBeforeOpening(book))
        #expect(position.percentage == 0.63)
        #expect(position.progress == pointer)
        await session.bookStore.upsertBooks([book])
        session.appState.hotCache.insert(book)
        #expect(await KOReaderSyncService.shared.mergeRemoteProgress(into: book, remote: position, profileSession: session))
        let restored = try #require(await session.bookStore.book(uniqueId: book.uniqueId))
        #expect(restored.canonicalEbookProgress == 0.63)
        let locator = try #require(restored.epubLocator)
        await sink.push(book: book, locatorJSON: locator, progress: 0.63, provider: provider, epubFileURL: file)
        var newer = book
        newer.lastUpdate = .now
        #expect(await sink.pullBeforeOpening(newer) == nil)
        let requests = BookOrbitFixtureProtocol.store.recorded(host)
        try #require(requests.count == 5)
        #expect(requests.map(\.httpMethod) == ["GET", "GET", "GET", "PUT", "GET"])
        #expect(requests[2].url?.path == "/books/api/koreader/syncs/progress/\(hash)")
        #expect(requests[3].url?.path == "/books/api/koreader/syncs/progress")
        let data = try #require(requests[3].httpBody)
        let sent = try JSONDecoder().decode(KOReaderProgress.self, from: data)
        #expect(sent.percentage == 0.63)
        #expect(sent.document == hash)
        #expect(sent.progress == pointer)
    }
}
