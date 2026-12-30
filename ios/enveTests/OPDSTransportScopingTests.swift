import Foundation
import Testing

@testable import enve

@MainActor
struct OPDSTransportScopingTests {
    @Test func feedRequestsCarryTheBearerTokenAndCustomHeaders() {
        let provider = OPDSProvider(connection: Self.tokenConnection())

        let request = provider.makeRequest(url: URL(string: "https://catalog.example.invalid/opds/root.json")!)

        #expect(request.value(forHTTPHeaderField: "Authorization") == "Bearer feed-token")
        #expect(request.value(forHTTPHeaderField: "CF-Access-Client-Id") == "client-id")
        #expect(request.value(forHTTPHeaderField: "Accept")?.contains("application/opds+json") == true)
    }

    @Test func coversAndDownloadsOnTheFeedOriginKeepTheirCredentials() {
        let provider = OPDSProvider(connection: Self.tokenConnection())

        for path in ["/covers/1.jpg", "/files/1.epub"] {
            let request = provider.makeRequest(url: URL(string: "https://catalog.example.invalid\(path)")!)
            #expect(request.value(forHTTPHeaderField: "Authorization") == "Bearer feed-token")
            #expect(request.value(forHTTPHeaderField: "CF-Access-Client-Id") == "client-id")
        }
    }

    @Test(arguments: [
        "https://evil.example.invalid/opds/steal",
        "http://catalog.example.invalid/opds/steal",
        "https://catalog.example.invalid:8443/opds/steal",
        "https://catalog.example.invalid.evil.test/opds/steal",
    ])
    func aCrossOriginAcquisitionNeverReceivesCredentials(target: String) {
        let provider = OPDSProvider(connection: Self.tokenConnection())

        let request = provider.makeRequest(url: URL(string: target)!)

        #expect(request.value(forHTTPHeaderField: "Authorization") == nil)
        #expect(request.value(forHTTPHeaderField: "CF-Access-Client-Id") == nil)
    }
    @Test(arguments: [
        "https://progress.example.invalid/p",
        "http://catalog.example.invalid/opds/p",
        "https://catalog.example.invalid:8443/opds/p",
    ])
    func aProgressionServiceOffTheFeedOriginIsCalledAnonymously(target: String) {
        let provider = OPDSProvider(connection: Self.tokenConnection())

        let request = provider.progressionRequest(
            "PUT",
            endpoint: OPDSProgressionEndpoint(url: URL(string: target)!)
        )

        #expect(request.value(forHTTPHeaderField: "Authorization") == nil)
        #expect(request.value(forHTTPHeaderField: "CF-Access-Client-Id") == nil)
        #expect(request.value(forHTTPHeaderField: "Accept") == "application/opds-progression+json")
    }

    @Test func aProgressionServiceOnTheFeedOriginStillAuthenticates() {
        let provider = OPDSProvider(connection: Self.tokenConnection())

        let request = provider.progressionRequest(
            "GET",
            endpoint: OPDSProgressionEndpoint(
                url: URL(string: "https://catalog.example.invalid/opds/1/progression")!
            )
        )

        #expect(request.value(forHTTPHeaderField: "Authorization") == "Bearer feed-token")
        #expect(request.value(forHTTPHeaderField: "CF-Access-Client-Id") == "client-id")
    }

    @Test(arguments: [
        "http://catalog.example.invalid/opds/root.json",
        "ftp://catalog.example.invalid/opds/root.json",
        "https://reader:secret@mirror.example.invalid/opds/root.json",
    ])
    func anUnsafeRedirectIsNotFollowedAtAll(target: String) async {
        #expect(await Self.feedRedirect(to: target) == nil)
    }

    @Test func aSafeCrossOriginRedirectIsFollowedWithoutTheCredentials() async {
        let forwarded = await Self.feedRedirect(to: "https://mirror.example.invalid/opds/root.json")

        #expect(forwarded != nil)
        #expect(forwarded?.value(forHTTPHeaderField: "Authorization") == nil)
        #expect(forwarded?.value(forHTTPHeaderField: "CF-Access-Client-Id") == nil)
    }

    @Test func aFeedURLWithoutASchemeStillProducesAUsableOrigin() {
        var connection = Self.tokenConnection()
        connection.url = "catalog.example.invalid/opds/"
        let provider = OPDSProvider(connection: connection)

        let request = provider.makeRequest(url: URL(string: "http://catalog.example.invalid/opds/root.json")!)

        #expect(provider.feedURL().absoluteString == "http://catalog.example.invalid/opds/")
        #expect(request.value(forHTTPHeaderField: "Authorization") == "Bearer feed-token")
    }

