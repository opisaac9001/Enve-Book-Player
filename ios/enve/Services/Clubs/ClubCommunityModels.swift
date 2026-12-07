#if os(iOS)
import Foundation

extension ClubInstanceDiscovery {
    var supportsReadingMoments: Bool { features.contains("reading-moments") }
    var supportsReadingSessions: Bool { features.contains("reading-sessions") }
    var supportsQuietRooms: Bool { features.contains("quiet-rooms") }
    var supportsNotifications: Bool { features.contains("notifications") }
}

extension String {
    /// Matches the server's limit counting: trimmed, NFC-normalized Unicode scalars.
    var clubCharacterCount: Int { clubNormalized.unicodeScalars.count }

    fileprivate var clubNormalized: String {
        trimmingCharacters(in: .whitespacesAndNewlines).precomposedStringWithCanonicalMapping
    }

    fileprivate var clubNonEmpty: String? {
        let value = clubNormalized
        return value.isEmpty ? nil : value
    }
}

extension ClubReaction: Equatable {
    static func == (lhs: ClubReaction, rhs: ClubReaction) -> Bool {
        lhs.accountID == rhs.accountID && lhs.emoji == rhs.emoji
    }
}

/// Decodes the well-formed elements of an array and skips the rest, so one malformed row cannot hide a whole page.
private struct ClubLossyArray<Element: Decodable>: Decodable {
    private struct Skipped: Decodable {
        init(from decoder: any Decoder) {}
    }

    let elements: [Element]

    init(from decoder: any Decoder) throws {
        var container = try decoder.unkeyedContainer()
        var elements: [Element] = []
        while !container.isAtEnd {
            if try container.decodeNil() { continue }
            if let element = try? container.decode(Element.self) {
                elements.append(element)
            } else {
                _ = try container.decode(Skipped.self)
            }
        }
        self.elements = elements
    }
}

private extension KeyedDecodingContainer {
    func lossy<Element: Decodable>(_ key: Key) -> [Element] {
        (try? decodeIfPresent(ClubLossyArray<Element>.self, forKey: key))?.elements ?? []
    }

    func optional<Value: Decodable>(_ type: Value.Type, _ key: Key) -> Value? {
        try? decodeIfPresent(type, forKey: key)
    }
}

struct ClubPerson: Decodable, Equatable, Identifiable {
    struct Avatar: Decodable, Equatable {
        let icon: String
        let palette: String
    }

    let id: String
    let name: String
    let username: String?
    let avatar: Avatar?

    private enum CodingKeys: String, CodingKey { case id, name, username, avatar }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(String.self, forKey: .id)
        name = try container.decode(String.self, forKey: .name)
        username = container.optional(String.self, .username)
        avatar = container.optional(Avatar.self, .avatar)
    }
}

struct ClubServerClock: Equatable {
    let serverTime: Date
    let receivedAt: Date

    init(serverTime: Date, receivedAt: Date) {
        self.serverTime = serverTime
        self.receivedAt = receivedAt
    }

    func now(at local: Date = .now) -> Date {
        serverTime.addingTimeInterval(local.timeIntervalSince(receivedAt))
    }

    func remaining(until date: Date, at local: Date = .now) -> TimeInterval {
        max(0, date.timeIntervalSince(now(at: local)))
    }

    fileprivate static func decode<Key: CodingKey>(from container: KeyedDecodingContainer<Key>, key: Key) throws -> ClubServerClock {
        ClubServerClock(serverTime: try container.decode(Date.self, forKey: key), receivedAt: .now)
    }
}

enum ClubMomentKind: Hashable, Decodable {
    case thought, quote, reaction, prediction, reply, other(String)

    static let composable: [ClubMomentKind] = [.thought, .quote, .reaction, .prediction]

    init(rawValue: String) {
        switch rawValue {
        case "thought": self = .thought
        case "quote": self = .quote
        case "reaction": self = .reaction
        case "prediction": self = .prediction
        case "reply": self = .reply
        default: self = .other(rawValue)
        }
    }

    init(from decoder: any Decoder) throws {
        self.init(rawValue: try decoder.singleValueContainer().decode(String.self))
    }

    var rawValue: String {
        switch self {
        case .thought: "thought"
        case .quote: "quote"
        case .reaction: "reaction"
        case .prediction: "prediction"
        case .reply: "reply"
        case .other(let value): value
        }
    }

    var displayName: String {
        switch self {
        case .thought: "Thought"
        case .quote: "Quote"
        case .reaction: "Reaction"
        case .prediction: "Prediction"
        case .reply: "Reply"
        case .other: "Moment"
        }
    }
}

enum ClubMomentGate: Hashable, Decodable {
    case none, spoiler, prediction, other(String)

    init(rawValue: String) {
        switch rawValue {
        case "none": self = .none
        case "spoiler": self = .spoiler
        case "prediction": self = .prediction
        default: self = .other(rawValue)
        }
    }

