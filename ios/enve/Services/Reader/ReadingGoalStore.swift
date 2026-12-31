import Foundation
#if os(iOS)
import UserNotifications
#endif

struct ReadingGoalDay: Equatable, Sendable {
    enum State: Sendable { case met, rest, missed, pending, inactive, future, paused, skipped }
    let date: Date
    let state: State
}

enum ReadingGoalPeriod: String, CaseIterable, Sendable {
    case day, week, month
}

enum ReadingGoalActivity: String, CaseIterable, Sendable {
    case reading, listening, combined
}

struct ReadingGoalTarget: Equatable, Sendable {
    let period: ReadingGoalPeriod
    let minutes: Int
    let activity: ReadingGoalActivity
}

struct ReadingGoalReminder: Equatable, Sendable {
    let dayKey: String
    let fireDate: Date
    let body: String
}

struct ReadingGoalBreakdown: Equatable, Sendable {
    let readingSeconds: TimeInterval
    let listeningSeconds: TimeInterval
    let sharedSeconds: TimeInterval
}

struct ReadingGoalLedger: Equatable, Sendable {
    var reading: [String: TimeInterval] = [:]
    var listening: [String: TimeInterval] = [:]
    var overlap: [String: TimeInterval] = [:]

    var dayKeys: Set<String> { Set(reading.keys).union(listening.keys) }

    func seconds(on key: String, for activity: ReadingGoalActivity) -> TimeInterval {
        let read = Self.clean(reading[key]), listened = Self.clean(listening[key])
        switch activity {
        case .reading: return read
        case .listening: return listened
        case .combined: return read + listened - sharedSeconds(on: key)
        }
    }

    func sharedSeconds(on key: String) -> TimeInterval {
        min(Self.clean(overlap[key]), Self.clean(reading[key]), Self.clean(listening[key]))
    }

    // History sessions carry wall-clock spans; the per-day cap in sharedSeconds keeps paused spans from over-crediting.
    static func overlap(reading: [HistorySession], listening: [HistorySession], calendar: Calendar) -> [String: TimeInterval] {
        var local = Calendar(identifier: .gregorian)
        local.timeZone = calendar.timeZone
        let read = merged(reading), heard = merged(listening)
        var result: [String: TimeInterval] = [:]
        var i = 0, j = 0
        while i < read.count && j < heard.count {
            var cursor = max(read[i].start, heard[j].start)
            let end = min(read[i].end, heard[j].end)
            while cursor < end {
                let dayEnd = local.date(byAdding: .day, value: 1, to: local.startOfDay(for: cursor))!
                let pieceEnd = min(end, dayEnd)
                result[ReadingGoalStore.dayKey(for: cursor, calendar: local), default: 0] += pieceEnd.timeIntervalSince(cursor)
                cursor = pieceEnd
            }
            if read[i].end < heard[j].end { i += 1 } else { j += 1 }
        }
        return result
    }

    private static func merged(_ sessions: [HistorySession]) -> [DateInterval] {
        let spans = sessions
            .filter { $0.durationSeconds > 0 && $0.endTime > $0.startTime }
            .map { DateInterval(start: $0.startTime, end: $0.endTime) }
            .sorted { $0.start < $1.start }
        var result: [DateInterval] = []
        for span in spans {
            if let last = result.last, span.start <= last.end {
                result[result.count - 1] = DateInterval(start: last.start, end: max(last.end, span.end))
            } else {
                result.append(span)
            }
        }
        return result
    }

    private static func clean(_ value: TimeInterval?) -> TimeInterval {
        guard let value, value.isFinite, value > 0 else { return 0 }
        return value
    }
}

struct ReadingGoalProgress: Equatable, Sendable {
    let targetMinutes: Int
    let secondsRead: TimeInterval
    let streak: Int
    let week: [ReadingGoalDay]
    let weekSeconds: TimeInterval
    let monthSeconds: TimeInterval
    let yearSeconds: TimeInterval
    var period: ReadingGoalPeriod = .day
    var activity: ReadingGoalActivity = .reading
    var breakdown = ReadingGoalBreakdown(readingSeconds: 0, listeningSeconds: 0, sharedSeconds: 0)
    var remainingActiveDays = 0
    var isPausedToday = false