    @Test(arguments: [ConnectionAuthMode.auto, .usernamePassword])
    func editingAnOPDSPasswordUpdatesTheFeedRequest(mode: ConnectionAuthMode) {
        var connection = Self.tokenConnection()
        connection.authMode = mode
        connection.username = "reader"
        connection.opdsSourceSecret = "new password"

        #expect(connection.password == "new password")
        #expect(connection.token == nil)
        #expect(connection.opdsSourceSecret == "new password")
        let provider = OPDSProvider(connection: connection)
        let request = provider.makeRequest(url: provider.feedURL())
        let expected = "Basic " + Data("reader:new password".utf8).base64EncodedString()
        #expect(request.value(forHTTPHeaderField: "Authorization") == expected)

        connection.opdsSourceSecret = nil
        #expect(connection.password == nil)
        #expect(connection.token == nil)
    }

    @Test func aPublicCatalogCanStartRequiringAPassword() {
        var connection = ServerConnection(name: "Catalog", url: "https://catalog.example.invalid/opds", type: .opds)
        connection.opdsSourceSecret = "password"
        connection.username = "reader"
        #expect(connection.password == "password")
        #expect(connection.token == nil)
    }

    @Test(arguments: [ConnectionAuthMode.auto, .token, .usernamePassword])
    func editingATokenOnlyCatalogPreservesBearerAuthentication(mode: ConnectionAuthMode) {
        var connection = Self.tokenConnection()
        connection.authMode = mode
        connection.password = "stale"
        #expect(connection.opdsSourceSecret == connection.token)
        connection.opdsSourceSecret = "replacement"
        #expect(connection.password == nil)
        #expect(OPDSProvider(connection: connection).authorizationHeaderValue == "Bearer replacement")
    }

    @Test func aPasswordConnectionSendsBasicRatherThanABearerHeader() {
        var connection = Self.tokenConnection()
        connection.username = "reader"
        connection.password = "secret"
        let provider = OPDSProvider(connection: connection)

        let request = provider.makeRequest(url: URL(string: "https://catalog.example.invalid/opds/root.json")!)
        let expected = "Basic \(Data("reader:secret".utf8).base64EncodedString())"

        #expect(request.value(forHTTPHeaderField: "Authorization") == expected)
        #expect(provider.getStreamingHeaders()["Authorization"] == expected)
        #expect(provider.getStreamingHeaders()["CF-Access-Client-Id"] == "client-id")
        // `AVURLAsset` and the image cache supply their own `Accept`; the feed's would say the wrong thing.
        #expect(provider.getStreamingHeaders()["Accept"] == nil)
    }

    @Test func credentialHeadersStopAtTheFeedOrigin() {
        let provider = OPDSProvider(connection: Self.tokenConnection())

        #expect(provider.credentialHeaders(for: URL(string: "https://catalog.example.invalid/x.mp3")!).isEmpty == false)
        #expect(provider.credentialHeaders(for: URL(string: "https://cdn.example.invalid/x.mp3")!).isEmpty)
    }

    @Test func aPasswordConnectionSendsNothingOffTheFeedOrigin() {
        var connection = Self.tokenConnection()
        connection.username = "reader"
        connection.password = "secret"
        let provider = OPDSProvider(connection: connection)

        let request = provider.makeRequest(url: URL(string: "https://cdn.example.invalid/files/1.epub")!)

        #expect(request.value(forHTTPHeaderField: "Authorization") == nil)
    }

    @Test func aConnectionWithNoCredentialsSendsNoAuthorization() {
        var connection = Self.tokenConnection()
        connection.token = nil
        connection.customHeaders = nil
        let provider = OPDSProvider(connection: connection)

        let request = provider.makeRequest(url: URL(string: "https://catalog.example.invalid/opds/root.json")!)

        #expect(request.value(forHTTPHeaderField: "Authorization") == nil)
    }

