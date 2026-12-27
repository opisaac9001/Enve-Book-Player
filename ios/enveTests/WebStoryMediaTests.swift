import Foundation
import ReadiumZIPFoundation
import Testing
import UIKit
@testable import enve

@MainActor
struct WebStoryMediaTests {
    private let metadata = WebStoryEPUBMetadata(title: "River walk", author: nil, sourceURL: nil, description: "")
    private let image = #"<span data-enve-image="https://images.example/river.png">A "map" &amp; a bridge</span>"#

    @Test func rejectsLocalNetworkAddressesAndCredentials() throws {
        for address: [UInt8] in [
            [0, 0, 0, 0], [10, 1, 1, 1], [100, 64, 0, 1], [127, 0, 0, 1], [169, 254, 169, 254],
            [172, 31, 1, 1], [192, 168, 2, 4], [224, 0, 0, 1],
            [0xfe, 0x80] + [UInt8](repeating: 0, count: 14),
            [0x20, 0x01, 0x0d, 0xb8] + [UInt8](repeating: 0, count: 12)
        ] {
            #expect(!WebStoryImage.isPublic(Data(address)))
        }
        #expect(WebStoryImage.isPublic(Data([8, 8, 8, 8])))
        for raw in [
            "http://images.example/cover.png", "https://127.0.0.1/picture.jpg", "https://files.local/picture.jpg",
            "https://images.example:444/cover.png", "https://user:pass@images.example/cover.png",
            "https://images.example/cover.png?access_token=sample"
        ] {
            let url = try #require(URL(string: raw))
            #expect(!WebStoryImage.allowed(url))
        }
        #expect(WebStoryImage.jpeg(Data("not an image".utf8)) == nil)
    }