    var completedMinutes: Int { Int(secondsRead / 60) }
    var remainingMinutes: Int { Int(ceil(max(0, Double(targetMinutes) * 60 - secondsRead) / 60)) }
    var fraction: Double { min(1, secondsRead / (Double(targetMinutes) * 60)) }
    var isComplete: Bool { secondsRead >= Double(targetMinutes) * 60 }
}

@MainActor
@Observable
final class ReadingGoalStore {
    static let minuteRange = 1...240
    static let suggestedMinutes = 20
    static let allWeekdays: Set<Int> = Set(1...7)
    private static let minutesKey = "readingGoal.dailyMinutes"
    private static let changesKey = "readingGoal.changes"
    private static let periodKey = "readingGoal.period"
    private static let periodMinutesKey = "readingGoal.periodMinutes"
    private static let periodStartKey = "readingGoal.periodStart"
    private static let activityKey = "readingGoal.activity"
    private static let weekdayChangesKey = "readingGoal.weekdayChanges"
    private static let pausesKey = "readingGoal.pauses"
    private static let reminderKey = "readingGoal.reminderMinute"
    private static let namespaceKey = "readingGoal.reminderNamespace"
    private static let secondaryKey = "readingGoal.secondary"
    private static let secondaryChangesKey = "readingGoal.secondaryChanges"
    private static let reminderHorizonDays = 14

    private struct Plan {
        let target: Int
        let period: ReadingGoalPeriod
        let activity: ReadingGoalActivity
        let changes: [String: Int]
        let startKey: String?
    }

    private var changes: [String: Int]
    private var weekdayChanges: [String: Int]
    private var pauses: [String: String]
    private var goalStartKey: String?
    private var secondaryChanges: [String: Int]
    private var secondaryStartKey: String?
    private let defaults: UserDefaults
    private(set) var dailyMinutes: Int?
    private(set) var period: ReadingGoalPeriod
    private(set) var periodMinutes: Int?
    private(set) var activity: ReadingGoalActivity
    private(set) var activeWeekdays: Set<Int>
    private(set) var reminderMinute: Int?
    private(set) var secondaryGoal: ReadingGoalTarget?

    init(defaults: UserDefaults) {
        self.defaults = defaults
        changes = defaults.dictionary(forKey: Self.changesKey) as? [String: Int] ?? [:]
        let weekdayChanges = defaults.dictionary(forKey: Self.weekdayChangesKey) as? [String: Int] ?? [:]
        self.weekdayChanges = weekdayChanges
        pauses = defaults.dictionary(forKey: Self.pausesKey) as? [String: String] ?? [:]
        goalStartKey = defaults.string(forKey: Self.periodStartKey)
        let stored = defaults.integer(forKey: Self.minutesKey)
        dailyMinutes = Self.minuteRange.contains(stored) ? stored : nil
        let storedPeriod = defaults.string(forKey: Self.periodKey).flatMap(ReadingGoalPeriod.init(rawValue:)) ?? .day
        let storedPeriodMinutes = defaults.integer(forKey: Self.periodMinutesKey)
        if storedPeriod != .day, Self.goalMinuteRange(for: storedPeriod).contains(storedPeriodMinutes) {
            period = storedPeriod
            periodMinutes = storedPeriodMinutes
        } else {
            period = .day
            periodMinutes = nil
        }
        activity = defaults.string(forKey: Self.activityKey).flatMap(ReadingGoalActivity.init(rawValue:)) ?? .reading
        let latestMask = weekdayChanges.max { $0.key < $1.key }?.value ?? 127
        activeWeekdays = Self.weekdays(fromMask: latestMask)
        reminderMinute = (defaults.object(forKey: Self.reminderKey) as? Int).flatMap { (0..<1440).contains($0) ? $0 : nil }
        secondaryChanges = defaults.dictionary(forKey: Self.secondaryChangesKey) as? [String: Int] ?? [:]
        let secondary = defaults.dictionary(forKey: Self.secondaryKey)
        if let secondary,
           let period = (secondary["period"] as? String).flatMap(ReadingGoalPeriod.init(rawValue:)),
           let minutes = secondary["minutes"] as? Int, Self.goalMinuteRange(for: period).contains(minutes),
           let activity = (secondary["activity"] as? String).flatMap(ReadingGoalActivity.init(rawValue:)) {
            secondaryGoal = ReadingGoalTarget(period: period, minutes: minutes, activity: activity)
            secondaryStartKey = secondary["start"] as? String
        } else {
            secondaryGoal = nil
            secondaryStartKey = nil
        }
        if changes.isEmpty, let dailyMinutes {
            setDailyMinutes(dailyMinutes)
        }
    }

