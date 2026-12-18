#if os(iOS)
import Testing
import UIKit
@testable import enve

@MainActor
struct StoryReferenceTests {
    @Test func unreadPassagesStayOutOfNamesAndQuotes() throws {
        var book = try StoryArchiveCodec.decode(Data(#"{"format":"still-reader-backup","version":1,"library":[{"id":"index","title":"Journey","text":"Arden saw Arden by the side of a small river. The rest of the valley was quiet. Lyric found Lyric.","position":41}]}"#.utf8)).books[0]
        let visible = try StoryIndex.terms(in: book, revealAll: false)
        #expect(visible.first { $0.word == "Arden" }?.count == 2)
        #expect(!visible.flatMap(\.references).contains { $0.excerpt.contains("Lyric") })
        let all = try StoryIndex.terms(in: book, revealAll: true)
        #expect(all.contains { $0.word == "Lyric" })
        book.marks = []
        #expect(try StoryIndex.terms(in: book, revealAll: false).isEmpty)
    }

    @Test func imageOnlyPDFBecomesEditableText() throws {
        let bounds = CGRect(x: 0, y: 0, width: 920, height: 360)
        let image = UIGraphicsImageRenderer(bounds: bounds).image { ctx in
            UIColor.white.setFill()
            ctx.fill(bounds)
            ("The lantern by the river was lit." as NSString).draw(at: CGPoint(x: 30, y: 90),
                withAttributes: [.font: UIFont.systemFont(ofSize: 50), .foregroundColor: UIColor.black])
        }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".pdf")
        defer { try? FileManager.default.removeItem(at: url) }
        try UIGraphicsPDFRenderer(bounds: bounds).writePDF(to: url) { ctx in
            ctx.beginPage()
            image.draw(in: bounds)
        }
        let draft = try PDFTextExtractor.draft(from: url, suggestedTitle: "Scanned")
        #expect(draft.chapters.contains { $0.body.localizedCaseInsensitiveContains("lantern") })
    }
}
#endif
