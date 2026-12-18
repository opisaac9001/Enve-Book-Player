#if os(iOS)
import Foundation

enum HardcoverReconciliationField: String, Codable, CaseIterable, Identifiable, Sendable {
    case status, rating, progress

    var id: String { rawValue }

    var title: String {
        switch self {
        case .status: "Shelf"
        case .rating: "Rating"
        case .progress: "Progress"
        }
    }

    func format(_ value: Double?) -> String {
        guard let value else { return "Not set" }
        switch self {
        case .status: return HardcoverReadingStatus(rawValue: Int(value))?.displayName ?? "Shelf \(Int(value))"
        case .rating: return value.formatted(.number.precision(.fractionLength(0...1))) + " ★"
        case .progress: return value.formatted(.percent.precision(.fractionLength(0)))
        }
    }
}

enum HardcoverReconciliationPolicy: String, Codable, CaseIterable, Identifiable, Sendable {
    case missing, hardcover, library, newest, ask

    var id: String { rawValue }

    var title: String {
        switch self {
        case .missing: "Fill missing only"
        case .hardcover: "Prefer Hardcover"
        case .library: "Prefer Enve"
        case .newest: "Prefer newest"
        case .ask: "Always ask"
        }
    }
}

enum HardcoverReconciliationDirection: String, Codable, Sendable {
    case toEnve = "import"
    case toHardcover = "export"

    var title: String { self == .toEnve ? "To Enve" : "To Hardcover" }
    var glyph: String { self == .toEnve ? "arrow.down.left" : "arrow.up.right" }
}

struct HardcoverReconciliationSettings: Codable, Equatable, Sendable {
    var statusEnabled = true
    var ratingEnabled = true
    var progressEnabled = true
    var statusPolicy = HardcoverReconciliationPolicy.missing
    var ratingPolicy = HardcoverReconciliationPolicy.missing
    var progressPolicy = HardcoverReconciliationPolicy.missing
    var automaticScan = false
    var automatic = false

    func isEnabled(_ field: HardcoverReconciliationField) -> Bool {
        switch field {
        case .status: statusEnabled
        case .rating: ratingEnabled
        case .progress: progressEnabled
        }
    }

    func policy(_ field: HardcoverReconciliationField) -> HardcoverReconciliationPolicy {
        switch field {
        case .status: statusPolicy
        case .rating: ratingPolicy
        case .progress: progressPolicy
        }
    }

    mutating func setEnabled(_ enabled: Bool, for field: HardcoverReconciliationField) {
        switch field {
        case .status: statusEnabled = enabled
        case .rating: ratingEnabled = enabled
        case .progress: progressEnabled = enabled
        }
    }

    mutating func setPolicy(_ policy: HardcoverReconciliationPolicy, for field: HardcoverReconciliationField) {
        switch field {
        case .status: statusPolicy = policy
        case .rating: ratingPolicy = policy
        case .progress: progressPolicy = policy
        }
    }
}

struct HardcoverReconciliationEntry: Codable, Identifiable, Equatable, Sendable {
    enum Outcome: String, Codable, Sendable { case applied, failed, undone, retried }

    let id: UUID
    let date: Date
    let localKey: String
    let remoteId: Int
    let title: String
    let field: HardcoverReconciliationField
    let direction: HardcoverReconciliationDirection
    let before: Double?
    let after: Double?
    var outcome: Outcome
    var message: String?
    let automatic: Bool

    init(localKey: String, remoteId: Int, title: String, field: HardcoverReconciliationField,
         direction: HardcoverReconciliationDirection, before: Double?, after: Double?,
         outcome: Outcome, message: String? = nil, automatic: Bool, date: Date = Date()) {
        id = UUID()
        self.date = date
        self.localKey = localKey
        self.remoteId = remoteId
        self.title = title
        self.field = field
        self.direction = direction
        self.before = before
        self.after = after
        self.outcome = outcome
        self.message = message
        self.automatic = automatic
    }

    // Restoring a finished shelf or a completed read would roll back a reread, and nil cannot be written.
    var canUndo: Bool {
        guard outcome == .applied, before != nil, let after else { return false }
        switch field {
        case .status: return Int(after) != HardcoverReadingStatus.finished.rawValue
        case .progress: return after < 1
        case .rating: return true
        }
    }
}

struct HardcoverReconciliationState: Codable, Equatable, Sendable {
    static let historyLimit = 500

    var settings = HardcoverReconciliationSettings()
    var rejected: Set<String> = []
    var history: [HardcoverReconciliationEntry] = []
    var lastAutomaticRun: Date?

    static func rejectionKey(_ localKey: String, remoteId: Int?) -> String {
        "\(localKey):\(remoteId.map(String.init) ?? "*")"
    }

    mutating func record(_ entry: HardcoverReconciliationEntry) {
        history.insert(entry, at: 0)
        if history.count > Self.historyLimit { history.removeLast(history.count - Self.historyLimit) }
    }

    mutating func mark(_ id: UUID, _ outcome: HardcoverReconciliationEntry.Outcome) {
        guard let index = history.firstIndex(where: { $0.id == id }) else { return }
        history[index].outcome = outcome
    }
}

@MainActor
final class HardcoverReconciliationStore {
    private(set) var state = HardcoverReconciliationState()
    private(set) var loadError: String?
    private let url: URL

    init(url: URL) {
        self.url = url
        do {
            if FileManager.default.fileExists(atPath: url.path) {
                state = try JSONDecoder().decode(HardcoverReconciliationState.self, from: Data(contentsOf: url))
            }
        } catch { loadError = "Saved comparison settings could not be opened. They have been kept unchanged." }
    }

    func update(_ change: (inout HardcoverReconciliationState) -> Void) throws {
        guard loadError == nil else { throw HardcoverReconciliationError.storeUnavailable }
        var next = state
        change(&next)
        let data = try JSONEncoder().encode(next)
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        state = next
    }
}

enum HardcoverReconciliationError: LocalizedError {
    case storeUnavailable
    case stale
    case blocked(String)
    case missingUserBook
    case missingEdition
    case accountChanged

    var errorDescription: String? {
        switch self {
        case .storeUnavailable: "Comparison settings could not be saved."
        case .stale: "This book changed since the scan. Nothing was written; review the fresh values."
        case .blocked(let reason): reason
        case .missingUserBook: "Add this book to a Hardcover shelf before writing a rating."
        case .missingEdition: "Choose a Hardcover edition before writing progress."
        case .accountChanged: "The Hardcover account or profile changed. Nothing more was written."
        }
    }
}
#endif
