import Foundation
import Testing

@testable import enve

@MainActor
struct ReaderTypographyTests {
    @Test func olderStudioJSONDecodesTypographyDefaults() throws {
        let decoded = try JSONDecoder().decode(ReaderStudioSettings.self, from: Data(#"{"fontWeight":500}"#.utf8))
        #expect(decoded.typography == ReaderTypographySettings())
        #expect(decoded.fontWeight == 500)
    }

    @Test func typographyRoundTripsAndClampsOnDecode() throws {
        var settings = ReaderTypographySettings()
        settings.opticalAlignment = true
        settings.widows = 3
        settings.hyphenation = .languageAware
        settings.dropCap = .raised
        settings.paperTone = .aged
        settings.textWarmth = 0.4
        let data = try JSONEncoder().encode(settings)
        #expect(try JSONDecoder().decode(ReaderTypographySettings.self, from: data) == settings)

        let wild = #"{"widows":12,"orphans":0,"grain":4,"textWarmth":-9,"headingScale":5,"dropCapLines":9,"hyphenation":"bogus"}"#
        let clamped = try JSONDecoder().decode(ReaderTypographySettings.self, from: Data(wild.utf8))
        #expect(clamped.widows == 4)
        #expect(clamped.orphans == 1)
        #expect(clamped.grain == 1)
        #expect(clamped.textWarmth == -1)
        #expect(clamped.headingScale == 1.6)
        #expect(clamped.dropCapLines == 4)
        #expect(clamped.hyphenation == .book)
    }

    @Test func defaultsProduceNoCSS() {
        #expect(ReaderTypographyCSS.make(ReaderTypographySettings(), text: 0x111111, background: 0xF2EEE3, allowsTinting: true, accent: nil).isEmpty)
        #expect(ReaderStudioCSS.make(for: ClassicReaderAppearance()).isEmpty)
    }

    @Test func fineTypographyEmitsExpectedRules() {
        var settings = ReaderTypographySettings()
        settings.opticalAlignment = true
        settings.widows = 2
        settings.orphans = 3
        settings.dialogueSpacing = 0.5
        settings.fontStretch = 90
        let css = ReaderTypographyCSS.make(settings, text: 0, background: 0xFFFFFF, allowsTinting: true, accent: nil)
        #expect(css.contains("hanging-punctuation: first allow-end last"))
        #expect(css.contains("widows: 2"))
        #expect(css.contains("orphans: 3"))
        #expect(css.contains("p.\(ReaderTypographyCSS.dialogueParagraphClass) { margin-top: 0.50em"))
        #expect(css.contains("font-stretch: 90%"))
    }

    @Test func languageAwareHyphenationTargetsSupportedLanguages() {
        var settings = ReaderTypographySettings()
        settings.hyphenation = .languageAware
        settings.hyphenFragment = 3
        settings.hyphenLines = 0
        let css = ReaderTypographyCSS.make(settings, text: 0, background: 0xFFFFFF, allowsTinting: true, accent: nil)
        #expect(css.contains("hyphens: manual"))
        #expect(css.contains(":lang(de)"))
        #expect(css.contains("-webkit-hyphenate-limit-before: 3"))
        #expect(css.contains("-webkit-hyphenate-limit-lines: no-limit"))
        #expect(ReaderTypographyCSS.supportsHyphenation("en-GB"))
        #expect(ReaderTypographyCSS.supportsHyphenation("pt_BR"))
        #expect(!ReaderTypographyCSS.supportsHyphenation("ja"))
        #expect(!ReaderTypographyCSS.supportsHyphenation(nil))
    }

    @Test func headingsAndDropCaps() {
        var settings = ReaderTypographySettings()
        settings.headingStyle = .ornament
        settings.headingScale = 1.2
        settings.dropCap = .raised
        settings.dropCapLines = 2
        settings.dropCapAccent = true
        let css = ReaderTypographyCSS.make(settings, text: 0, background: 0xFFFFFF, allowsTinting: true, accent: 0xF5921A)
        #expect(css.contains("h1::after, h2::after"))
        #expect(css.contains("h1 { font-size: 2.16em"))
        #expect(css.contains("initial-letter: 2 1"))
        #expect(css.contains("color: #F5921A"))
    }

    @Test func paperToneAppliesOnlyToLightPages() {
        var settings = ReaderTypographySettings()
        settings.paperTone = .cream
        #expect(settings.palette(text: 0x111111, background: 0xFFFFFF, allowsTinting: true).background == 0xF5EEDC)
        #expect(settings.palette(text: 0xEEEEEE, background: 0x000000, allowsTinting: true).background == 0x000000)
        #expect(settings.palette(text: 0x000000, background: 0xFFFFFF, allowsTinting: false).background == 0xFFFFFF)
    }

    @Test func warmthShiftsTowardRedAndCoolTowardBlue() {
        let warm = ReaderTypographyColor.warmed(0xFFFFFF, by: 1)
        let cool = ReaderTypographyColor.warmed(0xFFFFFF, by: -1)
        #expect(warm & 0xFF < (warm >> 16) & 0xFF)
        #expect(cool & 0xFF > (cool >> 16) & 0xFF)
        #expect(ReaderTypographyColor.warmed(0x123456, by: 0) == 0x123456)
    }

    @Test func contrastRatiosAndSuggestions() {
        #expect(abs(ReaderTypographyColor.contrast(0x000000, 0xFFFFFF) - 21) < 0.01)
        let defaults = ReaderTypographySettings()
        #expect(ReaderTypographyContrast.suggestion(text: 0x777777, background: 0x888888, settings: defaults) == .raise)
        #expect(ReaderTypographyContrast.suggestion(text: 0xFFFFFF, background: 0x000000, settings: defaults) == .soften)
        #expect(ReaderTypographyContrast.suggestion(text: 0xFFFFFF, background: 0x000000, settings: ReaderTypographyContrast.softened(defaults)) == .none)
        #expect(ReaderTypographyContrast.suggestion(text: 0x222222, background: 0xF2EEE3, settings: defaults) == .none)
    }

    @Test func raisingContrastEasesTints() {
        var settings = ReaderTypographySettings()
        settings.textWarmth = 1
        settings.backgroundWarmth = -1
        settings.paperTone = .aged
        let raised = ReaderTypographyContrast.raised(settings, text: 0x9A9A9A, background: 0xF0F0F0, allowsTinting: true)
        let colors = raised.palette(text: 0x9A9A9A, background: 0xF0F0F0, allowsTinting: true)
        #expect(abs(raised.textWarmth) < abs(settings.textWarmth))
        #expect(ReaderTypographyColor.contrast(colors.text, colors.background)
            >= ReaderTypographyColor.contrast(0x9A9A9A, 0xF0F0F0) - 0.01)
    }

    @Test func embeddedFontHrefsAreRecognized() {
        #expect(ReaderTypographyEmbeddedFontLoader.isFontHref("OEBPS/fonts/Garamond.OTF"))
        #expect(ReaderTypographyEmbeddedFontLoader.isFontHref("fonts/a.woff2#x"))
        #expect(!ReaderTypographyEmbeddedFontLoader.isFontHref("text/chapter1.xhtml"))
    }

    @Test func dialogueTaggerUsesTheStudioClass() {
        #expect(ReaderTypographyCSS.dialogueParagraphTagger.contains(ReaderTypographyCSS.dialogueParagraphClass))
    }
}
