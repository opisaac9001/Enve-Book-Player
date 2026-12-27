import Foundation
@preconcurrency import ReadiumNavigator
import Testing
import UIKit
import WebKit

@testable import enve

@MainActor
struct ReaderReadingFocusTests {
    @Test func olderAppearanceDecodesWithFocusFeaturesOff() throws {
        let decoded = try JSONDecoder().decode(ClassicReaderAppearance.self, from: Data(#"{"theme":"sepia"}"#.utf8))

        #expect(decoded.readingRuler == ReaderRulerSettings())
        #expect(!decoded.readingRuler.isEnabled)
        #expect(!decoded.dialogueTint)
        #expect(decoded.darkImageFilter == .none)
        #expect(!decoded.blendImageBackgrounds)
        #expect(decoded.minimumFontSize == 0)
        #expect(!ReaderReadingFocusScript.needsScript(decoded))
    }

    @Test func focusSettingsRoundTripThroughPersistence() throws {
        var appearance = ClassicReaderAppearance()
        appearance.readingRuler.isEnabled = true
        appearance.readingRuler.style = .line
        appearance.readingRuler.tint = .blue
        appearance.readingRuler.position = 0.7
        appearance.readingRuler.lines = 4
        appearance.readingRuler.opacity = 0.3
        appearance.readingRuler.thickness = 5
        appearance.dialogueTint = true
        appearance.dialogueTintColor = .rose
        appearance.darkImageFilter = .invert
        appearance.blendImageBackgrounds = true
        appearance.minimumFontSize = 12

        let defaults = try #require(UserDefaults(suiteName: "ReaderReadingFocusTests.\(UUID().uuidString)"))
        appearance.persist(defaults: defaults)

        #expect(ClassicReaderAppearance.load(defaults: defaults) == appearance)
    }

    @Test func storedValuesAreClampedAndUnknownCasesFallBack() throws {
        let json = #"""
            {"readingRuler":{"isEnabled":true,"style":"zigzag","tint":"plaid","position":3,"lines":40,"opacity":0,"thickness":-2},
             "dialogueTintColor":"plaid","darkImageFilter":"sepia","minimumFontSize":90}
            """#
        let decoded = try JSONDecoder().decode(ClassicReaderAppearance.self, from: Data(json.utf8))

        #expect(decoded.readingRuler.isEnabled)
        #expect(decoded.readingRuler.style == .band)
        #expect(decoded.readingRuler.tint == .neutral)
        #expect(decoded.readingRuler.position == ReaderRulerSettings.positionRange.upperBound)
        #expect(decoded.readingRuler.lines == ReaderRulerSettings.lineRange.upperBound)
        #expect(decoded.readingRuler.opacity == ReaderRulerSettings.opacityRange.lowerBound)
        #expect(decoded.readingRuler.thickness == ReaderRulerSettings.thicknessRange.lowerBound)
        #expect(decoded.dialogueTintColor == .gold)
        #expect(decoded.darkImageFilter == .none)
        #expect(decoded.minimumFontSize == ReaderReadingFocusScript.minimumFontSizeRange.upperBound)
    }

    @Test func bandCoversTheRequestedLinesAroundThePosition() {
        var settings = ReaderRulerSettings()
        settings.position = 0.5
        settings.lines = 3

        let layout = ReaderRulerLayout(settings: settings, containerHeight: 800, lineHeight: 24)

        #expect(layout.height == 72)
        #expect(layout.top == 364)
    }

    @Test func rulerStaysInsideTheContainer() {
        var settings = ReaderRulerSettings()
        settings.position = ReaderRulerSettings.positionRange.upperBound
        settings.lines = 5

        let bottom = ReaderRulerLayout(settings: settings, containerHeight: 400, lineHeight: 30)
        #expect(bottom.height == 150)
        #expect(bottom.top == 250)

        settings.position = ReaderRulerSettings.positionRange.lowerBound
        let top = ReaderRulerLayout(settings: settings, containerHeight: 400, lineHeight: 30)
        #expect(top.top == 0)

        let tiny = ReaderRulerLayout(settings: settings, containerHeight: 100, lineHeight: 30)
        #expect(tiny.height == 50)
    }

    @Test func lineRulerUsesItsThickness() {
        var settings = ReaderRulerSettings()
        settings.style = .line
        settings.thickness = 3
        settings.position = 0.25

        let layout = ReaderRulerLayout(settings: settings, containerHeight: 1000, lineHeight: 40)

        #expect(layout.height == 3)
        #expect(layout.top == 248.5)
    }

    @Test func lineHeightEstimateFollowsTypography() {
        #expect(ReaderRulerLayout.estimatedLineHeight(fontSize: 1.0, lineHeight: 1.5) == 24)
        #expect(ReaderRulerLayout.estimatedLineHeight(fontSize: 1.5, lineHeight: 1.5) == 36)
    }

    @Test func dialogueTintUsesTheChosenColorAndThemeStrength() {
        var appearance = ClassicReaderAppearance()
        appearance.theme = .paper
        appearance.dialogueTint = true
        appearance.dialogueTintColor = .blue

        #expect(ReaderReadingFocusScript.configuration(for: appearance).dialogue == ReaderFocusTint.blue.cssRGBA(alpha: 0.22))

        appearance.theme = .midnight
        #expect(ReaderReadingFocusScript.configuration(for: appearance).dialogue == ReaderFocusTint.blue.cssRGBA(alpha: 0.3))

        appearance.dialogueTint = false
        #expect(ReaderReadingFocusScript.configuration(for: appearance).dialogue == nil)
    }

    @Test func imageBlendingDependsOnThemeAndInversion() {
        var appearance = ClassicReaderAppearance()
        appearance.blendImageBackgrounds = true

        appearance.theme = .sepia
        #expect(ReaderReadingFocusScript.configuration(for: appearance).blend == "multiply")

        appearance.theme = .midnight
        appearance.darkImageFilter = .dim
        #expect(ReaderReadingFocusScript.configuration(for: appearance).blend == nil)
        #expect(!ReaderReadingFocusScript.needsScript(appearance))

        appearance.darkImageFilter = .invert
        #expect(ReaderReadingFocusScript.configuration(for: appearance).blend == "screen")
        #expect(ReaderReadingFocusScript.needsScript(appearance))
    }

    @Test func darkImageFilterMapsToReadium() {
        var appearance = ClassicReaderAppearance()
        #expect(appearance.readiumPreferences.imageFilter == nil)

        appearance.darkImageFilter = .dim
        #expect(appearance.readiumPreferences.imageFilter == .darken)

        appearance.darkImageFilter = .invert
        #expect(appearance.readiumPreferences.imageFilter == .invert)
    }

    @Test func scriptUsesHighlightsWithoutRewritingTheDocument() throws {
        var appearance = ClassicReaderAppearance()
        appearance.dialogueTint = true
        let script = ReaderReadingFocusScript.makeScript(for: appearance)

        let line = try #require(script.components(separatedBy: "var cfg = ").dropFirst().first?.components(separatedBy: ";\n").first)
        let payload = try #require(JSONSerialization.jsonObject(with: Data(line.utf8)) as? [String: Any])
        #expect(payload["dialogue"] as? String == appearance.dialogueTintColor.cssRGBA(alpha: 0.3))
        #expect(script.contains("CSS.highlights"))
        #expect(script.contains("highlight.priority = -1"))
        #expect(!script.contains("replaceChild"))
        #expect(!script.contains("innerHTML"))
    }

    @Test func foliatePayloadKeepsItsExactSchema() throws {
        var appearance = ClassicReaderAppearance()
        appearance.readingRuler.isEnabled = true
        appearance.dialogueTint = true
        appearance.darkImageFilter = .invert
        appearance.minimumFontSize = 14
        appearance.studio.customTheme = ReaderStudioTheme(name: "Ink", text: 0xCCCCCC, background: 0x111111, accent: 0xFFAACC)
        appearance.readAloudHighlightStyle = .underline
        appearance.readAloudGranularityMode = .paragraph
        appearance.readAloudHighlightStrength = 0.65

        let payload = try FoliateReaderPreferences(appearance: appearance).jsonObject
        let baseline = try FoliateReaderPreferences(appearance: ClassicReaderAppearance()).jsonObject

        #expect(Set(payload.keys) == Set(baseline.keys))
        let colors = try #require(payload["colors"] as? [String: String])
        #expect(colors["background"] == "#111111")
        #expect(colors["foreground"] == "#CCCCCC")
        #expect(colors["link"] == "#FFAACC")
        #expect(payload["narrationStyle"] as? String == "underline")
        #expect(payload["narrationStrength"] as? Double == 0.65)
        #expect(payload["narrationUnit"] as? String == "paragraph")
        #expect(payload["dialogue"] as? String != nil)
        #expect(baseline["dialogue"] is NSNull)
        #expect(payload["filter"] as? String == "invert")
    }

    @Test func dialogueSpansInlineFormattingAndCanBeRemoved() async throws {
        guard #available(iOS 17.2, *) else { return }
        let webView = WKWebView(frame: CGRect(x: 0, y: 0, width: 360, height: 640))
        webView.loadHTMLString("<body><p>He said “a <em>quiet</em> word” today.</p></body>", baseURL: nil)
        for _ in 0..<100 where webView.isLoading { try await Task.sleep(for: .milliseconds(20)) }
        var appearance = ClassicReaderAppearance()
        appearance.dialogueTint = true
        _ = try await webView.evaluateJavaScript(ReaderReadingFocusScript.makeScript(for: appearance))
        let range = try await webView.evaluateJavaScript("String([...CSS.highlights.get('enve-dialogue')][0])")
        #expect(range as? String == "“a quiet word”")
        appearance.dialogueTint = false
        _ = try await webView.evaluateJavaScript(ReaderReadingFocusScript.makeScript(for: appearance))
        let removed = try await webView.evaluateJavaScript("!CSS.highlights.has('enve-dialogue') && !!document.querySelector('em')")
        #expect(removed as? Bool == true)
    }

    @Test func minimumFontSizeReachesNestedWebViews() {
        let root = UIView()
        let container = UIView()
        let webView = WKWebView(frame: .zero)
        container.addSubview(webView)
        root.addSubview(container)

        ReaderReadingFocusScript.applyMinimumFontSize(12, under: root)
        #expect(webView.configuration.preferences.minimumFontSize == 12)

        ReaderReadingFocusScript.applyMinimumFontSize(0, under: root)
        #expect(webView.configuration.preferences.minimumFontSize == 0)
    }
}
