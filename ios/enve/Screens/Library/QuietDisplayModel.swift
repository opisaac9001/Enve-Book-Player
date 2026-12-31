#if os(iOS)
import SwiftUI
import UIKit

struct QuietShelfPager: Equatable {
    let itemCount: Int
    let pageSize: Int

    var pageCount: Int {
        guard itemCount > 0, pageSize > 0 else { return 1 }
        return (itemCount + pageSize - 1) / pageSize
    }

    func clamped(_ page: Int) -> Int {
        min(max(page, 0), pageCount - 1)
    }

    func offset(forPage page: Int) -> Int {
        clamped(page) * pageSize
    }

    func label(forPage page: Int) -> String {
        "Page \(clamped(page) + 1) of \(pageCount)"
    }
}

struct QuietCalendarMonth: Equatable {
    struct Day: Equatable, Identifiable {
        let date: Date
        let number: Int
        let seconds: TimeInterval
        let isToday: Bool

        var id: Date { date }
        var isActive: Bool { seconds > 0 }
    }

    let title: String
    let weekdaySymbols: [String]
    let weeks: [[Day?]]

    var days: [Day] { weeks.flatMap { $0 }.compactMap { $0 } }
    var activeDayCount: Int { days.filter(\.isActive).count }

    func summary(includingActivity: Bool) -> String {
        var sentences = [title]
        if includingActivity {
            sentences.append(
                activeDayCount == 0
                    ? "No reading or listening recorded"
                    : "Reading or listening on \(activeDayCount) of \(days.count) days"
            )
        }
        if let today = days.first(where: \.isToday) {
            sentences.append("Today is \(today.date.formatted(.dateTime.weekday(.wide).day()))")
        }
        return sentences.joined(separator: ". ") + "."
    }

    init(
        containing date: Date,
        today: Date = .now,
        daily: [String: TimeInterval],
        calendar: Calendar = .current,
        dayKey: @MainActor (Date) -> String = JournalStats.dayKey(for:)
    ) {
        let monthStart = calendar.dateInterval(of: .month, for: date)?.start ?? calendar.startOfDay(for: date)
        let dayCount = calendar.range(of: .day, in: .month, for: monthStart)?.count ?? 0
        let leading = (calendar.component(.weekday, from: monthStart) - calendar.firstWeekday + 7) % 7

        var cells: [Day?] = Array(repeating: nil, count: leading)
        for offset in 0..<dayCount {
            guard let day = calendar.date(byAdding: .day, value: offset, to: monthStart) else { continue }
            cells.append(
                Day(
                    date: day,
                    number: offset + 1,
                    seconds: daily[dayKey(day), default: 0],
                    isToday: calendar.isDate(day, inSameDayAs: today)
                )
            )
        }
        while !cells.count.isMultiple(of: 7) {
            cells.append(nil)
        }

        let symbols = calendar.veryShortStandaloneWeekdaySymbols
        let shift = calendar.firstWeekday - 1
        title = monthStart.formatted(Date.FormatStyle(calendar: calendar, timeZone: calendar.timeZone).month(.wide).year())
        weekdaySymbols = Array(symbols[shift...] + symbols[..<shift])
        weeks = stride(from: 0, to: cells.count, by: 7).map { Array(cells[$0..<$0 + 7]) }
    }

    static func recentDays(
        ending today: Date = .now,
        count: Int,
        daily: [String: TimeInterval],
        calendar: Calendar = .current,
        dayKey: @MainActor (Date) -> String = JournalStats.dayKey(for:)
    ) -> [Day] {
        let start = calendar.startOfDay(for: today)
        return (0..<count).compactMap { back in
            guard let day = calendar.date(byAdding: .day, value: -back, to: start) else { return nil }
            return Day(
                date: day,
                number: calendar.component(.day, from: day),
                seconds: daily[dayKey(day), default: 0],
                isToday: back == 0
            )
        }
    }

    static func activityText(seconds: TimeInterval) -> String {
        guard seconds > 0 else { return "Nothing recorded" }
        let minutes = max(1, Int((seconds / 60).rounded()))
        guard minutes >= 60 else { return "\(minutes) min" }
        let remainder = minutes % 60
        return remainder == 0 ? "\(minutes / 60) hr" : "\(minutes / 60) hr \(remainder) min"
    }
}

enum QuietBookLabel {
    static func format(_ book: Book) -> String {
        if book.isComic { return "Comic" }
        switch book.mediaType {
        case .audiobook: return "Audiobook"
        case .podcast: return "Podcast"
        case .ebook: return "Ebook"
        }
    }

    static func status(isFinished: Bool, fraction: Double) -> String {
        if isFinished { return "Finished" }
        let percent = Int((min(max(fraction, 0), 1) * 100).rounded(.down))
        return percent == 0 ? "Not started" : "\(percent)% complete"
    }
}

