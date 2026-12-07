import Foundation
import Network
import Testing

@testable import enve

@MainActor
@Suite(.serialized)
struct WebDAVDownloadTests {
    @Test(arguments: [ProviderType.webdav, .premiumize, .torbox], [false, true])
    func singleFileFollowsRedirectsAndScopesCredentials(type: ProviderType, crossOrigin: Bool) async throws {
        let audio = PlaybackTestAudioFixture.wave(seconds: 8)
        let cdn = try DownloadFixtureServer(audio: audio)
        let cdnPort = try await cdn.start()
        defer { cdn.stop() }
        let destination = crossOrigin ? "http://127.0.0.1:\(cdnPort)/book.wav" : "/book.wav"
        let origin = try DownloadFixtureServer(audio: audio, redirects: ["/start.wav": "/second.wav", "/second.wav": destination])
        let port = try await origin.start()
        defer { origin.stop() }
        let fixture = try DownloadLifecycleFixture()
        let book = configure(fixture, type: type, port: port, paths: ["start.wav"])
        try await fixture.startNetwork()
        await fixture.session.downloads.download(book: book)

        #expect(fixture.session.downloads.tasks.first?.status == .completed)
        let directory = fixture.session.localStorage.bookAudioDirectory(for: book.downloadKey)
        let files = try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
        let file = try #require(files.first { $0.lastPathComponent.hasPrefix("chapter_0.") })
        #expect(try Data(contentsOf: file) == audio)
        let auth = "authorization: basic \(WebDAVDownloadPlanProvider.basicAuthorizationHeader(username: "reader", password: "fixture-secret").lowercased())"
        let originRequests = origin.requests.filter { $0.hasPrefix("GET ") }
        #expect(originRequests.count == (crossOrigin ? 2 : 3))
        #expect(originRequests.allSatisfy { $0.lowercased().contains(auth) })
        if crossOrigin {
            let cdnRequests = cdn.requests.filter { $0.hasPrefix("GET /book.wav ") }
            #expect(cdnRequests.count == 1)
            #expect(cdnRequests.allSatisfy { !$0.lowercased().contains("authorization:") })
        }
        await fixture.close()
    }

    @Test func multipleFilesStillUseTheManagedDownloadPath() async throws {
        let audio = PlaybackTestAudioFixture.wave(seconds: 8)
        let server = try DownloadFixtureServer(audio: audio)
        let port = try await server.start()
        defer { server.stop() }
        let fixture = try DownloadLifecycleFixture()
        let book = configure(fixture, type: .webdav, port: port, paths: ["one.wav", "two.wav"])
        try await fixture.startNetwork()
        await fixture.session.downloads.download(book: book)

        #expect(fixture.session.downloads.tasks.first?.status == .completed)
        #expect(fixture.session.localStorage.localAudiobookFilesIfExists(for: book)?.count == 2)
        await fixture.close()
    }

    @Test(arguments: ["http://cdn.example.invalid/book.wav", "ftp://cdn.example.invalid/book.wav", "https://user:password@cdn.example.invalid/book.wav"])
    func foregroundDownloadRejectsUnsafeRedirects(destination: String) async throws {
        let fixture = try DownloadLifecycleFixture()
        let session = URLSession(configuration: .ephemeral)
        defer { session.invalidateAndCancel() }
        let source = URL(string: "https://webdav.example.invalid/book.wav")!
        let task = session.downloadTask(with: source)
        let response = HTTPURLResponse(url: source, statusCode: 302, httpVersion: "HTTP/1.1", headerFields: nil)!
        let result = await withCheckedContinuation { continuation in
            fixture.session.downloads.urlSession(session, task: task, willPerformHTTPRedirection: response,
                newRequest: URLRequest(url: URL(string: destination)!), completionHandler: { continuation.resume(returning: $0) })
        }
        #expect(result == nil)
        await fixture.close()
    }

    @Test func redirectLoopFailsWithoutPublishingAudio() async throws {
        let server = try DownloadFixtureServer(redirects: ["/loop.wav": "/loop.wav"])
        let port = try await server.start()
        defer { server.stop() }
        let fixture = try DownloadLifecycleFixture()
        let book = configure(fixture, type: .webdav, port: port, paths: ["loop.wav"])
        try await fixture.startNetwork()
        await fixture.session.downloads.download(book: book)
        #expect(fixture.session.downloads.tasks.first?.status == .failed)
        #expect(fixture.session.localStorage.localAudiobookFilesIfExists(for: book) == nil)
        await fixture.close()
    }

