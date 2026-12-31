import AppIntents
import Foundation

nonisolated struct WidgetBook: Codable, Equatable, Identifiable {
    let id: String
    let title: String
    let author: String
    let isReader: Bool
    var progress: Double
    var remaining: TimeInterval?
    var isPlaying: Bool
    var isCurrent = false
    var library: String?

    var link: URL? { URL(string: "enve-book://widget/\(id)") }

    static func selection(from books: [Self], pin: String?, limit: Int, catalog: WidgetCatalog? = .shared) -> [Self] {
        guard let pin else { return Array(books.prefix(limit)) }
        guard let first = books.first(where: { $0.id == pin }) ?? catalog?.book(id: pin) else { return [] }
        return Array(([first] + books.filter { $0.id != pin }).prefix(limit))
    }

    static func nextUpID(in books: [Self]) -> String? {
        guard books.contains(where: \.isCurrent) else { return nil }
        return books.first { !$0.isCurrent && $0.progress < 0.99 }?.id
    }
}

nonisolated enum BookshelfContent: String, AppEnum {
    case shelf, goal, highlight

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Bookshelf content"
    static let caseDisplayRepresentations: [BookshelfContent: DisplayRepresentation] = [
        .shelf: "Recent books",
        .goal: "Reading goal",
        .highlight: "Daily highlight",
    ]
}

nonisolated struct WidgetJournalSnapshot: Codable, Equatable {
    nonisolated struct Goal: Codable, Equatable {
        var title: String
        var completedMinutes: Int
        var targetMinutes: Int
        var streak: Int
        var isPaused: Bool

        var fraction: Double { targetMinutes > 0 ? min(1, Double(completedMinutes) / Double(targetMinutes)) : 0 }
    }

    nonisolated struct Highlight: Codable, Equatable {
        var text: String
        var attribution: String
        var isPersonal: Bool
    }

    let profile: String
    let dayKey: String
    var goal: Goal?
    var highlight: Highlight?

    static func dayKey(for date: Date, calendar: Calendar = .current) -> String {
        var local = Calendar(identifier: .gregorian)
        local.timeZone = calendar.timeZone
        let day = local.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", day.year!, day.month!, day.day!)
    }
}

nonisolated enum WidgetBooks {
    static let coverKind = "EnveBookCover"
    static let shelfKind = "EnveBookshelf"
    private static let key = "enve.widget.books"

    static var directory: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: BookWidgetShared.appGroup)?
            .appendingPathComponent("WidgetCovers", isDirectory: true)
    }

    static var books: [WidgetBook] {
        get {
            guard let data = BookWidgetShared.defaults?.data(forKey: key) else { return [] }
            return (try? JSONDecoder().decode([WidgetBook].self, from: data)) ?? []
        }
        set {
            BookWidgetShared.defaults?.set(newValue.isEmpty ? nil : try? JSONEncoder().encode(newValue), forKey: key)
        }
    }

    private static var journalURL: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: BookWidgetShared.appGroup)?
            .appendingPathComponent("WidgetJournal.json")
    }

    static var journal: WidgetJournalSnapshot? {
        get {
            guard let url = journalURL, let data = try? Data(contentsOf: url) else { return nil }
            return try? JSONDecoder().decode(WidgetJournalSnapshot.self, from: data)
        }
        set {
            guard let url = journalURL else { return }
            guard let newValue, let data = try? JSONEncoder().encode(newValue) else {
                try? FileManager.default.removeItem(at: url)
                return
            }
            // Complete protection leaves the file unreadable while the device is locked, so the widget falls back to generic artwork.
            try? data.write(to: url, options: [.atomic, .completeFileProtection])
        }
    }
}

nonisolated struct WidgetBookChoice: AppEntity {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Book"
    static let defaultQuery = WidgetBookQuery()
    let id: String
    let name: String
    let detail: String

    init(_ id: String, book: WidgetBook?) {
        self.id = id
        name = book?.title ?? "Book unavailable"
        detail = book.map { [$0.isReader ? "Ebook" : "Audio", $0.author, $0.library ?? ""].filter { !$0.isEmpty }.joined(separator: " · ") } ?? ""
    }

    var displayRepresentation: DisplayRepresentation {
        DisplayRepresentation(title: "\(name)", subtitle: "\(detail)")
    }
}

nonisolated struct WidgetBookQuery: EntityStringQuery {
    func entities(for identifiers: [String]) async throws -> [WidgetBookChoice] {
        let books = WidgetBooks.books
        // Keep a removed pin distinct from an unconfigured widget.
        return identifiers.map { id in WidgetBookChoice(id, book: books.first { $0.id == id } ?? WidgetCatalog.shared?.book(id: id)) }
    }

    func suggestedEntities() async throws -> [WidgetBookChoice] {
        choices(recent: WidgetBooks.books, matching: "")
    }

    func entities(matching string: String) async throws -> [WidgetBookChoice] {
        if string.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return try await suggestedEntities() }
        let recent = WidgetBooks.books.filter { $0.title.localizedStandardContains(string) || $0.author.localizedStandardContains(string) }
        return choices(recent: recent, matching: string)
    }

    private func choices(recent: [WidgetBook], matching query: String) -> [WidgetBookChoice] {
        var seen = Set<String>()
        let books = recent + (WidgetCatalog.shared?.search(query) ?? [])
        return books.filter { seen.insert($0.id).inserted }.map { WidgetBookChoice($0.id, book: $0) }
    }
}

struct BookCoverConfiguration: WidgetConfigurationIntent {
    static let title: LocalizedStringResource = "Book Cover"
    @Parameter(title: "Pin a library book", description: "Search your library or leave empty to follow your current book.")
    var book: WidgetBookChoice?
    @Parameter(title: "Progress bar", default: false) var progress: Bool
    @Parameter(title: "Percentage", default: false) var percentage: Bool
    @Parameter(title: "Time left", default: false) var remaining: Bool
    @Parameter(title: "Playback controls", default: false) var controls: Bool
    @Parameter(title: "Open player button", default: false) var openPlayer: Bool
}

struct BookshelfConfiguration: WidgetConfigurationIntent {
    static let title: LocalizedStringResource = "Bookshelf"
    @Parameter(title: "Show", default: .shelf) var content: BookshelfContent
    @Parameter(title: "Pin first book") var book: WidgetBookChoice?
    @Parameter(title: "Next up label", default: true) var nextUp: Bool
    @Parameter(title: "Progress bars", default: true) var progress: Bool
    @Parameter(title: "Percentages", default: false) var percentage: Bool
    @Parameter(title: "Time left", default: false) var remaining: Bool
}

struct BookCoverAction: AudioPlaybackIntent {
    static let title: LocalizedStringResource = "Control book playback"
    static let isDiscoverable = false
    @MainActor static var handle: ((String, String) async throws -> Void)?

    @Parameter(title: "Book") var key: String
    @Parameter(title: "Command") var command: String

    init() {}

    init(_ book: WidgetBook, _ command: String) {
        key = book.id
        self.command = command
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        try await Self.handle?(key, command)
        return .result()
    }
}