    var targetMinutes: Int? { period == .day ? dailyMinutes : periodMinutes }

    static func goalMinuteRange(for period: ReadingGoalPeriod) -> ClosedRange<Int> {
        switch period {
        case .day: minuteRange
        case .week: 10...3000
        case .month: 30...12000
        }
    }

    static func suggestedGoalMinutes(for period: ReadingGoalPeriod) -> Int {
        switch period {
        case .day: suggestedMinutes
        case .week: 150
        case .month: 600
        }
    }

    func setDailyMinutes(_ minutes: Int?, on date: Date = .now, calendar: Calendar = .current) {
        if let minutes {
            precondition(Self.minuteRange.contains(minutes))
            defaults.set(minutes, forKey: Self.minutesKey)
            clearPeriodGoal()
        } else {
            defaults.removeObject(forKey: Self.minutesKey)
        }
        dailyMinutes = minutes
        changes[Self.dayKey(for: date, calendar: calendar)] = minutes ?? 0
        defaults.set(changes, forKey: Self.changesKey)
    }

    func setGoal(period: ReadingGoalPeriod, minutes: Int?, on date: Date = .now, calendar: Calendar = .current) {
        guard let minutes else {
            setDailyMinutes(nil, on: date, calendar: calendar)
            clearPeriodGoal()
            return
        }
        if period == .day {
            setDailyMinutes(minutes, on: date, calendar: calendar)
            return
        }
        precondition(Self.goalMinuteRange(for: period).contains(minutes))
        if dailyMinutes != nil { setDailyMinutes(nil, on: date, calendar: calendar) }
        if self.period != period || goalStartKey == nil {
            goalStartKey = Self.dayKey(for: date, calendar: calendar)
            defaults.set(goalStartKey, forKey: Self.periodStartKey)
        }
        self.period = period
        periodMinutes = minutes
        defaults.set(period.rawValue, forKey: Self.periodKey)
        defaults.set(minutes, forKey: Self.periodMinutesKey)
    }

    func setActivity(_ activity: ReadingGoalActivity) {
        self.activity = activity
        defaults.set(activity.rawValue, forKey: Self.activityKey)
    }

    func setSecondaryGoal(_ goal: ReadingGoalTarget?, on date: Date = .now, calendar: Calendar = .current) {
        let key = Self.dayKey(for: date, calendar: calendar)
        if let goal {
            precondition(Self.goalMinuteRange(for: goal.period).contains(goal.minutes))
            if secondaryGoal?.period != goal.period || secondaryStartKey == nil { secondaryStartKey = key }
            defaults.set(
                ["period": goal.period.rawValue, "minutes": goal.minutes, "activity": goal.activity.rawValue, "start": secondaryStartKey ?? key],
                forKey: Self.secondaryKey
            )
        } else {
            secondaryStartKey = nil
            defaults.removeObject(forKey: Self.secondaryKey)
        }
        secondaryGoal = goal
        secondaryChanges[key] = goal.map { $0.period == .day ? $0.minutes : 0 } ?? 0
        defaults.set(secondaryChanges, forKey: Self.secondaryChangesKey)
    }

    /// Turning off the first goal keeps the second one running, with its history, as the only goal.
    func turnOffPrimaryGoal(on date: Date = .now, calendar: Calendar = .current) {
        guard let next = secondaryGoal else {
            setGoal(period: period, minutes: nil, on: date, calendar: calendar)
            return
        }
        let startKey = secondaryStartKey
        let history = secondaryChanges
        setGoal(period: next.period, minutes: next.minutes, on: date, calendar: calendar)
        setActivity(next.activity)
        if next.period == .day {
            let todayKey = Self.dayKey(for: date, calendar: calendar)
            changes = history.filter { $0.key < todayKey }
            changes[todayKey] = next.minutes
            defaults.set(changes, forKey: Self.changesKey)
        } else if let startKey {
            goalStartKey = startKey
            defaults.set(startKey, forKey: Self.periodStartKey)
        }
        secondaryGoal = nil
        secondaryStartKey = nil
        secondaryChanges = [:]
        defaults.removeObject(forKey: Self.secondaryKey)
        defaults.removeObject(forKey: Self.secondaryChangesKey)
    }