    init(from decoder: any Decoder) throws {
        self.init(rawValue: try decoder.singleValueContainer().decode(String.self))
    }

    var rawValue: String {
        switch self {
        case .none: "none"
        case .spoiler: "spoiler"
        case .prediction: "prediction"
        case .other(let value): value
        }
    }
}

enum ClubMomentConcealment: Hashable {
    case spoiler(checkpointLabel: String?)
    case prediction(checkpointLabel: String?)
    case unknown(checkpointLabel: String?)

    var checkpointLabel: String? {
        switch self {
        case .spoiler(let label), .prediction(let label), .unknown(let label): label
        }
    }

    /// Only spoilers open on request; predictions open solely through the check-in or when the read closes.
    var canRevealOnRequest: Bool {
        if case .spoiler = self { return true }
        return false
    }

    var explanation: String {
        let place = checkpointLabel.map { "“\($0)”" } ?? "its checkpoint"
        switch self {
        case .spoiler: return "Spoiler for \(place). Check in there to see it, or choose to reveal spoilers."
        case .prediction: return "Prediction hidden until you check in at \(place) or the read ends."
        case .unknown: return "Hidden until you reach \(place)."
        }
    }
}

/// Passage anchors are shown as text only; the locator belongs to the web reader's copy, so nothing here navigates a native edition.
struct ClubMomentPassage: Equatable {
    let isCurrentCopy: Bool

    var explanation: String {
        isCurrentCopy
            ? "Passage from the club’s shared copy."
            : "Passage from an earlier club copy that has since been replaced."
    }
}

struct ClubMomentReactionSummary: Identifiable, Equatable {
    let emoji: String
    let count: Int
    let includesViewer: Bool

    var id: String { emoji }
}

struct ClubMoment: Decodable, Identifiable, Equatable {
    let id: String
    let readID: String
    let parentID: String?
    let kind: ClubMomentKind
    let gate: ClubMomentGate
    let authorID: String
    let authorName: String
    let checkpointID: String?
    let checkpointLabel: String?
    let createdAt: Date
    let editedAt: Date?
    let replyCount: Int
    let isMine: Bool
    let reactions: [ClubReaction]
    let isConcealed: Bool
    private let createdAtMilliseconds: Int64
    // Never populated for a concealed moment, whatever the payload carried.
    private let unconcealedBody: String?
    private let unconcealedQuote: String?
    private let unconcealedPassage: ClubMomentPassage?

    private enum CodingKeys: String, CodingKey {
        case id, readID, parentID, kind, gate, authorID, authorName, checkpointID, checkpointLabel
        case createdAt, editedAt, replyCount, isMine, reactions, concealed, body, quote, passage
    }

    private struct WirePassage: Decodable {
        let current: Bool?
    }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(String.self, forKey: .id)
        readID = try container.decode(String.self, forKey: .readID)
        parentID = container.optional(String.self, .parentID)
        kind = try container.decode(ClubMomentKind.self, forKey: .kind)
        gate = container.optional(ClubMomentGate.self, .gate) ?? .other("")
        authorID = try container.decode(String.self, forKey: .authorID)
        authorName = container.optional(String.self, .authorName) ?? "A member"
        checkpointID = container.optional(String.self, .checkpointID)
        checkpointLabel = container.optional(String.self, .checkpointLabel)
        createdAtMilliseconds = try container.decode(Int64.self, forKey: .createdAt)
        createdAt = Date(timeIntervalSince1970: Double(createdAtMilliseconds) / 1000)
        editedAt = container.optional(Date.self, .editedAt)
        replyCount = max(0, container.optional(Int.self, .replyCount) ?? 0)
        isMine = container.optional(Bool.self, .isMine) ?? false
        reactions = container.lossy(.reactions)
        // A missing or malformed flag fails closed.
        isConcealed = container.optional(Bool.self, .concealed) ?? true
        if isConcealed {
            unconcealedBody = nil
            unconcealedQuote = nil
            unconcealedPassage = nil
        } else {
            unconcealedBody = container.optional(String.self, .body).flatMap(\.clubNonEmpty)
            unconcealedQuote = container.optional(String.self, .quote).flatMap(\.clubNonEmpty)
            unconcealedPassage = container.optional(WirePassage.self, .passage)
                .map { ClubMomentPassage(isCurrentCopy: $0.current == true) }
        }
    }

    var body: String? { isConcealed ? nil : unconcealedBody }
    var quote: String? { isConcealed ? nil : unconcealedQuote }
    var passage: ClubMomentPassage? { isConcealed ? nil : unconcealedPassage }
    var isReply: Bool { parentID != nil }

    var concealment: ClubMomentConcealment? {
        guard isConcealed else { return nil }
        switch gate {
        case .spoiler: return .spoiler(checkpointLabel: checkpointLabel)
        case .prediction: return .prediction(checkpointLabel: checkpointLabel)
        case .none, .other: return .unknown(checkpointLabel: checkpointLabel)
        }
    }

    /// The server refuses replies and reactions on a moment whose prediction is still sealed; spoilers stay engageable.
    var isEngageable: Bool {
        guard isConcealed else { return true }
        return gate == .spoiler
    }

    /// Keyset cursor in the server's `<createdAt>.<id>` form.
    var pageCursor: String { "\(createdAtMilliseconds).\(id)" }

    func reactionSummary(viewerID: String?) -> [ClubMomentReactionSummary] {
        let grouped = Dictionary(grouping: reactions, by: \.emoji)
        let order = ClubReaction.choices + grouped.keys.filter { !ClubReaction.choices.contains($0) }.sorted()
        return order.compactMap { emoji in
            guard let entries = grouped[emoji], !entries.isEmpty else { return nil }
            return ClubMomentReactionSummary(emoji: emoji, count: Set(entries.map(\.accountID)).count,
                                             includesViewer: viewerID.map { id in entries.contains { $0.accountID == id } } ?? false)
        }
    }

    func viewerReacted(_ emoji: String, viewerID: String?) -> Bool {
        guard let viewerID else { return false }
        return reactions.contains { $0.emoji == emoji && $0.accountID == viewerID }
    }

    func canEdit(readArchived: Bool) -> Bool {
        isMine && !isConcealed && !readArchived && kind != .prediction && gate != .prediction
    }

    func canDelete(canManage: Bool) -> Bool { isMine || canManage }

    func canReport(isMember: Bool) -> Bool { isMember && !isMine }

    func canReact(isMember: Bool) -> Bool { isMember && isEngageable }

    func canReply(isMember: Bool, readArchived: Bool) -> Bool {
        isMember && !readArchived && !isReply && isEngageable
    }
}

