import ReadiumShared
import Testing

@testable import enve

@MainActor
struct StoryGuideTests {
    @Test func selectionClipsBothExcerptAndNavigationContext() async throws {
        var guide = try #require(StoryGuide(term: "Mara"))
        let selection = try locator(.init(before: "Then", highlight: "Mara"))
        guide = try await guide.scanning([passage("Marathon began. Mara said hello.")], chapter: "One", until: nil)
        guide = try await guide.scanning(
            [passage("Mara hesitated. Then Mara revealed the secret. Mara ran.")],
            chapter: "Two",
            until: selection
        )
        #expect(!guide.previousSectionsOnly)
        #expect(guide.count == 2)
        #expect(guide.kind == "Likely character")
        #expect(guide.mentions.map(\.chapter) == ["One", "Two"])
        let last = try #require(guide.mentions.last)
        #expect(last.excerpt == "Mara hesitated. Then")
        let json = try last.locator.jsonString()
        #expect(!json.contains("secret"))
    }

    @Test func ambiguousSelectionExcludesTheEntireOpenSection() async throws {
        var guide = try #require(StoryGuide(term: "Van Isle"))
        let selection = try locator(.init(highlight: "Van Isle"))
        guide = try await guide.scanning([passage("They camped near Van Isle.")], chapter: "One", until: nil)
        guide = try await guide.scanning([passage("Van Isle fell. Van Isle rose.")], chapter: "Two", until: selection)
        #expect(guide.previousSectionsOnly)
        #expect(guide.kind == "Likely place")
        #expect(guide.mentions.map(\.chapter) == ["One"])
    }

    @Test func keepsFirstAndLatestPassagesWithLiteralUnicodeMatches() async throws {
        var guide = try #require(StoryGuide(term: "sé.al"))
        for number in 1...9 {
            guide = try await guide.scanning(
                [passage("Sé.al, sé.al, séxal, sé.ala")], chapter: String(number), until: nil
            )
        }
        #expect(guide.count == 18)
        #expect(guide.kind == "Term")
        #expect(guide.mentions.map(\.chapter) == ["1", "5", "6", "7", "8", "9"])
    }

    private func passage(_ text: String) throws -> LibrarianReadingContext.Passage {
        .init(text: text, locator: try locator(.init(highlight: text)))
    }

    private func locator(_ text: Locator.Text) throws -> Locator {
        let href = try #require(AnyURL(string: "chapter.xhtml"))
        return Locator(href: href, mediaType: .xhtml, text: text)
    }
}
