#if os(iOS)
import CryptoKit
import Foundation
import zlib

nonisolated struct ReadingDictionaryPack: Identifiable, Sendable {
    let id: String
    let megabytes: Int
    let digest: String

    static let available = [
        Self(id: "English", megabytes: 22, digest: "2800f630d2975ea29a7b5763e7d79ed71dab9abcc6157534d75c7cd721e8b64b"),
        Self(id: "Finnish", megabytes: 22, digest: "fe228840cb10ecb6f4668ebad98f594c4f9229ef5d76a9babca2fcee6f49f5e9"),
        Self(id: "French", megabytes: 3, digest: "86a5f3c7e4734ec1cb0013fa32486cfb1c962b7b331b850d0b8a60d71f01f026"),
        Self(id: "German", megabytes: 7, digest: "830edffc02d9750cb48027c94f54e9a34bb2e4a1dbc76f47d0a64347f101d8ca"),
        Self(id: "Spanish", megabytes: 5, digest: "8bfc767dceb72a64d9fb573792263ec7e0c513f8cba21f5c3e6e389f1f0ee3b4")
    ]

    var name: String { "\(id)-English Wiktionary dictionary" }

    @concurrent func download() async throws -> URL {
        let source = URL(string: "https://raw.githubusercontent.com/Vuizur/Wiktionary-Dictionaries/be0cfb8d614470bc8b9d9006ddff8b921cd5c2e3/")!
            .appendingPathComponent(name + " stardict.tar.gz")
        let (file, response) = try await URLSession.shared.download(from: source)
        defer { try? FileManager.default.removeItem(at: file) }
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        return try unpack(file)
    }

    func unpack(_ file: URL) throws -> URL {
        let bytes = try Data(contentsOf: file, options: .mappedIfSafe)
        guard SHA256.hash(data: bytes).map({ String(format: "%02x", $0) }).joined() == digest else {
            throw URLError(.cannotDecodeContentData)
        }
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString).appendingPathComponent(id)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        do {
            guard let archive = gzopen(file.path, "rb") else { throw CocoaError(.fileReadCorruptFile) }
            defer { gzclose(archive) }
            var extensions: Set<String> = ["ifo", "idx", "dict.dz"]
            while !extensions.isEmpty {
                try Task.checkCancellation()
                var header = [UInt8](repeating: 0, count: 512)
                guard gzread(archive, &header, 512) == 512,
                      let length = Int(String(decoding: header[124..<136].prefix { $0 != 0 }, as: UTF8.self)
                        .trimmingCharacters(in: .whitespaces), radix: 8), (0...160_000_000).contains(length)
                else { throw CocoaError(.fileReadCorruptFile) }
                let path = String(decoding: header.prefix(100).prefix { $0 != 0 }, as: UTF8.self)
                // Only install headwords. The optional synonym index can contain millions of entries.
                let ext = extensions.first { path.hasSuffix("." + $0) }
                if let ext {
                    let target = folder.appendingPathComponent("words." + ext)
                    try Self.copy(archive, to: target, count: length)
                    if ext == "dict.dz" {
                        guard let dict = gzopen(target.path, "rb") else { throw CocoaError(.fileReadCorruptFile) }
                        defer { gzclose(dict) }
                        try Self.copy(dict, to: folder.appendingPathComponent("words.dict"), count: nil)
                        try FileManager.default.removeItem(at: target)
                    }
                    extensions.remove(ext)
                }
                let skip = (length + 511) / 512 * 512 - (ext == nil ? 0 : length)
                guard gzseek(archive, skip, SEEK_CUR) >= 0 else { throw CocoaError(.fileReadCorruptFile) }
            }
            return folder
        } catch {
            try? FileManager.default.removeItem(at: folder.deletingLastPathComponent())
            throw error
        }
    }

    private static func copy(_ source: gzFile, to target: URL, count: Int?) throws {
        try Data().write(to: target)
        let output = try FileHandle(forWritingTo: target)
        defer { try? output.close() }
        var buffer = [UInt8](repeating: 0, count: 65536)
        var total = 0
        while total < (count ?? 100_000_000) {
            try Task.checkCancellation()
            let wanted = min(buffer.count, (count ?? 100_000_000) - total)
            let size = Int(gzread(source, &buffer, UInt32(wanted)))
            if size == 0, count == nil, total > 0 { return }
            guard size > 0 else { throw CocoaError(.fileReadCorruptFile) }
            try output.write(contentsOf: buffer.prefix(size))
            total += size
        }
        guard total == count else { throw CocoaError(.fileReadTooLarge) }
    }
}
#endif