struct ClubEditionCheckpoint: Decodable, Equatable {
    let checkpointID: String
    let chapter: String?
    let page: Int?
    let audioSeconds: Int?
}

struct ClubEdition: Decodable, Equatable {
    let label: String
    let updatedAt: Date?
    let checkpoints: [ClubEditionCheckpoint]

    private enum CodingKeys: String, CodingKey { case label, updatedAt, checkpoints }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        label = try container.decode(String.self, forKey: .label)
        updatedAt = container.optional(Date.self, .updatedAt)
        checkpoints = container.lossy(.checkpoints)
    }
}

struct ClubMomentViewer: Decodable, Equatable {
    let completedCheckpointIDs: [String]
    let edition: ClubEdition?

    private enum CodingKeys: String, CodingKey { case completedCheckpointIDs, edition }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        completedCheckpointIDs = container.lossy(.completedCheckpointIDs)
        edition = container.optional(ClubEdition.self, .edition)
    }
}

struct ClubMomentsPage: Decodable {
    let moments: [ClubMoment]
    let replies: [String: [ClubMoment]]
    let before: String?
    let archived: Bool
    let viewer: ClubMomentViewer?

    private enum CodingKeys: String, CodingKey { case moments, replies, before, archived, viewer }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        moments = (try container.decode(ClubLossyArray<ClubMoment>.self, forKey: .moments)).elements.filter { !$0.isReply }
        let grouped = container.optional([String: ClubLossyArray<ClubMoment>].self, .replies) ?? [:]
        replies = grouped.reduce(into: [:]) { result, entry in
            let matching = entry.value.elements.filter { $0.parentID == entry.key }
            if !matching.isEmpty { result[entry.key] = matching }
        }
        before = container.optional(String.self, .before)
        archived = container.optional(Bool.self, .archived) ?? false
        viewer = container.optional(ClubMomentViewer.self, .viewer)
    }

    func replies(to moment: ClubMoment) -> [ClubMoment] { replies[moment.id] ?? [] }
}

/// The wire flattens the root moment's fields beside its first reply page.
struct ClubMomentThread: Decodable {
    let moment: ClubMoment
    let replies: [ClubMoment]
    let after: String?

    private enum CodingKeys: String, CodingKey { case replies, after }

    init(from decoder: any Decoder) throws {
        moment = try ClubMoment(from: decoder)
        let container = try decoder.container(keyedBy: CodingKeys.self)
        let rootID = moment.id
        replies = (container.lossy(.replies) as [ClubMoment]).filter { $0.parentID == rootID }
        after = container.optional(String.self, .after)
    }
}

struct ClubMomentReplies: Decodable {
    let replies: [ClubMoment]
    let after: String?
    let replyCount: Int

