import Foundation

nonisolated struct TVEpubChapter: Hashable, Identifiable {
    let id: Int
    let href: String
    let title: String
    let pages: [String]
}

nonisolated struct TVResumePosition {
    let locator: String?
    let fraction: Double
    let updatedAt: Date?

    struct Anchor: Codable, Equatable {
        let chapter: Int
        let page: Int
        let offset: Int?
        var savedAt: Date?
    }

    static func audio(_ candidates: [(seconds: Double, date: Date)], duration: Double?) -> (seconds: Double, date: Date)? {
        candidates.filter { position in
            guard position.seconds.isFinite, position.seconds > 0 else { return false }
            guard let duration, duration > 0 else { return true }
            return position.seconds <= duration
        }.max { $0.date < $1.date }
    }

    private struct Locator: Decodable {
        struct Locations: Decodable {
            let progression: Double?
            let totalProgression: Double?
            let position: Int?
        }
        let href: String?
        let locations: Locations?
        let page: Int?
    }

    private var decoded: Locator? {
        locator.flatMap { try? JSONDecoder().decode(Locator.self, from: Data($0.utf8)) }
    }

    private func useLocal(_ savedAt: Date?, hasHistory: Bool) -> Bool {
        guard hasHistory, let updatedAt, let savedAt else { return true }
        return savedAt >= updatedAt
    }

    func page(count: Int, saved: Int?, savedAt: Date?) -> Int {
        guard count > 0 else { return 0 }
        let location = decoded
        let total = location?.locations?.totalProgression ?? fraction
        let page: Int? = {
            if let index = location?.page { return index }
            if let locator, locator.hasPrefix("cbz-page:") || locator.hasPrefix("pdf-page:") {
                return Int(locator.dropFirst("cbz-page:".count))
            }
            guard let position = location?.locations?.position, position > 0 else { return nil }
            return position - 1
        }()
        if let saved, useLocal(savedAt, hasHistory: total > 0 || page != nil) {
            return min(max(0, saved), count - 1)
        }
        if let page, (0..<count).contains(page) { return page }
        return min(count - 1, Int(min(1, max(0, total)) * Double(count)))
    }

    func anchor(in chapters: [TVEpubChapter], saved: Anchor?, sourceChanged: Bool) -> Anchor? {
        guard !chapters.isEmpty else { return nil }
        let location = decoded
        let total = location?.locations?.totalProgression ?? fraction
        let href = TVStorytellerPaths.normalizeHref(location?.href?.components(separatedBy: "#").first ?? "")
        if let saved, chapters.indices.contains(saved.chapter),
           useLocal(saved.savedAt, hasHistory: total > 0 || !href.isEmpty) {
            if sourceChanged { return Anchor(chapter: saved.chapter, page: 0, offset: 0) }
            return saved
        }

        var range = chapters.indices
        var progress = total
        if !href.isEmpty {
            let matches = chapters.indices.filter { chapters[$0].href.hasSuffix("/" + href) || href.hasSuffix("/" + chapters[$0].href) }
            if let index = chapters.firstIndex(where: { $0.href == href }) ?? (matches.count == 1 ? matches.first : nil) {
                range = index..<(index + 1)
                progress = location?.locations?.progression ?? 0
            }
        }
        let length = chapters[range].reduce(0) { sum, chapter in
            chapter.pages.reduce(sum) { $0 + $1.utf16.count }
        }
        guard length > 0 else { return nil }
        var remaining = min(length - 1, Int(min(1, max(0, progress)) * Double(length)))
        for index in range {
            for (page, text) in chapters[index].pages.enumerated() {
                if remaining < text.utf16.count { return Anchor(chapter: index, page: page, offset: remaining) }
                remaining -= text.utf16.count
            }
        }
        return nil
    }
}
