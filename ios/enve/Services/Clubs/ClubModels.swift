#if os(iOS)
import Foundation

struct ClubAccount: Codable, Equatable {
    let id: String
    let name: String
    var username: String?
}

struct ClubCredentials: Codable {
    var account: ClubAccount
    let token: String
    var recoveryKey: String?
}

enum ClubRole: String, Decodable {
    case member, host, admin
}

struct ClubAccountProfile: Decodable, Equatable {
    let id: String
    let name: String
    let username: String?
    let role: ClubRole?
    let canHost: Bool?
    let hasPassword: Bool?
    let recovered: Bool?

    private enum CodingKeys: String, CodingKey { case id, name, username, role, canHost, hasPassword, recovered }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(String.self, forKey: .id)
        name = try container.decode(String.self, forKey: .name)
        username = try container.decodeIfPresent(String.self, forKey: .username)
        role = try container.decodeIfPresent(String.self, forKey: .role).flatMap(ClubRole.init(rawValue:))
        canHost = try container.decodeIfPresent(Bool.self, forKey: .canHost)
        hasPassword = try container.decodeIfPresent(Bool.self, forKey: .hasPassword)
        recovered = try container.decodeIfPresent(Bool.self, forKey: .recovered)
    }
}

enum ClubIdentityProof {
    case currentPassword(String)
    case recoveryKey(String)
}

enum ClubRegistration: String, Codable {
    case open, invite, closed
}

struct ClubInstanceDiscovery: Codable, Equatable {
    let name: String
    let version: String
    let registration: ClubRegistration
    let features: Set<String>
    let sourceURL: URL?

    var supportsPasswords: Bool { features.contains("password-accounts") }
    var supportsRoles: Bool { features.contains("roles") }
    var supportsSignupInvitations: Bool { features.contains("signup-invitations") }
    var supportsBrowser: Bool { features.contains("browser-sessions") }
    var supportsHostedCopies: Bool { features.contains("hosted-copies") }

    private struct Wire: Decodable {
        let name: String?
        let `protocol`: String
        let version: String?
        let api: String
        let registration: String?
        let source: String?
        let features: [String]?
    }

    /// Servers predating registration policies accepted anyone.
    static func validated(_ data: Data) throws -> ClubInstanceDiscovery {
        let wire = try JSONDecoder().decode(Wire.self, from: data)
        guard wire.protocol == "book-club", wire.api == "/v1" else { throw URLError(.cannotParseResponse) }
        let registration = wire.registration.map { ClubRegistration(rawValue: $0) ?? .invite } ?? .open
        let source = wire.source.flatMap(URL.init(string:)).flatMap { url in
            ["https", "http"].contains(url.scheme?.lowercased()) && url.host != nil && url.user == nil ? url : nil
        }
        let features = (wire.features ?? []).prefix(200).filter { feature in
            feature.utf8.count <= 64 && feature.unicodeScalars.allSatisfy { $0.isASCII && !CharacterSet.controlCharacters.contains($0) }
        }
        return ClubInstanceDiscovery(name: sanitized(wire.name, limit: 60) ?? "Book club server",
                                     version: sanitized(wire.version, limit: 24) ?? "",
                                     registration: registration, features: Set(features), sourceURL: source)
    }

    private static func sanitized(_ value: String?, limit: Int) -> String? {
        let cleaned = (value ?? "").components(separatedBy: .controlCharacters).joined()
            .trimmingCharacters(in: .whitespacesAndNewlines)
        return cleaned.isEmpty ? nil : String(cleaned.prefix(limit))
    }
}

struct ClubInstance: Codable, Identifiable, Equatable {
    let origin: ClubOrigin
    var discovery: ClubInstanceDiscovery?
    var verifiedAt: Date?

    var id: ClubOrigin { origin }
    var isBuildDefault: Bool { origin == ClubOrigin.buildDefault }
}

struct ClubLinkedCopy {
    let store: ClubsStore
    let copy: ClubCopy
}

struct ClubSummary: Decodable, Identifiable {
    let id: String
    let name: String
    let ownerID: String
    let currentTitle: String?
    let currentReadID: String?
    let currentAuthor: String?
    let nextCheckpoint: NextCheckpoint?

    struct NextCheckpoint: Decodable {
        let label: String
        let dueAt: Date?
    }
}

struct ClubDetails: Decodable {
    let id: String
    let name: String
    let ownerID: String
    let members: [ClubAccount]
    let reads: [ClubRead]
    let activity: [ClubActivity]
    let blockedIDs: [String]

    var currentRead: ClubRead? { reads.first { $0.closedAt == nil } }
    var history: [ClubRead] { reads.filter { $0.closedAt != nil } }
}

struct ClubRead: Decodable, Identifiable, Hashable {
    let id: String
    let title: String
    let author: String?
    let series: String?
    let createdAt: Date
    let closedAt: Date?
}

struct ClubActivity: Decodable, Identifiable {
    let id: String
    let accountID: String?
    let memberName: String?
    let kind: String
    let label: String
    let createdAt: Date

