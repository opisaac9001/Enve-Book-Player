import Combine
import SwiftUI
import UIKit

struct JournalScreen: View {
    @Environment(\.profileSession) private var profileSession

    var isActive: Bool = true

    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @Environment(\.mantelInset) private var mantelInset

    @State private var weekListening: TimeInterval = 0
    @State private var weekReading: TimeInterval = 0
    @State private var streak = 0
    @State private var daily: [String: TimeInterval] = [:]
    @State private var goalLedger = ReadingGoalLedger()
    @State private var hasHeatmap = false
    @State private var quotes: [JournalQuote] = []
    @State private var finished: [Book] = []
    @State private var loaded = false
    @State private var calendarData = JournalCalendarData()
    @State private var readingStreak = JournalStreak()
    @State private var listeningStreak = JournalStreak()
    @State private var habits: [JournalWeekdayHabit] = []
    @State private var month = JournalCalendarPolicy.monthStart(containing: .now, calendar: .current)
    @State private var selectedDay: Date?
    @State private var revision = 0

    // Clock and time-zone changes move the local day boundary, so every day-keyed section is rebuilt.
    private static let refreshSignal: AnyPublisher<Void, Never> = Publishers.MergeMany(
        [
            Notification.Name.bookStoreDidChange, .bookProgressDidChange, .listeningStatsDidChange, .readingStatsDidChange,
            .NSSystemTimeZoneDidChange, UIApplication.significantTimeChangeNotification,
        ]
        .map { NotificationCenter.default.publisher(for: $0).map { _ in () }.eraseToAnyPublisher() }
    )
    .throttle(for: .seconds(15), scheduler: DispatchQueue.main, latest: true)
    .eraseToAnyPublisher()

    var body: some View {
        GeometryReader { geo in
            let contentWidth = HearthAdaptive.contentWidth(for: geo.size.width, maximum: HearthAdaptive.wideReadableWidth)
            ScrollView {
                VStack(alignment: .leading, spacing: 32) {
                    header

                    NavigationLink {
                        JournalRecapScreen(profileSession: session)
                    } label: {
                        JournalLinkRow(glyph: "calendar", title: "Recaps", subtitle: "Your month and year, ready to share")
                    }
                    .buttonStyle(PressableStyle())
                    .padding(.horizontal, 24)

                    if loaded, session.preferences.readingEnabled {
                        JournalReadingGoalCard(store: session.readingGoal, ledger: goalLedger)
                            .padding(.horizontal, 24)
                    }

                    if loaded {
                        JournalDailyHighlightCard(session: session, revision: revision)
                            .padding(.horizontal, 24)
                    }

                    if loaded && isJournalEmpty {
                        Text("The journal opens when the reading begins.")
                            .font(.hearthBody)
                            .foregroundStyle(hearth.textSecondary)
                            .padding(.horizontal, 24)
                            .padding(.top, 24)
                    }

                    if weekListening > 0 || weekReading > 0 {
                        thisWeek
                    }

                    if habits.contains(where: { $0.activeDays > 0 }) {
                        VStack(alignment: .leading, spacing: 14) {
                            ShelfHeader(title: "Weekly habits")
                            JournalWeekHabits(habits: habits)
                                .padding(.horizontal, 24)
                        }
                    }

                    if streak > 0 || readingStreak.longest > 0 || listeningStreak.longest > 0 {
                        streaks
                    }

                    if hasHeatmap {
                        VStack(alignment: .leading, spacing: 14) {
                            ShelfHeader(title: "The past year")
                            JournalHeatmap(daily: daily, width: contentWidth - 48, selection: selectedDay) { day in
                                month = JournalCalendarPolicy.monthStart(containing: day, calendar: .current)
                                selectedDay = day
                            }
                            .padding(.horizontal, 24)
                        }
                    }

                    if loaded, hasCalendar {
                        VStack(alignment: .leading, spacing: 14) {
                            ShelfHeader(title: "Day by day")
                            JournalCalendarSection(data: calendarData, goals: session.readingGoal, month: $month, selection: $selectedDay)
                                .padding(.horizontal, 24)
                        }
                    }

                    if !quotes.isEmpty {
                        marginalia
                    }

                    if !finished.isEmpty {
                        mantel(width: contentWidth - 48)
                    }

                    closerLook
                }
                .hearthReadableFrame(width: geo.size.width, maximum: HearthAdaptive.wideReadableWidth)
                .padding(.top, 8)
                .padding(.bottom, mantelInset + 16)
            }
            .scrollIndicators(.hidden)
        }
        .background(HearthBackground())
        .task(id: isActive) {
            guard isActive else { return }
            await load()
            loaded = true
        }
        .onReceive(Self.refreshSignal) { _ in
            if isActive {
                Task { await load() }
            } else if session.readingGoal.reminderMinute != nil {
                Task { await reconcileGoalReminders() }
            }
        }
        .toolbar(.hidden, for: .navigationBar)
    }

