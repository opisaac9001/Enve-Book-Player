#if !os(tvOS)
import Foundation

nonisolated struct WebFeed: Sendable {
    let title: String
    let siteURL: URL?
    let items: [WebStoryFollowItem]
}

nonisolated enum WebFeedError: LocalizedError {
    case notAFeed, empty

    var errorDescription: String? {
        switch self {
        case .notAFeed: "This link isn't an RSS or Atom feed."
        case .empty: "This feed has no readable posts."
        }
    }
}

nonisolated enum WebFeedParser {
    static let maxBytes = 5 * 1024 * 1024
    static let maxItems = 300

    static func parse(_ data: Data, feedURL: URL) throws -> WebFeed {
        let delegate = Delegate(feedURL: feedURL)
        let parser = XMLParser(data: data)
        parser.shouldResolveExternalEntities = false
        parser.shouldProcessNamespaces = false
        parser.delegate = delegate
        guard parser.parse(), delegate.isFeed else { throw WebFeedError.notAFeed }
        guard !delegate.items.isEmpty else { throw WebFeedError.empty }
        return WebFeed(title: delegate.feedTitle.isEmpty ? (feedURL.host ?? "Feed") : delegate.feedTitle, siteURL: delegate.siteURL, items: delegate.items)
    }

    static func fetch(_ url: URL, session: URLSession) async throws -> WebFeed {
        let (data, response) = try await WebBoundedDownload.data(
            from: url, session: session, maxBytes: maxBytes,
            accept: "application/rss+xml, application/atom+xml, application/xml;q=0.9, text/xml;q=0.8"
        )
        return try parse(data, feedURL: response.url ?? url)
    }

    private nonisolated final class Delegate: NSObject, XMLParserDelegate {
        let feedURL: URL
        var isFeed = false
        var feedTitle = ""
        var siteURL: URL?
        var items: [WebStoryFollowItem] = []

        private var stack: [String] = []
        private var text = ""
        private var item: [String: String]?
        private var itemLink: String?

        private static let dateFormats = ["EEE, dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm:ss zzz", "dd MMM yyyy HH:mm:ss Z"]

        init(feedURL: URL) { self.feedURL = feedURL }

        func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName: String?, attributes: [String: String] = [:]) {
            let name = elementName.lowercased()
            if stack.isEmpty { isFeed = name == "rss" || name == "feed" || name == "rdf:rdf" }
            stack.append(name)
            text = ""
            if name == "item" || name == "entry" {
                item = [:]
                itemLink = nil
            } else if name == "link", let href = attributes["href"] {
                let rel = attributes["rel"]?.lowercased() ?? "alternate"
                guard rel == "alternate" else { return }
                if item != nil {
                    if itemLink == nil { itemLink = href }
                } else if siteURL == nil {
                    siteURL = resolve(href)
                }
            }
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) {
            guard text.utf8.count < WebStoryFollow.maxPendingContentBytes else { return }
            text += string
        }

        func parser(_ parser: XMLParser, foundCDATA CDATABlock: Data) {
            guard text.utf8.count < WebStoryFollow.maxPendingContentBytes else { return }
            text += String(decoding: CDATABlock, as: UTF8.self)
        }

        func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName: String?) {
            let name = elementName.lowercased()
            defer {
                stack.removeLast()
                text = ""
            }
            let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
            if name == "item" || name == "entry" {
                if let finished = item, items.count < WebFeedParser.maxItems, let parsed = makeItem(finished) {
                    if !items.contains(where: { $0.sourceID == parsed.sourceID }) { items.append(parsed) }
                }
                item = nil
                return
            }
            if item != nil {
                if item?[name] == nil, !value.isEmpty { item?[name] = value }
            } else if name == "title", stack.count <= 3, feedTitle.isEmpty {
                feedTitle = value
            } else if name == "link", siteURL == nil, !value.isEmpty {
                siteURL = resolve(value)
            }
        }

        private func makeItem(_ fields: [String: String]) -> WebStoryFollowItem? {
            guard let link = (itemLink ?? fields["link"]).flatMap(resolve) else { return nil }
            let identifier = fields["guid"] ?? fields["id"] ?? link.absoluteString
            guard !identifier.isEmpty, identifier.utf8.count <= 2048 else { return nil }
            let title = WebStoryXML.stripInvalidCharacters(fields["title"].map(Self.plainText) ?? "")
            let content = fields["content:encoded"] ?? fields["content"] ?? fields["description"] ?? fields["summary"]
            let date = (fields["pubdate"] ?? fields["published"] ?? fields["updated"] ?? fields["dc:date"]).flatMap(Self.date)
            return WebStoryFollowItem(
                sourceID: identifier, title: title.isEmpty ? link.lastPathComponent : title, url: link, publishedAt: date,
                contentHTML: content.flatMap { $0.utf8.count <= WebStoryFollow.maxPendingContentBytes ? $0 : nil }
            )
        }

        private func resolve(_ value: String) -> URL? {
            guard let url = URL(string: value.trimmingCharacters(in: .whitespacesAndNewlines), relativeTo: feedURL)?.absoluteURL,
                WebStorySourceTrust.isWebLink(url)
            else { return nil }
            return url
        }

        private static func plainText(_ value: String) -> String {
            value.replacingOccurrences(of: "<[^>]+>", with: "", options: .regularExpression)
                .replacingOccurrences(of: "&amp;", with: "&").replacingOccurrences(of: "&lt;", with: "<")
                .replacingOccurrences(of: "&gt;", with: ">").replacingOccurrences(of: "&quot;", with: "\"")
                .trimmingCharacters(in: .whitespacesAndNewlines)
        }

        private static func date(_ value: String) -> Date? {
            if let date = try? Date(value, strategy: .iso8601) { return date }
            let formatter = DateFormatter()
            formatter.locale = Locale(identifier: "en_US_POSIX")
            for format in dateFormats {
                formatter.dateFormat = format
                if let date = formatter.date(from: value) { return date }
            }
            return nil
        }
    }
}
#endif
