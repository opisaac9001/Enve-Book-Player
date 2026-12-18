#if os(iOS)
import Foundation

struct HardcoverFriendPick: Codable, Equatable, Identifiable {
    let bookId: Int
    let friends: [String]
    let count: Int
    let average: Double

    var id: Int { bookId }
}

enum HardcoverInsightsSocial {
    struct Goal: Decodable, Equatable {
        let id: Int
        let goal: Int
        let progress: Double
        let startDate: String
        let endDate: String
        let archived: Bool
    }

    struct Rating: Decodable, Equatable {
        let bookId: Int
        let userId: Int
        let rating: Double?
    }

    struct Followed: Decodable, Equatable {
        struct User: Decodable, Equatable {
            let username: String?
        }

        let followedUserId: Int
        let followedUser: User?
    }

    static let pageSize = 200
    static let goalLimit = 1_000
    static let followingLimit = 2_000
    static let ratingLimit = 5_000
    static let userChunk = 100
    static let bookChunk = 500
    static let minimumRating = 4.0
    static let pickLimit = 20
    private static let publicPrivacySetting = 1

    /// Every yearly book goal, including archived years; Hardcover keeps one row per goal period.
    static func annualGoals(check: () throws -> Void) async throws -> [Int: HardcoverInsightsGoal] {
        let rows = try await pages(goalsQuery, limit: goalLimit, check: check) { (page: GoalsPage) in
            page.me.first?.goals ?? []
        }
        return annualGoals(rows)
    }

    /// Ratings of 4+ that people the account follows made public, limited to Hardcover book ids already in the library.
    static func friendPicks(candidates: Set<Int>, check: () throws -> Void) async throws -> [HardcoverFriendPick] {
        guard !candidates.isEmpty else { return [] }
        let owner = try await HardcoverService.shared.getCurrentUser()
        try check()
        guard let userId = owner.id else { throw HardcoverError.invalidResponse }
        let following = try await pages(followingQuery, variables: ["userId": userId], limit: followingLimit, check: check) {
            (page: FollowingPage) in page.followedUsers
        }
        guard !following.isEmpty else { return [] }
        let names = Dictionary(following.map { ($0.followedUserId, $0.followedUser?.username) }, uniquingKeysWith: { first, _ in first })

        var ratings: [Rating] = []
        scan: for users in chunked(names.keys.sorted(), size: userChunk) {
            for books in chunked(candidates.sorted(), size: bookChunk) {
                let variables: [String: Any] = [
                    "users": users, "books": books, "minimum": minimumRating, "privacy": publicPrivacySetting,
                ]
                ratings += try await pages(ratingsQuery, variables: variables, limit: ratingLimit - ratings.count, check: check) {
                    (page: RatingsPage) in page.userBooks
                }
                if ratings.count >= ratingLimit { break scan }
            }
        }
        return picks(ratings: ratings, names: names.compactMapValues { $0 }, candidates: candidates)
    }

    static func annualGoals(_ rows: [Goal]) -> [Int: HardcoverInsightsGoal] {
        var chosen: [Int: Goal] = [:]
        for row in rows {
            guard let year = annualYear(row) else { continue }
            if let existing = chosen[year], (existing.archived ? 1 : 0, -existing.id) < (row.archived ? 1 : 0, -row.id) { continue }
            chosen[year] = row
        }
        return Dictionary(uniqueKeysWithValues: chosen.map { year, row in
            (year, HardcoverInsightsGoal(year: year, target: row.goal, current: Int(row.progress), archived: row.archived))
        })
    }

    static func picks(ratings: [Rating], names: [Int: String], candidates: Set<Int>) -> [HardcoverFriendPick] {
        var byBook: [Int: [Int: Double]] = [:]
        for row in ratings where candidates.contains(row.bookId) {
            guard let rating = row.rating, rating >= minimumRating else { continue }
            byBook[row.bookId, default: [:]][row.userId] = max(byBook[row.bookId]?[row.userId] ?? 0, rating)
        }
        let picks = byBook.map { bookId, raters in
            HardcoverFriendPick(
                bookId: bookId,
                friends: raters.keys.compactMap { names[$0] }.sorted { $0.localizedStandardCompare($1) == .orderedAscending },
                count: raters.count,
                average: raters.values.reduce(0, +) / Double(raters.count)
            )
        }
        return Array(picks.sorted {
            ($0.count, $0.average, -$0.bookId) > ($1.count, $1.average, -$1.bookId)
        }.prefix(pickLimit))
    }

    private static func annualYear(_ goal: Goal) -> Int? {
        guard goal.startDate.count >= 10, goal.endDate.count >= 10,
              let year = Int(goal.startDate.prefix(4)), goal.endDate.prefix(4) == goal.startDate.prefix(4),
              goal.startDate.dropFirst(4).prefix(6) == "-01-01", goal.endDate.dropFirst(4).prefix(6) == "-12-31" else { return nil }
        return year
    }

    private static func chunked(_ values: [Int], size: Int) -> [[Int]] {
        stride(from: 0, to: values.count, by: size).map { Array(values[$0..<min($0 + size, values.count)]) }
    }

    private static func pages<Page: Decodable, Row>(
        _ query: String,
        variables: [String: Any] = [:],
        limit: Int,
        check: () throws -> Void,
        rows: (Page) -> [Row]
    ) async throws -> [Row] {
        var collected: [Row] = []
        while collected.count < limit {
            var pageVariables = variables
            pageVariables["limit"] = min(pageSize, limit - collected.count)
            pageVariables["offset"] = collected.count
            let page: Page = try await HardcoverService.shared.performQuery(query, variables: pageVariables)
            try check()
            let pageRows = rows(page)
            collected += pageRows
            if pageRows.count < pageSize { break }
        }
        return collected
    }

    private struct GoalsPage: Decodable {
        struct Owner: Decodable { let goals: [Goal] }
        let me: [Owner]
    }

    private struct FollowingPage: Decodable {
        let followedUsers: [Followed]
    }

    private struct RatingsPage: Decodable {
        let userBooks: [Rating]
    }

    private static let goalsQuery = """
        query InsightsGoals($limit: Int!, $offset: Int!) {
            me {
                goals(where: {metric: {_eq: "book"}}, order_by: [{start_date: desc}, {id: desc}], limit: $limit, offset: $offset) {
                    id goal progress start_date end_date archived
                }
            }
        }
        """

    private static let followingQuery = """
        query InsightsFollowing($userId: Int!, $limit: Int!, $offset: Int!) {
            followed_users(where: {user_id: {_eq: $userId}}, order_by: {id: asc}, limit: $limit, offset: $offset) {
                followed_user_id
                followed_user { username }
            }
        }
        """

    private static let ratingsQuery = """
        query InsightsFriendRatings($users: [Int!]!, $books: [Int!]!, $minimum: numeric!, $privacy: Int!, $limit: Int!, $offset: Int!) {
            user_books(
                where: {user_id: {_in: $users}, book_id: {_in: $books}, rating: {_gte: $minimum},
                    privacy_setting_id: {_eq: $privacy}, user: {account_privacy_setting_id: {_eq: $privacy}}},
                order_by: {id: asc}, limit: $limit, offset: $offset
            ) {
                book_id user_id rating
            }
        }
        """
}
#endif
