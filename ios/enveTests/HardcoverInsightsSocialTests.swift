import Foundation
import Testing
@testable import enve

@MainActor
struct HardcoverInsightsSocialTests {
    private func goal(_ id: Int, _ start: String, _ end: String, archived: Bool = false, target: Int = 20,
                      progress: Double = 5) -> HardcoverInsightsSocial.Goal {
        HardcoverInsightsSocial.Goal(id: id, goal: target, progress: progress, startDate: start, endDate: end, archived: archived)
    }

    private func rating(_ book: Int, _ user: Int, _ value: Double?) -> HardcoverInsightsSocial.Rating {
        HardcoverInsightsSocial.Rating(bookId: book, userId: user, rating: value)
    }

    @Test func annualGoalsKeepArchivedYearsAndPreferActiveGoals() {
        let goals = HardcoverInsightsSocial.annualGoals([
            goal(1, "2023-01-01", "2023-12-31", archived: true, target: 12, progress: 14),
            goal(2, "2024-01-01", "2024-12-31", archived: true),
            goal(3, "2024-01-01", "2024-12-31", target: 30),
            goal(4, "2025-06-01", "2025-08-31"),
            goal(5, "2025-01-01", "2026-12-31"),
        ])

        #expect(goals.keys.sorted() == [2023, 2024])
        #expect(goals[2023]?.archived == true)
        #expect(goals[2023]?.isMet == true)
        #expect(goals[2024]?.target == 30)
        #expect(goals[2024]?.archived == false)
    }

    @Test func annualGoalsPreferTheNewestAmongArchivedDuplicates() {
        let goals = HardcoverInsightsSocial.annualGoals([
            goal(8, "2022-01-01", "2022-12-31", archived: true, target: 10),
            goal(9, "2022-01-01", "2022-12-31", archived: true, target: 15),
        ])
        #expect(goals[2022]?.target == 15)
    }

    @Test func picksRankByFriendCountThenAverageWithinCandidates() {
        let picks = HardcoverInsightsSocial.picks(
            ratings: [
                rating(1, 10, 5), rating(1, 11, 4),
                rating(2, 10, 5),
                rating(3, 12, 4.5), rating(3, 12, 5),
                rating(4, 10, 3.5),
                rating(5, 11, nil),
                rating(9, 10, 5),
            ],
            names: [10: "robin", 11: "Ash"],
            candidates: [1, 2, 3, 4, 5]
        )

        #expect(picks.map(\.bookId) == [1, 2, 3])
        #expect(picks.first?.friends == ["Ash", "robin"])
        #expect(picks.first?.average == 4.5)
        #expect(picks[2].count == 1)
        #expect(picks[2].average == 5)
        #expect(picks[2].friends.isEmpty)
    }

    @Test func picksAreLimited() {
        let ratings = (1...(HardcoverInsightsSocial.pickLimit + 5)).map { rating($0, 1, 5) }
        let picks = HardcoverInsightsSocial.picks(ratings: ratings, names: [:], candidates: Set(ratings.map(\.bookId)))
        #expect(picks.count == HardcoverInsightsSocial.pickLimit)
    }

    @Test func pagesDecodeSnakeCasePayloads() throws {
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        let followed = try decoder.decode(HardcoverInsightsSocial.Followed.self,
                                          from: Data(#"{"followed_user_id":4,"followed_user":{"username":"robin"}}"#.utf8))
        let goal = try decoder.decode(HardcoverInsightsSocial.Goal.self, from: Data(
            #"{"id":1,"goal":12,"progress":3,"start_date":"2024-01-01","end_date":"2024-12-31","archived":true}"#.utf8))
        let row = try decoder.decode(HardcoverInsightsSocial.Rating.self, from: Data(#"{"book_id":2,"user_id":4,"rating":4.5}"#.utf8))

        #expect(followed.followedUser?.username == "robin")
        #expect(goal.archived && goal.progress == 3)
        #expect(row == rating(2, 4, 4.5))
    }
}
