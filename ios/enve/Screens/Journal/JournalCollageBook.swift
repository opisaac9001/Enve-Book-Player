#if os(iOS)
import Foundation

struct JournalCollageBook: Identifiable {
    let book: Book
    var listening = 0
    var reading = 0
    var daily: [Date: Int] = [:]
    var id: String { book.stableId }
    var seconds: Int { listening + reading }

    static func group(sessions: [HistorySession], books: [String: Book], from start: Date, through end: Date,
                      calendar: Calendar, now: Date = .now) -> [Self] {
        let lower = calendar.startOfDay(for: start)
        guard let upper = calendar.date(byAdding: .day, value: 1, to: calendar.startOfDay(for: end)) else { return [] }
        var entries: [String: Self] = [:]
        for session in JournalInsightsPolicy.recordedSessions(sessions, now: now) {
            guard session.endTime >= lower, session.endTime < upper,
                  let book = books[session.bookId], book.mediaType != .podcast,
                  let media = AppMediaType(rawValue: session.mediaType), media == .ebook || media == .audiobook
            else { continue }
            let key = book.stableId
            let day = calendar.startOfDay(for: session.endTime)
            entries[key, default: Self(book: book)].daily[day, default: 0] += session.durationSeconds
            if media == .ebook {
                entries[key]?.reading += session.durationSeconds
            } else {
                entries[key]?.listening += session.durationSeconds
            }
        }
        return entries.values.sorted {
            if $0.seconds != $1.seconds { return $0.seconds > $1.seconds }
            if $0.book.title != $1.book.title { return $0.book.title < $1.book.title }
            return $0.id < $1.id
        }
    }
}

struct JournalCollageTotals {
    var listening = 0
    var reading = 0
    var daily: [Date: Int] = [:]
    var genres: [(name: String, books: Int)]

    init(books: [JournalCollageBook]) {
        var genreCounts: [String: Int] = [:]
        for entry in books {
            listening += entry.listening
            reading += entry.reading
            daily.merge(entry.daily, uniquingKeysWith: +)
            let names = Set((entry.book.genres ?? []).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty })
            for name in names { genreCounts[name, default: 0] += 1 }
        }
        genres = genreCounts.map { ($0.key, $0.value) }.sorted {
            $0.books == $1.books ? $0.name < $1.name : $0.books > $1.books
        }
    }
}
#endif
