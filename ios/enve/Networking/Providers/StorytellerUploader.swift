#if os(iOS)
import Foundation

nonisolated final class StorytellerWriteDelegate: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }
}

extension StorytellerProvider {
    @discardableResult
    func uploadAssets(
        _ assets: [StorytellerUploadAsset],
        replacing bookID: String? = nil,
        expectedAccount: String? = nil,
        progress: @escaping @Sendable (Double) -> Void = { _ in }
    ) async throws -> String {
        let plan = try StorytellerUploadPlan(assets: assets, replacing: bookID)
        let source = connection
        let delegate = StorytellerWriteDelegate()

        func send(
            _ path: String, _ method: String, headers: [String: String] = [:], body: Data? = nil
        ) async throws -> (Data, HTTPURLResponse) {
            try Task.checkCancellation()
            guard connection.id == source.id, connection.url == source.url else { throw CancellationError() }
            var request = try makeRequest(path: path, method: method, body: body,
                                          contentType: body == nil ? nil : "application/offset+octet-stream")
            request.timeoutInterval = 300
            if method == "POST" || method == "PATCH" { request.setValue("1.0.0", forHTTPHeaderField: "Tus-Resumable") }
            for (name, value) in headers { request.setValue(value, forHTTPHeaderField: name) }
            let (data, response) = try await requests.data(for: request, delegate: delegate)
            guard let http = response as? HTTPURLResponse, http.url == request.url else { throw StorytellerUploadError.location }
            switch http.statusCode {
            case 200..<300: return (data, http)
            case 401, 403: throw StorytellerUploadError.denied
            case 404, 405, 412, 501: throw StorytellerUploadError.unsupported
            case 413: throw StorytellerUploadError.tooLarge
            default: throw StorytellerUploadError.rejected(http.statusCode)
            }
        }

        let (account, _) = try await send("/api/v2/user", "GET")
        let current = try JSONDecoder().decode(StorytellerUser.self, from: account)
        guard !current.id.isEmpty, expectedAccount == nil || current.id == expectedAccount,
              bookID == nil ? current.permissions.bookCreate : current.permissions.bookUpdate else {
            throw StorytellerUploadError.denied
        }
        let (_, support) = try await send(plan.path, "OPTIONS")
        guard let endpoint = support.url,
            support.value(forHTTPHeaderField: "Tus-Version")?.split(separator: ",")
                .contains(where: { $0.trimmingCharacters(in: .whitespaces) == "1.0.0" }) == true else {
            throw StorytellerUploadError.unsupported
        }
        if let limit = support.value(forHTTPHeaderField: "Tus-Max-Size").flatMap(Int64.init),
           plan.items.contains(where: { $0.size > limit }) {
            throw StorytellerUploadError.tooLarge
        }
        try await plan.validateEPUBs()
        var completed: Int64 = 0
        progress(0)
        for item in plan.items {
            try Task.checkCancellation()
            let file = try FileHandle(forReadingFrom: item.asset.file)
            defer { try? file.close() }
            let (_, creation) = try await send(plan.path, "POST", headers: [
                "Upload-Length": String(item.size), "Upload-Metadata": try plan.metadata(item),
            ])
            guard creation.statusCode == 201 else { throw StorytellerUploadError.unsupported }
            let path = try plan.resource(creation.value(forHTTPHeaderField: "Location"), endpoint: endpoint)
            var offset: Int64 = 0
            while offset < item.size {
                try Task.checkCancellation()
                let count = Int(min(item.size - offset, 2 * 1024 * 1024))
                guard let chunk = try file.read(upToCount: count), !chunk.isEmpty else { throw StorytellerUploadError.changed }
                let next = offset + Int64(chunk.count)
                if next == item.size, let extra = try file.read(upToCount: 1), !extra.isEmpty { throw StorytellerUploadError.changed }
                let (_, acknowledgement) = try await send(path, "PATCH", headers: ["Upload-Offset": String(offset)], body: chunk)
                guard acknowledgement.statusCode == 204,
                    acknowledgement.value(forHTTPHeaderField: "Upload-Offset").flatMap(Int64.init) == next
                else { throw StorytellerUploadError.offset }
                offset = next
                completed += Int64(chunk.count)
                progress(Double(completed) / Double(plan.total))
            }
        }
        invalidateUploadedAssets()
        return plan.bookID
    }
}
#endif
