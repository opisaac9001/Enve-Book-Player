import Foundation
import PDFKit
import ReadiumZIPFoundation
import Testing
import UIKit

@testable import enve

@MainActor
@Suite(.serialized)
struct TextBookEditingTests {
    @Test func plainChaptersSplitInsertMoveAndRemove() throws {
        var draft = try TextBookDraft(text: "First paragraph.\n\nSecond paragraph.\n\nThird.", format: .plain, suggestedTitle: "River")
        let id = try #require(draft.chapters.first?.id)
        let points = draft.splitPoints(of: id)
        #expect(points.map(\.preview) == ["Second paragraph.", "Third."])
        let split = draft.split(id, at: points[1].offset, title: "Tail")
        let second = try #require(split)
        #expect(draft.chapters.map(\.title) == ["River", "Tail"])
        #expect(draft.chapters[0].body.contains("Second paragraph."))
        #expect(draft.chapters[1].body == "Third.")
        let invalid = draft.split(id, at: 3, title: "Bad")
        #expect(invalid == nil)

        let inserted = draft.insertChapter(after: id)
        #expect(draft.chapters.map(\.id) == [id, inserted, second])
        draft.move(fromOffsets: [2], toOffset: 0)
        #expect(draft.chapters.map(\.id) == [second, id, inserted])
        draft.remove(inserted)
        #expect(draft.includedChapters.map(\.id) == [second, id])
        #expect(!draft.chapters.contains { $0.needsSanitizing })
    }

    @Test func htmlSplitKeepsBothHalvesWellFormed() throws {
        let body = #"<div class="story"><p>Alpha <em>one</em>.</p><p>Beta.</p><blockquote><p>Gamma.</p></blockquote></div>"#
        var draft = try TextBookDraft(title: "T", author: "", format: .html, chapters: [TextBookChapterDraft(title: "One", body: body)])
        let id = draft.chapters[0].id
        let points = draft.splitPoints(of: id)
        #expect(points.map(\.preview) == ["Beta. Gamma.", "Gamma."])
        draft.split(id, at: points[0].offset, title: "Two")
        #expect(draft.chapters[0].body == #"<div class="story"><p>Alpha <em>one</em>.</p></div>"#)
        #expect(draft.chapters[1].body == #"<div class="story"><p>Beta.</p><blockquote><p>Gamma.</p></blockquote></div>"#)
        for chapter in draft.chapters {
            #expect(XMLParser(data: Data("<body>\(chapter.body)</body>".utf8)).parse())
        }
    }

    @Test func editedHTMLMustBeSanitizedBeforeStaging() async throws {
        var draft = try TextBookDraft(title: "T", author: "", format: .html, chapters: [TextBookChapterDraft(title: "One", body: "<p>Safe.</p>")])
        let id = draft.chapters[0].id
        draft.setBody("<p>Edited<script>alert(1)</script>", of: id)
        #expect(draft.chapters[0].needsSanitizing)
        await #expect(throws: TextBookImportError.unsanitized) { try await TextBookEPUB.stage(draft) }

        let inserted = draft.insertChapter(after: id)
        draft.mergeWithPrevious(inserted)
        #expect(draft.chapters.count == 1 && draft.chapters[0].needsSanitizing)
    }

    @Test func pdfTextBecomesReflowedChapters() throws {
        let lab = try AppendLab()
        defer { lab.remove() }
        let pages = [
            "Chapter 1\n\nThe river ran north through the valley and the\nfarmers followed it every spring.\n\n1",
            "Chapter 2\n\nThe river turned south when the snow melted and\nnobody could explain why.\n\n2",
        ]
        let url = try lab.makePDF(pages: pages)
        let draft = try PDFTextExtractor.draft(from: url, suggestedTitle: "Valley")
        #expect(draft.title == "Valley")
        #expect(draft.chapters.map(\.title) == ["Chapter 1", "Chapter 2"])
        #expect(draft.chapters[0].body.contains("valley and the farmers followed it every spring."))
        #expect(!draft.chapters[0].body.contains("\n1"))
    }

