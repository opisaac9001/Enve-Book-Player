#if os(iOS)
import Foundation
import Testing

@testable import enve

@MainActor
struct ClubsCommunityTests {
    private let rootID = "11111111-1111-4111-8111-111111111111"
    private let replyID = "22222222-2222-4222-8222-222222222222"
    private let readID = "33333333-3333-4333-8333-333333333333"
    private let checkpointID = "44444444-4444-4444-8444-444444444444"
    private let clubID = "55555555-5555-4555-8555-555555555555"

    private func decode<Value: Decodable>(_ type: Value.Type = Value.self, _ json: String) throws -> Value {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .millisecondsSince1970
        return try decoder.decode(Value.self, from: Data(json.utf8))
    }

    /// Mirrors ClubsAPI's request encoder so drafts are checked in their wire form.
    private func encoded(_ value: some Encodable) throws -> [String: Any] {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .custom { date, encoder in
            var container = encoder.singleValueContainer()
            try container.encode(Int64((date.timeIntervalSince1970 * 1000).rounded()))
        }
        return try #require(JSONSerialization.jsonObject(with: encoder.encode(value)) as? [String: Any])
    }

    private func moment(id: String? = nil, parentID: String? = nil, kind: String = "thought", gate: String = "none",
                        concealed: String = "false", body: String = "Loved this chapter", quote: String = "null",
                        passage: String = "null", isMine: Bool = false, createdAt: Int64 = 1_700_000_000_123) -> String {
        let parent = parentID.map { "\"\($0)\"" } ?? "null"
        return """
            {"id":"\(id ?? rootID)","readID":"\(readID)","parentID":\(parent),"kind":"\(kind)","authorID":"author-1","authorName":"Robin",
             "checkpointID":"\(checkpointID)","checkpointLabel":"Chapter 4","gate":"\(gate)","body":"\(body)","quote":\(quote),
             "createdAt":\(createdAt),"editedAt":null,"reactions":[{"emoji":"📚","accountID":"viewer"},{"emoji":"❤️","accountID":"other"}],
             "replyCount":3,"concealed":\(concealed),"isMine":\(isMine),"passage":\(passage),"futureField":{"nested":true}}
            """
    }