    func setActiveWeekdays(_ weekdays: Set<Int>, on date: Date = .now, calendar: Calendar = .current) {
        precondition(!weekdays.isEmpty && weekdays.isSubset(of: Self.allWeekdays))
        activeWeekdays = weekdays
        weekdayChanges[Self.dayKey(for: date, calendar: calendar)] = Self.mask(for: weekdays)
        defaults.set(weekdayChanges, forKey: Self.weekdayChangesKey)
    }

    func pause(days: Int, from date: Date = .now, calendar: Calendar = .current) {
        precondition(days > 0)
        let local = Self.ledgerCalendar(calendar)
        let start = local.startOfDay(for: date)
        resume(on: start, calendar: local)
        let end = local.date(byAdding: .day, value: days - 1, to: start)!
        pauses[Self.dayKey(for: start, calendar: local)] = Self.dayKey(for: end, calendar: local)
        defaults.set(pauses, forKey: Self.pausesKey)
    }

    func resume(on date: Date = .now, calendar: Calendar = .current) {
        let local = Self.ledgerCalendar(calendar)
        let today = local.startOfDay(for: date)
        let todayKey = Self.dayKey(for: today, calendar: local)
        let yesterdayKey = Self.dayKey(for: local.date(byAdding: .day, value: -1, to: today)!, calendar: local)
        for (start, end) in pauses where end >= todayKey {
            pauses[start] = start >= todayKey ? nil : yesterdayKey
        }
        defaults.set(pauses, forKey: Self.pausesKey)
    }

    func pausedThrough(on date: Date = .now, calendar: Calendar = .current) -> Date? {
        let local = Self.ledgerCalendar(calendar)
        let key = Self.dayKey(for: date, calendar: local)
        return pauses.first { $0.key <= key && key <= $0.value }.flatMap { Self.date(fromKey: $0.value, calendar: local) }
    }

    func progress(dailySeconds: [String: TimeInterval], on date: Date = .now, calendar: Calendar = .current) -> ReadingGoalProgress? {
        primaryPlan(counting: .reading).map { progress(ledger: ReadingGoalLedger(reading: dailySeconds), plan: $0, on: date, calendar: calendar) }
    }

    func progress(ledger: ReadingGoalLedger, on date: Date = .now, calendar: Calendar = .current) -> ReadingGoalProgress? {
        primaryPlan(counting: activity).map { progress(ledger: ledger, plan: $0, on: date, calendar: calendar) }
    }

    func secondaryProgress(ledger: ReadingGoalLedger, on date: Date = .now, calendar: Calendar = .current) -> ReadingGoalProgress? {
        guard let goal = secondaryGoal else { return nil }
        let plan = Plan(target: goal.minutes, period: goal.period, activity: goal.activity, changes: secondaryChanges, startKey: secondaryStartKey)
        return progress(ledger: ledger, plan: plan, on: date, calendar: calendar)
    }

    private func primaryPlan(counting activity: ReadingGoalActivity) -> Plan? {
        targetMinutes.map { Plan(target: $0, period: period, activity: activity, changes: changes, startKey: goalStartKey) }
    }

