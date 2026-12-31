#if os(iOS)
import Foundation
import Testing

@testable import enve

@MainActor
struct JournalCalendarTests {
    @Test func monthGridKeepsOneCellPerDateThroughDaylightSavingChanges() {
        let cal = calendar()
        for (month, count) in [("2026-03-15T12:00:00Z", 31), ("2026-11-15T12:00:00Z", 30), ("2028-02-10T12:00:00Z", 29)] {
            let dates = JournalCalendarPolicy.monthGrid(date(month), calendar: cal).compactMap { $0 }
            let keys = dates.map { ReadingGoalStore.dayKey(for: $0, calendar: cal) }
            #expect(keys.count == count)
            #expect(Set(keys).count == count)
            #expect(keys == keys.sorted())
            #expect(dates.allSatisfy { JournalCalendarPolicy.gridCalendar(cal).startOfDay(for: $0) == $0 })
        }
    }

    @Test func monthGridPadsToTheReadersFirstWeekday() {
        var sunday = calendar()
        sunday.firstWeekday = 1
        var monday = calendar()
        monday.firstWeekday = 2
        // 1 November 2026 is a Sunday.
        let month = date("2026-11-15T12:00:00Z")
        #expect(JournalCalendarPolicy.monthGrid(month, calendar: sunday).prefix { $0 == nil }.count == 0)
        #expect(JournalCalendarPolicy.monthGrid(month, calendar: monday).prefix { $0 == nil }.count == 6)
        #expect(JournalCalendarPolicy.weekdayOrder(calendar: monday) == [2, 3, 4, 5, 6, 7, 1])
    }

    @Test func emptyDaysStayEmptyAndReadingAndListeningStaySeparate() {
        let cal = calendar()
        let data = JournalCalendarData(ledger: ReadingGoalLedger(reading: ["2026-11-14": 900], listening: ["2026-11-14": 1800]))
        let active = data.day(date("2026-11-14T20:00:00Z"), calendar: cal)
        #expect(active.readingSeconds == 900)
        #expect(active.listeningSeconds == 1800)
        #expect(!active.isEmpty)
        let quiet = data.day(date("2026-11-15T20:00:00Z"), calendar: cal)
        #expect(quiet.isEmpty)
        #expect(quiet.key == "2026-11-15")
    }

