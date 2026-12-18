import Foundation
import SwiftUI
import Testing

@testable import enve

@MainActor
struct ReaderEnvironmentTests {
    private var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "America/Los_Angeles")!
        return calendar
    }

    private func date(hour: Int, minute: Int = 0) -> Date {
        calendar.date(from: DateComponents(year: 2026, month: 12, day: 15, hour: hour, minute: minute))!
    }

    private func scheduled(day: Int = 7 * 60, night: Int = 21 * 60) -> ReaderEnvironmentSettings {
        var settings = ReaderEnvironmentSettings()
        settings.mode = .schedule
        settings.dayStartMinute = day
        settings.nightStartMinute = night
        return settings
    }

    @Test func nightWindowWrapsMidnight() {
        let settings = scheduled()
        #expect(settings.isNight(minuteOfDay: 21 * 60))
        #expect(settings.isNight(minuteOfDay: 2 * 60))
        #expect(!settings.isNight(minuteOfDay: 7 * 60))
        #expect(!settings.isNight(minuteOfDay: 12 * 60))
    }

    @Test func nightWindowWithinOneDay() {
        let settings = scheduled(day: 9 * 60, night: 60)
        #expect(settings.isNight(minuteOfDay: 60))
        #expect(settings.isNight(minuteOfDay: 8 * 60 + 59))
        #expect(!settings.isNight(minuteOfDay: 9 * 60))
        #expect(!settings.isNight(minuteOfDay: 30))
    }

    @Test func equalBoundariesNeverNight() {
        let settings = scheduled(day: 8 * 60, night: 8 * 60)
        #expect(!settings.isNight(minuteOfDay: 23 * 60))
        #expect(settings.nextTransition(after: date(hour: 12), calendar: calendar) == nil)
    }

    @Test func scheduleDecisionUsesDayAndNightEnvironments() {
        let settings = scheduled()
        #expect(settings.decision(at: date(hour: 22), calendar: calendar, systemColorScheme: .light, focusEnvironment: nil) == .bedtime)
        #expect(settings.decision(at: date(hour: 10), calendar: calendar, systemColorScheme: .dark, focusEnvironment: nil) == .daylight)
    }

    @Test func systemAppearanceDecision() {
        var settings = ReaderEnvironmentSettings()
        settings.mode = .systemAppearance
        settings.nightEnvironment = .oled
        #expect(settings.decision(at: date(hour: 10), calendar: calendar, systemColorScheme: .dark, focusEnvironment: nil) == .oled)
        #expect(settings.decision(at: date(hour: 22), calendar: calendar, systemColorScheme: .light, focusEnvironment: nil) == .daylight)
    }

    @Test func focusFilterOverridesScheduleOnlyWhenFollowed() {
        var settings = scheduled()
        #expect(settings.decision(at: date(hour: 22), calendar: calendar, systemColorScheme: .light, focusEnvironment: .study) == .bedtime)
        settings.followsFocus = true
        #expect(settings.decision(at: date(hour: 22), calendar: calendar, systemColorScheme: .light, focusEnvironment: .study) == .study)
        settings.mode = .off
        #expect(settings.decision(at: date(hour: 22), calendar: calendar, systemColorScheme: .light, focusEnvironment: nil) == nil)
    }

    @Test func nextTransitionPicksNearestBoundary() {
        let settings = scheduled()
        #expect(settings.nextTransition(after: date(hour: 12), calendar: calendar) == date(hour: 21))
        let tomorrowMorning = calendar.date(byAdding: .day, value: 1, to: date(hour: 7))
        #expect(settings.nextTransition(after: date(hour: 22), calendar: calendar) == tomorrowMorning)
        var off = settings
        off.mode = .systemAppearance
        #expect(off.nextTransition(after: date(hour: 12), calendar: calendar) == nil)
    }

    @Test func applyingAndClearingRestoresBaseline() {
        var base = ClassicReaderAppearance()
        base.theme = .sepia
        base.brightness = 0.9
        let on = ReaderEnvironmentTransition.switching(to: .bedtime, from: ReaderEnvironmentState(), current: base)
        #expect(on.appearance.theme == .midnight)
        #expect(on.appearance.brightness == 0.65)
        #expect(on.state.active == .bedtime)

        let off = ReaderEnvironmentTransition.switching(to: nil, from: on.state, current: on.appearance)
        #expect(off.appearance == base)
        #expect(off.state.active == nil)
        #expect(off.state.baseline == nil)
    }

    @Test func manualEditsSurviveRestoration() {
        let base = ClassicReaderAppearance()
        let on = ReaderEnvironmentTransition.switching(to: .bedtime, from: ReaderEnvironmentState(), current: base)
        var edited = on.appearance
        edited.brightness = 0.4
        edited.fontSize = 1.3

        let off = ReaderEnvironmentTransition.switching(to: nil, from: on.state, current: edited)
        #expect(off.appearance.brightness == 0.4)
        #expect(off.appearance.fontSize == 1.3)
        #expect(off.appearance.theme == base.theme)
        #expect(off.appearance.darkImageFilter == base.darkImageFilter)
    }

    @Test func switchingEnvironmentsDoesNotCompound() {
        var base = ClassicReaderAppearance()
        base.fontSize = 1.0
        let comfort = ReaderEnvironmentTransition.switching(to: .comfort, from: ReaderEnvironmentState(), current: base)
        #expect(comfort.appearance.fontSize == 1.15)
        let eink = ReaderEnvironmentTransition.switching(to: .eink, from: comfort.state, current: comfort.appearance)
        #expect(eink.appearance.fontSize == 1.0)
        #expect(eink.appearance.theme == .eink)
        #expect(eink.state.baseline == base)
    }

    @Test func automaticTransitionsAreEdgeTriggered() {
        let base = ClassicReaderAppearance()
        let night = ReaderEnvironmentTransition.automatic(decision: .bedtime, from: ReaderEnvironmentState(), current: base)!
        #expect(night.state.active == .bedtime)
        #expect(night.state.activatedAutomatically)

        let manual = ReaderEnvironmentTransition.switching(to: .study, from: night.state, current: night.appearance)
        #expect(!manual.state.activatedAutomatically)
        #expect(ReaderEnvironmentTransition.automatic(decision: .bedtime, from: manual.state, current: manual.appearance) == nil)

        let morning = ReaderEnvironmentTransition.automatic(decision: .daylight, from: manual.state, current: manual.appearance)!
        #expect(morning.state.active == .daylight)
    }

    @Test func clearingAutomationKeepsManualChoice() {
        let base = ClassicReaderAppearance()
        let manual = ReaderEnvironmentTransition.switching(to: .focus, from: ReaderEnvironmentState(), current: base)
        let cleared = ReaderEnvironmentTransition.automatic(decision: nil, from: manual.state, current: manual.appearance)!
        #expect(cleared.state.active == .focus)
        #expect(cleared.appearance == manual.appearance)

        let automatic = ReaderEnvironmentTransition.automatic(decision: .oled, from: ReaderEnvironmentState(), current: base)!
        let disabled = ReaderEnvironmentTransition.automatic(decision: nil, from: automatic.state, current: automatic.appearance)!
        #expect(disabled.state.active == nil)
        #expect(disabled.appearance == base)
    }

    @Test func controllerPersistsStateAndDrivesToolbar() throws {
        let suite = "ReaderEnvironmentTests.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }

        var appearance = ClassicReaderAppearance()
        var toolbar: [ReaderEnvironment.ToolbarPreset?] = []
        func makeController() -> ReaderEnvironmentController {
            ReaderEnvironmentController(
                defaults: defaults,
                bookID: "book",
                readAppearance: { appearance },
                writeAppearance: { appearance = $0 },
                applyToolbar: { toolbar.append($0) },
                focusEnvironment: { nil }
            )
        }

        let controller = makeController()
        controller.select(.oneHanded)
        controller.select(.study)
        controller.select(.bedtime)
        #expect(toolbar == [.oneHanded, .study, nil])
        #expect(appearance.theme == .midnight)

        let reopened = makeController()
        #expect(reopened.activeEnvironment == .bedtime)

        reopened.updateSettings({ $0.mode = .systemAppearance }, now: date(hour: 12), systemColorScheme: .light)
        #expect(reopened.activeEnvironment == .daylight)
        #expect(makeController().settings.mode == .systemAppearance)

        reopened.updateSettings({ $0.mode = .off }, systemColorScheme: .light)
        #expect(reopened.activeEnvironment == nil)
        #expect(appearance == ClassicReaderAppearance())
    }
}
