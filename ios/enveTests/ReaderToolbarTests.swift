#if os(iOS)
import Foundation
import Testing
@testable import enve

@MainActor
struct ReaderToolbarTests {
    @Test func tapZonesFollowBookDirectionAndHand() {
        var layout = ReaderToolbarOptions.Layout()
        #expect(layout.action(at: 0.08, reversed: false) == .previous)
        #expect(layout.action(at: 0.08, reversed: true) == .next)
        #expect(layout.action(at: 0.5, reversed: true) == .tools)
        #expect(layout.action(at: 0.25, reversed: false) == .tools)
        layout.reach(.left)
        #expect(layout.action(at: 0.25, reversed: false) == .next)
        #expect(layout.action(at: 0.25, reversed: true) == .next)
        layout.reach(.right)
        #expect(layout.action(at: 0.80, reversed: true) == .next)
    }

    @Test func customOrderAndIndicatorsAreRestoredAfterAnEnvironmentSwitch() throws {
        let suite = "Toolbar.\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        var options = ReaderToolbarOptions()
        options.layout.order = [.search, .contents, .librarian, .appearance]
        options.layout.indicator = .chapter
        options.layout.opacity = 0.74
        options.layout.minimalProgress = true
        options.layout.hidden = [.librarian]
        defaults.set(options.rawValue, forKey: ReaderToolbarOptions.key)
        func current() -> ReaderToolbarOptions? {
            defaults.string(forKey: ReaderToolbarOptions.key).flatMap(ReaderToolbarOptions.init(rawValue:))
        }
        ReaderToolbarOptions.apply(.focus, defaults: defaults)
        #expect(current()?.layout.quiet == true)
        ReaderToolbarOptions.apply(.oneHanded, defaults: defaults)
        #expect(current()?.layout.quiet == false)
        #expect(current()?.layout.hand == .right)
        ReaderToolbarOptions.apply(.restore, defaults: defaults)
        #expect(current() == options)
        #expect(current()?.rawValue == options.rawValue)
        #expect(current()?.layout.orderedTools.first == .search)
    }

    @Test func environmentKeepsManualChangesAndDecodesPartialSettings() throws {
        let suite = "ManualToolbar.\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set(#"{"minimalProgress":true,"indicator":"Clock"}"#, forKey: ReaderToolbarOptions.key)
        ReaderToolbarOptions.apply(.oneHanded, defaults: defaults)
        let encoded = try #require(defaults.string(forKey: ReaderToolbarOptions.key))
        var options = try #require(ReaderToolbarOptions(rawValue: encoded))
        options.layout.indicator = .battery
        options.layout.edgeWidth = 0.22
        defaults.set(options.rawValue, forKey: ReaderToolbarOptions.key)
        ReaderToolbarOptions.apply(.restore, defaults: defaults)
        let restored = try #require(defaults.string(forKey: ReaderToolbarOptions.key))
        let layout = try #require(ReaderToolbarOptions(rawValue: restored)?.layout)
        #expect(layout.indicator == .battery)
        #expect(layout.edgeWidth == 0.22)
        #expect(layout.hand == .automatic)
        #expect(layout.minimalProgress)
    }

    @Test func corruptedZonesCannotHideTools() {
        var options = ReaderToolbarOptions()
        options.layout.center = .next
        #expect(ReaderToolbarOptions(rawValue: options.rawValue) == nil)
    }

    @Test func controlsDoNotRepaginateEPUB() {
        var appearance = ClassicReaderAppearance()
        func layout() -> ReaderLayoutState {
            ReaderLayoutState(appearance, preferences: appearance.readiumPreferences)
        }
        let initial = layout()
        appearance.pageTurnAnimation = .curl
        appearance.brightness = 0.6
        appearance.volumeButtonsTurnPages = true
        appearance.tapEdgesTurnPages = false
        appearance.restReminderMinutes = 30
        appearance.readingRuler.isEnabled = true
        #expect(layout() == initial)
        appearance.startChaptersOnSpread = true
        #expect(layout() != initial)
        appearance.startChaptersOnSpread = false
        appearance.fontSize += 0.1
        #expect(layout() != initial)
        appearance.fontSize = 1
        appearance.studio.typography.dropCapLines = 4
        appearance.minimumFontSize = 13
        #expect(layout() != initial)
    }
}
#endif