    @Test func downloadPayloadsMustMatchTheFormatTheServerClaimed() {
        let html = Data("<!DOCTYPE html><html><body>Sign in</body></html>".utf8)
        let zip = Data([0x50, 0x4B, 0x03, 0x04, 0x00])
        let pdf = Data("%PDF-1.7\n".utf8)
        let rar = Data("Rar!\u{1A}\u{07}".utf8)

        #expect(!OPDSProvider.payload(html, matches: .epub))
        #expect(!OPDSProvider.payload(html, matches: .cbz))
        #expect(!OPDSProvider.payload(html, matches: .pdf))
        #expect(OPDSProvider.payload(zip, matches: .epub))
        #expect(OPDSProvider.payload(zip, matches: .cbz))
        #expect(OPDSProvider.payload(pdf, matches: .pdf))
        #expect(OPDSProvider.payload(rar, matches: .cbr))
        // MOBI-family and FictionBook files have no dependable signature, so the declared type decides.
        #expect(OPDSProvider.payload(html, matches: .mobi))
    }

    @Test func aCrossOriginRedirectShedsEveryCredentialHeader() async {
        let forwarded = await Self.redirect(
            to: "https://evil.example.invalid/steal",
            through: Self.scopedDelegate()
        )

        #expect(forwarded?.value(forHTTPHeaderField: "Authorization") == nil)
        #expect(forwarded?.value(forHTTPHeaderField: "Cookie") == nil)
        #expect(forwarded?.value(forHTTPHeaderField: "CF-Access-Client-Id") == nil)
        // Only the secrets go; the request itself still follows the redirect.
        #expect(forwarded?.value(forHTTPHeaderField: "Accept") == "application/epub+zip")
    }

    @Test(arguments: [
        "http://catalog.example.invalid/files/1.epub",
        "https://catalog.example.invalid:8443/files/1.epub",
        "https://catalog.example.invalid.evil.test/files/1.epub",
    ])
    func aRedirectToANearMissOriginAlsoShedsThem(target: String) async {
        let forwarded = await Self.redirect(to: target, through: Self.scopedDelegate())

        #expect(forwarded?.value(forHTTPHeaderField: "Authorization") == nil)
        #expect(forwarded?.value(forHTTPHeaderField: "CF-Access-Client-Id") == nil)
    }

    @Test func aSameOriginRedirectKeepsTheCredentials() async {
        let forwarded = await Self.redirect(
            to: "https://catalog.example.invalid/files/moved/1.epub",
            through: Self.scopedDelegate()
        )

        #expect(forwarded?.value(forHTTPHeaderField: "Authorization") == "Bearer feed-token")
        #expect(forwarded?.value(forHTTPHeaderField: "CF-Access-Client-Id") == "client-id")
    }
    @Test func anUnscopedDelegateFallsBackToTheTasksOwnOrigin() async {
        let delegate = URLSessionDownloadProgressDelegate(progressHandler: { _ in })

        let crossOrigin = await Self.redirect(to: "https://elsewhere.example.invalid/file", through: delegate)
        let sameOrigin = await Self.redirect(to: "https://catalog.example.invalid/files/moved.epub", through: delegate)

        #expect(crossOrigin?.value(forHTTPHeaderField: "Authorization") == nil)
        #expect(crossOrigin?.value(forHTTPHeaderField: "Cookie") == nil)
        #expect(sameOrigin?.value(forHTTPHeaderField: "Authorization") == "Bearer feed-token")
        #expect(sameOrigin?.value(forHTTPHeaderField: "Cookie") == "session=1")
    }

    @Test(arguments: [
        "http://catalog.example.invalid/files/1.epub",
        "ftp://catalog.example.invalid/files/1.epub",
        "https://reader:secret@catalog.example.invalid/files/1.epub",
    ])
    func aDownloadIsNotFollowedToAnUnsafeDestination(target: String) async {
        #expect(await Self.redirect(to: target, through: Self.scopedDelegate()) == nil)
    }

    @Test func onlyTheAllowedOriginAnswersABasicOrDigestChallenge() {
        let origin = HTTPOrigin(url: URL(string: "https://catalog.example.invalid/opds/")!)

        #expect(origin.matches(Self.protectionSpace(host: "catalog.example.invalid", port: 443)))
        #expect(origin.matches(Self.protectionSpace(host: "CATALOG.example.invalid", port: 443)))
        #expect(!origin.matches(Self.protectionSpace(host: "evil.example.invalid", port: 443)))
        #expect(!origin.matches(Self.protectionSpace(host: "catalog.example.invalid", port: 8443)))
        #expect(!origin.matches(Self.protectionSpace(host: "catalog.example.invalid", port: 443, scheme: "http")))
    }