    private enum CodingKeys: String, CodingKey { case replies, after, replyCount }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        replies = (container.lossy(.replies) as [ClubMoment]).filter(\.isReply)
        after = container.optional(String.self, .after)
        replyCount = max(0, container.optional(Int.self, .replyCount) ?? 0)
    }
}

struct ClubMomentFilter: Equatable {
    var kind: ClubMomentKind?
    var upToCheckpointID: String?
    var revealSpoilers: Bool

    init(kind: ClubMomentKind? = nil, upToCheckpointID: String? = nil, revealSpoilers: Bool = false) {
        self.kind = kind
        self.upToCheckpointID = upToCheckpointID
        self.revealSpoilers = revealSpoilers
    }
}

struct ClubMomentDraft: Encodable, Equatable {
    static let bodyLimit = 1000
    static let quoteLimit = 600

    var kind: ClubMomentKind
    var body: String
    var quote: String
    var checkpointID: String?
    var isSpoiler: Bool

    init(kind: ClubMomentKind = .thought, body: String = "", quote: String = "", checkpointID: String? = nil, isSpoiler: Bool = false) {
        self.kind = kind
        self.body = body
        self.quote = quote
        self.checkpointID = checkpointID
        self.isSpoiler = isSpoiler
    }

    var requiresCheckpoint: Bool { kind == .prediction || isSpoiler }

    var problem: String? {
        guard ClubMomentKind.composable.contains(kind) else { return "Choose a moment kind." }
        let length = body.clubCharacterCount
        if length == 0 { return "Write something to share." }
        if length > Self.bodyLimit { return "Keep the moment to \(Self.bodyLimit) characters." }
        if quote.clubCharacterCount > Self.quoteLimit { return "Keep the quote to \(Self.quoteLimit) characters." }
        if requiresCheckpoint && checkpointID == nil { return "Choose the checkpoint that reveals this moment." }
        return nil
    }

    private enum CodingKeys: String, CodingKey { case kind, body, quote, checkpointID, isSpoiler }

    func encode(to encoder: any Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(kind.rawValue, forKey: .kind)
        try container.encode(body.clubNormalized, forKey: .body)
        try container.encodeIfPresent(quote.clubNonEmpty, forKey: .quote)
        try container.encodeIfPresent(checkpointID, forKey: .checkpointID)
        if kind != .prediction { try container.encode(isSpoiler, forKey: .isSpoiler) }
    }
}

/// Resends the quote because the server clears an omitted one; anchored passages keep theirs server-side.
struct ClubMomentEdit: Encodable, Equatable {
    var body: String
    var quote: String

    init(body: String, quote: String = "") {
        self.body = body
        self.quote = quote
    }

    init(moment: ClubMoment) {
        self.init(body: moment.body ?? "", quote: moment.quote ?? "")
    }

    var problem: String? {
        let length = body.clubCharacterCount
        if length == 0 { return "Write something to share." }
        if length > ClubMomentDraft.bodyLimit { return "Keep the moment to \(ClubMomentDraft.bodyLimit) characters." }
        if quote.clubCharacterCount > ClubMomentDraft.quoteLimit { return "Keep the quote to \(ClubMomentDraft.quoteLimit) characters." }
        return nil
    }

    private enum CodingKeys: String, CodingKey { case body, quote }

    func encode(to encoder: any Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(body.clubNormalized, forKey: .body)
        try container.encodeIfPresent(quote.clubNonEmpty, forKey: .quote)
    }
}

enum ClubNotificationKind: Hashable {
    case reply, mention, follow, followRequest, followAccepted
    case clubPoll, clubRead, clubEvent, clubEventChanged, clubMoment, clubMeetingPoll
    case reminderSession, reminderCheckpoint
    case other(String)

    init(rawValue: String) {
        switch rawValue {
        case "reply": self = .reply
        case "mention": self = .mention
        case "follow": self = .follow
        case "follow_request": self = .followRequest
        case "follow_accepted": self = .followAccepted
        case "club_poll": self = .clubPoll
        case "club_read": self = .clubRead
        case "club_event": self = .clubEvent
        case "club_event_changed": self = .clubEventChanged
        case "club_moment": self = .clubMoment
        case "club_meeting_poll": self = .clubMeetingPoll
        case "reminder_session": self = .reminderSession
        case "reminder_checkpoint": self = .reminderCheckpoint
        default: self = .other(rawValue)
        }
    }

    var rawValue: String {
        switch self {
        case .reply: "reply"
        case .mention: "mention"
        case .follow: "follow"
        case .followRequest: "follow_request"
        case .followAccepted: "follow_accepted"
        case .clubPoll: "club_poll"
        case .clubRead: "club_read"
        case .clubEvent: "club_event"
        case .clubEventChanged: "club_event_changed"
        case .clubMoment: "club_moment"
        case .clubMeetingPoll: "club_meeting_poll"
        case .reminderSession: "reminder_session"
        case .reminderCheckpoint: "reminder_checkpoint"
        case .other(let value): value
        }
    }

