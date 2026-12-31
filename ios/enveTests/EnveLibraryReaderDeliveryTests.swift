import Foundation
import Testing

@testable import enve

@MainActor
private final class ReaderDeliveryStub: @MainActor ReaderDeliveryProvider {
    var connection: ServerConnection
    var capabilities: ProviderCapabilities { [] }
    var options: ReaderDelivery.Options?
    var files: [Int: [ReaderDelivery.File]] = [:]
    var rejected: Set<Int> = []
    var sendFailure: (any Error)?
    var page = ReaderDelivery.RequestPage(requests: [], hasOlder: false)
    private(set) var sent: [[ReaderDelivery.Item]] = []
    private(set) var inboxFilters: [Int?] = []
    private(set) var actions: [String] = []

    init() {
        connection = ServerConnection(name: "Library", url: "https://library.invalid", type: .enveLibrary)
        connection.userId = "7"
        connection.isConnected = true
        options = .init(
            canSend: true, destinations: [.init(id: 5, label: "Paperwhite", kind: .koreader)],
            maximumItems: 50, formats: ["epub", "pdf"]
        )
    }

    func validateConnection() async throws -> Bool { true }
    func readerDeliveryOptions() async throws -> ReaderDelivery.Options? { options }
    func readerDeliveryFiles(bookID: Int) async throws -> [ReaderDelivery.File] { files[bookID] ?? [] }

    func sendToReader(_ items: [ReaderDelivery.Item], destinationID: Int) async throws -> [ReaderDelivery.Outcome] {
        sent.append(items)
        if let sendFailure { throw sendFailure }
        return items.map {
            let declined = rejected.contains($0.bookID)
            return .init(key: $0.key, status: declined ? .rejected : .queued, reason: declined ? "Not allowed" : nil)
        }
    }

    func readerDeliveryRequests(bookID: Int?) async throws -> ReaderDelivery.RequestPage {
        inboxFilters.append(bookID)
        return page
    }

    func updateReaderDelivery(_ requestID: Int, action: ReaderDelivery.Action) async throws {
        actions.append("\(requestID)/\(action.rawValue)")
    }
}

@MainActor
struct EnveLibraryReaderDeliveryTests {
    private static let identity = #"{"apiVersion":1,"product":"Enve Library","features":["native-sessions","room-delivery-v1"]}"#
    private static let destinations = """
        {"canSend":true,"items":[
            {"id":5,"label":" Paperwhite ","kind":"koreader","active":1},
            {"id":6,"label":"Mail","kind":"email","active":1},
            {"id":7,"label":"Shelf","kind":"kobo","active":1},
            {"id":5,"label":"Again","kind":"koreader","active":0},
            {"id":0,"label":"Broken","kind":"koreader","active":1}
        ],"limits":{"items":500,"formats":["EPUB","pdf"]}}
        """

    private let suite = "reader-delivery-\(UUID().uuidString)"

