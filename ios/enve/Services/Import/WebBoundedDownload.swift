#if !os(tvOS)
import Foundation

nonisolated enum WebBoundedDownload {
    static func data(from url: URL, session: URLSession, maxBytes: Int, accept: String? = nil) async throws -> (Data, HTTPURLResponse) {
        guard WebStorySourceTrust.isWebLink(url) else { throw WebStoryImportError.invalidURL }
        var request = URLRequest(url: url)
        if let accept { request.setValue(accept, forHTTPHeaderField: "Accept") }
        let (bytes, response) = try await session.bytes(for: request)
        guard let http = response as? HTTPURLResponse, let finalURL = http.url, WebStorySourceTrust.isWebLink(finalURL) else {
            throw WebStoryImportError.loadFailed
        }
        switch http.statusCode {
        case 200...299: break
        case 401, 403, 429: throw WebStoryImportError.accessRequired
        case 404, 410: throw WebStoryImportError.missingChapter
        default: throw WebStoryImportError.loadFailed
        }
        guard http.expectedContentLength <= Int64(maxBytes) else { throw WebStoryImportError.pageTooLarge }
        var data = Data()
        data.reserveCapacity(Int(max(0, min(http.expectedContentLength, Int64(maxBytes)))))
        for try await byte in bytes {
            data.append(byte)
            if data.count > maxBytes { throw WebStoryImportError.pageTooLarge }
        }
        return (data, http)
    }
}
#endif