    @Test func rejectedPasswordsAreNotResubmitted() {
        let url = URL(string: "https://catalog.example.invalid/opds/")!
        let origin = HTTPOrigin(url: url)
        let basic = Self.protectionSpace(host: "catalog.example.invalid", port: 443)
        let digest = URLProtectionSpace(
            host: "catalog.example.invalid", port: 443, protocol: "https",
            realm: nil, authenticationMethod: NSURLAuthenticationMethodHTTPDigest
        )
        var request = URLRequest(url: url)
        #expect(origin.acceptsPasswordChallenge(basic, previousFailureCount: 0, request: request))
        #expect(!origin.acceptsPasswordChallenge(basic, previousFailureCount: 1, request: request))
        request.setValue("Basic fixture", forHTTPHeaderField: "Authorization")
        #expect(!origin.acceptsPasswordChallenge(basic, previousFailureCount: 0, request: request))
        #expect(origin.acceptsPasswordChallenge(digest, previousFailureCount: 0, request: request))
        #expect(!origin.acceptsPasswordChallenge(digest, previousFailureCount: 1, request: request))
    }

    @Test func anOriginWithoutAHostMatchesNothing() {
        let origin = HTTPOrigin(url: URL(string: "mailto:librarian@example.invalid")!)

        #expect(!origin.isResolvable)
        #expect(!origin.matches(URL(string: "https://catalog.example.invalid/opds/")!))
        #expect(!origin.matches(Self.protectionSpace(host: "catalog.example.invalid", port: 443)))
    }

    private static func scopedDelegate() -> URLSessionDownloadProgressDelegate {
        URLSessionDownloadProgressDelegate(
            progressHandler: { _ in },
            allowedOrigin: URL(string: "https://catalog.example.invalid/opds/")!,
            sensitiveHeaderNames: ["CF-Access-Client-Id"]
        )
    }

    private static func protectionSpace(
        host: String,
        port: Int,
        scheme: String = "https"
    ) -> URLProtectionSpace {
        URLProtectionSpace(
            host: host,
            port: port,
            protocol: scheme,
            realm: nil,
            authenticationMethod: NSURLAuthenticationMethodHTTPBasic
        )
    }

    private static func redirect(
        to target: String,
        through delegate: URLSessionDownloadProgressDelegate
    ) async -> URLRequest? {
        var request = URLRequest(url: URL(string: target)!)
        request.setValue("Bearer feed-token", forHTTPHeaderField: "Authorization")
        request.setValue("client-id", forHTTPHeaderField: "CF-Access-Client-Id")
        request.setValue("session=1", forHTTPHeaderField: "Cookie")
        request.setValue("application/epub+zip", forHTTPHeaderField: "Accept")

        let source = URL(string: "https://catalog.example.invalid/files/1.epub")!
        let session = URLSession(configuration: .ephemeral)
        defer { session.invalidateAndCancel() }

        return await withCheckedContinuation { continuation in
            delegate.urlSession(
                session,
                task: session.downloadTask(with: source),
                willPerformHTTPRedirection: HTTPURLResponse(
                    url: source,
                    statusCode: 302,
                    httpVersion: "HTTP/1.1",
                    headerFields: ["Location": target]
                )!,
                newRequest: request,
                completionHandler: { continuation.resume(returning: $0) }
            )
        }
    }

    private static func feedRedirect(to target: String) async -> URLRequest? {
        let delegate = OPDSSessionDelegate(
            origin: URL(string: "https://catalog.example.invalid/opds/")!,
            username: nil,
            password: nil,
            credentialHeaderNames: ["Authorization", "CF-Access-Client-Id"]
        )
        var request = URLRequest(url: URL(string: target)!)
        request.setValue("Bearer feed-token", forHTTPHeaderField: "Authorization")
        request.setValue("client-id", forHTTPHeaderField: "CF-Access-Client-Id")

        let source = URL(string: "https://catalog.example.invalid/opds/root.json")!
        let session = URLSession(configuration: .ephemeral)
        defer { session.invalidateAndCancel() }

        return await withCheckedContinuation { continuation in
            delegate.urlSession(
                session,
                task: session.dataTask(with: source),
                willPerformHTTPRedirection: HTTPURLResponse(
                    url: source,
                    statusCode: 302,
                    httpVersion: "HTTP/1.1",
                    headerFields: ["Location": target]
                )!,
                newRequest: request,
                completionHandler: { continuation.resume(returning: $0) }
            )
        }
    }

    private static func tokenConnection() -> ServerConnection {
        ServerConnection(
            name: "Fixture",
            url: "https://catalog.example.invalid/opds/",
            type: .opds,
            token: "feed-token",
            customHeaders: ["CF-Access-Client-Id": "client-id"]
        )
    }
}
