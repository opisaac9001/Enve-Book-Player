import Foundation
import Testing

@testable import enve

@Suite(.timeLimit(.minutes(1)))
struct WebStoryFollowScheduleTests {
    private let now = Date(timeIntervalSince1970: 1_800_000_000)
    private let hour: TimeInterval = 3600
    private let day: TimeInterval = 86400

    @Test func unknownPublicationHistoryFallsBackToTwelveHours() {
        #expect(WebStoryFollowSchedule.nextCheck(after: now, failures: 0) == now.addingTimeInterval(12 * hour))
    }

    @Test func intervalIsAQuarterOfTheLongerOfGapAndSilence() {
        let recent = now.addingTimeInterval(-2 * day)
        #expect(WebStoryFollowSchedule.interval(at: now, lastPublishedAt: recent, publicationGap: 8 * day) == 2 * day)
        #expect(WebStoryFollowSchedule.interval(at: now, lastPublishedAt: recent, publicationGap: day) == day / 2)
        #expect(WebStoryFollowSchedule.interval(at: now, lastPublishedAt: recent, publicationGap: nil) == day / 2)
    }

    @Test func intervalIsClampedBetweenThreeHoursAndThirtyDays() {
        #expect(WebStoryFollowSchedule.interval(at: now, lastPublishedAt: now, publicationGap: hour) == 3 * hour)
        #expect(WebStoryFollowSchedule.interval(at: now, lastPublishedAt: now.addingTimeInterval(day), publicationGap: nil) == 12 * hour)
        #expect(WebStoryFollowSchedule.interval(at: now, lastPublishedAt: now.addingTimeInterval(-400 * day), publicationGap: nil) == 30 * day)
    }

    @Test func failuresBackOffExponentiallyFromOneHourToADay() {
        let last = now.addingTimeInterval(-40 * day)
        for (failures, delay) in [(1, hour), (2, 2 * hour), (3, 4 * hour), (5, 16 * hour), (6, day), (12, day)] {
            #expect(WebStoryFollowSchedule.nextCheck(after: now, failures: failures, lastPublishedAt: last, publicationGap: day) == now.addingTimeInterval(delay))
        }
    }

    @Test func recordedPublicationDatesDriveTheFollowSchedule() throws {
        var follow = try makeFollow()
        let dates = [-1.0, 0, .nan, .infinity] + [10, 7, 5, 4].map { now.timeIntervalSince1970 - Double($0) * day } + [now.timeIntervalSince1970 - 4 * day]
        follow.recordPublicationDates(dates)
        #expect(follow.lastPublishedAt == now.addingTimeInterval(-4 * day))
        #expect(follow.publicationGap == 2 * day)
        #expect(WebStoryFollowSchedule.nextCheck(for: follow, after: now) == now.addingTimeInterval(day))

        follow.failureCount = 2
        #expect(WebStoryFollowSchedule.nextCheck(for: follow, after: now) == now.addingTimeInterval(2 * hour))
    }

    @Test func invalidDatesLeaveTheExistingHistoryUntouched() throws {
        var follow = try makeFollow()
        follow.lastPublishedAt = now
        follow.publicationGap = day
        follow.recordPublicationDates([0, -5, .nan])
        #expect(follow.lastPublishedAt == now)
        #expect(follow.publicationGap == day)
    }

    private func makeFollow() throws -> WebStoryFollow {
        WebStoryFollow(
            id: UUID(), source: .feed(try #require(URL(string: "https://example.com/feed.xml"))),
            title: "Story", siteName: "example.com", nextCheckAt: now
        )
    }
}
