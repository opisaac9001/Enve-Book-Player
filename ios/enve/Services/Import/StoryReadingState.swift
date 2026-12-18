#if !os(tvOS)
import Foundation

extension WebStoryFollow {
    var firstUnread: WebStoryEPUBChapter? {
        guard let href = unreadHrefs.first else { return nil }
        return book?.manifest.chapters.first { $0.href == href }
    }

    func isUnread(_ href: String) -> Bool {
        unreadHrefs.contains { WebStoryEPUBChapter.matches(href, $0) }
    }

    mutating func recordPublicationDates(_ times: [Double]) {
        let dates = Set(times.filter { $0.isFinite && $0 > 0 }).sorted(by: >).prefix(10)
        guard let latest = dates.first else { return }
        lastPublishedAt = Date(timeIntervalSince1970: latest)
        let gaps = zip(dates, dates.dropFirst()).map { $0 - $1 }.sorted()
        if !gaps.isEmpty { publicationGap = gaps[gaps.count / 2] }
    }

    func matchesFilter(_ title: String) -> Bool {
        guard let titleFilter, !titleFilter.isEmpty else { return true }
        return title.localizedCaseInsensitiveContains(titleFilter)
    }

    var firstUnreadLocator: String? {
        guard let chapter = firstUnread,
              let data = try? JSONSerialization.data(withJSONObject: [
                "href": chapter.href, "type": "application/xhtml+xml", "title": chapter.title,
                "locations": ["progression": 0.0]
              ]) else { return nil }
        return String(decoding: data, as: UTF8.self)
    }

    var updateLabel: String {
        if !pending.isEmpty { return "\(pending.count) post\(pending.count == 1 ? "" : "s") to review" }
        if newChapterCount > 0 { return "\(newChapterCount) new chapter\(newChapterCount == 1 ? "" : "s")" }
        return updatedAt?.formatted(.relative(presentation: .named)) ?? "Up to date"
    }
}

extension Array where Element == WebStoryFollow {
    var recentStories: [WebStoryFollow] {
        sorted {
            let lhs = $0.updatedAt ?? $0.pending.last?.publishedAt ?? .distantPast
            let rhs = $1.updatedAt ?? $1.pending.last?.publishedAt ?? .distantPast
            return lhs == rhs ? $0.title.localizedStandardCompare($1.title) == .orderedAscending : lhs > rhs
        }
    }
}
#endif
