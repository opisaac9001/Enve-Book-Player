import Foundation
import Testing
import ReadiumZIPFoundation

@testable import enve

@MainActor
struct StorytellerReadaloudCacheTests {
    @Test func textOnlyEbookIsNotAStorytellerOverlayCache() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let ebook = root.appendingPathComponent("text.epub")
        try Data("text-only".utf8).write(to: ebook)
        var book = Book(
            id: UUID().uuidString,
            title: "Read-aloud cache test",
            mediaType: .ebook,
            libraryId: "library",
            providerId: UUID(),
            source: .storyteller
        )
        book.ebookFileURL = ebook
        book.epub3Features = EPUB3Features(hasMediaOverlay: true)

        #expect(LocalEbookImporter.shared.resolveEbookForOverlay(book: book) == nil)
        #expect(UnifiedDownloadService.shared.existingReaderAsset(for: book) == nil)

        var localBook = Book(
            id: UUID().uuidString,
            title: "Local overlay",
            mediaType: .ebook,
            libraryId: "library",
            providerId: UUID(),
            source: .local
        )
        localBook.ebookFileURL = ebook
        #expect(LocalEbookImporter.shared.resolveEbookForOverlay(book: localBook) == ebook)
    }

    @Test(arguments: [false, true])
    func readaloudRequiresBothOverlayAndAudio(includeAudio: Bool) async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let input = root.appendingPathComponent("input", isDirectory: true)
        try FileManager.default.createDirectory(at: input, withIntermediateDirectories: true)
        let smil = input.appendingPathComponent("chapter.smil")
        let audio = input.appendingPathComponent("chapter.mp3")
        try Data("<smil/>".utf8).write(to: smil)
        if includeAudio { try Data([0xFF, 0xFB]).write(to: audio) }
        let epub = root.appendingPathComponent("book.epub")
        try await FileManager.default.zipItem(at: input, to: epub, shouldKeepParent: false)

        if includeAudio {
            try await StorytellerReadaloudOfflinePrep.validate(epubURL: epub)
        } else {
            await #expect(throws: (any Error).self) {
                try await StorytellerReadaloudOfflinePrep.validate(epubURL: epub)
            }
        }
    }
}