    private func deliveries(_ provider: any ReaderDeliveryProvider) throws -> ReaderDeliveries {
        let scope = try #require(ReaderDeliveries.Scope(provider.connection, profileID: "adult"))
        let keys = ReaderDeliveryKeyStore(defaults: try #require(UserDefaults(suiteName: suite)))
        return ReaderDeliveries(scope: scope, profileID: "adult", keys: keys) { provider }
    }

    private func signedIn(_ fixture: EnveLibraryFixtureServer) -> EnveLibraryProvider {
        fixture.provider.connection.userId = "7"
        fixture.provider.connection.isConnected = true
        return fixture.provider
    }

    private func book(_ id: String, _ provider: any ReaderDeliveryProvider, ebook: Bool = true) -> Book {
        var book = Book(id: id, title: "Volume \(id)", providerId: provider.connection.id, source: .enveLibrary)
        book.mediaType = ebook ? .ebook : .audiobook
        return book
    }

    @Test func accountInboxLoadsWithoutSelectingOrSendingABook() async throws {
        let stub = ReaderDeliveryStub()
        let model = ReaderDeliveryModel(deliveries: try deliveries(stub), books: [])
        await model.load()
        #expect(model.phase == .ready)
        #expect(stub.inboxFilters == [nil])
        #expect(!model.canSend && stub.sent.isEmpty)
    }

    @Test func offersOnlyAdvertisedSupportedDestinations() async throws {
        let old = EnveLibraryFixtureServer([
            .init(status: 200, json: #"{"apiVersion":1,"product":"Enve Library","features":["native-sessions"]}"#),
        ])
        defer { old.close() }
        #expect(try await old.provider.readerDeliveryOptions() == nil)
        #expect(old.requests.map(\.url?.path) == ["/api/v1/enve"])

        let fixture = EnveLibraryFixtureServer([
            .init(status: 200, json: Self.identity),
            .init(status: 200, json: Self.destinations),
            .init(status: 200, json: Self.destinations.replacingOccurrences(of: #""canSend":true"#, with: #""canSend":false"#)),
        ])
        defer { fixture.close() }
        let advertised = try await fixture.provider.readerDeliveryOptions()
        let options = try #require(advertised)
        #expect(options.canSend)
        #expect(options.destinations == [.init(id: 5, label: "Paperwhite", kind: .koreader)])
        #expect(options.maximumItems == EnveLibraryProvider.readerDeliveryItemLimit)
        #expect(options.formats == ["epub", "pdf"])
        #expect(try await fixture.provider.readerDeliveryOptions()?.canSend == false)
        #expect(fixture.requests.map(\.url?.path) == [
            "/api/v1/enve", "/api/v1/enve/room-delivery/destinations", "/api/v1/enve/room-delivery/destinations",
        ])
        #expect(fixture.requests.allSatisfy {
            !$0.httpShouldHandleCookies && $0.value(forHTTPHeaderField: "Authorization") == "Bearer fixture-token"
        })
    }

