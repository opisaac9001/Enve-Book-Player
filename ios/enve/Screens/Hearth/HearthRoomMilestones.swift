#if os(iOS)
import Foundation

struct HearthRoomMilestone: Identifiable, Equatable {
    enum Kind: String, CaseIterable {
        case finish, series, listening, goal

        var title: String {
            switch self {
            case .finish: "Finished books"
            case .series: "Series"
            case .listening: "Listening"
            case .goal: "Reading goal"
            }
        }
    }

    let id: String
    let kind: Kind
    let title: String
    let detail: String
    let systemImage: String
}

struct HearthRoomCompletedSeries: Equatable {
    let name: String
    let bookCount: Int
}

enum HearthRoomMilestones {
    static let listeningHourMarks = [1, 10, 50, 100, 500]

    static func earned(
        tally: EnveAchievementTally,
        completedSeries: [HearthRoomCompletedSeries],
        goal: ReadingGoalProgress?
    ) -> [HearthRoomMilestone] {
        var result: [HearthRoomMilestone] = []
        for achievement in EnveAchievementsPolicy.achievements(tally) where achievement.earned {
            let kind: HearthRoomMilestone.Kind
            if achievement.id.hasPrefix("finished.") || achievement.id.hasPrefix("ebooks.") {
                kind = .finish
            } else if achievement.id.hasPrefix("audiobooks.") {
                kind = .listening
            } else {
                continue
            }
            result.append(HearthRoomMilestone(
                id: achievement.id, kind: kind, title: achievement.title,
                detail: achievement.detail, systemImage: achievement.systemImage
            ))
        }
        for hours in listeningHourMarks where tally.audiobookHours >= Double(hours) {
            result.append(HearthRoomMilestone(
                id: "listening.hours.\(hours)", kind: .listening,
                title: hours == 1 ? "First hour listened" : "\(hours) hours listened",
                detail: "\(EnveAchievementsPolicy.hoursLabel(tally.audiobookHours)) listened in all",
                systemImage: "headphones.circle.fill"
            ))
        }
        for series in completedSeries {
            result.append(HearthRoomMilestone(
                id: "series.\(series.name)", kind: .series, title: series.name,
                detail: "All \(series.bookCount) books finished", systemImage: "books.vertical.fill"
            ))
        }
        if let goal {
            let period = switch goal.period {
            case .day: "Daily"
            case .week: "Weekly"
            case .month: "Monthly"
            }
            if goal.isComplete {
                result.append(HearthRoomMilestone(
                    id: "goal.met.\(goal.period.rawValue)", kind: .goal, title: "\(period) goal met",
                    detail: "\(goal.completedMinutes) of \(goal.targetMinutes) minutes", systemImage: "checkmark.seal.fill"
                ))
            }
            if goal.streak >= 2 {
                result.append(HearthRoomMilestone(
                    id: "goal.streak", kind: .goal, title: "\(goal.streak) goals kept in a row",
                    detail: "\(period) \(goal.activity.rawValue) goal", systemImage: "flame.fill"
                ))
            }
        }
        return result
    }

    static func completedSeries(in seriesBooks: [String: [Book]]) -> [HearthRoomCompletedSeries] {
        seriesBooks.compactMap { name, books in
            var finishedByTitle: [String: Bool] = [:]
            for book in books where book.mediaType != .podcast {
                let title = book.title.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                finishedByTitle[title] = finishedByTitle[title, default: false] || book.isFinished
            }
            guard finishedByTitle.count >= 2, finishedByTitle.values.allSatisfy({ $0 }) else { return nil }
            return HearthRoomCompletedSeries(name: name, bookCount: finishedByTitle.count)
        }
        .sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    static func load(session: ProfileSession, goal: ReadingGoalProgress?) async -> [HearthRoomMilestone] {
        let sessions = await session.historyStore.loadListeningSessions() + session.historyStore.loadReadingSessions()
        let finished = await session.bookStore.finishedBookSummaries()
        let tally = EnveAchievementsPolicy.tally(sessions: sessions, finishedBooks: finished)

        var seriesBooks: [String: [Book]] = [:]
        let recent = await session.engine.journal.recentlyFinishedBooks(limit: 60)
        for name in recent.compactMap({ $0.seriesInfo?.name }) where seriesBooks[name] == nil && seriesBooks.count < 12 {
            seriesBooks[name] = await session.bookStore.books(inSeries: name)
        }
        return earned(tally: tally, completedSeries: completedSeries(in: seriesBooks), goal: goal)
    }
}
#endif
