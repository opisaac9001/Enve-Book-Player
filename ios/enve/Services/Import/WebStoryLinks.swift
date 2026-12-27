#if os(iOS)
import Foundation

nonisolated struct WebStoryLink: Equatable, Sendable {
    let url: URL
    let label: String
    let kind: String
    let offline: String?

    var symbol: String {
        switch kind {
        case "image": "photo"
        case "audio": "waveform"
        case "video": "play.rectangle"
        default: "link"
        }
    }
}

nonisolated struct WebStoryLinkSection: Sendable {
    let href: String
    let title: String
    let links: [WebStoryLink]

    var xhtml: String {
        let rows = links.map { link in
            let offline = link.offline.map { " data-offline=\"\(WebStoryXML.escape($0))\"" } ?? ""
            return "<li><a href=\"\(WebStoryXML.escape(link.url.absoluteString))\" data-kind=\"\(link.kind)\"\(offline)>\(WebStoryXML.escape(link.label))</a></li>"
        }.joined()
        return "<section><h2><a href=\"\(WebStoryXML.escape(href))\">\(WebStoryXML.escape(title))</a></h2><ul>\(rows)</ul></section>"
    }
}

nonisolated final class WebStoryLinks: NSObject, XMLParserDelegate {
    static let maxItems = 2000
    static let maxIndexBytes = 4 * 1024 * 1024

    private var sections: [WebStoryLinkSection] = []
    private var links: [WebStoryLink] = []
    private var seen: Set<URL> = []
    private var chapter: (href: String, title: String)?
    private var anchor: (href: String, kind: String, offline: String?, label: String)?
    private var image: (href: String, label: String)?
    private var inHeading = false
    private var total = 0
    private let isIndex: Bool

    private init(isIndex: Bool) { self.isIndex = isIndex }

    static func chapter(_ data: Data) -> [WebStoryLink] {
        let reader = WebStoryLinks(isIndex: false)
        return reader.parse(data) ? reader.links : []
    }

    static func index(_ data: Data) -> [WebStoryLinkSection] {
        guard data.count <= maxIndexBytes else { return [] }
        let reader = WebStoryLinks(isIndex: true)
        return reader.parse(data) ? reader.sections : []
    }

    private func parse(_ data: Data) -> Bool {
        guard data.range(of: Data("<!DOCTYPE".utf8)) == nil, data.range(of: Data("<!ENTITY".utf8)) == nil else { return false }
        let parser = XMLParser(data: data)
        parser.shouldResolveExternalEntities = false
        parser.delegate = self
        return parser.parse()
    }

    func parser(
        _ parser: XMLParser, didStartElement name: String, namespaceURI: String?,
        qualifiedName: String?, attributes: [String: String] = [:]
    ) {
        if isIndex && name == "h2" { inHeading = true }
        if name == "a", let href = attributes["href"] {
            anchor = (href, attributes["data-kind"] ?? "link", attributes["data-offline"], attributes["aria-label"] ?? "")
        } else if !isIndex {
            if let url = attributes["data-enve-image"] {
                if name == "span" {
                    image = (url, attributes["aria-label"] ?? "")
                } else {
                    let local = attributes["src"].flatMap { $0.hasPrefix("../media/") ? String($0.dropFirst(3)) : nil }
                    append(url, kind: "image", offline: local, label: attributes["alt"] ?? attributes["aria-label"] ?? "")
                }
            } else if let url = attributes["data-enve-media"] {
                append(url, kind: attributes["data-kind"] ?? "link", offline: nil, label: attributes["aria-label"] ?? "")
            }
        }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        if let count = image?.label.count, count < 160 {
            image?.label += String(string.prefix(160 - count))
        }
        if let count = anchor?.label.count, count < 160 {
            anchor?.label += String(string.prefix(160 - count))
        }
    }

    func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
        if name == "span", let image {
            append(image.href, kind: "image", offline: nil, label: image.label)
            self.image = nil
        } else if name == "a", let anchor {
            self.anchor = nil
            if isIndex, inHeading {
                chapter = (anchor.href, anchor.label)
            } else {
                append(anchor.href, kind: anchor.kind, offline: anchor.offline, label: anchor.label)
            }
        } else if isIndex && name == "h2" {
            inHeading = false
        } else if isIndex && name == "section" {
            if let chapter, !links.isEmpty {
                sections.append(WebStoryLinkSection(href: chapter.href, title: chapter.title, links: links))
            }
            chapter = nil
            links = []
            seen = []
        }
    }

    private func append(_ href: String, kind: String, offline: String?, label: String) {
        guard total < Self.maxItems, links.count < 128, href.utf8.count <= 2048,
            let url = URL(string: href), WebStorySourceTrust.isWebLink(url), seen.insert(url).inserted else { return }
        let kind = ["image", "video", "audio"].contains(kind) ? kind : "link"
        let path = offline.flatMap { $0.wholeMatch(of: /media\/[a-f0-9]{64}\.jpg/) == nil ? nil : $0 }
        let title = label.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        links.append(WebStoryLink(url: url, label: title.isEmpty ? (url.lastPathComponent.isEmpty ? url.host ?? href : url.lastPathComponent) : String(title.prefix(160)), kind: kind, offline: path))
        total += 1
    }
}
#endif
