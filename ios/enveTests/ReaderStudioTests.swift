import Foundation
@preconcurrency import ReadiumNavigator
import SwiftUI
import Testing
import UIKit

@testable import enve

@MainActor
struct ReaderStudioTests {
    private let theme = ReaderStudioTheme(name: "Moss", text: 0xE0E8D0, background: 0x1A2418, accent: 0x9BC46A)

    private func isolatedDefaults() -> UserDefaults {
        let suite = "ReaderStudioTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defaults.removePersistentDomain(forName: suite)
        return defaults
    }

    @Test func olderAppearanceDecodesWithStudioDefaults() throws {
        let decoded = try JSONDecoder().decode(ClassicReaderAppearance.self, from: Data(#"{"theme":"paper"}"#.utf8))
        #expect(decoded.studio == ReaderStudioSettings())
        #expect(decoded.activeCustomTheme == nil)
        #expect(!ReaderReadingFocusScript.needsScript(decoded))
    }

    @Test func studioSettingsRoundTripAndClampOnDecode() throws {
        var appearance = ClassicReaderAppearance()
        appearance.studio.customTheme = theme
        appearance.studio.fontWeight = 600
        appearance.studio.pageInfo.footer = .remainingPages
        appearance.studio.background = ReaderStudioBackground(fileName: "a.jpg", sizing: .tile, opacity: 0.3)
        let data = try JSONEncoder().encode(appearance)
        #expect(try JSONDecoder().decode(ClassicReaderAppearance.self, from: data) == appearance)

        let wild = #"{"studio":{"fontWeight":2000,"highlightOpacity":5,"maxWidth":-3,"leftMargin":99,"customCSS":"p{background:url(x)}","fontOverrides":{"serif":"Evil\"}","mono":"Menlo"}}}"#
        let decoded = try JSONDecoder().decode(ClassicReaderAppearance.self, from: Data(wild.utf8))
        #expect(decoded.studio.fontWeight == 800)
        #expect(decoded.studio.highlightOpacity == 0.9)
        #expect(decoded.studio.maxWidth == 0)
        #expect(decoded.studio.leftMargin == 4)
        #expect(decoded.studio.customCSS.isEmpty)
        #expect(decoded.studio.fontOverrides == ReaderFontOverrides(serif: nil, sans: nil, mono: "Menlo"))
    }

    @Test func customThemeDrivesReadiumAndShellColors() {
        var appearance = ClassicReaderAppearance()
        appearance.theme = .paper
        appearance.studio.customTheme = theme
        let prefs = appearance.readiumPreferences
        #expect(prefs.theme == .dark)
        #expect(prefs.backgroundColor == ReadiumNavigator.Color(rawValue: 0x1A2418))
        #expect(prefs.textColor == ReadiumNavigator.Color(rawValue: 0xE0E8D0))
        #expect(ReaderStudioTheme.hex(from: SwiftUI.Color(uiColor: appearance.shellBackgroundColor)) == 0x1A2418)

        appearance.theme = .eink
        #expect(appearance.activeCustomTheme == nil)
    }

    @Test func automaticModeUsesSavedLightAndDarkThemes() {
        var appearance = ClassicReaderAppearance()
        appearance.themeMode = .automatic
        appearance.studio.darkCustomTheme = theme
        #expect(appearance.resolved(for: .dark).activeCustomTheme == theme)
        #expect(appearance.resolved(for: .light).activeCustomTheme == nil)
    }

    @Test func sanitizerRejectsRemoteLoadsAndEscapes() {
        #expect(ReaderStudioCSS.sanitize("p { color: red; }") == "p { color: red; }")
        for css in [
            "p { background: URL ( x ) }", "@import 'a.css';", "@font-face { src: local(x) }",
            "p { content: '\\75rl(x)' }", "</style><script>", "p { color: red; ", "a{behavior: x}",
            "p { width: expression(1) }", String(repeating: "a", count: ReaderStudioSettings.customCSSLimit + 1),
        ] {
            #expect(ReaderStudioCSS.sanitize(css) == nil, "\(css)")
        }
    }

    @Test func generatedCSSCoversStudioOptions() throws {
        var appearance = ClassicReaderAppearance()
        appearance.studio.fontWeight = 500
        appearance.studio.maxWidth = 35
        appearance.studio.leftMargin = 1
        appearance.studio.columnGap = 24
        appearance.studio.fontOverrides.mono = "Menlo"
        appearance.studio.dialogueTextColor = 0x336699
        appearance.studio.dialogueEmphasis = .underline
        appearance.studio.customCSS = "h1 { letter-spacing: 1px; }"
        let config = ReaderReadingFocusScript.configuration(for: appearance)
        let css = try #require(config.studio)
        #expect(css.contains("font-weight: 500"))
        #expect(css.contains("max-width: 35.00em"))
        #expect(css.contains("padding-left: 1.00em"))
        #expect(css.contains("column-gap: 24px"))
        #expect(css.contains(".enve-studio-mono { font-family: \"Menlo\""))
        #expect(css.contains("::highlight(enve-dialogue) { color: #336699;text-decoration: underline; }"))
        #expect(css.hasSuffix("h1 { letter-spacing: 1px; }"))
        #expect(config.fontTags)
        #expect(config.dialogue == "rgba(0,0,0,0.00)")
    }

    @Test func pageInfoFormatsEachStyle() {
        func text(_ style: ReaderPageInfoStyle) -> String? {
            ReaderPageInfoSettings.text(for: style, progress: 0.426, page: 42, totalPages: 100, chapterTitle: "Two")
        }
        #expect(text(.off) == nil)
        #expect(text(.chapter) == "Two")
        #expect(text(.percent) == "43%")
        #expect(text(.pageFraction) == "42 / 100")
        #expect(text(.remainingPages) == "58 pages left")
        #expect(ReaderPageInfoSettings.text(for: .pageFraction, progress: nil, page: 3, totalPages: 0, chapterTitle: nil) == nil)
    }

    @Test func profilesSaveRestoreAndSurviveReset() {
        let library = ReaderStudioLibrary(defaults: isolatedDefaults())
        var appearance = ClassicReaderAppearance()
        appearance.fontSize = 1.4
        appearance.studio.customTheme = theme
        library.upsert(theme)
        library.saveProfile(named: " Night ", appearance: appearance)
        library.saveProfile(named: "Night", appearance: appearance)
        #expect(library.profiles.map(\.name) == ["Night"])

        var current = ClassicReaderAppearance()
        current.usesCustomFont = true
        current.customFontFamilyName = "Literata"
        current.restReminderIntroShown = true
        let reset = ReaderStudioLibrary.reset(current)
        #expect(reset.customFontFamilyName == "Literata")
        #expect(reset.restReminderIntroShown)
        #expect(reset.studio == ReaderStudioSettings())
        #expect(library.profiles.count == 1 && library.themes == [theme])

        let restored = ReaderStudioLibrary.restoring(library.profiles[0], over: reset)
        #expect(restored.fontSize == 1.4)
        #expect(restored.studio.customTheme == theme)
        #expect(restored.restReminderIntroShown)
    }

    @Test func backgroundImagesAreDownscaledToJPEG() throws {
        let image = UIGraphicsImageRenderer(size: CGSize(width: 4000, height: 2000)).image { context in
            UIColor.orange.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 4000, height: 2000))
        }
        let data = try #require(ReaderStudioBackgroundStore.compressed(image))
        let decoded = try #require(UIImage(data: data))
        #expect(max(decoded.size.width * decoded.scale, decoded.size.height * decoded.scale) <= 1600)
        #expect(data.starts(with: [0xFF, 0xD8]))
    }
}