    private var header: some View {
        TabHeader(overline: "Your reading life", title: "Journal") {
            NavigationLink {
                SettingsScreen(profileSession: profileSession ?? .owner)
            } label: {
                Image(systemName: "gearshape")
                    .font(.hearthUI(17, weight: .medium))
                    .foregroundStyle(hearth.textSecondary)
                    .frame(width: 40, height: 40)
                    .background {
                        Circle()
                            .fill(hearth.bgElevated)
                            .hearthOutlined(Circle())
                    }
            }
            .accessibilityLabel("Settings")
        }
    }

    private var thisWeek: some View {
        VStack(alignment: .leading, spacing: 14) {
            ShelfHeader(title: "This week")
            HStack(alignment: .firstTextBaseline, spacing: 16) {
                JournalWeekNumber(seconds: weekListening, label: "Listening")
                JournalWeekNumber(seconds: weekReading, label: "Reading")
            }
            .padding(.horizontal, 24)
        }
    }

    private var streaks: some View {
        VStack(alignment: .leading, spacing: 14) {
            if streak > 0 {
                HStack(spacing: 8) {
                    Image(systemName: "flame.fill")
                        .font(.hearthUI(14))
                        .foregroundStyle(hearth.ember)
                    Text(streak == 1 ? "1 night running" : "\(streak) nights running")
                        .font(.hearthDisplay(18, weight: .semibold))
                        .foregroundStyle(hearth.text)
                }
            }
            HStack(alignment: .firstTextBaseline, spacing: 16) {
                JournalStreakNumber(streak: listeningStreak, label: "Listening")
                JournalStreakNumber(streak: readingStreak, label: "Reading")
            }
        }
        .padding(.horizontal, 24)
    }

    private var marginalia: some View {
        VStack(alignment: .leading, spacing: 18) {
            HStack(alignment: .firstTextBaseline) {
                Overline("Marginalia")
                Spacer()
                NavigationLink {
                    JournalMarginaliaScreen()
                } label: {
                    Text("See all")
                        .font(.hearthUI(13, weight: .medium))
                        .foregroundStyle(hearth.ember)
                }
            }
            .padding(.horizontal, 24)

            VStack(alignment: .leading, spacing: 18) {
                ForEach(quotes) { quote in
                    JournalQuoteView(text: quote.annotation.text, attribution: quote.book.title)
                    if quote.id != quotes.last?.id {
                        Rectangle()
                            .fill(hearth.hairline)
                            .frame(height: 1)
                    }
                }
            }
            .padding(.horizontal, 24)
        }
    }

