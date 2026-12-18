import Foundation

enum StartupReopenFormat: String, CaseIterable, Identifiable, Sendable {
    case lastUsed
    case ebook
    case audiobook

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .lastUsed: "Last used"
        case .ebook: "Ebook first"
        case .audiobook: "Audiobook first"
        }
    }
}

enum StartupReopenTarget: Equatable {
    case reader(Book)
    case player(Book)

    var book: Book {
        switch self {
        case .reader(let book), .player(let book): book
        }
    }
}

@MainActor
@Observable
final class StartupReopenPreferences {
    private static let enabledKey = "startupReopen.enabled"
    private static let formatKey = "startupReopen.format"
    private static let pendingAttemptKey = "startupReopen.pendingAttempt"

    @ObservationIgnored private let defaults: UserDefaults

    var isEnabled: Bool {
        didSet { defaults.set(isEnabled, forKey: Self.enabledKey) }
    }

    var format: StartupReopenFormat {
        didSet { defaults.set(format.rawValue, forKey: Self.formatKey) }
    }

    init(defaults: UserDefaults) {
        self.defaults = defaults
        isEnabled = defaults.bool(forKey: Self.enabledKey)
        format = defaults.string(forKey: Self.formatKey).flatMap(StartupReopenFormat.init(rawValue:)) ?? .lastUsed
    }

    /// Returns false when the previous launch's reopen never settled, so a book that crashes on open cannot relaunch into itself.
    func beginAttempt(stableId: String) -> Bool {
        if defaults.string(forKey: Self.pendingAttemptKey) != nil {
            defaults.removeObject(forKey: Self.pendingAttemptKey)
            return false
        }
        defaults.set(stableId, forKey: Self.pendingAttemptKey)
        return true
    }

    func finishAttempt() {
        defaults.removeObject(forKey: Self.pendingAttemptKey)
    }

    static func target(
        lastOpened: Book,
        counterpart: Book?,
        format: StartupReopenFormat,
        canRead: (Book) -> Bool,
        canPresentPlayer: (Book) -> Bool
    ) -> StartupReopenTarget? {
        let candidates = [lastOpened, counterpart].compactMap { $0 }.map { book in
            usesReader(book) ? StartupReopenTarget.reader(book) : .player(book)
        }
        let ordered: [StartupReopenTarget] = switch format {
        case .lastUsed: candidates
        case .ebook: candidates.filter { $0.isReader } + candidates.filter { !$0.isReader }
        case .audiobook: candidates.filter { !$0.isReader } + candidates.filter { $0.isReader }
        }
        return ordered.first { target in
            switch target {
            case .reader(let book): canRead(book)
            case .player(let book): canPresentPlayer(book)
            }
        }
    }

    static func usesReader(_ book: Book) -> Bool {
        book.mediaType == .ebook || book.hasEPUB3MediaOverlay
    }
}

private extension StartupReopenTarget {
    var isReader: Bool {
        if case .reader = self { return true }
        return false
    }
}
