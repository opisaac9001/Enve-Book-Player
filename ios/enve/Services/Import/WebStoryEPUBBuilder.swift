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
        "mimetype", "META-INF/container.xml", "OEBPS/style.css", "OEBPS/content.opf", "OEBPS/nav.xhtml", "OEBPS/toc.ncx", "OEBPS/links.xhtml",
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
    private let saveImages: Bool
    private var attempted: Set<URL> = []
    private var carriedCount = 0
    private var saved: [URL: String] = [:]
    private var remainingBytes = WebStoryImage.totalBytes
    private var linkSections: [String: [WebStoryLink]] = [:]
    private var remainingLinks = WebStoryLinks.maxItems
    var fetchImage: @Sendable (URL, Int) async -> (jpeg: Data?, received: Int) = WebStoryImage.fetch

    convenience init(directory: URL, preview: WebStoryPreview, identifier: String = "urn:uuid:\(UUID().uuidString)", saveImages: Bool = false) async throws {
        try await self.init(
            directory: directory,
            metadata: WebStoryEPUBMetadata(title: preview.title, author: preview.author, sourceURL: preview.sourceURL, description: preview.excerpt),
            identifier: identifier, saveImages: saveImages
        )
    }

    init(directory: URL, metadata: WebStoryEPUBMetadata, identifier: String = "urn:uuid:\(UUID().uuidString)", saveImages: Bool = false) async throws {
        self.saveImages = saveImages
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
        img { max-width: 100%; height: auto; }
        """)
    }

    nonisolated static func isImagePath(_ path: String) -> Bool {
        path.wholeMatch(of: /OEBPS\/media\/[a-f0-9]{64}\.jpg/) != nil
    }

    func carryImages(from previous: URL) async throws {
        let source = try await Archive(url: previous, accessMode: .read)
        let entries = try await source.entries()
        guard entries.count <= ImportLimits.maxArchiveEntryCount else { throw WebStoryRevisionError.invalidRevision("entry count") }
        for entry in entries where entry.type == .file && Self.isImagePath(entry.path) {
            try Task.checkCancellation()
            guard entry.uncompressedSize <= WebStoryImage.maxBytes else { throw WebStoryRevisionError.invalidRevision(entry.path) }
            let data = try await EpubArchive.entryData(entry.path, from: source)
            try await carryEntry(path: entry.path, data: data)
        }
        try await restoreImageLinks(from: source)
    }

    private func carryEntry(path: String, data: Data) async throws {
        if Self.isImagePath(path) {
            guard carriedCount < WebStoryImage.maxCount, data.count <= min(WebStoryImage.maxBytes, remainingBytes),
                data.starts(with: [0xff, 0xd8]), path == "OEBPS/media/\(WebStoryRevisionIDMap.sha256(of: data)).jpg"
            else { throw WebStoryRevisionError.invalidRevision(path) }
            carriedCount += 1
            remainingBytes -= data.count
            try await add(path, data: data, compression: .none)
        } else {
            try await add(path, data: data)
        }
    }

    private func restoreImageLinks(from source: Archive) async throws {
        guard carriedCount > 0, let entry = try await source.get("OEBPS/links.xhtml"),
            entry.uncompressedSize <= WebStoryLinks.maxIndexBytes else { return }
        let data = try await EpubArchive.entryData(entry.path, from: source)
        for section in WebStoryLinks.index(data) {
            for link in section.links {
                if let path = link.offline, writtenPaths.contains("OEBPS/" + path) {
                    saved[link.url] = path
                }
            }
        }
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
            try await carryEntry(path: entry.path, data: data)
            if entry.path == "OEBPS/\(Self.coverPath)" { hasCover = true }
        }
        guard verified.count == manifest.chapters.count else { throw WebStoryRevisionError.invalidRevision("missing chapter") }
        chapters = manifest.chapters
        try await restoreImageLinks(from: source)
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
            try await carryEntry(path: entry.path, data: data)
            if entry.path == "OEBPS/\(Self.coverPath)" { hasCover = true }
        }
        guard oldChapters.count == manifest.chapters.count else { throw WebStoryRevisionError.invalidRevision("missing chapter") }
        reservedPaths = Set(manifest.chapters.map(\.href))
        try await restoreImageLinks(from: source)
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
        var data = data
        if saveImages, let document = String(data: data, encoding: .utf8), document.contains("data-enve-image") {
            try await prepareImages(in: document)
            data = Data(embeddingSavedImages(in: document).utf8)
        }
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
        <html xmlns="http://www.w3.org/1999/xhtml" xml:lang="\(escape(language.isEmpty ? self.language : language))"><head><title>\(escape(title))</title><link rel="stylesheet" href="../style.css"/></head><body><h1>\(escape(title))</h1>\(embeddingSavedImages(in: bodyXHTML))</body></html>
        """.utf8)
    }

    @discardableResult
    func append(title: String, bodyXHTML: String, language: String, sourceID: String, url: URL?) async throws -> WebStoryEPUBChapter {
        var number = chapters.count + 1
        while writtenPaths.contains("OEBPS/Text/chapter-\(number).xhtml") || reservedPaths.contains("OEBPS/Text/chapter-\(number).xhtml") {
            number += 1
        }
        let path = "Text/chapter-\(number).xhtml"
        if saveImages { try await prepareImages(in: bodyXHTML) }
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
        let media = writtenPaths.filter(Self.isImagePath).sorted()
        var extra = media.enumerated().map { index, path in
            "<item id=\"image-\(index)\" href=\"\(path.dropFirst(6))\" media-type=\"image/jpeg\"/>"
        }.joined()
        let index = linkIndex()
        if let index {
            try await add("OEBPS/links.xhtml", text: index)
            extra += "<item id=\"story-links\" href=\"links.xhtml\" media-type=\"application/xhtml+xml\"/>"
        }
        let cover = hasCover ? "<item id=\"cover-image\" href=\"\(Self.coverPath)\" media-type=\"image/jpeg\" properties=\"cover-image\"/>" : ""
        let coverMeta = hasCover ? "<meta name=\"cover\" content=\"cover-image\"/>" : ""
        let source = metadata.sourceURL.map { "<dc:source>\(escape($0.absoluteString))</dc:source>" } ?? ""
        let spine = chapters.indices.map { "<itemref idref=\"chapter-\($0)\"/>" }.joined()
        try await add("OEBPS/content.opf", text: """
        <?xml version="1.0" encoding="utf-8"?>
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">\(escape(identifier))</dc:identifier><dc:title>\(escape(metadata.title))</dc:title>\(metadata.author.map { "<dc:creator>\(escape($0))</dc:creator>" } ?? "")<dc:language>\(escape(language))</dc:language>\(source)<dc:description>\(escape(metadata.description))</dc:description><meta property="dcterms:modified">\(modified)</meta>\(coverMeta)</metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/><item id="style" href="style.css" media-type="text/css"/>\(cover)\(extra)\(manifestItems)</manifest><spine toc="ncx">\(spine)</spine></package>
        """)
        let links = chapters.map { "<li><a href=\"\(escape($0.path))\">\(escape($0.title))</a></li>" }.joined()
        let reference = index == nil ? "" : "<p><a href=\"links.xhtml\">Links and media</a></p>"
        try await add("OEBPS/nav.xhtml", text: """
        <?xml version="1.0" encoding="utf-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body><nav epub:type="toc"><h1>Contents</h1><ol>\(links)</ol></nav>\(reference)</body></html>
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

    private func linkIndex() -> String? {
        var body = ""
        var size = 0
        for chapter in chapters {
            guard let links = linkSections[chapter.href] else { continue }
            let section = WebStoryLinkSection(href: chapter.path, title: chapter.title, links: links).xhtml
            size += section.utf8.count
            guard size < WebStoryLinks.maxIndexBytes - 512 else { break }
            body += section
        }
        guard !body.isEmpty else { return nil }
        return """
        <?xml version="1.0" encoding="utf-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml"><head><title>Links and media</title></head><body><h1>Links and media</h1>\(body)</body></html>
        """
    }

    private func markers(in body: String) -> [(range: NSRange, url: URL, alt: String)] {
        guard body.contains("data-enve-image"),
            let pattern = try? NSRegularExpression(pattern: #"<span data-enve-image="([^"]{1,4096})"(?: aria-label="([^"]*)")?>([^<]*)</span>"#)
        else { return [] }
        let source = body as NSString
        return pattern.matches(in: body, range: NSRange(location: 0, length: source.length)).compactMap { match in
            let raw = source.substring(with: match.range(at: 1)).replacingOccurrences(of: "&amp;", with: "&")
                .replacingOccurrences(of: "&apos;", with: "'")
            guard let url = URL(string: raw), WebStoryImage.allowed(url) else { return nil }
            let label = match.range(at: 2).location == NSNotFound ? 3 : 2
            let alt = source.substring(with: match.range(at: label)).replacingOccurrences(of: "\"", with: "&quot;")
            return (match.range, url, alt)
        }
    }

    private func prepareImages(in body: String) async throws {
        for (_, url, _) in markers(in: body) {
            try Task.checkCancellation()
            guard attempted.count + carriedCount < WebStoryImage.maxCount, remainingBytes > 0 else { return }
            guard saved[url] == nil, attempted.insert(url).inserted else { continue }
            let limit = min(WebStoryImage.maxBytes, remainingBytes)
            let result = await fetchImage(url, limit)
            try Task.checkCancellation()
            remainingBytes -= max(result.received, result.jpeg?.count ?? 0)
            guard let image = result.jpeg, remainingBytes >= 0, image.count <= limit else { continue }
            let file = "media/" + WebStoryRevisionIDMap.sha256(of: image) + ".jpg"
            if !writtenPaths.contains("OEBPS/" + file) {
                try await add("OEBPS/" + file, data: image, compression: .none)
            }
            saved[url] = file
        }
    }

    private func embeddingSavedImages(in body: String) -> String {
        guard !saved.isEmpty else { return body }
        let source = body as NSString
        var cursor = 0
        var output = ""
        for (range, url, alt) in markers(in: body) {
            guard let path = saved[url] else { continue }
            output += source.substring(with: NSRange(location: cursor, length: range.location - cursor))
            output += "<img src=\"../\(path)\" alt=\"\(alt)\" data-enve-image=\"\(escape(url.absoluteString))\"/>"
            cursor = NSMaxRange(range)
        }
        return output + source.substring(from: cursor)
    }

    private func add(_ path: String, text: String) async throws {
        try await add(path, data: Data(text.utf8))
    }

    private func add(_ path: String, data: Data, compression: CompressionMethod = .deflate) async throws {
        guard writtenPaths.insert(path).inserted else { throw WebStoryRevisionError.invalidRevision(path) }
        if remainingLinks > 0, path.hasPrefix("OEBPS/Text/"), path.hasSuffix(".xhtml") {
            let links = Array(WebStoryLinks.chapter(data).prefix(remainingLinks))
            if !links.isEmpty {
                linkSections[path] = links
                remainingLinks -= links.count
            }
        }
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