    var fallbackTitle: String {
        switch self {
        case .reply: "Someone replied to your post"
        case .mention: "You were mentioned"
        case .follow: "You have a new follower"
        case .followRequest: "Someone asked to follow you"
        case .followAccepted: "Your follow request was accepted"
        case .clubPoll: "A new poll is open in your club"
        case .clubRead: "Your club started a new read"
        case .clubEvent: "A reading session was scheduled"
        case .clubEventChanged: "A reading session changed"
        case .clubMoment: "A new reading moment was shared"
        case .clubMeetingPoll: "Your club is choosing a meeting time"
        case .reminderSession: "A reading session starts soon"
        case .reminderCheckpoint: "A checkpoint is due soon"
        case .other: "New activity in your club"
        }
    }

    var isSocial: Bool {
        switch self {
        case .reply, .mention, .follow, .followRequest, .followAccepted: true
        default: false
        }
    }
}

enum ClubNotificationTarget: Hashable, Decodable {
    case event(id: String)
    case checkpoint(id: String, readID: String?)
    case meetingPoll(id: String)
    case other(kind: String, id: String)

    private enum CodingKeys: String, CodingKey { case kind, id, readID }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        let kind = try container.decode(String.self, forKey: .kind)
        let id = try container.decode(String.self, forKey: .id)
        switch kind {
        case "event": self = .event(id: id)
        case "checkpoint": self = .checkpoint(id: id, readID: container.optional(String.self, .readID))
        case "meeting_poll": self = .meetingPoll(id: id)
        default: self = .other(kind: kind, id: id)
        }
    }
}

enum ClubNotificationDestination: Hashable {
    case session(clubID: String, sessionID: String)
    case checkpoint(clubID: String, readID: String, checkpointID: String)
    case meetingPoll(clubID: String, pollID: String)
    case club(clubID: String)
    case socialPost(postID: String)
    case profile(accountID: String)
    case none
}

struct ClubNotification: Decodable, Identifiable, Equatable {
    let id: String
    let kind: ClubNotificationKind
    let createdAt: Date
    let readAt: Date?
    let clubID: String?
    let clubName: String?
    let postID: String?
    let rootID: String?
    let actor: ClubPerson?
    let target: ClubNotificationTarget?
    private let serverTitle: String?

    private enum CodingKeys: String, CodingKey {
        case id, kind, createdAt, readAt, clubID, clubName, postID, rootID, actor, target, title
    }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(String.self, forKey: .id)
        kind = ClubNotificationKind(rawValue: try container.decode(String.self, forKey: .kind))
        createdAt = try container.decode(Date.self, forKey: .createdAt)
        readAt = container.optional(Date.self, .readAt)
        clubID = container.optional(String.self, .clubID)
        clubName = container.optional(String.self, .clubName)
        postID = container.optional(String.self, .postID)
        rootID = container.optional(String.self, .rootID)
        actor = container.optional(ClubPerson.self, .actor)
        target = container.optional(ClubNotificationTarget.self, .target)
        serverTitle = container.optional(String.self, .title).flatMap(\.clubNonEmpty)
    }

    var isUnread: Bool { readAt == nil }
    var displayTitle: String { serverTitle ?? kind.fallbackTitle }

    var destination: ClubNotificationDestination {
        switch target {
        case .event(let id)?:
            if let clubID { return .session(clubID: clubID, sessionID: id) }
        case .checkpoint(let id, let readID?)?:
            if let clubID { return .checkpoint(clubID: clubID, readID: readID, checkpointID: id) }
        case .meetingPoll(let id)?:
            if let clubID { return .meetingPoll(clubID: clubID, pollID: id) }
        case .checkpoint(_, nil)?, .other?, nil:
            break
        }
        switch kind {
        case .reply, .mention:
            if let post = rootID ?? postID { return .socialPost(postID: post) }
        case .follow, .followRequest, .followAccepted:
            if let actor { return .profile(accountID: actor.id) }
        default:
            break
        }
        guard let clubID else { return ClubNotificationDestination.none }
        return .club(clubID: clubID)
    }
}

struct ClubNotificationsPage: Decodable {
    let notifications: [ClubNotification]
    let before: String?
    let unreadCount: Int

    private enum CodingKeys: String, CodingKey { case notifications, before, unreadCount }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        notifications = (try container.decode(ClubLossyArray<ClubNotification>.self, forKey: .notifications)).elements
        before = container.optional(String.self, .before)
        unreadCount = max(0, container.optional(Int.self, .unreadCount) ?? 0)
    }
}

enum ClubSessionStatus: Hashable, Decodable {
    case scheduled, live, ended, other(String)

    init(rawValue: String) {
        switch rawValue {
        case "scheduled": self = .scheduled
        case "live": self = .live
        case "ended": self = .ended
        default: self = .other(rawValue)
        }
    }

