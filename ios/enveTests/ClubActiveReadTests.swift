import Foundation
import Testing

@testable import enve

@MainActor
struct ClubActiveReadTests {
    @Test func discussionOpensAtTheFirstCheckpointTheMemberHasNotCompleted() throws {
        let details = try details(completions: [("member", "one"), ("member", "two"), ("host", "three")])
        #expect(ClubActiveRead.nextCheckpoint(in: details, accountID: "member")?.id == "three")
    }

    @Test func aNewMemberStartsAtTheFirstCheckpointAndACompletedPlanOpensGeneral() throws {
        let unread = try details(completions: [("host", "one")])
        #expect(ClubActiveRead.nextCheckpoint(in: unread, accountID: "member")?.id == "one")

        let noPlan = try details(checkpointIDs: [], completions: [])
        #expect(ClubActiveRead.nextCheckpoint(in: noPlan, accountID: "member") == nil)

        let finished = try details(completions: [("member", "one"), ("member", "two"), ("member", "three")])
        #expect(ClubActiveRead.nextCheckpoint(in: finished, accountID: "member") == nil)
    }

    private func details(
        checkpointIDs: [String] = ["one", "two", "three"],
        completions: [(account: String, checkpoint: String)]
    ) throws -> ClubReadDetails {
        let checkpoints = checkpointIDs.enumerated().map { index, id in
            #"{"id":"\#(id)","label":"Part \#(index + 1)","sortOrder":\#(index)}"#
        }
        let completed = completions.map {
            #"{"accountID":"\#($0.account)","checkpointID":"\#($0.checkpoint)","completedAt":0}"#
        }
        let json = """
            {
              "read": {"id": "read", "title": "Fixture", "createdAt": 0},
              "checkpoints": [\(checkpoints.joined(separator: ","))],
              "progress": [],
              "completions": [\(completed.joined(separator: ","))]
            }
            """
        return try JSONDecoder().decode(ClubReadDetails.self, from: Data(json.utf8))
    }
}
