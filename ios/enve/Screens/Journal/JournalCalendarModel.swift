#if os(iOS)
import Foundation

struct JournalDayTitle: Identifiable, Equatable {
    let id: String
    let title: String
    var readingSeconds: TimeInterval = 0
    var listeningSeconds: TimeInterval = 0
}

struct JournalClubDate: Identifiable, Equatable {
    let id: String
    let club: String
    let label: String
    let dueAt: Date
}

struct JournalDayActivity: Equatable {
    let date: Date
    let key: String
    var readingSeconds: TimeInterval = 0
    var listeningSeconds: TimeInterval = 0
    var titles: [JournalDayTitle] = []
    var unavailableSeconds: TimeInterval = 0
    var completed: [JournalDayTitle] = []
    var clubDates: [JournalClubDate] = []
    var goal: ReadingGoalDay.State?

    var isEmpty: Bool {
        readingSeconds <= 0 && listeningSeconds <= 0 && titles.isEmpty && unavailableSeconds <= 0
            && completed.isEmpty && clubDates.isEmpty
    }
}

struct JournalWeekdayHabit: Identifiable, Equatable {
    let weekday: Int
    let activeDays: Int
    let weeks: Int
    let averageSeconds: TimeInterval

    var id: Int { weekday }
    var share: Double { weeks > 0 ? Double(activeDays) / Double(weeks) : 0 }
}

struct JournalStreak: Equatable {
    var current = 0
    var longest = 0
}

struct JournalCalendarData: Equatable {
    var ledger = ReadingGoalLedger()
    var titles: [String: [JournalDayTitle]] = [:]
    var unavailable: [String: TimeInterval] = [:]
    var completed: [String: [JournalDayTitle]] = [:]
    var clubDates: [String: [JournalClubDate]] = [:]

    func day(_ date: Date, goal: ReadingGoalDay.State? = nil, calendar: Calendar = .current) -> JournalDayActivity {
        let key = ReadingGoalStore.dayKey(for: date, calendar: calendar)
        return JournalDayActivity(
            date: date, key: key,
            readingSeconds: ledger.seconds(on: key, for: .reading),
            listeningSeconds: ledger.seconds(on: key, for: .listening),
            titles: titles[key] ?? [],
            unavailableSeconds: unavailable[key] ?? 0,
            completed: completed[key] ?? [],
            clubDates: clubDates[key] ?? [],
            goal: goal
        )
    }
}

enum JournalCalendarPolicy {
    static func gridCalendar(_ calendar: Calendar) -> Calendar {
        var local = Calendar(identifier: .gregorian)
        local.timeZone = calendar.timeZone
        local.locale = calendar.locale
        local.firstWeekday = calendar.firstWeekday
        return local
    }

    static func monthStart(containing date: Date, calendar: Calendar) -> Date {
        let local = gridCalendar(calendar)
        return local.date(from: local.dateComponents([.year, .month], from: date))!
    }

    static func monthGrid(_ month: Date, calendar: Calendar) -> [Date?] {
        let local = gridCalendar(calendar)
        let start = monthStart(containing: month, calendar: calendar)
        let count = local.range(of: .day, in: .month, for: start)!.count
        let leading = (local.component(.weekday, from: start) - local.firstWeekday + 7) % 7
        // Adding calendar days, not 24-hour steps, keeps one cell per date across daylight-saving changes.
        return Array(repeating: nil, count: leading) + (0..<count).map { local.date(byAdding: .day, value: $0, to: start) }
    }

    static func weekdayOrder(calendar: Calendar) -> [Int] {
        let first = gridCalendar(calendar).firstWeekday
        return (0..<7).map { (first - 1 + $0) % 7 + 1 }
    }

    static func ledgerSessions(_ sessions: [HistorySession], now: Date) -> [HistorySession] {
        var seen = Set<String>()
        return sessions.filter {
            ($0.source == .local || $0.source == .enveLibrary || $0.source == .bookOrbit)
                && $0.durationSeconds > 0 && $0.endTime <= now && seen.insert($0.id).inserted
        }
    }

    static func titles(
        sessions: [HistorySession], now: Date = .now, calendar: Calendar = .current,
        resolve: (String) -> (id: String, title: String)?
    ) -> (titles: [String: [JournalDayTitle]], unavailable: [String: TimeInterval]) {
        var byDay: [String: [String: JournalDayTitle]] = [:]
        var unavailable: [String: TimeInterval] = [:]
        for session in ledgerSessions(sessions, now: now) {
            let key = ReadingGoalStore.dayKey(for: session.startTime, calendar: calendar)
            let seconds = TimeInterval(session.durationSeconds)
            guard let book = resolve(session.bookId) else {
                unavailable[key, default: 0] += seconds
                continue
            }
            var entry = byDay[key]?[book.id] ?? JournalDayTitle(id: book.id, title: book.title)
            if session.mediaType == AppMediaType.ebook.rawValue {
                entry.readingSeconds += seconds
            } else {
                entry.listeningSeconds += seconds
            }
            byDay[key, default: [:]][book.id] = entry
        }
        let titles = byDay.mapValues { day in
            day.values.sorted {
                let left = $0.readingSeconds + $0.listeningSeconds, right = $1.readingSeconds + $1.listeningSeconds
                return left == right ? $0.title.localizedStandardCompare($1.title) == .orderedAscending : left > right
            }
        }
        return (titles, unavailable)
    }

