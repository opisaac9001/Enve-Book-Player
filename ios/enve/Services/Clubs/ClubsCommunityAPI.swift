#if os(iOS)
import Foundation

extension ClubsStore {
    static let momentReportReasonLimit = 400

    private struct MomentReply: Encodable {
        let parentID: String
        let body: String
    }

    private struct MomentReaction: Encodable {
        let emoji: String
        let enabled: Bool
    }

    private struct UnreadCount: Decodable {
        let unreadCount: Int
    }

    private struct MarkedAll: Decodable {
        let marked: Int?
    }

    func moments(clubID: String, readID: String, filter: ClubMomentFilter = ClubMomentFilter(),
                 before: String? = nil) async throws -> ClubMomentsPage {
        var query: [URLQueryItem] = []
        if let kind = filter.kind {
            guard ClubMomentKind.composable.contains(kind) else { throw invalidRequest("Choose a moment kind.") }
            query.append(URLQueryItem(name: "kind", value: kind.rawValue))
        }
        if let checkpointID = filter.upToCheckpointID {
            query.append(URLQueryItem(name: "upTo", value: try pathSegment(checkpointID)))
        }
        if let before { query.append(URLQueryItem(name: "before", value: before)) }
        if filter.revealSpoilers { query.append(revealQuery) }
        return try await request(momentsPath(clubID, readID), query: query)
    }

    func momentThread(clubID: String, readID: String, momentID: String,
                      revealSpoilers: Bool = false) async throws -> ClubMomentThread {
        let path = try momentsPath(clubID, readID) + "/" + pathSegment(momentID)
        return try await request(path, query: revealSpoilers ? [revealQuery] : [])
    }

    func momentReplies(clubID: String, readID: String, momentID: String, after: String?,
                       revealSpoilers: Bool = false) async throws -> ClubMomentReplies {
        let path = try momentsPath(clubID, readID) + "/" + pathSegment(momentID) + "/replies"
        var query: [URLQueryItem] = []
        if let after { query.append(URLQueryItem(name: "after", value: after)) }
        if revealSpoilers { query.append(revealQuery) }
        return try await request(path, query: query)
    }

    @discardableResult
    func createMoment(clubID: String, readID: String, draft: ClubMomentDraft) async throws -> String {
        if let problem = draft.problem { throw invalidRequest(problem) }
        let created: ClubsAPI.ID = try await request(momentsPath(clubID, readID), method: "POST", body: draft)
        return created.id
    }

    @discardableResult
    func replyToMoment(clubID: String, readID: String, momentID: String, body: String) async throws -> String {
        if let problem = ClubMomentEdit(body: body).problem { throw invalidRequest(problem) }
        let reply = MomentReply(parentID: try pathSegment(momentID),
                                body: body.trimmingCharacters(in: .whitespacesAndNewlines).precomposedStringWithCanonicalMapping)
        let created: ClubsAPI.ID = try await request(momentsPath(clubID, readID), method: "POST", body: reply)
        return created.id
    }

    func editMoment(clubID: String, readID: String, momentID: String, edit: ClubMomentEdit) async throws {
        if let problem = edit.problem { throw invalidRequest(problem) }
        try await change(momentsPath(clubID, readID) + "/" + pathSegment(momentID), method: "PATCH", body: edit)
    }

    func deleteMoment(clubID: String, readID: String, momentID: String) async throws {
        try await change(momentsPath(clubID, readID) + "/" + pathSegment(momentID), method: "DELETE")
    }

    func setMomentReaction(clubID: String, readID: String, momentID: String, emoji: String, enabled: Bool) async throws {
        guard ClubReaction.choices.contains(emoji) else { throw invalidRequest("Choose a supported reaction.") }
        try await change(momentsPath(clubID, readID) + "/" + pathSegment(momentID) + "/reactions",
                         body: MomentReaction(emoji: emoji, enabled: enabled))
    }

    func reportMoment(clubID: String, readID: String, momentID: String, reason: String) async throws {
        let length = reason.clubCharacterCount
        guard (1...Self.momentReportReasonLimit).contains(length) else {
            throw invalidRequest("Describe the problem in up to \(Self.momentReportReasonLimit) characters.")
        }
        let trimmed = reason.trimmingCharacters(in: .whitespacesAndNewlines).precomposedStringWithCanonicalMapping
        try await change(momentsPath(clubID, readID) + "/" + pathSegment(momentID) + "/report", method: "POST",
                         body: ["reason": trimmed])
    }

