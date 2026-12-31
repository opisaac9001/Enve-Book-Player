import Foundation
import Testing

@testable import enve

@MainActor
struct ReadingGoalTests {
    @Test func goalsAreOptionalPersistedAndIsolatedByProfile() throws {
        let first = try fixture()
        let second = try fixture()
        defer { first.clean(); second.clean() }
        #expect(first.store.dailyMinutes == nil)
        first.store.setDailyMinutes(25)
        second.store.setDailyMinutes(45)
        #expect(ReadingGoalStore(defaults: first.defaults).dailyMinutes == 25)
        #expect(ReadingGoalStore(defaults: second.defaults).dailyMinutes == 45)
        first.store.setDailyMinutes(nil)
        #expect(ReadingGoalStore(defaults: first.defaults).dailyMinutes == nil)
        #expect(second.store.dailyMinutes == 45)
    }

    @Test func usesOnlyTodaysReadingLedger() throws {
        let f = try fixture()
        defer { f.clean() }
        f.store.setDailyMinutes(20)
        let progress = try #require(f.store.progress(dailySeconds: ["2026-11-13": 3600, "2026-11-14": 450],
            on: date("2026-11-14T20:00:00Z"), calendar: calendar()))
        #expect(progress.completedMinutes == 7)
        #expect(progress.remainingMinutes == 13)
        #expect(progress.fraction == 0.375)
        #expect(!progress.isComplete)
    }

    @Test func completionRequiresTheFullTargetAndCapsTheProgressBar() throws {
        let f = try fixture()
        defer { f.clean() }
        f.store.setDailyMinutes(10)
        for seconds in [599.9, 600, 900] {
            let progress = try #require(f.store.progress(dailySeconds: ["2026-11-14": seconds],
                on: date("2026-11-14T20:00:00Z"), calendar: calendar()))
            #expect(progress.isComplete == (seconds >= 600))
            #expect(progress.fraction <= 1)
            #expect(progress.remainingMinutes == (seconds < 600 ? 1 : 0))
        }
    }

    @Test func editingTargetReusesRecordedTimeWithoutChangingHistory() throws {
        let f = try fixture()
        defer { f.clean() }
        let daily = ["2026-11-14": 900.0]
        let now = date("2026-11-14T20:00:00Z")
        f.store.setDailyMinutes(20)
        #expect(f.store.progress(dailySeconds: daily, on: now, calendar: calendar())?.isComplete == false)
        f.store.setDailyMinutes(10)
        #expect(f.store.progress(dailySeconds: daily, on: now, calendar: calendar())?.isComplete == true)
        #expect(f.store.progress(dailySeconds: daily, on: now, calendar: calendar())?.secondsRead == 900)
        f.store.setDailyMinutes(nil)
        #expect(f.store.progress(dailySeconds: daily, on: now, calendar: calendar()) == nil)
    }

    @Test func emptyAndInvalidLedgerValuesDoNotCompleteAGoal() throws {
        let f = try fixture()
        defer { f.clean() }
        f.store.setDailyMinutes(20)
        let cases: [[String: Double]] = [[:], ["2026-11-14": -10], ["2026-11-14": .nan], ["2026-11-14": .infinity]]
        for daily in cases {
            let progress = try #require(f.store.progress(dailySeconds: daily, on: date("2026-11-14T20:00:00Z"), calendar: calendar()))
            #expect(progress.completedMinutes == 0)
            #expect(progress.remainingMinutes == 20)
            #expect(progress.fraction == 0)
        }
    }

    @Test func progressResetsAtLocalMidnight() throws {
        let f = try fixture()
        defer { f.clean() }
        f.store.setDailyMinutes(20)
        let daily = ["2026-11-14": 1200.0]
        #expect(f.store.progress(dailySeconds: daily, on: date("2026-11-15T07:59:59Z"), calendar: calendar())?.isComplete == true)
        #expect(f.store.progress(dailySeconds: daily, on: date("2026-11-15T08:00:00Z"), calendar: calendar())?.secondsRead == 0)
    }

    @Test func daylightSavingTransitionsKeepTheSameLocalDay() {
        let cal = calendar()
        for instant in ["2026-03-08T09:59:59Z", "2026-03-08T10:00:00Z"] {
            #expect(ReadingGoalStore.dayKey(for: date(instant), calendar: cal) == "2026-03-08")
        }
        for instant in ["2026-11-01T08:30:00Z", "2026-11-01T09:30:00Z"] {
            #expect(ReadingGoalStore.dayKey(for: date(instant), calendar: cal) == "2026-11-01")
        }
    }

    @Test func changingTimeZoneSelectsTheMatchingDayAndNonGregorianCalendarsUseLedgerKeys() {
        let instant = date("2026-11-15T01:00:00Z")
        var tokyo = Calendar(identifier: .buddhist)
        tokyo.timeZone = TimeZone(identifier: "Asia/Tokyo")!
        #expect(ReadingGoalStore.dayKey(for: instant, calendar: calendar()) == "2026-11-14")
        #expect(ReadingGoalStore.dayKey(for: instant, calendar: tokyo) == "2026-11-15")
    }

    @Test func preservesTargetsAndAllowsOneRestPerWeek() throws {
        let f = try fixture()
        defer { f.clean() }
        let cal = calendar()
        func day(_ d: String) -> Date { date("2026-12-\(d)T18:00:00Z") }
        f.store.setDailyMinutes(10, on: day("05"), calendar: cal)
        f.store.setDailyMinutes(20, on: day("08"), calendar: cal)
        let store = ReadingGoalStore(defaults: f.defaults)
        let ledger = ["2026-12-05": 600.0, "2026-12-08": 1200, "2026-12-09": 60,
                      "2026-12-11": 1800, "2026-01-01": 120, "2025-12-31": 900]
        let run = try #require(store.progress(dailySeconds: ledger, on: day("09"), calendar: cal))
        #expect(run.streak == 2)
        #expect(run.week.map(\.state) == [.rest, .met, .pending, .future, .future, .future, .future])
        #expect(run.weekSeconds == 1260)
        #expect(run.monthSeconds == 1860)
        #expect(run.yearSeconds == 1980)
        #expect(store.progress(dailySeconds: ledger, on: day("10"), calendar: cal)?.streak == 0)
        #expect(store.progress(dailySeconds: ledger, on: day("11"), calendar: cal)?.streak == 1)
        store.setDailyMinutes(nil, on: day("12"), calendar: cal)
        store.setDailyMinutes(10, on: day("13"), calendar: cal)
        #expect(store.progress(dailySeconds: ledger, on: day("13"), calendar: cal)?.streak == 0)
    }

    @Test func legacyDailyGoalLoadsAsTheDailyPeriod() throws {
        let f = try fixture()
        defer { f.clean() }
        f.defaults.set(30, forKey: "readingGoal.dailyMinutes")
        let store = ReadingGoalStore(defaults: f.defaults)
        #expect(store.period == .day)
        #expect(store.targetMinutes == 30)
        #expect(store.activity == .reading)
        #expect(store.activeWeekdays == ReadingGoalStore.allWeekdays)
        #expect(store.reminderMinute == nil)
        #expect(store.progress(dailySeconds: ["2026-11-14": 1800], on: date("2026-11-14T20:00:00Z"), calendar: calendar())?.isComplete == true)
    }

    @Test func periodActivityAndWeekdaysPersistAndDailyGoalReplacesAPeriodGoal() throws {
        let f = try fixture()
        defer { f.clean() }
        f.store.setDailyMinutes(20)
        f.store.setGoal(period: .week, minutes: 200)
        f.store.setActivity(.listening)
        f.store.setActiveWeekdays([2, 3])
        var reloaded = ReadingGoalStore(defaults: f.defaults)
        #expect(reloaded.period == .week)
        #expect(reloaded.targetMinutes == 200)
        #expect(reloaded.dailyMinutes == nil)
        #expect(reloaded.activity == .listening)
        #expect(reloaded.activeWeekdays == [2, 3])
        reloaded.setDailyMinutes(15)
        reloaded = ReadingGoalStore(defaults: f.defaults)
        #expect(reloaded.period == .day)
        #expect(reloaded.targetMinutes == 15)
        reloaded.setGoal(period: .month, minutes: nil)
        #expect(ReadingGoalStore(defaults: f.defaults).targetMinutes == nil)
    }

    @Test func weeklyGoalSumsTheWeekAndCountsKeptWeeks() throws {
        let f = try fixture()
        defer { f.clean() }
        let cal = calendar()
        f.store.setGoal(period: .week, minutes: 150, on: day("07"), calendar: cal)
        var ledger = ReadingGoalLedger(reading: ["2026-12-06": 9000, "2026-12-07": 3600, "2026-12-09": 1800])
        let midweek = try #require(f.store.progress(ledger: ledger, on: day("09"), calendar: cal))
        #expect(midweek.period == .week)
        #expect(midweek.secondsRead == 5400)
        #expect(midweek.remainingMinutes == 60)
        #expect(midweek.remainingActiveDays == 5)
        #expect(midweek.streak == 0)
        #expect(midweek.week.map(\.state) == [.met, .inactive, .met, .future, .future, .future, .future])
        ledger.reading["2026-12-10"] = 3600
        let kept = try #require(f.store.progress(ledger: ledger, on: day("11"), calendar: cal))
        #expect(kept.isComplete)
        #expect(kept.streak == 1)
        #expect(f.store.progress(ledger: ledger, on: day("14"), calendar: cal)?.streak == 1)
        #expect(f.store.progress(ledger: ledger, on: day("14"), calendar: cal)?.secondsRead == 0)
    }

    @Test func monthlyGoalUsesTheCalendarMonth() throws {
        let f = try fixture()
        defer { f.clean() }
        let cal = calendar()
        f.store.setGoal(period: .month, minutes: 600, on: day("01"), calendar: cal)
        let ledger = ReadingGoalLedger(reading: ["2026-11-30": 30000, "2026-12-01": 6000, "2026-12-09": 6000])
        let progress = try #require(f.store.progress(ledger: ledger, on: day("09"), calendar: cal))
        #expect(progress.secondsRead == 12000)
        #expect(progress.remainingMinutes == 400)
        #expect(progress.remainingActiveDays == 23)
    }

    @Test func combinedGoalCountsSimultaneousTimeOnce() throws {
        let f = try fixture()
        defer { f.clean() }
        let cal = calendar()
        f.store.setDailyMinutes(30, on: day("09"), calendar: cal)
        f.store.setActivity(.combined)
        let ledger = ReadingGoalLedger(reading: ["2026-12-09": 1200], listening: ["2026-12-09": 1500], overlap: ["2026-12-09": 900])
        let progress = try #require(f.store.progress(ledger: ledger, on: day("09"), calendar: cal))
        #expect(progress.secondsRead == 1800)
        #expect(progress.isComplete)
        #expect(progress.breakdown == ReadingGoalBreakdown(readingSeconds: 1200, listeningSeconds: 1500, sharedSeconds: 900))
        let capped = ReadingGoalLedger(reading: ["2026-12-09": 1200], listening: ["2026-12-09": 1500], overlap: ["2026-12-09": 5000])
        #expect(f.store.progress(ledger: capped, on: day("09"), calendar: cal)?.secondsRead == 1500)
        f.store.setActivity(.listening)
        #expect(f.store.progress(ledger: ledger, on: day("09"), calendar: cal)?.secondsRead == 1500)
        #expect(f.store.progress(dailySeconds: ["2026-12-09": 1200], on: day("09"), calendar: cal)?.secondsRead == 1200)
    }

    @Test func overlapSplitsSimultaneousSessionsAtLocalMidnight() {
        let reading = [historySession("r", start: "2026-12-09T07:30:00Z", end: "2026-12-09T08:30:00Z", type: "ebook")]
        let listening = [
            historySession("l1", start: "2026-12-09T07:45:00Z", end: "2026-12-09T08:00:00Z", type: "audiobook"),
            historySession("l2", start: "2026-12-09T07:50:00Z", end: "2026-12-09T08:15:00Z", type: "audiobook"),
            historySession("empty", start: "2026-12-09T08:20:00Z", end: "2026-12-09T08:25:00Z", type: "audiobook", seconds: 0),
        ]
        let overlap = ReadingGoalLedger.overlap(reading: reading, listening: listening, calendar: calendar())
        #expect(overlap == ["2026-12-08": 900, "2026-12-09": 900])
    }

    @Test func chosenWeekdaysAreSkippedWithoutBreakingTheStreak() throws {
        let f = try fixture()
        defer { f.clean() }
        let cal = calendar()
        f.store.setDailyMinutes(10, on: day("07"), calendar: cal)
        f.store.setActiveWeekdays([2, 4, 6], on: day("07"), calendar: cal)
        let ledger = ReadingGoalLedger(reading: ["2026-12-07": 600, "2026-12-09": 600])
        let friday = try #require(f.store.progress(ledger: ledger, on: day("11"), calendar: cal))
        #expect(friday.week.map(\.state) == [.met, .skipped, .met, .skipped, .pending, .future, .future])
        #expect(friday.streak == 2)
        #expect(friday.remainingActiveDays == 1)
    }

    @Test func pausesKeepTheStreakAndResumeEndsThemYesterday() throws {
        let f = try fixture()
        defer { f.clean() }
        let cal = calendar()
        f.store.setDailyMinutes(10, on: day("07"), calendar: cal)
        f.store.pause(days: 2, from: day("08"), calendar: cal)
        #expect(f.store.pausedThrough(on: day("08"), calendar: cal) == date("2026-12-09T08:00:00Z"))
        #expect(f.store.pausedThrough(on: day("10"), calendar: cal) == nil)
        let ledger = ReadingGoalLedger(reading: ["2026-12-07": 600, "2026-12-10": 600])
        let paused = try #require(f.store.progress(ledger: ledger, on: day("10"), calendar: cal))
        #expect(paused.week.map(\.state) == [.met, .paused, .paused, .met, .future, .future, .future])
        #expect(paused.streak == 2)
        #expect(f.store.progress(ledger: ledger, on: day("08"), calendar: cal)?.isPausedToday == true)

        f.store.resume(on: day("09"), calendar: cal)
        let resumed = try #require(ReadingGoalStore(defaults: f.defaults).progress(ledger: ledger, on: day("10"), calendar: cal))
        #expect(resumed.week.map(\.state) == [.met, .paused, .rest, .met, .future, .future, .future])
        #expect(resumed.streak == 2)
    }

    @Test func secondGoalRunsIndependentlyAndPersists() throws {
        let f = try fixture()
        defer { f.clean() }
        let cal = calendar()
        f.store.setDailyMinutes(30, on: day("07"), calendar: cal)
        let weekly = ReadingGoalTarget(period: .week, minutes: 120, activity: .listening)
        f.store.setSecondaryGoal(weekly, on: day("07"), calendar: cal)
        let ledger = ReadingGoalLedger(reading: ["2026-12-09": 1200], listening: ["2026-12-07": 3600, "2026-12-09": 3600])
        let primary = try #require(f.store.progress(ledger: ledger, on: day("09"), calendar: cal))
        let secondary = try #require(f.store.secondaryProgress(ledger: ledger, on: day("09"), calendar: cal))
        #expect(primary.activity == .reading)
        #expect(primary.secondsRead == 1200)
        #expect(!primary.isComplete)
        #expect(secondary.period == .week)
        #expect(secondary.secondsRead == 7200)
        #expect(secondary.isComplete)
        #expect(secondary.streak == 1)

        let reloaded = ReadingGoalStore(defaults: f.defaults)
        #expect(reloaded.secondaryGoal == weekly)
        #expect(reloaded.secondaryProgress(ledger: ledger, on: day("09"), calendar: cal)?.secondsRead == 7200)
        reloaded.setSecondaryGoal(nil, on: day("09"), calendar: cal)
        #expect(ReadingGoalStore(defaults: f.defaults).secondaryGoal == nil)
        #expect(ReadingGoalStore(defaults: f.defaults).targetMinutes == 30)
    }

    @Test func turningOffTheFirstGoalKeepsTheSecondWithItsStreak() throws {
        let f = try fixture()
        defer { f.clean() }
        let cal = calendar()
        f.store.setGoal(period: .week, minutes: 150, on: day("07"), calendar: cal)
        f.store.setSecondaryGoal(ReadingGoalTarget(period: .day, minutes: 10, activity: .listening), on: day("07"), calendar: cal)
        let ledger = ReadingGoalLedger(listening: ["2026-12-07": 600, "2026-12-08": 600, "2026-12-09": 600])
        #expect(f.store.secondaryProgress(ledger: ledger, on: day("09"), calendar: cal)?.streak == 3)

        f.store.turnOffPrimaryGoal(on: day("09"), calendar: cal)
        let promoted = ReadingGoalStore(defaults: f.defaults)
        #expect(promoted.period == .day)
        #expect(promoted.targetMinutes == 10)
        #expect(promoted.activity == .listening)
        #expect(promoted.secondaryGoal == nil)
        #expect(promoted.progress(ledger: ledger, on: day("09"), calendar: cal)?.streak == 3)

        promoted.turnOffPrimaryGoal(on: day("09"), calendar: cal)
        #expect(ReadingGoalStore(defaults: f.defaults).targetMinutes == nil)
    }

    @Test func remindersSkipOnlyDaysWhenEveryGoalIsMet() throws {
        let f = try fixture()
        defer { f.clean() }
        let cal = calendar()
        f.defaults.set(20 * 60, forKey: "readingGoal.reminderMinute")
        let store = ReadingGoalStore(defaults: f.defaults)
        store.setDailyMinutes(10, on: day("07"), calendar: cal)
        store.setSecondaryGoal(ReadingGoalTarget(period: .week, minutes: 60, activity: .listening), on: day("07"), calendar: cal)

        let partial = store.reminderSchedule(ledger: ReadingGoalLedger(reading: ["2026-12-09": 300]), now: day("09"), calendar: cal)
        #expect(partial.first?.dayKey == "2026-12-09")
        #expect(partial.first?.fireDate == date("2026-12-10T04:00:00Z"))
        #expect(partial.first?.body == "5 minutes of reading left for today’s goal.")
        #expect(partial.count == 14)

        let readingMet = store.reminderSchedule(ledger: ReadingGoalLedger(reading: ["2026-12-09": 600]), now: day("09"), calendar: cal)
        #expect(readingMet.first?.dayKey == "2026-12-09")
        #expect(readingMet.first?.body == "A few quiet minutes of reading or listening keep your goal on track.")

        let allMet = ReadingGoalLedger(reading: ["2026-12-09": 600], listening: ["2026-12-09": 3600])
        #expect(store.reminderSchedule(ledger: allMet, now: day("09"), calendar: cal).first?.dayKey == "2026-12-10")
        #expect(store.reminderSchedule(ledger: allMet, now: day("09"), calendar: cal).count == 13)

        store.pause(days: 2, from: day("10"), calendar: cal)
        #expect(store.reminderSchedule(ledger: allMet, now: day("09"), calendar: cal).first?.dayKey == "2026-12-12")
        store.setActiveWeekdays([2], on: day("09"), calendar: cal)
        #expect(store.reminderSchedule(ledger: allMet, now: day("09"), calendar: cal).map(\.dayKey) == ["2026-12-14", "2026-12-21"])
    }

    private func day(_ d: String) -> Date { date("2026-12-\(d)T18:00:00Z") }

    private func historySession(_ id: String, start: String, end: String, type: String, seconds: Int? = nil) -> HistorySession {
        let startDate = date(start), endDate = date(end)
        return HistorySession(
            id: id, bookId: id, mediaType: type, startTime: startDate, endTime: endDate,
            durationSeconds: seconds ?? Int(endDate.timeIntervalSince(startDate)),
            startProgress: nil, endProgress: nil, progressDelta: nil, startLocation: nil, endLocation: nil,
            pagesRead: nil, source: .local
        )
    }

    @Test func monthRunsMarkEveryDayOnceAcrossDaylightSavingChanges() throws {
        let f = try fixture()
        defer { f.clean() }
        let cal = calendar()
        f.store.setDailyMinutes(10, on: date("2026-11-01T08:00:00Z"), calendar: cal)
        let ledger = ReadingGoalLedger(reading: ["2026-11-01": 600, "2026-11-02": 600, "2026-11-04": 60])
        // Pacific time falls back on 1 November 2026, so that day lasts 25 hours.
        let days = f.store.days(
            ledger: ledger, from: date("2026-11-01T07:00:00Z"), count: 30,
            on: date("2026-11-05T20:00:00Z"), calendar: cal
        )
        #expect(days.count == 30)
        #expect(Set(days.map { ReadingGoalStore.dayKey(for: $0.date, calendar: cal) }).count == 30)
        #expect(days.prefix(6).map(\.state) == [.met, .met, .rest, .missed, .pending, .future])
        #expect(days.last.map { ReadingGoalStore.dayKey(for: $0.date, calendar: cal) } == "2026-11-30")
    }

    @Test func monthRunsBeforeTheGoalExistedStayUnmarked() throws {
        let f = try fixture()
        defer { f.clean() }
        let cal = calendar()
        #expect(f.store.days(ledger: ReadingGoalLedger(), from: date("2026-10-01T07:00:00Z"), count: 31, calendar: cal).isEmpty)
        f.store.setDailyMinutes(10, on: date("2026-11-10T20:00:00Z"), calendar: cal)
        let october = f.store.days(
            ledger: ReadingGoalLedger(reading: ["2026-10-03": 3600]), from: date("2026-10-01T07:00:00Z"), count: 31,
            on: date("2026-11-10T20:00:00Z"), calendar: cal
        )
        #expect(october.allSatisfy { $0.state == .inactive })
    }

    private struct Fixture {
        let name: String
        let defaults: UserDefaults
        let store: ReadingGoalStore
        func clean() { defaults.removePersistentDomain(forName: name) }
    }

    private func fixture() throws -> Fixture {
        let name = "ReadingGoalTests-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: name))
        return Fixture(name: name, defaults: defaults, store: ReadingGoalStore(defaults: defaults))
    }

    private func date(_ string: String) -> Date { ISO8601DateFormatter().date(from: string)! }

    private func calendar() -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "America/Los_Angeles")!
        return calendar
    }
}