    @Test func illustratedRoyalRoadSnapshotCanBeFollowed() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let source = try #require(URL(string: "https://www.royalroad.com/fiction/42/rivers"))
        let chapter = WebStoryChapter(title: "Bridge", url: source.appendingPathComponent("chapter/1"))
        let preview = WebStoryPreview(title: "Rivers", author: nil, siteName: "Royal Road", sourceURL: source,
            excerpt: "", wordCount: 0, chapters: [chapter], currentChapterIndex: 0, isStoryIndex: true,
            isDirectFile: false, followSource: .royalRoad(fictionURL: source))
        let builder = try await WebStoryEPUBBuilder(directory: folder, preview: preview, saveImages: true)
        let jpeg = UIGraphicsImageRenderer(size: CGSize(width: 12, height: 10)).jpegData(withCompressionQuality: 0.8) { _ in }
        builder.fetchImage = { _, _ in (jpeg, jpeg.count) }
        try await builder.append(page: WebStoryPage(url: chapter.url, title: chapter.title,
            storyTitle: preview.title, author: nil, siteName: preview.siteName, language: "en",
            excerpt: "", html: "<p>At the bridge</p>" + image, wordCount: 3, storyURL: source, chapters: []))
        let file = try await builder.finish()
        let saved = try await SavedRoyalRoadStory.read(file: file, preview: preview)
        #expect(saved.manifest == builder.manifest)
        let archive = try await Archive(url: file, accessMode: .read)
        let paths = try await archive.entries().map(\.path)
        #expect(paths.contains("OEBPS/links.xhtml"))
        #expect(paths.contains(where: WebStoryEPUBBuilder.isImagePath))
    }

    @Test func optionalImagesAreResizedDeduplicatedAndPreservedOnAppend() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let input = UIGraphicsImageRenderer(size: CGSize(width: 2200, height: 1100), format: format).pngData { context in
            UIColor.orange.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 2200, height: 1100))
        }
        let jpeg = try #require(WebStoryImage.jpeg(input))
        let rendered = try #require(UIImage(data: jpeg))
        #expect(rendered.size.width == 1600)
        #expect(rendered.size.height == 800)
        let builder = try await WebStoryEPUBBuilder(directory: folder, metadata: metadata, saveImages: true)
        builder.fetchImage = { _, _ in (jpeg, input.count) }
        let link = #"<p>Cross the <a href="https://example.org/path?a=1&amp;b=2">river</a>.</p>"#
        try await builder.append(localTitle: "One", bodyXHTML: link + image + image)
        let file = try await builder.finish()
        try await WebStoryRevisionValidator.validate(file, manifest: builder.manifest)
        let epub = try await EpubArchive(url: file)
        #expect(epub.package.spine.count == 1)
        let entries = try await epub.archive.entries()
        #expect(entries.filter { $0.path.hasPrefix("OEBPS/media/") }.count == 1)
        let data = try await EpubArchive.entryData("OEBPS/Text/chapter-1.xhtml", from: epub.archive)
        let html = String(decoding: data, as: UTF8.self)
        #expect(html.contains(#"<img src="../media/"#))
        #expect(!html.contains(#"src="https:"#))
        let links = try await EpubArchive.entryData("OEBPS/links.xhtml", from: epub.archive)
        let sections = WebStoryLinks.index(links)
        #expect(sections.first?.links.map(\.kind) == ["link", "image"])
        #expect(sections.first?.links.first?.url.absoluteString == "https://example.org/path?a=1&b=2")
        #expect(sections.first?.links.last?.label == "A \"map\" & a bridge")
        #expect(sections.first?.links.last?.offline != nil)
        let nextFolder = folder.appendingPathComponent("next")
        try FileManager.default.createDirectory(at: nextFolder, withIntermediateDirectories: true)
        let next = try await WebStoryEPUBBuilder(directory: nextFolder, metadata: metadata, identifier: builder.identifier)
        try await next.carry(from: file, manifest: builder.manifest)
        try await next.append(localTitle: "Two", bodyXHTML: link)
        let revision = try await next.finish()
        try await WebStoryRevisionValidator.validate(revision, manifest: next.manifest)
        let updated = try await EpubArchive(url: revision)
        let index = try await EpubArchive.entryData("OEBPS/links.xhtml", from: updated.archive)
        #expect(WebStoryLinks.index(index).map(\.title) == ["One", "Two"])
        let opf = try await EpubArchive.entryData("OEBPS/content.opf", from: updated.archive)
        #expect(String(decoding: opf, as: UTF8.self).contains("image/jpeg"))
        let rewrittenFolder = folder.appendingPathComponent("rewrite")
        try FileManager.default.createDirectory(at: rewrittenFolder, withIntermediateDirectories: true)
        let rewritten = try await WebStoryEPUBBuilder(directory: rewrittenFolder, metadata: metadata)
        try await rewritten.carryImages(from: revision)
        try await rewritten.append(localTitle: "Edited", bodyXHTML: image)
        let revised = try await rewritten.finish()
        let carried = try await EpubArchive(url: revised)
        let chapter = try await EpubArchive.entryData("OEBPS/Text/chapter-1.xhtml", from: carried.archive)
        #expect(WebStoryLinks.chapter(chapter).first?.offline == sections.first?.links.last?.offline)
    }

    @Test func countAndByteCapsLeaveRemainingImagesAsText() async throws {
        for (size, count) in [(1_024, 24), (4 * 1024 * 1024, 6)] {
            let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: folder) }
            let builder = try await WebStoryEPUBBuilder(directory: folder, metadata: metadata, saveImages: true)
            builder.fetchImage = { _, _ in (Data([0xff, 0xd8, 0xff, 0xd9]), size) }
            let body = (1...30).map { image.replacingOccurrences(of: "river.png", with: "river-\($0).png") }.joined()
            try await builder.append(localTitle: "River", bodyXHTML: body)
            let url = try await builder.finish()
            let epub = try await EpubArchive(url: url)
            let data = try await EpubArchive.entryData("OEBPS/Text/chapter-1.xhtml", from: epub.archive)
            let links = WebStoryLinks.chapter(data)
            #expect(links.count == 30)
            #expect(links.filter { $0.offline != nil }.count == count)
        }
    }

    @Test func defaultsKeepAltTextWithoutDownloading() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let builder = try await WebStoryEPUBBuilder(directory: folder, metadata: metadata)
        builder.fetchImage = { _, _ in
            Issue.record("Images must be requested explicitly")
            return (nil, 0)
        }
        try await builder.append(localTitle: "One", bodyXHTML: image)
        let file = try await builder.finish()
        let epub = try await EpubArchive(url: file)
        let data = try await EpubArchive.entryData("OEBPS/Text/chapter-1.xhtml", from: epub.archive)
        let html = String(decoding: data, as: UTF8.self)
        #expect(!html.contains("<img"))
        #expect(html.contains("a bridge"))
        #expect(WebStoryLinks.chapter(data).first?.offline == nil)
    }
}
