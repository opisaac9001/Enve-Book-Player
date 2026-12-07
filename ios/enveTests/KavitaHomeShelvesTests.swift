import Foundation
import Testing

@testable import enve

private final class KavitaShelfTransportStub: KavitaProvider, @unchecked Sendable {
    var requests: [URLRequest] = []
    var shelfStatus = 200
    var pagination: String?
    var wantToReadJSON = #"[{"id":3,"name":"Alpha","libraryId":5,"format":1},{"id":9,"name":"Empty","libraryId":5,"format":1},{"id":4,"name":"Beta","libraryId":6,"format":1}]"#
    var listsJSON = #"[{"id":7,"title":"Event Order","itemCount":4,"promoted":true},{"id":8,"title":"Mine"}]"#
    var itemsJSON = #"[{"id":1,"order":0,"seriesId":4,"chapterId":21,"libraryId":6},{"id":2,"order":1,"seriesId":3,"chapterId":12,"libraryId":5},{"id":3,"order":2,"seriesId":3,"chapterId":11},{"id":4,"order":3,"seriesId":3,"chapterId":999,"libraryId":5}]"#
    var volumes = [
        "3": #"[{"id":7,"chapters":[{"id":11,"range":"1","pages":100,"pagesRead":100},{"id":12,"range":"2","pages":40,"pagesRead":10}]}]"#,
        "4": #"[{"id":8,"chapters":[{"id":21,"range":"1","pages":30,"pagesRead":0}]}]"#,
    ]

    override func send(_ request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        requests.append(request)
        let url = try #require(request.url)
        var status = 200
        var headers: [String: String] = [:]
        let body: String
        switch url.path {
        case "/api/Library/libraries":
            body = #"[{"id":5,"name":"Comics","type":1},{"id":6,"name":"More Comics","type":1}]"#
        case "/api/want-to-read/v2":
            body = wantToReadJSON
            status = shelfStatus
            if let pagination { headers["Pagination"] = pagination }
        case "/api/ReadingList/lists":
            body = listsJSON
            status = shelfStatus
            if let pagination { headers["Pagination"] = pagination }
        case "/api/ReadingList/items":
            body = itemsJSON
            status = shelfStatus
        case "/api/Series/volumes":
            body = volumes[Self.query("seriesId", in: url) ?? ""] ?? "[]"
        case let path where path.hasPrefix("/api/Series/"):
            let id = url.lastPathComponent
            body = #"{"id":\#(id),"name":"Series \#(id)","libraryId":\#(id == "4" ? 6 : 5),"format":1}"#
        default:
            body = "[]"
            status = 404
        }
        return (Data(body.utf8), try #require(HTTPURLResponse(url: url, statusCode: status, httpVersion: nil, headerFields: headers)))
    }

    static func query(_ name: String, in url: URL) -> String? {
        URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == name }?.value
    }

    func requests(to path: String) -> [URLRequest] {
        requests.filter { $0.url?.path == path }
    }
}

@MainActor
private final class ShelfScript {
    var responses: [Int: Result<KavitaShelfPage<KavitaReadingList>, any Error>] = [:]
    var requested: [Int] = []

    func page(_ index: Int) throws -> KavitaShelfPage<KavitaReadingList> {
        requested.append(index)
        guard let response = responses[index] else { throw URLError(.badServerResponse) }
        return try response.get()
    }
}

@MainActor
struct KavitaHomeShelvesTests {
    private func makeProvider() -> KavitaShelfTransportStub {
        KavitaShelfTransportStub(connection: ServerConnection(
            name: "Fixture", url: "https://kavita.example.invalid", type: .kavita, token: "fixture"
        ))
    }

    private func list(_ id: Int) -> KavitaReadingList {
        KavitaReadingList(id: id, title: "List \(id)", itemCount: nil)
    }

