#if !os(tvOS)
import Foundation
import ReadiumZIPFoundation
import UIKit

nonisolated struct WebStoryEPUBMetadata: Sendable {
    let title: String
    let author: String?
    let sourceURL: URL?
    let description: String
    var language = "en"
}

@MainActor
final class WebStoryEPUBBuilder {
    static let maxCarriedEntryBytes: UInt64 = 64 * 1024 * 1024
    static let maxCoverBytes = 8 * 1024 * 1024
    private static let regeneratedEntries: Set<String> = [
        "mimetype", "META-INF/container.xml", "OEBPS/style.css", "OEBPS/content.opf", "OEBPS/nav.xhtml", "OEBPS/toc.ncx",
    ]
    private static let coverPath = "cover.jpg"

    let identifier: String
    private let archive: Archive
    private let metadata: WebStoryEPUBMetadata
    private let url: URL
    private(set) var chapters: [WebStoryEPUBChapter] = []
    private var language: String
    private var hasCover = false
    private var writtenPaths: Set<String> = []
    private var reservedPaths: Set<String> = []
    private var isLanguageFixed = false

    convenience init(directory: URL, preview: WebStoryPreview, identifier: String = "urn:uuid:\(UUID().uuidString)") async throws {
        try await self.init(
            directory: directory,
            metadata: WebStoryEPUBMetadata(title: preview.title, author: preview.author, sourceURL: preview.sourceURL, description: preview.excerpt),
            identifier: identifier
        )
    }

    init(directory: URL, metadata: WebStoryEPUBMetadata, identifier: String = "urn:uuid:\(UUID().uuidString)") async throws {
        self.metadata = metadata
        self.identifier = identifier
        language = metadata.language
        let name = WebStoryXML.stripInvalidCharacters(metadata.title)
            .components(separatedBy: CharacterSet(charactersIn: "/\\:?%*|\"<>").union(.newlines).union(.controlCharacters))
            .joined(separator: " ").trimmingCharacters(in: .whitespacesAndNewlines.union(CharacterSet(charactersIn: ".")))
        url = directory.appendingPathComponent("\(name.isEmpty ? "Web story" : String(name.prefix(80))).epub")
        archive = try await Archive(url: url, accessMode: .create)
        try await add("mimetype", data: Data("application/epub+zip".utf8), compression: .none)
        try await add("META-INF/container.xml", text: """
        <?xml version="1.0" encoding="utf-8"?>
        <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>
        """)
        try await add("OEBPS/style.css", text: """
        body { line-height: 1.5; }
        pre { white-space: pre-wrap; }
        table { border-collapse: collapse; max-width: 100%; }
        td, th { border: 1px solid currentColor; padding: .25em; }
        .source { font-size: .85em; }
        """)
    }