    private func progress(ledger: ReadingGoalLedger, plan: Plan, on date: Date, calendar: Calendar) -> ReadingGoalProgress {
        let target = plan.target, period = plan.period, activity = plan.activity
        let local = Self.ledgerCalendar(calendar)
        let today = local.startOfDay(for: date)
        let monday = Self.periodStart(.week, containing: today, calendar: local)
        let todayKey = Self.dayKey(for: today, calendar: local)
        let mondayKey = Self.dayKey(for: monday, calendar: local)
        let month = todayKey.prefix(7)
        let year = todayKey.prefix(4)
        let counted = ledger.dayKeys
            .filter { $0 <= todayKey }
            .map { (key: $0, seconds: ledger.seconds(on: $0, for: activity)) }
            .filter { $0.seconds > 0 }
        var weekSeconds = 0.0, monthSeconds = 0.0, yearSeconds = 0.0
        for (key, value) in counted {
            if key >= mondayKey { weekSeconds += value }
            if key.hasPrefix(month) { monthSeconds += value }
            if key.hasPrefix(year) { yearSeconds += value }
        }

        let periodStart = Self.periodStart(period, containing: today, calendar: local)
        let periodEnd = Self.periodEnd(period, containing: today, calendar: local)
        let periodStartKey = Self.dayKey(for: periodStart, calendar: local)
        let periodKeys = ledger.dayKeys.filter { $0 >= periodStartKey && $0 <= todayKey }
        let breakdown = ReadingGoalBreakdown(
            readingSeconds: periodKeys.reduce(0) { $0 + ledger.seconds(on: $1, for: .reading) },
            listeningSeconds: periodKeys.reduce(0) { $0 + ledger.seconds(on: $1, for: .listening) },
            sharedSeconds: periodKeys.reduce(0) { $0 + ledger.sharedSeconds(on: $1) }
        )
        let secondsRead = periodKeys.reduce(0) { $0 + ledger.seconds(on: $1, for: activity) }

        var remainingActiveDays = 0
        var day = today
        while day < periodEnd {
            let key = Self.dayKey(for: day, calendar: local)
            if activeWeekdays.contains(local.component(.weekday, from: day)) && !isPaused(key) { remainingActiveDays += 1 }
            day = local.date(byAdding: .day, value: 1, to: day)!
        }

        let streak: Int
        let week: [ReadingGoalDay]
        if period == .day {
            (streak, week) = dailyRun(ledger: ledger, plan: plan, today: today, from: monday, count: 7, calendar: local)
        } else {
            streak = periodStreak(
                ledger: ledger, plan: plan, currentStart: periodStart,
                currentMet: secondsRead >= Double(target) * 60, calendar: local
            )
            week = activityRun(ledger: ledger, activity: activity, today: today, from: monday, count: 7, calendar: local)
        }

        return ReadingGoalProgress(
            targetMinutes: target, secondsRead: secondsRead,
            streak: streak, week: week, weekSeconds: weekSeconds, monthSeconds: monthSeconds, yearSeconds: yearSeconds,
            period: period, activity: activity, breakdown: breakdown,
            remainingActiveDays: remainingActiveDays, isPausedToday: isPaused(todayKey)
        )
    }

    func days(
        ledger: ReadingGoalLedger, from start: Date, count: Int, on date: Date = .now, calendar: Calendar = .current
    ) -> [ReadingGoalDay] {
        guard count > 0, let plan = primaryPlan(counting: activity) else { return [] }
        let local = Self.ledgerCalendar(calendar)
        let today = local.startOfDay(for: date)
        let first = local.startOfDay(for: start)
        if plan.period == .day {
            return dailyRun(ledger: ledger, plan: plan, today: today, from: first, count: count, calendar: local).1
        }
        return activityRun(ledger: ledger, activity: plan.activity, today: today, from: first, count: count, calendar: local)
    }

    private func activityRun(
        ledger: ReadingGoalLedger, activity: ReadingGoalActivity, today: Date, from start: Date, count: Int, calendar local: Calendar
    ) -> [ReadingGoalDay] {
        (0..<count).map { offset in
            let day = local.date(byAdding: .day, value: offset, to: start)!
            let key = Self.dayKey(for: day, calendar: local)
            let state: ReadingGoalDay.State
            if day > today { state = .future }
            else if ledger.seconds(on: key, for: activity) > 0 { state = .met }
            else if isPaused(key) { state = .paused }
            else if !activeWeekdays.contains(local.component(.weekday, from: day)) { state = .skipped }
            else if day == today { state = .pending }
            else { state = .inactive }
            return ReadingGoalDay(date: day, state: state)
        }
    }