    @Test func wantToReadPostsAnEmptyFilterAndShowsEachSeriesAtItsNextUnreadIssue() async throws {
        let provider = makeProvider()
        provider.pagination = #"{"currentPage":2,"itemsPerPage":3,"totalItems":9,"totalPages":3}"#
        let page = try await provider.fetchWantToRead(page: 1, pageSize: 3)

        let request = try #require(provider.requests(to: "/api/want-to-read/v2").first)
        let url = try #require(request.url)
        #expect(request.httpMethod == "POST")
        #expect(request.value(forHTTPHeaderField: "X-API-Key") == "fixture")
        #expect(KavitaShelfTransportStub.query("pageNumber", in: url) == "2")
        #expect(KavitaShelfTransportStub.query("pageSize", in: url) == "3")
        let body = try #require(request.httpBody)
        let filter = try #require(try JSONSerialization.jsonObject(with: body) as? [String: Any])
        #expect((filter["statements"] as? [Any])?.isEmpty == true)

        // Series 3 has finished its first issue; series 9 has nothing readable and is left out.
        #expect(page.items.map(\.id) == ["3:7:12", "4"])
        #expect(page.items.map(\.libraryId) == ["5", "6"])
        #expect(page.hasMore)
    }

    @Test func pagingFollowsThePaginationHeaderAndFallsBackToAFullPage() async throws {
        let provider = makeProvider()
        provider.pagination = #"{"currentPage":3,"itemsPerPage":3,"totalItems":9,"totalPages":3}"#
        #expect(try await provider.fetchWantToRead(page: 2, pageSize: 3).hasMore == false)

        provider.pagination = nil
        #expect(try await provider.fetchWantToRead(page: 0, pageSize: 3).hasMore)
        #expect(try await provider.fetchWantToRead(page: 0, pageSize: 24).hasMore == false)
    }

