#if os(iOS)
import CoreGraphics
import Foundation
@preconcurrency import ReadiumShared
import Testing

@testable import enve

@MainActor
struct ReaderResumeAnchorTests {
    private static let size = CGSize(width: 390, height: 760)

    private func base(
        href: String = "OEBPS/chapter-1.xhtml",
        progression: Double = 0.25
    ) throws -> Locator {
        let json = """
            {"href":"\(href)","type":"application/xhtml+xml",
             "locations":{"progression":\(progression),"totalProgression":0.1,"position":12,"cssSelector":"#p12"},
             "text":{"highlight":"A sentence from the middle of the page."}}
            """
        return try Locator(jsonString: json)
    }

    private func scriptResult(before: String = "end of the last line. ", highlight: String, after: String = " and on") -> String {
        let object = ["before": before, "highlight": highlight, "after": after]
        return String(data: try! JSONSerialization.data(withJSONObject: object), encoding: .utf8)!
    }

    @Test func capturedQuoteReplacesTextAndDropsElementScope() throws {
        let anchor = try #require(
            ReaderResumeAnchor(
                scriptResult: scriptResult(highlight: "The lamp guttered as she"),
                base: try base(),
                viewportSize: Self.size
            )
        )
        let locator = try #require(anchor.locator)

        #expect(locator.text.highlight == "The lamp guttered as she")
        #expect(locator.text.before == "end of the last line. ")
        #expect(locator.text.after == " and on")
        #expect(locator.locations.cssSelector == nil)
        #expect(locator.locations.progression == 0.25)
        #expect(locator.locations.totalProgression == 0.1)
        #expect(locator.locations.position == 12)
        #expect(locator.href.string == "OEBPS/chapter-1.xhtml")
    }

    @Test func emptyContextIsOmitted() throws {
        let anchor = try #require(
            ReaderResumeAnchor(highlight: "Chapter One", before: "", after: "", base: try base(), viewportSize: Self.size)
        )
        let locator = try #require(anchor.locator)
        #expect(locator.text.before == nil)
        #expect(locator.text.after == nil)
    }

    @Test func rejectsQuotesThatCannotAnchorPrecisely() throws {
        let base = try base()
        let long = String(repeating: "w", count: ReaderResumeAnchor.maxHighlightLength + 1)
        let longContext = String(repeating: "c", count: ReaderResumeAnchor.maxContextLength + 1)

        #expect(ReaderResumeAnchor(highlight: " leading space", before: "", after: "", base: base, viewportSize: Self.size) == nil)
        #expect(ReaderResumeAnchor(highlight: "“…”", before: "", after: "", base: base, viewportSize: Self.size) == nil)
        #expect(ReaderResumeAnchor(highlight: long, before: "", after: "", base: base, viewportSize: Self.size) == nil)
        #expect(ReaderResumeAnchor(highlight: "Fine words", before: longContext, after: "", base: base, viewportSize: Self.size) == nil)
        #expect(ReaderResumeAnchor(highlight: "Fine words", before: "", after: longContext, base: base, viewportSize: Self.size) == nil)
        #expect(ReaderResumeAnchor(scriptResult: nil, base: base, viewportSize: Self.size) == nil)
        #expect(ReaderResumeAnchor(scriptResult: "not json", base: base, viewportSize: Self.size) == nil)
    }

    @Test func unpinnedAnchorRequiresTheSamePage() throws {
        let anchor = try #require(
            ReaderResumeAnchor(highlight: "Words here", before: "", after: "", base: try base(), viewportSize: Self.size)
        )

        #expect(anchor.isUsable(at: try base(), pinned: false))
        #expect(anchor.isUsable(at: try base(href: "OEBPS/chapter-1.xhtml#note"), pinned: false))
        #expect(!anchor.isUsable(at: try base(progression: 0.3), pinned: false))
        #expect(!anchor.isUsable(at: try base(href: "OEBPS/chapter-2.xhtml"), pinned: false))
    }

    @Test func pinnedAnchorSurvivesRepaginationWithinItsResource() throws {
        let anchor = try #require(
            ReaderResumeAnchor(highlight: "Words here", before: "", after: "", base: try base(), viewportSize: Self.size)
        )

        #expect(anchor.isUsable(at: try base(progression: 0.31), pinned: true))
        #expect(!anchor.isUsable(at: try base(href: "OEBPS/chapter-2.xhtml"), pinned: true))
    }

    @Test func restoreIsNeededOnlyAfterARealResize() throws {
        let anchor = try #require(
            ReaderResumeAnchor(highlight: "Words here", before: "", after: "", base: try base(), viewportSize: Self.size)
        )
        let rotated = CGSize(width: Self.size.height, height: Self.size.width)

        #expect(!anchor.needsRestore(for: CGSize(width: 390.5, height: 760)))
        #expect(anchor.needsRestore(for: rotated))
        #expect(!anchor.resized(to: rotated).needsRestore(for: rotated))
        #expect(anchor.resized(to: rotated).locatorJSON == anchor.locatorJSON)
    }

    @Test func scriptLiteralsCannotBreakOutOfTheirString() throws {
        let hostile = "She said \"go\"\n</script>\\ \u{2028}end"
        let literal = ReaderResumeScript.literal(hostile)
        let decoded = try JSONDecoder().decode(String.self, from: Data(literal.utf8))

        #expect(decoded == hostile)
        #expect(!literal.contains("\n"))

        let script = ReaderResumeScript.locate(highlight: hostile, before: nil, color: "rgba(1,2,3,0.24)", draw: false, quiet: true)
        #expect(script.contains(literal))
        #expect(script.hasSuffix("\"rgba(1,2,3,0.24)\", false, true);"))
    }
}
#endif
