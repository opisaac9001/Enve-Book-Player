#if os(iOS)
import Foundation
import Testing

@testable import enve

@MainActor
struct QuietDisplayTests {
    private func makeDefaults() -> (defaults: UserDefaults, suite: String) {
        let suite = "QuietDisplayTests-\(UUID().uuidString)"
        return (UserDefaults(suiteName: suite)!, suite)
    }

    private var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        calendar.locale = Locale(identifier: "en_US")
        calendar.firstWeekday = 2
        return calendar
    }

    private func date(_ year: Int, _ month: Int, _ day: Int) -> Date {
        calendar.date(from: DateComponents(year: year, month: month, day: day, hour: 12))!
    }

    private func dayKey(_ date: Date) -> String {
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        return "\(parts.year!)-\(parts.month!)-\(parts.day!)"
    }

    private func book(_ id: String, mediaType: AppMediaType = .audiobook, updated: TimeInterval = 0, finished: Bool = false) -> Book {
        var book = Book(
            id: id, ratingKey: id, title: id, source: .local, mediaType: mediaType, ebookFormat: nil,
            providerId: UUID(uuidString: "00000000-0000-0000-0000-000000000133")!, libraryId: "library"
        )
        book.lastUpdate = Date(timeIntervalSince1970: updated)
        book.isFinished = finished
        return book
    }

    private let ready = QuietIdleConditions(
        isSceneActive: true, isProtectedDataAvailable: true, isProfileAvailable: true, isAssistiveNavigationRunning: false
    )

    @Test func nothingIsShownOrStoredUntilTheReaderOptsIn() {
        let (defaults, suite) = makeDefaults()
        defer { defaults.removePersistentDomain(forName: suite) }
        let preferences = QuietDisplayStore(defaults: defaults).load()

        #expect(preferences == QuietDisplayPreferences())
        #expect(!preferences.showsHighlights)
        #expect(preferences.idleContent == nil)
        #expect(!QuietIdlePolicy.allowsIdleScreen(preferences, ready))
        #expect(QuietIdlePolicy.resolvedContent(preferences, hasArt: true) == nil)
    }

    @Test func preferencesPersistAndStayIsolatedByProfile() {
        let (first, firstSuite) = makeDefaults()
        let (second, secondSuite) = makeDefaults()
        defer {
            first.removePersistentDomain(forName: firstSuite)
            second.removePersistentDomain(forName: secondSuite)
        }

        QuietDisplayStore(defaults: first).update {
            $0.showsHighlights = true
            $0.idleContent = .passage
            $0.idleDelay = .twoMinutes
            $0.idlePassage = QuietIdlePassage(text: "  A quiet line.  ", attribution: " A Book ")
        }

        let saved = QuietDisplayStore(defaults: first).load()
        #expect(saved.showsHighlights)
        #expect(saved.idleContent == .passage)
        #expect(saved.idleDelay == .twoMinutes)
        #expect(saved.idlePassage?.text == "A quiet line.")
        #expect(saved.idlePassage?.attribution == "A Book")
        #expect(QuietDisplayStore(defaults: second).load() == QuietDisplayPreferences())
    }

    @Test func clearingTheIdleChoiceAndPassageLeavesNoStoredText() {
        let (defaults, suite) = makeDefaults()
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = QuietDisplayStore(defaults: defaults)
        store.update {
            $0.idleContent = .passage
            $0.idlePassage = QuietIdlePassage(text: "Kept only by choice", attribution: "A Book")
        }

        let cleared = store.update {
            $0.idleContent = nil
            $0.idlePassage = nil
        }

        #expect(cleared.idleContent == nil)
        #expect(store.load().idlePassage == nil)
        #expect(defaults.dictionaryRepresentation().keys.filter { $0.hasPrefix("quietDisplay.idlePassage") }.isEmpty)
    }

    @Test func passagesAreTrimmedBoundedAndNeverEmpty() {
        #expect(QuietIdlePassage(text: " \n ") == nil)
        #expect(QuietIdlePassage(text: "Line", attribution: "  ")?.attribution == nil)
        let long = QuietIdlePassage(text: String(repeating: "a", count: QuietIdlePassage.maximumLength + 50))
        #expect(long?.text.count == QuietIdlePassage.maximumLength)
    }

    @Test func idleScreenHidesOnBackgroundLockAndProfileChange() {
        var preferences = QuietDisplayPreferences()
        preferences.idleContent = .calendar
        #expect(QuietIdlePolicy.allowsIdleScreen(preferences, ready))

        var backgrounded = ready
        backgrounded.isSceneActive = false
        var locked = ready
        locked.isProtectedDataAvailable = false
        var signedOut = ready
        signedOut.isProfileAvailable = false

        for conditions in [backgrounded, locked, signedOut] {
            #expect(!QuietIdlePolicy.allowsIdleScreen(preferences, conditions))
            #expect(!QuietIdlePolicy.armsAutomatically(preferences, conditions))
        }
    }

    @Test func assistiveNavigationOpensTheIdleScreenOnlyOnRequest() {
        var preferences = QuietDisplayPreferences()
        preferences.idleContent = .calendar
        var assisted = ready
        assisted.isAssistiveNavigationRunning = true

        #expect(QuietIdlePolicy.allowsIdleScreen(preferences, assisted))
        #expect(!QuietIdlePolicy.armsAutomatically(preferences, assisted))
        #expect(QuietIdlePolicy.armsAutomatically(preferences, ready))
    }

    @Test func idleContentFallsBackToTheCalendarWithoutLocalArtOrAPassage() {
        var preferences = QuietDisplayPreferences()
        preferences.idleContent = .art
        #expect(QuietIdlePolicy.resolvedContent(preferences, hasArt: false) == .calendar)
        #expect(QuietIdlePolicy.resolvedContent(preferences, hasArt: true) == .art)

        preferences.idleContent = .passage
        #expect(QuietIdlePolicy.resolvedContent(preferences, hasArt: true) == .calendar)
        preferences.idlePassage = QuietIdlePassage(text: "Chosen")
        #expect(QuietIdlePolicy.resolvedContent(preferences, hasArt: false) == .passage)
    }

    @Test func idleDelaysStayShortEnoughToLeaveSystemLockingInCharge() {
        #expect(QuietIdleDelay.allCases.map(\.rawValue) == [15, 30, 60, 120])
    }

    @Test func shelfPagerClampsAndLabelsEveryPage() {
        let pager = QuietShelfPager(itemCount: 14, pageSize: 6)
        #expect(pager.pageCount == 3)
        #expect(pager.clamped(-1) == 0)
        #expect(pager.clamped(9) == 2)
        #expect(pager.offset(forPage: 2) == 12)
        #expect(pager.label(forPage: 0) == "Page 1 of 3")
        #expect(pager.label(forPage: 9) == "Page 3 of 3")

        let exact = QuietShelfPager(itemCount: 12, pageSize: 6)
        #expect(exact.pageCount == 2)

        let empty = QuietShelfPager(itemCount: 0, pageSize: 6)
        #expect(empty.pageCount == 1)
        #expect(empty.offset(forPage: 4) == 0)
    }

    @Test func calendarLaysOutTheMonthFromTheLocalFirstWeekday() {
        let daily = [dayKey(date(2026, 3, 3)): 600.0, dayKey(date(2026, 3, 31)): 30.0, dayKey(date(2026, 4, 1)): 900.0]
        let month = QuietCalendarMonth(
            containing: date(2026, 3, 15), today: date(2026, 3, 31), daily: daily, calendar: calendar, dayKey: dayKey
        )

        #expect(month.weekdaySymbols == ["M", "T", "W", "T", "F", "S", "S"])
        #expect(month.weeks.count == 6)
        #expect(month.weeks.allSatisfy { $0.count == 7 })
        // 1 March 2026 is a Sunday, the last column of a Monday-first week.
        #expect(month.weeks[0].prefix(6).allSatisfy { $0 == nil })
        #expect(month.weeks[0][6]?.number == 1)
        #expect(month.days.count == 31)
        #expect(month.activeDayCount == 2)
        #expect(month.days.filter(\.isToday).map(\.number) == [31])
    }

    @Test func calendarSummaryCarriesWhatTheGridShowsWithoutRelyingOnColor() {
        let daily = [dayKey(date(2026, 3, 3)): 600.0]
        let month = QuietCalendarMonth(
            containing: date(2026, 3, 15), today: date(2026, 3, 31), daily: daily, calendar: calendar, dayKey: dayKey
        )

        #expect(month.summary(includingActivity: true).contains("Reading or listening on 1 of 31 days"))
        #expect(!month.summary(includingActivity: false).contains("Reading or listening"))

        let quiet = QuietCalendarMonth(
            containing: date(2026, 2, 10), today: date(2026, 3, 31), daily: [:], calendar: calendar, dayKey: dayKey
        )
        #expect(quiet.summary(includingActivity: true).contains("No reading or listening recorded"))
        #expect(!quiet.summary(includingActivity: true).contains("Today"))
    }

    @Test func recentDaysRunBackwardsFromTodayForLargeText() {
        let daily = [dayKey(date(2026, 3, 1)): 120.0, dayKey(date(2026, 2, 28)): 3_600.0]
        let days = QuietCalendarMonth.recentDays(
            ending: date(2026, 3, 1), count: 3, daily: daily, calendar: calendar, dayKey: dayKey
        )

        #expect(days.map(\.number) == [1, 28, 27])
        #expect(days.map(\.isToday) == [true, false, false])
        #expect(days.map(\.isActive) == [true, true, false])
    }

    @Test func activityTextIsPlainLanguage() {
        #expect(QuietCalendarMonth.activityText(seconds: 0) == "Nothing recorded")
        #expect(QuietCalendarMonth.activityText(seconds: 20) == "1 min")
        #expect(QuietCalendarMonth.activityText(seconds: 1_500) == "25 min")
        #expect(QuietCalendarMonth.activityText(seconds: 3_600) == "1 hr")
        #expect(QuietCalendarMonth.activityText(seconds: 5_400) == "1 hr 30 min")
    }

    @Test func bookLabelsNameFormatAndProgressInWords() {
        #expect(QuietBookLabel.format(book("a", mediaType: .audiobook)) == "Audiobook")
        #expect(QuietBookLabel.format(book("b", mediaType: .ebook)) == "Ebook")
        #expect(QuietBookLabel.format(book("c", mediaType: .podcast)) == "Podcast")

        #expect(QuietBookLabel.status(isFinished: true, fraction: 0.2) == "Finished")
        #expect(QuietBookLabel.status(isFinished: false, fraction: 0) == "Not started")
        #expect(QuietBookLabel.status(isFinished: false, fraction: 0.426) == "42% complete")
        #expect(QuietBookLabel.status(isFinished: false, fraction: 4) == "100% complete")
    }

    @Test func resumeListsTheMostRecentUnfinishedBooksOnce() {
        let books = [
            book("old", updated: 10), book("new", updated: 30), book("done", updated: 40, finished: true),
            book("new", updated: 30), book("mid", mediaType: .ebook, updated: 20),
        ]

        #expect(QuietDisplayModel.resumeOrder(books, limit: 3).map(\.id) == ["new", "mid", "old"])
        #expect(QuietDisplayModel.resumeOrder(books, limit: 1).map(\.id) == ["new"])
    }
}
#endif
