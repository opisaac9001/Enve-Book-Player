import Foundation
import ReadiumZIPFoundation
import os

enum EPUBOPFCoverExtractor {

    struct CoverData {
        let bytes: Data
        let pathExtension: String
    }

    @concurrent nonisolated static func extractCover(epubURL: URL) async -> CoverData? {
        try? await extractCoverPayload(epubURL: epubURL)
    }

    private nonisolated static func extractCoverPayload(epubURL: URL) async throws -> CoverData? {
        let root = FileManager.default.temporaryDirectory
        let (archive, entries) = try await ImportLimits.validatedArchive(epubURL, destinationRoot: root)

        func read(_ path: String, limit: Int64) async throws -> Data {
            let url = try ImportLimits.validateArchiveEntryPath(path, destinationRoot: root)
            guard let entry = entries.first(where: { $0.destination == url })?.entry,
                  entry.type == .file, entry.uncompressedSize <= limit else {
                throw CocoaError(.fileReadCorruptFile)
            }
            let buffer = OSAllocatedUnfairLock(initialState: Data())
            let checksum = try await archive.extract(entry) { chunk in
                try Task.checkCancellation()
                try buffer.withLock { data in
                    guard data.count + chunk.count <= entry.uncompressedSize else {
                        throw CocoaError(.fileReadCorruptFile)
                    }
                    data.append(chunk)
                }
            }
            let data = buffer.withLock { $0 }
            guard checksum == entry.checksum, data.count == entry.uncompressedSize else {
                throw Archive.ArchiveError.invalidCRC32
            }
            return data
        }

        let xmlLimit: Int64 = 4 * 1024 * 1024
        let container = try await read("META-INF/container.xml", limit: xmlLimit)
        guard let opfPath = parseOPFPath(containerData: container) else { return nil }
        let opf = try await read(opfPath, limit: xmlLimit)
        guard let manifest = parseOPF(opfData: opf), let href = pickCoverHref(opf: manifest) else { return nil }
        let base = (opfPath as NSString).deletingLastPathComponent
        let path = base.isEmpty ? href : "\(base)/\(href)"
        let bytes = try await read(path, limit: 16 * 1024 * 1024)
        let ext = (path as NSString).pathExtension.lowercased()
        return CoverData(bytes: bytes, pathExtension: ext.isEmpty ? "jpg" : ext)
    }

    fileprivate struct OPFManifestItem {
        let id: String
        let href: String
        let mediaType: String
        let properties: String
    }

    fileprivate struct ParsedOPF {
        let manifestItems: [OPFManifestItem]

        let coverMetaContentId: String?
    }

    private nonisolated static func parseOPFPath(containerData: Data) -> String? {
        let parser = ContainerParser()
        let xml = XMLParser(data: containerData)
        xml.delegate = parser
        xml.parse()
        return parser.opfPath
    }

    private nonisolated static func parseOPF(opfData: Data) -> ParsedOPF? {
        let parser = OPFParser()
        let xml = XMLParser(data: opfData)
        xml.delegate = parser
        xml.parse()
        if parser.manifestItems.isEmpty { return nil }
        return ParsedOPF(
            manifestItems: parser.manifestItems,
            coverMetaContentId: parser.coverMetaContentId
        )
    }

    private nonisolated static func pickCoverHref(opf: ParsedOPF) -> String? {
        let items = opf.manifestItems
        let isImage = { (item: OPFManifestItem) in item.mediaType.lowercased().hasPrefix("image/") }

        if let match = items.first(where: { $0.properties.contains("cover-image") && isImage($0) }) {
            return match.href
        }

        if let coverId = opf.coverMetaContentId,
            let match = items.first(where: { $0.id == coverId && isImage($0) })
        {
            return match.href
        }

        if let match = items.first(where: {
            let lower = $0.id.lowercased()
            return (lower == "cover" || lower == "cover-image") && isImage($0)
        }) {
            return match.href
        }

        if let match = items.first(where: { isImage($0) && $0.href.lowercased().contains("cover") }) {
            return match.href
        }

        if let match = items.first(where: { $0.properties.contains("cover-image") }) {
            return match.href
        }

        return nil
    }
}

private final class ContainerParser: NSObject, XMLParserDelegate, @unchecked Sendable {
    nonisolated(unsafe) var opfPath: String?

    nonisolated override init() { super.init() }

    nonisolated func parser(
        _ parser: XMLParser,
        didStartElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?,
        attributes attributeDict: [String: String] = [:]
    ) {
        guard opfPath == nil, elementName.lowercased() == "rootfile" else { return }
        if let fullPath = attributeDict["full-path"] ?? attributeDict["FULL-PATH"] {
            opfPath = fullPath
        }
    }
}

private final class OPFParser: NSObject, XMLParserDelegate, @unchecked Sendable {
    nonisolated(unsafe) var manifestItems: [EPUBOPFCoverExtractor.OPFManifestItem] = []
    nonisolated(unsafe) var coverMetaContentId: String?

    private nonisolated(unsafe) var inManifest = false

    nonisolated override init() { super.init() }

    nonisolated func parser(
        _ parser: XMLParser,
        didStartElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?,
        attributes attributeDict: [String: String] = [:]
    ) {
        let local = localName(elementName)

        switch local {
        case "manifest":
            inManifest = true

        case "item" where inManifest:
            let id = attributeDict["id"] ?? ""
            let href = attributeDict["href"] ?? ""
            let mediaType = attributeDict["media-type"] ?? ""
            let properties = attributeDict["properties"] ?? ""
            guard !href.isEmpty else { return }
            manifestItems.append(
                EPUBOPFCoverExtractor.OPFManifestItem(
                    id: id,
                    href: href,
                    mediaType: mediaType,
                    properties: properties
                )
            )

        case "meta":

            if coverMetaContentId == nil,
                attributeDict["name"]?.lowercased() == "cover",
                let content = attributeDict["content"],
                !content.isEmpty
            {
                coverMetaContentId = content
            }

        default:
            break
        }
    }

    nonisolated func parser(
        _ parser: XMLParser,
        didEndElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?
    ) {
        if localName(elementName) == "manifest" {
            inManifest = false
        }
    }

    private nonisolated func localName(_ elementName: String) -> String {
        if let colonIdx = elementName.firstIndex(of: ":") {
            return String(elementName[elementName.index(after: colonIdx)...]).lowercased()
        }
        return elementName.lowercased()
    }
}
