#if os(iOS)
import CryptoKit
import Darwin
import Foundation

enum ClubOriginError: LocalizedError, Equatable {
    case invalidAddress
    case unsupportedScheme
    case containsCredentials
    case containsPathOrQuery
    case insecureRemote

    var errorDescription: String? {
        switch self {
        case .invalidAddress: "Enter a server address such as clubs.example.com."
        case .unsupportedScheme: "Book club servers use http:// or https:// addresses."
        case .containsCredentials: "Remove the username or password from the address. You’ll sign in after connecting."
        case .containsPathOrQuery: "Enter only the server address, without a path, query, or invitation code."
        case .insecureRemote: "Use https:// for servers outside your home network so your password stays private."
        }
    }
}

struct ClubOrigin: Hashable, Codable, Identifiable {
    let url: URL

    var id: String { string }
    var string: String { url.absoluteString }

    var isEncrypted: Bool { url.scheme == "https" }

    var displayHost: String {
        let components = URLComponents(url: url, resolvingAgainstBaseURL: false)
        let host = components?.host ?? string
        return components?.port.map { "\(host):\($0)" } ?? host
    }

    /// Separator-free, so identifiers built from it can't collide with a lookalike origin.
    var storageKey: String {
        SHA256.hash(data: Data(string.utf8)).prefix(8).map { String(format: "%02x", $0) }.joined()
    }

    init(validating text: String) throws(ClubOriginError) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        try self.init(parsing: trimmed.contains("://") ? trimmed : "https://" + trimmed)
    }

    init(link text: String) throws(ClubOriginError) {
        try self.init(parsing: text)
    }

    init(from decoder: any Decoder) throws {
        let value = try decoder.singleValueContainer().decode(String.self)
        do {
            try self.init(parsing: value)
        } catch {
            throw DecodingError.dataCorrupted(.init(codingPath: decoder.codingPath, debugDescription: "Invalid club origin"))
        }
        guard string == value else {
            throw DecodingError.dataCorrupted(.init(codingPath: decoder.codingPath, debugDescription: "Non-canonical club origin"))
        }
    }

    func encode(to encoder: any Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(string)
    }

    private init(parsing text: String) throws(ClubOriginError) {
        guard !text.isEmpty, text.rangeOfCharacter(from: .whitespacesAndNewlines.union(.controlCharacters)) == nil,
              let components = URLComponents(string: text) else { throw .invalidAddress }
        guard let scheme = components.scheme?.lowercased(), ["http", "https"].contains(scheme) else { throw .unsupportedScheme }
        guard components.user == nil, components.password == nil else { throw .containsCredentials }
        guard components.percentEncodedQuery == nil, components.fragment == nil,
              ["", "/"].contains(components.percentEncodedPath) else { throw .containsPathOrQuery }
        var host = (components.encodedHost ?? "").lowercased()
        if host.hasSuffix(".") { host.removeLast() }
        guard !host.isEmpty, !host.hasPrefix("."), !host.contains(".."), !Self.isAmbiguousIPv4(host) else { throw .invalidAddress }
        if let port = components.port, !(1...65_535).contains(port) { throw .invalidAddress }
        let defaultPort = scheme == "https" ? 443 : 80
        let port = components.port.flatMap { $0 == defaultPort ? nil : $0 }
        guard scheme == "https" || Self.isLocal(host: host) else { throw .insecureRemote }
        guard let url = URL(string: "\(scheme)://\(host)" + (port.map { ":\($0)" } ?? "")) else { throw .invalidAddress }
        self.url = url
    }

    static var buildDefault: ClubOrigin? {
        ClubsAPI.configuredURL.flatMap { try? ClubOrigin(link: $0.absoluteString) }
    }

    static func isLocal(host: String) -> Bool {
        if host.hasPrefix("[") && host.hasSuffix("]") {
            var address = in6_addr()
            guard inet_pton(AF_INET6, String(host.dropFirst().dropLast()), &address) == 1 else { return false }
            let bytes = withUnsafeBytes(of: &address) { Array($0) }
            if bytes[0..<15].allSatisfy({ $0 == 0 }) && bytes[15] == 1 { return true }
            if bytes[0] & 0xFE == 0xFC { return true }
            if bytes[0] == 0xFE && bytes[1] & 0xC0 == 0x80 { return true }
            if bytes[0..<10].allSatisfy({ $0 == 0 }) && bytes[10] == 0xFF && bytes[11] == 0xFF {
                return isLocalIPv4(Array(bytes[12..<16]))
            }
            return false
        }
        var address = in_addr()
        if inet_pton(AF_INET, host, &address) == 1 {
            return isLocalIPv4(withUnsafeBytes(of: &address) { Array($0) })
        }
        if host.allSatisfy({ $0.isNumber || $0 == "." }) { return false }
        if host == "localhost" || !host.contains(".") { return true }
        return [".localhost", ".local", ".lan", ".home.arpa", ".internal", ".ts.net"].contains { host.hasSuffix($0) }
    }

    /// The resolver also reads forms like `0x08080808`, `010.0.0.1` and `10.1` as IPv4; they must not pass as local names.
    private static func isAmbiguousIPv4(_ host: String) -> Bool {
        var address = in_addr()
        guard inet_aton(host, &address) != 0 else { return false }
        return withUnsafeBytes(of: &address) { $0.map(String.init).joined(separator: ".") } != host
    }

    private static func isLocalIPv4(_ bytes: [UInt8]) -> Bool {
        switch (bytes[0], bytes[1]) {
        case (10, _), (127, _), (192, 168), (169, 254): true
        case (172, 16...31), (100, 64...127): true
        default: false
        }
    }
}
#endif
