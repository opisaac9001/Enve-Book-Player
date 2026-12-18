#if os(iOS)
import Foundation

nonisolated enum WebArticleRefresh {
    enum Outcome: Equatable, Sendable {
        case unchanged
        case append(StorySection)
        case shortened
        case rewritten
    }

    static func sourceURL(_ story: PortableStory) -> URL? {
        guard story.follow == nil, !story.chapters.isEmpty,
            let url = story.source.flatMap(StoryBookTransferIDs.webURL), let host = url.host?.lowercased()
        else { return nil }
        let sameSite = story.chapters.allSatisfy { section in
            section.url.flatMap(StoryBookTransferIDs.webURL).map { $0.host?.lowercased() == host } ?? true
        }
        return sameSite ? url : nil
    }

    static func text(articleHTML html: String) -> String {
        StoryChapterText.text(Data("<html><body><h1>x</h1>\(html)</body></html>".utf8))
    }

    static func plan(_ story: PortableStory, fetched: String, url: URL) -> Outcome {
        let saved = story.chapters.flatMap { paragraphs($0.text) }
        let latest = paragraphs(fetched)
        let savedKeys = saved.map(comparable)
        let latestKeys = latest.map(comparable)
        guard !savedKeys.isEmpty, !latestKeys.isEmpty else { return .rewritten }
        if latestKeys == savedKeys { return .unchanged }
        if latestKeys.count < savedKeys.count, Array(savedKeys.prefix(latestKeys.count)) == latestKeys { return .shortened }
        guard latestKeys.count > savedKeys.count, Array(latestKeys.prefix(savedKeys.count)) == savedKeys else { return .rewritten }
        let added = latest.dropFirst(saved.count).joined(separator: "\n\n")
        let id = "local-" + StoryArchiveCodec.stableID("article-refresh:\(story.id):\(saved.count):\(comparable(added))")
        guard !story.chapters.contains(where: { $0.id == id }) else { return .unchanged }
        let number = story.chapters.count + 1
        return .append(StorySection(
            id: id, title: "Continued \(number)",
            text: StoryChapterText.normalize(added), url: url.absoluteString, local: true
        ))
    }

    static func appending(_ section: StorySection, to story: PortableStory, now: Int64) -> PortableStory {
        var updated = story
        updated.chapters.append(section)
        updated.modified = max(now, story.modified + 1)
        return updated
    }

    private static func paragraphs(_ text: String) -> [String] {
        text.components(separatedBy: "\n\n").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
    }

    private static func comparable(_ paragraph: String) -> String {
        paragraph.split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }
}
#endif
