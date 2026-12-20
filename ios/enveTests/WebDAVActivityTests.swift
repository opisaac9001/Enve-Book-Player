import Foundation
import Testing
@testable import enve

struct WebDAVActivityTests {
    @Test func testMergePreservesNewerRewindAndDeletesWithoutLosingConcurrentNotes() throws {
        let fixture = #"{"version":1,"media":"ebook","position":{"updated":1400,"fraction":0.25,"seconds":0,"finished":false,"locator":"chapter-3"},"marks":[{"id":"h","kind":"highlight","updated":1200,"created":1000,"position":0.2,"text":"island","note":"map","deleted":false},{"id":"n","kind":"note","updated":1350,"created":1300,"position":0.1,"text":"","note":"lighthouse","deleted":false}]}"#
        let server = try JSONDecoder().decode(WebDAVActivity.self, from: Data(fixture.utf8))
        #expect(server.valid)
        let deleted = WebDAVActivity.Mark(id: "h", kind: "bookmark", updated: 1200, created: 1200, position: 0,
                                          text: "", note: nil, locator: nil, chapter: nil, color: nil, style: nil, deleted: true)
        let bookmark = WebDAVActivity.Mark(id: "b", kind: "bookmark", updated: 1500, created: 1500, position: 0.4,
                                           text: "New", note: nil, locator: "ch4", chapter: nil, color: nil, style: nil)
        let stale = WebDAVActivity.Position(updated: 1100, fraction: 0.98, seconds: 0, finished: false, locator: nil)
        let merged = server.merged(with: .init(media: "ebook", position: stale, marks: [deleted, bookmark]))
        #expect(merged.position?.locator == "chapter-3")
        #expect(merged.marks.map(\.id) == ["b", "h", "n"])
        #expect(merged.marks[1].deleted)
        #expect(merged.marks[2].note == "lighthouse")
        #expect(merged.merged(with: server) == merged)
        #expect(!WebDAVActivity(media: "ebook", marks: [deleted, deleted]).valid)
    }

    @Test func testSidecarsStayInsideConnection() throws {
        let root = try #require(URL(string: "https://books.test/dav"))
        func sidecar(_ url: String) throws -> String? {
            WebDAVActivity.sidecar(for: try #require(URL(string: url)), base: root)?.absoluteString
        }
        #expect(try sidecar("https://books.test/dav/My%20Book.epub") == "https://books.test/dav/.My%20Book.epub.enve.json")
        for url in ["http://books.test/dav/x", "https://other.test/dav/x", "https://books.test/dav/../x",
                    "https://books.test/dav2/x", "https://books.test/dav/a%2Fb", "https://books.test/dav/x?t=1"] {
            #expect(try sidecar(url) == nil)
        }
    }
}