@MainActor
@Observable
final class QuietDisplayModel {
    enum RefreshState: Equatable {
        case idle
        case refreshing
        case finished
        case failed(String)
    }

    private let session: ProfileSession
    private let engine: EnveEngine
    private let store: QuietDisplayStore

    private(set) var preferences: QuietDisplayPreferences
    private(set) var resume: [Book] = []
    private(set) var shelf: [Book] = []
    private(set) var pager = QuietShelfPager(itemCount: 0, pageSize: 1)
    private(set) var page = 0
    private(set) var daily: [String: TimeInterval] = [:]
    private(set) var highlights: [JournalQuote] = []
    private(set) var idleArt: UIImage?
    private(set) var refreshState: RefreshState = .idle
    private(set) var hasLoaded = false

    init(session: ProfileSession) {
        self.session = session
        engine = session.engine
        store = QuietDisplayStore(defaults: session.defaults)
        preferences = store.load()
    }

    var lastSyncDate: Date? { engine.sync.lastSyncDate }
    var pendingSyncCount: Int { engine.sync.pendingSyncCount }

    func status(for book: Book) -> String {
        QuietBookLabel.status(isFinished: book.isFinished, fraction: engine.playback.progressFraction(for: book))
    }

    func load(pageSize: Int) async {
        preferences = store.load()

        let listening = await engine.library.continueListeningBooks(limit: Self.resumeLimit)
        let reading = await engine.library.continueReadingBooks(limit: Self.resumeLimit)
        resume = Self.resumeOrder(listening + reading, limit: Self.resumeLimit)

        pager = QuietShelfPager(itemCount: await engine.library.totalBookCount(), pageSize: pageSize)
        page = pager.clamped(page)
        shelf = await engine.library.pagedBooks(
            sourceFilter: .all,
            mediaType: nil,
            offset: pager.offset(forPage: page),
            limit: pageSize
        )

        let listened = await session.listeningStats.currentSnapshot().dailySeconds
        let read = await session.readingStats.currentSnapshot().dailySecondsRead
        daily = listened.merging(read, uniquingKeysWith: +)

        if preferences.showsHighlights {
            highlights = await engine.journal.recentQuotes(limit: 12)
                .filter { !$0.annotation.isRemotePlaceholder && !$0.annotation.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
                .prefix(3)
                .map { $0 }
        } else {
            highlights = []
        }

        idleArt = preferences.idleContent == .art ? await storedCover(for: resume.first) : nil
        hasLoaded = true
    }

    func turnPage(by delta: Int) async {
        let target = pager.clamped(page + delta)
        guard target != page else { return }
        page = target
        shelf = await engine.library.pagedBooks(
            sourceFilter: .all,
            mediaType: nil,
            offset: pager.offset(forPage: page),
            limit: pager.pageSize
        )
    }

    func refresh() async {
        guard refreshState != .refreshing else { return }
        refreshState = .refreshing
        await engine.sources.refreshVisibleLibraryScope(.all)
        await engine.sync.manualSync()
        await load(pageSize: pager.pageSize)

        if let failure = engine.library.refreshFailure(for: .all) {
            refreshState = .failed(failure.message)
        } else if !engine.library.unreachableCatalogProviderIds(for: .all).isEmpty {
            refreshState = .failed("Some sources couldn't be reached. Saved books are still here. Refresh again once you're connected.")
        } else {
            refreshState = .finished
        }
    }

    func usePassage(_ quote: JournalQuote) {
        guard let passage = QuietIdlePassage(text: quote.annotation.text, attribution: quote.book.title) else { return }
        preferences = store.update {
            $0.idlePassage = passage
            $0.idleContent = .passage
        }
    }

    func isIdlePassage(_ quote: JournalQuote) -> Bool {
        preferences.idleContent == .passage
            && preferences.idlePassage == QuietIdlePassage(text: quote.annotation.text, attribution: quote.book.title)
    }

    static let resumeLimit = 3

    static func resumeOrder(_ books: [Book], limit: Int) -> [Book] {
        var seen = Set<String>()
        return Array(
            books
                .filter { !$0.isFinished && seen.insert($0.uniqueId).inserted }
                .sorted { $0.lastUpdate > $1.lastUpdate }
                .prefix(limit)
        )
    }

    // Reads only artwork already on this device, so the idle screen never waits on a server.
    private func storedCover(for book: Book?) async -> UIImage? {
        guard let url = book?.coverURL else { return nil }
        if url.isFileURL {
            return UIImage(contentsOfFile: url.path)
        }
        return await session.imageCache.image(for: url)
    }
}
#endif
