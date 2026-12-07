import Foundation
import Testing

@testable import enve

@MainActor
struct SiloBuild2249LiveTests {
    private struct Configuration: Decodable {
        let url: String
        let username: String
        let password: String
    }

    private func withProvider(_ body: (SiloProvider) async throws -> Void) async throws {
        let path = try #require(ProcessInfo.processInfo.environment["ENVE_SILO_2249_CONFIG"])
        let config = try JSONDecoder().decode(Configuration.self, from: Data(contentsOf: URL(fileURLWithPath: path)))
        let id = UUID().uuidString
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(id)
        let suite = "silo-2249-\(id)"
        let session = try ProfileSession(
            profile: FamilyProfile(id: id, name: "Silo 2249 verification", role: .adult),
            storage: ProfileStorageLocations(
                profileID: id, documentsDirectory: root.appendingPathComponent("Documents"),
                applicationSupportDirectory: root.appendingPathComponent("Support"),
                cachesDirectory: root.appendingPathComponent("Caches")
            ), defaults: UserDefaults(suiteName: suite)
        )
        let connection = ServerConnection(
            name: "Silo 2249 verification", url: config.url, type: .silo,
            username: config.username, password: config.password
        )
        let provider = SiloProvider(connection: connection, profileSession: session)
        do {
            try #require(await provider.validateConnection())
            try await body(provider)
            await session.retire()
        } catch {
            await session.retire()
            UserDefaults.standard.removePersistentDomain(forName: suite)
            try? FileManager.default.removeItem(at: root)
            throw error
        }
        UserDefaults.standard.removePersistentDomain(forName: suite)
        try? FileManager.default.removeItem(at: root)
    }

    private func books(_ provider: SiloProvider, library: String, request: RemoteCatalogRequest) async throws -> [Book] {
        var result: [Book] = []
        var cursor: String?
        var seen = Set<String>()
        repeat {
            let page = try await provider.fetchRemoteCatalogPage(libraryId: library, request: request, cursor: cursor, limit: 50)
            result += page.books
            cursor = page.nextCursor
            if let cursor { try #require(seen.insert(cursor).inserted) }
        } while cursor != nil
        #expect(Set(result.map(\.id)).count == result.count)
        return result
    }

    @Test(.enabled(if: ProcessInfo.processInfo.environment["ENVE_SILO_2249_CONFIG"] != nil))
    func loginLibrariesPaginationAndStatuses() async throws {
        try await withProvider { (provider: SiloProvider) async throws in
            let libraries = try await provider.fetchLibraries()
            #expect(Set(libraries.map(\.id)) == ["1", "2"])
            let all = RemoteCatalogRequest(search: nil, mediaType: nil, sort: .title)
            #expect(try await books(provider, library: "1", request: all).count == 120)
            #expect(try await books(provider, library: "2", request: all).count == 120)
            for (status, library, count) in [(RemoteCatalogStatus.listening, "1", 30), (.reading, "2", 30), (.finished, "1", 30), (.finished, "2", 30)] {
                var request = all
                request.status = status
                #expect(try await books(provider, library: library, request: request).count == count)
            }
            let restart = try await provider.fetchRemoteCatalogPage(libraryId: "2", request: all, cursor: "invalid-2249-cursor", limit: 50)
            #expect(restart.startsOver)
            #expect(restart.books.count == 50)
        }
    }

    @Test(.enabled(if: ProcessInfo.processInfo.environment["ENVE_SILO_2249_CONFIG"] != nil))
    func authorSearchBeyondPreviewAndCompoundFilters() async throws {
        try await withProvider { (provider: SiloProvider) async throws in
            for library in ["1", "2"] {
                let directory = try await provider.fetchRemoteCatalogFacetValues(libraryId: library, mediaType: nil, facet: .author, search: "")
                #expect(directory.values.count > 24)
                #expect(directory.values.contains("ZZ Beyond Preview Author"))
                #expect(directory.nextCursor == nil)
                #expect(!directory.hasMore)
                let search = try await provider.fetchRemoteCatalogFacetValues(libraryId: library, mediaType: nil, facet: .author, search: "ZZ")
                #expect(search.values == ["ZZ Beyond Preview Author"])
                var request = RemoteCatalogRequest(search: nil, mediaType: nil, sort: .title)
                request.authors = ["ZZ Beyond Preview Author"]
                request.genres = ["Fiction"]
                request.languages = ["en"]
                #expect(try await books(provider, library: library, request: request).count == 60)
            }
        }
    }

    @Test(.enabled(if: ProcessInfo.processInfo.environment["ENVE_SILO_2249_CONFIG"] != nil))
    func ebookSeriesWithoutSelectedMediaType() async throws {
        try await withProvider { (provider: SiloProvider) async throws in
            let explicit = try await provider.fetchRemoteCatalogFacetValues(libraryId: "2", mediaType: .ebook, facet: .series, search: "QA E")
            #expect(explicit.values == ["QA Ebook Series"])
            let inferred = try await provider.fetchRemoteCatalogFacetValues(libraryId: "2", mediaType: nil, facet: .series, search: "QA E")
            #expect(inferred.values == ["QA Ebook Series"])
            var request = RemoteCatalogRequest(search: nil, mediaType: nil, sort: .title)
            request.seriesNames = ["QA Ebook Series"]
            #expect(try await books(provider, library: "2", request: request).count == 120)
        }
    }

    @Test(.enabled(if: ProcessInfo.processInfo.environment["ENVE_SILO_2249_CONFIG"] != nil))
    func narratorWithEbookScopeReturnsEmptyWithoutError() async throws {
        try await withProvider { (provider: SiloProvider) async throws in
            var request = RemoteCatalogRequest(search: nil, mediaType: .audiobook, sort: .title)
            request.narrators = ["QA Narrator"]
            #expect(try await books(provider, library: "1", request: request).count == 120)
            request.mediaType = .ebook
            #expect(try await books(provider, library: "2", request: request).isEmpty)
        }
    }
}