    @Test func scannedAndLockedPDFsExplainWhyTheyCantImport() throws {
        let lab = try AppendLab()
        defer { lab.remove() }
        let scanned = try lab.makePDF(pages: ["", ""])
        #expect(throws: PDFTextImportError.scanned(imageOnlyPages: 2, totalPages: 2)) {
            try PDFTextExtractor.draft(from: scanned, suggestedTitle: "Scan")
        }
        let source = try #require(PDFDocument(url: try lab.makePDF(pages: ["Plenty of readable text on this page."])))
        let locked = lab.root.appendingPathComponent("locked.pdf")
        #expect(source.write(to: locked, withOptions: [.userPasswordOption: "reader", .ownerPasswordOption: "owner"]))
        #expect(throws: PDFTextImportError.locked) { try PDFTextExtractor.draft(from: locked, suggestedTitle: "Locked") }
    }

    @Test func manualAppendPreservesIdentityBytesAndKeepsARestorableBackup() async throws {
        let lab = try AppendLab()
        defer { lab.remove() }
        let original = try await lab.installTextBook(title: "Harbor", chapters: ["Dawn", "Noon"])
        let service = lab.service()
        let target = try #require(await service.targets().first)
        #expect(target.bookID == original.id && target.chapterCount == 2)
        let before = try await EnveTextEPUB.read(original.url)

        var addition = try TextBookDraft(text: "Evening came quietly.", format: .plain, suggestedTitle: "Dusk")
        addition.chapters[0].title = "Dusk"
        #expect(try await service.append(addition, to: target) == 1)

        let after = try await EnveTextEPUB.read(original.url)
        #expect(after.manifest.identifier == before.manifest.identifier)
        #expect(Array(after.manifest.chapters.prefix(2)).map(\.sha256) == before.manifest.chapters.map(\.sha256))
        #expect(Array(after.manifest.chapters.prefix(2)).map(\.path) == before.manifest.chapters.map(\.path))
        #expect(after.manifest.chapters.map(\.title) == ["Dawn", "Noon", "Dusk"])
        #expect(after.metadata.title == "Harbor" && after.metadata.author == "Fixture Author")
        let newSHA = try WebStoryRevisionIDMap.sha256(of: original.url)
        #expect(newSHA != original.sha)
        #expect(WebStoryRevisionIDMap(storage: lab.storage).originalID(forFileAt: original.url, sha256: newSHA) == original.id)
        #expect(service.backups.list(relativePath: target.relativePath).count == 1)

        try await service.restoreLatestBackup(of: target)
        #expect(try WebStoryRevisionIDMap.sha256(of: original.url) == original.sha)
        #expect(service.backups.list(relativePath: target.relativePath).isEmpty)
    }

    @Test func followedForeignAndOpenBooksAreNeverWritten() async throws {
        let lab = try AppendLab()
        defer { lab.remove() }
        let original = try await lab.installTextBook(title: "Harbor", chapters: ["Dawn"])
        let service = lab.service()
        let target = try #require(await service.targets().first)
        let addition = try TextBookDraft(text: "More.", format: .plain, suggestedTitle: "More")

        lab.readerOpen = true
        await #expect(throws: WebStoryRevisionError.readerOpen) { try await service.append(addition, to: target) }
        lab.readerOpen = false

        let manifest = try await EnveTextEPUB.read(original.url).manifest
        let follow = WebStoryFollow(
            id: UUID(), source: .feed(URL(string: "https://example.org/feed.xml")!), title: "Harbor", siteName: "example.org",
            book: WebStoryFollowBook(bookID: original.id, relativePath: target.relativePath, revisionSHA256: original.sha, manifest: manifest),
            nextCheckAt: .distantFuture
        )
        try WebStoryFollowStore(storage: lab.storage).save([follow])
        #expect(await service.targets().isEmpty)
        await #expect(throws: TextBookAppendError.followed) { try await service.append(addition, to: target) }
        try WebStoryFollowStore(storage: lab.storage).save([])

        try await lab.addEntry("OEBPS/script.js", to: original.url)
        #expect(await service.targets().isEmpty)
        await #expect(throws: TextBookAppendError.self) { _ = try await EnveTextEPUB.read(original.url) }
        let foreignSHA = try WebStoryRevisionIDMap.sha256(of: original.url)
        let foreign = TextBookAppendTarget(
            bookID: "\(LocalLibraryService.fileSharingLibraryId):\(foreignSHA)", title: "Harbor", author: nil,
            relativePath: target.relativePath, chapterCount: 1
        )
        await #expect(throws: TextBookAppendError.notEnveBook) { try await service.append(addition, to: foreign) }
        #expect(try WebStoryRevisionIDMap.sha256(of: original.url) == foreignSHA)
    }
}

