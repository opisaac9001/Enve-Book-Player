#if os(iOS)
import Foundation
import Observation
import SwiftUI

@MainActor
@Observable
final class ReaderEnvironmentController {
    private static let settingsKey = "reader.environment.settings.v1"
    private static let stateKeyPrefix = "reader.environment.state.v1."

    private(set) var settings: ReaderEnvironmentSettings
    private(set) var state: ReaderEnvironmentState

    private let defaults: UserDefaults
    private let stateKey: String
    private let readAppearance: () -> ClassicReaderAppearance
    private let writeAppearance: (ClassicReaderAppearance) -> Void
    private let applyToolbar: (ReaderEnvironment.ToolbarPreset?) -> Void
    private let focusEnvironment: () -> ReaderEnvironment?

    init(
        defaults: UserDefaults,
        bookID: String,
        readAppearance: @escaping () -> ClassicReaderAppearance,
        writeAppearance: @escaping (ClassicReaderAppearance) -> Void,
        applyToolbar: @escaping (ReaderEnvironment.ToolbarPreset?) -> Void,
        focusEnvironment: @escaping () -> ReaderEnvironment? = { ReaderEnvironmentFocusSignal.current() }
    ) {
        self.defaults = defaults
        stateKey = Self.stateKeyPrefix + bookID
        self.readAppearance = readAppearance
        self.writeAppearance = writeAppearance
        self.applyToolbar = applyToolbar
        self.focusEnvironment = focusEnvironment
        settings = defaults.data(forKey: Self.settingsKey)
            .flatMap { try? JSONDecoder().decode(ReaderEnvironmentSettings.self, from: $0) } ?? ReaderEnvironmentSettings()
        state = defaults.data(forKey: stateKey)
            .flatMap { try? JSONDecoder().decode(ReaderEnvironmentState.self, from: $0) } ?? ReaderEnvironmentState()
    }

    func restoreToolbar() {
        applyToolbar(state.active?.toolbarPreset)
    }

    var activeEnvironment: ReaderEnvironment? { state.active }

    var isFocusFilterActive: Bool { settings.followsFocus && focusEnvironment() != nil }

    func select(_ environment: ReaderEnvironment?) {
        commit(ReaderEnvironmentTransition.switching(to: environment, from: state, current: readAppearance()))
    }

    func updateSettings(_ change: (inout ReaderEnvironmentSettings) -> Void, now: Date = .now, systemColorScheme: ColorScheme) {
        var updated = settings
        change(&updated)
        guard updated != settings else { return }
        settings = updated
        if let data = try? JSONEncoder().encode(updated) {
            defaults.set(data, forKey: Self.settingsKey)
        }
        // A changed rule is a fresh decision, even if it yields the same environment as before.
        state.lastDecision = nil
        evaluate(now: now, systemColorScheme: systemColorScheme)
    }

    func evaluate(now: Date = .now, calendar: Calendar = .current, systemColorScheme: ColorScheme) {
        let decision = settings.decision(
            at: now,
            calendar: calendar,
            systemColorScheme: systemColorScheme,
            focusEnvironment: focusEnvironment()
        )
        guard let outcome = ReaderEnvironmentTransition.automatic(decision: decision, from: state, current: readAppearance())
        else { return }
        commit(outcome)
    }

    func nextTransition(after date: Date = .now, calendar: Calendar = .current) -> Date? {
        settings.nextTransition(after: date, calendar: calendar)
    }

    private func commit(_ outcome: ReaderEnvironmentTransition.Outcome) {
        let previousPreset = state.active?.toolbarPreset
        if outcome.appearance != readAppearance() {
            writeAppearance(outcome.appearance)
        }
        let nextPreset = outcome.state.active?.toolbarPreset
        if nextPreset != previousPreset {
            applyToolbar(nextPreset)
        }
        guard outcome.state != state else { return }
        state = outcome.state
        defaults.set(try? JSONEncoder().encode(outcome.state), forKey: stateKey)
    }
}
#endif