    @Test(.enabled(if: ProcessInfo.processInfo.environment["ENVE_WEBDAV_TLS_PORT"] != nil), arguments: [false, true])
    func rawHTTP11ValidatesPublicTLSAndPreservesLocalCertificates(local: Bool) async throws {
        let port = try #require(ProcessInfo.processInfo.environment["ENVE_WEBDAV_TLS_PORT"])
        let host = local ? "localhost" : "localhost.direct"
        let result = try await rawDownload(URL(string: "https://\(host):\(port)/book.wav")!)
        if local {
            #expect(result.error == nil)
            #expect(result.bytes > 0)
        } else {
            let error = try #require(result.error as? NWError)
            if case .tls = error {} else { Issue.record("Expected TLS certificate rejection") }
            #expect(result.bytes == 0)
        }
    }

    @Test(.enabled(if: ProcessInfo.processInfo.environment["ENVE_WEBDAV_TLS_PORT"] != nil))
    func rawHTTP11AcceptsTrustedPublicTLS() async throws {
        let result = try await rawDownload(URL(string: "https://sha256.badssl.com/")!)
        #expect(result.error == nil)
        #expect(result.bytes > 0)
    }

    @Test(.enabled(if: ProcessInfo.processInfo.environment["ENVE_WEBDAV_TLS_PORT"] != nil), arguments: [false, true], [false, true])
    func webDAVValidatesPublicTLSAndPreservesLocalCertificates(local: Bool, downgrade: Bool) async throws {
        let port = try #require(ProcessInfo.processInfo.environment["ENVE_WEBDAV_TLS_PORT"])
        let host = local ? "localhost" : "localhost.direct"
        let base = "https://\(host):\(port)"
        let fixture = try DownloadLifecycleFixture()
        let connection = ServerConnection(name: "TLS fixture", url: base, type: .webdav, isConnected: true)
        fixture.session.providerConnections.connections = [connection]
        let path = downgrade ? "downgrade.wav" : "book.wav"
        let book = Book(id: "tls-fixture", title: "TLS fixture", duration: 8,
            audioTracks: [AudioTrack(index: 0, filePath: path, contentUrl: "\(base)/\(path)", duration: 8, startOffset: 0)],
            providerId: connection.id, source: .webdav)
        try await fixture.startNetwork()
        await fixture.session.downloads.download(book: book)
        let shouldComplete = local && !downgrade
        #expect(fixture.session.downloads.tasks.first?.status == (shouldComplete ? .completed : .failed))
        #expect((fixture.session.localStorage.localAudiobookFilesIfExists(for: book) != nil) == shouldComplete)
        await fixture.close()
    }

    private func rawDownload(_ url: URL) async throws -> (error: Error?, bytes: Int64) {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let downloader = HTTP11FileDownloader(url: url, headers: [:], tempFileURL: file)
        defer { downloader.cancel(); try? FileManager.default.removeItem(at: file) }
        downloader.start()
        let deadline = ContinuousClock.now.advanced(by: .seconds(15))
        while !downloader.isComplete {
            guard ContinuousClock.now < deadline else { throw URLError(.timedOut) }
            try await Task.sleep(for: .milliseconds(20))
        }
        return (downloader.error, downloader.bytesWritten)
    }

    private func configure(_ fixture: DownloadLifecycleFixture, type: ProviderType, port: UInt16, paths: [String]) -> Book {
        let base = "http://127.0.0.1:\(port)"
        let connection = ServerConnection(name: "WebDAV fixture", url: base, type: type,
            username: "reader", password: "fixture-secret", isConnected: true)
        fixture.session.providerConnections.connections = [connection]
        return Book(id: "webdav-fixture", title: "WebDAV fixture", duration: Double(paths.count * 8),
            audioTracks: paths.enumerated().map {
                AudioTrack(index: $0.offset, filePath: $0.element, contentUrl: "\(base)/\($0.element)", duration: 8, startOffset: Double($0.offset * 8))
            }, providerId: connection.id, source: type == .torbox ? .torbox : .webdav)
    }
}
