import Foundation
import Testing

@testable import enve

@MainActor
struct CalibreReadingPositionTests {
    private static let connectionId = UUID(uuidString: "CA11B4E0-1111-4222-8333-444444444444")!
    private static let feed = URL(string: "http://calibre.example.invalid:8080/opds")!


    @Test func aContentServerAcquisitionNamesItsLibraryBookAndFormat() throws {
        let reference = try #require(CalibreReadingPosition.reference(
            forAcquisition: URL(string: "http://calibre.example.invalid:8080/get/epub/12/Calibre_Library")!,
            feedURL: Self.feed
        ))

        #expect(reference.libraryId == "Calibre_Library")
        #expect(reference.bookId == 12)
        #expect(reference.format == "EPUB")
        #expect(reference.fetchURL.absoluteString
            == "http://calibre.example.invalid:8080/book-get-last-read-position/Calibre_Library/12-EPUB")
        #expect(reference.submitURL.absoluteString
            == "http://calibre.example.invalid:8080/book-set-last-read-position/Calibre_Library/12/EPUB")
    }

    @Test func aURLPrefixAndTrailingFilenameAreKept() throws {
        let reference = try #require(CalibreReadingPosition.reference(
            forAcquisition: URL(string: "http://calibre.example.invalid:8080/books/get/EPUB/7/My%20Books/Title.epub")!,
            feedURL: Self.feed
        ))

        #expect(reference.libraryId == "My%20Books")
        #expect(reference.fetchURL.absoluteString
            == "http://calibre.example.invalid:8080/books/book-get-last-read-position/My%20Books/7-EPUB")
    }

    @Test(arguments: [
        "http://calibre.example.invalid:8080/opds/download/12/epub/",
        "http://calibre.example.invalid:8080/get/cover/12/Calibre_Library",
        "http://calibre.example.invalid:8080/get/EPUB/12",
        "http://calibre.example.invalid:8080/get/EPUB/twelve/Calibre_Library",
        "http://calibre.example.invalid:8080/get/EPUB/12/Calibre_Library?content_disposition=inline",
        "http://elsewhere.example.invalid:8080/get/EPUB/12/Calibre_Library",
    ])
    func otherAcquisitionsAreNotCalibrePositions(_ acquisition: String) {
        #expect(CalibreReadingPosition.reference(
            forAcquisition: URL(string: acquisition)!,
            feedURL: Self.feed
        ) == nil)
    }

    @Test func onlyMatchingEPUBFormatsSynchronize() throws {
        let epub = try #require(CalibreReadingPosition.reference(
            forAcquisition: URL(string: "http://calibre.example.invalid:8080/get/EPUB/1/lib")!,
            feedURL: Self.feed
        ))
        let pdf = try #require(CalibreReadingPosition.reference(
            forAcquisition: URL(string: "http://calibre.example.invalid:8080/get/PDF/1/lib")!,
            feedURL: Self.feed
        ))

        #expect(CalibreReadingPosition.isSynchronizable(epub, ebookFormat: "epub"))
        #expect(!CalibreReadingPosition.isSynchronizable(epub, ebookFormat: "pdf"))
        #expect(!CalibreReadingPosition.isSynchronizable(epub, ebookFormat: nil))
        #expect(!CalibreReadingPosition.isSynchronizable(pdf, ebookFormat: "pdf"))
    }


    @Test func theMostRecentDeviceWinsAndOtherFormatsAreIgnored() throws {
        let reference = try epubReference()
        let payload = Data("""
            {"12:EPUB": [
                {"device": "browser-a", "cfi": "epubcfi(/6/4)", "epoch": 1700000000, "pos_frac": 0.2},
                {"device": "browser-b", "cfi": null, "epoch": 1700000500.5, "pos_frac": 0.4}
            ],
            "12:PDF": [{"device": "browser-c", "cfi": null, "epoch": 1800000000, "pos_frac": 0.9}]}
            """.utf8)

        let position = try #require(try CalibreReadingPosition.readFetch(status: 200, data: payload, reference: reference))

        #expect(position.device == "browser-b")
        #expect(position.fraction == 0.4)
        #expect(position.recordedAt == Date(timeIntervalSince1970: 1700000500.5))
    }

    @Test func browserPositionRestoresAReadiumLocatorWithoutAResourcePath() throws {
        let reference = try epubReference()
        let payload = Data(#"{"12:EPUB":[{"epoch":1700000000,"pos_frac":0.4,"cfi":"epubcfi(/10/2/4/2[p1]/1:23)"}]}"#.utf8)
        let position = try #require(try CalibreReadingPosition.readFetch(status: 200, data: payload, reference: reference))
        let point = OPDSProgressionPoint(epubCFI: position.epubCFI)
        let book = Fixture.book(partKey: nil, mediaType: .ebook, format: "epub")
        let locator = OPDSProgressionMapping.ebookLocator(for: book, point: point, progression: position.fraction)
        #expect(EpubLocationBridge.epubCFI(from: locator) == "epubcfi(/6/10!/4/2[p1]/1:23)")
        #expect(CalibreReadingPosition.viewerCFI(from: locator) == "epubcfi(/10/2/4/2[p1]/1:23)")
    }

    @Test func aBookWithoutPositionsReportsNothing() throws {
        let reference = try epubReference()

        #expect(try CalibreReadingPosition.readFetch(status: 200, data: Data("{}".utf8), reference: reference) == nil)
        #expect(try CalibreReadingPosition.readFetch(status: 200, data: Data(#"{"12:EPUB": []}"#.utf8), reference: reference) == nil)
    }

    @Test func refusalsMapOntoProgressionErrors() throws {
        let reference = try epubReference()

        #expect(throws: OPDSProgressionError.unauthorized(authenticateURL: nil)) {
            try CalibreReadingPosition.readFetch(status: 401, data: Data(), reference: reference)
        }
        #expect(throws: OPDSProgressionError.unexpectedStatus(404)) {
            try CalibreReadingPosition.readFetch(status: 404, data: Data("login required for sync".utf8), reference: reference)
        }
        #expect(throws: OPDSProgressionError.malformedPayload) {
            try CalibreReadingPosition.readFetch(status: 200, data: Data("<html>".utf8), reference: reference)
        }
        #expect(throws: OPDSProgressionError.unauthorized(authenticateURL: nil)) {
            try CalibreReadingPosition.readSubmit(status: 401)
        }
    }

    @Test func aSubmissionCarriesTheFractionAndViewerCFI() throws {
        let reference = try epubReference()
        let locator = "epubcfi(/6/10[chapter3]!/4/2[p1]/1:23)"
        let request = try #require(try CalibreReadingPosition.submitRequest(
            for: reference, device: "Enve", fraction: 0.4, locator: locator
        ))
        let body = try #require(request.httpBody)
        let json = try #require(try JSONSerialization.jsonObject(with: body) as? [String: Any])
        #expect(request.httpMethod == "POST")
        #expect(json["device"] as? String == "Enve")
        #expect(json["pos_frac"] as? Double == 0.4)
        #expect(json["cfi"] as? String == "epubcfi(/10/2/4/2[p1]/1:23)")
        #expect(CalibreReadingPosition.standardCFI(from: json["cfi"] as? String) == "/6/10!/4/2[p1]/1:23")
    }

    @Test func anUnusableLocatorNeverCreatesAWrite() throws {
        let reference = try epubReference()
        for locator in [nil, "", "epubcfi(/6/7!/4/2)", "epubcfi(/6/4!/4/2,/1:0,/1:9)"] {
            #expect(try CalibreReadingPosition.submitRequest(for: reference, device: "Enve", fraction: 0.4, locator: locator) == nil)
        }
    }

    @Test func accountsAreScopedToUserAndServer() {
        let alice = CalibreReadingPosition.accountKey(feedURL: Self.feed, username: "alice")
        let bob = CalibreReadingPosition.accountKey(feedURL: Self.feed, username: "bob")
        let aliceElsewhere = CalibreReadingPosition.accountKey(
            feedURL: URL(string: "https://calibre.example.invalid/opds")!,
            username: "alice"
        )

        #expect(alice != nil)
        #expect(alice != bob)
        #expect(alice != aliceElsewhere)
        #expect(CalibreReadingPosition.accountKey(feedURL: Self.feed, username: nil) == nil)
        #expect(CalibreReadingPosition.accountKey(feedURL: Self.feed, username: "") == nil)
    }

    @Test func theOptInPersistsAndLapsesForAnotherAccount() {
        let fixture = Fixture(username: "alice")
        defer { fixture.cleanUp() }

        #expect(!fixture.provider.calibreReadingPositionsEnabled)
        #expect(fixture.provider.setCalibreReadingPositionsEnabled(true))
        #expect(fixture.provider.calibreReadingPositionsEnabled)

        let reloaded = OPDSProgressionEndpointStore(defaults: fixture.defaults)
        let sameAccount = OPDSProvider(connection: fixture.connection, progressionEndpointStore: reloaded)
        var otherConnection = fixture.connection
        otherConnection.username = "bob"
        let otherAccount = OPDSProvider(connection: otherConnection, progressionEndpointStore: reloaded)

        #expect(sameAccount.calibreReadingPositionsEnabled)
        #expect(!otherAccount.calibreReadingPositionsEnabled)
    }

    @Test func anonymousConnectionsCannotOptIn() {
        let fixture = Fixture(username: nil)
        defer { fixture.cleanUp() }

        #expect(!fixture.provider.setCalibreReadingPositionsEnabled(true))
        #expect(!fixture.provider.calibreReadingPositionsEnabled)
        #expect(fixture.provider.calibreReadingPositionReference(for: fixture.book) == nil)
    }

    @Test func removingTheConnectionOrClearingForgetsTheOptIn() {
        let fixture = Fixture(username: "alice")
        defer { fixture.cleanUp() }

        fixture.provider.setCalibreReadingPositionsEnabled(true)
        fixture.store.retainConnections([])
        #expect(!OPDSProvider(
            connection: fixture.connection,
            progressionEndpointStore: OPDSProgressionEndpointStore(defaults: fixture.defaults)
        ).calibreReadingPositionsEnabled)

        fixture.provider.setCalibreReadingPositionsEnabled(true)
        fixture.store.clearAll()
        #expect(!fixture.provider.calibreReadingPositionsEnabled)
    }


    @Test func anOptedInEPUBUsesCalibrePositions() {
        let fixture = Fixture(username: "alice")
        defer { fixture.cleanUp() }

        #expect(fixture.provider.calibreReadingPositionReference(for: fixture.book) == nil)
        #expect(fixture.provider.progressServiceURL(for: fixture.book) == nil)
        #expect(!fixture.provider.hasProgressServices)

        fixture.provider.setCalibreReadingPositionsEnabled(true)

        #expect(fixture.provider.calibreReadingPositionReference(for: fixture.book)?.bookId == 12)
        #expect(fixture.provider.progressServiceURL(for: fixture.book)?.path
            == "/book-get-last-read-position/Calibre_Library/12-EPUB")
        #expect(fixture.provider.hasProgressServices)
    }

    @Test func anOPDSProgressionServiceTakesPrecedence() {
        let fixture = Fixture(username: "alice")
        defer { fixture.cleanUp() }
        let endpoint = URL(string: "http://calibre.example.invalid:8080/opds/progression/12")!

        fixture.provider.setCalibreReadingPositionsEnabled(true)
        fixture.store.apply(
            [fixture.book.stableId: OPDSProgressionEndpoint(url: endpoint)],
            connectionId: Self.connectionId,
            snapshotIsComplete: true
        )

        #expect(fixture.provider.calibreReadingPositionReference(for: fixture.book) == nil)
        #expect(fixture.provider.progressServiceURL(for: fixture.book) == endpoint)
    }

    @Test func audiobooksAndMismatchedFormatsStayLocal() {
        let fixture = Fixture(username: "alice")
        defer { fixture.cleanUp() }
        fixture.provider.setCalibreReadingPositionsEnabled(true)

        let audiobook = Fixture.book(partKey: fixture.book.partKey, mediaType: .audiobook, format: nil)
        let mismatched = Fixture.book(partKey: fixture.book.partKey, mediaType: .ebook, format: "pdf")

        #expect(fixture.provider.calibreReadingPositionReference(for: audiobook) == nil)
        #expect(fixture.provider.calibreReadingPositionReference(for: mismatched) == nil)
    }


    private func epubReference() throws -> CalibreReadingPosition.Reference {
        try #require(CalibreReadingPosition.reference(
            forAcquisition: URL(string: "http://calibre.example.invalid:8080/get/EPUB/12/Calibre_Library")!,
            feedURL: Self.feed
        ))
    }

    @MainActor private struct Fixture {
        let suiteName: String
        let defaults: UserDefaults
        let store: OPDSProgressionEndpointStore
        let connection: ServerConnection
        let provider: OPDSProvider
        let book: Book

        init(username: String?) {
            suiteName = "opds.progression.calibre.\(UUID().uuidString)"
            defaults = UserDefaults(suiteName: suiteName)!
            store = OPDSProgressionEndpointStore(defaults: defaults)
            connection = ServerConnection(
                id: CalibreReadingPositionTests.connectionId,
                name: "Calibre",
                url: CalibreReadingPositionTests.feed.absoluteString,
                type: .opds,
                username: username,
                password: username == nil ? nil : "fixture"
            )
            provider = OPDSProvider(connection: connection, progressionEndpointStore: store)
            book = Self.book(
                partKey: "http://calibre.example.invalid:8080/get/EPUB/12/Calibre_Library",
                mediaType: .ebook,
                format: "epub"
            )
        }

        static func book(partKey: String?, mediaType: AppMediaType, format: String?) -> Book {
            Book(
                id: "urn:calibre:12",
                title: "Fixture",
                duration: 1800,
                partKey: partKey,
                mediaType: mediaType,
                ebookFormat: format,
                libraryId: OPDSProvider.rootLibraryId,
                providerId: CalibreReadingPositionTests.connectionId,
                source: .opds
            )
        }

        func cleanUp() {
            defaults.removePersistentDomain(forName: suiteName)
        }
    }
}
