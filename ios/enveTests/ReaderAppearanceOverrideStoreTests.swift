#if os(iOS)
import Foundation
import Testing
@testable import enve

@MainActor
struct ReaderAppearanceOverrideStoreTests {
    private func makeStore() -> ReaderAppearanceOverrideStore {
        let defaults = UserDefaults(suiteName: "ReaderAppearanceOverrideStoreTests-\(UUID().uuidString)")!
        return ReaderAppearanceOverrideStore(defaults: { defaults })
    }

    private func appearance(fontSize: Double, theme: ReaderThemeOption = .paper) -> ClassicReaderAppearance {
        var appearance = ClassicReaderAppearance()
        appearance.fontSize = fontSize
        appearance.theme = theme
        return appearance
    }

    @Test func identicalAppearancesHaveNoDifferences() {
        #expect(ReaderAppearanceDiff.differences(book: ClassicReaderAppearance(), profile: ClassicReaderAppearance()).isEmpty)
    }

    @Test func differencesNameEachChangedSetting() {
        let differences = ReaderAppearanceDiff.differences(
            book: appearance(fontSize: 1.4, theme: .midnight),
            profile: appearance(fontSize: 1.0, theme: .paper)
        )
        #expect(differences.map(\.key).sorted() == ["fontSize", "theme"])
        let font = differences.first { $0.key == "fontSize" }
        #expect(font?.label == "Font size")
        #expect(font?.bookValue == "1.40")
        #expect(font?.defaultValue == "1")
        #expect(differences.first { $0.key == "theme" }?.bookValue == "Midnight")
    }

    @Test func labelsHumanizeKeys() {
        #expect(ReaderAppearanceDiff.label(for: "paragraphIndent") == "Paragraph indent")
        #expect(ReaderAppearanceDiff.label(for: "theme") == "Theme")
    }

    @Test func bookOpensWithOverrideThenDefaultThenFallback() {
        let store = makeStore()
        let fallback = appearance(fontSize: 0.9)
        #expect(store.appearanceToOpen(bookID: "a", fallback: fallback) == fallback)

        store.seedDefaultIfNeeded(appearance(fontSize: 1.0))
        store.seedDefaultIfNeeded(appearance(fontSize: 2.0))
        #expect(store.profileDefault == appearance(fontSize: 1.0))
        #expect(store.appearanceToOpen(bookID: "a", fallback: fallback) == appearance(fontSize: 1.0))

        store.useForBook(appearance(fontSize: 1.6), bookID: "a")
        #expect(store.hasOverride(forBook: "a"))
        #expect(!store.hasOverride(forBook: "b"))
        #expect(store.appearanceToOpen(bookID: "a", fallback: fallback) == appearance(fontSize: 1.6))
        #expect(store.appearanceToOpen(bookID: "b", fallback: fallback) == appearance(fontSize: 1.0))
    }