    @Test func listsAuthorizedFilesInAcceptedFormats() async throws {
        let fixture = EnveLibraryFixtureServer([
            .init(status: 200, json: """
                {"id":41,"title":"Atlas","files":[
                    {"id":412,"format":"EPUB","filename":"atlas.epub","role":"primary"},
                    {"id":413,"format":"m4b","filename":"atlas.m4b","role":"primary"},
                    {"id":412,"format":"pdf","filename":"again.pdf","role":"content"},
                    {"id":0,"format":"pdf","filename":"broken.pdf","role":"content"},
                    {"id":414,"filename":"unknown","role":"content"}
                ]}
                """),
            .init(status: 200, json: #"{"id":99,"files":[]}"#),
        ])
        defer { fixture.close() }
        let api = try deliveries(signedIn(fixture))
        defer { UserDefaults.standard.removePersistentDomain(forName: suite) }

        let files = try await api.files(bookID: 41, accepting: ["epub", "pdf"])
        #expect(files == [.init(id: 412, format: "epub", filename: "atlas.epub")])
        await #expect(throws: ProviderError.self) { try await api.files(bookID: 41, accepting: ["epub"]) }
        #expect(fixture.requests.map(\.url?.path) == ["/api/v1/books/41", "/api/v1/books/41"])

        #expect(api.bookID(for: book("41_ebook_412", fixture.provider)) == 41)
        #expect(api.catalogFileID(for: book("41_ebook_412", fixture.provider)) == 412)
        #expect(api.catalogFileID(for: book("41", fixture.provider, ebook: false)) == nil)
        let foreign = Book(id: "41", title: "Other", providerId: UUID(), source: .enveLibrary)
        #expect(api.bookID(for: foreign) == nil)
    }

    @Test func anUnansweredSendRepeatsItsKeyOnTheWire() async throws {
        let fixture = EnveLibraryFixtureServer([.init(status: 503, json: #"{"message":"busy"}"#)])
        defer { fixture.close() }
        let api = try deliveries(signedIn(fixture))
        defer { UserDefaults.standard.removePersistentDomain(forName: suite) }
        let destination = ReaderDelivery.Destination(id: 5, label: "Paperwhite", kind: .koreader)
        let selection = ReaderDeliveries.Selection(bookID: 41, fileID: 412)

        await #expect(throws: ProviderError.self) { try await api.send([selection], to: destination) }
        let first = try fixture.jsonBody(0)
        #expect(first["deviceId"] as? Int == 5)
        let item = try #require((first["items"] as? [[String: Any]])?.first)
        let key = try #require(item["key"] as? String)
        #expect(UUID(uuidString: key) != nil && key == key.lowercased())
        #expect(item["bookId"] as? Int == 41 && item["fileId"] as? Int == 412)
        #expect(fixture.requests.first?.url?.path == "/api/v1/enve/room-delivery")
        #expect(fixture.requests.first?.httpMethod == "POST")

        BookOrbitFixtureProtocol.store.install([
            .init(status: 200, json: #"{"items":[{"key":"\#(key.uppercased())","status":"duplicate"}]}"#),
            .init(status: 200, json: #"{"items":[]}"#),
        ], host: fixture.host)
        let outcomes = try await api.send([selection], to: destination)
        #expect(outcomes.map(\.status) == [.duplicate])
        let retried = try #require((try fixture.jsonBody(0)["items"] as? [[String: Any]])?.first)
        #expect(retried["key"] as? String == key)

        await #expect(throws: ProviderError.self) { try await api.send([selection], to: destination) }
        let later = try #require((try fixture.jsonBody(1)["items"] as? [[String: Any]])?.first)
        #expect(later["key"] as? String != key)
    }

    @Test func keysAreSeparatePerReaderAndFileAndSurviveARelaunch() async throws {
        let stub = ReaderDeliveryStub()
        defer { UserDefaults.standard.removePersistentDomain(forName: suite) }
        let destination = ReaderDelivery.Destination(id: 5, label: "Paperwhite", kind: .koreader)
        let other = ReaderDelivery.Destination(id: 6, label: "Sage", kind: .koreader)
        let selections = [ReaderDeliveries.Selection(bookID: 41, fileID: 412), .init(bookID: 42, fileID: 421)]
        stub.sendFailure = URLError(.notConnectedToInternet)

        await #expect(throws: URLError.self) { try await deliveries(stub).send(selections, to: destination) }
        await #expect(throws: URLError.self) { try await deliveries(stub).send(selections, to: destination) }
        await #expect(throws: URLError.self) { try await deliveries(stub).send([selections[0]], to: other) }
        #expect(stub.sent[0].map(\.key) == stub.sent[1].map(\.key))
        #expect(Set(stub.sent[0].map(\.key)).count == 2)
        #expect(stub.sent[2][0].key != stub.sent[0][0].key)

        stub.sendFailure = nil
        #expect(try await deliveries(stub).send(selections, to: destination).map(\.status) == [.queued, .queued])
        #expect(stub.sent[3].map(\.key) == stub.sent[0].map(\.key))
        _ = try await deliveries(stub).send(selections, to: destination)
        #expect(Set(stub.sent[4].map(\.key)).isDisjoint(with: stub.sent[0].map(\.key)))
    }

    @Test func anotherAccountServerOrSignedOutConnectionIsRefused() async throws {
        let stub = ReaderDeliveryStub()
        defer { UserDefaults.standard.removePersistentDomain(forName: suite) }
        let api = try deliveries(stub)
        let original = stub.connection
        let destination = ReaderDelivery.Destination(id: 5, label: "Paperwhite", kind: .koreader)
        let selection = ReaderDeliveries.Selection(bookID: 41, fileID: 412)

        stub.connection.token = "rotated"
        _ = try await api.send([selection], to: destination)
        let changes: [(inout ServerConnection) -> Void] = [
            { $0.userId = "8" },
            { $0.url += "/elsewhere" },
            { $0.isConnected = false },
            { $0.isArchived = true },
            { $0.type = .bookOrbit },
        ]
        for change in changes {
            stub.connection = original
            change(&stub.connection)
            await #expect(throws: ProviderError.self) { try await api.send([selection], to: destination) }
            await #expect(throws: ProviderError.self) { try await api.requests(bookID: nil) }
            await #expect(throws: ProviderError.self) { try await api.update(9, .cancel) }
        }
        #expect(stub.sent.count == 1 && stub.inboxFilters.isEmpty && stub.actions.isEmpty)
        var signedOut = original
        signedOut.isConnected = false
        #expect(ReaderDeliveries.Scope(signedOut, profileID: "adult") == nil)
        #expect(ReaderDeliveries.Scope(original, profileID: "child") != ReaderDeliveries.Scope(original, profileID: "adult"))
    }

    @Test func inboxReportsEveryStateAndActsThroughTheSession() async throws {
        let inbox = """
            {"items":[
                {"id":9,"device":"Paperwhite","bookId":41,"title":"Atlas","filename":"atlas.epub","state":"pending","reason":null,"available":true,"format":"EPUB"},
                {"id":8,"device":"Paperwhite","bookId":41,"title":"Atlas","filename":"atlas.epub","state":"transferring","available":true,"format":"epub"},
                {"id":7,"device":null,"bookId":41,"title":null,"filename":null,"state":"acknowledged","available":true,"format":"epub"},
                {"id":6,"device":"Paperwhite","bookId":41,"state":"failed","reason":"Device storage is full","available":true,"format":"epub"},
                {"id":5,"device":"Paperwhite","bookId":41,"state":"expired","available":false,"format":"epub"},
                {"id":4,"device":"Paperwhite","bookId":41,"state":"cancelled","available":true,"format":"epub"},
                {"id":3,"device":"Paperwhite","bookId":41,"state":"installed","available":true,"format":"epub"}
            ],"next":2,"counts":{"pending":1}}
            """
        let fixture = EnveLibraryFixtureServer([
            .init(status: 200, json: inbox),
            .init(status: 200, json: inbox.replacingOccurrences(of: #""id":4,"device":"Paperwhite","bookId":41"#, with: #""id":4,"device":"Paperwhite","bookId":77"#)),
            .init(status: 200, json: #"{"items":[],"counts":{}}"#),
            .init(status: 200, json: "{}"),
            .init(status: 204, json: ""),
            .init(status: 404, json: "{}"),
        ])
        defer { fixture.close() }
        let api = try deliveries(signedIn(fixture))
        defer { UserDefaults.standard.removePersistentDomain(forName: suite) }

        let page = try await api.requests(bookID: 41)
        #expect(page.hasOlder)
        #expect(page.requests.map(\.state) == [
            .pending, .transferring, .acknowledged, .failed, .expired, .cancelled, .unrecognized,
        ])
        #expect(page.requests.map(\.canCancel) == [true, true, false, false, false, false, false])
        #expect(page.requests.map(\.canRetry) == [false, false, false, true, false, true, false])
        #expect(page.requests[0].format == "epub" && page.requests[3].reason == "Device storage is full")
        #expect(fixture.requests[0].url?.query == "limit=24&bookId=41")
        await #expect(throws: ProviderError.self) { try await api.requests(bookID: 41) }

        let everything = try await api.requests(bookID: nil)
        #expect(everything.requests.isEmpty && !everything.hasOlder)
        #expect(fixture.requests[2].url?.query == "limit=24")

        try await api.update(9, .cancel)
        try await api.update(6, .retry)
        await #expect(throws: EnveLibraryProvider.FeatureError.self) { try await api.update(1, .retry) }
        #expect(fixture.requests.suffix(3).map(\.url?.path) == [
            "/api/v1/enve/room-delivery/9/cancel", "/api/v1/enve/room-delivery/6/retry", "/api/v1/enve/room-delivery/1/retry",
        ])
        #expect(fixture.requests.suffix(3).allSatisfy { $0.httpMethod == "POST" })
        #expect(EnveLibraryProvider.FeatureError.unavailable.readerDeliveryMessage?.contains("Refresh") == true)
        #expect(CancellationError().readerDeliveryMessage == nil)
    }

    @Test func seriesVolumesShareOneRequestAndKeepRejectedFilesSelected() async throws {
        let stub = ReaderDeliveryStub()
        defer { UserDefaults.standard.removePersistentDomain(forName: suite) }
        stub.files = [
            41: [.init(id: 411, format: "epub", filename: "atlas-2e.epub"), .init(id: 412, format: "epub", filename: "atlas.epub"),
                 .init(id: 499, format: "m4b", filename: nil)],
            42: [.init(id: 421, format: "pdf", filename: nil)],
            43: [.init(id: 431, format: "m4b", filename: nil)],
        ]
        stub.page = .init(requests: [
            .init(id: 9, device: "Paperwhite", bookID: 41, title: "Atlas", filename: nil, state: .pending, reason: nil,
                  isFileAvailable: true, format: "epub"),
        ], hasOlder: false)
        let foreign = Book(id: "50", title: "Elsewhere", providerId: UUID(), source: .enveLibrary)
        let model = ReaderDeliveryModel(deliveries: try deliveries(stub), books: [
            book("41", stub, ebook: false), book("41_ebook_412", stub), book("42", stub), book("43", stub, ebook: false), foreign,
        ])
        #expect(model.volumes.map(\.id) == [41, 42, 43])
        #expect(model.volumes[0].catalogFileID == 412)

        await model.load()
        #expect(model.phase == .ready && model.destinationID == 5)
        #expect(model.chosen == [41: 412])
        #expect(model.requests.map(\.id) == [9] && stub.inboxFilters == [nil])

        await model.toggle(42)
        await model.toggle(43)
        #expect(model.chosen == [41: 412, 42: 421])
        #expect(model.notes[43] == .problem("No file in a format this reader accepts."))
        model.choose(499, for: 41)
        #expect(model.chosen[41] == 412)
        model.choose(411, for: 41)

        stub.rejected = [42]
        await model.send()
        #expect(stub.sent.last?.map(\.fileID) == [411, 421])
        #expect(model.notes[41] == .accepted("Queued for Paperwhite"))
        #expect(model.notes[42] == .problem("Not allowed"))
        #expect(model.chosen == [42: 421] && model.sendError == nil)
        #expect(stub.inboxFilters == [nil, nil])

        await model.update(model.requests[0], .cancel)
        #expect(stub.actions == ["9/cancel"] && stub.inboxFilters.count == 3)
    }

    @Test func offlineSendKeepsTheSelectionForARetryWithTheSameKey() async throws {
        let stub = ReaderDeliveryStub()
        defer { UserDefaults.standard.removePersistentDomain(forName: suite) }
        stub.files = [41: [.init(id: 412, format: "epub", filename: nil)]]
        let model = ReaderDeliveryModel(deliveries: try deliveries(stub), books: [book("41", stub)])
        await model.load()
        #expect(stub.inboxFilters == [41])

        stub.sendFailure = URLError(.notConnectedToInternet)
        await model.send()
        #expect(model.sendError != nil && model.chosen == [41: 412] && !model.isSending)
        stub.sendFailure = nil
        await model.send()
        #expect(stub.sent[1].map(\.key) == stub.sent[0].map(\.key))
        #expect(model.chosen.isEmpty && !model.canSend)
    }

    @Test func serversWithoutDeliveryAndRequestLimitsAreRespected() async throws {
        let stub = ReaderDeliveryStub()
        defer { UserDefaults.standard.removePersistentDomain(forName: suite) }
        stub.files = [41: [.init(id: 412, format: "epub", filename: nil)], 42: [.init(id: 421, format: "epub", filename: nil)]]
        stub.options = .init(
            canSend: false,
            destinations: [.init(id: 5, label: "Paperwhite", kind: .koreader), .init(id: 6, label: "Sage", kind: .koreader)],
            maximumItems: 1, formats: ["epub"]
        )
        let model = ReaderDeliveryModel(deliveries: try deliveries(stub), books: [book("41", stub), book("42", stub)])
        await model.load()
        #expect(model.destinationID == nil && model.chosen == [41: 412])
        await model.toggle(42)
        #expect(model.chosen == [41: 412] && !model.canSelectMore)
        model.destinationID = 6
        #expect(!model.canSend)
        await model.send()
        #expect(stub.sent.isEmpty)

        stub.options = nil
        await model.refresh()
        #expect(model.phase == .unsupported)
    }
}
