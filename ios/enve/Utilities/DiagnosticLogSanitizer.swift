import CryptoKit
import Foundation
import Logging

enum DiagnosticLogSanitizer {
    private nonisolated static let replacementRules: [(pattern: String, replacement: String)] = [
        (#"(?i)https?://[^\s\]\)>\"']+"#, "<server-url>"),
        (#"(?i)\b(Bearer|Basic)\s+[A-Za-z0-9\-._~+/]+=*"#, "$1 <redacted>"),
        (#"(?i)\b((?:proxy[-_ ]?)?authorization|(?:set[-_]?)?cookie)\b[\"']?\s*[=:]\s*(?:\"(?:\\.|[^\"\\])*\"|'(?:\\.|[^'\\])*'|[^\r\n\]}]+)"#, "$1=<redacted>"),
        (#"(?i)(X-Plex-Token|X-Emby-Token|X-MediaBrowser-Token|access[_-]?token|refresh[_-]?token|auth[_-]?token|token|password|passwd|pwd|(?:client[_-]?)?secret|api[_-]?key|auth|user[_ -]?name|user|email|login|host(?:name)?|server(?:Address|URL)?)\b[\"']?\s*[=:]\s*(?:\"(?:\\.|[^\"\\])*\"|'(?:\\.|[^'\\])*'|[^\r\n,&\]\)}]+)"#, "$1=<redacted>"),
        (#"(?i)(?:file://)?/(?:Users|Volumes|private|var|tmp|Applications)(?:/[^\"'\r\n,;\]\)]*)?"#, "<local-path>"),
        (#"(?i)([\"'])[^\"'\r\n]+\.(?:m4b|m4a|mp3|flac|aac|ogg|wav|epub|pdf|zip|cbz|cbr)\1"#, "<media-file>"),
        (#"(?i)\b(?:file(?:name)?|track)\s*[=:]\s*[^,\]\)\r\n]+\.(?:m4b|m4a|mp3|flac|aac|ogg|wav|epub|pdf|zip|cbz|cbr)"#, "file=<media-file>"),
        (#"(?i)\b(title|author|narrator|bookName|podcastName)\s*[=:]\s*(?:\"[^\"]*\"|'[^']*'|[^,\]\)\r\n]+)"#, "$1=<private-library-data>"),
        (#"(?i)\b(?:bookId|stableId|uniqueId|providerId|sessionId)\s*[=:]\s*[A-Za-z0-9._:-]+"#, "identifier=<redacted>"),
        (#"(?i)\b[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\b"#, "<redacted-id>"),
        (#"[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}"#, "<redacted-email>"),
        (#"\b(?:\d{1,3}\.){3}\d{1,3}\b"#, "<redacted-ip>"),
    ]

    nonisolated static func sanitize(_ text: String, privateValues: [String] = []) -> String {
        var result = text

        for value in privateValues where !value.isEmpty {
            result = result.replacingOccurrences(
                of: value,
                with: "<private-library-data>",
                options: [.caseInsensitive, .literal]
            )
        }

        for rule in replacementRules {
            guard let regex = try? NSRegularExpression(pattern: rule.pattern, options: [.caseInsensitive]) else {
                continue
            }
            let range = NSRange(result.startIndex..<result.endIndex, in: result)
            result = regex.stringByReplacingMatches(
                in: result,
                options: [],
                range: range,
                withTemplate: rule.replacement
            )
        }

        return result
    }

    nonisolated static func identifier(for value: String) -> String {
        let digest = SHA256.hash(data: Data(value.utf8))
        return digest.prefix(6).map { String(format: "%02x", $0) }.joined()
    }

    nonisolated static func fileDescriptor(for url: URL) -> String {
        let fileExtension = url.pathExtension.lowercased()
        let type = fileExtension.isEmpty ? "none" : fileExtension
        let byteCount = (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?.int64Value
        let bytes = byteCount.map(String.init) ?? "unknown"
        return "file[type=.\(type), bytes=\(bytes), id=\(identifier(for: url.standardizedFileURL.path))]"
    }
}

struct PrivacyRedactingLogHandler: LogHandler {
    private static let sensitiveKeys: Set<String> = [
        "authorization", "proxyauthorization", "auth", "token", "accesstoken", "refreshtoken", "authtoken",
        "xplextoken", "xembytoken", "xmediabrowsertoken", "xgoogapikey", "apikey",
        "password", "passwd", "pwd", "secret", "clientsecret",
        "cookie", "setcookie", "username", "user", "login", "email", "host", "hostname", "serveraddress",
    ]
    private var base: any LogHandler
    var metadataProvider: Logger.MetadataProvider?
    var metadata: Logger.Metadata

    init(_ base: any LogHandler) {
        self.base = base
        metadata = base.metadata
        metadataProvider = base.metadataProvider
        self.base.metadata = [:]
        self.base.metadataProvider = nil
    }

    var logLevel: Logger.Level {
        get { base.logLevel }
        set { base.logLevel = newValue }
    }

    subscript(metadataKey key: String) -> Logger.Metadata.Value? {
        get { metadata[key] }
        set { metadata[key] = newValue }
    }

    func log(event: LogEvent) {
        var event = event
        event.message = Logger.Message(stringLiteral: DiagnosticLogSanitizer.sanitize(event.message.description))
        let combinedMetadata = (metadataProvider?.get() ?? [:])
            .merging(metadata, uniquingKeysWith: { _, value in value })
            .merging(event.metadata ?? [:], uniquingKeysWith: { _, value in value })
        event.metadata = Self.sanitize(combinedMetadata)
        if let error = event.error {
            event.error = SanitizedLogError(message: DiagnosticLogSanitizer.sanitize(error.localizedDescription))
        }
        base.log(event: event)
    }

    private static func sanitize(_ metadata: Logger.Metadata) -> Logger.Metadata {
        Dictionary(uniqueKeysWithValues: metadata.map { key, value in
            let normalized = key.lowercased().filter { $0.isLetter || $0.isNumber }
            return (key, sensitiveKeys.contains(normalized) ? .string("<redacted>") : sanitize(value))
        })
    }

    private static func sanitize(_ value: Logger.Metadata.Value) -> Logger.Metadata.Value {
        switch value {
        case .string(let string):
            return .string(DiagnosticLogSanitizer.sanitize(string))
        case .stringConvertible(let value):
            return .string(DiagnosticLogSanitizer.sanitize(value.description))
        case .dictionary(let dictionary):
            return .dictionary(sanitize(dictionary))
        case .array(let values):
            return .array(values.map(sanitize))
        }
    }
}

private struct SanitizedLogError: Error, LocalizedError, CustomStringConvertible {
    let message: String

    var errorDescription: String? { message }
    var description: String { message }
}
