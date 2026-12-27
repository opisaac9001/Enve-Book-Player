#if os(iOS)
import Foundation

nonisolated struct StoryArchive: Codable, Equatable, Sendable {
    var format: String
    var version: Int
    var device: String
    var books: [PortableStory]
    var rules: [StoryRule]
    var deletions: [StoryDeletion]
    var shelf: [String: StoryShelfChange] = [:]

    init(format: String, version: Int, device: String, books: [PortableStory], rules: [StoryRule], deletions: [StoryDeletion] = []) {
        self.format = format
        self.version = version
        self.device = device
        self.books = books
        self.rules = rules
        self.deletions = deletions
    }

    private enum CodingKeys: String, CodingKey { case format, version, device, books, rules, deletions, shelf }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        format = try container.decode(String.self, forKey: .format)
        version = try container.decode(Int.self, forKey: .version)
        device = try container.decode(String.self, forKey: .device)
        books = try container.decode([PortableStory].self, forKey: .books)
        rules = try container.decode([StoryRule].self, forKey: .rules)
        shelf = try container.decodeIfPresent([String: StoryShelfChange].self, forKey: .shelf) ?? [:]
        deletions = try container.decodeIfPresent([StoryDeletion].self, forKey: .deletions) ?? []
    }

    func encode(to encoder: any Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(format, forKey: .format)
        try container.encode(version, forKey: .version)
        try container.encode(device, forKey: .device)
        try container.encode(books, forKey: .books)
        try container.encode(rules, forKey: .rules)
        // Omitted when empty so exports stay identical to the original v1 shape.
        if !shelf.isEmpty { try container.encode(shelf, forKey: .shelf) }
        if !deletions.isEmpty { try container.encode(deletions, forKey: .deletions) }
    }
}

nonisolated struct StoryDeletion: Codable, Hashable, Sendable {
    var book: String
    var mark: String
    var modified: Int64
}

nonisolated struct PortableStory: Codable, Equatable, Sendable {
    var id: String
    var title: String
    var author: String
    var chapters: [StorySection]
    var follow: StorySubscription?
    var marks: [StoryMark]
    var rules: [StoryRule]
    var modified: Int64
    var cover: String?
    var source: String?
    var recentPlaces: [StoryMark]? = nil
}

nonisolated struct StorySection: Codable, Equatable, Sendable {
    var id: String
    var title: String
    var text: String
    var url: String?
    var local: Bool
    var annotations: [StoryVisualRange]? = nil
}

nonisolated struct StorySubscription: Codable, Equatable, Sendable {
    var kind: String
    var url: String
    var feed: String?
    var automatic: Bool
    var filter: String
    var unread: [String]
}

nonisolated struct StoryMark: Codable, Equatable, Sendable {
    var id: String
    var kind: String
    var chapter: String
    var fraction: Double
    var percent: Double
    var quote: String
    var before: String
    var after: String
    var note: String
    var title: String
    var color: String
    var modified: Int64
}

nonisolated struct StoryRule: Codable, Equatable, Sendable {
    var id: String
    var from: String
    var to: String
    var matchCase: Bool
    var enabled: Bool
}
#endif
