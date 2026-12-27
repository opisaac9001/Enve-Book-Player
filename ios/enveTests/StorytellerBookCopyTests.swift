#if os(iOS)
import Testing
@testable import enve

@MainActor
struct StorytellerBookCopyTests {
    @Test func copiesDetachedReaderData() throws {
        let mark = Bookmark(bookId: "old", position: 0.2, title: "River", note: "Here",
                            locator: "chapter-1", mediaType: .ebook, remoteID: 91)
        let copy = try #require(StorytellerBookCopy.clone(mark, to: "new"))
        #expect(copy.bookId == "new" && copy.id != mark.id && copy.remoteID == nil)
        #expect(copy.locator == mark.locator && copy.position == mark.position && copy.note == "Here")
        let note = ReaderAnnotation(bookId: "old", locator: "chapter-2", text: "Rain", note: "Clouds",
                                    colorHex: "#00FF00", style: .underline, remoteID: 1)
        let next = try #require(StorytellerBookCopy.clone(note, to: "new"))
        #expect(next.id != note.id && next.bookId == "new" && next.remoteID == nil)
        #expect(next.style == note.style && next.text == note.text && next.note == note.note)
        #expect(next.colorHex == note.colorHex && next.locator == note.locator)
    }

    @Test func resolvesImportedFileByPathAfterLibraryScan() {
        let old = LocalBookFile(id: "a", fileName: "River.epub", filePath: "/old/River.epub", fileSize: 12, format: "epub")
        let new = LocalBookFile(id: "b", fileName: "River.epub", filePath: "/new/River.epub", fileSize: 12, format: "epub")
        #expect(StorytellerBookCopy.scannedCopy(path: "/new/River.epub", files: [old, new])?.id == "b")
        #expect(StorytellerBookCopy.scannedCopy(path: "/new/River.epub", files: [old]) == nil)
    }

    @Test func skipsRemoteStubs() {
        let stub = Bookmark(bookId: "old", position: 0, title: "", isRemotePlaceholder: true)
        #expect(StorytellerBookCopy.clone(stub, to: "new") == nil)
        let note = ReaderAnnotation(bookId: "old", text: "", isRemotePlaceholder: true)
        #expect(StorytellerBookCopy.clone(note, to: "new") == nil)
    }
}
#endif
