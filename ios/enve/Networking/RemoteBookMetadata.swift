import CryptoKit
import Foundation

@MainActor
protocol RemoteBookMetadataProvider {
    func metadataRequest(for book: Book) async throws -> (request: URLRequest, format: String)
}

nonisolated struct RemoteBookMetadata: Codable, Sendable {
    let revision: String?
    let listingRevision: String?
    let file: FileMetadataLayer

    @concurrent
    static func packageDetails(_ data: Data) async throws -> FileMetadataLayer {
        guard data.count <= 2_097_152 else { throw URLError(.dataLengthExceedsMaximum) }
        return try BookXML(data).file
    }

    @concurrent
    static func read(request: URLRequest, session: URLSession, format: String, key: String, directory: URL,
                     listingRevision: String? = nil, needsCover: Bool) async throws -> FileMetadataLayer {
        guard ["epub", "kepub", "cbz"].contains(format) else { throw URLError(.unsupportedURL) }
        let id = SHA256.hash(data: Data(key.utf8)).map { String(format: "%02x", $0) }.joined()
        let cache = directory.appendingPathComponent("\(id).json")
        let cover = directory.appendingPathComponent("\(id).cover")
        let saved = (try? JSONDecoder().decode(Self.self, from: Data(contentsOf: cache))).flatMap { cached -> Self? in
            guard !needsCover || cached.file.coverPath == nil || FileManager.default.fileExists(atPath: cover.path) else { return nil }
            return cached
        }
        if let listingRevision, saved?.listingRevision == listingRevision, let file = saved?.file { return file }
        var archive = RemoteBookArchive(request: request, session: session)
        let revision = try await archive.open()
        if let revision, saved?.revision == revision, let file = saved?.file { return file }
        let (metadata, image) = try await archive.metadata(comic: format == "cbz")
        var file = metadata
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        if needsCover, let image, let data = try? await archive.read(image, limit: 4_194_304) {
            try Task.checkCancellation()
            if (try? data.write(to: cover, options: .atomic)) != nil { file.coverPath = cover.path }
        }
        try Task.checkCancellation()
        if revision != nil || listingRevision != nil {
            let entry = Self(revision: revision, listingRevision: listingRevision, file: file)
            try? JSONEncoder().encode(entry).write(to: cache, options: .atomic)
        }
        return file
    }
}

nonisolated private extension RemoteBookArchive {
    func metadata(comic: Bool) async throws -> (FileMetadataLayer, String?) {
        if comic {
            let names = names
            let first = names.filter { path in
                ["jpg", "jpeg", "png", "gif", "webp"].contains((path as NSString).pathExtension.lowercased())
                    && !path.split(separator: "/").contains { $0.hasPrefix(".") || $0 == "__MACOSX" }
            }.min { $0.localizedStandardCompare($1) == .orderedAscending }
            if let path = names.first(where: { ($0 as NSString).lastPathComponent.lowercased() == "comicinfo.xml" }) {
                return (try await BookXML(read(path)).file, first)
            }
            return (FileMetadataLayer(), first)
        }
        let container = try await BookXML(read("META-INF/container.xml"))
        guard let path = container.rootFile?.removingPercentEncoding else { throw URLError(.cannotDecodeContentData) }
        let package = try await BookXML(read(path))
        guard let href = package.coverHref, let relative = href.removingPercentEncoding else { return (package.file, nil) }
        let base = (path as NSString).deletingLastPathComponent
        let joined = base.isEmpty ? relative : "\(base)/\(relative)"
        var components: [Substring] = []
        for part in joined.split(separator: "/") where part != "." {
            if part == ".." {
                guard !components.isEmpty else { return (package.file, nil) }
                components.removeLast()
            } else {
                components.append(part)
            }
        }
        return (package.file, components.joined(separator: "/"))
    }
}

nonisolated private final class BookXML: NSObject, XMLParserDelegate {
    private var fields: [String: String] = [:]
    private var images: [String: String] = [:]
    private var coverID: String?
    private var coverImage: String?
    private var active: String?
    private var text = ""
    private var authors: [String] = []
    private(set) var rootFile: String?
    var coverHref: String? { coverImage ?? coverID.flatMap { images[$0] } ?? images["cover"] }

    var file: FileMetadataLayer {
        var result = FileMetadataLayer()
        result.title = fields["title"]
        result.author = authors.isEmpty ? nil : authors.joined(separator: ", ")
        result.description = fields["description"] ?? fields["summary"]
        result.series = fields["series"]
        result.seriesNumber = fields["number"].flatMap(Int.init)
        result.publisher = fields["publisher"]
        result.language = fields["language"] ?? fields["languageiso"]
        result.year = (fields["date"] ?? fields["year"]).flatMap { Int($0.prefix(4)) }
        return result
    }

    init(_ data: Data) throws {
        super.init()
        guard let string = String(data: data, encoding: .utf8), !string.contains("<!DOCTYPE"), !string.contains("\0") else {
            throw URLError(.cannotDecodeContentData)
        }
        let parser = XMLParser(data: data)
        parser.shouldProcessNamespaces = true
        parser.shouldResolveExternalEntities = false
        parser.delegate = self
        guard parser.parse() else { throw URLError(.cannotDecodeContentData) }
    }

    func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?,
                qualifiedName qName: String?, attributes attrs: [String: String]) {
        let name = elementName.lowercased()
        switch name {
        case "rootfile":
            if rootFile == nil { rootFile = attrs["full-path"] }
        case "meta":
            switch attrs["name"] {
            case "cover": coverID = attrs["content"]
            case "calibre:series": fields["series"] = attrs["content"]
            case "calibre:series_index": fields["number"] = attrs["content"]
            default: break
            }
        case "item":
            guard attrs["media-type"]?.hasPrefix("image/") == true, let href = attrs["href"] else { return }
            if let id = attrs["id"] { images[id] = href }
            if attrs["properties"]?.split(separator: " ").contains("cover-image") == true { coverImage = href }
        case "title", "creator", "writer", "description", "summary", "publisher", "date", "language",
             "series", "number", "languageiso", "year":
            if active == nil { active = name }
        default: break
        }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        if active != nil, text.utf8.count < 65_536 { text += string }
    }

    func parser(_ parser: XMLParser, foundCDATA CDATABlock: Data) {
        self.parser(parser, foundCharacters: String(decoding: CDATABlock, as: UTF8.self))
    }

    func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
        guard let name = active, name == elementName.lowercased() else { return }
        let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
        active = nil
        text = ""
        guard !value.isEmpty else { return }
        if name == "creator" || name == "writer" {
            authors.append(value)
        } else if fields[name] == nil {
            fields[name] = value
        }
    }
}