@MainActor
private final class AppendLab {
    let root: URL
    let storage: ProfileStorageLocations
    var readerOpen = false

    init() throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("TextBookEditingTests-\(UUID().uuidString)", isDirectory: true)
        storage = ProfileStorageLocations(
            profileID: FamilyProfile.ownerID,
            documentsDirectory: root.appendingPathComponent("documents", isDirectory: true),
            applicationSupportDirectory: root.appendingPathComponent("support", isDirectory: true),
            cachesDirectory: root.appendingPathComponent("caches", isDirectory: true)
        )
        try FileManager.default.createDirectory(at: ebooks, withIntermediateDirectories: true)
    }

    var ebooks: URL { storage.documentsDirectory.appendingPathComponent("Ebooks/local", isDirectory: true) }

    func remove() { try? FileManager.default.removeItem(at: root) }

    func service() -> TextBookAppendService {
        TextBookAppendService(
            storage: storage,
            isReaderOpen: { [unowned self] in readerOpen },
            refreshLibrary: { [unowned self] in Set(libraryBooks().map(\.id)) },
            libraryBooks: { [unowned self] in libraryBooks() }
        )
    }

    // Mirrors the scanner: the ID follows the revision map, falling back to the file digest.
    private func libraryBooks() -> [TextBookAppendLibraryBook] {
        let ids = WebStoryRevisionIDMap(storage: storage)
        let files = (try? FileManager.default.contentsOfDirectory(at: ebooks, includingPropertiesForKeys: nil)) ?? []
        return files.compactMap { file in
            guard let sha = try? WebStoryRevisionIDMap.sha256(of: file) else { return nil }
            let id = ids.originalID(forFileAt: file, sha256: sha) ?? "\(LocalLibraryService.fileSharingLibraryId):\(sha)"
            return TextBookAppendLibraryBook(id: id, title: file.deletingPathExtension().lastPathComponent, author: nil, filePath: file.path)
        }
    }

    func installTextBook(title: String, chapters: [String]) async throws -> (url: URL, id: String, sha: String) {
        var draft = try TextBookDraft(
            title: title, author: "Fixture Author", format: .plain,
            chapters: chapters.map { TextBookChapterDraft(title: $0, body: "\($0) text.\n\nAnother paragraph.") }
        )
        draft.title = title
        let staging = try await TextBookEPUB.stage(draft)
        defer { staging.remove() }
        let url = ebooks.appendingPathComponent("\(title).epub")
        try FileManager.default.copyItem(at: staging.url, to: url)
        let sha = try WebStoryRevisionIDMap.sha256(of: url)
        return (url, "\(LocalLibraryService.fileSharingLibraryId):\(sha)", sha)
    }

    func addEntry(_ path: String, to url: URL) async throws {
        let archive = try await Archive(url: url, accessMode: .update)
        let data = Data("alert(1)".utf8)
        try await archive.addEntry(with: path, type: .file, uncompressedSize: Int64(data.count), compressionMethod: .deflate) { @Sendable position, count in
            let start = Int(position)
            return data.subdata(in: start..<min(data.count, start + count))
        }
    }

    func makePDF(pages: [String]) throws -> URL {
        let url = root.appendingPathComponent("\(UUID().uuidString).pdf")
        let bounds = CGRect(x: 0, y: 0, width: 612, height: 792)
        try UIGraphicsPDFRenderer(bounds: bounds).writePDF(to: url) { context in
            for text in pages {
                context.beginPage()
                if text.isEmpty {
                    UIColor.gray.setFill()
                    context.fill(bounds.insetBy(dx: 72, dy: 72))
                } else {
                    (text as NSString).draw(in: bounds.insetBy(dx: 72, dy: 72), withAttributes: [.font: UIFont.systemFont(ofSize: 12)])
                }
            }
        }
        return url
    }
}
