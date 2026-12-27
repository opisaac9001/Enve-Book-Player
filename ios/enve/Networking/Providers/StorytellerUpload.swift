#if os(iOS)
import Foundation
import ReadiumZIPFoundation

nonisolated enum StorytellerUploadFormat: String, CaseIterable, Sendable {
    case ebook, audiobook, readaloud

    var label: String {
        switch self {
        case .ebook: "Ebook"
        case .audiobook: "Audiobook"
        case .readaloud: "Narrated EPUB"
        }
    }
}

nonisolated struct StorytellerUploadAsset: Sendable {
    let file: URL
    let format: StorytellerUploadFormat
    let filename: String

    init(file: URL, format: StorytellerUploadFormat, filename: String? = nil) {
        self.file = file
        self.format = format
        self.filename = filename ?? file.lastPathComponent
    }

    var mime: String? {
        let ext = (filename as NSString).pathExtension.lowercased()
        if format != .audiobook { return ext == "epub" ? "application/epub+zip" : nil }
        switch ext {
        case "mp3": return "audio/mpeg"
        case "mp4", "m4a", "m4b": return "audio/mp4"
        case "ogg", "oga", "mogg": return "audio/ogg"
        case "aac", "opus", "wav", "aiff", "flac": return "audio/\(ext)"
        case "alac": return "audio/x-alac"
        case "weba": return "audio/webm"
        default: return nil
        }
    }
}

nonisolated enum StorytellerUploadError: LocalizedError {
    case invalidBook, invalidFiles, invalidEPUB, denied, unsupported, location, offset, changed, tooLarge, rejected(Int)

    var errorDescription: String? {
        switch self {
        case .invalidBook: "Select a valid Storyteller book."
        case .invalidFiles: "Choose one EPUB or supported audio tracks with distinct filenames. Add a narrated EPUB separately."
        case .invalidEPUB: "Choose a valid EPUB. A narrated EPUB must include synchronized text and embedded audio."
        case .denied: "Storyteller has not granted permission for this upload."
        case .unsupported: "This Storyteller server does not support the requested upload."
        case .location: "Storyteller returned an invalid upload location."
        case .offset: "Storyteller did not confirm the uploaded bytes. Check the book before retrying."
        case .changed: "The file changed or could not be read. Choose it again."
        case .tooLarge: "The selected file exceeds the server upload limit."
        case .rejected(let status): "Storyteller rejected the transfer (HTTP \(status)). Check the book before retrying."
        }
    }
}

nonisolated struct StorytellerUploadPlan: Sendable {
    struct Item: Sendable {
        let asset: StorytellerUploadAsset
        let mime: String
        let size: Int64
    }

    let bookID: String
    let path: String
    let items: [Item]
    let total: Int64
    private let batchID = UUID().uuidString.lowercased()
    private let replacing: Bool
    private let audioCount: Int

    init(assets: [StorytellerUploadAsset], replacing bookID: String?) throws {
        self.bookID = bookID ?? UUID().uuidString.lowercased()
        guard UUID(uuidString: self.bookID) != nil else { throw StorytellerUploadError.invalidBook }
        replacing = bookID != nil
        path = replacing ? "/api/v2/books/\(self.bookID)/replace-asset/upload" : "/api/v2/books/upload"
        let formats = Set(assets.map(\.format))
        audioCount = assets.filter { $0.format == .audiobook }.count
        guard !assets.isEmpty, assets.count - audioCount <= 1,
            formats.count == 1 || (!replacing && !formats.contains(.readaloud)) else {
            throw StorytellerUploadError.invalidFiles
        }
        var names = Set<String>()
        var bytes: Int64 = 0
        var files: [Item] = []
        for asset in assets {
            let name = asset.filename
            guard asset.file.isFileURL, let mime = asset.mime, !name.hasPrefix("."), name.utf8.count <= 255,
                !name.contains("/"), !name.contains("\\"), name.rangeOfCharacter(from: .controlCharacters) == nil,
                names.insert(name.lowercased()).inserted else { throw StorytellerUploadError.invalidFiles }
            let info = try asset.file.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey])
            guard info.isRegularFile == true, let size = info.fileSize, size > 0, Int64(size) <= Int64.max - bytes
            else { throw StorytellerUploadError.changed }
            files.append(Item(asset: asset, mime: mime, size: Int64(size)))
            bytes += Int64(size)
        }
        total = bytes
        items = files
    }

    func validateEPUBs() async throws {
        for item in items where item.asset.format != .audiobook {
            try Task.checkCancellation()
            do {
                let archive = try await Archive(url: item.asset.file, accessMode: .read)
                let entries = try await archive.entries()
                guard entries.count <= 100_000,
                      entries.contains(where: { $0.path == "META-INF/container.xml" && $0.type == .file }),
                      entries.contains(where: { $0.path.lowercased().hasSuffix(".opf") && $0.type == .file }) else {
                    throw StorytellerUploadError.invalidEPUB
                }
                if item.asset.format == .readaloud {
                    try await StorytellerReadaloudOfflinePrep.validate(epubURL: item.asset.file)
                }
            } catch {
                try Task.checkCancellation()
                throw StorytellerUploadError.invalidEPUB
            }
        }
    }

    func metadata(_ item: Item) throws -> String {
        var values = [
            "bookUuid": bookID, "filename": item.asset.filename, "filetype": item.mime,
            "totalFiles": String(items.count),
        ]
        if item.asset.format == .audiobook { values["totalAudioFiles"] = String(audioCount) }
        if replacing {
            values["batchId"] = batchID
            values["format"] = item.asset.format.rawValue
            let fields = [
                "cover", "title", "subtitle", "description", "language", "publicationDate",
                "authors", "narrators", "creators", "series", "tags", "identifiers",
            ]
            let overrides = Dictionary(uniqueKeysWithValues: fields.map { ($0, "skip") })
            values["metadataFieldOverrides"] = String(decoding: try JSONEncoder().encode(overrides), as: UTF8.self)
        }
        return values.map { key, value in "\(key) \(Data(value.utf8).base64EncodedString())" }.sorted().joined(separator: ",")
    }

    func resource(_ location: String?, endpoint: URL) throws -> String {
        guard let location, let parts = URLComponents(string: location), parts.query == nil, parts.fragment == nil,
            parts.user == nil, parts.password == nil,
            (parts.scheme == nil && parts.host == nil && parts.port == nil)
                || (parts.scheme?.lowercased() == endpoint.scheme?.lowercased()
                    && parts.host?.lowercased() == endpoint.host?.lowercased() && parts.port == endpoint.port),
            let id = parts.percentEncodedPath.components(separatedBy: "/").last,
            id.range(of: #"^[a-fA-F0-9]{32}(?:\.[A-Za-z0-9]{1,8})?$"#, options: .regularExpression) != nil,
            [id, "\(path)/\(id)", "\(endpoint.path(percentEncoded: true))/\(id)"].contains(parts.percentEncodedPath)
        else { throw StorytellerUploadError.location }
        return "\(path)/\(id)"
    }
}
#endif