    @Test func allAppearanceSettingsSurviveReopeningAndLeaveCustomBooksAlone() throws {
        let suite = "ReaderAppearanceTests-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = ReaderAppearanceOverrideStore(defaults: { defaults })
        let original = appearance(fontSize: 1.1)
        store.seedDefaultIfNeeded(original)
        store.useForBook(original, bookID: "custom")

        var edited = appearance(fontSize: 1.8, theme: .sepia)
        edited.themeMode = .automatic
        edited.lightTheme = .sepia
        edited.darkTheme = .eink
        edited.fontFamily = .sansSerif
        edited.usesCustomFont = true
        edited.customFontFamilyName = "Georgia"
        edited.columnMode = .two
        edited.comicLayout = .rightToLeft
        edited.comicPageFit = .fitWidth
        edited.comicZoomEnabled = false
        edited.comicOneHandedZoom = true
        edited.comicBackgroundColor = .white
        edited.comicLandscapeSpread = false
        edited.comicPageLoadingMode = .sessionCache
        edited.lineHeight = 1.7
        edited.pageMargins = 0.8
        edited.topMargins = 0.7
        edited.bottomMargins = 0.6
        edited.paragraphSpacing = 0.75
        edited.paragraphIndent = 1.5
        edited.scrollEnabled = true
        edited.pdfScrollEnabled = true
        edited.pageTurnAnimation = .curl
        edited.flatReferenceMode = true
        edited.startChaptersOnSpread = true
        edited.previewFutureComicPages = true
        edited.publisherStyles = true
        edited.justifiedText = false
        edited.hyphenation = false
        edited.wordSpacing = 0.2
        edited.letterSpacing = 0.1
        edited.brightness = 0.65
        edited.volumeButtonsTurnPages = true
        edited.tapEdgesTurnPages = false
        edited.keyboardTurnsPages = false
        edited.gameControllersTurnPages = false
        edited.showNextSeriesPrompt = false
        edited.nextSeriesPromptPlacement = .top
        edited.restReminderEnabled = false
        edited.restReminderMinutes = 35
        edited.restReminderIntroShown = true
        edited.bionicReading = true
        edited.readingRuler.isEnabled = true
        edited.dialogueTint = true
        edited.dialogueTintColor = .rose
        edited.darkImageFilter = .invert
        edited.blendImageBackgrounds = true
        edited.minimumFontSize = 12
        edited.studio.paperTexture = true
        edited.studio.fontWeight = 600
        edited.readAloudSyncOffset = 0.5
        edited.readAloudHighlightColor = .blue
        edited.readAloudSkipOnPageTurn = false
        edited.readAloudGranularityMode = .sentenceOnly
        edited.readAloudHighlightEnabled = false
        edited.readAloudPageTurnLeadMs = 250
        edited.writingDirection = .rtl
        edited.verticalWriting = true
        store.save(edited, forBook: "reading")

        let reopened = ReaderAppearanceOverrideStore(defaults: { defaults })
        #expect(ClassicReaderAppearance.load(defaults: defaults) == edited)
        #expect(reopened.appearanceToOpen(bookID: "reading", fallback: original) == edited)
        #expect(reopened.appearanceToOpen(bookID: "next", fallback: original) == edited)
        #expect(reopened.appearanceToOpen(bookID: "custom", fallback: edited) == original)
        #expect(!reopened.hasOverride(forBook: "reading"))
    }

    @Test func priorDefaultIsRespectedUntilTheNextEdit() throws {
        let suite = "ReaderPriorDefault-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let prior = appearance(fontSize: 1.2, theme: .sepia)
        appearance(fontSize: 1.5).persist(defaults: defaults)
        defaults.set(try JSONEncoder().encode(prior), forKey: "reader.appearance.profileDefault")
        let store = ReaderAppearanceOverrideStore(defaults: { defaults })
        #expect(store.profileDefault == prior)
        var edited = ClassicReaderAppearance.load(defaults: defaults)
        edited.restReminderMinutes = 25
        edited.persist(defaults: defaults)
        #expect(store.profileDefault == edited)
        #expect(store.profileDefault?.fontSize == prior.fontSize)
        #expect(defaults.object(forKey: "reader.appearance.profileDefault") == nil)
    }

    @Test func changesToACustomBookLeaveTheDefaultAlone() {
        let store = makeStore()
        let original = appearance(fontSize: 1.2)
        store.seedDefaultIfNeeded(original)
        var custom = appearance(fontSize: 1.7)
        store.useForBook(custom, bookID: "custom")
        custom.pageTurnAnimation = .curl
        custom.brightness = 0.7
        store.save(custom, forBook: "custom")
        #expect(store.appearanceToOpen(bookID: "custom", fallback: original) == custom)
        #expect(store.profileDefault == original)
        #expect(store.resetBook("custom", fallback: custom) == original)
    }

    @Test func makeDefaultClearsThisBooksException() {
        let store = makeStore()
        store.useForBook(appearance(fontSize: 1.6), bookID: "a")
        store.useForBook(appearance(fontSize: 1.2), bookID: "b")
        store.makeDefault(appearance(fontSize: 1.6), bookID: "a")
        #expect(store.profileDefault == appearance(fontSize: 1.6))
        #expect(!store.hasOverride(forBook: "a"))
        #expect(store.override(forBook: "b") == appearance(fontSize: 1.2))
    }

    @Test func resetReturnsTheProfileDefault() {
        let store = makeStore()
        store.seedDefaultIfNeeded(appearance(fontSize: 1.0))
        store.useForBook(appearance(fontSize: 1.6), bookID: "a")
        #expect(store.resetBook("a", fallback: appearance(fontSize: 3)) == appearance(fontSize: 1.0))
        #expect(!store.hasOverride(forBook: "a"))
    }
}
#endif