    private func mantel(width: CGFloat) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .firstTextBaseline) {
                Overline("The Mantel")
                Spacer()
                NavigationLink {
                    CompletionCenterScreen()
                } label: {
                    Text("See all")
                        .font(.hearthUI(13, weight: .medium))
                        .foregroundStyle(hearth.ember)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
            }
            .padding(.horizontal, 24)
            let cellWidth = max(1, (width - 80) / 3)
            VStack(spacing: 20) {
                ForEach(Array(stride(from: 0, to: finished.count, by: 3)), id: \.self) { start in
                    let row = Array(finished[start..<min(start + 3, finished.count)])
                    let rowRatio = row.map(\.hearthCoverRatio).max() ?? 1
                    HStack(alignment: .top, spacing: 16) {
                        ForEach(row, id: \.stableId) { book in
                            NavigationLink {
                                BookDetailScreen(book: book)
                            } label: {
                                ShelfCoverCell(book: book, width: cellWidth, cellRatio: rowRatio, showsProgress: false)
                            }
                            .buttonStyle(PressableStyle())
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .overlay(alignment: .top) {
                        ShelfLedge()
                            .padding(.top, cellWidth * rowRatio - 1)
                            .padding(.horizontal, -10)
                            .allowsHitTesting(false)
                    }
                }
            }
            .padding(.horizontal, 24)
        }
    }

    private var closerLook: some View {
        VStack(alignment: .leading, spacing: 10) {
            ShelfHeader(title: "A closer look")
            VStack(spacing: 2) {
                NavigationLink {
                    JournalServicesScreen()
                } label: {
                    JournalLinkRow(glyph: "chart.bar.xaxis", title: "Stats Hub", subtitle: "All services, or one at a time")
                }
                NavigationLink {
                    JournalInsightsScreen()
                } label: {
                    JournalLinkRow(glyph: "chart.xyaxis.line", title: "Insights", subtitle: "Your rhythm, favorites, and year in review")
                }
                NavigationLink {
                    JournalListeningStatsScreen()
                } label: {
                    JournalLinkRow(glyph: "headphones", title: "Listening", subtitle: "Hours, standing, the authors you return to")
                }
                NavigationLink {
                    JournalReadingStatsScreen()
                } label: {
                    JournalLinkRow(glyph: "book", title: "Reading", subtitle: "Time in the text and pages turned")
                }
                NavigationLink {
                    SleepInsightsScreen()
                } label: {
                    JournalLinkRow(
                        glyph: "bed.double.fill",
                        title: "Sleep stats",
                        subtitle: "Stages, trends, and bedtime listening patterns"
                    )
                }
                NavigationLink {
                    CompletionCenterScreen()
                } label: {
                    JournalLinkRow(glyph: "checkmark.seal", title: "Finished", subtitle: "The final stretch and books completed")
                }
                NavigationLink {
                    PodcastStatsScreen()
                } label: {
                    JournalLinkRow(
                        glyph: "antenna.radiowaves.left.and.right",
                        title: "Podcasts",
                        subtitle: "Shows and episodes, by the hour"
                    )
                }
                NavigationLink {
                    AchievementsScreen()
                } label: {
                    JournalLinkRow(glyph: "rosette", title: "Achievements", subtitle: "Goals kept, streaks, honors earned")
                }
                if session.preferences.readingEnabled {
                    NavigationLink {
                        JournalNotebooks(session: session)
                    } label: {
                        JournalLinkRow(glyph: "book.pages", title: "Notebooks", subtitle: "Highlights, notes, words and recordings by book")
                    }
                    .accessibilityIdentifier("journal-notebooks")
                    NavigationLink {
                        VocabularyHubScreen()
                    } label: {
                        JournalLinkRow(glyph: "rectangle.on.rectangle.angled", title: "Vocabulary", subtitle: "Review saved words and practice by book")
                    }
                    .accessibilityIdentifier("journal-vocabulary")
                    NavigationLink {
                        LibraryInsightsScreen(session: session)
                    } label: {
                        JournalLinkRow(glyph: "books.vertical.fill", title: "Library insights", subtitle: "Compare writing styles, vocabulary and difficulty")
                    }
                    .accessibilityIdentifier("journal-library-insights")
                }
                NavigationLink {
                    JournalLibraryStatsScreen()
                } label: {
                    JournalLinkRow(glyph: "books.vertical", title: "Library", subtitle: "The whole collection, counted")
                }
            }
            .buttonStyle(PressableStyle())
            .padding(.horizontal, 24)
        }
    }

    private var session: ProfileSession { profileSession ?? .owner }

    // Club dates can sit on days with no reading, so they alone are enough to show the calendar.
    private var hasCalendar: Bool {
        !calendarData.ledger.dayKeys.isEmpty || !calendarData.clubDates.isEmpty
    }

    private var isJournalEmpty: Bool {
        weekListening <= 0 && weekReading <= 0 && streak == 0 && !hasHeatmap
            && quotes.isEmpty && finished.isEmpty
    }

    private func load() async {
        let listening = await (profileSession?.listeningStats ?? ListeningStatsTracker.shared).currentSnapshot()
        let reading = await (profileSession?.readingStats ?? ReadingStatsTracker.shared).currentSnapshot()

        weekListening = JournalStats.weekTotal(listening.dailySeconds)
        weekReading = JournalStats.weekTotal(reading.dailySecondsRead)
        goalLedger = await ReadingGoalLedger.load(session: session)
        daily = listening.dailySeconds.merging(reading.dailySecondsRead, uniquingKeysWith: +)
        streak = JournalStats.streak(daily)
        hasHeatmap = JournalStats.hasActivity(daily, withinDays: JournalHeatmap.weeks * 7)
        readingStreak = JournalCalendarPolicy.streak(reading.dailySecondsRead)
        listeningStreak = JournalCalendarPolicy.streak(listening.dailySeconds)
        habits = JournalCalendarPolicy.habits(daily)
        calendarData = await JournalCalendarData.load(session: session, ledger: goalLedger)
        revision += 1

        quotes = await engine.journal.recentQuotes(limit: 5)
        finished = await engine.journal.recentlyFinishedBooks(limit: 6)
    }

    // Keeps today's reminder from firing after the goal is met while another tab is showing.
    private func reconcileGoalReminders() async {
        let store = session.readingGoal
        let ledger = await ReadingGoalLedger.load(session: session)
        await store.reconcileReminders(ledger: ledger)
    }
}

