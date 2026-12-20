import Foundation
import ReadiumZIPFoundation
import Testing

@testable import enve

nonisolated private final class ArchiveRangeProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        guard let url = request.url, let header = request.value(forHTTPHeaderField: "Range"),
              header.hasPrefix("bytes="), request.value(forHTTPHeaderField: "Accept-Encoding") == "identity",
              let bytes = try? Data(contentsOf: FileManager.default.temporaryDirectory.appendingPathComponent(url.lastPathComponent)) else {
            client?.urlProtocol(self, didFailWithError: URLError(.badURL))
            return
        }
        let range = header.dropFirst(6).split(separator: "-", omittingEmptySubsequences: false)
        let suffix = range[0].isEmpty
        let first = suffix ? max(0, bytes.count - Int(range[1])!) : Int(range[0])!
        let last = suffix ? bytes.count - 1 : Int(range[1])!
        guard last - first < 65_557, suffix || request.value(forHTTPHeaderField: "If-Range") == "\"a\"" else {
            client?.urlProtocol(self, didFailWithError: URLError(.badServerResponse))
            return
        }
        let start = url.host == "shift.invalid" ? first + 1 : first
        let response = HTTPURLResponse(url: url, statusCode: url.host == "ignore.invalid" ? 200 : 206, httpVersion: nil, headerFields: [
            "Content-Range": "bytes \(start)-\(last)/\(bytes.count)",
            "ETag": "\"a\""
        ])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: bytes.subdata(in: first..<(last + 1)))
        client?.urlProtocolDidFinishLoading(self)
    }
}

@MainActor
struct RemoteBookMetadataTests {
    @Test(arguments: ["epub", "cbz"])
    func extractsMetadataAndCoverWithoutDownloadingArchive(format: String) async throws {
        let manager = FileManager.default
        let root = manager.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let archive = manager.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer {
            try? manager.removeItem(at: root)
            try? manager.removeItem(at: archive)
        }
        let source = root.appendingPathComponent("source")
        func write(_ path: String, _ content: String) throws {
            let file = source.appendingPathComponent(path)
            try manager.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
            try Data(content.utf8).write(to: file)
        }
        if format == "epub" {
            try write("META-INF/container.xml", #"<container><rootfile full-path="OPS/content.opf"/></container>"#)
            try write("OPS/content.opf", """
                <package xmlns:dc="http://purl.org/dc/elements/1.1/">
                  <metadata><dc:creator>Ada</dc:creator><dc:description>Summary</dc:description></metadata>
                  <manifest><item media-type="image/png" properties="cover-image" href="../2.png"/></manifest>
                </package>
                """)
        } else {
            try write("ComicInfo.xml", "<ComicInfo><Writer>Ada</Writer><Summary>Summary</Summary></ComicInfo>")
            try write("10.png", "later")
            try write("__MACOSX/1.png", "hidden")
        }
        try write("2.png", "first")
        try write("unused", String(repeating: "x", count: 256_000))
        try await FileManager().zipItem(at: source, to: archive, shouldKeepParent: false)
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [ArchiveRangeProtocol.self]
        let session = URLSession(configuration: configuration)
        defer { session.invalidateAndCancel() }
        func read(_ host: String, revision: String) async throws -> FileMetadataLayer {
            let request = URLRequest(url: URL(string: "https://\(host).invalid/\(archive.lastPathComponent)")!)
            return try await RemoteBookMetadata.read(
                request: request, session: session, format: format, key: "fixture", directory: root,
                listingRevision: revision, needsCover: true
            )
        }
        let file = try await read("test", revision: "v1")
        #expect(file.author == "Ada")
        #expect(file.description == "Summary")
        let cover = try #require(file.coverPath)
        #expect(try Data(contentsOf: URL(fileURLWithPath: cover)) == Data("first".utf8))
        let cached = try await read("ignore", revision: "v1")
        #expect(cached == file)
        for host in ["ignore", "shift"] {
            await #expect(throws: URLError.self) { try await read(host, revision: "v2") }
        }
    }
}