    func notifications(before: String? = nil, unreadOnly: Bool = false) async throws -> ClubNotificationsPage {
        var query: [URLQueryItem] = []
        if let before { query.append(URLQueryItem(name: "before", value: before)) }
        if unreadOnly { query.append(URLQueryItem(name: "unread", value: "true")) }
        return try await request("notifications", query: query)
    }

    func unreadNotificationCount() async throws -> Int {
        let result: UnreadCount = try await request("notifications/unread")
        return max(0, result.unreadCount)
    }

    func markNotificationRead(_ notificationID: String) async throws {
        try await change("notifications/\(pathSegment(notificationID))/read")
    }

    @discardableResult
    func markAllNotificationsRead() async throws -> Int {
        let result: MarkedAll = try await request("notifications/read-all", method: "POST")
        return max(0, result.marked ?? 0)
    }

    func sessions(clubID: String, includePast: Bool = false) async throws -> ClubSessionsPage {
        try await request(sessionsPath(clubID), query: includePast ? [URLQueryItem(name: "past", value: "true")] : [])
    }

    /// Reading a session never marks the member present; only `sendPresenceHeartbeat` does.
    func session(clubID: String, sessionID: String) async throws -> ClubSessionDetail {
        try await request(sessionPath(clubID, sessionID))
    }

    @discardableResult
    func createSession(clubID: String, draft: ClubSessionDraft) async throws -> String {
        if let problem = draft.problem { throw invalidRequest(problem) }
        let created: ClubsAPI.ID = try await request(sessionsPath(clubID), method: "POST", body: draft)
        return created.id
    }

    func updateSession(clubID: String, sessionID: String, change: ClubSessionChange) async throws {
        try await self.change(sessionPath(clubID, sessionID), method: "PATCH", body: change)
    }

    func cancelSession(clubID: String, sessionID: String) async throws {
        try await change(sessionPath(clubID, sessionID), method: "DELETE")
    }

    func setRSVP(clubID: String, sessionID: String, status: ClubRSVPStatus?) async throws {
        let path = try sessionPath(clubID, sessionID) + "/rsvp"
        if let status {
            try await change(path, body: ["status": status.rawValue])
        } else {
            try await change(path, method: "DELETE")
        }
    }

    /// Joins or renews a 90-second presence lease.
    func sendPresenceHeartbeat(clubID: String, sessionID: String) async throws -> ClubPresenceLease {
        try await request(sessionPath(clubID, sessionID) + "/presence", method: "PUT")
    }

    func leaveSessionPresence(clubID: String, sessionID: String) async throws {
        try await change(sessionPath(clubID, sessionID) + "/presence", method: "DELETE")
    }

    func setRoom(clubID: String, sessionID: String, change: ClubRoomChange) async throws -> ClubRoomUpdate {
        if let problem = change.problem { throw invalidRequest(problem) }
        return try await request(sessionPath(clubID, sessionID) + "/room", method: "PUT", body: change)
    }

    private var revealQuery: URLQueryItem { URLQueryItem(name: "reveal", value: "true") }

    private func momentsPath(_ clubID: String, _ readID: String) throws -> String {
        try "clubs/\(pathSegment(clubID))/reads/\(pathSegment(readID))/moments"
    }

    private func sessionsPath(_ clubID: String) throws -> String {
        try "clubs/\(pathSegment(clubID))/events"
    }

    private func sessionPath(_ clubID: String, _ sessionID: String) throws -> String {
        try sessionsPath(clubID) + "/" + pathSegment(sessionID)
    }

    /// Server identifiers are UUIDs; anything else must not reshape the request path.
    private func pathSegment(_ id: String) throws -> String {
        let allowed = id.utf8.allSatisfy { byte in
            (48...57).contains(byte) || (65...90).contains(byte) || (97...122).contains(byte) || byte == 45
        }
        guard (1...64).contains(id.utf8.count), allowed else {
            throw ClubsResponseError(status: 404, message: "This club item is unavailable.")
        }
        return id
    }

    private func invalidRequest(_ message: String) -> ClubsResponseError {
        ClubsResponseError(status: 400, message: message)
    }
}
#endif