    @Test func concealedSpoilerNeverExposesContentEvenWhenPayloadCarriesIt() throws {
        let value = try decode(ClubMoment.self, moment(gate: "spoiler", concealed: "true", body: "SECRET-BODY",
                                                         quote: #""SECRET-QUOTE""#,
                                                         passage: #"{"copyID":"c","fileIndex":0,"locator":"SECRET-CFI","current":true}"#))
        #expect(value.isConcealed)
        #expect(value.body == nil && value.quote == nil && value.passage == nil)
        #expect(value.concealment == .spoiler(checkpointLabel: "Chapter 4"))
        #expect(value.concealment?.canRevealOnRequest == true)
        #expect(value.isEngageable)
        #expect(!value.canEdit(readArchived: false))
        var dumped = ""
        dump(value, to: &dumped)
        #expect(dumped.contains("SECRET") == false)
        let explanation = try #require(value.concealment?.explanation)
        #expect(explanation.contains("SECRET") == false)
    }

    @Test func concealedPredictionCannotBeRevealedOrEngaged() throws {
        let value = try decode(ClubMoment.self, moment(kind: "prediction", gate: "prediction", concealed: "true", body: ""))
        #expect(value.concealment == .prediction(checkpointLabel: "Chapter 4"))
        #expect(value.concealment?.canRevealOnRequest == false)
        #expect(!value.isEngageable)
        #expect(!value.canReact(isMember: true))
        #expect(!value.canReply(isMember: true, readArchived: false))
        #expect(value.canReport(isMember: true))
    }

    @Test func ownRevealedPredictionStaysLocked() throws {
        let value = try decode(ClubMoment.self, moment(kind: "prediction", gate: "prediction", body: "Twist ahead", isMine: true))
        #expect(value.body == "Twist ahead")
        #expect(!value.canEdit(readArchived: false))
        #expect(value.canDelete(canManage: false))
        #expect(!value.canReport(isMember: true))
    }

    @Test(arguments: ["", #""concealed":"no","#, #""concealed":null,"#])
    func missingOrMalformedConcealedFlagFailsClosed(flag: String) throws {
        let json = moment(gate: "spoiler", body: "SECRET-BODY").replacingOccurrences(of: #""concealed":false,"#, with: flag)
        let value = try decode(ClubMoment.self, json)
        #expect(value.isConcealed)
        #expect(value.body == nil)
    }

    @Test func unknownGateConcealedIsNotRevealable() throws {
        let value = try decode(ClubMoment.self, moment(kind: "poll", gate: "members-only", concealed: "true"))
        #expect(value.kind == .other("poll"))
        #expect(value.kind.displayName == "Moment")
        #expect(value.concealment == .unknown(checkpointLabel: "Chapter 4"))
        #expect(!value.isEngageable)
    }

    @Test func revealedPassageIsDisplayOnly() throws {
        let current = try decode(ClubMoment.self, moment(kind: "quote", quote: #""It was a dark night""#,
                                                           passage: #"{"copyID":"c","fileIndex":2,"locator":"epubcfi(/6/4)","current":true}"#))
        #expect(current.quote == "It was a dark night")
        #expect(current.passage == ClubMomentPassage(isCurrentCopy: true))
        let replaced = try decode(ClubMoment.self, moment(kind: "quote", quote: #""Quote""#,
                                                            passage: #"{"copyID":"c","fileIndex":null,"locator":null,"current":false}"#))
        #expect(replaced.passage?.isCurrentCopy == false)
    }

    @Test func momentsPageGroupsRepliesAndSkipsMalformedRows() throws {
        let page = try decode(ClubMomentsPage.self, """
            {"moments":[\(moment()),{"id":"broken"}],
             "replies":{"\(rootID)":[\(moment(id: replyID, parentID: rootID, kind: "reply"))],
                        "other":[\(moment(id: replyID, parentID: rootID, kind: "reply"))]},
             "before":"1700000000123.\(rootID)","archived":true,
             "viewer":{"completedCheckpointIDs":["\(checkpointID)"],"edition":{"label":"Paperback","updatedAt":1700000000000,
               "checkpoints":[{"checkpointID":"\(checkpointID)","chapter":"4","page":120,"audioSeconds":null}]}},
             "unexpected":[1,2,3]}
            """)
        #expect(page.moments.map(\.id) == [rootID])
        #expect(page.replies(to: page.moments[0]).map(\.id) == [replyID])
        #expect(page.replies["other"] == nil)
        #expect(page.before == "1700000000123.\(rootID)")
        #expect(page.archived)
        #expect(page.viewer?.completedCheckpointIDs == [checkpointID])
        #expect(page.viewer?.edition?.checkpoints.first?.page == 120)
        #expect(!page.moments[0].canReply(isMember: true, readArchived: page.archived))
    }

    @Test func replyCursorMatchesServerKeyset() throws {
        let reply = try decode(ClubMoment.self, moment(id: replyID, parentID: rootID, kind: "reply", createdAt: 1_700_000_000_999))
        #expect(reply.pageCursor == "1700000000999.\(replyID)")
        #expect(reply.isReply)
        #expect(!reply.canReply(isMember: true, readArchived: false))

        let replies = try decode(ClubMomentReplies.self, """
            {"replies":[\(moment(id: replyID, parentID: rootID, kind: "reply")),\(moment())],"after":"1700000000123.\(replyID)","replyCount":51}
            """)
        #expect(replies.replies.map(\.id) == [replyID])
        #expect(replies.after == "1700000000123.\(replyID)")
        #expect(replies.replyCount == 51)
    }

    @Test func threadDecodesFlattenedRootWithReplies() throws {
        var root = moment()
        root.removeLast()
        let thread = try decode(ClubMomentThread.self, root + """
            ,"replies":[\(moment(id: replyID, parentID: rootID, kind: "reply"))],"after":null}
            """)
        #expect(thread.moment.id == rootID)
        #expect(thread.replies.map(\.parentID) == [rootID])
        #expect(thread.after == nil)
    }

    @Test func reactionSummaryFollowsChoicesAndMarksViewer() throws {
        let value = try decode(ClubMoment.self, moment())
        let summary = value.reactionSummary(viewerID: "viewer")
        #expect(summary.map(\.emoji) == ["❤️", "📚"])
        #expect(summary.first { $0.emoji == "📚" }?.includesViewer == true)
        #expect(value.viewerReacted("📚", viewerID: "viewer"))
        #expect(!value.viewerReacted("❤️", viewerID: "viewer"))
    }

    private func notification(kind: String, target: String = "null", clubID: String? = "club-1", postID: String = "null",
                              rootID: String = "null", actor: String = "null", title: String = "Server title") -> String {
        let club = clubID.map { "\"\($0)\"" } ?? "null"
        return """
            {"id":"n-\(kind)","kind":"\(kind)","postID":\(postID),"rootID":\(rootID),"createdAt":1700000000000,"readAt":null,
             "clubID":\(club),"clubName":"Readers","title":"\(title)","actor":\(actor),"target":\(target)}
            """
    }

    @Test func notificationTargetsMapToDestinations() throws {
        let person = #"{"id":"acct-9","name":"Sam","username":null,"avatar":{"icon":"initials","palette":"ember"}}"#
        let cases: [(String, ClubNotificationDestination)] = [
            (notification(kind: "club_event", target: #"{"kind":"event","id":"event-1"}"#), .session(clubID: "club-1", sessionID: "event-1")),
            (notification(kind: "reminder_session", target: #"{"kind":"event","id":"event-2"}"#), .session(clubID: "club-1", sessionID: "event-2")),
            (notification(kind: "reminder_checkpoint", target: #"{"kind":"checkpoint","id":"cp-1","readID":"read-1"}"#),
             .checkpoint(clubID: "club-1", readID: "read-1", checkpointID: "cp-1")),
            (notification(kind: "reminder_checkpoint", target: #"{"kind":"checkpoint","id":"cp-1","readID":null}"#), .club(clubID: "club-1")),
            (notification(kind: "club_meeting_poll", target: #"{"kind":"meeting_poll","id":"mp-1"}"#), .meetingPoll(clubID: "club-1", pollID: "mp-1")),
            (notification(kind: "club_read"), .club(clubID: "club-1")),
            (notification(kind: "reply", postID: #""post-2""#, rootID: #""post-1""#), .socialPost(postID: "post-1")),
            (notification(kind: "mention", clubID: nil, postID: #""post-3""#), .socialPost(postID: "post-3")),
            (notification(kind: "follow_request", clubID: nil, actor: person), .profile(accountID: "acct-9")),
            (notification(kind: "club_event", target: #"{"kind":"event","id":"event-1"}"#, clubID: nil), ClubNotificationDestination.none),
            (notification(kind: "club_future", target: #"{"kind":"badge","id":"b-1"}"#), .club(clubID: "club-1")),
        ]
        for (json, expected) in cases {
            #expect(try decode(ClubNotification.self, json).destination == expected)
        }
    }

    @Test func notificationTitlesFallBackForUnknownKinds() throws {
        let unknown = try decode(ClubNotification.self, notification(kind: "club_trophy", title: ""))
        #expect(unknown.kind == .other("club_trophy"))
        #expect(unknown.displayTitle == "New activity in your club")
        let known = try decode(ClubNotification.self, notification(kind: "follow", clubID: nil))
        #expect(known.kind.isSocial)
        #expect(known.displayTitle == "Server title")
        #expect(known.isUnread)
    }

    @Test func notificationsPageKeepsValidRowsAndCursor() throws {
        let page = try decode(ClubNotificationsPage.self, """
            {"notifications":[\(notification(kind: "club_poll")),{"id":"bad"},\(notification(kind: "club_read"))],
             "before":"1700000000000.n-club_read","unreadCount":7}
            """)
        #expect(page.notifications.map(\.kind) == [.clubPoll, .clubRead])
        #expect(page.before == "1700000000000.n-club_read")
        #expect(page.unreadCount == 7)
    }

    private let start: Int64 = 1_700_003_600_000

    private func session(status: String = "scheduled", myRSVP: String = "\"going\"") -> String {
        """
        "id":"event-1","clubID":"\(clubID)","title":"Chapter chat","description":null,"startsAt":\(start),"durationMinutes":60,
        "createdBy":"host-1","createdAt":1700000000000,"updatedAt":1700000000000,"endsAt":\(start + 3_600_000),"status":"\(status)",
        "rsvp":{"going":2,"maybe":1,"declined":0},"myRSVP":\(myRSVP),"presenceCount":1,
        "discussion":{"clubID":"\(clubID)","readID":"\(readID)","threadID":"general"}
        """
    }

    @Test func sessionsListUsesServerClockForStatus() throws {
        let page = try decode(ClubSessionsPage.self, #"{"serverTime":1700000000000,"events":[{"# + session() + #"},{"id":"broken"}]}"#)
        let value = try #require(page.sessions.first)
        #expect(page.sessions.count == 1)
        #expect(page.clock.serverTime == Date(timeIntervalSince1970: 1_700_000_000))
        #expect(value.myRSVP == .going && value.rsvp.going == 2)
        #expect(value.discussion?.threadID == "general")
        let startDate = value.startsAt
        #expect(value.status(at: startDate.addingTimeInterval(-601)) == .scheduled)
        #expect(value.isLive(at: startDate.addingTimeInterval(-600)))
        #expect(value.status(at: value.endsAt) == .ended)
    }

    @Test func unknownSessionStatusAndRSVPAreTolerated() throws {
        let value = try decode(ClubSession.self, "{" + session(status: "postponed", myRSVP: "\"tentative\"") + "}")
        #expect(value.status == .other("postponed"))
        #expect(value.status(at: value.startsAt) == .other("postponed"))
        #expect(value.status.displayName == "Session")
        #expect(value.myRSVP == nil)
    }

    @Test func sessionDetailDecodesRoomParticipantsAndPresence() throws {
        let detail = try decode(ClubSessionDetail.self, "{" + session(status: "live") + """
            ,"serverTime":\(start),"participants":[{"accountID":"a","name":"Ana","status":"maybe"},{"accountID":"b","name":"Bo","status":"later"}],
            "present":[{"accountID":"a","name":"Ana","expiresAt":\(start + 90_000)}],
            "room":{"phase":"reading","phaseStartedAt":\(start),"phaseEndsAt":\(start + 600_000),"nextPhase":"discussion","version":4,"updatedAt":\(start)}}
            """)
        #expect(detail.session.id == "event-1")
        #expect(detail.participants.map(\.status) == [.maybe, nil])
        #expect(detail.present.map(\.id) == ["a"])
        #expect(detail.room?.phase == .reading && detail.room?.version == 4)
        #expect(detail.room?.remaining(at: detail.clock.serverTime) == 600)

        let legacy = try decode(ClubSessionDetail.self, "{" + session() + #","serverTime":1700000000000}"#)
        #expect(legacy.room == nil && legacy.participants.isEmpty)
    }

    @Test func roomResolvesTimersLikeTheServer() throws {
        let value = try decode(ClubSession.self, "{" + session(status: "live") + "}")
        let startDate = value.startsAt
        let reading = ClubRoom(phase: .reading, phaseStartedAt: startDate, phaseEndsAt: startDate.addingTimeInterval(600),
                               nextPhase: .discussion, version: 2, updatedAt: nil)
        #expect(reading.resolved(at: startDate.addingTimeInterval(300), in: value).phase == .reading)
        let afterReading = reading.resolved(at: startDate.addingTimeInterval(600), in: value)
        #expect(afterReading.phase == .discussion && afterReading.phaseEndsAt == nil && afterReading.version == 2)

        let discussion = ClubRoom(phase: .discussion, phaseStartedAt: startDate, phaseEndsAt: startDate.addingTimeInterval(60),
                                  nextPhase: .open, version: 3, updatedAt: nil)
        #expect(discussion.resolved(at: startDate.addingTimeInterval(61), in: value).phase == .open)

        let overrun = ClubRoom(phase: .reading, phaseStartedAt: startDate, phaseEndsAt: value.endsAt.addingTimeInterval(900),
                               nextPhase: .discussion, version: 1, updatedAt: nil)
        #expect(overrun.resolved(at: startDate, in: value).phaseEndsAt == value.endsAt)
        #expect(overrun.resolved(at: value.endsAt, in: value).phase == .ended)
        #expect(reading.resolved(at: startDate.addingTimeInterval(-601), in: value).phase == .open)

        let unknown = try decode(ClubRoom.self, #"{"phase":"lightning","phaseStartedAt":null,"phaseEndsAt":null,"nextPhase":null,"version":0,"updatedAt":null}"#)
        #expect(unknown.phase == .other("lightning") && unknown.phase.displayName == "Room")
    }

    @Test func serverClockOffsetsLocalTime() {
        let local = Date(timeIntervalSince1970: 1_000)
        let clock = ClubServerClock(serverTime: Date(timeIntervalSince1970: 5_000), receivedAt: local)
        #expect(clock.now(at: local.addingTimeInterval(30)) == Date(timeIntervalSince1970: 5_030))
        #expect(clock.remaining(until: Date(timeIntervalSince1970: 5_100), at: local.addingTimeInterval(40)) == 60)
        #expect(clock.remaining(until: Date(timeIntervalSince1970: 4_000), at: local) == 0)
    }

    @Test func presenceAndRoomResponsesCarryServerTime() throws {
        let lease = try decode(ClubPresenceLease.self, #"{"expiresAt":1700000090000,"serverTime":1700000000000}"#)
        #expect(lease.expiresAt.timeIntervalSince(lease.clock.serverTime) == 90)
        let update = try decode(ClubRoomUpdate.self, """
            {"room":{"phase":"open","phaseStartedAt":1700000000000,"phaseEndsAt":null,"nextPhase":null,"version":5,"updatedAt":1700000000000},
             "serverTime":1700000000000}
            """)
        #expect(update.room.version == 5 && update.room.remaining(at: update.clock.serverTime) == nil)
    }

    @Test func momentDraftsEncodeOnlyServerFields() throws {
        var draft = ClubMomentDraft(kind: .prediction, body: "  The butler did it  ", isSpoiler: true)
        #expect(draft.problem == "Choose the checkpoint that reveals this moment.")
        draft.checkpointID = checkpointID
        #expect(draft.problem == nil)
        let prediction = try encoded(draft)
        #expect(prediction["kind"] as? String == "prediction")
        #expect(prediction["body"] as? String == "The butler did it")
        #expect(prediction["isSpoiler"] == nil && prediction["quote"] == nil && prediction["passage"] == nil)

        let quote = try encoded(ClubMomentDraft(kind: .quote, body: "Wow", quote: "Call me Ishmael."))
        #expect(quote["quote"] as? String == "Call me Ishmael." && quote["isSpoiler"] as? Bool == false)
        #expect(ClubMomentDraft(kind: .reply, body: "Hi").problem != nil)
    }

    @Test func limitsCountUnicodeScalarsAfterNormalization() {
        let decomposed = String(repeating: "e\u{301}", count: ClubMomentDraft.bodyLimit)
        #expect(decomposed.clubCharacterCount == ClubMomentDraft.bodyLimit)
        #expect(ClubMomentDraft(body: decomposed).problem == nil)
        #expect(ClubMomentDraft(body: decomposed + "x").problem != nil)
        #expect(ClubMomentDraft(body: "ok", quote: String(repeating: "q", count: 601)).problem != nil)
        #expect(ClubMomentDraft(body: "   ").problem != nil)
    }

    @Test func momentEditResendsQuote() throws {
        let value = try decode(ClubMoment.self, moment(kind: "quote", quote: #""Original""#, isMine: true))
        let edit = ClubMomentEdit(moment: value)
        #expect(edit.quote == "Original")
        let body = try encoded(edit)
        #expect(body["quote"] as? String == "Original" && body["body"] as? String == "Loved this chapter")
        #expect(try encoded(ClubMomentEdit(body: "Reply text"))["quote"] == nil)
    }

    @Test func sessionChangeSendsOnlyEditedFields() throws {
        let value = try decode(ClubSession.self, "{" + session() + "}")
        #expect(ClubSessionDraft(session: value).change(from: value) == nil)

        var draft = ClubSessionDraft(session: value)
        draft.title = " Chapter chat, part two "
        let titleOnly = try encoded(try #require(draft.change(from: value)))
        #expect(titleOnly.keys.sorted() == ["title"])
        #expect(titleOnly["title"] as? String == "Chapter chat, part two")

        draft = ClubSessionDraft(session: value)
        draft.description = "Bring snacks"
        draft.durationMinutes = 90
        draft.startsAt = value.startsAt.addingTimeInterval(3600)
        let timing = try encoded(try #require(draft.change(from: value)))
        #expect(timing["startsAt"] as? Int64 == start + 3_600_000)
        #expect(timing["durationMinutes"] as? Int == 90 && timing["description"] as? String == "Bring snacks")

        let described = try decode(ClubSession.self, "{" + session().replacingOccurrences(of: #""description":null"#, with: #""description":"Old""#) + "}")
        var clearing = ClubSessionDraft(session: described)
        clearing.description = "  "
        let cleared = try encoded(try #require(clearing.change(from: described)))
        #expect(cleared.keys.sorted() == ["description"] && cleared["description"] is NSNull)

        #expect(ClubSessionDraft(title: "Chat", startsAt: .now, durationMinutes: 10).problem != nil)
        #expect(ClubSessionDraft(title: "", startsAt: .now).problem != nil)
    }

    @Test func roomChangesFollowTimerRules() throws {
        #expect(ClubRoomChange(phase: .reading, minutes: nil, version: 1).problem != nil)
        #expect(ClubRoomChange(phase: .reading, minutes: 181, version: 1).problem != nil)
        #expect(ClubRoomChange(phase: .ended, minutes: nil, version: 1).problem != nil)
        #expect(ClubRoomChange(phase: .discussion, minutes: nil, version: 1).problem == nil)
        let open = try encoded(ClubRoomChange(phase: .open, minutes: 25, version: 3))
        #expect(open.keys.sorted() == ["phase", "version"] && open["version"] as? Int == 3)
        let reading = try encoded(ClubRoomChange(phase: .reading, minutes: 25, version: 3))
        #expect(reading["phase"] as? String == "reading" && reading["minutes"] as? Int == 25)
    }
}

/// Runs only against the disposable local fixture server, when ENVE_CLUBS_NATIVE_FIXTURE names its synthetic fixture file.
@MainActor
@Suite(.enabled(if: ProcessInfo.processInfo.environment["ENVE_CLUBS_NATIVE_FIXTURE"] != nil))
struct ClubsCommunityFixtureTests {
    nonisolated static var fixturePath: String? { ProcessInfo.processInfo.environment["ENVE_CLUBS_NATIVE_FIXTURE"] }

    private struct Fixture: Decodable {
        struct Account: Decodable {
            let username: String
            let password: String
        }

        struct Club: Decodable {
            let clubID: String
            let readID: String
        }

        struct Reference: Decodable {
            let id: String
        }

        let url: String
        let reader: Account
        let club: Club
        let event: Reference
        let spoiler: Reference
        let prediction: Reference
    }

    @Test func readerUsesMomentsNotificationsAndSessions() async throws {
        let path = try #require(Self.fixturePath)
        let fixture = try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: URL(fileURLWithPath: path)))
        let origin = try ClubOrigin(validating: fixture.url)
        try #require(origin.url.scheme == "http" && origin.url.host == "127.0.0.1")
        let suiteName = "enve.clubs.fixture.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suiteName))
        let store = ClubsStore(profileID: "clubs-fixture-\(UUID().uuidString)", defaults: defaults,
                               instance: ClubInstance(origin: origin))
        try await store.signIn(username: fixture.reader.username, password: fixture.reader.password)
        let viewerID = try #require(store.account?.id)
        let clubID = fixture.club.clubID
        let readID = fixture.club.readID
        let sessionID = fixture.event.id
        var ownMoments: [String] = []
        var joined = false
        var touchedRSVP = false
        var originalRSVP: ClubRSVPStatus?
        var failure: (any Error)?

        do {
            let page = try await store.moments(clubID: clubID, readID: readID)
            for moment in page.moments + page.replies.values.flatMap({ $0 }) where moment.isConcealed {
                #expect(moment.body == nil && moment.quote == nil && moment.passage == nil)
            }
            let prediction = try #require(page.moments.first { $0.id == fixture.prediction.id })
            let spoiler = try #require(page.moments.first { $0.id == fixture.spoiler.id })
            #expect(prediction.isConcealed && spoiler.isConcealed)
            let attempt = try await store.momentThread(clubID: clubID, readID: readID, momentID: prediction.id, revealSpoilers: true)
            #expect(attempt.moment.isConcealed && attempt.moment.body == nil)
            let revealed = try await store.moments(clubID: clubID, readID: readID, filter: ClubMomentFilter(revealSpoilers: true))
            #expect(revealed.moments.first { $0.id == spoiler.id }?.isConcealed == false)

            let marker = "Native fixture moment \(UUID().uuidString.prefix(8))"
            let momentID = try await store.createMoment(clubID: clubID, readID: readID, draft: ClubMomentDraft(kind: .thought, body: marker))
            ownMoments.append(momentID)
            var thread = try await store.momentThread(clubID: clubID, readID: readID, momentID: momentID)
            #expect(thread.moment.isMine && thread.moment.body == marker)

            try await store.editMoment(clubID: clubID, readID: readID, momentID: momentID, edit: ClubMomentEdit(body: marker + " edited"))
            thread = try await store.momentThread(clubID: clubID, readID: readID, momentID: momentID)
            #expect(thread.moment.body == marker + " edited" && thread.moment.editedAt != nil)

            try await store.setMomentReaction(clubID: clubID, readID: readID, momentID: momentID, emoji: "📚", enabled: true)
            thread = try await store.momentThread(clubID: clubID, readID: readID, momentID: momentID)
            #expect(thread.moment.viewerReacted("📚", viewerID: viewerID))
            try await store.setMomentReaction(clubID: clubID, readID: readID, momentID: momentID, emoji: "📚", enabled: false)
            thread = try await store.momentThread(clubID: clubID, readID: readID, momentID: momentID)
            #expect(!thread.moment.viewerReacted("📚", viewerID: viewerID))

            let replyID = try await store.replyToMoment(clubID: clubID, readID: readID, momentID: momentID, body: "Native fixture reply")
            ownMoments.append(replyID)
            let replies = try await store.momentReplies(clubID: clubID, readID: readID, momentID: momentID, after: nil)
            #expect(replies.replies.contains { $0.id == replyID } && replies.replyCount >= 1)

            try await store.reportMoment(clubID: clubID, readID: readID, momentID: momentID, reason: "Native fixture report check")

            try await store.deleteMoment(clubID: clubID, readID: readID, momentID: replyID)
            ownMoments.removeAll { $0 == replyID }
            try await store.deleteMoment(clubID: clubID, readID: readID, momentID: momentID)
            ownMoments.removeAll { $0 == momentID }
            await #expect(throws: ClubsResponseError.self) {
                try await store.momentThread(clubID: clubID, readID: readID, momentID: momentID)
            }

            let inbox = try await store.notifications()
            if let first = inbox.notifications.first {
                try await store.markNotificationRead(first.id)
            }
            try await store.markAllNotificationsRead()
            #expect(try await store.unreadNotificationCount() == 0)

            let sessions = try await store.sessions(clubID: clubID)
            let listed = try #require(sessions.sessions.first { $0.id == sessionID })
            let first = try await store.session(clubID: clubID, sessionID: sessionID)
            originalRSVP = first.session.myRSVP
            let second = try await store.session(clubID: clubID, sessionID: sessionID)
            #expect(!first.present.contains { $0.accountID == viewerID })
            #expect(!second.present.contains { $0.accountID == viewerID })

            touchedRSVP = true
            let choice: ClubRSVPStatus = originalRSVP == .maybe ? .going : .maybe
            try await store.setRSVP(clubID: clubID, sessionID: sessionID, status: choice)
            #expect(try await store.session(clubID: clubID, sessionID: sessionID).session.myRSVP == choice)
            try await store.setRSVP(clubID: clubID, sessionID: sessionID, status: nil)
            #expect(try await store.session(clubID: clubID, sessionID: sessionID).session.myRSVP == nil)

            if listed.isLive(at: sessions.clock.now()) {
                joined = true
                let lease = try await store.sendPresenceHeartbeat(clubID: clubID, sessionID: sessionID)
                #expect(lease.expiresAt > lease.clock.serverTime)
                let present = try await store.session(clubID: clubID, sessionID: sessionID)
                #expect(present.present.contains { $0.accountID == viewerID })
                try await store.leaveSessionPresence(clubID: clubID, sessionID: sessionID)
                joined = false
                let left = try await store.session(clubID: clubID, sessionID: sessionID)
                #expect(!left.present.contains { $0.accountID == viewerID })
            } else {
                let error = await #expect(throws: ClubsResponseError.self) {
                    try await store.sendPresenceHeartbeat(clubID: clubID, sessionID: sessionID)
                }
                #expect(error?.code == "session_not_live")
            }
        } catch {
            failure = error
        }

        for id in ownMoments.reversed() {
            do { try await store.deleteMoment(clubID: clubID, readID: readID, momentID: id) } catch { Issue.record(error) }
        }
        if joined {
            do { try await store.leaveSessionPresence(clubID: clubID, sessionID: sessionID) } catch { Issue.record(error) }
        }
        if touchedRSVP {
            do { try await store.setRSVP(clubID: clubID, sessionID: sessionID, status: originalRSVP) } catch { Issue.record(error) }
        }
        do { try await store.signOut() } catch { Issue.record(error) }
        store.retire()
        defaults.removePersistentDomain(forName: suiteName)
        if let failure { throw failure }
    }
}
#endif