    init(from decoder: any Decoder) throws {
        self.init(rawValue: try decoder.singleValueContainer().decode(String.self))
    }

    var rawValue: String {
        switch self {
        case .scheduled: "scheduled"
        case .live: "live"
        case .ended: "ended"
        case .other(let value): value
        }
    }

    var displayName: String {
        switch self {
        case .scheduled: "Scheduled"
        case .live: "Live now"
        case .ended: "Ended"
        case .other: "Session"
        }
    }
}

enum ClubRSVPStatus: String, CaseIterable, Hashable, Codable {
    case going, maybe, declined

    var displayName: String {
        switch self {
        case .going: "Going"
        case .maybe: "Maybe"
        case .declined: "Can’t make it"
        }
    }
}

struct ClubRSVPCounts: Decodable, Equatable {
    let going: Int
    let maybe: Int
    let declined: Int

    static let zero = ClubRSVPCounts(going: 0, maybe: 0, declined: 0)

    private init(going: Int, maybe: Int, declined: Int) {
        self.going = going
        self.maybe = maybe
        self.declined = declined
    }

    private enum CodingKeys: String, CodingKey { case going, maybe, declined }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        going = max(0, container.optional(Int.self, .going) ?? 0)
        maybe = max(0, container.optional(Int.self, .maybe) ?? 0)
        declined = max(0, container.optional(Int.self, .declined) ?? 0)
    }
}

struct ClubSessionDiscussion: Decodable, Hashable {
    let clubID: String
    let readID: String
    let threadID: String
}

struct ClubSession: Decodable, Identifiable, Equatable {
    /// Members may join this long before the start.
    static let earlyJoin: TimeInterval = 600

    let id: String
    let clubID: String
    let title: String
    let description: String?
    let startsAt: Date
    let endsAt: Date
    let durationMinutes: Int
    let createdBy: String?
    let createdAt: Date
    let updatedAt: Date
    let status: ClubSessionStatus
    let rsvp: ClubRSVPCounts
    let myRSVP: ClubRSVPStatus?
    let presenceCount: Int
    let discussion: ClubSessionDiscussion?

    private enum CodingKeys: String, CodingKey {
        case id, clubID, title, description, startsAt, endsAt, durationMinutes, createdBy, createdAt, updatedAt
        case status, rsvp, myRSVP, presenceCount, discussion
    }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(String.self, forKey: .id)
        clubID = try container.decode(String.self, forKey: .clubID)
        title = try container.decode(String.self, forKey: .title)
        description = container.optional(String.self, .description).flatMap(\.clubNonEmpty)
        startsAt = try container.decode(Date.self, forKey: .startsAt)
        durationMinutes = try container.decode(Int.self, forKey: .durationMinutes)
        endsAt = container.optional(Date.self, .endsAt) ?? startsAt.addingTimeInterval(TimeInterval(durationMinutes) * 60)
        createdBy = container.optional(String.self, .createdBy)
        createdAt = try container.decode(Date.self, forKey: .createdAt)
        updatedAt = container.optional(Date.self, .updatedAt) ?? createdAt
        status = container.optional(ClubSessionStatus.self, .status) ?? .other("")
        rsvp = container.optional(ClubRSVPCounts.self, .rsvp) ?? .zero
        myRSVP = container.optional(String.self, .myRSVP).flatMap(ClubRSVPStatus.init(rawValue:))
        presenceCount = max(0, container.optional(Int.self, .presenceCount) ?? 0)
        discussion = container.optional(ClubSessionDiscussion.self, .discussion)
    }

    /// Recomputed from the stored times with the server's rule; a status this build doesn't know is kept as sent.
    func status(at serverNow: Date) -> ClubSessionStatus {
        if case .other = status { return status }
        if serverNow >= endsAt { return .ended }
        if serverNow >= startsAt.addingTimeInterval(-Self.earlyJoin) { return .live }
        return .scheduled
    }

    func isLive(at serverNow: Date) -> Bool { status(at: serverNow) == .live }
}

struct ClubSessionsPage: Decodable {
    let sessions: [ClubSession]
    let clock: ClubServerClock

    private enum CodingKeys: String, CodingKey { case events, serverTime }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        clock = try ClubServerClock.decode(from: container, key: .serverTime)
        sessions = (try container.decode(ClubLossyArray<ClubSession>.self, forKey: .events)).elements
    }
}

enum ClubRoomPhase: Hashable, Decodable {
    case open, reading, discussion, ended, other(String)

    static let settable: [ClubRoomPhase] = [.open, .reading, .discussion]

    init(rawValue: String) {
        switch rawValue {
        case "open": self = .open
        case "reading": self = .reading
        case "discussion": self = .discussion
        case "ended": self = .ended
        default: self = .other(rawValue)
        }
    }