    @Test func dayTitlesCountEachLedgerSessionOnceAndNeverAddOtherServerTotals() {
        let cal = calendar()
        let sessions = [
            session("a", book: "one", type: "ebook", start: "2026-11-14T18:00:00Z", seconds: 600),
            session("a", book: "one", type: "ebook", start: "2026-11-14T18:00:00Z", seconds: 600),
            session("b", book: "one", type: "audiobook", start: "2026-11-14T19:00:00Z", seconds: 300, source: .bookOrbit),
            session("c", book: "one", type: "audiobook", start: "2026-11-14T19:00:00Z", seconds: 9000, source: .audiobookshelf),
            session("d", book: "two", type: "audiobook", start: "2026-11-14T20:00:00Z", seconds: 60),
            session("e", book: "gone", type: "ebook", start: "2026-11-14T21:00:00Z", seconds: 120),
            session("f", book: "one", type: "ebook", start: "2026-11-14T22:00:00Z", seconds: 0),
        ]
        let result = JournalCalendarPolicy.titles(sessions: sessions, now: date("2026-11-20T00:00:00Z"), calendar: cal) { id in
            id == "gone" ? nil : (id: id, title: id.capitalized)
        }
        #expect(result.titles["2026-11-14"] == [
            JournalDayTitle(id: "one", title: "One", readingSeconds: 600, listeningSeconds: 300),
            JournalDayTitle(id: "two", title: "Two", readingSeconds: 0, listeningSeconds: 60),
        ])
        #expect(result.unavailable == ["2026-11-14": 120])
    }

    @Test func editedSessionsReplaceWhatTheDayShowed() {
        let cal = calendar()
        let now = date("2026-11-20T00:00:00Z")
        let before = [session("a", book: "one", type: "ebook", start: "2026-11-14T18:00:00Z", seconds: 600)]
        let after = [session("a", book: "one", type: "ebook", start: "2026-11-13T18:00:00Z", seconds: 240)]
        let resolve: (String) -> (id: String, title: String)? = { (id: $0, title: $0) }
        #expect(JournalCalendarPolicy.titles(sessions: before, now: now, calendar: cal, resolve: resolve).titles.keys.sorted() == ["2026-11-14"])
        let edited = JournalCalendarPolicy.titles(sessions: after, now: now, calendar: cal, resolve: resolve).titles
        #expect(edited["2026-11-14"] == nil)
        #expect(edited["2026-11-13"]?.first?.readingSeconds == 240)
    }

    @Test func timeZoneChangesMoveASessionToTheMatchingLocalDay() {
        let late = [session("a", book: "one", type: "ebook", start: "2026-11-15T01:00:00Z", seconds: 600)]
        var tokyo = Calendar(identifier: .gregorian)
        tokyo.timeZone = TimeZone(identifier: "Asia/Tokyo")!
        let now = date("2026-11-20T00:00:00Z")
        let resolve: (String) -> (id: String, title: String)? = { (id: $0, title: $0) }
        #expect(JournalCalendarPolicy.titles(sessions: late, now: now, calendar: calendar(), resolve: resolve).titles.keys.sorted() == ["2026-11-14"])
        #expect(JournalCalendarPolicy.titles(sessions: late, now: now, calendar: tokyo, resolve: resolve).titles.keys.sorted() == ["2026-11-15"])
    }

    @Test func completionsNeedASessionThatCrossedTheFinishAndABookStillFinished() {
        let cal = calendar()
        let sessions = [
            session("a", book: "done", type: "ebook", start: "2026-11-14T18:00:00Z", seconds: 600, from: 0.9, to: 1),
            session("b", book: "done", type: "ebook", start: "2026-11-16T18:00:00Z", seconds: 600, from: 0.995, to: 1),
            session("c", book: "reopened", type: "audiobook", start: "2026-11-15T18:00:00Z", seconds: 600, from: 0.5, to: 0.995),
            session("d", book: "partial", type: "ebook", start: "2026-11-15T18:00:00Z", seconds: 600, from: 0.2, to: 0.6),
        ]
        let completed = JournalCalendarPolicy.completions(sessions: sessions, now: date("2026-11-20T00:00:00Z"), calendar: cal) { id in
            id == "reopened" ? nil : (id: id, title: id)
        }
        #expect(completed == ["2026-11-14": [JournalDayTitle(id: "done", title: "done")]])
    }

    @Test func streaksAreCountedPerActivityOnLocalDays() {
        let cal = calendar()
        let now = date("2026-11-03T20:00:00Z")
        // The run crosses the 25-hour day on 1 November.
        let reading = ["2026-10-30": 60.0, "2026-10-31": 60, "2026-11-01": 60, "2026-11-02": 60, "2026-10-20": 60]
        let listening = ["2026-10-10": 60.0, "2026-10-11": 60, "2026-10-12": 60, "2026-11-03": 60]
        #expect(JournalCalendarPolicy.streak(reading, now: now, calendar: cal) == JournalStreak(current: 4, longest: 4))
        #expect(JournalCalendarPolicy.streak(listening, now: now, calendar: cal) == JournalStreak(current: 1, longest: 3))
        #expect(JournalCalendarPolicy.streak([:], now: now, calendar: cal) == JournalStreak())
        #expect(JournalCalendarPolicy.streak(["2026-11-09": 60], now: now, calendar: cal) == JournalStreak())
    }

    @Test func weeklyHabitsCountActiveWeekdaysInTheWindow() {
        let cal = calendar()
        // 14 November 2026 is a Saturday.
        let daily = ["2026-11-14": 1200.0, "2026-11-07": 1200, "2026-11-11": 600, "2026-08-01": 9000]
        let habits = JournalCalendarPolicy.habits(daily, weeks: 4, now: date("2026-11-14T20:00:00Z"), calendar: cal)
        #expect(habits.map(\.weekday) == JournalCalendarPolicy.weekdayOrder(calendar: cal))
        #expect(habits.first { $0.weekday == 7 } == JournalWeekdayHabit(weekday: 7, activeDays: 2, weeks: 4, averageSeconds: 600))
        #expect(habits.first { $0.weekday == 4 }?.activeDays == 1)
        #expect(habits.filter { $0.activeDays == 0 }.count == 5)
    }

    private func session(
        _ id: String, book: String, type: String, start: String, seconds: Int,
        source: HistorySource = .local, from: Double? = nil, to: Double? = nil
    ) -> HistorySession {
        let startTime = date(start)
        return HistorySession(
            id: id, bookId: book, mediaType: type, startTime: startTime, endTime: startTime.addingTimeInterval(TimeInterval(max(seconds, 1))),
            durationSeconds: seconds, startProgress: from, endProgress: to, progressDelta: nil,
            startLocation: nil, endLocation: nil, pagesRead: nil, source: source
        )
    }

    private func date(_ string: String) -> Date { ISO8601DateFormatter().date(from: string)! }

    private func calendar() -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "America/Los_Angeles")!
        return calendar
    }
}
#endif
