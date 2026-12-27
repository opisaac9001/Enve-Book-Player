import Foundation
@preconcurrency import ReadiumNavigator
import SwiftUI
import Testing

@testable import enve

struct ClassicReaderAppearanceTests {
    @Test func pagedColumnsSurviveScrollingAndRelaunch() throws {
        var appearance = try JSONDecoder().decode(ClassicReaderAppearance.self, from: Data("{}".utf8))
        #expect(appearance.columnMode == .auto)
        for mode in ReaderColumnOption.allCases {
            appearance.columnMode = mode
            appearance.scrollEnabled = true
            #expect(appearance.readiumPreferences.columnCount == nil)
            var restored = try JSONDecoder().decode(ClassicReaderAppearance.self, from: JSONEncoder().encode(appearance))
            restored.scrollEnabled = false
            #expect(restored.readiumPreferences.columnCount == mode.readiumValue)
        }
    }

    @Test func hyphenationDefaultsAndRoundTripsAcrossEngines() throws {
        let legacy = try JSONDecoder().decode(ClassicReaderAppearance.self, from: Data("{}".utf8))
        #expect(legacy.hyphenation)
        var appearance = legacy
        appearance.hyphenation = false
        let restored = try JSONDecoder().decode(ClassicReaderAppearance.self, from: JSONEncoder().encode(appearance))
        #expect(!restored.hyphenation)
        #expect(restored.readiumPreferences.hyphens == false)
        let foliate = try FoliateReaderPreferences(appearance: restored)
        #expect(foliate.jsonObject["hyphenation"] as? Bool == false)
    }

    @Test func paragraphIndentRoundTripsAndMapsToReadium() throws {
        var appearance = ClassicReaderAppearance()
        appearance.paragraphIndent = 1.25

        let data = try JSONEncoder().encode(appearance)
        let decoded = try JSONDecoder().decode(ClassicReaderAppearance.self, from: data)

        #expect(decoded.paragraphIndent == 1.25)
        #expect(decoded.readiumPreferences.paragraphIndent == 1.25)
    }

    @Test func paragraphIndentDefaultsAndClampsStoredValues() throws {
        let missing = try JSONDecoder().decode(
            ClassicReaderAppearance.self,
            from: Data("{}".utf8)
        )
        let excessive = try JSONDecoder().decode(
            ClassicReaderAppearance.self,
            from: Data(#"{"paragraphIndent":9}"#.utf8)
        )

        #expect(missing.paragraphIndent == 0)
        #expect(missing.readiumPreferences.paragraphIndent == 0)
        #expect(excessive.paragraphIndent == 3)
    }

    @Test func automaticThemeSettingsDefaultWithoutResettingOlderPreferences() throws {
        let decoded = try JSONDecoder().decode(
            ClassicReaderAppearance.self,
            from: Data(#"{"theme":"sepia","fontSize":1.4}"#.utf8)
        )

        #expect(decoded.theme == .sepia)
        #expect(decoded.fontSize == 1.4)
        #expect(decoded.themeMode == .fixed)
        #expect(decoded.lightTheme == .paper)
        #expect(decoded.darkTheme == .midnight)
    }

    @Test func automaticThemeRoundTripsAndResolvesForBothColorSchemes() throws {
        var appearance = ClassicReaderAppearance()
        appearance.themeMode = .automatic
        appearance.lightTheme = .sepia
        appearance.darkTheme = .midnight

        let data = try JSONEncoder().encode(appearance)
        let decoded = try JSONDecoder().decode(ClassicReaderAppearance.self, from: data)

        #expect(decoded.themeMode == .automatic)
        #expect(decoded.resolved(for: .light).theme == .sepia)
        #expect(decoded.resolved(for: .dark).theme == .midnight)
        #expect(decoded.theme == .midnight)
    }

    @Test func nextSeriesPromptPlacementDefaultsAndRoundTrips() throws {
        let missing = try JSONDecoder().decode(
            ClassicReaderAppearance.self,
            from: Data("{}".utf8)
        )
        var appearance = ClassicReaderAppearance()
        appearance.nextSeriesPromptPlacement = .top

        let data = try JSONEncoder().encode(appearance)
        let decoded = try JSONDecoder().decode(ClassicReaderAppearance.self, from: data)

        #expect(missing.nextSeriesPromptPlacement == .bottom)
        #expect(decoded.nextSeriesPromptPlacement == .top)
    }

    @Test func restReminderDefaultsOnAtSixtyMinutesAndRoundTrips() throws {
        let missing = try JSONDecoder().decode(ClassicReaderAppearance.self, from: Data("{}".utf8))
        var appearance = ClassicReaderAppearance()
        appearance.restReminderEnabled = false
        appearance.restReminderMinutes = 35
        appearance.restReminderIntroShown = true

        let data = try JSONEncoder().encode(appearance)
        let decoded = try JSONDecoder().decode(ClassicReaderAppearance.self, from: data)

        #expect(missing.restReminderEnabled)
        #expect(missing.restReminderMinutes == 60)
        #expect(!missing.restReminderIntroShown)
        #expect(!decoded.restReminderEnabled)
        #expect(decoded.restReminderMinutes == 35)
        #expect(decoded.restReminderIntroShown)
    }
}
