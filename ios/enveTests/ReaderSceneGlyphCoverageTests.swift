#if os(iOS)
import CoreText
import Testing
@testable import enve

struct ReaderSceneGlyphCoverageTests {
    private let font = CTFontCreateWithName("Times New Roman" as CFString, 17, nil)

    @Test func latinTextIsCovered() {
        #expect(ReaderSceneGlyphCoverage.missingCharacters(in: "The lamp threw a small circle.", font: font).isEmpty)
    }

    @Test func reportsEachMissingCharacterOnce() {
        let missing = ReaderSceneGlyphCoverage.missingCharacters(in: "猫 and 猫 and 犬", font: font)
        #expect(missing == ["猫", "犬"])
    }

    @Test func ignoresWhitespaceAndEmoji() {
        #expect(ReaderSceneGlyphCoverage.missingCharacters(in: " \n\t📚", font: font).isEmpty)
    }
}
#endif