    private func dailyRun(
        ledger: ReadingGoalLedger, plan: Plan, today: Date, from start: Date, count: Int, calendar local: Calendar
    ) -> (Int, [ReadingGoalDay]) {
        let activity = plan.activity, dailyMinutes = plan.target, changes = plan.changes
        let first = changes.keys.min().flatMap { Self.date(fromKey: $0, calendar: local) } ?? today
        var day = min(first, start)
        let firstKey = Self.dayKey(for: day, calendar: local)
        var target = 0, streak = 0
        var mask = weekdayChanges.filter { $0.key < firstKey }.max { $0.key < $1.key }?.value ?? 127
        var rested = false
        var week: [ReadingGoalDay] = []
        while week.count < count {
            if local.component(.weekday, from: day) == 2 { rested = false }
            let key = Self.dayKey(for: day, calendar: local)
            target = day == today ? dailyMinutes : changes[key] ?? target
            mask = day == today ? Self.mask(for: activeWeekdays) : weekdayChanges[key] ?? mask
            let seconds = ledger.seconds(on: key, for: activity)
            let state: ReadingGoalDay.State
            if day > today {
                state = .future
            } else if target == 0 {
                streak = 0
                state = .inactive
            } else if seconds >= Double(target) * 60 {
                streak += 1
                state = .met
            } else if isPaused(key) {
                state = .paused
            } else if mask & (1 << (local.component(.weekday, from: day) - 1)) == 0 {
                state = .skipped
            } else if day == today {
                state = .pending
            } else if streak > 0 && !rested {
                rested = true
                state = .rest
            } else {
                streak = 0
                state = .missed
            }
            if day >= start { week.append(ReadingGoalDay(date: day, state: state)) }
            day = local.date(byAdding: .day, value: 1, to: day)!
        }
        return (streak, week)
    }

    private func periodStreak(
        ledger: ReadingGoalLedger, plan: Plan, currentStart: Date, currentMet: Bool, calendar local: Calendar
    ) -> Int {
        let activity = plan.activity, target = plan.target, period = plan.period
        let goalStart = plan.startKey.flatMap { Self.date(fromKey: $0, calendar: local) } ?? currentStart
        var cursor = Self.periodStart(period, containing: goalStart, calendar: local)
        var streak = 0
        while cursor < currentStart {
            let next = Self.periodEnd(period, containing: cursor, calendar: local)
            let startKey = Self.dayKey(for: cursor, calendar: local)
            let endKey = Self.dayKey(for: next, calendar: local)
            let keys = ledger.dayKeys.filter { $0 >= startKey && $0 < endKey }
            let total = keys.reduce(0) { $0 + ledger.seconds(on: $1, for: activity) }
            let fullyPaused = pauses.contains { $0.key <= startKey && $0.value >= Self.dayKey(for: local.date(byAdding: .day, value: -1, to: next)!, calendar: local) }
            if total >= Double(target) * 60 {
                streak += 1
            } else if !fullyPaused {
                streak = 0
            }
            cursor = next
        }
        return currentMet ? streak + 1 : streak
    }

    private func isPaused(_ key: String) -> Bool {
        pauses.contains { $0.key <= key && key <= $0.value }
    }

    private func clearPeriodGoal() {
        period = .day
        periodMinutes = nil
        goalStartKey = nil
        defaults.removeObject(forKey: Self.periodKey)
        defaults.removeObject(forKey: Self.periodMinutesKey)
        defaults.removeObject(forKey: Self.periodStartKey)
    }

    #if os(iOS)
    func enableReminder(hour: Int, minute: Int) async -> Bool {
        let center = UNUserNotificationCenter.current()
        guard (try? await center.requestAuthorization(options: [.alert, .sound])) == true else { return false }
        reminderMinute = hour * 60 + minute
        defaults.set(reminderMinute, forKey: Self.reminderKey)
        return true
    }

    func disableReminder() async {
        reminderMinute = nil
        defaults.removeObject(forKey: Self.reminderKey)
        await reconcileReminders(ledger: ReadingGoalLedger())
    }

    func reconcileReminders(ledger: ReadingGoalLedger, now: Date = .now, calendar: Calendar = .current) async {
        let center = UNUserNotificationCenter.current()
        let prefix = "readingGoal.\(reminderNamespace())."
        let stale = await center.pendingNotificationRequests().map(\.identifier).filter { $0.hasPrefix(prefix) }
        center.removePendingNotificationRequests(withIdentifiers: stale)
        let local = Self.ledgerCalendar(calendar)
        for reminder in reminderSchedule(ledger: ledger, now: now, calendar: local) {
            let content = UNMutableNotificationContent()
            content.title = "Reading goal"
            content.body = reminder.body
            let components = local.dateComponents([.year, .month, .day, .hour, .minute], from: reminder.fireDate)
            let trigger = UNCalendarNotificationTrigger(dateMatching: components, repeats: false)
            try? await center.add(UNNotificationRequest(identifier: prefix + reminder.dayKey, content: content, trigger: trigger))
        }
    }
    #endif

