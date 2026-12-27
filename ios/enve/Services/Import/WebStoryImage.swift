#if os(iOS)
import Darwin
import Foundation
import ImageIO
@preconcurrency import Network
import Security
import UniformTypeIdentifiers

nonisolated enum WebStoryImage {
    static let maxCount = 24
    static let maxBytes = 4 * 1024 * 1024
    static let totalBytes = 24 * 1024 * 1024
    private static let maxHeaderBytes = 16 * 1024

    static func allowed(_ url: URL) -> Bool {
        guard url.scheme?.lowercased() == "https", url.user == nil, url.password == nil,
            url.port == nil || url.port == 443, let host = url.host?.lowercased(),
            host.contains("."), !host.hasSuffix("."), host.utf8.count <= 253,
            host.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "." || $0 == "-") }),
            ![".local", ".internal", ".localhost", ".home", ".lan", ".arpa"].contains(where: host.hasSuffix),
            url.absoluteString.utf8.count <= 4096 else { return false }
        let parameters = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        let privateKeys = ["auth", "signature", "token", "session", "password", "credential", "secret", "api_key"]
        guard !parameters.contains(where: { parameter in
            let key = parameter.name.lowercased()
            return key == "sig" || privateKeys.contains(where: key.contains)
        }) else { return false }
        if let address = IPv4Address(host) { return isPublic(address.rawValue) }
        return true
    }

    static func isPublic(_ bytes: Data) -> Bool {
        let b = Array(bytes)
        if b.count == 16 {
            guard b[0] & 0xe0 == 0x20 else { return false }
            if b[0] == 0x20 && b[1] == 1 && (b[2] <= 1 || (b[2] == 0x0d && b[3] == 0xb8)) { return false }
            if b[0] == 0x20 && b[1] == 2 { return false }
            return !(b[0] == 0x3f && b[1] & 0xf0 == 0xf0)
        }
        guard b.count == 4 else { return false }
        switch (b[0], b[1], b[2]) {
        case (0, _, _), (10, _, _), (100, 64...127, _), (127, _, _), (169, 254, _),
            (172, 16...31, _), (192, 0, _), (192, 88, 99), (192, 168, _), (198, 18...19, _),
            (198, 51, 100), (203, 0, 113), (224..., _, _): return false
        default: return true
        }
    }

    private static func address(for host: String) -> NWEndpoint.Host? {
        var hints = addrinfo()
        hints.ai_socktype = SOCK_STREAM
        var result: UnsafeMutablePointer<addrinfo>?
        guard getaddrinfo(host, "443", &hints, &result) == 0, let first = result else { return nil }
        defer { freeaddrinfo(first) }
        var endpoint: NWEndpoint.Host?
        var next = result
        while let entry = next?.pointee {
            next = entry.ai_next
            var buffer = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(entry.ai_addr, entry.ai_addrlen, &buffer, socklen_t(buffer.count), nil, 0, NI_NUMERICHOST) == 0,
                let text = buffer.withUnsafeBufferPointer({ String(validatingCString: $0.baseAddress!) }) else { return nil }
            if let ip = IPv4Address(text) {
                guard isPublic(ip.rawValue) else { return nil }
                if endpoint == nil { endpoint = .ipv4(ip) }
            } else if let ip = IPv6Address(text) {
                guard isPublic(ip.rawValue) else { return nil }
                if endpoint == nil { endpoint = .ipv6(ip) }
            } else { return nil }
        }
        return endpoint
    }

    static func fetch(_ url: URL, limit: Int) async -> (jpeg: Data?, received: Int) {
        guard allowed(url), let host = url.host, let parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
            let ip = await Task.detached(priority: .utility, operation: { address(for: host) }).value,
            !Task.isCancelled else { return (nil, 0) }
        let tls = NWProtocolTLS.Options()
        sec_protocol_options_set_tls_server_name(tls.securityProtocolOptions, host)
        let connection = NWConnection(host: ip, port: .https, using: NWParameters(tls: tls, tcp: NWProtocolTCP.Options()))
        let path = (parts.percentEncodedPath.isEmpty ? "/" : parts.percentEncodedPath) + (parts.percentEncodedQuery.map { "?" + $0 } ?? "")
        let request = "GET \(path) HTTP/1.0\r\nHost: \(host)\r\nAccept: image/jpeg,image/png,image/webp,image/gif\r\nConnection: close\r\n\r\n"
        connection.start(queue: .global(qos: .utility))
        let timeout = Task {
            try await Task.sleep(for: .seconds(12))
            connection.cancel()
        }
        defer {
            timeout.cancel()
            connection.cancel()
        }
        return await withTaskCancellationHandler {
            connection.send(content: Data(request.utf8), completion: .contentProcessed { error in
                if error != nil { connection.cancel() }
            })
            var response = Data()
            let delimiter = Data("\r\n\r\n".utf8)
            var bodyStart: Int?
            while !Task.isCancelled {
                let remaining = limit - (response.count - (bodyStart ?? response.count))
                guard remaining > 0 else { break }
                let (chunk, end): (Data?, Bool) = await withCheckedContinuation { continuation in
                    connection.receive(minimumIncompleteLength: 1, maximumLength: min(65536, remaining)) { data, _, complete, error in
                        continuation.resume(returning: (data, complete || error != nil))
                    }
                }
                if let chunk { response.append(chunk) }
                if bodyStart == nil {
                    if let range = response.range(of: delimiter) {
                        bodyStart = range.upperBound
                    } else if response.count > maxHeaderBytes { break }
                }
                if end || chunk == nil { break }
            }
            guard let bodyStart, bodyStart <= maxHeaderBytes, !Task.isCancelled else { return (nil, min(response.count, limit)) }
            let bytes = response.count - bodyStart
            let header = String(decoding: response.prefix(bodyStart), as: UTF8.self).lowercased()
            let lines = header.components(separatedBy: "\r\n")
            guard lines.first?.split(separator: " ").dropFirst().first == "200",
                !lines.contains(where: { $0.hasPrefix("transfer-encoding:") || $0.hasPrefix("content-encoding:") }),
                lines.contains(where: { $0.hasPrefix("content-type:") && $0.contains("image/") }) else { return (nil, bytes) }
            if let length = lines.first(where: { $0.hasPrefix("content-length:") }),
                Int(length.dropFirst(15).trimmingCharacters(in: .whitespaces)) != bytes { return (nil, bytes) }
            return (jpeg(Data(response.dropFirst(bodyStart))), bytes)
        } onCancel: {
            connection.cancel()
        }
    }

    static func jpeg(_ data: Data) -> Data? {
        guard !data.isEmpty, data.count <= maxBytes,
            let source = CGImageSourceCreateWithData(data as CFData, nil),
            let type = CGImageSourceGetType(source) as String?,
            [UTType.jpeg, .png, .webP, .gif].contains(where: { $0.identifier == type }),
            CGImageSourceGetStatus(source) == .statusComplete,
            let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
            let width = properties[kCGImagePropertyPixelWidth] as? Int,
            let height = properties[kCGImagePropertyPixelHeight] as? Int,
            width >= 32, height >= 32, width <= 50_000_000 / height else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: 1600
        ]
        let output = NSMutableData()
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary),
            let writer = CGImageDestinationCreateWithData(output, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(writer, image, [kCGImageDestinationLossyCompressionQuality: 0.84] as CFDictionary)
        guard CGImageDestinationFinalize(writer), output.length <= maxBytes else { return nil }
        return output as Data
    }
}
#endif