    init(from decoder: any Decoder) throws {
        self.init(rawValue: try decoder.singleValueContainer().decode(String.self))
    }

    var rawValue: String {
        switch self {
        case .open: "open"
        case .reading: "reading"
        case .discussion: "discussion"
        case .ended: "ended"
        case .other(let value): value
        }
    }

    var displayName: String {
        switch self {
        case .open: "Open room"
        case .reading: "Quiet reading"
        case .discussion: "Discussion"
        case .ended: "Ended"
        case .other: "Room"
        }
    }
}

struct ClubRoom: Decodable, Equatable {
    let phase: ClubRoomPhase
    let phaseStartedAt: Date?
    let phaseEndsAt: Date?
    let nextPhase: ClubRoomPhase?
    let version: Int
    let updatedAt: Date?

    init(phase: ClubRoomPhase, phaseStartedAt: Date?, phaseEndsAt: Date?, nextPhase: ClubRoomPhase?, version: Int, updatedAt: Date?) {
        self.phase = phase
        self.phaseStartedAt = phaseStartedAt
        self.phaseEndsAt = phaseEndsAt
        self.nextPhase = nextPhase
        self.version = version
        self.updatedAt = updatedAt
    }

    private enum CodingKeys: String, CodingKey { case phase, phaseStartedAt, phaseEndsAt, nextPhase, version, updatedAt }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        phase = try container.decode(ClubRoomPhase.self, forKey: .phase)
        phaseStartedAt = container.optional(Date.self, .phaseStartedAt)
        phaseEndsAt = container.optional(Date.self, .phaseEndsAt)
        nextPhase = container.optional(ClubRoomPhase.self, .nextPhase)
        version = try container.decode(Int.self, forKey: .version)
        updatedAt = container.optional(Date.self, .updatedAt)
    }

    /// Applies the server's read-time transitions locally so a countdown can roll over before the next refresh.
    func resolved(at serverNow: Date, in session: ClubSession) -> ClubRoom {
        if serverNow >= session.endsAt {
            return ClubRoom(phase: .ended, phaseStartedAt: session.endsAt, phaseEndsAt: nil, nextPhase: nil, version: version, updatedAt: updatedAt)
        }
        if serverNow < session.startsAt.addingTimeInterval(-ClubSession.earlyJoin) {
            return ClubRoom(phase: .open, phaseStartedAt: nil, phaseEndsAt: nil, nextPhase: nil, version: version, updatedAt: updatedAt)
        }
        guard let end = phaseEndsAt.map({ min($0, session.endsAt) }) else { return self }
        guard serverNow >= end else {
            return ClubRoom(phase: phase, phaseStartedAt: phaseStartedAt, phaseEndsAt: end, nextPhase: nextPhase,
                            version: version, updatedAt: updatedAt)
        }
        return ClubRoom(phase: phase == .reading ? .discussion : .open, phaseStartedAt: end, phaseEndsAt: nil, nextPhase: nil,
                        version: version, updatedAt: updatedAt)
    }

    func remaining(at serverNow: Date) -> TimeInterval? {
        phaseEndsAt.map { max(0, $0.timeIntervalSince(serverNow)) }
    }
}

struct ClubSessionParticipant: Decodable, Identifiable, Equatable {
    let accountID: String
    let name: String
    let status: ClubRSVPStatus?

    var id: String { accountID }

    private enum CodingKeys: String, CodingKey { case accountID, name, status }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        accountID = try container.decode(String.self, forKey: .accountID)
        name = container.optional(String.self, .name) ?? "A member"
        status = container.optional(String.self, .status).flatMap(ClubRSVPStatus.init(rawValue:))
    }
}

struct ClubSessionPresence: Decodable, Identifiable, Equatable {
    let accountID: String
    let name: String
    let expiresAt: Date

    var id: String { accountID }
}

/// The wire flattens the session's fields beside participants, presence and room.
struct ClubSessionDetail: Decodable {
    let session: ClubSession
    let participants: [ClubSessionParticipant]
    let present: [ClubSessionPresence]
    let room: ClubRoom?
    let clock: ClubServerClock

    private enum CodingKeys: String, CodingKey { case participants, present, room, serverTime }

    init(from decoder: any Decoder) throws {
        session = try ClubSession(from: decoder)
        let container = try decoder.container(keyedBy: CodingKeys.self)
        participants = container.lossy(.participants)
        present = container.lossy(.present)
        room = container.optional(ClubRoom.self, .room)
        clock = try ClubServerClock.decode(from: container, key: .serverTime)
    }
}

struct ClubRoomUpdate: Decodable {
    let room: ClubRoom
    let clock: ClubServerClock

    private enum CodingKeys: String, CodingKey { case room, serverTime }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        room = try container.decode(ClubRoom.self, forKey: .room)
        clock = try ClubServerClock.decode(from: container, key: .serverTime)
    }
}