private struct JournalWeekNumber: View {
    let seconds: TimeInterval
    let label: String

    @Environment(\.hearth) private var hearth

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(HearthFormat.duration(seconds))
                .font(.hearthDisplay(36))
                .foregroundStyle(hearth.text)
            Overline(label)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

private struct JournalStreakNumber: View {
    let streak: JournalStreak
    let label: String

    @Environment(\.hearth) private var hearth

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(streak.current == 1 ? "1 day" : "\(streak.current) days")
                .font(.hearthDisplay(24, weight: .semibold))
                .foregroundStyle(hearth.text)
            Overline("\(label) · best \(streak.longest)")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(label) streak")
        .accessibilityValue("\(streak.current) days running, best \(streak.longest)")
    }
}

struct JournalQuoteView: View {
    let text: String
    let attribution: String

    @Environment(\.hearth) private var hearth

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("\u{201C}\(cleaned)\u{201D}")
                .font(.hearthDisplay(17, weight: .regular))
                .foregroundStyle(hearth.text)
                .lineSpacing(3)
                .lineLimit(5)
                .fixedSize(horizontal: false, vertical: true)
            Overline(attribution, color: hearth.textTertiary)
        }
    }

    private var cleaned: String {
        text.split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }
}

enum JournalStats {
    private static let dayFormatter: DateFormatter = {
        let fmt = DateFormatter()
        fmt.dateFormat = "yyyy-MM-dd"
        fmt.locale = Locale(identifier: "en_US_POSIX")
        return fmt
    }()

    static func dayKey(for date: Date) -> String {
        dayFormatter.string(from: Calendar.current.startOfDay(for: date))
    }

    static func weekTotal(_ daily: [String: TimeInterval]) -> TimeInterval {
        let calendar = Calendar.current
        let today = calendar.startOfDay(for: .now)
        return (0..<7).reduce(0) { sum, back in
            guard let day = calendar.date(byAdding: .day, value: -back, to: today) else { return sum }
            return sum + daily[dayKey(for: day), default: 0]
        }
    }

    static func streak(_ daily: [String: TimeInterval]) -> Int {
        let calendar = Calendar.current
        var day = calendar.startOfDay(for: .now)

        if daily[dayKey(for: day), default: 0] <= 0 {
            guard let yesterday = calendar.date(byAdding: .day, value: -1, to: day) else { return 0 }
            day = yesterday
        }
        var count = 0
        while daily[dayKey(for: day), default: 0] > 0 {
            count += 1
            guard let previous = calendar.date(byAdding: .day, value: -1, to: day) else { break }
            day = previous
        }
        return count
    }

    static func hasActivity(_ daily: [String: TimeInterval], withinDays days: Int) -> Bool {
        let calendar = Calendar.current
        let today = calendar.startOfDay(for: .now)
        for back in 0..<days {
            guard let day = calendar.date(byAdding: .day, value: -back, to: today) else { continue }
            if daily[dayKey(for: day), default: 0] > 0 { return true }
        }
        return false
    }
}
