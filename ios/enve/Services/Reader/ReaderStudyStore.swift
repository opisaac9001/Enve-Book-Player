#if !os(tvOS)
import Foundation

struct ReaderStudyCollection: Codable, Hashable, Identifiable {
    let id: UUID
    var name: String
    var passageIDs: [String]
    let created: Date

    func contains(_ passageID: String) -> Bool { passageIDs.contains(passageID) }
}

struct ReaderStudyItem: Identifiable, Equatable {
    static let excerptLength = 160

    let annotation: ReaderAnnotation
    let bookStableID: String
    let bookTitle: String
    var author: String?

    var id: String { ReaderNotebookTrails.Passage(bookStableID: bookStableID, annotationID: annotation.id).id }

    var passage: ReaderNotebookTrails.Passage {
        ReaderNotebookTrails.Passage(
            bookStableID: bookStableID,
            annotationID: annotation.id,
            bookTitle: bookTitle,
            excerpt: String(annotation.text.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Self.excerptLength)),
            locator: annotation.locator
        )
    }
}

enum ReaderStudyGrade: Int, CaseIterable, Identifiable {
    case again = 1
    case hard = 3
    case good = 4
    case easy = 5

    var id: Self { self }

    var title: String {
        switch self {
        case .again: "Again"
        case .hard: "Hard"
        case .good: "Good"
        case .easy: "Easy"
        }
    }
}

/// SM-2 schedule for one highlight. `interval` counts whole days; a lapse returns the card within the session.
struct ReaderStudyCard: Codable, Hashable {
    static let lapseDelay: TimeInterval = 10 * 60
    static let minimumEase = 1.3

    var due: Date
    var interval = 0
    var ease = 2.5
    var repetitions = 0
    var lapses = 0
    var lastReviewed: Date?

    func reviewed(_ grade: ReaderStudyGrade, at date: Date, calendar: Calendar = .current) -> ReaderStudyCard {
        var next = self
        next.lastReviewed = date
        let quality = Double(grade.rawValue)
        next.ease = max(Self.minimumEase, ease + 0.1 - (5 - quality) * (0.08 + (5 - quality) * 0.02))
        guard grade != .again else {
            next.repetitions = 0
            next.interval = 0
            next.lapses += 1
            next.due = date.addingTimeInterval(Self.lapseDelay)
            return next
        }
        next.repetitions += 1
        let base: Double = switch next.repetitions {
        case 1: 1
        case 2: 6
        default: Double(max(interval, 1)) * next.ease
        }
        let scaled: Double = switch grade {
        case .hard: max(1, base * 0.8)
        case .easy: base * 1.3
        default: base
        }
        next.interval = max(1, Int(scaled.rounded()))
        next.due = calendar.date(byAdding: .day, value: next.interval, to: calendar.startOfDay(for: date)) ?? date
        return next
    }
}

enum ReaderStudyReview {
    static let newCardsPerSession = 20

    /// Due cards first (oldest due first), then unreviewed highlights in reading order.
    static func queue(
        passageIDs: [String],
        cards: [String: ReaderStudyCard],
        at date: Date,
        newLimit: Int = newCardsPerSession
    ) -> [String] {
        let due = passageIDs
            .compactMap { id in cards[id].flatMap { $0.due <= date ? (id, $0.due) : nil } }
            .sorted { $0.1 < $1.1 }
            .map(\.0)
        let fresh = passageIDs.filter { cards[$0] == nil }.prefix(max(newLimit, 0))
        return due + fresh
    }

    static func intervalLabel(for card: ReaderStudyCard) -> String {
        if card.interval == 0 { return "10 min" }
        return card.interval == 1 ? "1 day" : "\(card.interval) days"
    }
}

@MainActor
final class ReaderStudyStore {
    private let defaults: UserDefaults
    private let collectionsKey = "reader.study.collections"
    private let cardsKey = "reader.study.cards"

    init(defaults: UserDefaults) {
        self.defaults = defaults
    }

    var collections: [ReaderStudyCollection] {
        guard let data = defaults.data(forKey: collectionsKey) else { return [] }
        return (try? JSONDecoder().decode([ReaderStudyCollection].self, from: data)) ?? []
    }

    func collections(containing passageID: String) -> [ReaderStudyCollection] {
        collections.filter { $0.contains(passageID) }
    }

    @discardableResult
    func createCollection(named name: String, at date: Date = Date()) -> ReaderStudyCollection? {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty,
            !collections.contains(where: { $0.name.caseInsensitiveCompare(trimmed) == .orderedSame })
        else { return nil }
        let collection = ReaderStudyCollection(id: UUID(), name: trimmed, passageIDs: [], created: date)
        saveCollections(collections + [collection])
        return collection
    }

    func rename(_ id: UUID, to name: String) {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        updateCollection(id) { $0.name = trimmed }
    }

    func deleteCollection(_ id: UUID) {
        saveCollections(collections.filter { $0.id != id })
    }

    func toggle(_ passageID: String, in id: UUID) {
        updateCollection(id) { collection in
            if collection.contains(passageID) {
                collection.passageIDs.removeAll { $0 == passageID }
            } else {
                collection.passageIDs.append(passageID)
            }
        }
    }

    var cards: [String: ReaderStudyCard] {
        guard let data = defaults.data(forKey: cardsKey) else { return [:] }
        return (try? JSONDecoder().decode([String: ReaderStudyCard].self, from: data)) ?? [:]
    }

    @discardableResult
    func record(_ grade: ReaderStudyGrade, for passageID: String, at date: Date = Date()) -> ReaderStudyCard {
        var all = cards
        let card = (all[passageID] ?? ReaderStudyCard(due: date)).reviewed(grade, at: date)
        all[passageID] = card
        saveCards(all)
        return card
    }

    func forget(_ passageID: String) {
        var all = cards
        guard all.removeValue(forKey: passageID) != nil else { return }
        saveCards(all)
    }

    private func updateCollection(_ id: UUID, _ change: (inout ReaderStudyCollection) -> Void) {
        var all = collections
        guard let index = all.firstIndex(where: { $0.id == id }) else { return }
        change(&all[index])
        saveCollections(all)
    }

    private func saveCollections(_ collections: [ReaderStudyCollection]) {
        defaults.set(try? JSONEncoder().encode(collections), forKey: collectionsKey)
    }

    private func saveCards(_ cards: [String: ReaderStudyCard]) {
        defaults.set(try? JSONEncoder().encode(cards), forKey: cardsKey)
    }
}

enum ReaderStudyMarkdown {
    static func attributed(_ source: String) -> AttributedString {
        let options = AttributedString.MarkdownParsingOptions(
            allowsExtendedAttributes: false,
            interpretedSyntax: .inlineOnlyPreservingWhitespace,
            failurePolicy: .returnPartiallyParsedIfPossible
        )
        return (try? AttributedString(markdown: source, options: options)) ?? AttributedString(source)
    }

    static func plainText(_ source: String) -> String {
        String(attributed(source).characters)
    }
}
#endif
