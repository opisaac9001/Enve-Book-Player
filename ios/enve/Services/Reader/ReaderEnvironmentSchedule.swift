#if os(iOS)
import SwiftUI

struct ReaderEnvironmentSettings: Codable, Equatable {
    enum Mode: String, CaseIterable, Identifiable, Codable {
        case off, schedule, systemAppearance
        var id: String { rawValue }

        var label: String {
            switch self {
            case .off: "Off"
            case .schedule: "Time"
            case .systemAppearance: "Appearance"
            }
        }
    }

    static let minutesPerDay = 24 * 60

    var mode: Mode = .off
    var dayStartMinute = 7 * 60
    var nightStartMinute = 21 * 60
    var dayEnvironment: ReaderEnvironment? = .daylight
    var nightEnvironment: ReaderEnvironment? = .bedtime
    var followsFocus = false

    var isAutomated: Bool { mode != .off || followsFocus }

    func isNight(minuteOfDay minute: Int) -> Bool {
        let day = dayStartMinute, night = nightStartMinute
        if day == night { return false }
        return night > day ? (minute >= night || minute < day) : (minute >= night && minute < day)
    }

    /// An active Focus filter wins over the schedule or system appearance.
    func decision(
        at date: Date,
        calendar: Calendar,
        systemColorScheme: ColorScheme,
        focusEnvironment: ReaderEnvironment?
    ) -> ReaderEnvironment? {
        if followsFocus, let focusEnvironment { return focusEnvironment }
        switch mode {
        case .off:
            return nil
        case .schedule:
            let parts = calendar.dateComponents([.hour, .minute], from: date)
            let minute = (parts.hour ?? 0) * 60 + (parts.minute ?? 0)
            return isNight(minuteOfDay: minute) ? nightEnvironment : dayEnvironment
        case .systemAppearance:
            return systemColorScheme == .dark ? nightEnvironment : dayEnvironment
        }
    }

    func nextTransition(after date: Date, calendar: Calendar) -> Date? {
        guard mode == .schedule, dayStartMinute != nightStartMinute else { return nil }
        return [dayStartMinute, nightStartMinute]
            .compactMap { minute in
                calendar.nextDate(
                    after: date,
                    matching: DateComponents(hour: minute / 60, minute: minute % 60, second: 0),
                    matchingPolicy: .nextTime
                )
            }
            .min()
    }
}

struct ReaderEnvironmentState: Codable, Equatable {
    struct Decision: Codable, Equatable {
        var environment: ReaderEnvironment?
    }

    var active: ReaderEnvironment?
    var baseline: ClassicReaderAppearance?
    var applied: ClassicReaderAppearance?
    var activatedAutomatically = false
    var lastDecision: Decision?
}

enum ReaderEnvironmentTransition {
    struct Outcome: Equatable {
        var appearance: ClassicReaderAppearance
        var state: ReaderEnvironmentState
    }

    /// Restores the previous environment's fields to the baseline (keeping manual edits), then derives the target from that result.
    static func switching(
        to target: ReaderEnvironment?,
        from state: ReaderEnvironmentState,
        current: ClassicReaderAppearance,
        automatic: Bool = false
    ) -> Outcome {
        var next = state
        if target == state.active {
            next.activatedAutomatically = target != nil && (automatic || state.activatedAutomatically)
            return Outcome(appearance: current, state: next)
        }
        var look = current
        if let active = state.active, let baseline = state.baseline, let applied = state.applied {
            for field in active.fields {
                field.restore(&look, baseline, applied)
            }
        }
        next.active = target
        next.activatedAutomatically = target != nil && automatic
        guard let target else {
            next.baseline = nil
            next.applied = nil
            return Outcome(appearance: look, state: next)
        }
        let applied = target.apply(to: look)
        next.baseline = look
        next.applied = applied
        return Outcome(appearance: applied, state: next)
    }

    /// Acts only when the automatic decision changes, so a manual pick holds until the next schedule boundary.
    static func automatic(
        decision: ReaderEnvironment?,
        from state: ReaderEnvironmentState,
        current: ClassicReaderAppearance
    ) -> Outcome? {
        let wrapped = ReaderEnvironmentState.Decision(environment: decision)
        guard state.lastDecision != wrapped else { return nil }
        var recorded = state
        recorded.lastDecision = wrapped
        guard decision != nil || state.activatedAutomatically else {
            return Outcome(appearance: current, state: recorded)
        }
        return switching(to: decision, from: recorded, current: current, automatic: true)
    }
}
#endif