    @Test func readingListsArePagedWithoutLoadingAnyListBody() async throws {
        let provider = makeProvider()
        provider.pagination = #"{"currentPage":1,"itemsPerPage":2,"totalItems":5,"totalPages":3}"#
        let page = try await provider.fetchReadingLists(page: 0, pageSize: 2)

        let request = try #require(provider.requests(to: "/api/ReadingList/lists").first)
        let url = try #require(request.url)
        #expect(request.httpMethod == "POST")
        #expect(KavitaShelfTransportStub.query("includePromoted", in: url) == "true")
        #expect(KavitaShelfTransportStub.query("pageNumber", in: url) == "1")
        #expect(KavitaShelfTransportStub.query("pageSize", in: url) == "2")
        #expect(page.items == [
            KavitaReadingList(id: 7, title: "Event Order", itemCount: 4), KavitaReadingList(id: 8, title: "Mine", itemCount: nil),
        ])
        #expect(page.hasMore)
        #expect(provider.requests(to: "/api/ReadingList/items").isEmpty)
        #expect(provider.requests(to: "/api/Series/volumes").isEmpty)
    }

    @Test func aReadingListKeepsServerOrderAndOpensTheExactIssueEachEntryNames() async throws {
        let provider = makeProvider()
        let entries = try await provider.fetchReadingListEntries(listId: 7)

        let request = try #require(provider.requests(to: "/api/ReadingList/items").first)
        let url = try #require(request.url)
        #expect(request.httpMethod == "GET")
        #expect(KavitaShelfTransportStub.query("readingListId", in: url) == "7")
        #expect(entries.map(\.chapterId) == [21, 12, 11, 999])
        #expect(entries.map(\.libraryId) == [6, 5, nil, 5])

        // Chapter 11 is series 3's first issue, which keeps its legacy series-only ID; chapter 999 no longer exists.
        let books = try await provider.fetchReadingListBooks(entries)
        #expect(books.map(\.id) == ["4", "3:7:12", "3"])
        #expect(provider.requests(to: "/api/Series/4").count == 1)
        #expect(provider.requests(to: "/api/Series/3").count == 1)

        let window = try await provider.fetchReadingListBooks(Array(entries.prefix(1)))
        #expect(window.map(\.id) == ["4"])
        #expect(provider.requests(to: "/api/Series/3").count == 1)
    }

    @Test(arguments: [404, 405])
    func aServerWithoutTheShelfReportsItUnsupported(status: Int) async {
        let provider = makeProvider()
        provider.shelfStatus = status
        do {
            _ = try await provider.fetchWantToRead(page: 0, pageSize: 3)
            Issue.record("Expected an unsupported shelf")
        } catch ProviderError.notImplemented {
        } catch {
            Issue.record("Unexpected error: \(error)")
        }
        do {
            _ = try await provider.fetchReadingLists(page: 0, pageSize: 3)
            Issue.record("Expected an unsupported shelf")
        } catch ProviderError.notImplemented {
        } catch {
            Issue.record("Unexpected error: \(error)")
        }
    }

    @Test func rejectedAndFailedShelfRequestsKeepTheirCause() async {
        let provider = makeProvider()
        provider.shelfStatus = 401
        do {
            _ = try await provider.fetchWantToRead(page: 0, pageSize: 3)
            Issue.record("Expected an authentication failure")
        } catch ProviderError.unauthorized {
        } catch {
            Issue.record("Unexpected error: \(error)")
        }
        provider.shelfStatus = 500
        do {
            _ = try await provider.fetchReadingListEntries(listId: 7)
            Issue.record("Expected a server failure")
        } catch ProviderError.serverError(let message) {
            #expect(message.contains("HTTP 500"))
        } catch {
            Issue.record("Unexpected error: \(error)")
        }
    }

    @Test func shelvesHonorSelectedAndHiddenLibrariesPerConnection() {
        var connection = ServerConnection(name: "Fixture", url: "https://kavita.example.invalid", type: .kavita, token: "fixture")
        #expect(KavitaShelfScope.includes(libraryId: "5", connection: connection, excludedLibraryKeys: []))
        connection.selectedLibraryIds = ["5"]
        #expect(KavitaShelfScope.includes(libraryId: "5", connection: connection, excludedLibraryKeys: []))
        #expect(!KavitaShelfScope.includes(libraryId: "6", connection: connection, excludedLibraryKeys: []))
        #expect(!KavitaShelfScope.includes(libraryId: "5", connection: connection, excludedLibraryKeys: ["\(connection.id.uuidString)_5"]))
        #expect(KavitaShelfScope.includes(libraryId: "5", connection: connection, excludedLibraryKeys: ["\(UUID().uuidString)_5"]))
    }

    @Test func aShelfKeepsLoadedPagesThroughAFailureAndRetriesTheSamePage() async {
        let script = ShelfScript()
        script.responses[0] = .success(KavitaShelfPage(items: [list(1), list(2)], hasMore: true))
        script.responses[1] = .failure(URLError(.timedOut))
        let loader = KavitaShelfLoader { try script.page($0) }

        await loader.loadNext()
        #expect(loader.items.map(\.id) == [1, 2])
        #expect(loader.hasLoaded && loader.hasMore && loader.error == nil)

        await loader.loadNext()
        #expect(loader.items.map(\.id) == [1, 2])
        #expect(loader.error != nil && loader.hasMore && !loader.isLoading)

        script.responses[1] = .success(KavitaShelfPage(items: [list(2), list(3)], hasMore: false))
        await loader.loadNext()
        #expect(loader.items.map(\.id) == [1, 2, 3])
        #expect(loader.error == nil && !loader.hasMore)
        #expect(script.requested == [0, 1, 1])

        await loader.loadNext()
        #expect(script.requested == [0, 1, 1])

        script.responses[0] = .success(KavitaShelfPage(items: [list(9)], hasMore: false))
        await loader.reload()
        #expect(loader.items.map(\.id) == [9])
        #expect(script.requested == [0, 1, 1, 0])
    }

    @Test func aShelfSkipsPagesEmptiedByHiddenLibrariesAndHidesUnsupportedServers() async {
        let script = ShelfScript()
        script.responses[0] = .success(KavitaShelfPage(items: [], hasMore: true))
        script.responses[1] = .success(KavitaShelfPage(items: [list(4)], hasMore: false))
        let loader = KavitaShelfLoader { try script.page($0) }
        await loader.loadNext()
        #expect(loader.items.map(\.id) == [4])
        #expect(script.requested == [0, 1])

        let unsupported = ShelfScript()
        unsupported.responses[0] = .failure(ProviderError.notImplemented)
        let hidden = KavitaShelfLoader { try unsupported.page($0) }
        await hidden.loadNext()
        #expect(hidden.isUnsupported && hidden.hasLoaded && hidden.items.isEmpty && hidden.error == nil && !hidden.hasMore)
        await hidden.loadNext()
        #expect(unsupported.requested == [0])
    }
}