    static func completions(
        sessions: [HistorySession], now: Date = .now, calendar: Calendar = .current,
        resolveFinished: (String) -> (id: String, title: String)?
    ) -> [String: [JournalDayTitle]] {
        var byDay: [String: [JournalDayTitle]] = [:]
        var seen = Set<String>()
        for session in ledgerSessions(sessions, now: now).sorted(by: { $0.endTime < $1.endTime }) {
            guard let end = session.endProgress, end >= Book.finishedProgressThreshold,
                  session.startProgress.map({ $0 < Book.finishedProgressThreshold }) ?? true,
                  let book = resolveFinished(session.bookId), seen.insert(book.id).inserted
            else { continue }
            let key = ReadingGoalStore.dayKey(for: session.endTime, calendar: calendar)
            byDay[key, default: []].append(JournalDayTitle(id: book.id, title: book.title))
        }
        return byDay
    }

    static func habits(
        _ daily: [String: TimeInterval], weeks: Int = 8, now: Date = .now, calendar: Calendar = .current
    ) -> [JournalWeekdayHabit] {
        let local = gridCalendar(calendar)
        let today = local.startOfDay(for: now)
        var active = [Int: Int](), seconds = [Int: TimeInterval]()
        for back in 0..<(weeks * 7) {
            let day = local.date(byAdding: .day, value: -back, to: today)!
            let value = daily[ReadingGoalStore.dayKey(for: day, calendar: local), default: 0]
            guard value > 0 else { continue }
            let weekday = local.component(.weekday, from: day)
            active[weekday, default: 0] += 1
            seconds[weekday, default: 0] += value
        }
        return weekdayOrder(calendar: calendar).map {
            JournalWeekdayHabit(weekday: $0, activeDays: active[$0] ?? 0, weeks: weeks, averageSeconds: (seconds[$0] ?? 0) / Double(weeks))
        }
    }

    static func streak(_ daily: [String: TimeInterval], now: Date = .now, calendar: Calendar = .current) -> JournalStreak {
        let local = gridCalendar(calendar)
        let today = local.startOfDay(for: now)
        let todayKey = ReadingGoalStore.dayKey(for: today, calendar: local)
        func isActive(_ day: Date) -> Bool { daily[ReadingGoalStore.dayKey(for: day, calendar: local), default: 0] > 0 }

        var current = 0
        var day = isActive(today) ? today : local.date(byAdding: .day, value: -1, to: today)!
        while isActive(day) {
            current += 1
            day = local.date(byAdding: .day, value: -1, to: day)!
        }

        var longest = 0, run = 0
        var previous: Date?
        for key in daily.filter({ $0.value > 0 && $0.key <= todayKey }).keys.sorted() {
            let parts = key.split(separator: "-").compactMap { Int($0) }
            guard parts.count == 3, let date = local.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2])) else { continue }
            let follows = previous.flatMap { local.date(byAdding: .day, value: 1, to: $0) } == date
            run = follows ? run + 1 : 1
            longest = max(longest, run)
            previous = date
        }
        return JournalStreak(current: current, longest: max(longest, current))
    }

    static func combined(_ ledger: ReadingGoalLedger) -> [String: TimeInterval] {
        Dictionary(uniqueKeysWithValues: ledger.dayKeys.map { ($0, ledger.seconds(on: $0, for: .combined)) })
    }
}

extension JournalCalendarData {
    @MainActor
    static func load(session: ProfileSession, ledger: ReadingGoalLedger, now: Date = .now, calendar: Calendar = .current) async -> JournalCalendarData {
        let reading = await session.historyStore.loadReadingSessions()
        let listening = await session.historyStore.loadListeningSessions()
        let sessions = JournalCalendarPolicy.ledgerSessions(reading + listening, now: now)
        // Looked up in the library itself, not the progress cache, so a removed or revoked title stops being named.
        let books = await session.bookStore.booksByAnyIds(Set(sessions.map(\.bookId)))
        let readingEnabled = session.preferences.readingEnabled
        func visible(_ id: String) -> Book? {
            guard let book = books[id], !book.isPodcastEpisode, book.mediaType != .ebook || readingEnabled else { return nil }
            return book
        }
        let named = JournalCalendarPolicy.titles(sessions: sessions, now: now, calendar: calendar) { id in
            visible(id).map { (id: $0.stableId, title: $0.title) }
        }
        let completed = JournalCalendarPolicy.completions(sessions: sessions, now: now, calendar: calendar) { id in
            visible(id).flatMap { $0.isFinished ? (id: $0.stableId, title: $0.title) : nil }
        }

        var clubDates: [String: [JournalClubDate]] = [:]
        // `clubs` is nil for child and retired profiles. Only summaries already in memory are read; nothing is fetched here.
        for store in session.clubs?.signedInStores ?? [] {
            for club in store.clubSummaries {
                guard let next = club.nextCheckpoint, let dueAt = next.dueAt else { continue }
                let key = ReadingGoalStore.dayKey(for: dueAt, calendar: calendar)
                clubDates[key, default: []].append(JournalClubDate(id: "\(store.origin.storageKey)|\(club.id)", club: club.name, label: next.label, dueAt: dueAt))
            }
        }
        return JournalCalendarData(
            ledger: ledger, titles: named.titles, unavailable: named.unavailable,
            completed: completed, clubDates: clubDates.mapValues { $0.sorted { $0.dueAt < $1.dueAt } }
        )
    }
}
#endif