    var description: String {
        let name = memberName ?? "A member"
        switch kind {
        case "readStarted": return "\(name) started \(label)"
        case "checkpoint": return "\(name) reached \(label)"
        case "pollClosed": return "\(name) closed the vote for \(label)"
        case "planChanged": return "\(name) updated the reading plan"
        default: return label
        }
    }
}

struct ClubCheckpoint: Decodable, Identifiable, Hashable {
    let id: String
    let label: String
    let chapterKey: String?
    let dueAt: Date?
    let trackPosition: Double?
    let sortOrder: Int
}

struct ClubCheckpointDraft: Encodable, Identifiable {
    var id = UUID()
    var label: String
    var chapterKey: String?
    var dueAt: Date?
    var trackPosition: Double?

    enum CodingKeys: String, CodingKey { case label, chapterKey, dueAt, trackPosition }
}

struct ClubReadDraft: Encodable {
    var title: String
    var author: String?
    var series: String?
    var checkpoints: [ClubCheckpointDraft]
    var pollID: String?
}

struct ClubSharing: Codable {
    let epoch: String?
    let presence: Bool
}

struct ClubPosition: Decodable {
    let accountID: String
    let fraction: Double
    let observedAt: Date
    let activeUntil: Date?
}

struct ClubCompletion: Decodable {
    let accountID: String
    let checkpointID: String
    let completedAt: Date
}

struct ClubReadDetails: Decodable {
    let read: ClubRead
    let checkpoints: [ClubCheckpoint]
    let progress: [ClubPosition]
    let completions: [ClubCompletion]
    let sharing: ClubSharing?
    let hostedCopy: ClubHostedCopy?

    func completed(by accountID: String) -> Set<String> {
        Set(completions.lazy.filter { $0.accountID == accountID }.map(\.checkpointID))
    }
}

struct ClubHostedCopy: Decodable {
    struct File: Decodable {
        let index: Int
        let name: String
        let bytes: Int64
        let contentType: String
    }

    let id: String
    let title: String
    let format: String
    let files: [File]
}

enum ClubHostedCopyDownloadProgress {
    case downloading(completed: Int, total: Int)
    case importing
}

struct ClubInvite: Decodable {
    let code: String
    let expiresAt: Date

    var displayCode: String { ClubInvitationLink.displayCode(code) }
}

struct ClubPost: Decodable, Identifiable {
    let id: String
    let authorID: String
    let authorName: String
    let parentID: String?
    let body: String
    let passage: String?
    let passageChapter: String?
    let createdAt: Date
    let reactions: [ClubReaction]
    let isSpoiler: Bool?
    let concealed: Bool?
}

struct ClubReaction: Decodable {
    let accountID: String
    let emoji: String

    static let choices = ["\u{2764}\u{FE0F}", "\u{1F602}", "\u{1F62E}", "\u{1F44F}", "\u{1F4DA}"]
}

struct ClubDiscussionLink: Decodable, Hashable {
    let clubID: String
    let readID: String
    let threadID: String
    let postID: String
}

struct ClubPosts: Decodable {
    let focusedPost: ClubPost?
    let posts: [ClubPost]
    let before: String?
    let archived: Bool
    let discussionTools: Bool?
    let prompt: ClubDiscussionPrompt?
}

struct ClubDiscussionPrompt: Decodable {
    let body: String
    let updatedAt: Date
}

struct ClubNomination: Decodable, Identifiable, Hashable {
    let id: String
    let name: String
    let author: String?
    let accountID: String?
    let memberName: String?
    let createdAt: Date
}

struct ClubPoll: Decodable, Identifiable {
    let id: String
    let name: String
    let createdAt: Date
    let closesAt: Date?
    let closedAt: Date?
    let winnerID: String?
    let startedReadID: String?
    let optionIDs: [String]
    let votes: [ClubVote]

    var isAcceptingVotes: Bool { closedAt == nil && (closesAt.map { $0 > .now } ?? true) }

    var leaders: Set<String> {
        let counts = Dictionary(grouping: votes, by: \.nominationID).mapValues(\.count)
        let high = counts.values.max() ?? 0
        return Set(optionIDs.filter { counts[$0, default: 0] == high })
    }
}

struct ClubVote: Decodable, Identifiable {
    var id: String { accountID }
    let accountID: String
    let nominationID: String
    let memberName: String
}

struct ClubNextUp: Decodable {
    let nominations: [ClubNomination]
    let polls: [ClubPoll]
}

struct ClubCopy: Codable {
    let clubID: String
    let readID: String
    var bookID: String
    var sharing: ClubSharing?
    var checkpointEnds: [String: Double] = [:]
    var checkpointOrder: [String] = []
    var checkpointKeys: [String: String] = [:]
}

struct ClubProgressUpdate: Codable {
    let epoch: String
    let fraction: Double
    let observedAt: Date
    let active: Bool
}
#endif
