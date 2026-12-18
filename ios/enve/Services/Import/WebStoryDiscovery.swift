#if !os(tvOS)
import Foundation

nonisolated enum WebStoryDiscovery: Hashable, Sendable {
    case search(String)
    case trending
    case risingStars

    static let maxQueryLength = 120

    var title: String {
        switch self {
        case .search: "Search"
        case .trending: "Trending"
        case .risingStars: "Rising stars"
        }
    }

    var url: URL? {
        var components = URLComponents()
        components.scheme = "https"
        components.host = "www.royalroad.com"
        switch self {
        case .search(let query):
            let query = query.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !query.isEmpty, query.count <= Self.maxQueryLength else { return nil }
            components.path = "/fictions/search"
            components.queryItems = [URLQueryItem(name: "title", value: query)]
        case .trending:
            components.path = "/fictions/trending"
        case .risingStars:
            components.path = "/fictions/rising-stars"
        }
        return components.url
    }
}

nonisolated struct WebStoryChapterSelection: Hashable, Sendable {
    var first: Int
    var last: Int

    func range(chapterCount: Int) -> Range<Int> {
        guard chapterCount > 0 else { return 0..<0 }
        let lower = min(max(0, first), chapterCount - 1)
        let upper = min(max(lower, last), chapterCount - 1)
        return lower..<(upper + 1)
    }
}
#endif