    func carry(from previous: URL, manifest: WebStoryEPUBManifest) async throws {
        precondition(chapters.isEmpty && manifest.identifier == identifier)
        let source = try await Archive(url: previous, accessMode: .read)
        let entries = try await source.entries()
        guard entries.count <= ImportLimits.maxArchiveEntryCount else { throw WebStoryRevisionError.invalidRevision("entry count") }
        let expected = Dictionary(uniqueKeysWithValues: manifest.chapters.map { ($0.href, $0) })
        var verified: Set<String> = []
        let scratch = FileManager.default.temporaryDirectory.appendingPathComponent("WebStoryCarry-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: scratch, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: scratch) }
        for entry in entries where entry.type == .file && !Self.regeneratedEntries.contains(entry.path) {
            try Task.checkCancellation()
            guard entry.uncompressedSize <= Self.maxCarriedEntryBytes else { throw WebStoryRevisionError.invalidRevision("entry size") }
            let destination = try ImportLimits.validateArchiveEntryPath(entry.path, destinationRoot: scratch)
            try FileManager.default.createDirectory(at: destination.deletingLastPathComponent(), withIntermediateDirectories: true)
            _ = try await source.extract(entry, to: destination)
            let data = try Data(contentsOf: destination)
            try FileManager.default.removeItem(at: destination)
            if let chapter = expected[entry.path] {
                guard WebStoryRevisionIDMap.sha256(of: data) == chapter.sha256 else { throw WebStoryRevisionError.invalidRevision(chapter.href) }
                verified.insert(entry.path)
            }
            try await add(entry.path, data: data)
            if entry.path == "OEBPS/\(Self.coverPath)" { hasCover = true }
        }
        guard verified.count == manifest.chapters.count else { throw WebStoryRevisionError.invalidRevision("missing chapter") }
        chapters = manifest.chapters
        language = manifest.language
        isLanguageFixed = true
    }

    /// Copies everything except chapter documents and returns the verified old chapter data keyed by source ID.
    /// Old chapter paths stay reserved so new chapters never take an href a reader mark points at.
    func carryResources(from previous: URL, manifest: WebStoryEPUBManifest) async throws -> [String: Data] {
        precondition(chapters.isEmpty && manifest.identifier == identifier)
        let source = try await Archive(url: previous, accessMode: .read)
        let entries = try await source.entries()
        guard entries.count <= ImportLimits.maxArchiveEntryCount else { throw WebStoryRevisionError.invalidRevision("entry count") }
        let expected = Dictionary(uniqueKeysWithValues: manifest.chapters.map { ($0.href, $0) })
        var oldChapters: [String: Data] = [:]
        let scratch = FileManager.default.temporaryDirectory.appendingPathComponent("WebStoryCarry-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: scratch, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: scratch) }
        for entry in entries where entry.type == .file && !Self.regeneratedEntries.contains(entry.path) {
            try Task.checkCancellation()
            guard entry.uncompressedSize <= Self.maxCarriedEntryBytes else { throw WebStoryRevisionError.invalidRevision("entry size") }
            let destination = try ImportLimits.validateArchiveEntryPath(entry.path, destinationRoot: scratch)
            try FileManager.default.createDirectory(at: destination.deletingLastPathComponent(), withIntermediateDirectories: true)
            _ = try await source.extract(entry, to: destination)
            let data = try Data(contentsOf: destination)
            try FileManager.default.removeItem(at: destination)
            if let chapter = expected[entry.path] {
                guard WebStoryRevisionIDMap.sha256(of: data) == chapter.sha256 else { throw WebStoryRevisionError.invalidRevision(chapter.href) }
                oldChapters[chapter.sourceID] = data
                continue
            }
            try await add(entry.path, data: data)
            if entry.path == "OEBPS/\(Self.coverPath)" { hasCover = true }
        }
        guard oldChapters.count == manifest.chapters.count else { throw WebStoryRevisionError.invalidRevision("missing chapter") }
        reservedPaths = Set(manifest.chapters.map(\.href))
        language = manifest.language
        isLanguageFixed = true
        return oldChapters
    }

    /// Keeps hrefs that later `write` calls will fill from being taken by appended chapters.
    func reserve(_ hrefs: some Sequence<String>) {
        precondition(chapters.isEmpty)
        reservedPaths.formUnion(hrefs)
    }

    /// Writes chapter data at the chapter's existing href, preserving its identity for reader marks.
    func write(_ chapter: WebStoryEPUBChapter, data: Data) async throws {
        try await add(chapter.href, data: data)
        reservedPaths.remove(chapter.href)
        chapters.append(WebStoryEPUBChapter(
            sourceID: chapter.sourceID, title: chapter.title, url: chapter.url, path: chapter.path, sha256: WebStoryRevisionIDMap.sha256(of: data)
        ))
    }

    @discardableResult
    func append(localTitle title: String, bodyXHTML: String) async throws -> WebStoryEPUBChapter {
        guard !bodyXHTML.isEmpty else { throw WebStoryImportError.unreadablePage }
        return try await append(
            title: title, bodyXHTML: bodyXHTML, language: language,
            sourceID: WebStoryEPUBChapter.localSourcePrefix + UUID().uuidString, url: nil
        )
    }

    func chapterData(for page: WebStoryPage) -> Data {
        chapterData(title: page.title, bodyXHTML: Self.body(for: page), language: page.language)
    }

    func setCover(imageData: Data) async throws {
        guard !hasCover, imageData.count <= Self.maxCoverBytes, let image = UIImage(data: imageData),
            image.size.width >= 32, image.size.height >= 32
        else { return }
        let scale = min(1, 1200 / max(image.size.width, image.size.height))
        let size = CGSize(width: (image.size.width * scale).rounded(), height: (image.size.height * scale).rounded())
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let jpeg = UIGraphicsImageRenderer(size: size, format: format).jpegData(withCompressionQuality: 0.86) { _ in
            image.draw(in: CGRect(origin: .zero, size: size))
        }
        try await add("OEBPS/\(Self.coverPath)", data: jpeg)
        hasCover = true
    }

    @discardableResult
    func append(page: WebStoryPage) async throws -> WebStoryEPUBChapter {
        if !isLanguageFixed, chapters.isEmpty, !page.language.isEmpty { language = page.language }
        return try await append(title: page.title, bodyXHTML: Self.body(for: page), language: page.language, sourceID: page.chapter.id, url: page.url)
    }

    private static func body(for page: WebStoryPage) -> String {
        page.html + "<p class=\"source\"><a href=\"\(WebStoryXML.escape(page.url.absoluteString))\">Read on \(WebStoryXML.escape(page.siteName))</a></p>"
    }

    func chapterData(title: String, bodyXHTML: String, language: String) -> Data {
        Data("""
        <?xml version="1.0" encoding="utf-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml" xml:lang="\(escape(language.isEmpty ? self.language : language))"><head><title>\(escape(title))</title><link rel="stylesheet" href="../style.css"/></head><body><h1>\(escape(title))</h1>\(bodyXHTML)</body></html>
        """.utf8)
    }

    @discardableResult
    func append(title: String, bodyXHTML: String, language: String, sourceID: String, url: URL?) async throws -> WebStoryEPUBChapter {
        var number = chapters.count + 1
        while writtenPaths.contains("OEBPS/Text/chapter-\(number).xhtml") || reservedPaths.contains("OEBPS/Text/chapter-\(number).xhtml") {
            number += 1
        }
        let path = "Text/chapter-\(number).xhtml"
        let data = chapterData(title: title, bodyXHTML: bodyXHTML, language: language)
        try await add("OEBPS/\(path)", data: data)
        let chapter = WebStoryEPUBChapter(sourceID: sourceID, title: title, url: url, path: path, sha256: WebStoryRevisionIDMap.sha256(of: data))
        chapters.append(chapter)
        return chapter
    }

    var manifest: WebStoryEPUBManifest {
        WebStoryEPUBManifest(identifier: identifier, language: language, chapters: chapters, hasCover: hasCover)
    }

    func finish() async throws -> URL {
        guard !chapters.isEmpty, reservedPaths.isEmpty else { throw WebStoryImportError.unreadablePage }
        let modified = ISO8601DateFormatter().string(from: Date())
        let manifestItems = chapters.enumerated().map { index, chapter in
            "<item id=\"chapter-\(index)\" href=\"\(escape(chapter.path))\" media-type=\"application/xhtml+xml\"/>"
        }.joined()
        let cover = hasCover ? "<item id=\"cover-image\" href=\"\(Self.coverPath)\" media-type=\"image/jpeg\" properties=\"cover-image\"/>" : ""
        let coverMeta = hasCover ? "<meta name=\"cover\" content=\"cover-image\"/>" : ""
        let source = metadata.sourceURL.map { "<dc:source>\(escape($0.absoluteString))</dc:source>" } ?? ""
        let spine = chapters.indices.map { "<itemref idref=\"chapter-\($0)\"/>" }.joined()
        try await add("OEBPS/content.opf", text: """
        <?xml version="1.0" encoding="utf-8"?>
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">\(escape(identifier))</dc:identifier><dc:title>\(escape(metadata.title))</dc:title>\(metadata.author.map { "<dc:creator>\(escape($0))</dc:creator>" } ?? "")<dc:language>\(escape(language))</dc:language>\(source)<dc:description>\(escape(metadata.description))</dc:description><meta property="dcterms:modified">\(modified)</meta>\(coverMeta)</metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/><item id="style" href="style.css" media-type="text/css"/>\(cover)\(manifestItems)</manifest><spine toc="ncx">\(spine)</spine></package>
        """)
        let links = chapters.map { "<li><a href=\"\(escape($0.path))\">\(escape($0.title))</a></li>" }.joined()
        try await add("OEBPS/nav.xhtml", text: """
        <?xml version="1.0" encoding="utf-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body><nav epub:type="toc"><h1>Contents</h1><ol>\(links)</ol></nav></body></html>
        """)
        let points = chapters.enumerated().map { index, chapter in
            "<navPoint id=\"chapter-\(index)\" playOrder=\"\(index + 1)\"><navLabel><text>\(escape(chapter.title))</text></navLabel><content src=\"\(escape(chapter.path))\"/></navPoint>"
        }.joined()
        try await add("OEBPS/toc.ncx", text: """
        <?xml version="1.0" encoding="utf-8"?>
        <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><head><meta name="dtb:uid" content="\(escape(identifier))"/></head><docTitle><text>\(escape(metadata.title))</text></docTitle><navMap>\(points)</navMap></ncx>
        """)
        return url
    }

    private func add(_ path: String, text: String) async throws {
        try await add(path, data: Data(text.utf8))
    }

    private func add(_ path: String, data: Data, compression: CompressionMethod = .deflate) async throws {
        guard writtenPaths.insert(path).inserted else { throw WebStoryRevisionError.invalidRevision(path) }
        try await archive.addEntry(with: path, type: .file, uncompressedSize: Int64(data.count), compressionMethod: compression) { @Sendable position, count in
            let start = Int(position)
            return data.subdata(in: start..<min(data.count, start + count))
        }
    }

    private func escape(_ value: String) -> String {
        WebStoryXML.escape(value)
    }
}

nonisolated enum WebStoryXML {
    static func escape(_ value: String) -> String {
        stripInvalidCharacters(value)
            .replacingOccurrences(of: "&", with: "&amp;")
            .replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;")
            .replacingOccurrences(of: "\"", with: "&quot;")
            .replacingOccurrences(of: "'", with: "&apos;")
    }

    static func stripInvalidCharacters(_ value: String) -> String {
        String(String.UnicodeScalarView(value.unicodeScalars.filter { scalar in
            switch scalar.value {
            case 0x9, 0xA, 0xD, 0x20...0xD7FF, 0xE000...0xFFFD, 0x10000...0x10FFFF: true
            default: false
            }
        }))
    }
}
#endif
