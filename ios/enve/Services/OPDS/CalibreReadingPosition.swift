import CryptoKit
import Foundation

nonisolated enum CalibreReadingPosition {
    struct Reference: Equatable, Sendable {
        let libraryId: String
        let bookId: Int
        let format: String
        let fetchURL: URL
        let submitURL: URL

        fileprivate var responseKey: String { "\(bookId):\(format)" }
    }

    struct Position: Equatable, Sendable {
        let device: String
        let recordedAt: Date
        let fraction: Double
        let epubCFI: String?
    }

    static func reference(forAcquisition url: URL, feedURL: URL) -> Reference? {
        guard OPDSURL.sameOrigin(url, as: feedURL),
            let components = URLComponents(url: url, resolvingAgainstBaseURL: true),
            components.query == nil, components.fragment == nil, components.user == nil, components.password == nil
        else { return nil }

        let segments = components.percentEncodedPath.split(separator: "/", omittingEmptySubsequences: false)
            .map(String.init)
        guard let getIndex = segments.lastIndex(of: "get"),
              segments.allSatisfy({ part in
                  guard let value = part.removingPercentEncoding else { return false }
                  return value != "." && value != ".." && !value.contains("/") && !value.contains("\\")
              }) else { return nil }
        let tail = segments[(getIndex + 1)...]
        guard (3...4).contains(tail.count) else { return nil }

        let format = tail[tail.startIndex].uppercased()
        let libraryId = tail[tail.startIndex + 2]
        guard !format.isEmpty,
            format.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber) }),
            format != "COVER", format != "THUMB",
            let bookId = Int(tail[tail.startIndex + 1]), bookId > 0,
            !libraryId.isEmpty
        else { return nil }

        // Everything before `/get` is the server's `--url-prefix`, which every other route shares.
        let prefix = segments[..<getIndex].joined(separator: "/")
        func endpoint(_ path: String) -> URL? {
            var endpoint = URLComponents()
            endpoint.scheme = components.scheme
            endpoint.host = components.host
            endpoint.port = components.port
            endpoint.percentEncodedPath = prefix + path
            return endpoint.url
        }
        guard let fetchURL = endpoint("/book-get-last-read-position/\(libraryId)/\(bookId)-\(format)"),
            let submitURL = endpoint("/book-set-last-read-position/\(libraryId)/\(bookId)/\(format)")
        else { return nil }

        return Reference(
            libraryId: libraryId,
            bookId: bookId,
            format: format,
            fetchURL: fetchURL,
            submitURL: submitURL
        )
    }

    @MainActor
    static func isSynchronizable(_ reference: Reference, ebookFormat: String?) -> Bool {
        reference.format == "EPUB" && ebookFormat?.lowercased() == "epub"
    }

    static func accountKey(feedURL: URL, username: String?) -> String? {
        guard let username, !username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        let origin = HTTPOrigin(url: feedURL)
        guard origin.isResolvable else { return nil }
        let material = "\(origin.scheme)://\(origin.host):\(origin.port)\(feedURL.path)\n\(username)"
        return SHA256.hash(data: Data(material.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    static func fetchRequest(for reference: Reference) -> URLRequest {
        var request = URLRequest(url: reference.fetchURL)
        request.httpMethod = "GET"
        request.cachePolicy = .reloadIgnoringLocalCacheData
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        return request
    }

    // Calibre counts the HTML document root between the spine step and the body.
    static func viewerCFI(from locator: String?) -> String? {
        guard let cfi = EpubLocationBridge.epubCFI(from: locator),
              let match = cfi.wholeMatch(of: #/epubcfi\(/6/([0-9]+)(?:\[[^\]]*\])?!(/4(?:/[0-9]+(?:\[[^\],!]*\])?)*(?::[0-9]+)?)\)/#),
              let step = Int(match.1), step >= 2, step.isMultiple(of: 2) else { return nil }
        return "epubcfi(/\(step)/2\(match.2))"
    }

    static func standardCFI(from viewerCFI: String?) -> String? {
        guard let viewerCFI,
              let match = viewerCFI.wholeMatch(of: #/epubcfi\(/([0-9]+)/2(/4(?:/[0-9]+(?:\[[^\],!]*\])?)*(?::[0-9]+)?)\)/#),
              let step = Int(match.1), step >= 2, step.isMultiple(of: 2) else { return nil }
        return "/6/\(step)!\(match.2)"
    }

    static func submitRequest(for reference: Reference, device: String, fraction: Double, locator: String?) throws -> URLRequest? {
        guard let cfi = viewerCFI(from: locator), !device.isEmpty, (0...1).contains(fraction) else { return nil }
        var request = URLRequest(url: reference.submitURL)
        request.httpMethod = "POST"
        request.cachePolicy = .reloadIgnoringLocalCacheData
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: ["device": device, "cfi": cfi, "pos_frac": fraction])
        return request
    }

    static func readFetch(status: Int, data: Data, reference: Reference) throws -> Position? {
        guard status == 200 else { throw failure(status: status) }
        guard let payload = try? JSONDecoder().decode([String: [Entry?]].self, from: data) else {
            throw OPDSProgressionError.malformedPayload
        }
        let entries = payload[reference.responseKey] ?? []
        return entries.compactMap { $0?.position }.max { $0.recordedAt < $1.recordedAt }
    }

    static func readSubmit(status: Int) throws {
        guard (200..<300).contains(status) else { throw failure(status: status) }
    }

    private static func failure(status: Int) -> OPDSProgressionError {
        status == 401 ? .unauthorized(authenticateURL: nil) : .unexpectedStatus(status)
    }

    private struct Entry: Decodable {
        let device: String?
        let cfi: String?
        let epoch: Double?
        let posFrac: Double?

        enum CodingKeys: String, CodingKey {
            case device, epoch, cfi
            case posFrac = "pos_frac"
        }

        var position: Position? {
            guard let epoch, epoch.isFinite, epoch > 0,
                let posFrac, (0...1).contains(posFrac)
            else { return nil }
            return Position(
                device: device ?? "",
                recordedAt: Date(timeIntervalSince1970: epoch),
                fraction: posFrac,
                epubCFI: CalibreReadingPosition.standardCFI(from: cfi)
            )
        }
    }
}