struct ClubPresenceLease: Decodable {
    /// The server keeps presence for 90 seconds per heartbeat.
    static let heartbeatInterval: TimeInterval = 30

    let expiresAt: Date
    let clock: ClubServerClock

    private enum CodingKeys: String, CodingKey { case expiresAt, serverTime }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        expiresAt = try container.decode(Date.self, forKey: .expiresAt)
        clock = try ClubServerClock.decode(from: container, key: .serverTime)
    }
}

struct ClubSessionDraft: Encodable, Equatable {
    static let titleLimit = 120
    static let descriptionLimit = 2000
    static let durationRange = 15...600

    var title: String
    var description: String
    var startsAt: Date
    var durationMinutes: Int

    init(title: String = "", description: String = "", startsAt: Date, durationMinutes: Int = 60) {
        self.title = title
        self.description = description
        self.startsAt = startsAt
        self.durationMinutes = durationMinutes
    }

    init(session: ClubSession) {
        self.init(title: session.title, description: session.description ?? "", startsAt: session.startsAt,
                  durationMinutes: session.durationMinutes)
    }

    var problem: String? {
        let length = title.clubCharacterCount
        if length == 0 { return "Give the session a title." }
        if length > Self.titleLimit { return "Keep the title to \(Self.titleLimit) characters." }
        if description.clubCharacterCount > Self.descriptionLimit { return "Keep the description to \(Self.descriptionLimit) characters." }
        if !Self.durationRange.contains(durationMinutes) { return "Sessions last 15 minutes to 10 hours." }
        return nil
    }

    /// Only edited fields are sent, so a title fix never re-validates a start time or reopens a live room.
    func change(from session: ClubSession) -> ClubSessionChange? {
        var change = ClubSessionChange()
        let newTitle = title.clubNormalized
        if newTitle != session.title { change.title = newTitle }
        let newDescription = description.clubNonEmpty
        if newDescription != session.description { change.description = newDescription.map { .set($0) } ?? .clear }
        if ClubSessionChange.milliseconds(startsAt) != ClubSessionChange.milliseconds(session.startsAt) { change.startsAt = startsAt }
        if durationMinutes != session.durationMinutes { change.durationMinutes = durationMinutes }
        return change.isEmpty ? nil : change
    }

    private enum CodingKeys: String, CodingKey { case title, description, startsAt, durationMinutes }

    func encode(to encoder: any Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(title.clubNormalized, forKey: .title)
        try container.encodeIfPresent(description.clubNonEmpty, forKey: .description)
        try container.encode(startsAt, forKey: .startsAt)
        try container.encode(durationMinutes, forKey: .durationMinutes)
    }
}

struct ClubSessionChange: Encodable, Equatable {
    enum DescriptionChange: Equatable {
        case set(String)
        case clear
    }

    fileprivate(set) var title: String?
    fileprivate(set) var description: DescriptionChange?
    fileprivate(set) var startsAt: Date?
    fileprivate(set) var durationMinutes: Int?

    fileprivate init() {}

    fileprivate var isEmpty: Bool { title == nil && description == nil && startsAt == nil && durationMinutes == nil }

    fileprivate static func milliseconds(_ date: Date) -> Int64 { Int64((date.timeIntervalSince1970 * 1000).rounded()) }

    private enum CodingKeys: String, CodingKey { case title, description, startsAt, durationMinutes }

    func encode(to encoder: any Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encodeIfPresent(title, forKey: .title)
        switch description {
        case .set(let value): try container.encode(value, forKey: .description)
        case .clear: try container.encodeNil(forKey: .description)
        case nil: break
        }
        try container.encodeIfPresent(startsAt, forKey: .startsAt)
        try container.encodeIfPresent(durationMinutes, forKey: .durationMinutes)
    }
}

struct ClubRoomChange: Encodable, Equatable {
    static let minuteRange = 1...180

    var phase: ClubRoomPhase
    var minutes: Int?
    var version: Int

    init(phase: ClubRoomPhase, minutes: Int?, version: Int) {
        self.phase = phase
        self.minutes = minutes
        self.version = version
    }

    var problem: String? {
        guard ClubRoomPhase.settable.contains(phase) else { return "Choose open, reading or discussion." }
        if phase == .reading && minutes == nil { return "Choose how long the quiet reading lasts." }
        if phase != .open, let minutes, !Self.minuteRange.contains(minutes) { return "Timers run from 1 to 180 minutes." }
        return nil
    }

    private enum CodingKeys: String, CodingKey { case phase, minutes, version }

    func encode(to encoder: any Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(phase.rawValue, forKey: .phase)
        if phase != .open { try container.encodeIfPresent(minutes, forKey: .minutes) }
        try container.encode(version, forKey: .version)
    }
}
#endif
