import Foundation
import zlib

nonisolated struct RemoteBookArchive {
    private struct Entry {
        let offset: Int
        let packed: Int
        let size: Int
        let method: Int
        let crc: Int
    }

    private let request: URLRequest
    private let session: URLSession
    private var size = 0
    private var directory = 0
    private var tail = Data()
    private var validator: String?
    private var entries: [String: Entry] = [:]
    var names: [String] { Array(entries.keys) }

    init(request: URLRequest, session: URLSession) {
        self.request = request
        self.session = session
    }

    private func range(start: Int? = nil, count: Int) async throws -> (data: Data, size: Int, validator: String?) {
        try Task.checkCancellation()
        guard (1...4_194_304).contains(count) else { throw URLError(.badServerResponse) }
        var request = request
        if let start {
            guard start >= 0, start <= size - count else { throw URLError(.badServerResponse) }
            let offset = start - (size - tail.count)
            if offset >= 0 {
                return (tail.subdata(in: offset..<(offset + count)), size, validator)
            }
            request.setValue("bytes=\(start)-\(start + count - 1)", forHTTPHeaderField: "Range")
            request.setValue(validator, forHTTPHeaderField: "If-Range")
        } else {
            request.setValue("bytes=-\(count)", forHTTPHeaderField: "Range")
        }
        request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        request.cachePolicy = .reloadIgnoringLocalCacheData
        let (bytes, response) = try await session.bytes(for: request, delegate: NoArchiveRedirects())
        defer { bytes.task.cancel() }
        guard let http = response as? HTTPURLResponse, http.statusCode == 206,
              (http.value(forHTTPHeaderField: "Content-Encoding") ?? "identity").lowercased() == "identity",
              let range = http.value(forHTTPHeaderField: "Content-Range")?.lowercased(),
              let total = range.split(separator: "/").last.flatMap({ Int($0) }), total >= 22,
              start == nil || total == size else { throw URLError(.badServerResponse) }
        let first = start ?? max(0, total - count)
        let length = min(count, total)
        let tag = http.value(forHTTPHeaderField: "ETag")
        let revision = tag?.hasPrefix("W/") == false ? tag : http.value(forHTTPHeaderField: "Last-Modified")
        guard range == "bytes \(first)-\(first + length - 1)/\(total)",
              http.expectedContentLength == -1 || http.expectedContentLength == length,
              start == nil || revision == nil || revision == validator else { throw URLError(.badServerResponse) }
        var data = Data(capacity: length)
        for try await byte in bytes {
            guard data.count < length else { throw URLError(.badServerResponse) }
            data.append(byte)
        }
        guard data.count == length else { throw URLError(.badServerResponse) }
        return (data, total, revision)
    }

    mutating func open() async throws -> String? {
        (tail, size, validator) = try await range(count: 65_557)
        guard let end = stride(from: tail.count - 22, through: 0, by: -1).first(where: {
            tail.zip32($0) == 0x06054b50 && $0 + 22 + tail.zip16($0 + 20) == tail.count
        }) else { throw URLError(.cannotDecodeContentData) }
        let count = tail.zip16(end + 10)
        let length = tail.zip32(end + 12)
        directory = tail.zip32(end + 16)
        guard tail.zip32(end + 4) == 0, count == tail.zip16(end + 8), (1...32_768).contains(count),
              (46...2_097_152).contains(length), directory + length == size - tail.count + end else {
            throw URLError(.cannotDecodeContentData)
        }
        let data = try await range(start: directory, count: length).data
        var i = 0
        for _ in 0..<count {
            guard i + 46 <= data.count, data.zip32(i) == 0x02014b50 else { throw URLError(.cannotDecodeContentData) }
            let nameLength = data.zip16(i + 28)
            let next = i + 46 + nameLength + data.zip16(i + 30) + data.zip16(i + 32)
            guard (1...4096).contains(nameLength), next <= data.count else { throw URLError(.cannotDecodeContentData) }
            if data.zip16(i + 8) & 1 == 0, let name = String(data: data[(i + 46)..<(i + 46 + nameLength)], encoding: .utf8) {
                entries[name] = Entry(offset: data.zip32(i + 42), packed: data.zip32(i + 20), size: data.zip32(i + 24),
                                      method: data.zip16(i + 10), crc: data.zip32(i + 16))
            }
            i = next
        }
        guard i == data.count else { throw URLError(.cannotDecodeContentData) }
        return validator.map { "\(size):\($0)" }
    }

    func read(_ name: String, limit: Int = 1_048_576) async throws -> Data {
        guard let entry = entries[name], (1...limit).contains(entry.packed), (1...limit).contains(entry.size),
              entry.method == 0 || entry.method == 8 else { throw URLError(.cannotDecodeContentData) }
        let header = try await range(start: entry.offset, count: 30).data
        let start = entry.offset + 30 + header.zip16(26) + header.zip16(28)
        guard header.zip32(0) == 0x04034b50, header.zip16(6) & 1 == 0, header.zip16(8) == entry.method,
              start + entry.packed <= directory else { throw URLError(.cannotDecodeContentData) }
        let payload = try await range(start: start, count: entry.packed).data
        let data = entry.method == 0 ? payload : try payload.unzip(size: entry.size)
        let crc = data.withUnsafeBytes { crc32(0, $0.bindMemory(to: UInt8.self).baseAddress, UInt32(data.count)) }
        guard data.count == entry.size, crc == entry.crc else { throw URLError(.cannotDecodeContentData) }
        return data
    }
}

nonisolated private extension Data {
    func zip16(_ offset: Int) -> Int {
        Int(self[offset]) | (Int(self[offset + 1]) << 8)
    }

    func zip32(_ offset: Int) -> Int {
        zip16(offset) | (zip16(offset + 2) << 16)
    }

    func unzip(size: Int) throws -> Data {
        var stream = z_stream()
        guard inflateInit2_(&stream, -MAX_WBITS, ZLIB_VERSION, Int32(MemoryLayout<z_stream>.size)) == Z_OK else {
            throw URLError(.cannotDecodeContentData)
        }
        defer { inflateEnd(&stream) }
        var output = Data(count: size + 1)
        let status = withUnsafeBytes { source in
            output.withUnsafeMutableBytes { destination in
                stream.next_in = UnsafeMutablePointer(mutating: source.bindMemory(to: UInt8.self).baseAddress)
                stream.avail_in = UInt32(source.count)
                stream.next_out = destination.bindMemory(to: UInt8.self).baseAddress
                stream.avail_out = UInt32(destination.count)
                return inflate(&stream, Z_FINISH)
            }
        }
        guard status == Z_STREAM_END, stream.total_out == size else { throw URLError(.cannotDecodeContentData) }
        output.removeLast()
        return output
    }
}

nonisolated private final class NoArchiveRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }
}
