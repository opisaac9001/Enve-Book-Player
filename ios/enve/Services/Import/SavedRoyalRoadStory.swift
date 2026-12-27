#if os(iOS)
import Foundation
import ReadiumZIPFoundation

nonisolated struct SavedRoyalRoadStory: Sendable {
    let file: URL
    let digest: String
    let manifest: WebStoryEPUBManifest

    static func read(file: URL, preview: WebStoryPreview) async throws -> SavedRoyalRoadStory {
        guard case .royalRoad(let fictionURL) = preview.followSource,
              let fictionID = WebStorySourceTrust.royalRoadFictionID(fictionURL)
        else { throw WebStoryRevisionError.invalidLocalFile }

        try ImportLimits.validateArchiveFile(file)
        let zip = try await Archive(url: file, accessMode: .read)
        let entries = try await zip.entries()
        guard entries.count <= ImportLimits.maxArchiveEntryCount,
              entries.allSatisfy({ $0.type == .file && $0.uncompressedSize <= 16 * 1024 * 1024 }),
              Set(entries.map(\.path)).count == entries.count,
              entries.reduce(UInt64(0), { $0 + $1.uncompressedSize }) <= 512 * 1024 * 1024
        else { throw WebStoryRevisionError.invalidLocalFile }

        let epub = try await EpubArchive(url: file)
        let opf = try await epub.html(at: "OEBPS/content.opf")
        guard let uid = opf.firstMatch(of: #/<dc:identifier id="uid">(urn:uuid:[a-fA-F0-9-]+)<\/dc:identifier>/#),
              UUID(uuidString: String(uid.1.dropFirst(9))) != nil,
              let source = opf.firstMatch(of: #/<dc:source>([^<]+)<\/dc:source>/#),
              let original = URL(string: String(source.1)),
              WebStorySourceTrust.royalRoadFictionID(original) == fictionID,
              let language = opf.firstMatch(of: #/<dc:language>([^<]+)<\/dc:language>/#),
              !epub.package.spine.isEmpty, epub.package.spine.count <= preview.chapters.count
        else { throw WebStoryRevisionError.invalidLocalFile }

        let digest = try WebStoryRevisionIDMap.sha256(of: file)
        var expected: Set<String> = ["mimetype", "META-INF/container.xml", "OEBPS/style.css", "OEBPS/content.opf", "OEBPS/nav.xhtml", "OEBPS/toc.ncx"]
        let hasCover = entries.contains { $0.path == "OEBPS/cover.jpg" }
        if hasCover { expected.insert("OEBPS/cover.jpg") }
        if let index = entries.first(where: { $0.path == "OEBPS/links.xhtml" }) {
            guard index.uncompressedSize <= WebStoryLinks.maxIndexBytes,
                  opf.contains(#"id="story-links" href="links.xhtml""#) else {
                throw WebStoryRevisionError.invalidLocalFile
            }
            expected.insert(index.path)
        }
        let images = entries.filter { WebStoryEPUBBuilder.isImagePath($0.path) }
        guard images.count <= WebStoryImage.maxCount,
              images.reduce(UInt64(0), { $0 + $1.uncompressedSize }) <= WebStoryImage.totalBytes
        else { throw WebStoryRevisionError.invalidLocalFile }
        for image in images {
            try Task.checkCancellation()
            guard image.uncompressedSize <= WebStoryImage.maxBytes,
                  opf.contains("href=\"\(image.path.dropFirst(6))\" media-type=\"image/jpeg\"") else {
                throw WebStoryRevisionError.invalidLocalFile
            }
            let data = try await EpubArchive.entryData(image.path, from: zip)
            guard data.starts(with: [0xff, 0xd8]),
                  image.path == "OEBPS/media/\(WebStoryRevisionIDMap.sha256(of: data)).jpg" else {
                throw WebStoryRevisionError.invalidLocalFile
            }
            expected.insert(image.path)
        }
        var chapters: [WebStoryEPUBChapter] = []
        for (index, item) in epub.package.spine.enumerated() {
            try Task.checkCancellation()
            let path = "Text/chapter-\(index + 1).xhtml"
            let remote = preview.chapters[index]
            guard item.href == "OEBPS/" + path else { throw WebStoryRevisionError.invalidLocalFile }
            let data = try await EpubArchive.entryData(item.href, from: epub.archive)
            let html = String(decoding: data, as: UTF8.self)
            guard let link = html.firstMatch(of: #/<p class="source"><a href="([^"]+)">Read on [^<]+<\/a><\/p><\/body><\/html>\s*$/#),
                  let url = URL(string: String(link.1).replacingOccurrences(of: "&amp;", with: "&")),
                  WebStorySourceTrust.isRoyalRoadChapter(url, fictionID: fictionID),
                  WebStoryChapter(title: remote.title, url: url).id == remote.id
            else { throw WebStoryUpdateRejection.reorderedChapters }
            expected.insert(item.href)
            chapters.append(.init(sourceID: remote.id, title: remote.title, url: url, path: path, sha256: WebStoryRevisionIDMap.sha256(of: data)))
        }
        guard expected == Set(entries.map(\.path)) else { throw WebStoryRevisionError.invalidLocalFile }
        let manifest = WebStoryEPUBManifest(identifier: String(uid.1), language: String(language.1), chapters: chapters, hasCover: hasCover)
        try await WebStoryRevisionValidator.validate(file, manifest: manifest)
        return SavedRoyalRoadStory(file: file, digest: digest, manifest: manifest)
    }
}
#endif
