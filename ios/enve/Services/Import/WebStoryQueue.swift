#if !os(tvOS)
import Foundation

nonisolated struct WebStoryQueueItem: Codable, Hashable, Identifiable, Sendable {
    enum State: String, Codable, Sendable {
        case pending, importing, finished, failed
    }

    let id: UUID
    let url: URL
    var state: State = .pending
    var title: String?
    var lastError: String?
}

nonisolated struct WebStoryQueue: Codable, Hashable, Sendable {
    struct AddResult: Equatable, Sendable {
        var added = 0
        var duplicates = 0
        var invalid = 0
        var overflow = 0
    }

    static let maxItems = 200
    static let maxFinishedKeys = 2000

    private(set) var items: [WebStoryQueueItem] = []
    private(set) var finishedKeys: [String] = []

    var nextIndex: Int? { items.firstIndex { $0.state == .pending } }
    var hasUnfinished: Bool { items.contains { $0.state == .pending || $0.state == .importing } }
    var hasFailures: Bool { items.contains { $0.state == .failed } }
    var hasFinished: Bool { items.contains { $0.state == .finished } }

    static func links(in text: String) -> (urls: [URL], invalid: Int) {
        var urls: [URL] = []
        var invalid = 0
        for token in text.split(whereSeparator: { $0.isWhitespace || $0 == "," }) {
            if let url = URL(string: String(token)), WebStorySourceTrust.isWebLink(url) {
                urls.append(url)
            } else {
                invalid += 1
            }
        }
        return (urls, invalid)
    }

    static func key(for url: URL) -> String {
        if let fictionID = WebStorySourceTrust.royalRoadFictionID(url) {
            return "royalroad:\(fictionID)"
        }
        var host = url.host?.lowercased() ?? ""
        if host.hasPrefix("www.") { host.removeFirst(4) }
        var path = url.path
        while path.hasSuffix("/") { path.removeLast() }
        let port = url.port.map { ":\($0)" } ?? ""
        let query = url.query.map { "?\($0)" } ?? ""
        return host + port + path + query
    }

    @discardableResult
    mutating func add(_ text: String, savedKeys: Set<String>) -> AddResult {
        let (urls, invalid) = Self.links(in: text)
        var result = AddResult(invalid: invalid)
        var known = savedKeys.union(finishedKeys).union(items.map { Self.key(for: $0.url) })
        for url in urls {
            let key = Self.key(for: url)
            guard !known.contains(key) else {
                result.duplicates += 1
                continue
            }
            guard items.count < Self.maxItems else {
                result.overflow += 1
                continue
            }
            known.insert(key)
            items.append(WebStoryQueueItem(id: UUID(), url: url))
            result.added += 1
        }
        return result
    }

    mutating func recoverInterrupted() {
        for index in items.indices where items[index].state == .importing {
            items[index].state = .pending
        }
    }

    mutating func markImporting(_ id: UUID) {
        update(id) { $0.state = .importing; $0.lastError = nil }
    }

    mutating func markFinished(_ id: UUID, title: String) {
        guard let item = items.first(where: { $0.id == id }) else { return }
        update(id) { $0.state = .finished; $0.title = title; $0.lastError = nil }
        let key = Self.key(for: item.url)
        if !finishedKeys.contains(key) {
            finishedKeys.append(key)
            if finishedKeys.count > Self.maxFinishedKeys {
                finishedKeys.removeFirst(finishedKeys.count - Self.maxFinishedKeys)
            }
        }
    }

    mutating func markFailed(_ id: UUID, message: String) {
        update(id) { $0.state = .failed; $0.lastError = message }
    }

    mutating func markPending(_ id: UUID) {
        update(id) { $0.state = .pending }
    }

    mutating func retryFailed() {
        for index in items.indices where items[index].state == .failed {
            items[index].state = .pending
        }
    }

    mutating func remove(_ id: UUID) {
        items.removeAll { $0.id == id && $0.state != .importing }
    }

    mutating func clearFinished() {
        items.removeAll { $0.state == .finished }
    }

    private mutating func update(_ id: UUID, _ change: (inout WebStoryQueueItem) -> Void) {
        guard let index = items.firstIndex(where: { $0.id == id }) else { return }
        change(&items[index])
    }
}

nonisolated struct WebStoryQueueStore: Sendable {
    let fileURL: URL
    let pageRoot: URL

    init(fileURL: URL) {
        self.fileURL = fileURL
        pageRoot = fileURL.deletingLastPathComponent().appendingPathComponent("WebStoryPages", isDirectory: true)
    }

    init(storage: ProfileStorageLocations) {
        pageRoot = storage.cachesDirectory.appendingPathComponent("WebStoryPages", isDirectory: true)
        fileURL = storage.applicationSupportDirectory.appendingPathComponent("Enve/WebStoryImportQueue.json")
    }

    func load() -> WebStoryQueue {
        guard let data = try? Data(contentsOf: fileURL),
              var queue = try? JSONDecoder().decode(WebStoryQueue.self, from: data)
        else { return WebStoryQueue() }
        queue.recoverInterrupted()
        return queue
    }

    func save(_ queue: WebStoryQueue) throws {
        try FileManager.default.createDirectory(at: fileURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        try JSONEncoder().encode(queue).write(to: fileURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}
#endif