    func reminderSchedule(ledger: ReadingGoalLedger, now: Date = .now, calendar: Calendar = .current) -> [ReadingGoalReminder] {
        let goals = [progress(ledger: ledger, on: now, calendar: calendar), secondaryProgress(ledger: ledger, on: now, calendar: calendar)]
            .compactMap { $0 }
        guard let reminderMinute, !goals.isEmpty else { return [] }
        let local = Self.ledgerCalendar(calendar)
        let today = local.startOfDay(for: now)
        let metUntil = goals.map { $0.isComplete ? Self.periodEnd($0.period, containing: today, calendar: local) : today }
        let open = goals.first { !$0.isComplete }
        var reminders: [ReadingGoalReminder] = []
        for offset in 0..<Self.reminderHorizonDays {
            let day = local.date(byAdding: .day, value: offset, to: today)!
            let key = Self.dayKey(for: day, calendar: local)
            guard metUntil.contains(where: { day >= $0 }),
                  activeWeekdays.contains(local.component(.weekday, from: day)), !isPaused(key),
                  let fire = local.date(bySettingHour: reminderMinute / 60, minute: reminderMinute % 60, second: 0, of: day),
                  fire > now
            else { continue }
            let body = offset == 0 ? Self.reminderBody(open: open, goals: goals) : Self.reminderBody(open: nil, goals: goals)
            reminders.append(ReadingGoalReminder(dayKey: key, fireDate: fire, body: body))
        }
        return reminders
    }

    private static func reminderBody(open: ReadingGoalProgress?, goals: [ReadingGoalProgress]) -> String {
        let activities = Set(goals.map(\.activity))
        let noun = activities.count == 1 ? reminderNoun(activities.first!) : "reading or listening"
        guard let open, open.completedMinutes > 0 else {
            return "A few quiet minutes of \(noun) keep your goal on track."
        }
        let scope = switch open.period {
        case .day: "today’s goal"
        case .week: "this week’s goal"
        case .month: "this month’s goal"
        }
        let minutes = open.remainingMinutes == 1 ? "1 minute" : "\(open.remainingMinutes) minutes"
        return "\(minutes) of \(reminderNoun(open.activity)) left for \(scope)."
    }

    private static func reminderNoun(_ activity: ReadingGoalActivity) -> String {
        switch activity {
        case .reading: "reading"
        case .listening: "listening"
        case .combined: "reading or listening"
        }
    }

    #if os(iOS)
    private func reminderNamespace() -> String {
        if let existing = defaults.string(forKey: Self.namespaceKey) { return existing }
        let created = UUID().uuidString
        defaults.set(created, forKey: Self.namespaceKey)
        return created
    }
    #endif

    nonisolated static func dayKey(for date: Date, calendar: Calendar) -> String {
        // ReadingStatsSnapshot stores Gregorian day labels in the reader's local time zone.
        let day = ledgerCalendar(calendar).dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", day.year!, day.month!, day.day!)
    }

    private nonisolated static func ledgerCalendar(_ calendar: Calendar) -> Calendar {
        var local = Calendar(identifier: .gregorian)
        local.timeZone = calendar.timeZone
        return local
    }

    private static func date(fromKey key: String, calendar: Calendar) -> Date? {
        let parts = key.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3 else { return nil }
        return calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2]))
    }

    private static func periodStart(_ period: ReadingGoalPeriod, containing day: Date, calendar local: Calendar) -> Date {
        let start = local.startOfDay(for: day)
        switch period {
        case .day:
            return start
        case .week:
            return local.date(byAdding: .day, value: -((local.component(.weekday, from: start) + 5) % 7), to: start)!
        case .month:
            return local.date(from: local.dateComponents([.year, .month], from: start))!
        }
    }

    private static func periodEnd(_ period: ReadingGoalPeriod, containing day: Date, calendar local: Calendar) -> Date {
        let start = periodStart(period, containing: day, calendar: local)
        switch period {
        case .day: return local.date(byAdding: .day, value: 1, to: start)!
        case .week: return local.date(byAdding: .day, value: 7, to: start)!
        case .month: return local.date(byAdding: .month, value: 1, to: start)!
        }
    }

    private static func mask(for weekdays: Set<Int>) -> Int {
        weekdays.reduce(0) { $0 | 1 << ($1 - 1) }
    }

    private static func weekdays(fromMask mask: Int) -> Set<Int> {
        let days = Set((1...7).filter { mask & (1 << ($0 - 1)) != 0 })
        return days.isEmpty ? allWeekdays : days
    }
}
