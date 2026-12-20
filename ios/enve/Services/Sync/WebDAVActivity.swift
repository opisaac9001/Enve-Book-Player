import Foundation

nonisolated struct WebDAVActivity: Codable, Equatable, Sendable {
    struct Position: Codable, Equatable, Sendable {
        let updated: Int64
        let fraction: Double
        let seconds: Double
        let finished: Bool
        let locator: String?
    }

    struct Mark: Codable, Equatable, Sendable {
        let id: String
        let kind: String
        let updated: Int64
        let created: Int64
        let position: Double
        let text: String
        let note: String?
        let locator: String?
        let chapter: String?
        let color: String?
        let style: String?
        var deleted = false
    }

    var version = 1
    let media: String
    var position: Position?
    var marks: [Mark]

    var valid: Bool {
        guard version == 1, ["ebook", "audio"].contains(media), marks.count <= 10_000,
              Set(marks.map(\.id)).count == marks.count else { return false }
        if let position, !(0...1).contains(position.fraction) || position.seconds < 0 || !(1...253_402_300_799_999).contains(position.updated) { return false }
        return marks.allSatisfy {
            !$0.id.isEmpty && $0.id.count <= 128 && ["bookmark", "highlight", "note"].contains($0.kind)
                && (1...253_402_300_799_999).contains($0.updated) && (1...253_402_300_799_999).contains($0.created)
                && $0.position >= 0
                && (media == "audio" ? $0.kind == "bookmark" : $0.position <= 1)
        }
    }

    func merged(with local: Self) -> Self {
        var result = self
        if let incoming = local.position, incoming.updated > (position?.updated ?? 0) {
            result.position = incoming
        }
        var byID = Dictionary(uniqueKeysWithValues: marks.map { ($0.id, $0) })
        for entry in local.marks {
            if let existing = byID[entry.id], existing.updated > entry.updated ||
                (existing.updated == entry.updated && !entry.deleted) { continue }
            byID[entry.id] = entry
        }
        result.marks = byID.values.sorted { $0.id < $1.id }
        return result
    }

    static func sidecar(for file: URL, base: URL) -> URL? {
        guard let origin = URLComponents(url: base, resolvingAgainstBaseURL: false),
              let item = URLComponents(url: file, resolvingAgainstBaseURL: false),
              ["http", "https"].contains(origin.scheme?.lowercased()),
              origin.scheme?.lowercased() == item.scheme?.lowercased(),
              origin.host?.lowercased() == item.host?.lowercased(), origin.port == item.port,
              item.query == nil, item.fragment == nil, item.user == nil, item.password == nil,
              !item.path.contains("\\"), !item.path.components(separatedBy: "/").contains(".."),
              !item.percentEncodedPath.lowercased().contains("%2f"),
              item.path.hasPrefix(origin.path.hasSuffix("/") ? origin.path : origin.path + "/"),
              !file.lastPathComponent.isEmpty else { return nil }
        return file.deletingLastPathComponent().appendingPathComponent(".\(file.lastPathComponent).enve.json")
    }
}

nonisolated enum WebDAVActivityTransport {
    static func exchange(_ local: WebDAVActivity, url: URL, delegate: SameOriginWebDAVDelegate) async throws -> WebDAVActivity {
        let maximumBytes = 4 * 1024 * 1024
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false
        config.timeoutIntervalForResource = 12
        let session = URLSession(configuration: config, delegate: delegate, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        for _ in 0..<3 {
            try Task.checkCancellation()
            let (bytes, response) = try await session.bytes(for: request)
            guard let http = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
            var put = request
            let merged: WebDAVActivity
            switch http.statusCode {
            case 404:
                guard local.position != nil || !local.marks.isEmpty else { return local }
                put.setValue("*", forHTTPHeaderField: "If-None-Match")
                merged = local
            case 200:
                guard response.expectedContentLength <= maximumBytes else { throw URLError(.dataLengthExceedsMaximum) }
                var data = Data()
                for try await byte in bytes {
                    guard data.count < maximumBytes else { throw URLError(.dataLengthExceedsMaximum) }
                    data.append(byte)
                }
                let remote = try JSONDecoder().decode(WebDAVActivity.self, from: data)
                guard remote.valid, remote.media == local.media else { throw URLError(.cannotParseResponse) }
                merged = remote.merged(with: local)
                if remote == merged { return remote }
                guard let etag = http.value(forHTTPHeaderField: "ETag"), etag.hasPrefix("\""), etag.hasSuffix("\"")
                else { throw URLError(.cannotWriteToFile) }
                put.setValue(etag, forHTTPHeaderField: "If-Match")
            default: throw URLError(.badServerResponse)
            }
            guard merged.valid else { throw URLError(.cannotParseResponse) }
            let body = try JSONEncoder().encode(merged)
            guard body.count <= maximumBytes else { throw URLError(.dataLengthExceedsMaximum) }
            try Task.checkCancellation()
            put.httpMethod = "PUT"
            put.setValue("application/json", forHTTPHeaderField: "Content-Type")
            let (_, result) = try await session.upload(for: put, from: body)
            guard let status = (result as? HTTPURLResponse)?.statusCode else { throw URLError(.badServerResponse) }
            if status == 412 { continue }
            guard (200...299).contains(status) else { throw URLError(.cannotWriteToFile) }
            return merged
        }
        throw URLError(.resourceUnavailable)
    }
}
